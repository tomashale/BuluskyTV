import AVFoundation
import Combine
import Foundation

public struct MediaTrackOption: Identifiable, Hashable {
    public let id: String
    public let displayName: String
    public let languageCode: String?
    public let option: AVMediaSelectionOption
}

public struct PlaybackTelemetry: Equatable {
    public var width: Int = 0
    public var height: Int = 0
    public var indicatedBitrateMbps: Double = 0
    public var observedBitrateMbps: Double = 0
    public var droppedVideoFrames: Int = 0
    public var nominalFps: Double = 0
    public var isBuffering: Bool = false
    public var bufferedSeconds: Double = 0
    public var reconnectAttempt: Int = 0

    public init() {}

    public var resolutionLabel: String {
        width > 0 && height > 0 ? "\(width)×\(height)" : "--"
    }
}

@MainActor
public final class AVPlayerAdapter: ObservableObject {
    public let player = AVPlayer()

    @Published public var lastError: String?
    @Published public var dolbyVisionMode: DolbyVisionMode = .auto
    @Published public var telemetry = PlaybackTelemetry()
    @Published public var audioTracks: [MediaTrackOption] = []
    @Published public var subtitleTracks: [MediaTrackOption] = []
    @Published public var selectedAudioTrackId: String?
    @Published public var selectedSubtitleTrackId: String?

    /// Sanitized error callback safe for diagnostics UI or logs (never exposes raw credentials/tokens).
    public var onSanitizedError: ((String) -> Void)?

    private var currentChannel: Channel?
    private var telemetryTimer: AnyCancellable?
    private var statusObserver: NSKeyValueObservation?
    private var bufferEmptyObserver: NSKeyValueObservation?
    private var keepUpObserver: NSKeyValueObservation?
    private var reconnectTask: Task<Void, Never>?
    private var reconnectAttempt = 0
    private let maxReconnectAttempts = 5
    private let baseBackoffSeconds: Double = 1.5
    private let maxBackoffSeconds: Double = 24.0

    public init() {}

    deinit {
        reconnectTask?.cancel()
        telemetryTimer?.cancel()
        statusObserver?.invalidate()
        bufferEmptyObserver?.invalidate()
        keepUpObserver?.invalidate()
        player.pause()
        player.replaceCurrentItem(with: nil)
    }

    public func play(channel: Channel) {
        startPlayback(channel: channel, resetReconnectCount: true)
    }

    public func seekBy(seconds: Double) {
        guard let item = player.currentItem else { return }
        let current = player.currentTime()
        let currentSec = current.isNumeric ? current.seconds : 0
        let targetSec = max(0, currentSec + seconds)
        let duration = item.duration
        let clampedSec = (duration.isNumeric && duration.seconds > 0)
            ? min(targetSec, duration.seconds)
            : targetSec
        let target = CMTime(seconds: clampedSec, preferredTimescale: 600)
        player.seek(to: target, toleranceBefore: .zero, toleranceAfter: .zero)
    }

    public func selectAudioTrack(id: String) {
        guard let item = player.currentItem,
              let track = audioTracks.first(where: { $0.id == id }) else { return }
        Task { @MainActor [weak self] in
            guard let self else { return }
            if let group = try? await item.asset.loadMediaSelectionGroup(for: .audible) {
                item.select(track.option, in: group)
                self.selectedAudioTrackId = id
            }
        }
    }

    public func selectSubtitleTrack(id: String?) {
        guard let item = player.currentItem else { return }
        Task { @MainActor [weak self] in
            guard let self else { return }
            guard let group = try? await item.asset.loadMediaSelectionGroup(for: .legible) else { return }
            if let id, let track = self.subtitleTracks.first(where: { $0.id == id }) {
                item.select(track.option, in: group)
                self.selectedSubtitleTrackId = id
            } else {
                item.select(nil, in: group)
                self.selectedSubtitleTrackId = nil
            }
        }
    }

    public func stopAndRelease() {
        cancelReconnect()
        telemetryTimer?.cancel()
        telemetryTimer = nil
        clearItemObservers()
        player.pause()
        player.replaceCurrentItem(with: nil)
        currentChannel = nil
        reconnectAttempt = 0
    }

    private func startPlayback(channel: Channel, resetReconnectCount: Bool) {
        cancelReconnect()
        clearItemObservers()
        currentChannel = channel

        if resetReconnectCount {
            reconnectAttempt = 0
            lastError = nil
        }

        var nextTelemetry = PlaybackTelemetry()
        nextTelemetry.reconnectAttempt = reconnectAttempt
        telemetry = nextTelemetry
        audioTracks = []
        subtitleTracks = []
        selectedAudioTrackId = nil
        selectedSubtitleTrackId = nil

        guard let url = URL(string: channel.streamUrl) else {
            emitSanitizedError("无效的播放地址：\(channel.streamUrl)")
            return
        }

        if let ext = channel.detectedFormat?.lowercased(), ext == "mkv" || ext == "mpeg-ts" {
            emitSanitizedError("提示：AVPlayer 对 \(ext.uppercased()) 的原生兼容性有限，请在实际设备验证或接入合规解码组件。")
        }

        var options: [String: Any] = [:]
        if !channel.httpHeaders.isEmpty {
            options["AVURLAssetHTTPHeaderFieldsKey"] = channel.httpHeaders
        }
        let asset = AVURLAsset(url: url, options: options)
        let item = AVPlayerItem(asset: asset)

        observe(item: item)
        player.replaceCurrentItem(with: item)
        player.play()
        startTelemetryPolling()

        Task { @MainActor [weak self] in
            await self?.loadMediaSelectionGroups(from: asset, item: item)
        }
    }

    private func loadMediaSelectionGroups(from asset: AVURLAsset, item: AVPlayerItem) async {
        let locale = Locale.current

        if let audibleGroup = try? await asset.loadMediaSelectionGroup(for: .audible) {
            let options = audibleGroup.options.enumerated().map { idx, opt in
                MediaTrackOption(
                    id: "aud_\(idx)_\(opt.extendedLanguageTag ?? "und")",
                    displayName: opt.displayName(with: locale),
                    languageCode: opt.extendedLanguageTag,
                    option: opt
                )
            }
            let currentOpt = item.currentMediaSelection.selectedMediaOption(in: audibleGroup)
            self.audioTracks = options
            self.selectedAudioTrackId = options.first(where: { $0.option == currentOpt })?.id ?? options.first?.id
        }

        if let legibleGroup = try? await asset.loadMediaSelectionGroup(for: .legible) {
            let options = legibleGroup.options.enumerated().map { idx, opt in
                MediaTrackOption(
                    id: "sub_\(idx)_\(opt.extendedLanguageTag ?? "und")",
                    displayName: opt.displayName(with: locale),
                    languageCode: opt.extendedLanguageTag,
                    option: opt
                )
            }
            let currentOpt = item.currentMediaSelection.selectedMediaOption(in: legibleGroup)
            self.subtitleTracks = options
            self.selectedSubtitleTrackId = options.first(where: { $0.option == currentOpt })?.id
        }
    }

    private func observe(item: AVPlayerItem) {
        statusObserver = item.observe(\.status, options: [.new]) { [weak self] observed, _ in
            Task { @MainActor [weak self] in
                guard let self else { return }
                if observed.status == .failed {
                    let rawMsg = observed.error?.localizedDescription ?? "未知播放错误"
                    self.emitSanitizedError("播放失败：\(rawMsg)")
                    self.scheduleExponentialReconnect()
                } else if observed.status == .readyToPlay {
                    self.reconnectAttempt = 0
                    self.telemetry.reconnectAttempt = 0
                }
            }
        }

        bufferEmptyObserver = item.observe(\.isPlaybackBufferEmpty, options: [.new]) { [weak self] observed, _ in
            let isEmpty = observed.isPlaybackBufferEmpty
            Task { @MainActor [weak self] in
                self?.telemetry.isBuffering = isEmpty
            }
        }

        keepUpObserver = item.observe(\.isPlaybackLikelyToKeepUp, options: [.new]) { [weak self] observed, _ in
            let likelyToKeepUp = observed.isPlaybackLikelyToKeepUp
            Task { @MainActor [weak self] in
                if likelyToKeepUp {
                    self?.telemetry.isBuffering = false
                }
            }
        }
    }

    private func startTelemetryPolling() {
        telemetryTimer?.cancel()
        telemetryTimer = Timer.publish(every: 1.0, on: .main, in: .common)
            .autoconnect()
            .sink { [weak self] _ in
                Task { @MainActor [weak self] in
                    self?.updateTelemetrySnapshot()
                }
            }
    }

    private func updateTelemetrySnapshot() {
        guard let item = player.currentItem else { return }
        var snap = telemetry

        let size = item.presentationSize
        if size.width > 0 && size.height > 0 {
            snap.width = Int(size.width.rounded())
            snap.height = Int(size.height.rounded())
        }

        if let event = item.accessLog()?.events.last {
            snap.indicatedBitrateMbps = max(0, event.indicatedBitrate / 1_000_000.0)
            snap.observedBitrateMbps = max(0, event.observedBitrate / 1_000_000.0)
            snap.droppedVideoFrames = max(0, event.numberOfDroppedVideoFrames)
        }

        if let track = item.tracks.first(where: { $0.assetTrack?.mediaType == .video }),
           let fps = track.currentVideoFrameRate.isFinite ? Double(track.currentVideoFrameRate) : nil,
           fps > 0 {
            snap.nominalFps = fps
        }

        if let firstRange = item.loadedTimeRanges.first?.timeRangeValue {
            let start = firstRange.start.seconds
            let duration = firstRange.duration.seconds
            let current = player.currentTime().seconds
            if start.isFinite && duration.isFinite && current.isFinite {
                snap.bufferedSeconds = max(0, (start + duration) - current)
            }
        }

        snap.reconnectAttempt = reconnectAttempt
        if telemetry != snap {
            telemetry = snap
        }
    }

    private func scheduleExponentialReconnect() {
        guard let channel = currentChannel, reconnectAttempt < maxReconnectAttempts else {
            if reconnectAttempt >= maxReconnectAttempts {
                emitSanitizedError("自动重连已达到上限（\(maxReconnectAttempts) 次），请检查网络或切换备用源。")
            }
            return
        }
        reconnectAttempt += 1
        let attempt = reconnectAttempt
        let delay = min(maxBackoffSeconds, baseBackoffSeconds * pow(2.0, Double(attempt - 1)))
        telemetry.reconnectAttempt = attempt
        emitSanitizedError("网络中断，将在 \(String(format: "%.1f", delay)) 秒后执行第 \(attempt)/\(maxReconnectAttempts) 次重连。")

        cancelReconnect()
        reconnectTask = Task { @MainActor [weak self] in
            let ns = UInt64(delay * 1_000_000_000)
            try? await Task.sleep(nanoseconds: ns)
            guard !Task.isCancelled else { return }
            guard let self, self.currentChannel?.id == channel.id else { return }
            self.startPlayback(channel: channel, resetReconnectCount: false)
        }
    }

    private func cancelReconnect() {
        reconnectTask?.cancel()
        reconnectTask = nil
    }

    private func clearItemObservers() {
        statusObserver?.invalidate()
        statusObserver = nil
        bufferEmptyObserver?.invalidate()
        bufferEmptyObserver = nil
        keepUpObserver?.invalidate()
        keepUpObserver = nil
    }

    private func emitSanitizedError(_ raw: String) {
        let safe = SecurityStore.redactUrl(raw)
        lastError = safe
        onSanitizedError?(safe)
    }

    /// Honest Apple capability query — Apple platforms restrict forced app-level Dolby Vision path selection.
    public nonisolated static func probeCapability(for platform: BuluskyPlatform) -> AppleMediaCapabilityReport {
        let hdrEligible = AVPlayer.eligibleForHDRPlayback
        return AppleMediaCapabilityReport(
            platform: platform,
            eligibleForHDRPlayback: hdrEligible,
            note: hdrEligible
                ? "当前设备支持 HDR 播放；Dolby Vision 实际输出仍受系统版本、显示器和片源 Profile 共同决定。"
                : "当前设备/显示器暂不符合 HDR 播放条件，将回退至 SDR 输出。"
        )
    }
}

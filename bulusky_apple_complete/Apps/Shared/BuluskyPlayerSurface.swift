import SwiftUI
import AVKit
import BuluskyCore
import BuluskyAppleShared

private enum BuluskyEngineOverride: String, CaseIterable, Identifiable {
    case auto = "自动"
    case avPlayer = "AVPlayer"
    case vlcKit = "VLCKit 4.0"

    var id: String { rawValue }
}

private enum BuluskyAppleEngineRoute: String {
    case avPlayerNative = "AVPlayer · 硬件HDR"
    case vlcKit4Compat = "VLCKit 4.0 · 兼容直解"

    static func select(
        for url: URL,
        preferredMode: String,
        override: BuluskyEngineOverride
    ) -> BuluskyAppleEngineRoute {
        switch override {
        case .avPlayer:
            return .avPlayerNative
        case .vlcKit:
            return .vlcKit4Compat
        case .auto:
            let mode = preferredMode.lowercased()
            if mode.contains("vlc") || mode.contains("ffmpeg") || mode.contains("compat") {
                return .vlcKit4Compat
            }
            if mode.contains("av") || mode.contains("native") || mode.contains("system") {
                return .avPlayerNative
            }
            let ext = url.pathExtension.lowercased()
            let scheme = (url.scheme ?? "").lowercased()
            let avFriendlyExtensions: Set<String> = ["mp4", "m4v", "mov", "m3u8"]
            if avFriendlyExtensions.contains(ext) ||
                (scheme.hasPrefix("http") && url.absoluteString.lowercased().contains(".m3u8")) {
                return .avPlayerNative
            }
            return .vlcKit4Compat
        }
    }
}

private struct BuluskyManagedAVSurface: View {
    let url: URL
    let headers: [String: String]
    @Binding var isPlaying: Bool
    var onError: (String) -> Void
    var onBufferingChange: (Bool) -> Void
    var onEnded: () -> Void = {}
    // Settings wiring (播放与画质 / 声音与字幕): real player parameters.
    var maxResolution: CGSize? = nil
    var forwardBufferSeconds: Double = 8
    var volume: Double = 1.0
    var subtitleEnabled: Bool = true
    var audioLanguage: String = ""

    @State private var player: AVPlayer?
    @State private var statusObservation: NSKeyValueObservation?
    @State private var endObserver: NSObjectProtocol?

    var body: some View {
        Group {
            if let player {
                VideoPlayer(player: player)
            } else {
                Color.black
            }
        }
        .onAppear {
            configurePlayer()
        }
        .onDisappear {
            statusObservation?.invalidate()
            statusObservation = nil
            if let endObserver {
                NotificationCenter.default.removeObserver(endObserver)
            }
            endObserver = nil
            player?.pause()
            player = nil
        }
        .onChange(of: isPlaying) { newValue in
            if newValue {
                player?.play()
            } else {
                player?.pause()
            }
        }
    }

    /// Subtitle on/off and audio-language preference against the asset's
    /// real media selection groups; absent tracks keep the default.
    private func applyTrackPreferences(item: AVPlayerItem) {
        let asset = item.asset
        Task {
            if let legible = try? await asset.loadMediaSelectionGroup(for: .legible) {
                if subtitleEnabled {
                    if item.currentMediaSelection.selectedMediaOption(in: legible) == nil,
                       let first = legible.options.first {
                        item.select(first, in: legible)
                    }
                } else {
                    item.select(nil, in: legible)
                }
            }
            if !audioLanguage.isEmpty,
               let audible = try? await asset.loadMediaSelectionGroup(for: .audible),
               let match = audible.options.first(where: {
                   $0.locale?.language.languageCode?.identifier == audioLanguage
               }) {
                item.select(match, in: audible)
            }
        }
    }

    private func configurePlayer() {
        statusObservation?.invalidate()
        onBufferingChange(true)

        let item: AVPlayerItem
        if headers.isEmpty {
            item = AVPlayerItem(url: url)
        } else {
            let asset = AVURLAsset(
                url: url,
                options: ["AVURLAssetHTTPHeaderFieldsKey": headers]
            )
            item = AVPlayerItem(asset: asset)
        }
        item.preferredForwardBufferDuration = forwardBufferSeconds
        if let maxResolution {
            item.preferredMaximumResolution = maxResolution
        }
        applyTrackPreferences(item: item)

        let newPlayer = AVPlayer(playerItem: item)
        newPlayer.volume = Float(volume)
        if let endObserver {
            NotificationCenter.default.removeObserver(endObserver)
        }
        endObserver = NotificationCenter.default.addObserver(
            forName: .AVPlayerItemDidPlayToEndTime, object: item, queue: .main
        ) { _ in
            onEnded()
        }
        statusObservation = item.observe(\.status, options: [.new, .initial]) { observed, _ in
            DispatchQueue.main.async {
                switch observed.status {
                case .readyToPlay:
                    onBufferingChange(false)
                case .failed:
                    onBufferingChange(false)
                    onError("播放失败，请稍后重试或切换线路。")
                case .unknown:
                    onBufferingChange(true)
                @unknown default:
                    break
                }
            }
        }
        player = newPlayer
        if isPlaying {
            newPlayer.play()
        }
    }
}

struct BuluskyPlayerSurface: View {
    @ObservedObject var state: BuluskyAppState
    /// Increment to toggle play/pause from a remote / keyboard (tvOS, macOS).
    var playPauseNonce: Int = 0
    /// Increment to reveal the HUD from a remote / keyboard.
    var revealHudNonce: Int = 0

    @State private var isPlaying: Bool = true
    @State private var showHUD: Bool = true
    @State private var isBuffering: Bool = false
    @State private var playbackError: String?
    @State private var reloadNonce: Int = 0
    @State private var engineOverride: BuluskyEngineOverride = .auto
    @State private var softDecode: Bool = false
    @State private var softRetried: Bool = false
    @State private var hideTask: Task<Void, Never>?

    var body: some View {
        ZStack {
            Color.black

            if let channel = state.selectedChannel,
               let url = URL(string: channel.streamUrl) {
                let route = BuluskyAppleEngineRoute.select(
                    for: url,
                    preferredMode: state.failover.kernelMode.rawValue,
                    override: engineOverride
                )

                playerLayer(channel: channel, url: url, route: route)
                    .contentShape(Rectangle())
                    .onTapGesture {
                        toggleHUD()
                    }

                if isBuffering && playbackError == nil {
                    bufferingIndicator
                }

                if let playbackError {
                    errorOverlay(message: playbackError, currentRoute: route)
                }

                if showHUD || playbackError != nil {
                    hudOverlay(channel: channel, route: route)
                        .transition(.opacity)
                }
            } else {
                emptyState
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(Color.black)
        .clipped()
        .onChange(of: state.selectedChannel?.id) { _ in
            playbackError = nil
            isPlaying = true
            isBuffering = state.selectedChannel != nil
            softRetried = false
            if let channel = state.selectedChannel {
                switch state.decodeMode {
                case .software: softDecode = true
                case .hardware: softDecode = false
                case .smart: softDecode = state.prefersSoftDecode(channel)
                }
            }
            revealHUDTemporarily()
        }
        .onChange(of: playPauseNonce) { _ in
            isPlaying.toggle()
            revealHUDTemporarily()
        }
        .onChange(of: revealHudNonce) { _ in
            revealHUDTemporarily()
        }
        .onAppear {
            revealHUDTemporarily()
        }
        .onDisappear {
            hideTask?.cancel()
        }
    }

    @ViewBuilder
    private func playerLayer(
        channel: Channel,
        url: URL,
        route: BuluskyAppleEngineRoute
    ) -> some View {
        let playerID = "\(channel.id)-\(route.rawValue)-\(reloadNonce)"
        #if canImport(VLCKit)
        if route == .vlcKit4Compat {
            VLCVideoSurfaceView(
                url: url,
                httpHeaders: channel.httpHeaders,
                softDecode: softDecode,
                networkCachingMs: state.bufferMode.vlcNetworkCachingMs,
                isPlaying: $isPlaying,
                onError: { msg in
                    handlePlaybackError(msg, channel: channel, route: route)
                },
                onBufferingChange: { buffering in
                    isBuffering = buffering
                    if !buffering && playbackError == nil && isPlaying {
                        state.recordPlaybackSuccess(channel)
                    }
                }
            )
            .id(playerID)
        } else {
            BuluskyManagedAVSurface(
                url: url,
                headers: channel.httpHeaders,
                isPlaying: $isPlaying,
                onError: { msg in
                    handlePlaybackError(msg, channel: channel, route: route)
                },
                onBufferingChange: { buffering in
                    isBuffering = buffering
                    if !buffering && playbackError == nil && isPlaying {
                        state.recordPlaybackSuccess(channel)
                    }
                },
                onEnded: { state.handlePlaybackEnded() },
                maxResolution: state.qualityPreset.maxResolution,
                forwardBufferSeconds: state.bufferMode.forwardBufferSeconds,
                volume: state.defaultVolume,
                subtitleEnabled: state.subtitleEnabled,
                audioLanguage: state.audioLanguage
            )
            .id(playerID)
        }
        #else
        BuluskyManagedAVSurface(
            url: url,
            headers: channel.httpHeaders,
            isPlaying: $isPlaying,
            onError: { msg in
                handlePlaybackError(msg, channel: channel, route: route)
            },
            onBufferingChange: { buffering in
                isBuffering = buffering
            },
            onEnded: { state.handlePlaybackEnded() },
            maxResolution: state.qualityPreset.maxResolution,
            forwardBufferSeconds: state.bufferMode.forwardBufferSeconds,
            volume: state.defaultVolume,
            subtitleEnabled: state.subtitleEnabled,
            audioLanguage: state.audioLanguage
        )
        .id(playerID)
        #endif
    }

    private var emptyState: some View {
        VStack(spacing: 12) {
            Image(systemName: "tv.and.mediabox")
                .font(.system(size: 40, weight: .light))
                .foregroundColor(.white.opacity(0.45))
            Text("请选择频道开始播放")
                .foregroundColor(.white.opacity(0.7))
                .font(.callout.weight(.medium))
        }
        .padding()
    }

    private var bufferingIndicator: some View {
        VStack(spacing: 10) {
            ProgressView()
                .progressViewStyle(.circular)
                .tint(.white)
                .scaleEffect(1.15)
            Text("正在缓冲…")
                .font(.caption.weight(.medium))
                .foregroundColor(.white.opacity(0.9))
        }
        .padding(.horizontal, 18)
        .padding(.vertical, 12)
        .modifier(BuluskyNativeGlassModifier(cornerRadius: 12))
    }

    private func errorOverlay(message: String, currentRoute: BuluskyAppleEngineRoute) -> some View {
        VStack(spacing: 12) {
            Image(systemName: "exclamationmark.triangle.fill")
                .font(.title2)
                .foregroundColor(.orange)
            Text("播放失败")
                .font(.headline)
                .foregroundColor(.white)
            Text(message)
                .font(.caption)
                .foregroundColor(.white.opacity(0.78))
                .multilineTextAlignment(.center)
                .lineLimit(3)
            HStack(spacing: 10) {
                Button {
                    retryPlayback()
                } label: {
                    Label("重试", systemImage: "arrow.clockwise")
                        .font(.caption.weight(.semibold))
                        .padding(.horizontal, 14)
                        .padding(.vertical, 8)
                        .background(Color.accentColor)
                        .foregroundColor(.white)
                        .clipShape(Capsule())
                }
                .buttonStyle(.plain)

                if let channel = state.selectedChannel,
                   let group = state.group(for: channel), group.lines.count > 1 {
                    Button {
                        if let idx = group.lines.firstIndex(where: { $0.id == channel.id }) {
                            state.playChannel(group.lines[(idx + 1) % group.lines.count])
                        }
                    } label: {
                        Text("切换线路")
                            .font(.caption.weight(.semibold))
                            .padding(.horizontal, 14)
                            .padding(.vertical, 8)
                            .background(Color.white.opacity(0.2))
                            .foregroundColor(.white)
                            .clipShape(Capsule())
                    }
                    .buttonStyle(.plain)
                }

                #if canImport(VLCKit)
                if currentRoute == .avPlayerNative {
                    Button {
                        engineOverride = .vlcKit
                        retryPlayback()
                    } label: {
                        Text("改用 VLCKit 4.0")
                            .font(.caption.weight(.semibold))
                            .padding(.horizontal, 14)
                            .padding(.vertical, 8)
                            .background(Color.white.opacity(0.2))
                            .foregroundColor(.white)
                            .clipShape(Capsule())
                    }
                    .buttonStyle(.plain)
                }
                #endif
            }
        }
        .padding(20)
        .frame(maxWidth: 320)
        .background(Color.black.opacity(0.82))
        .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
        .overlay(
            RoundedRectangle(cornerRadius: 16, style: .continuous)
                .stroke(Color.white.opacity(0.14), lineWidth: 1)
        )
    }

    private func hudOverlay(channel: Channel, route: BuluskyAppleEngineRoute) -> some View {
        VStack(spacing: 0) {
            HStack(alignment: .center, spacing: 10) {
                VStack(alignment: .leading, spacing: 2) {
                    Text(channel.name)
                        .font(.subheadline.weight(.semibold))
                        .foregroundColor(.white)
                        .lineLimit(1)
                    if let group = channel.rawGroup, !group.isEmpty {
                        Text(group)
                            .font(.caption2)
                            .foregroundColor(.white.opacity(0.75))
                            .lineLimit(1)
                    }
                }
                Spacer(minLength: 8)
                Text(route.rawValue)
                    .font(.caption2.weight(.semibold))
                    .foregroundColor(.white.opacity(0.95))
                    .padding(.horizontal, 10)
                    .padding(.vertical, 5)
                    .background(Color.black.opacity(0.55))
                    .clipShape(Capsule())
                    .overlay(
                        Capsule().stroke(Color.white.opacity(0.18), lineWidth: 0.75)
                    )
            }
            .padding(.horizontal, 14)
            .padding(.vertical, 12)
            .background(
                LinearGradient(
                    colors: [Color.black.opacity(0.72), Color.clear],
                    startPoint: .top,
                    endPoint: .bottom
                )
            )

            Spacer()

            HStack(spacing: 12) {
                Button {
                    isPlaying.toggle()
                    revealHUDTemporarily()
                } label: {
                    Image(systemName: isPlaying ? "pause.fill" : "play.fill")
                        .font(.subheadline.weight(.semibold))
                        .foregroundColor(.white)
                        .frame(width: 34, height: 34)
                        .background(Color.white.opacity(0.16))
                        .clipShape(Circle())
                }
                .buttonStyle(.plain)

                Button {
                    retryPlayback()
                } label: {
                    Image(systemName: "arrow.clockwise")
                        .font(.subheadline.weight(.medium))
                        .foregroundColor(.white)
                        .frame(width: 34, height: 34)
                        .background(Color.white.opacity(0.16))
                        .clipShape(Circle())
                }
                .buttonStyle(.plain)

                Spacer()

                if let group = state.group(for: channel), group.lines.count > 1 {
                    Menu {
                        ForEach(Array(group.lines.enumerated()), id: \.element.id) { index, line in
                            Button("线路 \(index + 1)") { state.playChannel(line) }
                        }
                    } label: {
                        Label("换线", systemImage: "arrow.triangle.2.circlepath")
                            .font(.caption2.weight(.medium))
                            .foregroundColor(.white)
                            .padding(.horizontal, 10)
                            .padding(.vertical, 7)
                            .background(Color.white.opacity(0.16))
                            .clipShape(Capsule())
                    }
                    .menuStyle(.borderlessButton)
                }

                Menu {
                    ForEach(BuluskyEngineOverride.allCases) { option in
                        Button {
                            engineOverride = option
                            retryPlayback()
                        } label: {
                            if engineOverride == option {
                                Label(option.rawValue, systemImage: "checkmark")
                            } else {
                                Text(option.rawValue)
                            }
                        }
                    }
                } label: {
                    HStack(spacing: 4) {
                        Image(systemName: "cpu")
                            .font(.caption2)
                        Text("内核: \(engineOverride.rawValue)")
                            .font(.caption2.weight(.medium))
                    }
                    .foregroundColor(.white)
                    .padding(.horizontal, 10)
                    .padding(.vertical, 7)
                    .background(Color.white.opacity(0.16))
                    .clipShape(Capsule())
                }
                .menuStyle(.borderlessButton)
            }
            .padding(.horizontal, 14)
            .padding(.vertical, 10)
            .background(
                LinearGradient(
                    colors: [Color.clear, Color.black.opacity(0.75)],
                    startPoint: .top,
                    endPoint: .bottom
                )
            )
        }
    }

    /// Smart decode: hardware first; on failure retry once with software
    /// decoding (remembered per channel), then record the dead route.
    private func handlePlaybackError(_ rawMessage: String, channel: Channel, route: BuluskyAppleEngineRoute) {
        if !softRetried {
            softRetried = true
            softDecode = true
            state.rememberSoftDecode(channel)
            #if canImport(VLCKit)
            if route == .avPlayerNative {
                engineOverride = .vlcKit
            }
            #endif
            playbackError = nil
            isBuffering = true
            reloadNonce += 1
            return
        }
        state.recordPlaybackFailure(channel)
        playbackError = BuluskyChineseError.message(forRaw: rawMessage)
        showHUD = true
    }

    private func retryPlayback() {
        playbackError = nil
        isBuffering = true
        isPlaying = true
        reloadNonce += 1
        revealHUDTemporarily()
    }

    private func toggleHUD() {
        withAnimation(.easeInOut(duration: 0.2)) {
            showHUD.toggle()
        }
        if showHUD {
            scheduleHUDHide()
        } else {
            hideTask?.cancel()
        }
    }

    private func revealHUDTemporarily() {
        withAnimation(.easeInOut(duration: 0.2)) {
            showHUD = true
        }
        scheduleHUDHide()
    }

    private func scheduleHUDHide() {
        hideTask?.cancel()
        hideTask = Task {
            try? await Task.sleep(nanoseconds: 4_000_000_000)
            guard !Task.isCancelled else { return }
            await MainActor.run {
                if isPlaying && playbackError == nil {
                    withAnimation(.easeInOut(duration: 0.25)) {
                        showHUD = false
                    }
                }
            }
        }
    }
}

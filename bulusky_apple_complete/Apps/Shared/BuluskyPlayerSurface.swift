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
    var seekNonce: Int = 0
    var seekDeltaSeconds: Double = 0
    var playbackRate: Float = 1.0
    var onTime: (Double, Double) -> Void = { _, _ in }

    @State private var player: AVPlayer?
    @State private var statusObservation: NSKeyValueObservation?
    @State private var endObserver: NSObjectProtocol?
    @State private var timeObserver: Any?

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
            if let timeObserver, let player {
                player.removeTimeObserver(timeObserver)
            }
            timeObserver = nil
            player?.pause()
            BuluskyDisplayMatching.clear()
            player = nil
        }
        .onChange(of: isPlaying) { newValue in
            if newValue {
                player?.play()
                player?.rate = playbackRate
            } else {
                player?.pause()
            }
        }
        .onChange(of: seekNonce) { _ in
            guard let player else { return }
            let current = player.currentTime().seconds
            guard current.isFinite else { return }
            var target = max(0, current + seekDeltaSeconds)
            if let duration = player.currentItem?.duration.seconds,
               duration.isFinite, duration > 0 {
                target = min(target, duration)
            }
            player.seek(to: CMTime(seconds: target, preferredTimescale: 600))
        }
        .onChange(of: playbackRate) { newRate in
            if isPlaying { player?.rate = newRate }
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
        // AirPlay: allow external playback (route picker in HUD).
        newPlayer.allowsExternalPlayback = true
        #if os(iOS) || os(tvOS)
        newPlayer.usesExternalPlaybackWhileExternalScreenIsActive = true
        #endif
        BuluskyDisplayMatching.apply(playerItem: item)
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
        timeObserver = newPlayer.addPeriodicTimeObserver(
            forInterval: CMTime(seconds: 1, preferredTimescale: 600),
            queue: .main
        ) { time in
            let duration = newPlayer.currentItem?.duration.seconds ?? 0
            onTime(time.seconds.isFinite ? time.seconds : 0,
                   duration.isFinite ? duration : 0)
        }
        if isPlaying {
            newPlayer.play()
            newPlayer.rate = playbackRate
        }
    }
}

enum BuluskyPlaybackCommand {
    case menu, strip, info, seekBack, seekForward, close
}

struct BuluskyPlayerSurface: View {
    @ObservedObject var state: BuluskyAppState
    /// Increment to toggle play/pause from a remote / keyboard (tvOS, macOS).
    var playPauseNonce: Int = 0
    /// Increment to reveal the HUD from a remote / keyboard.
    var revealHudNonce: Int = 0
    var commandNonce: Int = 0
    var command: BuluskyPlaybackCommand = .info
    /// tvOS fullscreen only: error overlay may take focus there; in the
    /// browse preview it must not steal focus from browsing.
    var isFullscreen: Bool = false
    var onOverlayChange: (Bool) -> Void = { _ in }
    var onErrorChange: (Bool) -> Void = { _ in }

    @State private var isPlaying: Bool = true
    @State private var showHUD: Bool = true
    @State private var isBuffering: Bool = false
    @State private var playbackError: String?
    @State private var reloadNonce: Int = 0
    @State private var engineOverride: BuluskyEngineOverride = .auto
    @State private var softDecode: Bool = false
    @State private var softRetried: Bool = false
    @State private var hideTask: Task<Void, Never>?
    @State private var overlayHideTask: Task<Void, Never>?
    @FocusState private var errorRetryFocused: Bool
    @State private var overlay: String? = nil
    @State private var menuSection: String = "清晰度"
    @State private var playbackRate: Float = 1.0
    @State private var seekNonce: Int = 0
    @State private var seekDelta: Double = 0
    @State private var seekText: String?
    @State private var positionSeconds: Double = 0
    @State private var durationSeconds: Double = 0
    @State private var showStats: Bool = false
    @FocusState private var overlayFocus: String?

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
                    .buluskyTvFocusable(false)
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
                        .buluskyTvFocusable(false)
                        .buluskyOverscanSafe()
                        .transition(.opacity)
                }
                if let seekText {
                    Text(seekText)
                        .font(.title.weight(.bold))
                        .foregroundColor(.white)
                        .padding(.horizontal, 28)
                        .padding(.vertical, 16)
                        .background(.ultraThinMaterial, in: RoundedRectangle(cornerRadius: 16))
                }
                if overlay == "menu" {
                    playbackMenu(channel: channel)
                } else if overlay == "strip" {
                    episodeStrip
                } else if overlay == "info" {
                    infoStrip(channel: channel)
                }
                if showStats {
                    statsOverlay(channel: channel, route: route)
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
        .onChange(of: commandNonce) { _ in
            handleCommand()
        }
        .onChange(of: overlay) { newValue in
            // Modal overlays only: the info strip has no focusable
            // controls, so the parent catcher must keep focus under it.
            onOverlayChange(newValue == "menu" || newValue == "strip")
            if newValue == "menu" {
                // A section from the other mode (live vs VOD) may not exist
                // in this menu; focus must land on the selected section.
                let sections = isVod
                    ? ["清晰度", "字幕", "音轨", "倍速", "统计信息"]
                    : ["清晰度", "线路", "收藏", "统计信息"]
                if !sections.contains(menuSection) { menuSection = "清晰度" }
                focusOverlayChip("section-\(menuSection)")
                scheduleOverlayHide(seconds: 10)
            } else if newValue == "strip" {
                let index = min(max(state.libraryQueueIndex, 0),
                                max(state.libraryQueue.count - 1, 0))
                focusOverlayChip("episode-\(index)")
                scheduleOverlayHide(seconds: 8)
            } else if newValue == "info" {
                scheduleOverlayHide(seconds: 4)
            } else {
                overlayHideTask?.cancel()
                overlayFocus = nil
            }
        }
        .onChange(of: playbackError) { newValue in
            onErrorChange(newValue != nil)
        }
        .onChange(of: overlayFocus) { newValue in
            // Moving inside the menu/strip keeps it alive; previously it
            // vanished mid-navigation and dropped focus.
            if newValue != nil, overlay == "menu" {
                scheduleOverlayHide(seconds: 10)
            } else if newValue != nil, overlay == "strip" {
                scheduleOverlayHide(seconds: 8)
            }
        }
        .onAppear {
            revealHUDTemporarily()
        }
        .onDisappear {
            hideTask?.cancel()
            overlayHideTask?.cancel()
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
                audioLanguage: state.audioLanguage,
                seekNonce: seekNonce,
                seekDeltaSeconds: seekDelta,
                playbackRate: playbackRate,
                onTime: { position, duration in
                    positionSeconds = position
                    durationSeconds = duration
                }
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
            audioLanguage: state.audioLanguage,
            seekNonce: seekNonce,
            seekDeltaSeconds: seekDelta,
            playbackRate: playbackRate,
            onTime: { position, duration in
                positionSeconds = position
                durationSeconds = duration
            }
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
                        .buluskyTvFocus(cornerRadius: 14)
                }
                .buttonStyle(.plain)
                .focused($errorRetryFocused)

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
                            .buluskyTvFocus(cornerRadius: 14)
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
                            .buluskyTvFocus(cornerRadius: 14)
                    }
                    .buttonStyle(.plain)
                }
                #endif
            }
        }
        .padding(20)
        .frame(maxWidth: 320)
        .buluskyFocusSection()
        .background(.ultraThinMaterial)
        .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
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
                    .background(Color.white.opacity(0.14))
                    .clipShape(Capsule())
            }
            .padding(.horizontal, 14)
            .padding(.vertical, 12)
            .background(
                LinearGradient(
                    colors: [Color.black.opacity(0.35), Color.clear],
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

                #if os(iOS) || os(tvOS)
                BuluskyAirPlayButton()
                    .frame(width: 34, height: 34)
                #endif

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


    private var isVod: Bool { state.libraryQueue.count > 1 }

    private func handleCommand() {
        switch command {
        case .menu:
            overlay = overlay == "menu" ? nil : "menu"
            showHUD = false
        case .strip:
            overlay = isVod ? "strip" : nil
            showHUD = false
        case .info:
            overlay = "info"
        case .seekBack:
            seek(by: -10)
        case .seekForward:
            seek(by: 10)
        case .close:
            overlay = nil
            showStats = false
        }
    }

    private func seek(by delta: Double) {
        seekDelta = delta
        seekNonce += 1
        let target = max(0, positionSeconds + delta)
        seekText = (delta < 0 ? "快退 10 秒 · " : "快进 10 秒 · ") + formatTime(target)
        Task {
            try? await Task.sleep(nanoseconds: 1_200_000_000)
            await MainActor.run { seekText = nil }
        }
    }

    private func scheduleOverlayHide(seconds: UInt64) {
        overlayHideTask?.cancel()
        overlayHideTask = Task {
            try? await Task.sleep(nanoseconds: seconds * 1_000_000_000)
            guard !Task.isCancelled else { return }
            await MainActor.run { overlay = nil }
        }
    }

    /// Set after the overlay chips are inserted, otherwise the focus
    /// engine drops a synchronous FocusState write during the transition.
    private func focusOverlayChip(_ id: String) {
        Task { @MainActor in
            try? await Task.sleep(nanoseconds: 80_000_000)
            if overlay != nil { overlayFocus = id }
        }
    }

    private func formatTime(_ seconds: Double) -> String {
        let total = max(0, Int(seconds))
        return String(format: "%d:%02d", total / 60, total % 60)
    }

    private func menuChip(_ label: String, selected: Bool, focusId: String,
                          action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack(spacing: 6) {
                if selected { Image(systemName: "checkmark") }
                Text(label).lineLimit(1)
            }
            .font(.callout.weight(selected ? .bold : .medium))
            .foregroundColor(.white)
            .padding(.horizontal, 16)
            .padding(.vertical, 10)
            .buluskyTvFocus(cornerRadius: 14)
        }
        .buttonStyle(.plain)
        .focused($overlayFocus, equals: focusId)
    }

    private func playbackMenu(channel: Channel) -> some View {
        let sections = isVod
            ? ["清晰度", "字幕", "音轨", "倍速", "统计信息"]
            : ["清晰度", "线路", "收藏", "统计信息"]
        return VStack {
            Spacer()
            HStack(alignment: .top, spacing: 28) {
                VStack(alignment: .leading, spacing: 8) {
                    ForEach(sections, id: \.self) { section in
                        menuChip(section, selected: menuSection == section,
                                 focusId: "section-\(section)") {
                            menuSection = section
                            scheduleOverlayHide(seconds: 10)
                        }
                    }
                }
                .buluskyFocusSection()
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 10) {
                        menuOptions(channel: channel)
                    }
                    .padding(.vertical, 8)
                }
                .buluskyFocusSection()
            }
            .padding(.horizontal, 48)
            .padding(.vertical, 28)
            .background(
                LinearGradient(
                    colors: [Color.clear, Color.black.opacity(0.55), Color.black.opacity(0.88)],
                    startPoint: .top, endPoint: .bottom
                )
            )
        }
    }

    @ViewBuilder
    private func menuOptions(channel: Channel) -> some View {
        switch menuSection {
        case "清晰度":
            // Honest cap only: real variants are the lines below, never fake tiers.
            ForEach(QualityPreset.allCases) { preset in
                menuChip(preset.rawValue, selected: state.qualityPreset == preset,
                         focusId: "quality-\(preset.rawValue)") {
                    state.qualityPreset = preset
                    reloadNonce += 1
                    scheduleOverlayHide(seconds: 10)
                }
            }
        case "线路":
            if let group = state.group(for: channel), group.lines.count > 1 {
                ForEach(Array(group.lines.enumerated()), id: \.element.id) { index, line in
                    menuChip("线路 \(index + 1)", selected: line.id == channel.id,
                             focusId: "line-\(index)") {
                        state.playChannel(line)
                        overlay = nil
                    }
                }
            } else {
                Text("当前源仅单版本，无额外清晰度可切")
                    .foregroundColor(.white.opacity(0.8))
            }
        case "字幕":
            menuChip("开启", selected: state.subtitleEnabled, focusId: "sub-on") {
                state.subtitleEnabled = true; reloadNonce += 1
                scheduleOverlayHide(seconds: 10)
            }
            menuChip("关闭", selected: !state.subtitleEnabled, focusId: "sub-off") {
                state.subtitleEnabled = false; reloadNonce += 1
                scheduleOverlayHide(seconds: 10)
            }
        case "音轨":
            ForEach([("", "跟随片源"), ("zh", "中文"), ("en", "英语"),
                     ("ja", "日语"), ("ko", "韩语")], id: \.0) { code, label in
                menuChip(label, selected: state.audioLanguage == code,
                         focusId: "audio-\(code)") {
                    state.audioLanguage = code; reloadNonce += 1
                    scheduleOverlayHide(seconds: 10)
                }
            }
        case "倍速":
            ForEach([Float(0.75), 1.0, 1.25, 1.5, 2.0], id: \.self) { rate in
                menuChip(rate == 1.0 ? "正常" : "\(rate)x",
                         selected: playbackRate == rate,
                         focusId: "rate-\(rate)") {
                    playbackRate = rate
                    scheduleOverlayHide(seconds: 10)
                }
            }
        case "收藏":
            let isFav = state.favoriteKeys.contains(channel.channelKey)
            menuChip(isFav ? "已收藏" : "收藏", selected: isFav, focusId: "fav") {
                state.toggleFavorite(channel)
                scheduleOverlayHide(seconds: 10)
            }
        default:
            menuChip(showStats ? "隐藏统计" : "显示统计", selected: showStats,
                     focusId: "stats") {
                showStats.toggle()
                scheduleOverlayHide(seconds: 10)
            }
        }
    }

    private var episodeStrip: some View {
        VStack {
            Spacer()
            VStack(alignment: .leading, spacing: 12) {
                Text("选集 · 共 \(state.libraryQueue.count) 集")
                    .font(.title3.weight(.bold))
                    .foregroundColor(.white)
                ScrollViewReader { proxy in
                    ScrollView(.horizontal, showsIndicators: false) {
                        HStack(spacing: 10) {
                            ForEach(Array(state.libraryQueue.enumerated()),
                                    id: \.element.id) { index, episode in
                                menuChip(
                                    episode.title + (index == state.libraryQueueIndex ? " · 正在播" : ""),
                                    selected: index == state.libraryQueueIndex,
                                    focusId: "episode-\(index)"
                                ) {
                                    if let item = state.libraryQueueItem {
                                        state.libraryStore.play(
                                            item: item, episode: episode,
                                            queue: state.libraryQueue,
                                            queueIndex: index, state: state
                                        )
                                    }
                                    overlay = nil
                                }
                                .id(index)
                            }
                        }
                        .padding(.vertical, 8)
                    }
                    .buluskyFocusSection()
                    .onAppear {
                        proxy.scrollTo(state.libraryQueueIndex, anchor: .center)
                    }
                }
            }
            .padding(.horizontal, 48)
            .padding(.vertical, 28)
            .background(
                LinearGradient(
                    colors: [Color.clear, Color.black.opacity(0.55), Color.black.opacity(0.88)],
                    startPoint: .top, endPoint: .bottom
                )
            )
        }
    }

    private func infoStrip(channel: Channel) -> some View {
        VStack {
            Spacer()
            HStack(spacing: 16) {
                Text(channel.name)
                    .font(.headline)
                    .lineLimit(1)
                if durationSeconds > 0 {
                    Text("\(formatTime(positionSeconds)) / \(formatTime(durationSeconds)) · 剩余 \(formatTime(durationSeconds - positionSeconds))")
                }
                Text("清晰度上限 \(state.qualityPreset.rawValue)")
                if !state.audioLanguage.isEmpty {
                    Text("音轨偏好 \(state.audioLanguage)")
                }
                Spacer()
            }
            .foregroundColor(.white)
            .padding(.horizontal, 48)
            .padding(.vertical, 24)
            .background(
                LinearGradient(
                    colors: [Color.clear, Color.black.opacity(0.75)],
                    startPoint: .top, endPoint: .bottom
                )
            )
        }
    }

    private func statsOverlay(channel: Channel, route: BuluskyAppleEngineRoute) -> some View {
        VStack {
            HStack {
                Text("引擎 \(route.rawValue)\n位置 \(formatTime(positionSeconds)) / \(formatTime(durationSeconds))\n倍速 \(playbackRate)x")
                    .font(.callout.monospacedDigit())
                    .foregroundColor(.white)
                    .padding(16)
                    .background(.ultraThinMaterial, in: RoundedRectangle(cornerRadius: 14))
                Spacer()
            }
            Spacer()
        }
        .padding(32)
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
        overlay = nil
        showHUD = true
        #if os(tvOS)
        Task { @MainActor in
            try? await Task.sleep(nanoseconds: 120_000_000)
            if playbackError != nil && isFullscreen { errorRetryFocused = true }
        }
        #endif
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

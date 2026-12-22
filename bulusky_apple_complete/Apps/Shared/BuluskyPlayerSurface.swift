import AVKit
import BuluskyAppleShared
import BuluskyCore
import SwiftUI
#if canImport(VLCKit)
import Foundation
#endif
#if canImport(VLCKitUI)
// import VLCKitUI removed (switched to VLCKitSPM)
#endif

struct BuluskyPlayerSurface: View {
    @ObservedObject var state: BuluskyAppState

    var body: some View {
        VStack(spacing: 6) {
            ZStack(alignment: .bottom) {
                #if canImport(VLCKit)
                if let urlString = state.selectedChannel?.streamUrl,
                   let url = URL(string: urlString) {
                    KSVideoPlayerView(url: url, options: makeKSOptions())
                        .id("\(urlString)-\(state.failover.kernelMode.rawValue)")
                } else {
                    ZStack {
                        Color.black
                        Text("请选择频道开始播放（AVPlayer / FFmpeg 双核）")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }
                }
                #else
                VideoPlayer(player: state.playerAdapter.player)
                #endif

                LiveSubtitleOverlayView(controller: state.aiSubtitles)
            }

            HStack(spacing: 10) {
                Picker("内核", selection: Binding(
                    get: { state.failover.kernelMode },
                    set: { state.failover.kernelMode = $0 }
                )) {
                    ForEach(PlaybackKernelMode.allCases) { mode in
                        Text(mode.rawValue).tag(mode)
                    }
                }
                .pickerStyle(.menu)
                .font(.caption)

                Spacer()

                Toggle("AI字幕", isOn: Binding(
                    get: { state.aiSubtitles.isEnabled },
                    set: { state.aiSubtitles.isEnabled = $0 }
                ))
                .toggleStyle(.switch)
                .labelsHidden()
                Text("AI 字幕")
                    .font(.caption2)
                    .foregroundStyle(.secondary)
            }
            .padding(.horizontal, 6)
        }
    }

    #if canImport(VLCKit)
    private func makeKSOptions() -> KSOptions {
        switch state.failover.kernelMode {
        case .auto:
            KSOptions.firstPlayerType = KSAVPlayer.self
            KSOptions.secondPlayerType = KSMEPlayer.self
        case .nativeOnly:
            KSOptions.firstPlayerType = KSAVPlayer.self
            KSOptions.secondPlayerType = KSAVPlayer.self
        case .ffmpegOnly:
            KSOptions.firstPlayerType = KSMEPlayer.self
            KSOptions.secondPlayerType = KSMEPlayer.self
        }
        let options = KSOptions()
        options.isSecondOpen = true
        options.isAutoPlay = true
        return options
    }
    #endif
}

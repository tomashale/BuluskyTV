import AVKit
import BuluskyAppleShared
import BuluskyCore
import SwiftUI
#if canImport(KSPlayer)
import KSPlayer
#endif
#if canImport(KSPlayerUI)
import KSPlayerUI
#endif

struct BuluskyPlayerSurface: View {
    @ObservedObject var state: BuluskyAppState

    var body: some View {
        #if canImport(KSPlayer)
        if let urlString = state.selectedChannel?.streamUrl,
           let url = URL(string: urlString) {
            KSVideoPlayerView(url: url, options: makeKSOptions())
                .id(urlString)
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
    }

    #if canImport(KSPlayer)
    private func makeKSOptions() -> KSOptions {
        KSOptions.firstPlayerType = KSAVPlayer.self
        KSOptions.secondPlayerType = KSMEPlayer.self
        let options = KSOptions()
        options.isSecondOpen = true
        options.isAutoPlay = true
        return options
    }
    #endif
}

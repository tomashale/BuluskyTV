import SwiftUI
import AVKit
import BuluskyAppleShared

#if canImport(VLCKitSPM)
import VLCKitSPM

#if os(iOS)
import UIKit

private struct InlineVLCSurface: UIViewRepresentable {
    let url: URL

    func makeCoordinator() -> Coordinator { Coordinator() }

    func makeUIView(context: Context) -> UIView {
        let view = UIView()
        view.backgroundColor = .black
        let player = VLCMediaPlayer()
        player.drawable = view
        let media = VLCMedia(url: url)
        media.addOption(":network-caching=1500")
        player.media = media
        player.play()
        context.coordinator.player = player
        context.coordinator.currentURL = url
        return view
    }

    func updateUIView(_ uiView: UIView, context: Context) {
        guard context.coordinator.currentURL != url else { return }
        context.coordinator.currentURL = url
        let media = VLCMedia(url: url)
        media.addOption(":network-caching=1500")
        context.coordinator.player?.media = media
        context.coordinator.player?.play()
    }

    static func dismantleUIView(_ uiView: UIView, coordinator: Coordinator) {
        coordinator.player?.stop()
        coordinator.player?.drawable = nil
        coordinator.player = nil
    }

    final class Coordinator {
        var player: VLCMediaPlayer?
        var currentURL: URL?
    }
}

#elseif os(macOS)
import AppKit

private struct InlineVLCSurface: NSViewRepresentable {
    let url: URL

    func makeCoordinator() -> Coordinator { Coordinator() }

    func makeNSView(context: Context) -> NSView {
        let view = NSView()
        view.wantsLayer = true
        view.layer?.backgroundColor = NSColor.black.cgColor
        let player = VLCMediaPlayer()
        player.drawable = view
        let media = VLCMedia(url: url)
        media.addOption(":network-caching=1500")
        player.media = media
        player.play()
        context.coordinator.player = player
        context.coordinator.currentURL = url
        return view
    }

    func updateNSView(_ nsView: NSView, context: Context) {
        guard context.coordinator.currentURL != url else { return }
        context.coordinator.currentURL = url
        let media = VLCMedia(url: url)
        media.addOption(":network-caching=1500")
        context.coordinator.player?.media = media
        context.coordinator.player?.play()
    }

    static func dismantleNSView(_ nsView: NSView, coordinator: Coordinator) {
        coordinator.player?.stop()
        coordinator.player?.drawable = nil
        coordinator.player = nil
    }

    final class Coordinator {
        var player: VLCMediaPlayer?
        var currentURL: URL?
    }
}
#endif
#endif

struct BuluskyPlayerSurface: View {
    @ObservedObject var state: BuluskyAppState

    var body: some View {
        VStack(spacing: 6) {
            ZStack(alignment: .bottom) {
                if let urlString = state.selectedChannel?.streamUrl,
                   let url = URL(string: urlString) {
                    #if canImport(VLCKitSPM)
                    InlineVLCSurface(url: url)
                        .id("\(urlString)-\(state.failover.kernelMode.rawValue)")
                    #else
                    VideoPlayer(player: AVPlayer(url: url))
                        .id("\(urlString)-\(state.failover.kernelMode.rawValue)")
                    #endif
                } else {
                    ZStack {
                        Color.black
                        Text("请选择频道开始播放")
                            .foregroundColor(.gray)
                            .font(.callout)
                    }
                }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .background(Color.black)
        }
    }
}

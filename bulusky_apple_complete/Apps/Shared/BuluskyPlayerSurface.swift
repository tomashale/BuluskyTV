import SwiftUI
import AVKit
import BuluskyAppleShared

private enum BuluskyAppleEngineRoute: String {
    case avPlayerNative = "AVPlayer · 硬件HDR"
    case vlcKitCompat = "VLCKit · 兼容直解"

    static func select(for url: URL, preferredMode: String) -> BuluskyAppleEngineRoute {
        let mode = preferredMode.lowercased()
        if mode.contains("vlc") || mode.contains("ffmpeg") || mode.contains("compat") {
            return .vlcKitCompat
        }
        if mode.contains("av") || mode.contains("native") || mode.contains("system") {
            return .avPlayerNative
        }
        let ext = url.pathExtension.lowercased()
        let scheme = (url.scheme ?? "").lowercased()
        let avFriendlyExtensions: Set<String> = ["mp4", "m4v", "mov", "m3u8"]
        if avFriendlyExtensions.contains(ext) || (scheme.hasPrefix("http") && url.absoluteString.lowercased().contains(".m3u8")) {
            return .avPlayerNative
        }
        return .vlcKitCompat
    }
}

#if canImport(VLCKitSPM)
import VLCKitSPM

#if os(iOS)
import UIKit

private struct HighBitrateVLCSurface: UIViewRepresentable {
    let url: URL

    func makeCoordinator() -> Coordinator { Coordinator() }

    func makeUIView(context: Context) -> UIView {
        let view = UIView()
        view.backgroundColor = .black
        let player = VLCMediaPlayer()
        player.drawable = view
        context.coordinator.player = player
        context.coordinator.load(url: url)
        return view
    }

    func updateUIView(_ uiView: UIView, context: Context) {
        if context.coordinator.currentURL != url {
            context.coordinator.load(url: url)
        }
    }

    static func dismantleUIView(_ uiView: UIView, coordinator: Coordinator) {
        coordinator.player?.stop()
        coordinator.player?.drawable = nil
        coordinator.player = nil
    }

    final class Coordinator {
        var player: VLCMediaPlayer?
        var currentURL: URL?

        func load(url: URL) {
            currentURL = url
            let media = VLCMedia(url: url)
            // Tuned for high-bitrate 4K HDR / 100G Remux streams
            media.addOption(":network-caching=8000")
            media.addOption(":file-caching=5000")
            media.addOption(":live-caching=3000")
            media.addOption(":avcodec-hw=any")
            player?.media = media
            player?.play()
        }
    }
}

#elseif os(macOS)
import AppKit

private struct HighBitrateVLCSurface: NSViewRepresentable {
    let url: URL

    func makeCoordinator() -> Coordinator { Coordinator() }

    func makeNSView(context: Context) -> NSView {
        let view = NSView()
        view.wantsLayer = true
        view.layer?.backgroundColor = NSColor.black.cgColor
        let player = VLCMediaPlayer()
        player.drawable = view
        context.coordinator.player = player
        context.coordinator.load(url: url)
        return view
    }

    func updateNSView(_ nsView: NSView, context: Context) {
        if context.coordinator.currentURL != url {
            context.coordinator.load(url: url)
        }
    }

    static func dismantleNSView(_ nsView: NSView, coordinator: Coordinator) {
        coordinator.player?.stop()
        coordinator.player?.drawable = nil
        coordinator.player = nil
    }

    final class Coordinator {
        var player: VLCMediaPlayer?
        var currentURL: URL?

        func load(url: URL) {
            currentURL = url
            let media = VLCMedia(url: url)
            // Tuned for high-bitrate 4K HDR / 100G Remux streams
            media.addOption(":network-caching=8000")
            media.addOption(":file-caching=5000")
            media.addOption(":live-caching=3000")
            media.addOption(":avcodec-hw=any")
            player?.media = media
            player?.play()
        }
    }
}
#endif
#endif

struct BuluskyPlayerSurface: View {
    @ObservedObject var state: BuluskyAppState

    var body: some View {
        VStack(spacing: 6) {
            ZStack(alignment: .topTrailing) {
                if let urlString = state.selectedChannel?.streamUrl,
                   let url = URL(string: urlString) {
                    let route = BuluskyAppleEngineRoute.select(
                        for: url,
                        preferredMode: state.failover.kernelMode.rawValue
                    )
                    Group {
                        #if canImport(VLCKitSPM)
                        if route == .vlcKitCompat {
                            HighBitrateVLCSurface(url: url)
                                .id("\(urlString)-vlc-\(state.failover.kernelMode.rawValue)")
                        } else {
                            VideoPlayer(player: AVPlayer(url: url))
                                .id("\(urlString)-av-\(state.failover.kernelMode.rawValue)")
                        }
                        #else
                        VideoPlayer(player: AVPlayer(url: url))
                            .id("\(urlString)-av-\(state.failover.kernelMode.rawValue)")
                        #endif
                    }

                    Text(route.rawValue)
                        .font(.caption2.weight(.semibold))
                        .foregroundColor(.white.opacity(0.92))
                        .padding(.horizontal, 8)
                        .padding(.vertical, 4)
                        .background(Color.black.opacity(0.55))
                        .clipShape(Capsule())
                        .padding(10)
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

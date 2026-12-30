import Foundation
import SwiftUI

#if canImport(VLCKit)
import VLCKit

private let buluskyDefaultAppleUserAgent = "BuluskyTV/1.0 (Apple)"

private func applyVlcHttpOptions(to media: VLCMedia, headers: [String: String], softDecode: Bool = false, networkCachingMs: Int = 3000) {
    let lowerMap = Dictionary(
        headers.map { ($0.key.lowercased(), $0.value) },
        uniquingKeysWith: { _, latest in latest }
    )
    let ua = lowerMap["user-agent"]?.trimmingCharacters(in: .whitespacesAndNewlines)
    media.addOption(":http-user-agent=\((ua?.isEmpty == false) ? ua! : buluskyDefaultAppleUserAgent)")
    if let referer = lowerMap["referer"]?.trimmingCharacters(in: .whitespacesAndNewlines),
       !referer.isEmpty {
        media.addOption(":http-referrer=\(referer)")
    }
    media.addOption(":network-caching=\(networkCachingMs)")
    media.addOption(":file-caching=5000")
    media.addOption(":live-caching=3000")
    if let auth = lowerMap["authorization"], auth.lowercased().hasPrefix("basic "),
       let decoded = Data(base64Encoded: String(auth.dropFirst(6))),
       let pair = String(data: decoded, encoding: .utf8),
       let colon = pair.firstIndex(of: ":") {
        media.addOption(":http-user=\(String(pair[..<colon]))")
        media.addOption(":http-pwd=\(String(pair[pair.index(after: colon)...]))")
    }
    // Smart decode: hardware first, software on retry (remembered per channel).
    media.addOption(softDecode ? ":avcodec-hw=none" : ":avcodec-hw=any")
}

#if os(iOS) || os(tvOS)
import UIKit

public struct VLCVideoSurfaceView: UIViewRepresentable {
    public let url: URL
    public let httpHeaders: [String: String]
    public var softDecode: Bool = false
    public var networkCachingMs: Int = 3000
    @Binding public var isPlaying: Bool
    public var onError: ((String) -> Void)?
    public var onBufferingChange: ((Bool) -> Void)?

    public init(
        url: URL,
        httpHeaders: [String: String] = [:],
        softDecode: Bool = false,
        networkCachingMs: Int = 3000,
        isPlaying: Binding<Bool> = .constant(true),
        onError: ((String) -> Void)? = nil,
        onBufferingChange: ((Bool) -> Void)? = nil
    ) {
        self.url = url
        self.httpHeaders = httpHeaders
        self.softDecode = softDecode
        self.networkCachingMs = networkCachingMs
        self._isPlaying = isPlaying
        self.onError = onError
        self.onBufferingChange = onBufferingChange
    }

    public func makeCoordinator() -> Coordinator {
        Coordinator(self)
    }

    public func makeUIView(context: Context) -> UIView {
        let view = UIView()
        view.backgroundColor = .black
        let player = VLCMediaPlayer()
        player.drawable = view
        player.delegate = context.coordinator
        context.coordinator.player = player
        context.coordinator.load(url: url, headers: httpHeaders, softDecode: softDecode, networkCachingMs: networkCachingMs, autoPlay: isPlaying)
        return view
    }

    public func updateUIView(_ uiView: UIView, context: Context) {
        context.coordinator.parent = self
        if context.coordinator.currentURL != url || context.coordinator.currentSoftDecode != softDecode {
            context.coordinator.load(url: url, headers: httpHeaders, softDecode: softDecode, networkCachingMs: networkCachingMs, autoPlay: isPlaying)
        } else if isPlaying && context.coordinator.player?.isPlaying == false {
            context.coordinator.player?.play()
        } else if !isPlaying && context.coordinator.player?.isPlaying == true {
            context.coordinator.player?.pause()
        }
    }

    public static func dismantleUIView(_ uiView: UIView, coordinator: Coordinator) {
        coordinator.player?.stop()
        coordinator.player?.drawable = nil
        coordinator.player = nil
    }

    public final class Coordinator: NSObject, VLCMediaPlayerDelegate {
        var parent: VLCVideoSurfaceView
        var player: VLCMediaPlayer?
        var currentURL: URL?
        var currentSoftDecode: Bool = false

        init(_ parent: VLCVideoSurfaceView) {
            self.parent = parent
        }

        func load(url: URL, headers: [String: String], softDecode: Bool = false, networkCachingMs: Int = 3000, autoPlay: Bool) {
            currentURL = url
            currentSoftDecode = softDecode
            guard let media = VLCMedia(url: url) else {
                DispatchQueue.main.async {
                    self.parent.onBufferingChange?(false)
                    self.parent.onError?("播放地址无效，请切换线路重试。")
                }
                return
            }
            applyVlcHttpOptions(to: media, headers: headers, softDecode: softDecode, networkCachingMs: networkCachingMs)
            DispatchQueue.main.async {
                self.parent.onBufferingChange?(true)
            }
            player?.media = media
            if autoPlay {
                player?.play()
            }
        }

        public func mediaPlayerStateChanged(_ newState: VLCMediaPlayerState) {
            DispatchQueue.main.async {
                switch newState {
                case .opening:
                    self.parent.onBufferingChange?(true)
                case .playing, .paused, .stopped:
                    self.parent.onBufferingChange?(false)
                case .error:
                    self.parent.onBufferingChange?(false)
                    self.parent.onError?("播放失败，请稍后重试或切换线路。")
                @unknown default:
                    break
                }
            }
        }
    }
}

#elseif os(macOS)
import AppKit

public struct VLCVideoSurfaceView: NSViewRepresentable {
    public let url: URL
    public let httpHeaders: [String: String]
    public var softDecode: Bool = false
    public var networkCachingMs: Int = 3000
    @Binding public var isPlaying: Bool
    public var onError: ((String) -> Void)?
    public var onBufferingChange: ((Bool) -> Void)?

    public init(
        url: URL,
        httpHeaders: [String: String] = [:],
        softDecode: Bool = false,
        networkCachingMs: Int = 3000,
        isPlaying: Binding<Bool> = .constant(true),
        onError: ((String) -> Void)? = nil,
        onBufferingChange: ((Bool) -> Void)? = nil
    ) {
        self.url = url
        self.httpHeaders = httpHeaders
        self.softDecode = softDecode
        self.networkCachingMs = networkCachingMs
        self._isPlaying = isPlaying
        self.onError = onError
        self.onBufferingChange = onBufferingChange
    }

    public func makeCoordinator() -> Coordinator {
        Coordinator(self)
    }

    public func makeNSView(context: Context) -> NSView {
        let view = NSView()
        view.wantsLayer = true
        view.layer?.backgroundColor = NSColor.black.cgColor
        let player = VLCMediaPlayer()
        player.drawable = view
        player.delegate = context.coordinator
        context.coordinator.player = player
        context.coordinator.load(url: url, headers: httpHeaders, softDecode: softDecode, networkCachingMs: networkCachingMs, autoPlay: isPlaying)
        return view
    }

    public func updateNSView(_ nsView: NSView, context: Context) {
        context.coordinator.parent = self
        if context.coordinator.currentURL != url || context.coordinator.currentSoftDecode != softDecode {
            context.coordinator.load(url: url, headers: httpHeaders, softDecode: softDecode, networkCachingMs: networkCachingMs, autoPlay: isPlaying)
        } else if isPlaying && context.coordinator.player?.isPlaying == false {
            context.coordinator.player?.play()
        } else if !isPlaying && context.coordinator.player?.isPlaying == true {
            context.coordinator.player?.pause()
        }
    }

    public static func dismantleNSView(_ nsView: NSView, coordinator: Coordinator) {
        coordinator.player?.stop()
        coordinator.player?.drawable = nil
        coordinator.player = nil
    }

    public final class Coordinator: NSObject, VLCMediaPlayerDelegate {
        var parent: VLCVideoSurfaceView
        var player: VLCMediaPlayer?
        var currentURL: URL?
        var currentSoftDecode: Bool = false

        init(_ parent: VLCVideoSurfaceView) {
            self.parent = parent
        }

        func load(url: URL, headers: [String: String], softDecode: Bool = false, networkCachingMs: Int = 3000, autoPlay: Bool) {
            currentURL = url
            currentSoftDecode = softDecode
            guard let media = VLCMedia(url: url) else {
                DispatchQueue.main.async {
                    self.parent.onBufferingChange?(false)
                    self.parent.onError?("播放地址无效，请切换线路重试。")
                }
                return
            }
            applyVlcHttpOptions(to: media, headers: headers, softDecode: softDecode, networkCachingMs: networkCachingMs)
            DispatchQueue.main.async {
                self.parent.onBufferingChange?(true)
            }
            player?.media = media
            if autoPlay {
                player?.play()
            }
        }

        public func mediaPlayerStateChanged(_ newState: VLCMediaPlayerState) {
            DispatchQueue.main.async {
                switch newState {
                case .opening:
                    self.parent.onBufferingChange?(true)
                case .playing, .paused, .stopped:
                    self.parent.onBufferingChange?(false)
                case .error:
                    self.parent.onBufferingChange?(false)
                    self.parent.onError?("播放失败，请稍后重试或切换线路。")
                @unknown default:
                    break
                }
            }
        }
    }
}
#endif

public enum BuluskyVLCKitAvailability {
    public static let isAvailable = true
    public static let engineName = "VLCKit 4.0.0-b1 (LGPL 2.1)"
}

#else

public enum BuluskyVLCKitAvailability {
    public static let isAvailable = false
    public static let engineName = "VLCKit unavailable (AVPlayer fallback)"
}

#endif

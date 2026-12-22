import Foundation
import SwiftUI

#if canImport(VLCKit)
import VLCKit

#if os(iOS)
import UIKit

public struct VLCVideoSurfaceView: UIViewRepresentable {
    public let url: URL
    public let httpHeaders: [String: String]
    @Binding public var isPlaying: Bool
    public var onError: ((String) -> Void)?
    public var onBufferingChange: ((Bool) -> Void)?

    public init(
        url: URL,
        httpHeaders: [String: String] = [:],
        isPlaying: Binding<Bool> = .constant(true),
        onError: ((String) -> Void)? = nil,
        onBufferingChange: ((Bool) -> Void)? = nil
    ) {
        self.url = url
        self.httpHeaders = httpHeaders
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
        context.coordinator.load(url: url, headers: httpHeaders, autoPlay: isPlaying)
        return view
    }

    public func updateUIView(_ uiView: UIView, context: Context) {
        context.coordinator.parent = self
        if context.coordinator.currentURL != url {
            context.coordinator.load(url: url, headers: httpHeaders, autoPlay: isPlaying)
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

        init(_ parent: VLCVideoSurfaceView) {
            self.parent = parent
        }

        func load(url: URL, headers: [String: String], autoPlay: Bool) {
            currentURL = url
            guard let media = VLCMedia(url: url) else {
                DispatchQueue.main.async {
                    self.parent.onBufferingChange?(false)
                    self.parent.onError?("Invalid media URL for VLCKit")
                }
                return
            }
            if let ua = headers["User-Agent"] ?? headers["user-agent"] {
                media.addOption(":http-user-agent=\(ua)")
            }
            if let referer = headers["Referer"] ?? headers["referer"] {
                media.addOption(":http-referrer=\(referer)")
            }
            media.addOption(":network-caching=8000")
            media.addOption(":file-caching=5000")
            media.addOption(":live-caching=3000")
            media.addOption(":avcodec-hw=any")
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
                case .opening, .buffering:
                    self.parent.onBufferingChange?(true)
                case .playing, .paused, .stopped, .ended:
                    self.parent.onBufferingChange?(false)
                case .error:
                    self.parent.onBufferingChange?(false)
                    self.parent.onError?("VLCKit playback error")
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
    @Binding public var isPlaying: Bool
    public var onError: ((String) -> Void)?
    public var onBufferingChange: ((Bool) -> Void)?

    public init(
        url: URL,
        httpHeaders: [String: String] = [:],
        isPlaying: Binding<Bool> = .constant(true),
        onError: ((String) -> Void)? = nil,
        onBufferingChange: ((Bool) -> Void)? = nil
    ) {
        self.url = url
        self.httpHeaders = httpHeaders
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
        context.coordinator.load(url: url, headers: httpHeaders, autoPlay: isPlaying)
        return view
    }

    public func updateNSView(_ nsView: NSView, context: Context) {
        context.coordinator.parent = self
        if context.coordinator.currentURL != url {
            context.coordinator.load(url: url, headers: httpHeaders, autoPlay: isPlaying)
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

        init(_ parent: VLCVideoSurfaceView) {
            self.parent = parent
        }

        func load(url: URL, headers: [String: String], autoPlay: Bool) {
            currentURL = url
            guard let media = VLCMedia(url: url) else {
                DispatchQueue.main.async {
                    self.parent.onBufferingChange?(false)
                    self.parent.onError?("Invalid media URL for VLCKit")
                }
                return
            }
            if let ua = headers["User-Agent"] ?? headers["user-agent"] {
                media.addOption(":http-user-agent=\(ua)")
            }
            if let referer = headers["Referer"] ?? headers["referer"] {
                media.addOption(":http-referrer=\(referer)")
            }
            media.addOption(":network-caching=8000")
            media.addOption(":file-caching=5000")
            media.addOption(":live-caching=3000")
            media.addOption(":avcodec-hw=any")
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
                case .opening, .buffering:
                    self.parent.onBufferingChange?(true)
                case .playing, .paused, .stopped, .ended:
                    self.parent.onBufferingChange?(false)
                case .error:
                    self.parent.onBufferingChange?(false)
                    self.parent.onError?("VLCKit playback error")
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

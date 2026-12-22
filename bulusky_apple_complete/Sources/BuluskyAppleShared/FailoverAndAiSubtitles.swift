import Foundation
import SwiftUI

public enum PlaybackKernelMode: String, CaseIterable, Identifiable {
    case auto = "自动双核"
    case nativeOnly = "原生 AVPlayer"
    case ffmpegOnly = "FFmpeg / KSME"
    public var id: String { rawValue }
}

public struct FailoverDecision: Equatable {
    public let action: String
    public let kernel: String
    public let targetUrl: String
    public let reason: String
}

@MainActor
public final class AutoFailoverCoordinator: ObservableObject {
    @Published public var kernelMode: PlaybackKernelMode = .auto
    @Published public private(set) var activeKernel: String = "native"
    @Published public private(set) var activeUrl: String = ""
    @Published public private(set) var lastReason: String = ""
    private var sourceUrls: [String] = []
    private var currentIndex: Int = 0
    private var nativeRetries: Int = 0
    private let maxNativeRetries: Int = 2

    public init() {}

    public func configure(primary: String, backups: [String] = []) {
        sourceUrls = ([primary] + backups).filter { !$0.trimmingCharacters(in: .whitespaces).isEmpty }
        currentIndex = 0
        nativeRetries = 0
        activeKernel = (kernelMode == .ffmpegOnly) ? "ffmpeg_vlc" : "native"
        activeUrl = sourceUrls.first ?? ""
        lastReason = ""
    }

    public func recordFailure(decoderUnsupported: Bool = false) -> FailoverDecision {
        guard !sourceUrls.isEmpty else {
            let d = FailoverDecision(action: "give_up", kernel: activeKernel, targetUrl: "", reason: "没有可用的播放源。")
            lastReason = d.reason
            return d
        }
        if kernelMode == .auto && decoderUnsupported && activeKernel == "native" {
            activeKernel = "ffmpeg_vlc"
            let d = FailoverDecision(action: "switch_ffmpeg", kernel: activeKernel, targetUrl: activeUrl, reason: "原生解码不支持，已自动切至 FFmpeg 内核。")
            lastReason = d.reason
            return d
        }
        if activeKernel == "native" && nativeRetries < maxNativeRetries {
            nativeRetries += 1
            let d = FailoverDecision(action: "retry_native", kernel: activeKernel, targetUrl: activeUrl, reason: "原生内核重试（\(nativeRetries)/\(maxNativeRetries)）。")
            lastReason = d.reason
            return d
        }
        if kernelMode == .auto && activeKernel == "native" {
            activeKernel = "ffmpeg_vlc"
            let d = FailoverDecision(action: "switch_ffmpeg", kernel: activeKernel, targetUrl: activeUrl, reason: "原生重试失败，已自动切至 FFmpeg 内核。")
            lastReason = d.reason
            return d
        }
        if currentIndex + 1 < sourceUrls.count {
            currentIndex += 1
            nativeRetries = 0
            activeKernel = (kernelMode == .ffmpegOnly) ? "ffmpeg_vlc" : "native"
            activeUrl = sourceUrls[currentIndex]
            let d = FailoverDecision(action: "switch_backup", kernel: activeKernel, targetUrl: activeUrl, reason: "已自动切换至备用源 #\(currentIndex + 1)。")
            lastReason = d.reason
            return d
        }
        let d = FailoverDecision(action: "give_up", kernel: activeKernel, targetUrl: activeUrl, reason: "所有内核与备用源均失败。")
        lastReason = d.reason
        return d
    }
}

public struct SubtitleCue: Identifiable, Equatable {
    public let id = UUID()
    public let text: String
    public let translatedText: String?
    public init(text: String, translatedText: String? = nil) {
        self.text = text
        self.translatedText = translatedText
    }
}

@MainActor
public final class AiSubtitleController: ObservableObject {
    @Published public var isEnabled: Bool = false
    @Published public var endpointUrl: String = ""
    @Published public var targetLanguage: String = "zh-CN"
    @Published public var activeCue: SubtitleCue?
    @Published public var statusNote: String = "未配置本地 Whisper / ASR 服务"
    public init() {}
    public func pushCue(text: String, translatedText: String? = nil) {
        activeCue = SubtitleCue(text: text, translatedText: translatedText)
    }
    public func clear() { activeCue = nil }
}

public struct LiveSubtitleOverlayView: View {
    @ObservedObject var controller: AiSubtitleController
    public init(controller: AiSubtitleController) { self.controller = controller }
    public var body: some View {
        if controller.isEnabled, let cue = controller.activeCue {
            VStack(spacing: 4) {
                Text(cue.translatedText ?? cue.text).font(.callout.weight(.semibold)).foregroundStyle(.white)
                if cue.translatedText != nil {
                    Text(cue.text).font(.caption2).foregroundStyle(.white.opacity(0.8))
                }
            }
            .padding(.horizontal, 12).padding(.vertical, 6)
            .background(.black.opacity(0.72)).clipShape(RoundedRectangle(cornerRadius: 8))
            .padding(.bottom, 10)
        }
    }
}

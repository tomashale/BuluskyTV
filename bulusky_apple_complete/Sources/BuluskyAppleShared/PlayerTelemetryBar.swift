import BuluskyCore
import SwiftUI

public struct PlayerTelemetryBar: View {
    @ObservedObject public var adapter: AVPlayerAdapter

    public init(adapter: AVPlayerAdapter) {
        self.adapter = adapter
    }

    public var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack(spacing: 12) {
                telemetryPill(title: "分辨率", value: adapter.telemetry.resolutionLabel)
                telemetryPill(
                    title: "码率",
                    value: adapter.telemetry.observedBitrateMbps > 0
                        ? String(format: "%.1f Mbps", adapter.telemetry.observedBitrateMbps)
                        : "--"
                )
                telemetryPill(
                    title: "帧率",
                    value: adapter.telemetry.nominalFps > 0
                        ? String(format: "%.0f fps", adapter.telemetry.nominalFps)
                        : "--"
                )
                telemetryPill(title: "掉帧", value: "\(adapter.telemetry.droppedVideoFrames)")
                telemetryPill(
                    title: "缓冲",
                    value: adapter.telemetry.isBuffering
                        ? "缓冲中"
                        : String(format: "%.1fs", adapter.telemetry.bufferedSeconds)
                )
                if adapter.telemetry.reconnectAttempt > 0 {
                    telemetryPill(title: "重连", value: "#\(adapter.telemetry.reconnectAttempt)")
                }
            }

            HStack(spacing: 10) {
                Button {
                    adapter.seekBy(seconds: -15)
                } label: {
                    Label("-15s", systemImage: "gobackward.15")
                }
                .buttonStyle(.bordered)

                Button {
                    adapter.seekBy(seconds: 15)
                } label: {
                    Label("+15s", systemImage: "goforward.15")
                }
                .buttonStyle(.bordered)

                Spacer()

                if !adapter.audioTracks.isEmpty {
                    Menu("音轨") {
                        ForEach(adapter.audioTracks) { track in
                            Button {
                                adapter.selectAudioTrack(id: track.id)
                            } label: {
                                Label(
                                    track.displayName,
                                    systemImage: adapter.selectedAudioTrackId == track.id ? "checkmark" : ""
                                )
                            }
                        }
                    }
                    .buttonStyle(.bordered)
                }

                if !adapter.subtitleTracks.isEmpty {
                    Menu(BuluskyL10n.t("subtitles")) {
                        Button("关闭字幕") {
                            adapter.selectSubtitleTrack(id: nil)
                        }
                        ForEach(adapter.subtitleTracks) { track in
                            Button {
                                adapter.selectSubtitleTrack(id: track.id)
                            } label: {
                                Label(
                                    track.displayName,
                                    systemImage: adapter.selectedSubtitleTrackId == track.id ? "checkmark" : ""
                                )
                            }
                        }
                    }
                    .buttonStyle(.bordered)
                }
            }
            .font(.caption)
        }
        .padding(10)
        .background(BuluskyTheme.card)
        .clipShape(RoundedRectangle(cornerRadius: 10))
    }

    private func telemetryPill(title: String, value: String) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(title)
                .font(.caption2)
                .foregroundStyle(.secondary)
            Text(value)
                .font(.caption.monospacedDigit().weight(.medium))
                .foregroundStyle(.primary)
        }
    }
}

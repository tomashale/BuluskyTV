import BuluskyCore
import SwiftUI

public struct VersionAndUpdateCard: View {
    public let device: DeviceVersionInfo
    public let releaseNotesSummary: String
    @State private var checkMessage: String = "点击下方按钮检查版本更新"

    public init(
        device: DeviceVersionInfo,
        releaseNotesSummary: String = "当前版本包含实时遥测、音轨字幕切换、指数退避重连、脱敏回调与密码自助修改/恢复码重置。"
    ) {
        self.device = device
        self.releaseNotesSummary = releaseNotesSummary
    }

    public var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack {
                Text("版本信息与在线升级")
                    .font(.headline)
                Spacer()
                Text("v\(device.appVersionName) (\(device.appVersionCode))")
                    .font(.caption.monospacedDigit())
                    .padding(.horizontal, 8)
                    .padding(.vertical, 3)
                    .background(BuluskyTheme.accent.opacity(0.2))
                    .foregroundStyle(BuluskyTheme.accent)
                    .clipShape(Capsule())
            }

            HStack(spacing: 14) {
                Label("系统 \(device.osVersion)", systemImage: "cpu")
                Label("架构 \(device.architecture)", systemImage: "memorychip")
                Label(device.platform.rawValue, systemImage: "display")
            }
            .font(.caption)
            .foregroundStyle(.secondary)

            Text(releaseNotesSummary)
                .font(.caption)
                .foregroundStyle(.primary)

            HStack {
                Text(checkMessage)
                    .font(.caption2)
                    .foregroundStyle(.secondary)
                Spacer()
                Button("检查更新") {
                    checkMessage = (device.platform == .ios || device.platform == .ipados)
                        ? "已就绪：正式包通过 App Store / TestFlight 获取更新。"
                        : "已就绪：macOS 支持 App Store 或 Developer ID + Sparkle 更新。"
                }
                .font(.caption)
                .buttonStyle(.bordered)
            }
        }
        .padding()
        .background(BuluskyTheme.card)
        .clipShape(RoundedRectangle(cornerRadius: 12))
    }
}

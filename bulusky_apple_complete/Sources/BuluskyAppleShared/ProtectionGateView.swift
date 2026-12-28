import BuluskyCore
import SwiftUI

private enum GateMode: String, CaseIterable, Identifiable {
    case unlock
    case change
    case reset

    var id: String { rawValue }
}

public struct ProtectionGateView: View {
    public let category: ChannelCategory
    public let hasExistingPassword: Bool
    public let onUnlock: (String) -> Bool
    public let onChangePassword: (_ current: String, _ new: String, _ confirm: String) -> (Bool, String, String?)
    public let onResetPassword: (_ recoveryCode: String, _ new: String, _ confirm: String) -> (Bool, String, String?)
    public let onDisableOverseasProtection: ((String) -> (Bool, String))?

    @State private var mode: GateMode = .unlock
    @State private var passwordInput = ""
    @State private var currentPassword = ""
    @State private var recoveryCodeInput = ""
    @State private var newPassword = ""
    @State private var confirmPassword = ""
    @State private var issuedRecoveryCode: String?
    @State private var feedbackText: String?
    @State private var isError = false

    public init(
        category: ChannelCategory,
        hasExistingPassword: Bool = true,
        onUnlock: @escaping (String) -> Bool,
        onChangePassword: @escaping (_ current: String, _ new: String, _ confirm: String) -> (Bool, String, String?),
        onResetPassword: @escaping (_ recoveryCode: String, _ new: String, _ confirm: String) -> (Bool, String, String?),
        onDisableOverseasProtection: ((String) -> (Bool, String))? = nil
    ) {
        self.category = category
        self.hasExistingPassword = hasExistingPassword
        self.onUnlock = onUnlock
        self.onChangePassword = onChangePassword
        self.onResetPassword = onResetPassword
        self.onDisableOverseasProtection = onDisableOverseasProtection
        _mode = State(initialValue: hasExistingPassword ? .unlock : .change)
    }

    public var body: some View {
        ScrollView {
            VStack(spacing: 14) {
                Image(systemName: headerIcon)
                    .font(.system(size: 40))
                    .foregroundStyle(mode == .unlock ? BuluskyTheme.warningOrange : BuluskyTheme.accent)

                Text(titleText)
                    .font(.headline)

                Text("密码与重置恢复码均仅以哈希形式保存在系统钥匙串，不会明文存储或写入日志。")
                    .font(.caption)
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.center)
                    .frame(maxWidth: 320)

                Picker("操作模式", selection: $mode) {
                    Text("验证解锁").tag(GateMode.unlock)
                    Text(hasExistingPassword ? "修改密码" : "设置密码").tag(GateMode.change)
                    if hasExistingPassword {
                        Text("忘记密码").tag(GateMode.reset)
                    }
                }
                .pickerStyle(.segmented)
                .frame(maxWidth: 300)
                .onChange(of: mode) { _, _ in
                    feedbackText = nil
                    isError = false
                }

                switch mode {
                case .unlock:
                    VStack(spacing: 10) {
                        SecureField("请输入解锁密码", text: $passwordInput)
                            .buluskyRoundedTextField()
                            .frame(maxWidth: 260)

                        Button("验证解锁") {
                            if onUnlock(passwordInput) {
                                feedbackText = nil
                                isError = false
                                passwordInput = ""
                            } else {
                                isError = true
                                feedbackText = hasExistingPassword ? "密码错误，可切换至「修改密码」或「忘记密码」。" : "尚未设置密码，请先切换到「设置密码」。"
                            }
                        }
                        .buttonStyle(.borderedProminent)

                        if category == .overseas, let onDisableOverseasProtection {
                            Button("关闭海外频道密码保护") {
                                let res = onDisableOverseasProtection(passwordInput)
                                isError = !res.0
                                feedbackText = res.1
                                if res.0 { passwordInput = "" }
                            }
                            .font(.caption)
                            .buttonStyle(.bordered)
                        }
                    }

                case .change:
                    VStack(spacing: 10) {
                        if hasExistingPassword {
                            SecureField("原密码", text: $currentPassword)
                                .buluskyRoundedTextField()
                                .frame(maxWidth: 260)
                        }
                        SecureField("新密码（至少 4 位）", text: $newPassword)
                            .buluskyRoundedTextField()
                            .frame(maxWidth: 260)
                        SecureField("确认新密码", text: $confirmPassword)
                            .buluskyRoundedTextField()
                            .frame(maxWidth: 260)

                        Button(hasExistingPassword ? "保存新密码" : "创建保护密码") {
                            let res = onChangePassword(currentPassword, newPassword, confirmPassword)
                            isError = !res.0
                            feedbackText = res.1
                            if res.0 {
                                issuedRecoveryCode = res.2
                                currentPassword = ""
                                newPassword = ""
                                confirmPassword = ""
                                mode = .unlock
                            }
                        }
                        .buttonStyle(.borderedProminent)
                    }

                case .reset:
                    VStack(spacing: 10) {
                        TextField("输入 8 位恢复码（如 XXXX-XXXX）", text: $recoveryCodeInput)
                            .buluskyRoundedTextField()
                            .frame(maxWidth: 260)
                        SecureField("新密码（至少 4 位）", text: $newPassword)
                            .buluskyRoundedTextField()
                            .frame(maxWidth: 260)
                        SecureField("确认新密码", text: $confirmPassword)
                            .buluskyRoundedTextField()
                            .frame(maxWidth: 260)

                        Button("验证恢复码并重置") {
                            let res = onResetPassword(recoveryCodeInput, newPassword, confirmPassword)
                            isError = !res.0
                            feedbackText = res.1
                            if res.0 {
                                issuedRecoveryCode = res.2
                                recoveryCodeInput = ""
                                newPassword = ""
                                confirmPassword = ""
                                mode = .unlock
                            }
                        }
                        .buttonStyle(.borderedProminent)
                    }
                }

                if let issuedRecoveryCode {
                    VStack(spacing: 6) {
                        Text("请立即保存新的一次性重置恢复码：")
                            .font(.caption.bold())
                            .foregroundStyle(BuluskyTheme.dolbyGold)
                        Text(issuedRecoveryCode)
                            .font(.title3.monospaced().bold())
                            .buluskyTextSelectionEnabled()
                    }
                    .padding(12)
                    .background(BuluskyTheme.card)
                    .clipShape(RoundedRectangle(cornerRadius: 10))
                }

                if let feedbackText {
                    Text(feedbackText)
                        .font(.caption)
                        .foregroundStyle(isError ? Color.red : BuluskyTheme.hdrGreen)
                        .multilineTextAlignment(.center)
                        .frame(maxWidth: 300)
                }
            }
            .padding(24)
            .frame(maxWidth: .infinity)
        }
        .background(BuluskyTheme.surface)
    }

    private var headerIcon: String {
        switch mode {
        case .unlock: return "lock.shield.fill"
        case .change: return "key.fill"
        case .reset: return "arrow.counterclockwise.circle.fill"
        }
    }

    private var titleText: String {
        switch mode {
        case .unlock:
            return "\(category.displayName)受密码保护"
        case .change:
            return hasExistingPassword ? "修改\(category.displayName)密码" : "首次设置\(category.displayName)密码"
        case .reset:
            return "重置\(category.displayName)密码"
        }
    }
}

extension View {
    @ViewBuilder
    func buluskyRoundedTextField() -> some View {
        #if os(tvOS)
        self
            .textFieldStyle(.plain)
            .padding(.horizontal, 14)
            .padding(.vertical, 10)
            .background(Color.white.opacity(0.10), in: RoundedRectangle(cornerRadius: 10, style: .continuous))
        #else
        self.textFieldStyle(.roundedBorder)
        #endif
    }

    @ViewBuilder
    func buluskyTextSelectionEnabled() -> some View {
        #if os(tvOS)
        self
        #else
        self.textSelection(.enabled)
        #endif
    }
}

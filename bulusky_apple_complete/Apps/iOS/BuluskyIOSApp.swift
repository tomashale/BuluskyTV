import AVKit
import BuluskyAppleShared
import BuluskyCore
import SwiftUI

#if os(iOS)
struct AirPlayButton: UIViewRepresentable {
    func makeUIView(context: Context) -> AVRoutePickerView {
        let picker = AVRoutePickerView()
        picker.activeTintColor = .systemBlue
        picker.tintColor = .white
        return picker
    }
    func updateUIView(_ uiView: AVRoutePickerView, context: Context) {}
}
#endif

@main
struct BuluskyIOSApp: App {
    @StateObject private var state = BuluskyAppState()

    var body: some Scene {
        WindowGroup {
            IOSRootView()
                .environmentObject(state)
                .preferredColorScheme(.dark)
        }
    }
}

struct IOSRootView: View {
    @EnvironmentObject private var state: BuluskyAppState
    @State private var showImportSheet = false
    @State private var showQrSheet = false
    private let capability = AVPlayerAdapter.probeCapability(for: .ios)

    var body: some View {
        TabView {
            IOSHomeTab(capability: capability, onOpenImport: { showImportSheet = true }, onOpenQr: { showQrSheet = true })
                .tabItem { Label("首页", systemImage: "house.fill") }

            IOSLiveTab()
                .tabItem { Label("直播", systemImage: "play.tv.fill") }

            IOSSubscriptionsTab(onOpenImport: { showImportSheet = true }, onOpenQr: { showQrSheet = true })
                .tabItem { Label("订阅", systemImage: "list.bullet.rectangle") }

            IOSDiagnosticsTab(capability: capability)
                .tabItem { Label("诊断", systemImage: "waveform.path.ecg") }
        }
        .tint(BuluskyTheme.accent)
        .sheet(isPresented: $showImportSheet) {
            IOSImportSheet()
        }
        .sheet(isPresented: $showQrSheet) {
            IOSQrPairSheet()
        }
    }
}

private struct IOSHomeTab: View {
    @EnvironmentObject private var state: BuluskyAppState
    let capability: AppleMediaCapabilityReport
    let onOpenImport: () -> Void
    let onOpenQr: () -> Void

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 16) {
                    VStack(alignment: .leading, spacing: 8) {
                        HStack {
                            Text("设备播放能力")
                                .font(.headline)
                            Spacer()
                            HdrBadgeView(label: capability.eligibleForHDRPlayback ? "HDR 就绪" : "SDR 回退", isDolbyVision: false)
                        }
                        Text(capability.note)
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }
                    .padding()
                    .background(BuluskyTheme.card)
                    .clipShape(RoundedRectangle(cornerRadius: 14))

                    VStack(alignment: .leading, spacing: 10) {
                        Text("Dolby Vision 模式").font(.headline)
                        Picker("Dolby Vision", selection: $state.dolbyVisionMode) {
                            ForEach(DolbyVisionMode.allCases, id: \.self) { mode in
                                Text(mode.rawValue.uppercased()).tag(mode)
                            }
                        }
                        .pickerStyle(.segmented)
                        Picker("默认画质", selection: $state.qualityPreset) {
                            ForEach(QualityPreset.allCases) { preset in
                                Text(preset.rawValue).tag(preset)
                            }
                        }
                    }
                    .padding()
                    .background(BuluskyTheme.card)
                    .clipShape(RoundedRectangle(cornerRadius: 14))

                    HStack(spacing: 12) {
                        Button(action: onOpenImport) {
                            Label("导入 M3U", systemImage: "plus.circle.fill")
                                .frame(maxWidth: .infinity)
                        }
                        .buttonStyle(.borderedProminent)

                        Button(action: onOpenQr) {
                            Label("扫码配电视", systemImage: "qrcode.viewfinder")
                                .frame(maxWidth: .infinity)
                        }
                        .buttonStyle(.bordered)
                    }

                    VersionAndUpdateCard(device: AppleDeviceDetector.detect(for: .ios))

                    if !state.recentChannelKeys.isEmpty {
                        VStack(alignment: .leading, spacing: 8) {
                            Text("最近观看").font(.headline)
                            Text("已记录 \(state.recentChannelKeys.count) 条播放历史")
                                .font(.caption)
                                .foregroundStyle(.secondary)
                        }
                        .padding()
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .background(BuluskyTheme.card)
                        .clipShape(RoundedRectangle(cornerRadius: 14))
                    }
                }
                .padding()
            }
            .background(BuluskyTheme.surface)
            .navigationTitle("bulusky TV")
        }
    }
}

private struct IOSLiveTab: View {
    @EnvironmentObject private var state: BuluskyAppState

    var body: some View {
        NavigationStack {
            VStack(spacing: 0) {
                ZStack(alignment: .topTrailing) {
                    VideoPlayer(player: state.playerAdapter.player)
                        .frame(height: 220)
                        .background(Color.black)
                    #if os(iOS)
                    AirPlayButton()
                        .frame(width: 34, height: 34)
                        .padding(10)
                    #endif
                }

                PlayerTelemetryBar(adapter: state.playerAdapter)
                    .padding(.horizontal, 8)
                    .padding(.top, 6)

                if let err = state.playerAdapter.lastError {
                    Text(err)
                        .font(.caption)
                        .foregroundStyle(BuluskyTheme.warningOrange)
                        .padding(.horizontal)
                        .padding(.vertical, 6)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .background(BuluskyTheme.card)
                }

                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 8) {
                        ForEach(ChannelCategory.allCases, id: \.self) { category in
                            Button {
                                state.selectedCategory = category
                            } label: {
                                Label(category.displayName, systemImage: category.systemImage)
                                    .font(.caption)
                                    .padding(.horizontal, 12)
                                    .padding(.vertical, 7)
                                    .background(state.selectedCategory == category ? BuluskyTheme.accent : BuluskyTheme.card)
                                    .foregroundStyle(.white)
                                    .clipShape(Capsule())
                            }
                        }
                    }
                    .padding()
                }

                if state.isCategoryLocked(state.selectedCategory) {
                    ProtectionGateView(
                        category: state.selectedCategory,
                        hasExistingPassword: state.hasProtectionPassword(category: state.selectedCategory),
                        onUnlock: { pwd in
                            state.verifyUnlock(category: state.selectedCategory, inputPassword: pwd)
                        },
                        onChangePassword: { current, newPwd, confirm in
                            state.changeProtectionPassword(
                                category: state.selectedCategory,
                                currentPassword: current,
                                newPassword: newPwd,
                                confirmPassword: confirm
                            )
                        },
                        onResetPassword: { recoveryCode, newPwd, confirm in
                            state.resetProtectionPassword(
                                category: state.selectedCategory,
                                recoveryCode: recoveryCode,
                                newPassword: newPwd,
                                confirmPassword: confirm
                            )
                        },
                        onDisableOverseasProtection: state.selectedCategory == .overseas ? { pwd in
                            state.setOverseasProtection(enabled: false, verificationPassword: pwd)
                        } : nil
                    )
                } else {
                    List(state.filteredChannels) { channel in
                        Button {
                            state.playChannel(channel)
                        } label: {
                            HStack {
                                VStack(alignment: .leading, spacing: 3) {
                                    Text(channel.name).foregroundStyle(.primary)
                                    if let fmt = channel.detectedFormat {
                                        Text(fmt.uppercased()).font(.caption2).foregroundStyle(.secondary)
                                    }
                                }
                                Spacer()
                                Button {
                                    state.toggleFavorite(channel)
                                } label: {
                                    Image(systemName: state.favoriteKeys.contains(channel.channelKey) ? "star.fill" : "star")
                                        .foregroundStyle(BuluskyTheme.dolbyGold)
                                }
                                .buttonStyle(.plain)
                            }
                        }
                    }
                    .listStyle(.plain)
                }
            }
            .background(BuluskyTheme.surface)
            .navigationTitle("直播")
            .navigationBarTitleDisplayMode(.inline)
            .searchable(text: $state.searchText, prompt: "搜索频道")
            .onDisappear { state.playerAdapter.stopAndRelease() }
        }
    }
}

private struct IOSSubscriptionsTab: View {
    @EnvironmentObject private var state: BuluskyAppState
    let onOpenImport: () -> Void
    let onOpenQr: () -> Void

    var body: some View {
        NavigationStack {
            List {
                Section("订阅操作") {
                    Button("导入 M3U / M3U8 文本", systemImage: "doc.badge.plus", action: onOpenImport)
                    Button("扫码向 Android TV 推送配置", systemImage: "qrcode.viewfinder", action: onOpenQr)
                }
                if let report = state.lastImportReport {
                    Section("最近导入报告") {
                        LabeledContent("识别格式", value: report.detectedFormat)
                        LabeledContent("解析成功", value: "\(report.parsedChannels)")
                        LabeledContent("跳过异常", value: "\(report.skippedInvalid)")
                        LabeledContent("重复条目", value: "\(report.duplicateCount)")
                    }
                }
            }
            .navigationTitle("订阅管理")
        }
    }
}

private struct IOSDiagnosticsTab: View {
    @EnvironmentObject private var state: BuluskyAppState
    let capability: AppleMediaCapabilityReport

    var body: some View {
        NavigationStack {
            List {
                Section("播放能力（如实检测）") {
                    LabeledContent("HDR 可用性", value: capability.eligibleForHDRPlayback ? "符合条件" : "SDR 回退")
                    LabeledContent("Dolby Vision 模式", value: state.dolbyVisionMode.rawValue.uppercased())
                    Text(capability.note).font(.caption).foregroundStyle(.secondary)
                }
                Section("本地诊断日志（已脱敏）") {
                    if state.diagnosticLogs.isEmpty {
                        Text("暂无异常日志").foregroundStyle(.secondary)
                    } else {
                        ForEach(state.diagnosticLogs, id: \.self) { line in
                            Text(line).font(.caption)
                        }
                    }
                }
            }
            .navigationTitle("AI 诊断")
        }
    }
}

private struct IOSImportSheet: View {
    @EnvironmentObject private var state: BuluskyAppState
    @Environment(\.dismiss) private var dismiss
    @State private var rawM3u = ""

    var body: some View {
        NavigationStack {
            VStack(spacing: 12) {
                TextEditor(text: $rawM3u)
                    .font(.caption.monospaced())
                    .padding(8)
                    .background(BuluskyTheme.card)
                    .clipShape(RoundedRectangle(cornerRadius: 10))
                Button("解析并导入") {
                    state.importM3uText(rawM3u)
                    dismiss()
                }
                .buttonStyle(.borderedProminent)
                .disabled(rawM3u.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
            }
            .padding()
            .navigationTitle("导入 M3U 订阅")
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("关闭") { dismiss() }
                }
            }
        }
    }
}

private struct IOSQrPairSheet: View {
    @Environment(\.dismiss) private var dismiss
    @State private var pairCode = ""

    var body: some View {
        NavigationStack {
            Form {
                Section("六位配对码（无摄像头备选）") {
                    TextField("输入电视显示的 6 位配对码", text: $pairCode)
                        .keyboardType(.numberPad)
                }
                Section("说明") {
                    Text("正式构建需接入 AVFoundation 相机扫码与局域网/中继双向加密令牌校验。")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
            }
            .navigationTitle("扫码配对电视")
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("完成") { dismiss() }
                }
            }
        }
    }
}

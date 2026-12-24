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
    @StateObject private var vodStore = VodSourceStore()

    var body: some Scene {
        WindowGroup {
            IOSRootView()
                .environmentObject(state)
                .environmentObject(vodStore)
                .preferredColorScheme(.dark)
        }
    }
}

struct IOSRootView: View {
    @EnvironmentObject private var state: BuluskyAppState
    @EnvironmentObject private var vodStore: VodSourceStore
    @State private var showImportSheet = false
    @State private var showQrSheet = false
    private let capability = AVPlayerAdapter.probeCapability(for: .ios)

    var body: some View {
        TabView {
            IOSLiveTab(onOpenImport: { showImportSheet = true }, onOpenQr: { showQrSheet = true })
                .tabItem { Label("直播", systemImage: "play.tv.fill") }

            NavigationStack {
                VodHubView(store: vodStore)
            }
            .tabItem { Label("点播", systemImage: "film.stack.fill") }

            IOSSourcesTab(onOpenImport: { showImportSheet = true }, onOpenQr: { showQrSheet = true })
                .tabItem { Label("线路", systemImage: "list.bullet.rectangle") }

            IOSSettingsTab(capability: capability)
                .tabItem { Label("设置", systemImage: "gearshape.fill") }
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

private struct IOSLiveTab: View {
    @EnvironmentObject private var state: BuluskyAppState
    let onOpenImport: () -> Void
    let onOpenQr: () -> Void

    var body: some View {
        NavigationStack {
            VStack(spacing: 0) {
                ZStack(alignment: .topTrailing) {
                    BuluskyPlayerSurface(state: state)
                        .frame(height: 220)
                        .background(Color.black)
                    #if os(iOS)
                    AirPlayButton()
                        .frame(width: 34, height: 34)
                        .padding(10)
                    #endif
                }

                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 8) {
                        Button {
                            state.selectAllChannels()
                        } label: {
                            Label("全部频道", systemImage: "square.grid.2x2")
                                .font(.caption.weight(.medium))
                                .padding(.horizontal, 12)
                                .padding(.vertical, 7)
                                .background(state.showAllChannels ? BuluskyTheme.accent : BuluskyTheme.card)
                                .foregroundStyle(.white)
                                .clipShape(Capsule())
                        }
                        .buttonStyle(.plain)

                        ForEach(state.visibleCategories, id: \.self) { category in
                            let selected = !state.showAllChannels && state.selectedCategory == category
                            Button {
                                state.selectCategory(category)
                            } label: {
                                Label(category.displayName, systemImage: category.systemImage)
                                    .font(.caption.weight(.medium))
                                    .padding(.horizontal, 12)
                                    .padding(.vertical, 7)
                                    .background(selected ? BuluskyTheme.accent : BuluskyTheme.card)
                                    .foregroundStyle(.white)
                                    .clipShape(Capsule())
                            }
                            .buttonStyle(.plain)
                        }
                    }
                    .padding(.horizontal)
                    .padding(.vertical, 10)
                }

                if state.channels.isEmpty {
                    VStack(spacing: 14) {
                        Image(systemName: "tv.and.mediabox")
                            .font(.system(size: 42, weight: .light))
                            .foregroundStyle(.secondary)
                        Text("尚未导入直播源")
                            .font(.headline)
                        Text("支持 M3U / M3U8 订阅链接、文本粘贴或局域网扫码推送。")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                            .multilineTextAlignment(.center)
                        HStack(spacing: 12) {
                            Button(action: onOpenImport) {
                                Label("导入订阅", systemImage: "plus.circle.fill")
                            }
                            .buttonStyle(.borderedProminent)

                            Button(action: onOpenQr) {
                                Label("扫码配电视", systemImage: "qrcode.viewfinder")
                            }
                            .buttonStyle(.bordered)
                        }
                    }
                    .padding(28)
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                } else if !state.showAllChannels && state.isCategoryLocked(state.selectedCategory) {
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
                            HStack(spacing: 12) {
                                VStack(alignment: .leading, spacing: 3) {
                                    Text(channel.name)
                                        .font(.body.weight(state.selectedChannel?.id == channel.id ? .semibold : .regular))
                                        .foregroundStyle(state.selectedChannel?.id == channel.id ? BuluskyTheme.accent : .primary)
                                    if let grp = channel.rawGroup, !grp.isEmpty {
                                        Text(grp)
                                            .font(.caption2)
                                            .foregroundStyle(.secondary)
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
            .toolbar {
                ToolbarItem(placement: .primaryAction) {
                    Button(action: onOpenImport) {
                        Image(systemName: "plus.circle")
                    }
                }
            }
            .searchable(text: $state.searchText, prompt: "搜索频道")
            .onDisappear { state.playerAdapter.stopAndRelease() }
        }
    }
}

private struct IOSSourcesTab: View {
    @EnvironmentObject private var state: BuluskyAppState
    @EnvironmentObject private var vodStore: VodSourceStore
    let onOpenImport: () -> Void
    let onOpenQr: () -> Void

    var body: some View {
        NavigationStack {
            List {
                Section("直播源") {
                    Button("导入 M3U 链接或列表文本", systemImage: "doc.badge.plus", action: onOpenImport)
                    Button("扫码向电视推送配置", systemImage: "qrcode.viewfinder", action: onOpenQr)
                    LabeledContent("已加载频道", value: "\(state.channels.count)")
                }

                Section("点播线路") {
                    NavigationLink {
                        VodSourceManagerView(store: vodStore)
                    } label: {
                        HStack {
                            Label("管理点播源", systemImage: "film.stack")
                            Spacer()
                            Text("\(vodStore.enabledSourcesSorted.count) 条启用")
                                .font(.caption)
                                .foregroundStyle(.secondary)
                        }
                    }
                }
            }
            .navigationTitle("线路与源")
        }
    }
}

private struct IOSSettingsTab: View {
    @EnvironmentObject private var state: BuluskyAppState
    let capability: AppleMediaCapabilityReport

    var body: some View {
        NavigationStack {
            List {
                Section("播放偏好") {
                    Picker("默认画质", selection: $state.qualityPreset) {
                        ForEach(QualityPreset.allCases) { preset in
                            Text(preset.rawValue).tag(preset)
                        }
                    }
                    Picker("Dolby Vision 模式", selection: $state.dolbyVisionMode) {
                        ForEach(DolbyVisionMode.allCases, id: \.self) { mode in
                            Text(mode.rawValue.uppercased()).tag(mode)
                        }
                    }
                }

                Section("高级") {
                    NavigationLink {
                        IOSAdvancedDiagnosticsView(capability: capability)
                    } label: {
                        Label("高级与诊断", systemImage: "wrench.and.screwdriver")
                    }
                }

                Section("关于") {
                    LabeledContent("应用名称", value: "Bulusky TV")
                    LabeledContent(
                        "版本号",
                        value: Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "1.2.0"
                    )
                }
            }
            .navigationTitle("设置")
        }
    }
}

private struct IOSAdvancedDiagnosticsView: View {
    @EnvironmentObject private var state: BuluskyAppState
    let capability: AppleMediaCapabilityReport

    var body: some View {
        List {
            Section("实时播放遥测") {
                PlayerTelemetryBar(adapter: state.playerAdapter)
            }
            Section("设备播放能力（如实检测）") {
                HStack {
                    Text("HDR 状态")
                    Spacer()
                    HdrBadgeView(
                        label: capability.eligibleForHDRPlayback ? "HDR 就绪" : "SDR 回退",
                        isDolbyVision: false
                    )
                }
                LabeledContent("Dolby Vision 模式", value: state.dolbyVisionMode.rawValue.uppercased())
                Text(capability.note).font(.caption).foregroundStyle(.secondary)
            }
            if let report = state.lastImportReport {
                Section("最近导入报告") {
                    LabeledContent("识别格式", value: report.detectedFormat)
                    LabeledContent("解析成功", value: "\(report.parsedChannels)")
                    LabeledContent("跳过异常", value: "\(report.skippedInvalid)")
                    LabeledContent("重复条目", value: "\(report.duplicateCount)")
                }
            }
            Section("版本与更新") {
                VersionAndUpdateCard(device: AppleDeviceDetector.detect(for: .ios))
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
        .navigationTitle("高级与诊断")
    }
}

private struct IOSImportSheet: View {
    @EnvironmentObject private var state: BuluskyAppState
    @Environment(\.dismiss) private var dismiss
    @State private var rawM3u = ""

    var body: some View {
        NavigationStack {
            VStack(alignment: .leading, spacing: 12) {
                Text("粘贴单个 M3U/M3U8 订阅链接（http/https）或完整列表文本：")
                    .font(.caption)
                    .foregroundStyle(.secondary)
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
                .frame(maxWidth: .infinity)
                .disabled(rawM3u.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
            }
            .padding()
            .navigationTitle("导入直播订阅")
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
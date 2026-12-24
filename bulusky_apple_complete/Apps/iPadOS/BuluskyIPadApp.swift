import AVKit
import BuluskyAppleShared
import BuluskyCore
import SwiftUI

@main
struct BuluskyIPadApp: App {
    @StateObject private var state = BuluskyAppState()
    @StateObject private var vodStore = VodSourceStore()

    var body: some Scene {
        WindowGroup {
            IPadWorkspaceView()
                .environmentObject(state)
                .environmentObject(vodStore)
                .preferredColorScheme(.dark)
        }
    }
}

struct IPadWorkspaceView: View {
    @EnvironmentObject private var state: BuluskyAppState
    @EnvironmentObject private var vodStore: VodSourceStore
    @State private var columnVisibility: NavigationSplitViewVisibility = .all
    @State private var showImportSheet = false
    @State private var showVodSheet = false
    @State private var showSettingsSheet = false
    private let capability = AVPlayerAdapter.probeCapability(for: .ipados)

    var body: some View {
        NavigationSplitView(columnVisibility: $columnVisibility) {
            List {
                Section("频道分类") {
                    Button {
                        state.selectAllChannels()
                    } label: {
                        HStack {
                            Label("全部频道", systemImage: "square.grid.2x2")
                            Spacer()
                            if state.showAllChannels {
                                Image(systemName: "checkmark").foregroundStyle(BuluskyTheme.accent)
                            }
                        }
                    }
                    .buttonStyle(.plain)

                    ForEach(state.visibleCategories, id: \.self) { category in
                        Button {
                            state.selectCategory(category)
                        } label: {
                            HStack {
                                Label(category.displayName, systemImage: category.systemImage)
                                Spacer()
                                if !state.showAllChannels && state.selectedCategory == category {
                                    Image(systemName: "checkmark").foregroundStyle(BuluskyTheme.accent)
                                }
                            }
                        }
                        .buttonStyle(.plain)
                    }
                }

                Section("点播与管理") {
                    Button { showVodSheet = true } label: {
                        Label("点播片库", systemImage: "film.stack.fill")
                    }
                    .buttonStyle(.plain)
                    Button { showImportSheet = true } label: {
                        Label("导入直播订阅", systemImage: "doc.badge.plus")
                    }
                    .buttonStyle(.plain)
                    Button { showSettingsSheet = true } label: {
                        Label("设置与诊断", systemImage: "gearshape.fill")
                    }
                    .buttonStyle(.plain)
                }

                Section("统计") {
                    LabeledContent("收藏频道", value: "\(state.favoriteKeys.count)")
                    LabeledContent("最近播放", value: "\(state.recentChannelKeys.count)")
                }
            }
            .navigationTitle("Bulusky TV")
        } content: {
            Group {
                if !state.showAllChannels && state.isCategoryLocked(state.selectedCategory) {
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
                            VStack(alignment: .leading, spacing: 4) {
                                HStack {
                                    Text(channel.name).font(.body.weight(.medium))
                                    Spacer()
                                    if state.favoriteKeys.contains(channel.channelKey) {
                                        Image(systemName: "star.fill").foregroundStyle(BuluskyTheme.dolbyGold)
                                    }
                                }
                                if let grp = channel.rawGroup, !grp.isEmpty {
                                    Text(grp).font(.caption2).foregroundStyle(.secondary)
                                }
                            }
                            .padding(.vertical, 2)
                        }
                    }
                }
            }
            .navigationTitle(state.showAllChannels ? "全部频道" : state.selectedCategory.displayName)
            .searchable(text: $state.searchText, prompt: "搜索频道")
        } detail: {
            VStack(alignment: .leading, spacing: 14) {
                BuluskyPlayerSurface(state: state)
                    .frame(maxWidth: .infinity, minHeight: 340)
                    .clipShape(RoundedRectangle(cornerRadius: 12))

                HStack(spacing: 12) {
                    Text(state.selectedChannel?.name ?? "请选择频道播放")
                        .font(.title3.bold())
                        .lineLimit(1)
                    Spacer()
                    HdrBadgeView(
                        label: capability.eligibleForHDRPlayback ? "HDR 就绪" : "SDR",
                        isDolbyVision: false
                    )
                }

                HStack(spacing: 10) {
                    Button { state.stepChannel(offset: -1) } label: {
                        Label("上一台", systemImage: "chevron.up")
                    }
                    .buttonStyle(.bordered)

                    Button { state.stepChannel(offset: 1) } label: {
                        Label("下一台", systemImage: "chevron.down")
                    }
                    .buttonStyle(.bordered)

                    Spacer(minLength: 8)

                    Menu {
                        Picker("画质", selection: $state.qualityPreset) {
                            ForEach(QualityPreset.allCases) { p in
                                Text(p.rawValue).tag(p)
                            }
                        }
                    } label: {
                        Label(state.qualityPreset.rawValue, systemImage: "slider.horizontal.3")
                    }
                    .buttonStyle(.bordered)

                    Menu {
                        Picker("DV 模式", selection: $state.dolbyVisionMode) {
                            ForEach(DolbyVisionMode.allCases, id: \.self) { mode in
                                Text(mode.rawValue.uppercased()).tag(mode)
                            }
                        }
                    } label: {
                        Text("DV: \(state.dolbyVisionMode.rawValue.uppercased())")
                    }
                    .buttonStyle(.bordered)
                }

                Spacer()
            }
            .padding()
            .background(BuluskyTheme.surface)
            .navigationTitle("播放")
            .navigationBarTitleDisplayMode(.inline)
        }
        .sheet(isPresented: $showVodSheet) {
            NavigationStack {
                VodHubView(store: vodStore)
                    .toolbar {
                        ToolbarItem(placement: .cancellationAction) {
                            Button("关闭") { showVodSheet = false }
                        }
                    }
            }
        }
        .sheet(isPresented: $showImportSheet) {
            IPadImportSheet()
        }
        .sheet(isPresented: $showSettingsSheet) {
            IPadSettingsSheet(capability: capability)
        }
    }
}

private struct IPadImportSheet: View {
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

private struct IPadSettingsSheet: View {
    @EnvironmentObject private var state: BuluskyAppState
    @Environment(\.dismiss) private var dismiss
    let capability: AppleMediaCapabilityReport

    var body: some View {
        NavigationStack {
            List {
                Section("实时播放遥测") {
                    PlayerTelemetryBar(adapter: state.playerAdapter)
                }
                Section("设备播放能力") {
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
                    VersionAndUpdateCard(device: AppleDeviceDetector.detect(for: .ipados))
                }
                Section("本地诊断日志") {
                    if state.diagnosticLogs.isEmpty {
                        Text("暂无异常日志").foregroundStyle(.secondary)
                    } else {
                        ForEach(state.diagnosticLogs, id: \.self) { line in
                            Text(line).font(.caption)
                        }
                    }
                }
            }
            .navigationTitle("设置与诊断")
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("完成") { dismiss() }
                }
            }
        }
    }
}
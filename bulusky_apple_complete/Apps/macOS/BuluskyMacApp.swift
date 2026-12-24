import AVKit
import BuluskyAppleShared
import BuluskyCore
import SwiftUI
import UniformTypeIdentifiers

@main
struct BuluskyMacApp: App {
    @StateObject private var state = BuluskyAppState()
    @StateObject private var vodStore = VodSourceStore()

    var body: some Scene {
        WindowGroup("Bulusky TV") {
            MacWorkspaceView()
                .environmentObject(state)
                .environmentObject(vodStore)
                .frame(minWidth: 1040, minHeight: 640)
                .preferredColorScheme(.dark)
        }
        .commands {
            CommandMenu("播放") {
                Button("播放 / 暂停") {
                    if state.playerAdapter.player.rate == 0 {
                        state.playerAdapter.player.play()
                    } else {
                        state.playerAdapter.player.pause()
                    }
                }
                .keyboardShortcut(.space, modifiers: [])

                Button("上一频道") { state.stepChannel(offset: -1) }
                    .keyboardShortcut(.upArrow, modifiers: [])

                Button("下一频道") { state.stepChannel(offset: 1) }
                    .keyboardShortcut(.downArrow, modifiers: [])
            }
        }

        Settings {
            MacSettingsView()
                .environmentObject(state)
                .environmentObject(vodStore)
        }
    }
}

struct MacWorkspaceView: View {
    @EnvironmentObject private var state: BuluskyAppState
    @EnvironmentObject private var vodStore: VodSourceStore
    @State private var showInspector = false
    @State private var showVodSheet = false
    @State private var isDropTargeted = false
    private let capability = AVPlayerAdapter.probeCapability(for: .macos)

    var body: some View {
        NavigationSplitView {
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

                Section("点播") {
                    Button {
                        showVodSheet = true
                    } label: {
                        Label("点播片库", systemImage: "film.stack.fill")
                    }
                    .buttonStyle(.plain)
                }
            }
            .navigationTitle("分类")
            .frame(minWidth: 190)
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
                    Table(state.filteredChannels) {
                        TableColumn("频道") { ch in
                            Text(ch.name)
                        }
                        TableColumn("格式") { ch in
                            Text((ch.detectedFormat ?? "-").uppercased())
                                .foregroundStyle(.secondary)
                        }
                        .width(72)
                        TableColumn("收藏") { ch in
                            Button {
                                state.toggleFavorite(ch)
                            } label: {
                                Image(systemName: state.favoriteKeys.contains(ch.channelKey) ? "star.fill" : "star")
                                    .foregroundStyle(BuluskyTheme.dolbyGold)
                            }
                            .buttonStyle(.borderless)
                        }
                        .width(44)
                    }
                    .contextMenu(forSelectionType: Channel.ID.self) { ids in
                        if let first = ids.first,
                           let ch = state.filteredChannels.first(where: { $0.id == first }) {
                            Button("播放频道") { state.playChannel(ch) }
                            Button("切换收藏") { state.toggleFavorite(ch) }
                        }
                    } primaryAction: { ids in
                        if let first = ids.first,
                           let ch = state.filteredChannels.first(where: { $0.id == first }) {
                            state.playChannel(ch)
                        }
                    }
                }
            }
            .navigationTitle(state.showAllChannels ? "全部频道" : state.selectedCategory.displayName)
            .searchable(text: $state.searchText, prompt: "Cmd+F 搜索频道")
            .frame(minWidth: 280)
        } detail: {
            VStack(alignment: .leading, spacing: 10) {
                BuluskyPlayerSurface(state: state)
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                    .clipShape(RoundedRectangle(cornerRadius: 10))
                    .overlay(
                        RoundedRectangle(cornerRadius: 10)
                            .stroke(isDropTargeted ? BuluskyTheme.accent : .clear, lineWidth: 2)
                    )

                HStack(spacing: 12) {
                    Text(state.selectedChannel?.name ?? "拖入 M3U / 字幕 / 媒体文件开始播放")
                        .font(.callout.weight(.medium))
                    Spacer()
                    HdrBadgeView(
                        label: capability.eligibleForHDRPlayback ? "HDR 就绪" : "SDR",
                        isDolbyVision: false
                    )
                    Picker("DV", selection: $state.dolbyVisionMode) {
                        ForEach(DolbyVisionMode.allCases, id: \.self) { mode in
                            Text(mode.rawValue.uppercased()).tag(mode)
                        }
                    }
                    .frame(width: 140)
                }
            }
            .padding(14)
            .background(BuluskyTheme.surface)
            .onDrop(of: [UTType.fileURL], isTargeted: $isDropTargeted) { providers in
                handleFileDrop(providers)
            }
            .toolbar {
                ToolbarItem {
                    Button {
                        showInspector.toggle()
                    } label: {
                        Label("诊断面板", systemImage: "sidebar.right")
                    }
                }
            }
            .inspector(isPresented: $showInspector) {
                Form {
                    Section("实时播放遥测") {
                        PlayerTelemetryBar(adapter: state.playerAdapter)
                    }
                    Section("播放能力") {
                        Text(capability.note).font(.caption).foregroundStyle(.secondary)
                    }
                    Section("本地诊断日志") {
                        if state.diagnosticLogs.isEmpty {
                            Text("暂无记录").foregroundStyle(.secondary)
                        } else {
                            ForEach(state.diagnosticLogs, id: \.self) { log in
                                Text(log).font(.caption2)
                            }
                        }
                    }
                }
                .inspectorColumnWidth(min: 240, ideal: 280)
            }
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
            .frame(minWidth: 760, minHeight: 540)
        }
    }

    private func handleFileDrop(_ providers: [NSItemProvider]) -> Bool {
        for provider in providers {
            provider.loadItem(forTypeIdentifier: UTType.fileURL.identifier, options: nil) { item, _ in
                guard let data = item as? Data,
                      let url = URL(dataRepresentation: data, relativeTo: nil),
                      let content = try? String(contentsOf: url, encoding: .utf8) else { return }
                Task { @MainActor in
                    state.importM3uText(content)
                }
            }
        }
        return true
    }
}

private struct MacSettingsView: View {
    @EnvironmentObject private var state: BuluskyAppState
    @EnvironmentObject private var vodStore: VodSourceStore

    var body: some View {
        TabView {
            Form {
                Picker("默认画质", selection: $state.qualityPreset) {
                    ForEach(QualityPreset.allCases) { preset in
                        Text(preset.rawValue).tag(preset)
                    }
                }
                Picker("Dolby Vision", selection: $state.dolbyVisionMode) {
                    ForEach(DolbyVisionMode.allCases, id: \.self) { mode in
                        Text(mode.rawValue.uppercased()).tag(mode)
                    }
                }
                VersionAndUpdateCard(device: AppleDeviceDetector.detect(for: .macos))
            }
            .padding(20)
            .tabItem { Label("通用", systemImage: "gearshape") }

            VodSourceManagerView(store: vodStore)
                .tabItem { Label("点播源", systemImage: "film.stack") }
        }
        .frame(width: 540, height: 420)
    }
}
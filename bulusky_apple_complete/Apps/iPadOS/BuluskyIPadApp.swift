import AVKit
import BuluskyAppleShared
import BuluskyCore
import SwiftUI

@main
struct BuluskyIPadApp: App {
    @StateObject private var state = BuluskyAppState()

    var body: some Scene {
        WindowGroup {
            IPadWorkspaceView()
                .environmentObject(state)
                .preferredColorScheme(.dark)
        }
    }
}

struct IPadWorkspaceView: View {
    @EnvironmentObject private var state: BuluskyAppState
    @State private var columnVisibility: NavigationSplitViewVisibility = .all
    private let capability = AVPlayerAdapter.probeCapability(for: .ipados)

    var body: some View {
        NavigationSplitView(columnVisibility: $columnVisibility) {
            List {
                Section("频道分类") {
                    ForEach(ChannelCategory.allCases, id: \.self) { category in
                        Button {
                            state.selectedCategory = category
                        } label: {
                            HStack {
                                Label(category.displayName, systemImage: category.systemImage)
                                Spacer()
                                if state.selectedCategory == category {
                                    Image(systemName: "checkmark").foregroundStyle(BuluskyTheme.accent)
                                }
                            }
                        }
                        .buttonStyle(.plain)
                    }
                }
                Section("快捷入口") {
                    LabeledContent("收藏频道", value: "\(state.favoriteKeys.count)")
                    LabeledContent("最近播放", value: "\(state.recentChannelKeys.count)")
                }
            }
            .navigationTitle("bulusky TV")
        } content: {
            Group {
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
                            VStack(alignment: .leading, spacing: 4) {
                                HStack {
                                    Text(channel.name).font(.body.weight(.medium))
                                    Spacer()
                                    if state.favoriteKeys.contains(channel.channelKey) {
                                        Image(systemName: "star.fill").foregroundStyle(BuluskyTheme.dolbyGold)
                                    }
                                }
                                HStack(spacing: 8) {
                                    if let fmt = channel.detectedFormat {
                                        Text(fmt.uppercased()).font(.caption2).foregroundStyle(.secondary)
                                    }
                                    if let grp = channel.rawGroup {
                                        Text(grp).font(.caption2).foregroundStyle(.secondary)
                                    }
                                }
                            }
                            .padding(.vertical, 2)
                        }
                    }
                }
            }
            .navigationTitle(state.selectedCategory.displayName)
            .searchable(text: $state.searchText, prompt: "筛选当前分类")
        } detail: {
            VStack(alignment: .leading, spacing: 14) {
                VideoPlayer(player: state.playerAdapter.player)
                    .frame(maxWidth: .infinity, minHeight: 340)
                    .clipShape(RoundedRectangle(cornerRadius: 12))

                PlayerTelemetryBar(adapter: state.playerAdapter)

                HStack(spacing: 12) {
                    VStack(alignment: .leading, spacing: 4) {
                        Text(state.selectedChannel?.name ?? "请选择频道播放")
                            .font(.title3.bold())
                        Text(capability.note)
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }
                    Spacer()
                    HdrBadgeView(
                        label: capability.eligibleForHDRPlayback ? "HDR 就绪" : "SDR",
                        isDolbyVision: false
                    )
                }

                HStack(spacing: 12) {
                    Button { state.stepChannel(offset: -1) } label: {
                        Label("上一台", systemImage: "chevron.up")
                    }
                    .buttonStyle(.bordered)

                    Button { state.stepChannel(offset: 1) } label: {
                        Label("下一台", systemImage: "chevron.down")
                    }
                    .buttonStyle(.bordered)

                    Spacer()

                    Picker("画质", selection: $state.qualityPreset) {
                        ForEach(QualityPreset.allCases) { p in
                            Text(p.rawValue).tag(p)
                        }
                    }
                    .frame(width: 140)

                    Picker("DV", selection: $state.dolbyVisionMode) {
                        ForEach(DolbyVisionMode.allCases, id: \.self) { mode in
                            Text(mode.rawValue.uppercased()).tag(mode)
                        }
                    }
                    .pickerStyle(.segmented)
                    .frame(width: 210)
                }

                if let err = state.playerAdapter.lastError {
                    Text(err)
                        .font(.caption)
                        .foregroundStyle(BuluskyTheme.warningOrange)
                        .padding(10)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .background(BuluskyTheme.card)
                        .clipShape(RoundedRectangle(cornerRadius: 8))
                }

                VersionAndUpdateCard(device: AppleDeviceDetector.detect(for: .ipados))

                Spacer()
            }
            .padding()
            .background(BuluskyTheme.surface)
            .navigationTitle("播放与节目详情")
            .navigationBarTitleDisplayMode(.inline)
        }
    }
}

import Foundation
import BuluskyCore
import SwiftUI
import AVKit
#if !os(tvOS)
import UniformTypeIdentifiers
#endif

/// Layout class per form factor: iPhone = phone, iPad/macOS = desktop,
/// tvOS = tv (remote focus, far-distance type).
public enum BuluskyFormFactor {
    case phone
    case desktop
    case tv

    public var gridMinimum: CGFloat {
        switch self {
        case .phone: return 104
        case .desktop: return 150
        case .tv: return 230
        }
    }

    public var pagePadding: CGFloat {
        switch self {
        case .phone: return 14
        case .desktop: return 20
        case .tv: return 64
        }
    }
}

// MARK: - Mount manager: 8-kind icon switch, one form, list below

public struct BuluskyMountManagerView: View {
    @ObservedObject var state: BuluskyAppState
    var formFactor: BuluskyFormFactor = .phone

    @State private var kind: BuluskyMountKind = .webdav
    @State private var name = ""
    @State private var address = ""
    @State private var username = ""
    @State private var password = ""
    @State private var verifyCert = true
    @State private var editingId: UUID?
    @State private var localBookmark: Data?
    @State private var localPath = ""
    @State private var statusText = ""
    @State private var isWorking = false
    @State private var showFolderPicker = false
    /// "kind-<raw>" / "name" / "save": restore targets after edit, delete
    /// and save (disabled/removed controls otherwise drop focus).
    @FocusState private var mountFocus: String?

    public init(state: BuluskyAppState, formFactor: BuluskyFormFactor = .phone) {
        self.state = state
        self.formFactor = formFactor
    }

    public var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 18) {
                NavigationLink {
                    LanSyncView(state: state)
                } label: {
                    Label("扫码同步（局域网）", systemImage: "qrcode.viewfinder")
                        .font(.headline)
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 12)
                }
                .buttonStyle(.borderedProminent)
                .buluskyFocusSection()

                kindGrid
                formSection
                if !statusText.isEmpty {
                    Text(statusText)
                        .font(.callout)
                        .foregroundStyle(.secondary)
                }
                mountListSection
            }
            .padding(formFactor.pagePadding)
        }
        .background(BuluskyAmbientBackground())
        .navigationTitle("影视库与网盘")
        #if !os(tvOS)
        .fileImporter(
            isPresented: $showFolderPicker,
            allowedContentTypes: [.folder],
            allowsMultipleSelection: false
        ) { result in
            handleFolderPick(result)
        }
        #endif
    }

    private var kindGrid: some View {
        LazyVGrid(
            columns: Array(repeating: GridItem(.flexible(), spacing: 10), count: 4),
            spacing: 10
        ) {
            ForEach(BuluskyMountKind.allCases) { item in
                let selected = kind == item
                Button {
                    selectKind(item)
                } label: {
                    VStack(spacing: 6) {
                        Text(item.monogram)
                            .font(.callout.weight(.bold))
                            .lineLimit(1)
                            .minimumScaleFactor(0.7)
                            .frame(width: 44, height: 38)
                            .background(
                                selected ? BuluskyTheme.accent : BuluskyTheme.accent.opacity(0.16),
                                in: RoundedRectangle(cornerRadius: 11, style: .continuous)
                            )
                            .foregroundStyle(selected ? Color.black : BuluskyTheme.accent)
                        Text(item.displayName)
                            .font(.caption.weight(selected ? .semibold : .regular))
                            .lineLimit(1)
                            .minimumScaleFactor(0.8)
                    }
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 10)
                    .buluskyTvFocus(cornerRadius: 14, enabled: formFactor == .tv)
                    .background(
                        selected ? BuluskyTheme.accent.opacity(0.20) : Color.clear,
                        in: RoundedRectangle(cornerRadius: 14, style: .continuous)
                    )
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .focused($mountFocus, equals: "kind-\(item.rawValue)")
                .accessibilityLabel(item.displayName)
            }
        }
        .buluskyFocusSection()
    }

    @ViewBuilder
    private var formSection: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text(editingId == nil ? "添加\(kind.displayName)挂载" : "编辑\(kind.displayName)挂载")
                .font(.headline)
            Text(kind.hint)
                .font(.caption)
                .foregroundStyle(.secondary)

            TextField("名称（可选）", text: $name)
                .buluskyRoundedTextField()
                .focused($mountFocus, equals: "name")

            if kind == .local {
                #if os(tvOS)
                Text("Apple TV 无法选择本地文件夹，请改用 WebDAV 或其他网络挂载。")
                    .font(.callout)
                    .foregroundStyle(.secondary)
                #else
                HStack(spacing: 12) {
                    Button {
                        showFolderPicker = true
                    } label: {
                        Label("选择文件夹", systemImage: "folder.badge.plus")
                    }
                    .buttonStyle(.bordered)
                    Text(localPath.isEmpty ? "尚未选择" : localPath)
                        .font(.caption)
                        .foregroundStyle(.secondary)
                        .lineLimit(2)
                }
                #endif
            } else if kind == .smb {
                TextField("主机地址", text: $address)
                    .buluskyRoundedTextField()
                    .autocorrectionDisabled(true)
                    .disabled(true)
                Text("SMB 尚未接通，当前不能保存。")
                    .font(.callout.weight(.semibold))
                    .foregroundStyle(BuluskyTheme.warningOrange)
            } else {
                TextField(kind.addressPlaceholder, text: $address)
                    .buluskyRoundedTextField()
                    .autocorrectionDisabled(true)
                TextField("账号", text: $username)
                    .buluskyRoundedTextField()
                    .autocorrectionDisabled(true)
                SecureField(
                    kind.passwordOptional ? "密码（可不填）" : "密码",
                    text: $password
                )
                .buluskyRoundedTextField()
                if editingId != nil {
                    Text("密码已加密保存在钥匙串，留空表示不修改。")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
                if kind == .ugreen || address.lowercased().hasPrefix("https://") {
                    Toggle("校验服务器证书", isOn: $verifyCert)
                    Text("自签证书登录失败时可关闭，只对这一挂载生效。")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
            }

            HStack(spacing: 12) {
                Button(isWorking ? "正在连接…" : (editingId == nil ? "保存并扫描" : "保存修改")) {
                    Task { await save() }
                }
                .buttonStyle(.borderedProminent)
                .focused($mountFocus, equals: "save")
                .disabled(isWorking || !canSave)
                if editingId != nil {
                    Button("取消编辑") { resetForm() }
                        .buttonStyle(.bordered)
                        .disabled(isWorking)
                }
            }
        }
        .padding(16)
        .buluskyGlassCard(cornerRadius: 18)
        .buluskyFocusSection()
    }

    private var canSave: Bool {
        switch kind {
        case .smb:
            return false
        case .local:
            #if os(tvOS)
            return false
            #else
            return localBookmark != nil || !localPath.isEmpty
            #endif
        default:
            return !address.trimmingCharacters(in: .whitespaces).isEmpty
        }
    }

    @ViewBuilder
    private var mountListSection: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack {
                Text("已挂载")
                    .font(.headline)
                Spacer()
                if !state.mounts.isEmpty {
                    Button("重新扫描全部") {
                        state.libraryStore.manualRefresh(state: state)
                    }
                    .buttonStyle(.bordered)
                }
            }
            if state.mounts.isEmpty {
                Text("暂无挂载。选择上方类型填写地址后保存，影视库会自动扫描。")
                    .font(.callout)
                    .foregroundStyle(.secondary)
            } else {
                ForEach(BuluskyMountKind.allCases) { groupKind in
                    let group = state.mounts.filter { $0.kind == groupKind }
                    if !group.isEmpty {
                        Text(groupKind.displayName)
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(.secondary)
                        ForEach(group) { mount in
                            mountRow(mount)
                        }
                    }
                }
            }
        }
        .buluskyFocusSection()
    }

    private func mountRow(_ mount: BuluskyMountConfig) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack(spacing: 10) {
                Image(systemName: mount.kind.systemImage)
                    .foregroundStyle(BuluskyTheme.accent)
                VStack(alignment: .leading, spacing: 2) {
                    Text(mount.displayName)
                        .font(.body.weight(.medium))
                        .lineLimit(1)
                    Text(mount.redactedAddress)
                        .font(.caption)
                        .foregroundStyle(.secondary)
                        .lineLimit(1)
                }
                Spacer()
                Toggle("", isOn: Binding(
                    get: { mount.enabled },
                    set: { state.setMountEnabled(id: mount.id, enabled: $0) }
                ))
                .labelsHidden()
                .accessibilityLabel(mount.enabled ? "停用挂载" : "启用挂载")
            }
            HStack(spacing: 14) {
                Button { beginEdit(mount) } label: {
                    Text("编辑").padding(.horizontal, 10).padding(.vertical, 6)
                        .buluskyTvFocus(cornerRadius: 10, enabled: formFactor == .tv)
                }
                Button {
                    state.libraryStore.manualRefresh(state: state, mountId: mount.id)
                } label: {
                    Text("重新扫描").padding(.horizontal, 10).padding(.vertical, 6)
                        .buluskyTvFocus(cornerRadius: 10, enabled: formFactor == .tv)
                }
                .disabled(!mount.enabled)
                Spacer()
                Button(role: .destructive) {
                    if editingId == mount.id { resetForm() }
                    state.removeMount(id: mount.id)
                    statusText = "已删除挂载「\(mount.displayName)」。"
                    // Focused row was removed; land on its kind tile.
                    mountFocus = "kind-\(mount.kind.rawValue)"
                } label: {
                    Label("删除", systemImage: "trash")
                        .padding(.horizontal, 10).padding(.vertical, 6)
                        .buluskyTvFocus(cornerRadius: 10, enabled: formFactor == .tv)
                }
            }
            .font(.callout)
            .buttonStyle(.plain)
        }
        .padding(14)
        .buluskyGlassCard(cornerRadius: 16)
    }

    private func selectKind(_ newKind: BuluskyMountKind) {
        // Switching type while editing leaves edit mode and starts a fresh
        // add form for the new kind (same single-form position).
        if editingId != nil { resetForm() }
        kind = newKind
        statusText = ""
    }

    private func beginEdit(_ mount: BuluskyMountConfig) {
        editingId = mount.id
        kind = mount.kind
        name = mount.name
        address = mount.address
        username = mount.username
        password = ""
        verifyCert = mount.verifyCert
        localBookmark = mount.localBookmark
        localPath = mount.localPath
        statusText = ""
        if formFactor == .tv {
            Task { @MainActor in
                try? await Task.sleep(nanoseconds: 120_000_000)
                mountFocus = "name"
            }
        }
    }

    private func resetForm() {
        editingId = nil
        name = ""
        address = ""
        username = ""
        password = ""
        verifyCert = true
        localBookmark = nil
        localPath = ""
    }

    #if !os(tvOS)
    private func handleFolderPick(_ result: Result<[URL], Error>) {
        switch result {
        case .success(let urls):
            guard let url = urls.first else { return }
            let accessing = url.startAccessingSecurityScopedResource()
            defer { if accessing { url.stopAccessingSecurityScopedResource() } }
            #if os(macOS)
            let options: URL.BookmarkCreationOptions = [.withSecurityScope]
            #else
            let options: URL.BookmarkCreationOptions = []
            #endif
            do {
                localBookmark = try url.bookmarkData(
                    options: options, includingResourceValuesForKeys: nil, relativeTo: nil
                )
                localPath = url.path
                if name.isEmpty { name = url.lastPathComponent }
                statusText = ""
            } catch {
                statusText = "无法保存文件夹授权，请重新选择。"
                BuluskyCrashLog.record(category: "local-bookmark", error: error)
            }
        case .failure(let error):
            statusText = "选择文件夹失败，请重试。"
            BuluskyCrashLog.record(category: "local-picker", error: error)
        }
    }
    #endif

    /// Real save path per kind: media servers must log in first, WebDAV must
    /// answer a listing, local must resolve its bookmark. Nothing is saved
    /// on failure.
    private func save() async {
        isWorking = true
        defer {
            isWorking = false
            // Disabling the focused save button dropped focus; restore it
            // (or the kind tile when the form reset made save disabled).
            if formFactor == .tv && mountFocus == nil {
                let target = canSave ? "save" : "kind-\(kind.rawValue)"
                Task { @MainActor in
                    try? await Task.sleep(nanoseconds: 120_000_000)
                    if mountFocus == nil { mountFocus = target }
                }
            }
        }
        var mount = BuluskyMountConfig(
            id: editingId ?? UUID(),
            name: name.trimmingCharacters(in: .whitespaces),
            kind: kind,
            address: kind.normalizedAddress(address),
            username: username.trimmingCharacters(in: .whitespaces),
            verifyCert: verifyCert,
            enabled: true,
            userId: editingId.flatMap { id in
                state.mounts.first(where: { $0.id == id })?.userId
            } ?? "",
            localBookmark: localBookmark,
            localPath: localPath
        )
        if let editingId,
           let existing = state.mounts.first(where: { $0.id == editingId }) {
            mount.enabled = existing.enabled
        }
        let effectivePassword = password.isEmpty
            ? (editingId.map { id in
                state.mounts.first(where: { $0.id == id })
                    .map { state.mountPassword(for: $0) } ?? ""
              } ?? "")
            : password
        do {
            var token = ""
            switch kind {
            case .emby, .jellyfin, .fnos, .ugreen, .zspace:
                let login = try await BuluskyMediaServerClient.login(
                    mount: mount, password: effectivePassword
                )
                token = login.token
                mount.userId = login.userId
            case .webdav:
                guard let url = URL(string: mount.address) else {
                    throw BuluskyMountError.message("WebDAV 地址无效。")
                }
                _ = try await WebDavClient.listDirectory(
                    url: url, username: mount.username,
                    password: effectivePassword, verifyCert: mount.verifyCert
                )
            case .local:
                guard BuluskyLibraryStore.resolveLocalRoot(mount: mount) != nil else {
                    throw BuluskyMountError.message("本地文件夹授权已失效，请重新选择文件夹。")
                }
            case .smb:
                throw BuluskyMountError.message("SMB 尚未接通，当前不能保存。")
            }
            guard state.saveMount(mount, password: password) else {
                statusText = "密码保存到钥匙串失败，未保存挂载。"
                return
            }
            if !token.isEmpty {
                state.saveMountToken(id: mount.id, token: token)
            }
            statusText = "已保存挂载「\(mount.displayName)」，正在扫描影视库。"
            resetForm()
            state.libraryStore.manualRefresh(state: state, mountId: mount.id)
        } catch {
            statusText = "保存失败：\(BuluskyChineseError.message(for: error))"
            BuluskyCrashLog.record(category: "mount-save", error: error)
        }
    }
}

// MARK: - Library wall (cache-first, stable focus while scanning)

public struct BuluskyLibraryView: View {
    @ObservedObject var state: BuluskyAppState
    @ObservedObject var store: BuluskyLibraryStore
    @EnvironmentObject private var vodStore: VodSourceStore
    var formFactor: BuluskyFormFactor = .phone

    @State private var selectedItem: AppleLibraryItem?
    @FocusState private var focusedId: String?
    @State private var previewItem: AppleLibraryItem?
    @State private var previewTask: Task<Void, Never>?
    @State private var didInitialFocus = false
    @FocusState private var chromeFocused: Bool

    public init(state: BuluskyAppState, formFactor: BuluskyFormFactor = .phone) {
        self.state = state
        self.store = state.libraryStore
        self.formFactor = formFactor
    }

    private var enabledIds: Set<UUID> {
        Set(state.mounts.filter(\.enabled).map(\.id))
    }

    private var items: [AppleLibraryItem] {
        store.visibleItems(enabledMountIds: enabledIds)
    }

    private var focusedItem: AppleLibraryItem? {
        if let focusedId, let hit = items.first(where: { $0.id == focusedId }) {
            return hit
        }
        return previewItem ?? items.first
    }

    public var body: some View {
        ScrollViewReader { proxy in
            ScrollView {
                VStack(alignment: .leading, spacing: 14) {
                    header
                    if formFactor != .phone, let item = focusedItem {
                        previewHeader(item)
                    }
                    if state.mounts.isEmpty {
                        emptyMounts
                    } else if items.isEmpty {
                        Text(store.isScanning
                             ? "正在扫描影视库…"
                             : "影视库暂无影片，请检查挂载后手动刷新扫描。")
                            .font(formFactor == .tv ? .title3 : .callout)
                            .foregroundStyle(.secondary)
                            .padding(.vertical, 32)
                    } else {
                        wall
                    }
                }
                .padding(formFactor.pagePadding)
            }
            .onChange(of: focusedId) { _, newValue in
                // Scrolling follows the user's focus movement only; scan
                // batches never scroll or re-order the wall.
                if let newValue {
                    withAnimation { proxy.scrollTo(newValue, anchor: .center) }
                }
                schedulePreview()
            }
        }
        .background(BuluskyAmbientBackground())
        .navigationTitle("影视库")
        .toolbar {
            ToolbarItem(placement: .primaryAction) {
                NavigationLink {
                    BuluskyMountManagerView(state: state, formFactor: formFactor)
                } label: {
                    Label("挂载管理", systemImage: "externaldrive.badge.plus")
                }
            }
        }
        .sheet(item: $selectedItem) { item in
            NavigationStack {
                BuluskyLibraryDetailView(state: state, item: item, formFactor: formFactor)
            }
            #if os(macOS)
            .frame(minWidth: 640, minHeight: 560)
            #endif
        }
        .onAppear {
            store.ensureLoadedAndMaybeScan(state: state)
            setInitialFocusIfNeeded()
        }
        .onChange(of: store.isScanning) { _, scanning in
            // Preview streaming pauses for the whole scan (bandwidth and
            // decoder contention), poster backdrop only.
            if scanning {
                previewTask?.cancel()
                previewItem = nil
            } else {
                schedulePreview()
            }
        }
        .onChange(of: items.map(\.id)) { _, ids in
            setInitialFocusIfNeeded()
            // Focused card removed by a scan/mount change: land on the
            // first remaining card instead of dropping to the tab bar.
            // (focusedId is nil when focus is in header/preview/tab bar,
            // so this never steals from chrome.)
            if formFactor == .tv, let focusedId, !ids.contains(focusedId),
               let first = ids.first {
                self.focusedId = first
            }
        }
    }

    private var header: some View {
        HStack(spacing: 14) {
            if formFactor == .phone {
                // Phone: icon only, no letters, no top bar tray.
                BuluskyIconMarkView(size: 34)
            }
            VStack(alignment: .leading, spacing: 3) {
                if !store.statusText.isEmpty {
                    Text(store.statusText)
                        .font(formFactor == .tv ? .title3 : .callout)
                        .foregroundStyle(.secondary)
                        .lineLimit(2)
                }
                if store.hasIncompleteWall && !store.isScanning {
                    Text("上次扫描未完成，当前为已扫到的部分。")
                        .font(.caption)
                        .foregroundStyle(BuluskyTheme.warningOrange)
                }
            }
            Spacer()
            if store.isScanning {
                ProgressView()
                Button { store.cancelScan() } label: {
                    Text("取消扫描").padding(.horizontal, 10).padding(.vertical, 6)
                        .buluskyTvFocus(cornerRadius: 10, enabled: formFactor == .tv)
                }
                .buttonStyle(.plain)
                .foregroundStyle(BuluskyTheme.accent)
                .focused($chromeFocused)
            } else if !state.mounts.isEmpty {
                Button { store.manualRefresh(state: state) } label: {
                    Text("刷新扫描").padding(.horizontal, 10).padding(.vertical, 6)
                        .buluskyTvFocus(cornerRadius: 10, enabled: formFactor == .tv)
                }
                .buttonStyle(.plain)
                .foregroundStyle(BuluskyTheme.accent)
                .focused($chromeFocused)
            }
            NavigationLink {
                VodHubView(store: vodStore)
            } label: {
                Text("点播源库")
                    .foregroundStyle(BuluskyTheme.accent)
                    .padding(.horizontal, 10).padding(.vertical, 6)
                    .buluskyTvFocus(cornerRadius: 10, enabled: formFactor == .tv)
            }
            .buttonStyle(.plain)
            .focused($chromeFocused)
        }
        .buluskyFocusSection()
    }

    private var emptyMounts: some View {
        VStack(spacing: 14) {
            Image(systemName: "externaldrive.badge.plus")
                .font(.system(size: 44, weight: .light))
                .foregroundStyle(.secondary)
            Text("尚未挂载影视库")
                .font(.headline)
            Text("挂载 WebDAV、Emby、Jellyfin、飞牛、绿联、极空间或本地文件夹后，这里会显示你的影片。")
                .font(.caption)
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)
            NavigationLink {
                BuluskyMountManagerView(state: state, formFactor: formFactor)
            } label: {
                Label("添加挂载", systemImage: "plus.circle.fill")
            }
            .buttonStyle(.borderedProminent)
        }
        .frame(maxWidth: .infinity)
        .padding(.vertical, 40)
        .buluskyFocusSection()
    }

    /// Focused-item header: dimmed real poster backdrop (never a fake
    /// image), muted preview only after focus settles and never mid-scan.
    private func previewHeader(_ item: AppleLibraryItem) -> some View {
        ZStack(alignment: .bottomLeading) {
            CachedPosterImage(
                urlString: store.posterURLString(item: item, state: state),
                headers: store.posterHeaders(item: item, state: state),
                verifyCert: mountVerifyCert(item)
            )
            .opacity(0.5)
            .frame(maxWidth: .infinity)
            .frame(height: formFactor == .tv ? 340 : 240)
            .clipped()
            if let previewItem, previewItem.id == item.id, !store.isScanning,
               let preview = store.previewSource(item: item, state: state) {
                BuluskyMutedPreview(url: preview.url, headers: preview.headers)
                    .frame(maxWidth: .infinity)
                    .frame(height: formFactor == .tv ? 340 : 240)
                    .clipped()
            }
            LinearGradient(
                colors: [Color.black.opacity(0.80), Color.black.opacity(0.68), Color.black.opacity(0.95)],
                startPoint: .top, endPoint: .bottom
            )
            VStack(alignment: .leading, spacing: 8) {
                Text(item.displayTitle)
                    .font(formFactor == .tv ? .largeTitle.bold() : .title2.bold())
                    .foregroundStyle(.white)
                    .lineLimit(2)
                Text(metaLine(item))
                    .font(formFactor == .tv ? .title3 : .callout)
                    .foregroundStyle(.white.opacity(0.85))
                    .lineLimit(1)
                HStack(spacing: 16) {
                    Button {
                        selectedItem = item
                    } label: {
                        Label("立即播放", systemImage: "play.fill")
                            .font(.headline)
                            .padding(.horizontal, 12).padding(.vertical, 8)
                            .buluskyTvFocus(cornerRadius: 12, enabled: formFactor == .tv)
                    }
                    .buttonStyle(.plain)
                    .foregroundStyle(BuluskyTheme.accent)
                    .focused($chromeFocused)
                    Button {
                        state.toggleFavoriteLibrary(item)
                    } label: {
                        Label(
                            state.favoriteLibraryIds.contains(item.id) ? "已收藏" : "收藏",
                            systemImage: state.favoriteLibraryIds.contains(item.id)
                                ? "star.fill" : "star"
                        )
                        .padding(.horizontal, 12).padding(.vertical, 8)
                        .buluskyTvFocus(cornerRadius: 12, enabled: formFactor == .tv)
                    }
                    .buttonStyle(.plain)
                    .foregroundStyle(.white)
                    .focused($chromeFocused)
                }
            }
            .padding(formFactor == .tv ? 36 : 20)
        }
        .clipShape(RoundedRectangle(cornerRadius: 20, style: .continuous))
        .buluskyFocusSection()
    }

    private var wall: some View {
        LazyVGrid(
            columns: [GridItem(.adaptive(minimum: formFactor.gridMinimum), spacing: 16)],
            spacing: 18
        ) {
            ForEach(items) { item in
                Button {
                    selectedItem = item
                } label: {
                    BuluskyLibraryCard(
                        state: state, item: item, formFactor: formFactor
                    )
                }
                .buttonStyle(.plain)
                .focused($focusedId, equals: item.id)
                .id(item.id)
                .contextMenu {
                    Button("播放") { selectedItem = item }
                    Button(state.favoriteLibraryIds.contains(item.id) ? "取消收藏" : "收藏") {
                        state.toggleFavoriteLibrary(item)
                    }
                }
            }
        }
        .buluskyFocusSection()
    }

    private func metaLine(_ item: AppleLibraryItem) -> String {
        var parts: [String] = []
        if let year = item.year { parts.append("\(year)") }
        if let rating = item.rating, rating > 0 {
            parts.append(String(format: "★ %.1f", rating))
        }
        if !item.category.isEmpty { parts.append(item.category) }
        if !item.subText.isEmpty, item.subText != item.category {
            parts.append(item.subText)
        }
        parts.append(item.mountName)
        return parts.joined(separator: " · ")
    }

    private func mountVerifyCert(_ item: AppleLibraryItem) -> Bool {
        state.mounts.first(where: { $0.id == item.mountId })?.verifyCert ?? true
    }

    private func setInitialFocusIfNeeded() {
        guard formFactor == .tv, !didInitialFocus, let first = items.first else { return }
        didInitialFocus = true
        Task { @MainActor in
            try? await Task.sleep(nanoseconds: 150_000_000)
            if focusedId == nil && !chromeFocused { focusedId = first.id }
        }
    }

    private func schedulePreview() {
        previewTask?.cancel()
        guard formFactor != .phone, !store.isScanning,
              let item = focusedItem else {
            previewItem = nil
            return
        }
        previewTask = Task { @MainActor in
            try? await Task.sleep(nanoseconds: 450_000_000)
            guard !Task.isCancelled, !store.isScanning else { return }
            previewItem = item
        }
    }
}

public struct BuluskyLibraryCard: View {
    @ObservedObject var state: BuluskyAppState
    let item: AppleLibraryItem
    var formFactor: BuluskyFormFactor = .phone
    @Environment(\.isFocused) private var isFocused

    public init(state: BuluskyAppState, item: AppleLibraryItem,
                formFactor: BuluskyFormFactor = .phone) {
        self.state = state
        self.item = item
        self.formFactor = formFactor
    }

    public var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            ZStack(alignment: .topTrailing) {
                CachedPosterImage(
                    urlString: state.libraryStore.posterURLString(item: item, state: state),
                    headers: state.libraryStore.posterHeaders(item: item, state: state),
                    verifyCert: state.mounts.first(where: { $0.id == item.mountId })?.verifyCert ?? true
                )
                .aspectRatio(2.0 / 3.0, contentMode: .fit)
                .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
                if let rating = item.rating, rating > 0 {
                    Text(String(format: "%.1f", rating))
                        .font(.caption2.bold().monospacedDigit())
                        .foregroundStyle(.white)
                        .padding(.horizontal, 6)
                        .padding(.vertical, 2)
                        .background(Color.black.opacity(0.72))
                        .clipShape(RoundedRectangle(cornerRadius: 5, style: .continuous))
                        .padding(6)
                }
            }
            Text(item.displayTitle)
                .font(formFactor == .tv ? .title3.weight(.semibold) : .caption.weight(.medium))
                .lineLimit(2)
                .multilineTextAlignment(.leading)
            if !item.subText.isEmpty {
                Text(item.subText)
                    .font(formFactor == .tv ? .callout : .caption2)
                    .foregroundStyle(.secondary)
                    .lineLimit(1)
            }
        }
        // Single unmistakable remote-focus highlight; unfocused cards carry
        // Focus: scale + brighten + tint, no shadow, no border.
        .buluskyTvFocus(cornerRadius: 12, enabled: formFactor == .tv)
        .animation(.easeInOut(duration: 0.18), value: isFocused)
    }
}

/// Muted AVPlayer preview for AV-friendly formats only; other formats keep
/// the poster backdrop (no fake preview).
private struct BuluskyMutedPreview: View {
    let url: URL
    let headers: [String: String]
    @State private var player: AVPlayer?

    var body: some View {
        Group {
            if let player {
                VideoPlayer(player: player)
            } else {
                Color.clear
            }
        }
        // Preview only: must never take remote focus or taps (native
        // transport controls would trap the focus engine).
        .focusable(false)
        .allowsHitTesting(false)
        .onAppear {
            let item: AVPlayerItem
            if headers.isEmpty {
                item = AVPlayerItem(url: url)
            } else {
                item = AVPlayerItem(asset: AVURLAsset(
                    url: url,
                    options: ["AVURLAssetHTTPHeaderFieldsKey": headers]
                ))
            }
            let newPlayer = AVPlayer(playerItem: item)
            newPlayer.isMuted = true
            player = newPlayer
            newPlayer.play()
        }
        .onDisappear {
            player?.pause()
            player = nil
        }
    }
}

public extension BuluskyLibraryStore {
    /// Preview source only when the format is AVPlayer-friendly.
    func previewSource(
        item: AppleLibraryItem, state: BuluskyAppState
    ) -> (url: URL, headers: [String: String])? {
        guard !item.isSeries,
              let mount = state.mounts.first(where: { $0.id == item.mountId }) else {
            return nil
        }
        let urlString: String
        var headers: [String: String] = [:]
        switch mount.kind {
        case .webdav:
            urlString = item.playRef
            headers = posterHeaders(item: item, state: state)
        case .emby, .jellyfin, .fnos, .ugreen, .zspace:
            let base = mount.kind.normalizedAddress(mount.address)
            urlString = "\(base)/Videos/\(item.playRef)/stream?static=true"
            headers = posterHeaders(item: item, state: state)
        case .local:
            guard let root = Self.resolveLocalRoot(mount: mount) else { return nil }
            _ = root.startAccessingSecurityScopedResource()
            urlString = root.appendingPathComponent(item.playRef).absoluteString
        case .smb:
            return nil
        }
        guard let url = URL(string: urlString) else { return nil }
        let ext = url.pathExtension.lowercased()
        guard ["mp4", "m4v", "mov", "m3u8"].contains(ext)
                || urlString.lowercased().contains(".m3u8") else {
            return nil
        }
        return (url, headers)
    }
}

// MARK: - Library detail (episodes / NFO loaded for real on open)

public struct BuluskyLibraryDetailView: View {
    @ObservedObject var state: BuluskyAppState
    let item: AppleLibraryItem
    var formFactor: BuluskyFormFactor = .phone
    @Environment(\.dismiss) private var dismiss
    @State private var episodes: [AppleLibraryEpisode] = []
    @State private var overview: String?
    @State private var isLoading = false
    @State private var errorText = ""
    @FocusState private var playFocused: Bool
    @FocusState private var chromeFocused: Bool
    @State private var didInitialFocus = false

    public init(state: BuluskyAppState, item: AppleLibraryItem,
                formFactor: BuluskyFormFactor = .phone) {
        self.state = state
        self.item = item
        self.formFactor = formFactor
    }

    public var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                HStack(alignment: .top, spacing: 16) {
                    CachedPosterImage(
                        urlString: state.libraryStore.posterURLString(item: item, state: state),
                        headers: state.libraryStore.posterHeaders(item: item, state: state),
                        verifyCert: state.mounts.first(where: { $0.id == item.mountId })?.verifyCert ?? true
                    )
                    .frame(width: formFactor == .tv ? 220 : 120)
                    .aspectRatio(2.0 / 3.0, contentMode: .fit)
                    .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
                    VStack(alignment: .leading, spacing: 8) {
                        Text(item.displayTitle)
                            .font(formFactor == .tv ? .largeTitle.bold() : .title3.bold())
                        if let year = item.year {
                            Text("\(year)").foregroundStyle(.secondary)
                        }
                        if let rating = item.rating, rating > 0 {
                            Text(String(format: "★ %.1f", rating))
                                .foregroundStyle(BuluskyTheme.dolbyGold)
                        }
                        if !item.category.isEmpty {
                            Text(item.category).foregroundStyle(.secondary)
                        }
                        Text(item.mountName)
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }
                }
                if let overview, !overview.isEmpty {
                    Text(overview)
                        .font(formFactor == .tv ? .title3 : .callout)
                        .foregroundStyle(.secondary)
                }
                if isLoading {
                    ProgressView("正在加载选集…")
                }
                if !errorText.isEmpty {
                    Text(errorText)
                        .font(.callout)
                        .foregroundStyle(BuluskyTheme.warningOrange)
                }
                HStack(spacing: 14) {
                    Button {
                        playFirst()
                    } label: {
                        Label("立即播放", systemImage: "play.fill")
                            .font(.headline)
                    }
                    .buttonStyle(.borderedProminent)
                    .focused($playFocused)
                    .disabled(item.isSeries && episodes.isEmpty)
                    Button {
                        state.toggleFavoriteLibrary(item)
                    } label: {
                        Label(
                            state.favoriteLibraryIds.contains(item.id) ? "已收藏" : "收藏",
                            systemImage: state.favoriteLibraryIds.contains(item.id)
                                ? "star.fill" : "star"
                        )
                    }
                    .buttonStyle(.bordered)
                    .focused($chromeFocused)
                }
                .buluskyFocusSection()
                if !episodes.isEmpty {
                    Text("选集（共 \(episodes.count) 集）")
                        .font(.headline)
                    LazyVGrid(
                        columns: [GridItem(.adaptive(minimum: formFactor == .tv ? 220 : 120), spacing: 10)],
                        spacing: 10
                    ) {
                        ForEach(Array(episodes.enumerated()), id: \.element.id) { index, episode in
                            Button(episode.title) {
                                state.libraryStore.play(
                                    item: item, episode: episode,
                                    queue: episodes, queueIndex: index, state: state
                                )
                                dismiss()
                            }
                            .buttonStyle(.bordered)
                            .lineLimit(1)
                        }
                    }
                    .buluskyFocusSection()
                }
            }
            .padding(formFactor.pagePadding)
        }
        .background(BuluskyAmbientBackground())
        .navigationTitle("详情")
        .toolbar {
            ToolbarItem(placement: .cancellationAction) {
                Button("关闭") { dismiss() }
                    .focused($chromeFocused)
            }
        }
        .task { await loadDetail() }
        .onAppear { focusPlayIfReady() }
        .onChange(of: episodes.count) { _, _ in focusPlayIfReady() }
        .onChange(of: isLoading) { _, _ in focusPlayIfReady() }
    }

    /// Initial focus on Play, but only once it is actually enabled
    /// (series Play is disabled until episodes load; focusing a disabled
    /// button drops focus) and never over a user-moved chrome focus.
    private func focusPlayIfReady() {
        guard formFactor == .tv, !didInitialFocus,
              !(item.isSeries && episodes.isEmpty) else { return }
        didInitialFocus = true
        Task { @MainActor in
            try? await Task.sleep(nanoseconds: 200_000_000)
            if !chromeFocused { playFocused = true }
        }
    }

    private func playFirst() {
        if item.isSeries {
            guard let first = episodes.first else { return }
            state.libraryStore.play(
                item: item, episode: first, queue: episodes, queueIndex: 0, state: state
            )
        } else {
            state.libraryStore.play(item: item, state: state)
        }
        dismiss()
    }

    private func loadDetail() async {
        overview = item.overview
        guard let mount = state.mounts.first(where: { $0.id == item.mountId }) else {
            errorText = "该挂载已被删除。"
            return
        }
        if item.isSeries, mount.kind.isMediaServer {
            isLoading = true
            defer { isLoading = false }
            do {
                episodes = try await BuluskyMediaServerClient.fetchEpisodes(
                    mount: mount,
                    token: state.mountToken(for: mount),
                    seriesId: item.playRef
                )
                if episodes.isEmpty {
                    errorText = "该剧集暂无可播放的集数。"
                }
            } catch {
                errorText = "选集加载失败：\(BuluskyChineseError.message(for: error))"
                BuluskyCrashLog.record(category: "library-episodes", error: error)
            }
        } else if mount.kind == .webdav {
            // Sibling NFO wins for overview; nothing is fabricated.
            guard let url = URL(string: WebDavSibling.nfoUrl(for: item.playRef)) else { return }
            var req = URLRequest(url: url, timeoutInterval: 12)
            for (key, value) in state.libraryStore.posterHeaders(item: item, state: state) {
                req.setValue(value, forHTTPHeaderField: key)
            }
            if let (data, resp) = try? await BuluskyMountHTTP.data(
                   for: req, verifyCert: mount.verifyCert,
                   username: mount.username, password: state.mountPassword(for: mount)
               ),
               let http = resp as? HTTPURLResponse,
               (200...299).contains(http.statusCode),
               let text = String(data: data, encoding: .utf8) {
                let meta = NfoParser.parse(text)
                if let plot = meta.plot { overview = plot }
            }
        }
    }
}

// MARK: - Favourites (live / library / history, protected stays hidden)

public struct BuluskyFavoritesView: View {
    @ObservedObject var state: BuluskyAppState
    var formFactor: BuluskyFormFactor = .phone
    @State private var segment = 0
    @State private var selectedItem: AppleLibraryItem?
    @FocusState private var focusedId: String?

    public init(state: BuluskyAppState, formFactor: BuluskyFormFactor = .phone) {
        self.state = state
        self.formFactor = formFactor
    }

    private var favoriteItems: [AppleLibraryItem] {
        let enabled = Set(state.mounts.filter(\.enabled).map(\.id))
        return state.libraryStore.visibleItems(enabledMountIds: enabled)
            .filter { state.favoriteLibraryIds.contains($0.id) }
    }

    public var body: some View {
        VStack(spacing: 0) {
            Picker("收藏分类", selection: $segment) {
                Text("直播收藏").tag(0)
                Text("影视收藏").tag(1)
                Text("观看历史").tag(2)
            }
            .pickerStyle(.segmented)
            .padding(formFactor.pagePadding)
            .buluskyFocusSection()
            ScrollView {
                VStack(alignment: .leading, spacing: 14) {
                    switch segment {
                    case 0:
                        channelSection(
                            groups: state.likedGroups,
                            empty: "暂无直播收藏，点频道旁的星标即可添加。"
                        )
                    case 1:
                        if favoriteItems.isEmpty {
                            Text("暂无影视收藏，在影视库详情中点收藏即可添加。")
                                .foregroundStyle(.secondary)
                        } else {
                            LazyVGrid(
                                columns: [GridItem(.adaptive(minimum: formFactor.gridMinimum), spacing: 16)],
                                spacing: 18
                            ) {
                                ForEach(favoriteItems) { item in
                                    Button { selectedItem = item } label: {
                                        BuluskyLibraryCard(
                                            state: state, item: item, formFactor: formFactor
                                        )
                                    }
                                    .buttonStyle(.plain)
                                    .focused($focusedId, equals: item.id)
                                    .id(item.id)
                                }
                            }
                            .buluskyFocusSection()
                        }
                    default:
                        channelSection(
                            groups: state.historyGroups,
                            empty: "暂无观看历史，播放任意频道后会显示在这里。"
                        )
                    }
                }
                .padding(formFactor.pagePadding)
            }
        }
        .background(BuluskyAmbientBackground())
        .navigationTitle("收藏")
        .sheet(item: $selectedItem) { item in
            NavigationStack {
                BuluskyLibraryDetailView(state: state, item: item, formFactor: formFactor)
            }
        }
        .onAppear { state.libraryStore.ensureLoadedAndMaybeScan(state: state) }
        .onChange(of: favoriteItems.map(\.id)) { _, ids in
            // Unfavouriting the focused card (via detail) removes it.
            if formFactor == .tv, let focusedId, !ids.contains(focusedId),
               let first = ids.first {
                self.focusedId = first
            }
        }
    }

    @ViewBuilder
    private func channelSection(groups: [ChannelGroup], empty: String) -> some View {
        if groups.isEmpty {
            Text(empty).foregroundStyle(.secondary)
        } else {
            VStack(alignment: .leading, spacing: 14) {
                ForEach(groups) { group in
                    ChannelGroupRow(state: state, group: group, large: formFactor == .tv)
                        .padding(12)
                        .buluskyGlassCard(cornerRadius: 16)
                }
            }
            .buluskyFocusSection()
        }
    }
}

// MARK: - Search (mounts + live; filters only from real metadata)

public struct BuluskySearchView: View {
    @ObservedObject var state: BuluskyAppState
    var formFactor: BuluskyFormFactor = .phone
    @State private var query = ""
    @State private var typeFilter = "全部"
    @State private var sortMode = "最新更新"
    @State private var genreFilter = "全部类型"
    @State private var regionFilter = "全部地区"
    @State private var yearFilter = "全部年份"
    @State private var selectedItem: AppleLibraryItem?
    @FocusState private var searchFocused: Bool
    @FocusState private var focusedId: String?
    @State private var didInitialFocus = false

    public init(state: BuluskyAppState, formFactor: BuluskyFormFactor = .phone) {
        self.state = state
        self.formFactor = formFactor
    }

    private var allItems: [AppleLibraryItem] {
        let enabled = Set(state.mounts.filter(\.enabled).map(\.id))
        return state.libraryStore.visibleItems(enabledMountIds: enabled)
    }

    private var filteredItems: [AppleLibraryItem] {
        let q = query.trimmingCharacters(in: .whitespacesAndNewlines)
        var result = allItems.filter { item in
            (q.isEmpty || item.displayTitle.localizedCaseInsensitiveContains(q)
                || item.title.localizedCaseInsensitiveContains(q))
                && (typeFilter == "全部" || item.category == typeFilter)
                && (genreFilter == "全部类型" || item.genre == genreFilter)
                && (regionFilter == "全部地区" || item.region == regionFilter)
                && (yearFilter == "全部年份" || item.year.map { "\($0)" } == yearFilter)
        }
        switch sortMode {
        case "最新上映":
            result.sort { ($0.year ?? 0) > ($1.year ?? 0) }
        case "影片评分":
            result.sort { ($0.rating ?? 0) > ($1.rating ?? 0) }
        default:
            result.sort { $0.updatedAt > $1.updatedAt }
        }
        return result
    }

    private var liveResults: [ChannelGroup] {
        let q = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !q.isEmpty else { return [] }
        // Protected channels stay hidden while locked (same gate as Live).
        let visible = state.channels.filter { channel in
            !(state.isProtected(channel) && !state.privacyUnlocked)
                && channel.name.localizedCaseInsensitiveContains(q)
        }
        return ChannelMerger.merge(visible)
    }

    public var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 14) {
                TextField("搜索影片或频道", text: $query)
                    .buluskyRoundedTextField()
                    .autocorrectionDisabled(true)
                    .focused($searchFocused)
                filterRow(
                    title: "分类",
                    options: ["全部"] + unique(allItems.map(\.category)),
                    selection: $typeFilter
                )
                filterRow(
                    title: "排序",
                    options: ["最新更新", "最新上映", "影片评分"],
                    selection: $sortMode
                )
                let genres = unique(allItems.map(\.genre))
                if !genres.isEmpty {
                    filterRow(title: "类型", options: ["全部类型"] + genres, selection: $genreFilter)
                }
                let regions = unique(allItems.map(\.region))
                if !regions.isEmpty {
                    filterRow(title: "地区", options: ["全部地区"] + regions, selection: $regionFilter)
                }
                let years = unique(allItems.compactMap { $0.year.map { "\($0)" } })
                    .sorted(by: >)
                if !years.isEmpty {
                    filterRow(title: "年份", options: ["全部年份"] + years, selection: $yearFilter)
                }

                if !liveResults.isEmpty {
                    Text("直播频道")
                        .font(.headline)
                    VStack(alignment: .leading, spacing: 14) {
                        ForEach(liveResults) { group in
                            ChannelGroupRow(state: state, group: group, large: formFactor == .tv)
                                .padding(12)
                                .buluskyGlassCard(cornerRadius: 16)
                        }
                    }
                    .buluskyFocusSection()
                }

                Text("影视库（\(filteredItems.count) 部）")
                    .font(.headline)
                if filteredItems.isEmpty {
                    Text(state.mounts.isEmpty
                         ? "尚未挂载影视库，请先在设置中添加挂载。"
                         : "未搜索到相关影片。")
                        .foregroundStyle(.secondary)
                } else {
                    LazyVGrid(
                        columns: [GridItem(.adaptive(minimum: formFactor.gridMinimum), spacing: 16)],
                        spacing: 18
                    ) {
                        ForEach(filteredItems) { item in
                            Button { selectedItem = item } label: {
                                BuluskyLibraryCard(
                                    state: state, item: item, formFactor: formFactor
                                )
                            }
                            .buttonStyle(.plain)
                            .focused($focusedId, equals: item.id)
                            .id(item.id)
                        }
                    }
                    .buluskyFocusSection()
                }
            }
            .padding(formFactor.pagePadding)
        }
        .background(BuluskyAmbientBackground())
        .navigationTitle("搜索")
        .sheet(item: $selectedItem) { item in
            NavigationStack {
                BuluskyLibraryDetailView(state: state, item: item, formFactor: formFactor)
            }
        }
        .onAppear {
            state.libraryStore.ensureLoadedAndMaybeScan(state: state)
            // First entry only: re-appearing (tab return) must not steal
            // focus back to the search field from results/filters.
            if formFactor == .tv && !didInitialFocus {
                didInitialFocus = true
                Task { @MainActor in
                    try? await Task.sleep(nanoseconds: 200_000_000)
                    if focusedId == nil { searchFocused = true }
                }
            }
        }
        .onChange(of: filteredItems.map(\.id)) { _, ids in
            if formFactor == .tv, let focusedId, !ids.contains(focusedId),
               let first = ids.first {
                self.focusedId = first
            }
        }
    }

    private func unique(_ values: [String]) -> [String] {
        var seen = Set<String>()
        return values.filter { !$0.isEmpty && seen.insert($0).inserted }
    }

    private func filterRow(
        title: String, options: [String], selection: Binding<String>
    ) -> some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 10) {
                Text(title)
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(.secondary)
                ForEach(options, id: \.self) { option in
                    let selected = selection.wrappedValue == option
                    Button { selection.wrappedValue = option } label: {
                        Text(option)
                            .font(formFactor == .tv ? .title3.weight(.semibold) : .caption.weight(.medium))
                            .modifier(BuluskyBareChip(
                                selected: selected,
                                horizontal: formFactor == .tv ? 22 : 12,
                                vertical: formFactor == .tv ? 12 : 7
                            ))
                    }
                    .buttonStyle(.plain)
                }
            }
            .padding(.vertical, 4)
        }
        .buluskyFocusSection()
    }
}

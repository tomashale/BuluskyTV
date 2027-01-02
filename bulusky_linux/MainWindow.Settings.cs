using Avalonia;
using Avalonia.Controls;
using Avalonia.Controls.Primitives;
using Avalonia.Layout;
using Avalonia.Media;
using Avalonia.Media.Imaging;
using Avalonia.Platform.Storage;
using Avalonia.Threading;
using QRCoder;

namespace Bulusky.Linux;

/// <summary>Settings page. Security &amp; privacy stays completely hidden
/// until the F9 x5 trigger; it is not listed as a normal category.</summary>
public partial class MainWindow
{
    private StackPanel Section(string title)
    {
        var panel = new StackPanel { Spacing = 10, Margin = new Thickness(0, 8, 0, 4) };
        panel.Children.Add(Txt(title, 20, bold: true));
        PagePanel.Children.Add(panel);
        return panel;
    }

    private static StackPanel Row(params Control[] controls)
    {
        var row = new StackPanel
        {
            Orientation = Orientation.Horizontal,
            Spacing = 10,
            VerticalAlignment = VerticalAlignment.Center,
        };
        foreach (var control in controls) row.Children.Add(control);
        return row;
    }

    private TextBox Input(string watermark, string text = "", double width = 420, bool password = false)
    {
        var box = new TextBox { Watermark = watermark, Text = text, Width = width };
        if (password) box.PasswordChar = '●';
        return box;
    }

    // Mount form state (single form, icon switching — Android v20).
    private string _mountFormKind = "WebDAV";
    private string? _editingMountName;
    private string _mountDraftName = "";
    private string _mountDraftUrl = "";
    private string _mountDraftUser = "";
    private bool _mountDraftVerifyCert = true;
    // Online update state.
    private string _updateStatus = "";
    private UpdateLogic.ReleaseAsset? _pendingUpdateAsset;

    /// <summary>Nine categories, same names/order as Android baseline
    /// (TVBUS between 声音与字幕 and 主题). Desktop form: category
    /// list in left rail, one category at a time on the right.
    /// Security &amp; privacy is NOT a category: hidden until F9 x5.</summary>
    internal static readonly string[] SettingsCategories =
    {
        "播放与画质", "订阅与节目单", "影视库与网盘", "声音与字幕",
        "TVBUS", "主题", "网络与缓存", "更新与关于", "支持与打赏",
    };

    private void BuildSettingsPage()
    {
        PagePanel.Children.Add(HeaderRow("设置", _settingsCategory));
        switch (_settingsCategory)
        {
            case "播放与画质": BuildPlaybackSettings(); break;
            case "订阅与节目单": BuildSubscriptionSettings(); break;
            case "影视库与网盘":
                BuildMountSettings();
                BuildSyncSettings();
                break;
            case "声音与字幕": BuildSoundSettings(); break;
            case "TVBUS": BuildTvbusSettings(); break;
            case "主题": BuildAppearanceSettings(); break;
            case "网络与缓存": BuildNetworkCacheSettings(); break;
            case "更新与关于": BuildUpdateAboutSettings(); break;
            case "支持与打赏": BuildDonationSettings(); break;
            default: BuildPlaybackSettings(); break;
        }
        if (_privacy.SectionRevealed) BuildPrivacySettings();
    }

    private void BuildTvbusSettings()
    {
        var panel = Section("TVBUS");
        panel.Children.Add(Txt(
            "Linux 端暂未提供 TVBUS 组件，tvbus:// 地址当前不能播放，也不会被当作普通地址打开。",
            14, color: SubFg()));
        panel.Children.Add(Txt(
            "风险说明：TVBUS 是 P2P 传输，开启后会暴露你的公网 IP、占用上行流量并连接未知节点，可能不稳定或造成损失。任何平台的开启都需要你明确授权，不会预先勾选。",
            13, color: SubFg()));
    }

    private void BuildSubscriptionSettings()
    {
        var panel = Section("订阅与节目单");
        if (_settings.Subscriptions.Count == 0)
            panel.Children.Add(Txt("还没有订阅。支持 M3U、TXT、JSON 和 Xtream 链接，多源自动合并。", 14, color: SubFg()));
        foreach (var url in _settings.Subscriptions.ToList())
        {
            var captured = url;
            panel.Children.Add(Row(
                Txt(MaskSubscription(url), 14),
                Btn("删除", () =>
                {
                    _settings.Subscriptions.Remove(captured);
                    SettingsStore.Save(_settings);
                    BuildPage();
                })));
        }
        var subBox = Input("粘贴订阅链接（M3U / TXT / JSON / Xtream）", width: 560);
        panel.Children.Add(Row(subBox, Btn("添加并导入", () =>
        {
            var url = subBox.Text?.Trim() ?? "";
            if (!Uri.TryCreate(url, UriKind.Absolute, out _))
            {
                StatusText.Text = "请输入有效的订阅链接";
                return;
            }
            if (!_settings.Subscriptions.Contains(url)) _settings.Subscriptions.Add(url);
            SettingsStore.Save(_settings);
            BuildPage();
            _ = LoadSubscriptionsAsync();
        })));

        var epgBox = Input("EPG XMLTV 链接（可选）", _settings.EpgUrl, width: 560);
        panel.Children.Add(Row(epgBox, Btn("保存节目单", () =>
        {
            _settings.EpgUrl = epgBox.Text?.Trim() ?? "";
            SettingsStore.Save(_settings);
            StatusText.Text = "节目单链接已保存";
            _ = LoadSubscriptionsAsync();
        })));

        var autoUpdate = new CheckBox
        {
            Content = "自动更新订阅（失败时保留原列表）",
            IsChecked = _settings.SubscriptionAutoUpdate,
        };
        autoUpdate.IsCheckedChanged += (_, _) =>
        {
            _settings.SubscriptionAutoUpdate = autoUpdate.IsChecked == true;
            SettingsStore.Save(_settings);
        };
        panel.Children.Add(autoUpdate);

        var intervalBox = Input("更新间隔（小时）",
            _settings.SubscriptionUpdateIntervalHours.ToString(), width: 160);
        panel.Children.Add(Row(Txt("更新间隔（小时，默认 6）", 14), intervalBox,
            Btn("保存间隔", () =>
            {
                if (int.TryParse(intervalBox.Text?.Trim(), out var hours))
                {
                    _settings.SubscriptionUpdateIntervalHours = Math.Clamp(hours, 1, 168);
                    SettingsStore.Save(_settings);
                    StatusText.Text = "更新间隔已保存";
                    BuildPage();
                }
                else StatusText.Text = "请输入数字小时数";
            })));

        var prune = new CheckBox
        {
            Content = "自动剔除挂掉的线路（失败 3 次后剔除 7 天）",
            IsChecked = _settings.AutoPruneDeadRoutes,
        };
        prune.IsCheckedChanged += (_, _) =>
        {
            _settings.AutoPruneDeadRoutes = prune.IsChecked == true;
            SettingsStore.Save(_settings);
        };
        panel.Children.Add(prune);
    }

    private static string MaskSubscription(string url)
    {
        if (!Uri.TryCreate(url, UriKind.Absolute, out var uri)) return "订阅链接";
        var text = uri.Host + uri.AbsolutePath;
        return text.Length > 64 ? text[..64] + "…" : text;
    }

    private void BuildMountSettings()
    {
        var panel = Section("影视库与网盘");
        panel.Children.Add(Txt(
            "只播放你自己来源里的影片，没有内置内容。账号密码加密保存在本机，不上传任何服务器。",
            13, color: SubFg()));

        // ---- 已挂载 list partition ----
        panel.Children.Add(Txt("已挂载", 16, bold: true));
        if (_settings.Mounts.Count == 0)
            panel.Children.Add(Txt("还没有挂载，在下面选类型添加。", 14, color: SubFg()));
        foreach (var mount in _settings.Mounts.ToList())
        {
            var captured = mount;
            panel.Children.Add(Row(
                Txt($"{mount.Name} · {MountKinds.Of(mount.Kind).Label} · " +
                    $"{MaskSubscription(mount.Url)}" +
                    (mount.Enabled ? "" : " · 已停用"), 14),
                Btn("编辑", () => BeginEditMount(captured)),
                Btn(mount.Enabled ? "停用" : "启用", () => ToggleMountEnabled(captured)),
                Btn("重扫", () => _ = RefreshLibraryAsync(
                    fullRefresh: true, onlyMountName: captured.Name)),
                Btn("删除", () =>
                {
                    _settings.Mounts.Remove(captured);
                    _media.RemoveAll(m => m.SourceName == captured.Name);
                    InvalidateEmbyToken(captured.Name);
                    LibraryCache.SaveSnapshot(
                        _media, _libraryComplete, _libraryLastCompleteUtc);
                    SettingsStore.Save(_settings);
                    if (_editingMountName == captured.Name) CancelEditMount();
                    BuildPage();
                })));
        }

        // ---- single form, 8 type tiles switch it in place ----
        panel.Children.Add(Txt(_editingMountName is null ? "添加挂载" : "编辑挂载",
            16, bold: true));
        var tiles = new UniformGrid { Columns = 4 };
        foreach (var spec in MountKinds.All)
        {
            var captured = spec;
            var tileContent = new StackPanel { Spacing = 2 };
            tileContent.Children.Add(new TextBlock
            {
                Text = spec.Short, FontSize = 17, FontWeight = FontWeight.Bold,
                HorizontalAlignment = HorizontalAlignment.Center,
            });
            tileContent.Children.Add(new TextBlock
            {
                Text = spec.Label, FontSize = 12,
                HorizontalAlignment = HorizontalAlignment.Center,
            });
            var tile = new Button
            {
                Content = tileContent,
                Margin = new Thickness(4),
                HorizontalAlignment = HorizontalAlignment.Stretch,
                Foreground = Fg(),
            };
            tile.Classes.Add("tile");
            if (_mountFormKind == spec.Kind) tile.Classes.Add("selected");
            tile.Click += (_, _) =>
            {
                // Switching type while editing exits edit mode (new mount),
                // same as Android; draft name/address are kept.
                if (_editingMountName is not null &&
                    _settings.Mounts.FirstOrDefault(
                        m => m.Name == _editingMountName)?.Kind != captured.Kind)
                    _editingMountName = null;
                _mountFormKind = captured.Kind;
                BuildPage();
            };
            tiles.Children.Add(tile);
        }
        panel.Children.Add(tiles);

        var kind = _mountFormKind;
        var kindSpec = MountKinds.Of(kind);
        panel.Children.Add(Txt(kindSpec.Hint, 13, color: AccentFg()));
        if (kind == "SMB")
        {
            var smbSave = Btn("SMB 未接通", () => { });
            smbSave.IsEnabled = false;
            panel.Children.Add(smbSave);
            return;
        }

        var nameBox = Input("名称（例如：家里 NAS）", _mountDraftName, width: 260);
        nameBox.TextChanged += (_, _) => _mountDraftName = nameBox.Text ?? "";
        panel.Children.Add(Row(Txt("名称", 14), nameBox));

        var urlWatermark = kind == "Local"
            ? "本地文件夹路径"
            : kindSpec.DefaultPort > 0
                ? $"地址（只填主机即可，默认 {kindSpec.DefaultScheme}://…:{kindSpec.DefaultPort}）"
                : "地址（https://…，路径默认 /dav）";
        var urlBox = Input(urlWatermark, _mountDraftUrl, width: 480);
        urlBox.TextChanged += (_, _) => _mountDraftUrl = urlBox.Text ?? "";
        if (kind == "Local")
        {
            panel.Children.Add(Row(Txt("文件夹", 14), urlBox,
                Btn("选择文件夹", () => _ = PickLocalFolderAsync(urlBox))));
        }
        else
        {
            panel.Children.Add(Row(Txt("地址", 14), urlBox));
        }

        TextBox? userBox = null;
        TextBox? passwordBox = null;
        CheckBox? verifyCertBox = null;
        if (kind != "Local")
        {
            userBox = Input("账号", _mountDraftUser, width: 260);
            userBox.TextChanged += (_, _) => _mountDraftUser = userBox.Text ?? "";
            panel.Children.Add(Row(Txt("账号", 14), userBox));
            var passwordLabel = kindSpec.PasswordOptional
                ? "密码（可不填）" : "密码";
            if (_editingMountName is not null)
                passwordLabel += "，留空保持原密码";
            passwordBox = Input(passwordLabel, width: 260, password: true);
            panel.Children.Add(Row(Txt("密码", 14), passwordBox));
        }
        if (kind == "UGREEN")
        {
            verifyCertBox = new CheckBox
            {
                Content = "校验 HTTPS 证书（自签证书登录失败时可关闭，只对这一挂载生效）",
                IsChecked = _mountDraftVerifyCert,
            };
            verifyCertBox.IsCheckedChanged += (_, _) =>
                _mountDraftVerifyCert = verifyCertBox.IsChecked == true;
            panel.Children.Add(verifyCertBox);
        }

        var actions = new StackPanel
        {
            Orientation = Orientation.Horizontal, Spacing = 6,
        };
        if (kind != "Local")
        {
            actions.Children.Add(Btn("测试连接", () => _ = TestMountFormAsync(
                kind, urlBox, userBox, passwordBox)));
        }
        actions.Children.Add(Btn(
            _editingMountName is null ? "保存并扫描" : "保存修改",
            () => _ = SaveMountFormAsync(kind, nameBox, urlBox, userBox, passwordBox)));
        if (_editingMountName is not null)
            actions.Children.Add(Btn("取消编辑", () => { CancelEditMount(); BuildPage(); }));
        panel.Children.Add(actions);
    }

    private void BeginEditMount(MountConfig mount)
    {
        _editingMountName = mount.Name;
        _mountFormKind = mount.Kind;
        _mountDraftName = mount.Name;
        _mountDraftUrl = mount.Url;
        _mountDraftUser = mount.Username;
        _mountDraftVerifyCert = mount.VerifyCert;
        // Password is never refilled into the UI; blank keeps the old one.
        BuildPage();
    }

    private void CancelEditMount()
    {
        _editingMountName = null;
        _mountDraftName = "";
        _mountDraftUrl = "";
        _mountDraftUser = "";
        _mountDraftVerifyCert = true;
    }

    private void ToggleMountEnabled(MountConfig mount)
    {
        mount.Enabled = !mount.Enabled;
        SettingsStore.Save(_settings);
        if (!mount.Enabled)
        {
            _media.RemoveAll(m => m.SourceName == mount.Name);
            InvalidateEmbyToken(mount.Name);
            LibraryCache.SaveSnapshot(_media, _libraryComplete, _libraryLastCompleteUtc);
            StatusText.Text = $"已停用「{mount.Name}」，其影片已从影视库撤下";
            BuildPage();
        }
        else
        {
            StatusText.Text = $"已启用「{mount.Name}」，正在扫描…";
            BuildPage();
            _ = RefreshLibraryAsync(fullRefresh: false, onlyMountName: mount.Name);
        }
    }

    private async Task PickLocalFolderAsync(TextBox target)
    {
        try
        {
            var folders = await StorageProvider.OpenFolderPickerAsync(
                new FolderPickerOpenOptions
                {
                    Title = "选择本地影视文件夹",
                    AllowMultiple = false,
                });
            if (folders.Count > 0)
            {
                target.Text = folders[0].Path.LocalPath;
                _mountDraftUrl = target.Text;
            }
        }
        catch (Exception ex)
        {
            CrashLog.Append("folder-picker", ex);
            StatusText.Text = "打开文件夹选择失败，请直接粘贴路径";
        }
    }

    private MountConfig DraftMount(
        string kind, string name, string url, string user, string password)
    {
        var editing = _editingMountName is null ? null
            : _settings.Mounts.FirstOrDefault(m => m.Name == _editingMountName);
        var passwordEncrypted = password.Length > 0
            ? CredentialVault.Encrypt(password, SettingsStore.KeyFilePath)
            : editing?.PasswordEncrypted ?? "";
        return new MountConfig
        {
            Name = name,
            Kind = kind,
            Url = MountUrlDefaults.Normalize(kind, url),
            Username = user,
            PasswordEncrypted = passwordEncrypted,
            Enabled = editing?.Enabled ?? true,
            VerifyCert = kind == "UGREEN"
                ? _mountDraftVerifyCert
                : editing?.VerifyCert ?? true,
        };
    }

    private string EffectivePassword(string typed)
    {
        if (typed.Length > 0) return typed;
        var editing = _editingMountName is null ? null
            : _settings.Mounts.FirstOrDefault(m => m.Name == _editingMountName);
        return editing is null ? ""
            : CredentialVault.Decrypt(editing.PasswordEncrypted, SettingsStore.KeyFilePath);
    }

    private async Task TestMountFormAsync(
        string kind, TextBox urlBox, TextBox? userBox, TextBox? passwordBox)
    {
        var url = MountUrlDefaults.Normalize(kind, urlBox.Text?.Trim() ?? "");
        if (url.Length == 0) { StatusText.Text = "请填写挂载地址"; return; }
        var draft = DraftMount(kind, "测试", url,
            userBox?.Text?.Trim() ?? "", passwordBox?.Text ?? "");
        StatusText.Text = "正在测试连接…";
        try
        {
            var password = EffectivePassword(passwordBox?.Text ?? "");
            using var http = MountHttp.Create(draft);
            if (kind == "WebDAV")
                await WebDavClient.TestAsync(http, draft, password);
            else
                await EmbyClient.AuthenticateAsync(http, draft, password);
            StatusText.Text = $"连接成功（{url}），可以保存";
        }
        catch (Exception ex)
        {
            CrashLog.Append("mount-test", ex);
            StatusText.Text = "连接失败：" + PlaybackLogic.FriendlyError(ex);
        }
    }

    private async Task SaveMountFormAsync(
        string kind, TextBox nameBox, TextBox urlBox,
        TextBox? userBox, TextBox? passwordBox)
    {
        var rawUrl = urlBox.Text?.Trim() ?? "";
        if (rawUrl.Length == 0)
        {
            StatusText.Text = kind == "Local" ? "请选择本地文件夹" : "请填写挂载地址";
            return;
        }
        var url = MountUrlDefaults.Normalize(kind, rawUrl);
        if (kind == "Local")
        {
            if (!Directory.Exists(url))
            {
                StatusText.Text = "这个文件夹不存在，请重新选择";
                return;
            }
        }
        else if (!Uri.TryCreate(url, UriKind.Absolute, out _))
        {
            StatusText.Text = "挂载地址格式不正确";
            return;
        }
        var user = userBox?.Text?.Trim() ?? "";
        var typedPassword = passwordBox?.Text ?? "";
        var password = EffectivePassword(typedPassword);
        var draft = DraftMount(kind, "校验", url, user, typedPassword);

        // Real validation before saving: media servers must log in, WebDAV
        // must answer PROPFIND. Failure saves nothing (no fake success).
        try
        {
            if (kind == "WebDAV")
            {
                using var http = MountHttp.Create(draft);
                await WebDavClient.TestAsync(http, draft, password);
            }
            else if (MountKinds.IsMediaServer(kind))
            {
                using var http = MountHttp.Create(draft);
                await EmbyClient.AuthenticateAsync(http, draft, password);
            }
        }
        catch (Exception ex)
        {
            CrashLog.Append("mount-save-validate", ex);
            StatusText.Text = "保存前连接校验失败，未保存：" +
                PlaybackLogic.FriendlyError(ex);
            return;
        }

        var name = nameBox.Text?.Trim() ?? "";
        if (name.Length == 0) name = MountKinds.Of(kind).Label + " 来源";
        var editing = _editingMountName is null ? null
            : _settings.Mounts.FirstOrDefault(m => m.Name == _editingMountName);
        if (editing is not null)
        {
            var oldName = editing.Name;
            var oldUrl = editing.Url;
            if (_settings.Mounts.Any(m => m != editing && m.Name == name))
            {
                StatusText.Text = "已有同名挂载，请换个名称";
                return;
            }
            editing.Name = name;
            editing.Kind = kind;
            editing.Url = url;
            editing.Username = user;
            if (typedPassword.Length > 0)
                editing.PasswordEncrypted = CredentialVault.Encrypt(
                    typedPassword, SettingsStore.KeyFilePath);
            if (kind == "UGREEN") editing.VerifyCert = _mountDraftVerifyCert;
            InvalidateEmbyToken(oldName);
            if (oldName != name)
            {
                foreach (var item in _media.Where(m => m.SourceName == oldName))
                    item.SourceName = name;
            }
            if (!string.Equals(oldUrl, url, StringComparison.OrdinalIgnoreCase))
            {
                // Address changed: old wall for this mount is stale.
                _media.RemoveAll(m => m.SourceName == name);
                _libraryComplete = false;
            }
            LibraryCache.SaveSnapshot(_media, _libraryComplete, _libraryLastCompleteUtc);
            SettingsStore.Save(_settings);
            CancelEditMount();
            StatusText.Text = "挂载已更新，正在扫描…";
            BuildPage();
            _ = RefreshLibraryAsync(fullRefresh: false, onlyMountName: name);
            return;
        }

        var baseName = name;
        var n = 2;
        while (_settings.Mounts.Any(m => m.Name == name)) name = $"{baseName} {n++}";
        _settings.Mounts.Add(new MountConfig
        {
            Name = name,
            Kind = kind,
            Url = url,
            Username = user,
            PasswordEncrypted = typedPassword.Length > 0
                ? CredentialVault.Encrypt(typedPassword, SettingsStore.KeyFilePath)
                : "",
            Enabled = true,
            VerifyCert = kind == "UGREEN" ? _mountDraftVerifyCert : true,
        });
        SettingsStore.Save(_settings);
        CancelEditMount();
        StatusText.Text = "挂载已添加，正在扫描…";
        BuildPage();
        _ = RefreshLibraryAsync(fullRefresh: false, onlyMountName: name);
    }

    private void BuildAppearanceSettings()
    {
        var panel = Section("主题");
        var modeBox = new ComboBox
        {
            ItemsSource = new List<string> { "液态玻璃", "正常（实心）", "跟随系统" },
            SelectedIndex = _settings.AppearanceMode switch { "Normal" => 1, "System" => 2, _ => 0 },
            Width = 200,
        };
        modeBox.SelectionChanged += (_, _) =>
        {
            _settings.AppearanceMode = modeBox.SelectedIndex switch
            { 1 => "Normal", 2 => "System", _ => "Glass" };
            SettingsStore.Save(_settings);
            ApplyAppearance();
            BuildRail();
            BuildPage();
        };
        panel.Children.Add(Row(Txt("外观模式", 14), modeBox));
        panel.Children.Add(Txt(
            "说明：详情层使用 Avalonia 真实 Acrylic 背景模糊；顶栏无整条底托，按钮未聚焦只留文字、悬停/聚焦高亮；卡片是连续背景上的半透明层（Linux 桌面降级，如实标注）。正常模式为实心，跟随系统随系统深浅色切换。",
            13, color: SubFg()));

        var strengthLabel = Txt($"玻璃强度：{_settings.GlassStrengthPercent}", 14);
        var strength = new Slider
        {
            Minimum = 0, Maximum = 100, Width = 320,
            Value = _settings.GlassStrengthPercent,
        };
        strength.ValueChanged += (_, e) =>
        {
            _settings.GlassStrengthPercent = (int)e.NewValue;
            strengthLabel.Text = $"玻璃强度：{_settings.GlassStrengthPercent}";
            ApplyAppearance();
        };
        strength.PointerReleased += (_, _) =>
        {
            SettingsStore.Save(_settings);
            BuildPage();
        };
        panel.Children.Add(Row(strengthLabel, strength));
    }

    private void BuildPlaybackSettings()
    {
        var panel = Section("播放与画质");
        var hardware = new CheckBox
        {
            Content = "智能解码：硬解优先，失败自动软解重试（按频道记忆）",
            IsChecked = _settings.HardwareDecodePreferred,
        };
        hardware.IsCheckedChanged += (_, _) =>
        {
            _settings.HardwareDecodePreferred = hardware.IsChecked == true;
            SettingsStore.Save(_settings);
        };
        panel.Children.Add(hardware);
        var qualityBox = new ComboBox
        {
            ItemsSource = new List<string> { "自动", "720", "1080", "2K", "4K HDR" },
            SelectedIndex = _settings.PreferredQuality switch
            { "720" => 1, "1080" => 2, "2K" => 3, "4K" => 4, _ => 0 },
            Width = 160,
        };
        qualityBox.SelectionChanged += (_, _) =>
        {
            _settings.PreferredQuality = qualityBox.SelectedIndex switch
            { 1 => "720", 2 => "1080", 3 => "2K", 4 => "4K", _ => "Auto" };
            SettingsStore.Save(_settings);
        };
        panel.Children.Add(Row(Txt("画质（只选真实存在的线路，不假升画质）", 14), qualityBox));
        var bufferBox = new ComboBox
        {
            ItemsSource = new List<string> { "低延迟", "均衡", "流畅" },
            SelectedIndex = _settings.BufferMode switch
            { "LowLatency" => 0, "Smooth" => 2, _ => 1 },
            Width = 160,
        };
        bufferBox.SelectionChanged += (_, _) =>
        {
            _settings.BufferMode = bufferBox.SelectedIndex switch
            { 0 => "LowLatency", 2 => "Smooth", _ => "Balanced" };
            SettingsStore.Save(_settings);
        };
        panel.Children.Add(Row(Txt("播放缓冲", 14), bufferBox));
        panel.Children.Add(Row(
            Txt($"已记住 {_settings.ChannelDecodeMode.Count} 个频道的解码方式", 14, color: SubFg()),
            Btn("清除解码记忆", () =>
            {
                _settings.ChannelDecodeMode.Clear();
                SettingsStore.Save(_settings);
                StatusText.Text = "解码记忆已清除";
                BuildPage();
            })));
        BuildShortcutSettings(panel);
    }

    private void BuildShortcutSettings(StackPanel panel)
    {
        panel.Children.Add(Txt("桌面快捷键", 16, bold: true));
        panel.Children.Add(Txt("点击按键按钮后按下新键即可自定义，Esc 取消。", 13, color: SubFg()));
        var labels = new Dictionary<string, string>
        {
            ["Fullscreen"] = "全屏 / 退出全屏",
            ["PlayPause"] = "播放 / 暂停",
            ["Mute"] = "静音",
            ["Favorite"] = "喜欢当前内容",
            ["NextRoute"] = "切换线路",
            ["PrevChannel"] = "上一个频道",
            ["NextChannel"] = "下一个频道",
            ["Stop"] = "停止播放",
        };
        foreach (var (action, label) in labels)
        {
            var captured = action;
            var keyName = _settings.Shortcuts.GetValueOrDefault(action, "");
            panel.Children.Add(Row(
                Txt(label, 14),
                Btn(_capturingShortcut == action ? "请按下新键…" : keyName,
                    () => { BeginCaptureShortcut(captured); BuildPage(); })));
        }
        panel.Children.Add(Btn("恢复默认快捷键", () =>
        {
            _settings.Shortcuts = AppSettings.DefaultShortcuts();
            SettingsStore.Save(_settings);
            BuildPage();
        }));
    }

    private void BuildSyncSettings()
    {
        // Sub-section of 影视库与网盘, not a ninth category.
        var panel = new StackPanel { Spacing = 10, Margin = new Thickness(0, 8, 0, 4) };
        panel.Children.Add(Txt("局域网扫码同步", 16, bold: true));
        PagePanel.Children.Add(panel);
        panel.Children.Add(Txt(
            "不用云端：接收端生成二维码和 6 位配对码（5 分钟内一次有效），发送端扫码或手动输入后，订阅、挂载和历史会加密传到接收端。两台设备需要在同一局域网。",
            13, color: SubFg()));

        var qrImage = new Image { Width = 220, Height = 220, IsVisible = false };
        var syncStatus = Txt("", 14, color: AccentFg());
        panel.Children.Add(Row(
            Btn("生成二维码并等待接收", () =>
            {
                _syncReceiver?.Dispose();
                _syncReceiver = new SyncReceiver();
                var qrContent = _syncReceiver.Start(payload =>
                {
                    if (SettingsStore.LoadFailed) return false;
                    var result = SyncLogic.Merge(_settings, payload);
                    SettingsStore.Save(_settings);
                    Dispatcher.UIThread.Post(() =>
                    {
                        StatusText.Text =
                            $"同步完成：新增 {result.AddedSubscriptions} 个订阅、{result.AddedMounts} 个挂载";
                        ApplyAppearance();
                        BuildRail();
                        BuildPage();
                        _ = LoadSubscriptionsAsync();
                        _ = RefreshLibraryAsync();
                    });
                    return true;
                });
                try
                {
                    using var generator = new QRCodeGenerator();
                    using var data = generator.CreateQrCode(qrContent, QRCodeGenerator.ECCLevel.M);
                    var png = new PngByteQRCode(data).GetGraphic(16);
                    qrImage.Source = new Bitmap(new MemoryStream(png));
                    qrImage.IsVisible = true;
                }
                catch { qrImage.IsVisible = false; }
                syncStatus.Text =
                    $"本机地址 {_syncReceiverPortText()}，配对码 {_syncReceiver.PairCode}，" +
                    "5 分钟内一次有效。用另一台设备的 Bulusky 扫码，或手动输入地址和配对码发送。";
            }),
            Btn("停止等待", () =>
            {
                _syncReceiver?.Dispose();
                _syncReceiver = null;
                qrImage.IsVisible = false;
                syncStatus.Text = "已停止等待接收";
            })));
        panel.Children.Add(qrImage);
        panel.Children.Add(syncStatus);

        var addressBox = Input("接收端地址（例如 192.168.1.20）", width: 300);
        var codeBox = Input("6 位配对码", width: 160);
        panel.Children.Add(Row(addressBox, codeBox, Btn("发送到接收端", async () =>
        {
            var address = addressBox.Text?.Trim() ?? "";
            var code = codeBox.Text?.Trim() ?? "";
            if (address.Length == 0 || code.Length != 6)
            {
                StatusText.Text = "请填写接收端地址和 6 位配对码";
                return;
            }
            try
            {
                var (host, port) = SyncLogic.ParseReceiverAddress(address);
                var payload = SyncLogic.BuildPayload(_settings, Environment.MachineName);
                await SyncLogic.SendAsync(_http, host, port, payload, code);
                StatusText.Text = "已发送到接收端";
            }
            catch (Exception ex) { StatusText.Text = "发送失败：" + PlaybackLogic.FriendlyError(ex); }
        })));
    }

    private string _syncReceiverPortText() =>
        _syncReceiver is null ? "" : $"{SyncLogic.LocalLanIPv4()}:{_syncReceiver.Port}";

    private void BuildPrivacySettings()
    {
        var panel = Section("安全与隐私");
        panel.Children.Add(Txt(
            "受保护分组在锁定时不会出现在直播、搜索、喜欢和历史里。解锁后直播可见；从受保护频道切到普通频道会自动上锁。密码可设可不设，由你决定。",
            13, color: SubFg()));

        var groupsBox = Input("受保护分组名，多个用逗号分隔",
            string.Join(",", _settings.ProtectedGroups), width: 520);
        panel.Children.Add(Row(groupsBox, Btn("保存分组", () =>
        {
            _settings.ProtectedGroups = (groupsBox.Text ?? "")
                .Split(',', '，')
                .Select(g => g.Trim())
                .Where(g => g.Length > 0)
                .ToList();
            SettingsStore.Save(_settings);
            StatusText.Text = "受保护分组已保存";
            BuildPage();
        })));

        var passwordBox = Input("设置密码（留空清除密码）", width: 300, password: true);
        panel.Children.Add(Row(passwordBox,
            Btn("设置密码", () =>
            {
                PrivacyGate.SetPassword(_settings, passwordBox.Text);
                SettingsStore.Save(_settings);
                StatusText.Text = _settings.PrivacyPasswordHash.Length > 0
                    ? "隐私密码已设置" : "隐私密码已清除";
                BuildPage();
            }),
            Txt(_settings.PrivacyPasswordHash.Length > 0 ? "当前已设置密码" : "当前未设置密码",
                13, color: SubFg())));

        if (_privacy.Unlocked)
        {
            panel.Children.Add(Row(
                Txt("当前状态：已解锁，受保护频道在直播中可见", 14, color: AccentFg()),
                Btn("立即上锁", () =>
                {
                    _privacy.Lock();
                    StatusText.Text = "已上锁";
                    BuildPage();
                })));
        }
        else
        {
            var unlockBox = Input("输入密码解锁（未设密码可直接解锁）", width: 320, password: true);
            panel.Children.Add(Row(unlockBox, Btn("解锁", () =>
            {
                if (_privacy.TryUnlock(_settings, unlockBox.Text))
                {
                    StatusText.Text = "已解锁";
                    BuildPage();
                }
                else StatusText.Text = "密码不正确";
            })));
        }

        panel.Children.Add(Btn("隐藏本栏目", () =>
        {
            _privacy.HideSection();
            BuildPage();
        }));
    }

    private void BuildSoundSettings()
    {
        var panel = Section("声音与字幕");
        var volumeLabel = Txt($"音量：{_settings.Volume}", 14);
        var volume = new Slider
        {
            Minimum = 0, Maximum = 100, Width = 320,
            Value = _settings.Volume,
        };
        volume.ValueChanged += (_, e) =>
        {
            _settings.Volume = (int)e.NewValue;
            volumeLabel.Text = $"音量：{_settings.Volume}";
            VolumeSlider.Value = _settings.Volume;
        };
        volume.PointerReleased += (_, _) => SettingsStore.Save(_settings);
        panel.Children.Add(Row(volumeLabel, volume));
        panel.Children.Add(Txt(
            "字幕由播放组件自动加载片源内嵌字幕和同目录字幕文件；本端暂未提供字幕轨手动切换，如实标注，不做假开关。",
            13, color: SubFg()));
    }

    private void BuildNetworkCacheSettings()
    {
        var panel = Section("网络与缓存");
        long posterBytes = 0;
        var posterCount = 0;
        try
        {
            if (Directory.Exists(LibraryCache.PosterDir))
            {
                foreach (var file in Directory.EnumerateFiles(LibraryCache.PosterDir))
                {
                    posterBytes += new FileInfo(file).Length;
                    posterCount++;
                }
            }
        }
        catch { /* size is informational */ }
        panel.Children.Add(Txt(
            $"海报缓存 {posterCount} 张，约 {posterBytes / 1024.0 / 1024.0:F1} MB；" +
            $"影视库缓存 {_media.Count} 部（{(_libraryComplete ? "完整" : "未完成")}）。" +
            "清除缓存不会动订阅和挂载记录。",
            13, color: SubFg()));
        panel.Children.Add(Row(
            Btn("清除海报缓存", () =>
            {
                try
                {
                    if (Directory.Exists(LibraryCache.PosterDir))
                        Directory.Delete(LibraryCache.PosterDir, recursive: true);
                    _imageCache.Clear();
                    StatusText.Text = "海报缓存已清除";
                }
                catch (Exception ex)
                {
                    CrashLog.Append("clear-poster-cache", ex);
                    StatusText.Text = "清除海报缓存失败，请稍后重试";
                }
                BuildPage();
            }),
            Btn("清除影视库缓存", () =>
            {
                _media = new List<MediaItem>();
                _libraryComplete = false;
                _libraryLastCompleteUtc = DateTime.MinValue;
                LibraryCache.SaveSnapshot(_media, complete: false, DateTime.MinValue);
                StatusText.Text = "影视库缓存已清除，下次打开会重新扫描（挂载记录未动）";
                BuildPage();
            })));
    }

    private void BuildUpdateAboutSettings()
    {
        var panel = Section("更新与关于");
        panel.Children.Add(Txt(
            $"Bulusky for Linux {UpdateLogic.CurrentVersion()}（{UpdateLogic.ArchToken()}）· " +
            "纯播放器，无内置内容源。播放依赖系统 libvlc（Ubuntu：sudo apt install vlc）。" +
            "配置保存在本机配置目录，升级不会覆盖订阅和挂载记录。",
            13, color: SubFg()));
        if (_updateStatus.Length > 0)
            panel.Children.Add(Txt(_updateStatus, 14, color: AccentFg()));
        var actions = new StackPanel
        {
            Orientation = Orientation.Horizontal, Spacing = 6,
        };
        actions.Children.Add(Btn("检查更新", () => _ = CheckUpdateAsync()));
        if (_pendingUpdateAsset is not null)
        {
            actions.Children.Add(Btn(
                $"下载更新包（{_pendingUpdateAsset.Name}）",
                () => _ = DownloadUpdateAsync()));
        }
        panel.Children.Add(actions);
        panel.Children.Add(Txt(
            "更新从 GitHub Releases 正式版获取，按本机架构（x64/arm64 分开）匹配 Linux 包，" +
            "下载后校验 SHA-256（发布提供校验和时）。安装需你确认执行，不会静默安装。",
            13, color: SubFg()));
    }

    private async Task CheckUpdateAsync()
    {
        _updateStatus = "正在检查更新…";
        BuildPage();
        var result = await UpdateLogic.CheckAsync(_http);
        _updateStatus = result.Message;
        _pendingUpdateAsset = result.Outcome == UpdateLogic.CheckOutcome.UpdateAvailable
            ? result.Asset : null;
        StatusText.Text = result.Message;
        BuildPage();
    }

    private async Task DownloadUpdateAsync()
    {
        if (_pendingUpdateAsset is null) return;
        var asset = _pendingUpdateAsset;
        _updateStatus = $"正在下载 {asset.Name}…";
        BuildPage();
        try
        {
            var (path, verified) = await UpdateLogic.DownloadAsync(_http, asset);
            var installHint = asset.Name.EndsWith(".deb", StringComparison.OrdinalIgnoreCase)
                ? $"安装命令：sudo apt install \"{path}\""
                : asset.Name.EndsWith(".AppImage", StringComparison.OrdinalIgnoreCase)
                    ? $"运行方式：chmod +x \"{path}\" 后直接运行"
                    : $"文件位置：{path}";
            _updateStatus =
                $"下载完成：{path}。" +
                (verified
                    ? "SHA-256 校验通过。"
                    : "该发布未提供 SHA-256 校验和，未做哈希校验，如实标注。") +
                installHint + "。订阅和挂载记录不会被覆盖。";
            _pendingUpdateAsset = null;
        }
        catch (Exception ex)
        {
            CrashLog.Append("update-download", ex);
            _updateStatus = "下载更新失败：" + PlaybackLogic.FriendlyError(ex);
        }
        StatusText.Text = _updateStatus;
        BuildPage();
    }

    private void BuildDonationSettings()
    {
        var panel = Section("支持与打赏");
        panel.Children.Add(Txt(
            "Bulusky 免费使用，打赏完全自愿，不解锁任何功能。打赏二维码尚未配置，" +
            "配置后会显示在这里；在此之前不放假二维码、不放假链接。",
            13, color: SubFg()));
    }
}

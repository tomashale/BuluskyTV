using Avalonia;
using Avalonia.Controls;
using Avalonia.Layout;
using Avalonia.Media;
using Avalonia.Media.Imaging;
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

    private void BuildSettingsPage()
    {
        PagePanel.Children.Add(HeaderRow("设置", "订阅、挂载、外观、播放与同步"));
        BuildSubscriptionSettings();
        BuildMountSettings();
        BuildAppearanceSettings();
        BuildPlaybackSettings();
        BuildShortcutSettings();
        BuildSyncSettings();
        if (_privacy.SectionRevealed) BuildPrivacySettings();
        BuildAboutSettings();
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
        var panel = Section("影视库挂载");
        panel.Children.Add(Txt(
            "只播放你自己来源里的影片，没有内置内容。账号密码加密保存在本机，不上传任何服务器。",
            13, color: SubFg()));
        if (_settings.Mounts.Count == 0)
            panel.Children.Add(Txt("还没有挂载。", 14, color: SubFg()));
        foreach (var mount in _settings.Mounts.ToList())
        {
            var captured = mount;
            panel.Children.Add(Row(
                Txt($"{mount.Name} · {mount.Kind} · {MaskSubscription(mount.Url)}", 14),
                Btn("刷新", () => _ = RefreshLibraryAsync()),
                Btn("删除", () =>
                {
                    _settings.Mounts.Remove(captured);
                    _media.RemoveAll(m => m.SourceName == captured.Name);
                    LibraryCache.SaveIndex(_media);
                    SettingsStore.Save(_settings);
                    BuildPage();
                })));
        }

        var kindBox = new ComboBox
        {
            ItemsSource = new List<string> { "WebDAV", "Emby", "Jellyfin", "本地目录" },
            SelectedIndex = 0,
            Width = 150,
        };
        var nameBox = Input("名称（例如：家里 NAS）", width: 220);
        var urlBox = Input("地址（https://… 或本地文件夹路径）", width: 420);
        var userBox = Input("账号（本地目录可留空）", width: 220);
        var passwordBox = Input("密码（本地目录可留空）", width: 220, password: true);
        panel.Children.Add(Row(kindBox, nameBox, urlBox));
        panel.Children.Add(Row(userBox, passwordBox, Btn("添加挂载并扫描", () =>
        {
            var kind = kindBox.SelectedItem?.ToString() switch
            {
                "本地目录" => "Local",
                var k => k ?? "WebDAV",
            };
            var url = urlBox.Text?.Trim() ?? "";
            if (url.Length == 0)
            {
                StatusText.Text = "请填写挂载地址";
                return;
            }
            if (kind != "Local" && !Uri.TryCreate(url, UriKind.Absolute, out _))
            {
                StatusText.Text = "挂载地址格式不正确";
                return;
            }
            var name = nameBox.Text?.Trim() ?? "";
            if (name.Length == 0) name = kind + " 来源";
            var baseName = name;
            var n = 2;
            while (_settings.Mounts.Any(m => m.Name == name)) name = $"{baseName} {n++}";
            _settings.Mounts.Add(new MountConfig
            {
                Name = name,
                Kind = kind,
                Url = url,
                Username = userBox.Text?.Trim() ?? "",
                PasswordEncrypted = CredentialVault.Encrypt(
                    passwordBox.Text ?? "", SettingsStore.KeyFilePath),
            });
            SettingsStore.Save(_settings);
            StatusText.Text = "挂载已添加，正在扫描…";
            BuildPage();
            _ = RefreshLibraryAsync();
        })));
    }

    private void BuildAppearanceSettings()
    {
        var panel = Section("外观");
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
            "说明：顶栏和详情层使用 Avalonia 真实 Acrylic 背景模糊；卡片是连续背景上的半透明层（Linux 桌面降级，如实标注）。正常模式为实心，跟随系统随系统深浅色切换。",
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
        var panel = Section("播放与解码");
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
        panel.Children.Add(Row(
            Txt($"已记住 {_settings.ChannelDecodeMode.Count} 个频道的解码方式", 14, color: SubFg()),
            Btn("清除解码记忆", () =>
            {
                _settings.ChannelDecodeMode.Clear();
                SettingsStore.Save(_settings);
                StatusText.Text = "解码记忆已清除";
                BuildPage();
            })));
    }

    private void BuildShortcutSettings()
    {
        var panel = Section("桌面快捷键");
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
        var panel = Section("局域网扫码同步");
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

    private void BuildAboutSettings()
    {
        var panel = Section("关于");
        panel.Children.Add(Txt(
            "Bulusky for Linux 0.2.0 · 纯播放器，无内置内容源。播放依赖系统 libvlc（Ubuntu：sudo apt install vlc）。配置保存在本机配置目录，升级不会覆盖订阅和挂载记录。",
            13, color: SubFg()));
    }
}

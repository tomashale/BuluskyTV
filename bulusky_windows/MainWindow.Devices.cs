// v21 登录设备管理（本地，无云端，诚实边界）：
// - 本机首次建档案自动注册为设备，设备ID本机生成持久化（settings.json）。
// - 扫码同步成功登记对方设备，设备名单随后续同步在各端合并（SyncPayload.Devices[]）。
// - 主设备默认第一台/手机端，可手动设置，主设备标记随同步。
// - 移除设备只删本地记录并撤销配对信任（墓碑随同步防复活，再次同步需重新扫码配对）；
//   无云端不能远程踢下线/远程擦除，移除不影响对方设备上已有的数据，不假装远程控制。
using System;
using System.Collections.Generic;
using System.Linq;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;

namespace BuluskyTV.Windows;

public sealed partial class MainWindow
{
    // v21 本地设备记录：只存设备名/平台/时间，不存任何凭据
    public sealed class DeviceRecord
    {
        public string Id { get; set; } = string.Empty;
        public string Name { get; set; } = string.Empty;
        public string Platform { get; set; } = string.Empty; // Windows / iPhone / Android TV / ...
        public string Kind { get; set; } = "unknown";        // phone / tv / computer / tablet / unknown
        public long FirstSeenUnix { get; set; }
        public long LastSyncUnix { get; set; }
    }

    // v21 移除墓碑：随同步传播，防止被移除设备从其他端名单里复活；
    // 该设备本人重新扫码同步（LastSync 更新于墓碑）时视为重新配对，墓碑清除。
    public sealed class DeviceTombstone
    {
        public string Id { get; set; } = string.Empty;
        public long RemovedAtUnix { get; set; }
    }

    private static long NowUnix() => DateTimeOffset.UtcNow.ToUnixTimeSeconds();

    // 设备ID本机生成并持久化；无档案时也先生成ID，建档案时再登记为设备
    private string EnsureLocalDeviceId()
    {
        if (string.IsNullOrWhiteSpace(_settings.LocalDeviceId))
            _settings.LocalDeviceId = Guid.NewGuid().ToString("N");
        return _settings.LocalDeviceId;
    }

    private DeviceRecord LocalDeviceRecord(long lastSyncUnix)
    {
        return new DeviceRecord
        {
            Id = EnsureLocalDeviceId(),
            Name = Environment.MachineName,
            Platform = "Windows",
            Kind = "computer",
            FirstSeenUnix = lastSyncUnix,
            LastSyncUnix = lastSyncUnix
        };
    }

    // 本机首次建档案自动注册；已有档案的旧版升级也在此补登记。返回是否有变更需落盘。
    private bool EnsureLocalDeviceRegistered()
    {
        _settings.Devices ??= new List<DeviceRecord>();
        _settings.RemovedDevices ??= new List<DeviceTombstone>();
        bool changed = string.IsNullOrWhiteSpace(_settings.LocalDeviceId);
        EnsureLocalDeviceId();
        if ((_settings.Profiles?.Count ?? 0) == 0) return changed; // 无档案不登记，空状态引导先挂载
        long now = NowUnix();
        DeviceRecord? local = _settings.Devices.FirstOrDefault(d => d.Id == _settings.LocalDeviceId);
        if (local == null)
        {
            _settings.Devices.Add(LocalDeviceRecord(now));
            changed = true;
        }
        else
        {
            if (local.Name != Environment.MachineName) { local.Name = Environment.MachineName; changed = true; }
            if (local.Platform != "Windows" || local.Kind != "computer")
            { local.Platform = "Windows"; local.Kind = "computer"; changed = true; }
            if (local.FirstSeenUnix <= 0) { local.FirstSeenUnix = now; changed = true; }
        }
        // 本机被别端移除过又在本机继续使用：本机记录保留，墓碑不删本机（等下次同步重新配对传播）
        if (EnsureMainDevice()) changed = true;
        return changed;
    }

    // 主设备默认：已有有效主设备不动；否则优先手机端，其次最早登记的一台
    private bool EnsureMainDevice()
    {
        _settings.Devices ??= new List<DeviceRecord>();
        if (_settings.Devices.Count == 0) return false;
        if (_settings.Devices.Any(d => d.Id == _settings.MainDeviceId)) return false;
        DeviceRecord pick = _settings.Devices
            .OrderBy(d => d.Kind == "phone" ? 0 : 1)
            .ThenBy(d => d.FirstSeenUnix <= 0 ? long.MaxValue : d.FirstSeenUnix)
            .First();
        _settings.MainDeviceId = pick.Id;
        return true;
    }

    // 合并一台设备记录（同步收到）：墓碑更新于其最近同步则不复活；本人新同步则清墓碑重新配对
    private void MergeDeviceRecord(DeviceRecord incoming, bool isSenderItself)
    {
        if (incoming == null || string.IsNullOrWhiteSpace(incoming.Id)) return;
        _settings.Devices ??= new List<DeviceRecord>();
        _settings.RemovedDevices ??= new List<DeviceTombstone>();
        DeviceTombstone? tomb = _settings.RemovedDevices.FirstOrDefault(t => t.Id == incoming.Id);
        if (tomb != null)
        {
            if (!isSenderItself && incoming.LastSyncUnix <= tomb.RemovedAtUnix) return; // 已移除，不复活
            _settings.RemovedDevices.Remove(tomb); // 本人重新扫码配对，撤销墓碑
        }
        DeviceRecord? exist = _settings.Devices.FirstOrDefault(d => d.Id == incoming.Id);
        if (exist == null)
        {
            _settings.Devices.Add(new DeviceRecord
            {
                Id = incoming.Id,
                Name = string.IsNullOrWhiteSpace(incoming.Name) ? "未命名设备" : incoming.Name.Trim(),
                Platform = string.IsNullOrWhiteSpace(incoming.Platform) ? "未知平台" : incoming.Platform.Trim(),
                Kind = NormalizeDeviceKind(incoming.Kind, incoming.Platform),
                FirstSeenUnix = incoming.FirstSeenUnix > 0 ? incoming.FirstSeenUnix : NowUnix(),
                LastSyncUnix = incoming.LastSyncUnix
            });
        }
        else
        {
            if (!string.IsNullOrWhiteSpace(incoming.Name)) exist.Name = incoming.Name.Trim();
            if (!string.IsNullOrWhiteSpace(incoming.Platform)) exist.Platform = incoming.Platform.Trim();
            exist.Kind = NormalizeDeviceKind(incoming.Kind, exist.Platform);
            if (exist.FirstSeenUnix <= 0 || (incoming.FirstSeenUnix > 0 && incoming.FirstSeenUnix < exist.FirstSeenUnix))
                exist.FirstSeenUnix = incoming.FirstSeenUnix;
            exist.LastSyncUnix = Math.Max(exist.LastSyncUnix, incoming.LastSyncUnix);
        }
    }

    private static string NormalizeDeviceKind(string? kind, string? platform)
    {
        string k = (kind ?? string.Empty).Trim().ToLowerInvariant();
        if (k is "phone" or "tv" or "computer" or "tablet") return k;
        string p = (platform ?? string.Empty).ToLowerInvariant();
        if (p.Contains("tv") || p.Contains("tvos")) return "tv";
        if (p.Contains("iphone") || p.Contains("android") && !p.Contains("tv")) return "phone";
        if (p.Contains("ipad") || p.Contains("tablet")) return "tablet";
        if (p.Contains("windows") || p.Contains("mac") || p.Contains("linux")) return "computer";
        return "unknown";
    }

    // 同步发送成功后更新本机最近同步时间（对方登记由对方在接收时做，本机名单靠对方回同步合并）
    private void TouchLocalDeviceSync()
    {
        if (EnsureLocalDeviceRegistered())
        {
            DeviceRecord? local = _settings.Devices.FirstOrDefault(d => d.Id == _settings.LocalDeviceId);
            if (local != null) local.LastSyncUnix = NowUnix();
            SaveSettingsToDisk();
            RefreshDevicesUi();
        }
        else
        {
            DeviceRecord? local = _settings.Devices.FirstOrDefault(d => d.Id == _settings.LocalDeviceId);
            if (local != null) { local.LastSyncUnix = NowUnix(); SaveSettingsToDisk(); RefreshDevicesUi(); }
        }
    }

    private static string DeviceGlyph(string kind) => kind switch
    {
        "phone" => "\uE8EA",    // CellPhone 线条图标
        "tv" => "\uE7F4",       // TVMonitor
        "tablet" => "\uE70A",   // Tablet
        _ => "\uE977"           // PC1 电脑/未知
    };

    private static string FormatSyncTime(long unix)
    {
        if (unix <= 0) return "尚未同步";
        DateTime local = DateTimeOffset.FromUnixTimeSeconds(unix).LocalDateTime;
        return "最近同步 " + local.ToString("yyyy-MM-dd HH:mm");
    }

    private Border BuildDeviceRow(DeviceRecord d, bool isMain)
    {
        bool isLocal = d.Id == _settings.LocalDeviceId;
        var grid = new Grid { ColumnSpacing = 12 };
        grid.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        grid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        grid.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });

        var icon = new FontIcon
        {
            Glyph = DeviceGlyph(d.Kind),
            FontSize = 30,
            Foreground = new SolidColorBrush(global::Windows.UI.Color.FromArgb(255, 43, 217, 167)),
            VerticalAlignment = VerticalAlignment.Center
        };
        Grid.SetColumn(icon, 0);
        grid.Children.Add(icon);

        var texts = new StackPanel { Spacing = 2, VerticalAlignment = VerticalAlignment.Center };
        texts.Children.Add(new TextBlock
        {
            Text = d.Name + (isLocal ? "（本机）" : string.Empty) + (isMain ? " · 主设备" : string.Empty),
            FontSize = 15,
            FontWeight = Microsoft.UI.Text.FontWeights.SemiBold,
            Foreground = new SolidColorBrush(global::Windows.UI.Color.FromArgb(255, 245, 248, 255)),
            TextTrimming = TextTrimming.CharacterEllipsis
        });
        texts.Children.Add(new TextBlock
        {
            Text = d.Platform + " · " + FormatSyncTime(d.LastSyncUnix),
            FontSize = 12,
            Foreground = new SolidColorBrush(global::Windows.UI.Color.FromArgb(255, 150, 168, 196))
        });
        Grid.SetColumn(texts, 1);
        grid.Children.Add(texts);

        var actions = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 8, VerticalAlignment = VerticalAlignment.Center };
        if (!isMain)
        {
            var mainBtn = new Button
            {
                Content = "设为主设备",
                Tag = d.Id,
                Padding = new Thickness(12, 5, 12, 5),
                CornerRadius = new CornerRadius(18),
                BorderThickness = new Thickness(0),
                Background = RefractionGlassBrushResource(),
                Foreground = new SolidColorBrush(global::Windows.UI.Color.FromArgb(255, 245, 248, 255))
            };
            mainBtn.Click += OnSetMainDeviceClicked;
            actions.Children.Add(mainBtn);
        }
        if (!isLocal)
        {
            var removeBtn = new Button
            {
                Content = "移除",
                Tag = d.Id,
                Padding = new Thickness(12, 5, 12, 5),
                CornerRadius = new CornerRadius(18),
                BorderThickness = new Thickness(0),
                Background = RefractionGlassBrushResource(),
                Foreground = new SolidColorBrush(global::Windows.UI.Color.FromArgb(255, 251, 113, 133))
            };
            removeBtn.Click += OnRemoveDeviceClicked;
            actions.Children.Add(removeBtn);
        }
        Grid.SetColumn(actions, 2);
        grid.Children.Add(actions);

        return new Border
        {
            Background = new SolidColorBrush(global::Windows.UI.Color.FromArgb(26, 255, 255, 255)),
            CornerRadius = new CornerRadius(16),
            Padding = new Thickness(14, 10, 14, 10),
            Child = grid
        };
    }

    private void RefreshDevicesUi()
    {
        if (DeviceListPanel == null) return;
        bool hasProfile = (_settings.Profiles?.Count ?? 0) > 0;
        if (hasProfile) EnsureLocalDeviceRegistered();
        _settings.Devices ??= new List<DeviceRecord>();

        if (DeviceEmptyText != null)
            DeviceEmptyText.Visibility = hasProfile ? Visibility.Collapsed : Visibility.Visible;
        if (DeviceSectionPanel != null)
            DeviceSectionPanel.Visibility = hasProfile ? Visibility.Visible : Visibility.Collapsed;
        if (!hasProfile) return;

        EnsureMainDevice();
        DeviceRecord? main = _settings.Devices.FirstOrDefault(d => d.Id == _settings.MainDeviceId);
        if (MainDevicePanel != null)
        {
            MainDevicePanel.Children.Clear();
            if (main != null) MainDevicePanel.Children.Add(BuildDeviceRow(main, isMain: true));
        }
        DeviceListPanel.Children.Clear();
        // v36: 主设备已在上方主设备卡显示，列表只列其他设备，避免同一台出现两次
        var others = _settings.Devices
            .Where(d => d.Id != _settings.MainDeviceId)
            .OrderByDescending(d => d.Id == _settings.LocalDeviceId)
            .ThenByDescending(d => d.LastSyncUnix)
            .ToList();
        if (others.Count == 0)
        {
            DeviceListPanel.Children.Add(new TextBlock
            {
                Text = "暂无其他登录设备，扫码同步后会出现在这里。",
                FontSize = 12,
                Foreground = new SolidColorBrush(global::Windows.UI.Color.FromArgb(255, 150, 168, 196)),
                TextWrapping = TextWrapping.Wrap
            });
        }
        foreach (DeviceRecord d in others)
        {
            DeviceListPanel.Children.Add(BuildDeviceRow(d, isMain: false));
        }
    }

    private void OnSetMainDeviceClicked(object sender, RoutedEventArgs e)
    {
        if (sender is Button btn && btn.Tag is string id
            && (_settings.Devices ?? new List<DeviceRecord>()).Any(d => d.Id == id))
        {
            _settings.MainDeviceId = id;
            SaveSettingsToDisk();
            RefreshDevicesUi();
            if (DeviceStatusText != null)
                DeviceStatusText.Text = "已设为主设备，标记会随下次扫码同步到其他设备。";
        }
    }

    private async void OnRemoveDeviceClicked(object sender, RoutedEventArgs e)
    {
        if (sender is not Button btn || btn.Tag is not string id) return;
        DeviceRecord? target = (_settings.Devices ?? new List<DeviceRecord>()).FirstOrDefault(d => d.Id == id);
        if (target == null || id == _settings.LocalDeviceId) return;
        var dlg = new ContentDialog
        {
            Title = "移除设备",
            Content = $"移除「{target.Name}」？\n\n无云端：这只删除本机的设备记录并撤销配对信任，移除名单随下次同步传播；不能远程踢下线或远程擦除，对方设备上已有的数据不受影响。对方再次同步需重新扫码配对。",
            PrimaryButtonText = "移除",
            CloseButtonText = "取消",
            DefaultButton = ContentDialogButton.Close,
            XamlRoot = this.Content.XamlRoot
        };
        if (await dlg.ShowAsync() != ContentDialogResult.Primary) return;
        _settings.Devices.Remove(target);
        _settings.RemovedDevices ??= new List<DeviceTombstone>();
        _settings.RemovedDevices.RemoveAll(t => t.Id == id);
        _settings.RemovedDevices.Add(new DeviceTombstone { Id = id, RemovedAtUnix = NowUnix() });
        if (_settings.MainDeviceId == id) _settings.MainDeviceId = string.Empty;
        EnsureMainDevice();
        SaveSettingsToDisk();
        RefreshDevicesUi();
        if (DeviceStatusText != null)
            DeviceStatusText.Text = $"已移除「{target.Name}」并撤销配对信任；对方再次同步需重新扫码配对。无云端，不能远程踢下线。";
    }
}

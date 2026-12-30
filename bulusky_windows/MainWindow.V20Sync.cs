// v20 sync: Windows parity with Android v20 behaviour (desktop-adapted).
// - Library: cached wall first; auto scan only when cache empty / last scan
//   incomplete / last complete scan older than 12h. Batch merges never roll
//   the wall back; deletions are removed only after a mount completes.
// - Mount form: 8-type icon switch over one fixed form (+ cloud types row).
// - Splash: icon first, then B-u-l-u-s-k-y whole letters, skippable, and
//   deferred until after the first frame so heavy ctor work cannot skip it.
using System;
using System.Collections.Generic;
using System.Linq;
using System.Threading.Tasks;
using Microsoft.UI.Dispatching;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Media.Animation;
using Windows.Storage;
using Windows.Storage.Pickers;
using WinRT.Interop;

namespace BuluskyTV.Windows;

public sealed partial class MainWindow
{
    // ---------- catalog completeness metadata (per mount) ----------
    // Complete == null means a legacy cache written before v20 (no metadata):
    // treated as "completeness unknown", which triggers one incremental
    // check, after which real metadata exists.
    private sealed class CatalogCompleteness
    {
        public bool? Complete;
        public DateTimeOffset? LastCompleteAtUtc;
    }

    private readonly Dictionary<string, CatalogCompleteness> _catalogCompletenessByMount =
        new(StringComparer.OrdinalIgnoreCase);

    private static readonly TimeSpan CatalogAutoScanMaxAge = TimeSpan.FromHours(12);

    // Auto-scan policy (Android v20 parity). Manual refresh bypasses this.
    private bool ShouldAutoScanCatalog(out string reason)
    {
        reason = "";
        if (_mountCreds.Count == 0) return false;
        bool allCompleteFresh = true;
        foreach (string label in _mountCreds.Keys)
        {
            if (!_catalogCompletenessByMount.TryGetValue(label, out var meta) || meta == null)
            {
                allCompleteFresh = false;
                reason = "有挂载尚无完整扫描记录";
                break;
            }
            if (meta.Complete != true)
            {
                allCompleteFresh = false;
                reason = meta.Complete == false ? "上次扫描未完成" : "缓存完整性未知";
                break;
            }
            if (meta.LastCompleteAtUtc == null
                || DateTimeOffset.UtcNow - meta.LastCompleteAtUtc.Value > CatalogAutoScanMaxAge)
            {
                allCompleteFresh = false;
                reason = "距上次完整扫描已超过 12 小时";
                break;
            }
        }
        if (allCompleteFresh) return false;
        if (_allCatalogItems.Count == 0 && reason.Length == 0)
            reason = "本地缓存为空";
        return true;
    }

    private bool CatalogHasIncompleteCache =>
        _mountCreds.Keys.Any(label =>
            !_catalogCompletenessByMount.TryGetValue(label, out var meta)
            || meta == null || meta.Complete != true);

    // ---------- stable merge + true-duplicate dedupe ----------
    // Union merge for scan batches: items already on the wall keep their
    // position (fresh data replaces them in place), unseen old items are
    // retained, brand-new items append. The wall count therefore never
    // rolls back mid-scan, and a deleted title only disappears when the
    // mount's complete result replaces its segment at scan end.
    private static List<BuluskyTV.Windows.Services.MediaCatalogItem> MergeCatalogBatch(
        List<BuluskyTV.Windows.Services.MediaCatalogItem> oldMountItems,
        List<BuluskyTV.Windows.Services.MediaCatalogItem> snapshot)
    {
        var freshByKey = new Dictionary<string, BuluskyTV.Windows.Services.MediaCatalogItem>(
            StringComparer.OrdinalIgnoreCase);
        foreach (var item in snapshot)
            foreach (string key in CatalogIdentityKeys(item))
                if (!freshByKey.ContainsKey(key)) freshByKey[key] = item;

        var used = new HashSet<BuluskyTV.Windows.Services.MediaCatalogItem>();
        var merged = new List<BuluskyTV.Windows.Services.MediaCatalogItem>(
            oldMountItems.Count + snapshot.Count);
        foreach (var old in oldMountItems)
        {
            BuluskyTV.Windows.Services.MediaCatalogItem? fresh = null;
            foreach (string key in CatalogIdentityKeys(old))
                if (freshByKey.TryGetValue(key, out fresh)) break;
            if (fresh != null && used.Add(fresh)) merged.Add(fresh);
            else if (fresh == null) merged.Add(old); // not seen yet: keep, never roll back
            // fresh already placed via an earlier old twin: skip the duplicate slot
        }
        foreach (var item in snapshot)
            if (used.Add(item)) merged.Add(item);
        return DedupeCatalogItems(merged);
    }

    // True duplicates only: same mount and identical play address (or the
    // identical episode-address set). Same title at different addresses
    // (different folder/version) is kept, matching Android v20.
    private static List<BuluskyTV.Windows.Services.MediaCatalogItem> DedupeCatalogItems(
        List<BuluskyTV.Windows.Services.MediaCatalogItem> items)
    {
        var seen = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        var result = new List<BuluskyTV.Windows.Services.MediaCatalogItem>(items.Count);
        foreach (var item in items)
        {
            string addressKey = CatalogAddressKey(item);
            if (addressKey.Length == 0 || seen.Add((item.SourceMountKey ?? "") + "|" + addressKey))
                result.Add(item);
        }
        return result;
    }

    private static string CatalogAddressKey(BuluskyTV.Windows.Services.MediaCatalogItem item)
    {
        if (!string.IsNullOrWhiteSpace(item.PlayUrl))
            return "url:" + item.PlayUrl.Trim();
        var episodeUrls = (item.Episodes ?? new List<BuluskyTV.Windows.Services.MediaEpisodeItem>())
            .Select(e => (e.PlayUrl ?? "").Trim())
            .Where(u => u.Length > 0)
            .OrderBy(u => u, StringComparer.OrdinalIgnoreCase)
            .ToList();
        if (episodeUrls.Count > 0)
            return "eps:" + string.Join("\n", episodeUrls);
        if (!string.IsNullOrWhiteSpace(item.RemoteFileId))
            return "rid:" + item.RemoteFileId.Trim();
        return "";
    }

    // ---------- mount form: icon switch, defaults, folder picker ----------
    private void OnMountTypeIconClicked(object sender, RoutedEventArgs e)
    {
        if (sender is not Button btn || btn.Tag is not string type) return;
        // Editing one mount then tapping another type exits edit mode and
        // starts a fresh add (Android v20 parity); credentials are cleared
        // so the previous mount's password never carries into a new add.
        if (!string.IsNullOrEmpty(_editingMountKey)
            && _mountCreds.TryGetValue(_editingMountKey, out var editing)
            && !string.Equals(editing.Type, type, StringComparison.OrdinalIgnoreCase))
        {
            _editingMountKey = null;
            MountPasswordBox.Password = string.Empty;
            if (MountTokenBox != null) MountTokenBox.Password = string.Empty;
            if (AddMountButton != null) AddMountButton.Content = "测试并挂载";
            if (CancelEditMountButton != null) CancelEditMountButton.Visibility = Visibility.Collapsed;
        }
        SelectMountTypeByName(type);
        UpdateMountFormForType(type);
        MountAddressBox?.Focus(FocusState.Programmatic);
    }

    private void RefreshMountTypeIconSelection(string selectedType)
    {
        foreach (var panel in new[] { MountTypeIconPanel, MountCloudTypePanel })
        {
            if (panel == null) continue;
            foreach (var child in panel.Children)
            {
                if (child is not Button btn || btn.Tag is not string type) continue;
                bool selected = string.Equals(type, selectedType, StringComparison.OrdinalIgnoreCase);
                btn.Background = selected
                    ? new SolidColorBrush(global::Windows.UI.Color.FromArgb(255, 43, 217, 167))
                    : new SolidColorBrush(global::Windows.UI.Color.FromArgb(0, 0, 0, 0));
                btn.Foreground = new SolidColorBrush(selected
                    ? global::Windows.UI.Color.FromArgb(255, 4, 16, 29)
                    : global::Windows.UI.Color.FromArgb(235, 255, 255, 255));
            }
        }
    }

    private void RefreshMountedListHeader()
    {
        if (MountedListHeaderText == null) return;
        MountedListHeaderText.Text = _mountedSources.Count == 0
            ? "已挂载（暂无）"
            : $"已挂载（{_mountedSources.Count} 个）";
    }

    // Host-only input gets the type's real default scheme/port; an address
    // the user already wrote with scheme/port/path is left untouched.
    private static string MountUrlWithDefaults(string type, string raw)
    {
        string addr = (raw ?? "").Trim();
        if (addr.Length == 0) return addr;
        (string scheme, int port) = type switch
        {
            "飞牛影视" => ("http", 8005),
            "极空间影视" => ("http", 8021),
            "绿联云" => ("https", 9443),
            "Emby" or "Jellyfin" => ("http", 8096),
            _ => ("", 0)
        };
        if (port == 0) return addr;
        string rest = addr;
        string? writtenScheme = null;
        int schemeEnd = addr.IndexOf("://", StringComparison.Ordinal);
        if (schemeEnd > 0)
        {
            writtenScheme = addr.Substring(0, schemeEnd);
            rest = addr.Substring(schemeEnd + 3);
        }
        // Anything beyond a bare host (path or explicit port) is the user's.
        if (rest.Contains('/') || rest.Contains(':')) return addr;
        return $"{writtenScheme ?? scheme}://{rest}:{port}";
    }

    private async void OnPickLocalFolderClicked(object sender, RoutedEventArgs e)
    {
        try
        {
            var picker = new FolderPicker();
            InitializeWithWindow.Initialize(picker, _mainWindowHwnd);
            picker.FileTypeFilter.Add("*");
            StorageFolder? folder = await picker.PickSingleFolderAsync();
            if (folder != null && !string.IsNullOrWhiteSpace(folder.Path))
            {
                MountAddressBox.Text = folder.Path;
                MountStatusText.Text = "已选择本地文件夹，点「测试并挂载」扫描登记。";
            }
        }
        catch (Exception ex)
        {
            BuluskyTV.Windows.Services.CrashLog.Append("folder-picker", ex);
            MountStatusText.Text = "打开文件夹选择失败，可直接在地址框填写本地路径。";
        }
    }

    // ---------- splash (icon, then whole letters, skippable) ----------
    private bool _splashFinished;
    private Storyboard? _splashStoryboard;

    private void OnSplashOverlayPointerPressed(object sender, Microsoft.UI.Xaml.Input.PointerRoutedEventArgs e)
        => FinishSplash();

    private void FinishSplash()
    {
        if (_splashFinished) return;
        _splashFinished = true;
        try { _splashStoryboard?.Stop(); } catch { }
        if (SplashOverlay != null)
        {
            SplashOverlay.Opacity = 0;
            SplashOverlay.Visibility = Visibility.Collapsed;
        }
        UpdateVideoVisibility();
    }

    private void PlaySplashAnimationDeferred()
    {
        if (SplashOverlay == null) { _splashFinished = true; return; }
        // Defer until the UI thread is free (ctor finished, first frame can
        // render). Starting the storyboard inside the ctor let the heavy
        // settings/catalog load consume the whole animation unseen.
        bool queued = DispatcherQueue.TryEnqueue(DispatcherQueuePriority.Low, () =>
        {
            if (_splashFinished) return;
            try
            {
                var uiSettings = new global::Windows.UI.ViewManagement.UISettings();
                if (!uiSettings.AnimationsEnabled) { FinishSplash(); return; }
            }
            catch { }
            try
            {
                var sb = new Storyboard();
                void AddFade(UIElement target, double from, double to, double beginMs, double durationMs)
                {
                    var anim = new DoubleAnimation
                    {
                        From = from,
                        To = to,
                        BeginTime = TimeSpan.FromMilliseconds(beginMs),
                        Duration = new Duration(TimeSpan.FromMilliseconds(durationMs)),
                        EasingFunction = new CubicEase { EasingMode = EasingMode.EaseOut }
                    };
                    Storyboard.SetTarget(anim, target);
                    Storyboard.SetTargetProperty(anim, "Opacity");
                    sb.Children.Add(anim);
                }
                if (SplashIconImage != null)
                {
                    AddFade(SplashIconImage, 0, 1, 0, 420);
                    var scale = new DoubleAnimation
                    {
                        From = 0.92,
                        To = 1.0,
                        Duration = new Duration(TimeSpan.FromMilliseconds(420)),
                        EasingFunction = new CubicEase { EasingMode = EasingMode.EaseOut }
                    };
                    if (SplashIconScale != null)
                    {
                        Storyboard.SetTarget(scale, SplashIconScale);
                        Storyboard.SetTargetProperty(scale, "ScaleX");
                        sb.Children.Add(scale);
                        var scaleY = new DoubleAnimation
                        {
                            From = 0.92,
                            To = 1.0,
                            Duration = new Duration(TimeSpan.FromMilliseconds(420)),
                            EasingFunction = new CubicEase { EasingMode = EasingMode.EaseOut }
                        };
                        Storyboard.SetTarget(scaleY, SplashIconScale);
                        Storyboard.SetTargetProperty(scaleY, "ScaleY");
                        sb.Children.Add(scaleY);
                    }
                }
                // B-u-l-u-s-k-y: whole letters one after another.
                var letters = new UIElement?[]
                {
                    SplashLetter0, SplashLetter1, SplashLetter2, SplashLetter3,
                    SplashLetter4, SplashLetter5, SplashLetter6
                };
                for (int i = 0; i < letters.Length; i++)
                    if (letters[i] != null)
                        AddFade(letters[i]!, 0, 1, 380 + i * 110, 300);
                AddFade(SplashOverlay, 1, 0, 1650, 420);
                sb.Completed += (_, _) => FinishSplash();
                _splashStoryboard = sb;
                sb.Begin();
                // Failsafe: never trap the user behind the splash.
                _ = Task.Delay(3200).ContinueWith(
                    _ => DispatcherQueue.TryEnqueue(FinishSplash),
                    TaskScheduler.Default);
            }
            catch (Exception ex)
            {
                BuluskyTV.Windows.Services.CrashLog.Append("splash", ex);
                FinishSplash();
            }
        });
        if (!queued) FinishSplash();
    }
}

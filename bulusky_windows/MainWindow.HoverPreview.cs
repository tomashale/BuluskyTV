// v54: Netflix-style hover preview for home/library cards and live channel rows.
// One shared second MediaPlayer (same LibVLC instance, own child HWND, always muted),
// one overlay card. Main playback and preview are mutually exclusive: if the main
// player is playing/paused/buffering, hover preview never starts. Protected content
// never previews. Failures are silent (poster/info card stays, no error UI, no
// failover, no watch history). Spec: Bulusky-悬停预览与直播焦点预览-规格.txt
using System;
using System.Collections.Generic;
using System.Linq;
using System.Threading.Tasks;
using LibVLCSharp.Shared;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media.Imaging;

namespace BuluskyTV.Windows;

public sealed partial class MainWindow
{
    private MediaPlayer? _previewPlayer;
    private nint _previewHwnd;
    private DispatcherTimer? _hoverArmTimer;
    private DispatcherTimer? _hoverStopTimer;
    private DispatcherTimer? _hoverLoopTimer;
    private DispatcherTimer? _hoverFailTimer;
    private int _hoverGen;
    private int _hoverPlayingGen = -1;
    private bool _previewActive;
    private bool _previewPlaying;
    private bool _previewIsChannel;
    private bool _previewInHero; // v59: catalog preview plays in the top Hero area
    private bool _previewSeekDone;
    private long _previewSeekTargetMs;
    private FrameworkElement? _hoverPendingElement;
    private BuluskyTV.Windows.Services.MediaCatalogItem? _hoverCatalogItem;
    private ChannelItem? _hoverChannel;
    private readonly HashSet<object> _hoverWiredContainers = new();
    private readonly Dictionary<string, DateTime> _hoverFailedUntil = new();

    // ---------- wiring ----------
    private void WireHoverPreviewInit()
    {
        try
        {
            if (ChannelListView != null)
            {
                ChannelListView.ContainerContentChanging += (_, args) =>
                {
                    try
                    {
                        var c = args.ItemContainer;
                        if (c == null || !_hoverWiredContainers.Add(c)) return;
                        c.PointerEntered += (_, _) => OnChannelRowHoverEntered(c);
                        c.PointerExited += (_, _) => OnHoverElementExited();
                    }
                    catch { }
                };
                ChannelListView.PointerWheelChanged += (_, _) => StopHoverPreview();
                if (ChannelCategoryListView != null)
                    ChannelCategoryListView.PointerWheelChanged += (_, e) =>
                    {
                        var delta = e.GetCurrentPoint(ChannelCategoryListView).Properties.MouseWheelDelta;
                        ScrollCategoryStrip(delta > 0 ? -160 : 160); // v61
                        e.Handled = true;
                    };
            }
            if (LibraryHomePanel != null)
            {
                LibraryHomePanel.ViewChanged += (_, _) => { if (!_previewInHero) StopHoverPreview(); }; // v59
                LibraryHomePanel.PointerWheelChanged += (_, _) => StopHoverPreview();
            }
            foreach (var row in new ListViewBase?[] { RecentAddedRow, CategoryRow, AiRecommendRow, MediaPosterGrid })
            {
                if (row != null) row.PointerWheelChanged += (_, _) => StopHoverPreview();
            }
        }
        catch { }
    }

    private bool HoverPreviewAllowed()
    {
        try
        {
            if (!_settings.HoverPreviewEnabled) return false;
            if (SettingsOverlayPanel != null && SettingsOverlayPanel.Visibility == Visibility.Visible) return false;
            if (SearchOverlayPanel != null && SearchOverlayPanel.Visibility == Visibility.Visible) return false;
            if (_vlcPlayer != null)
            {
                var st = _vlcPlayer.State;
                if (st == VLCState.Playing || st == VLCState.Paused || st == VLCState.Buffering || st == VLCState.Opening)
                    return false; // main playback wins, never double-stream
            }
            return true;
        }
        catch { return false; }
    }

    private bool HoverRecentlyFailed(string key)
        => _hoverFailedUntil.TryGetValue(key, out var until) && DateTime.Now < until;

    // ---------- catalog cards (home rows + poster grid) ----------
    private void OnCatalogCardHoverEntered(FrameworkElement element)
    {
        try
        {
            _hoverStopTimer?.Stop();
            if (_previewActive) return;
            if (_libraryScanning) return; // v20: no preview streaming while scanning
            if (!HoverPreviewAllowed()) return;
            var item = (element as ContentControl)?.Content as BuluskyTV.Windows.Services.MediaCatalogItem
                       ?? element.DataContext as BuluskyTV.Windows.Services.MediaCatalogItem;
            if (item == null) return;
            if (IsProtectedGroupName(item.Category) || IsProtectedGroupName(item.Genre)) return; // protected: never preview
            bool playable = !string.IsNullOrWhiteSpace(item.PlayUrl)
                            || (item.Episodes != null && item.Episodes.Count > 0)
                            || !string.IsNullOrWhiteSpace(item.RemoteFileId);
            if (!playable) return;
            if (HoverRecentlyFailed("cat:" + item.Id)) return;
            ArmHoverPreview(element, item, null);
        }
        catch { }
    }

    // ---------- live channel rows ----------
    private void OnChannelRowHoverEntered(FrameworkElement element)
    {
        try
        {
            _hoverStopTimer?.Stop();
            if (_previewActive) return;
            if (!HoverPreviewAllowed()) return;
            var channel = (element as ContentControl)?.Content as ChannelItem
                          ?? element.DataContext as ChannelItem;
            if (channel == null || channel.Routes.Count == 0) return;
            if (IsChannelProtected(channel)) return; // protected: never preview, even when unlocked
            if (channel == _currentChannel) return; // already the main channel
            if (HoverRecentlyFailed("ch:" + channel.Name)) return;
            ArmHoverPreview(element, null, channel);
        }
        catch { }
    }

    private void ArmHoverPreview(FrameworkElement element,
        BuluskyTV.Windows.Services.MediaCatalogItem? item, ChannelItem? channel)
    {
        _hoverPendingElement = element;
        _hoverCatalogItem = item;
        _hoverChannel = channel;
        _previewIsChannel = channel != null;
        int gen = ++_hoverGen;
        _hoverArmTimer ??= new DispatcherTimer { Interval = TimeSpan.FromMilliseconds(700) };
        _hoverArmTimer.Stop();
        _hoverArmTimer.Tick -= OnHoverArmTimerTick;
        _hoverArmTimer.Tick += OnHoverArmTimerTick;
        _hoverArmTimer.Start();
        _hoverPlayingGen = gen;
    }

    private void OnHoverArmTimerTick(object? sender, object e)
    {
        _hoverArmTimer?.Stop();
        try
        {
            if (_libraryScanning && !_previewIsChannel) return; // v20 scan pause
            if (!HoverPreviewAllowed()) return;
            var element = _hoverPendingElement;
            if (element == null || element.ActualWidth <= 0 || element.XamlRoot == null) return;
            // v59: catalog cards preview in the top Hero area with the detail
            // block below it; live channel rows keep the floating card.
            if (!_previewIsChannel && _hoverCatalogItem != null
                && LibraryHomePanel != null && LibraryHomePanel.Visibility == Visibility.Visible
                && LibraryHeroBanner != null)
                ShowHeroPreview(_hoverCatalogItem);
            else
                ShowHoverPreviewCard(element);
            _ = StartHoverPreviewPlaybackAsync(_hoverGen);
        }
        catch { }
    }

    private void OnHoverElementExited()
    {
        try
        {
            _hoverArmTimer?.Stop();
            if (!_previewActive) return;
            // grace period so the pointer can move from the card/row into the overlay
            _hoverStopTimer ??= new DispatcherTimer { Interval = TimeSpan.FromMilliseconds(350) };
            _hoverStopTimer.Stop();
            _hoverStopTimer.Tick -= OnHoverStopTimerTick;
            _hoverStopTimer.Tick += OnHoverStopTimerTick;
            _hoverStopTimer.Start();
        }
        catch { }
    }

    private void OnHoverStopTimerTick(object? sender, object e)
    {
        _hoverStopTimer?.Stop();
        StopHoverPreview();
    }

    private void OnHoverPreviewCardPointerEntered(object sender, Microsoft.UI.Xaml.Input.PointerRoutedEventArgs e)
        => _hoverStopTimer?.Stop();

    private void OnHoverPreviewCardPointerExited(object sender, Microsoft.UI.Xaml.Input.PointerRoutedEventArgs e)
        => StopHoverPreview();

    // v59: top-area preview. The hovered film becomes the featured item:
    // segment plays across the Hero banner, detail block below follows it.
    private void ShowHeroPreview(BuluskyTV.Windows.Services.MediaCatalogItem item)
    {
        try
        {
            _previewInHero = true;
            _previewActive = true;
            _previewPlaying = false;
            _previewSeekDone = false;
            _previewSeekTargetMs = 0;
            _heroCarouselTimer?.Stop();
            _featuredCatalogItem = item;
            if (LibraryHeroTitle != null) LibraryHeroTitle.Text = item.Title;
            if (LibraryHeroBadge != null) LibraryHeroBadge.Text = "静音预览";
            if (LibraryHeroMeta != null)
                LibraryHeroMeta.Text = string.Join(" · ",
                    new[] { item.Year, item.Region, item.Genre, item.QualityTag, item.SourceType }
                    .Where(t => !string.IsNullOrWhiteSpace(t) && t != "未分类"));
            try
            {
                var src = !string.IsNullOrWhiteSpace(item.BackdropLocalPath) && System.IO.File.Exists(item.BackdropLocalPath)
                    ? item.BackdropLocalPath : item.PosterDisplayPath; // v60
                if (LibraryHeroPosterImg != null)
                    LibraryHeroPosterImg.Source = string.IsNullOrWhiteSpace(src)
                        ? null : new BitmapImage(new Uri(src));
                if (LibraryHeroPosterCardImg != null)
                    LibraryHeroPosterCardImg.Source = string.IsNullOrWhiteSpace(src)
                        ? null : new BitmapImage(new Uri(src));
                if (LibraryHeroPosterCardTitle != null) LibraryHeroPosterCardTitle.Text = item.Title;
                if (LibraryHeroPosterCard != null) LibraryHeroPosterCard.Visibility = Visibility.Collapsed; // v80 whole-screen: no boxed poster card
            }
            catch { }
            RenderHomeDetail(item);
            // Bring the top area into view so the segment is actually seen.
            try { LibraryHomePanel?.ChangeView(null, 0, null, false); } catch { }
            DispatcherQueue.TryEnqueue(SyncPreviewHwndBounds);
        }
        catch { }
    }

    // ---------- overlay card ----------
    private void ShowHoverPreviewCard(FrameworkElement element)
    {
        var root = Content as FrameworkElement;
        if (root == null || HoverPreviewLayer == null || HoverPreviewCard == null) return;
        double rootW = root.ActualWidth, rootH = root.ActualHeight;
        if (rootW <= 0 || rootH <= 0) return;
        var pos = element.TransformToVisual(root).TransformPoint(new global::Windows.Foundation.Point(0, 0));
        double width = Math.Clamp(element.ActualWidth * 1.6, 320, 440);
        double videoH = Math.Round(width * 9.0 / 16.0);
        double cardH = videoH + 132;
        double x, y;
        if (_previewIsChannel)
        {
            x = pos.X + element.ActualWidth - 24; // grows rightward over the video area
            y = pos.Y - 30;
        }
        else
        {
            x = pos.X + element.ActualWidth / 2 - width / 2;
            y = pos.Y - 36;
        }
        x = Math.Clamp(x, 8, Math.Max(8, rootW - width - 8));
        y = Math.Clamp(y, 76, Math.Max(76, rootH - cardH - 8));
        HoverPreviewCard.Width = width;
        HoverPreviewCard.Margin = new Thickness(x, y, 0, 0);
        if (HoverPreviewVideoHost != null) HoverPreviewVideoHost.Height = videoH;
        if (HoverPreviewBadge != null) HoverPreviewBadge.Text = "静音预览";
        if (_previewIsChannel && _hoverChannel != null)
        {
            var ch = _hoverChannel;
            if (HoverPreviewTitle != null) HoverPreviewTitle.Text = ch.Name;
            string meta = string.Join("\n", new[] { ch.EpgNow, ch.EpgNext }.Where(t => !string.IsNullOrWhiteSpace(t)));
            if (HoverPreviewMeta != null) HoverPreviewMeta.Text = meta.Length > 0 ? meta : ch.Group;
            SetHoverPoster(ch.LogoUrl);
            if (HoverPreviewDetailBtn != null) HoverPreviewDetailBtn.Visibility = Visibility.Collapsed;
        }
        else if (_hoverCatalogItem != null)
        {
            var item = _hoverCatalogItem;
            if (HoverPreviewTitle != null) HoverPreviewTitle.Text = item.Title;
            string meta = string.Join(" · ", new[] { item.Year, item.Region, item.Genre, item.SubtitleInfo, item.SourceType }
                .Where(t => !string.IsNullOrWhiteSpace(t)));
            if (HoverPreviewMeta != null) HoverPreviewMeta.Text = meta;
            SetHoverPoster(item.PosterDisplayPath);
            if (HoverPreviewDetailBtn != null) HoverPreviewDetailBtn.Visibility = Visibility.Visible;
        }
        HoverPreviewLayer.Visibility = Visibility.Visible;
        _previewActive = true;
        _previewPlaying = false;
        _previewSeekDone = false;
        _previewSeekTargetMs = 0;
    }

    private void SetHoverPoster(string? path)
    {
        try
        {
            if (HoverPreviewPoster == null) return;
            if (string.IsNullOrWhiteSpace(path)) { HoverPreviewPoster.Source = null; return; }
            HoverPreviewPoster.Source = new BitmapImage(new Uri(path, UriKind.RelativeOrAbsolute));
        }
        catch { try { if (HoverPreviewPoster != null) HoverPreviewPoster.Source = null; } catch { } }
    }

    private void SyncPreviewHwndBounds()
    {
        try
        {
            if (_previewHwnd == IntPtr.Zero || HoverPreviewVideoHost == null) return;
            var root = Content as FrameworkElement;
            if (root == null || HoverPreviewVideoHost.XamlRoot == null) return;
            double scale = HoverPreviewVideoHost.XamlRoot.RasterizationScale;
            FrameworkElement host = _previewInHero && LibraryHeroBanner != null
                ? LibraryHeroBanner : HoverPreviewVideoHost;
            var pos = host.TransformToVisual(root)
                .TransformPoint(new global::Windows.Foundation.Point(0, 0));
            MoveWindow(_previewHwnd,
                (int)Math.Round(pos.X * scale), (int)Math.Round(pos.Y * scale),
                Math.Max(1, (int)Math.Round(host.ActualWidth * scale)),
                Math.Max(1, (int)Math.Round(host.ActualHeight * scale)), true);
        }
        catch { }
    }

    // ---------- playback ----------
    private async Task StartHoverPreviewPlaybackAsync(int gen)
    {
        try
        {
            string url = "";
            RouteItem? previewRoute = null;
            if (_previewIsChannel)
            {
                previewRoute = _hoverChannel?.Routes.FirstOrDefault();
                url = previewRoute?.Url ?? "";
            }
            else if (_hoverCatalogItem != null)
            {
                var item = _hoverCatalogItem;
                MountCredential? cred = null;
                if (!string.IsNullOrEmpty(item.SourceMountKey))
                    _mountCreds.TryGetValue(item.SourceMountKey, out cred);
                cred ??= _activeMount;
                url = item.PlayUrl ?? "";
                if (cred != null && BuluskyTV.Windows.Services.CloudDriveService.IsCloudType(cred.Type))
                {
                    var opt = ToCloudOptions(cred);
                    var resolveTask = BuluskyTV.Windows.Services.CloudDriveService.ResolvePlayUrlAsync(
                        _http, opt, item.RemoteFileId, item.PlayUrl);
                    if (await Task.WhenAny(resolveTask, Task.Delay(5000)) != resolveTask)
                    { FailHoverPreview(gen); return; } // 5s resolve timeout: keep poster, silent
                    url = await resolveTask;
                    ApplyCloudOptions(cred, opt);
                }
                if (string.IsNullOrWhiteSpace(url))
                    url = item.Episodes?.FirstOrDefault()?.PlayUrl ?? "";
                if (cred != null && cred.Type == "WebDAV" && !string.IsNullOrEmpty(cred.Username)
                    && Uri.TryCreate(url, UriKind.Absolute, out var webDavUri)
                    && (webDavUri.Scheme == "http" || webDavUri.Scheme == "https"))
                {
                    url = new UriBuilder(webDavUri) { UserName = cred.Username, Password = cred.Password }.Uri.ToString();
                }
            }
            if (gen != _hoverGen || !_previewActive) return;
            if (string.IsNullOrWhiteSpace(url)) { FailHoverPreview(gen); return; }
            if (_libVlc == null) RebuildVlc();
            if (_libVlc == null) { FailHoverPreview(gen); return; }
            EnsurePreviewPlayer();
            if (_previewPlayer == null) { FailHoverPreview(gen); return; }
            _hoverPlayingGen = gen;
            bool isLocation = Uri.TryCreate(url, UriKind.Absolute, out var uri)
                              && (uri.Scheme == "http" || uri.Scheme == "https" || uri.Scheme == "rtsp" || uri.Scheme == "rtmp" || uri.Scheme == "udp" || uri.Scheme == "rtp");
            // v58: strip userinfo from media URI (auth via http options only)
            var mediaUri = isLocation && !string.IsNullOrEmpty(uri!.UserInfo)
                ? new UriBuilder(uri) { UserName = "", Password = "" }.Uri
                : uri;
            using var media = isLocation
                ? new Media(_libVlc, mediaUri!, Array.Empty<string>())
                : new Media(_libVlc, url, FromType.FromPath);
            // v73: preview uses the route's own UA/Referer, same as playback.
            string previewUserAgent = string.IsNullOrWhiteSpace(previewRoute?.UserAgent)
                ? "Mozilla/5.0 (Windows NT 10.0; Win64; x64) Bulusky" : previewRoute!.UserAgent.Trim();
            media.AddOption(":http-user-agent=" + previewUserAgent);
            if (!string.IsNullOrWhiteSpace(previewRoute?.Referrer))
                media.AddOption(":http-referrer=" + previewRoute!.Referrer.Trim());
            if (isLocation && !string.IsNullOrEmpty(uri!.UserInfo))
            {
                var ui = uri.UserInfo.Split(new[] { ':' }, 2);
                media.AddOption(":http-user=" + Uri.UnescapeDataString(ui[0]));
                if (ui.Length > 1) media.AddOption(":http-pwd=" + Uri.UnescapeDataString(ui[1]));
            }
            media.AddOption(":network-caching=1500");
            _previewPlayer.Mute = true;
            _previewPlayer.Volume = 0;
            _previewPlayer.Play(media);
            _hoverFailTimer ??= new DispatcherTimer { Interval = TimeSpan.FromSeconds(6) };
            _hoverFailTimer.Stop();
            _hoverFailTimer.Tick -= OnHoverFailTimerTick;
            _hoverFailTimer.Tick += OnHoverFailTimerTick;
            _hoverFailTimer.Start();
        }
        catch { FailHoverPreview(gen); }
    }

    private void EnsurePreviewPlayer()
    {
        if (_libVlc == null) return;
        if (_mainWindowHwnd == IntPtr.Zero)
            _mainWindowHwnd = WinRT.Interop.WindowNative.GetWindowHandle((object)this);
        if (_previewHwnd == IntPtr.Zero)
        {
            // same child-window style as the main video HWND (WS_CHILD|WS_VISIBLE|WS_CLIPSIBLINGS|WS_CLIPCHILDREN)
            _previewHwnd = CreateWindowEx(0, "STATIC", "", 1442840576, 0, 0, 100, 100,
                _mainWindowHwnd, IntPtr.Zero, IntPtr.Zero, IntPtr.Zero);
            if (_previewHwnd != IntPtr.Zero) ShowWindow(_previewHwnd, 0);
        }
        if (_previewPlayer == null)
        {
            _previewPlayer = new MediaPlayer(_libVlc) { Hwnd = _previewHwnd, Mute = true, Volume = 0 };
            _previewPlayer.Playing += (_, _) => DispatcherQueue.TryEnqueue(() =>
            {
                try
                {
                    if (!_previewActive) return;
                    _previewPlaying = true;
                    _hoverFailTimer?.Stop();
                    SyncPreviewHwndBounds();
                    if (_previewHwnd != IntPtr.Zero) ShowWindow(_previewHwnd, 5);
                    TryPreviewSeek();
                    if (!_previewIsChannel)
                    {
                        _hoverLoopTimer ??= new DispatcherTimer { Interval = TimeSpan.FromSeconds(30) };
                        _hoverLoopTimer.Stop();
                        _hoverLoopTimer.Tick -= OnHoverLoopTimerTick;
                        _hoverLoopTimer.Tick += OnHoverLoopTimerTick;
                        _hoverLoopTimer.Start();
                    }
                }
                catch { }
            });
            _previewPlayer.LengthChanged += (_, _) => DispatcherQueue.TryEnqueue(() =>
            {
                try { if (_previewActive && _previewPlaying) TryPreviewSeek(); } catch { }
            });
            _previewPlayer.EncounteredError += (_, _) => DispatcherQueue.TryEnqueue(() =>
            {
                try { if (_previewActive) FailHoverPreview(_hoverGen); } catch { }
            });
        }
        else if (_previewPlayer.Hwnd != _previewHwnd)
        {
            _previewPlayer.Hwnd = _previewHwnd;
        }
    }

    private void TryPreviewSeek()
    {
        try
        {
            if (_previewIsChannel || _previewSeekDone || _previewPlayer == null) return;
            long length = _previewPlayer.Length;
            if (length <= 45000) return; // unknown/short: play from start, loop timer still applies
            long target = length / 10;
            if (target > length - 35000) target = Math.Max(0, length - 35000);
            _previewSeekTargetMs = target;
            _previewSeekDone = true;
            if (target > 0) _previewPlayer.Time = target;
        }
        catch { }
    }

    private void OnHoverLoopTimerTick(object? sender, object e)
    {
        try
        {
            if (!_previewActive || _previewPlayer == null) return;
            _previewPlayer.Time = _previewSeekTargetMs; // 30s window loops back to the start point
        }
        catch { }
    }

    private void OnHoverFailTimerTick(object? sender, object e)
    {
        _hoverFailTimer?.Stop();
        if (_previewActive && !_previewPlaying) FailHoverPreview(_hoverGen);
    }

    private void FailHoverPreview(int gen)
    {
        try
        {
            if (gen != _hoverGen || !_previewActive) return;
            string key = _previewIsChannel ? "ch:" + (_hoverChannel?.Name ?? "") : "cat:" + (_hoverCatalogItem?.Id ?? "");
            _hoverFailedUntil[key] = DateTime.Now.AddMinutes(30);
            _hoverLoopTimer?.Stop();
            _hoverFailTimer?.Stop();
            try { _previewPlayer?.Stop(); } catch { }
            if (_previewHwnd != IntPtr.Zero) ShowWindow(_previewHwnd, 0);
            _previewPlaying = false;
            if (HoverPreviewBadge != null) HoverPreviewBadge.Text = "预览不可用";
            // info card stays with poster/title/buttons; no error popup, no failover, no history
        }
        catch { }
    }

    private void StopHoverPreview()
    {
        try
        {
            _hoverGen++;
            _hoverArmTimer?.Stop();
            _hoverStopTimer?.Stop();
            _hoverLoopTimer?.Stop();
            _hoverFailTimer?.Stop();
            try { _previewPlayer?.Stop(); } catch { }
            if (_previewHwnd != IntPtr.Zero) ShowWindow(_previewHwnd, 0);
            if (HoverPreviewLayer != null) HoverPreviewLayer.Visibility = Visibility.Collapsed;
            if (_previewInHero)
            {
                _previewInHero = false;
                RenderHeroItem(); // v59: back to carousel featured item
                RenderHomeDetail(_featuredCatalogItem);
                UpdateHeroCarouselTimer();
            }
            _previewActive = false;
            _previewPlaying = false;
            _hoverPendingElement = null;
        }
        catch { }
    }

    private void DisposeHoverPreviewPlayer()
    {
        try
        {
            StopHoverPreview();
            try { _previewPlayer?.Dispose(); } catch { }
            _previewPlayer = null;
            if (_previewHwnd != IntPtr.Zero) { DestroyWindow(_previewHwnd); _previewHwnd = IntPtr.Zero; }
        }
        catch { }
    }

    private void OnHoverPreviewPlayClicked(object sender, RoutedEventArgs e)
    {
        try
        {
            var item = _hoverCatalogItem;
            var channel = _hoverChannel;
            bool isChannel = _previewIsChannel;
            StopHoverPreview();
            if (isChannel && channel != null) PlayChannel(channel);
            else if (item != null) _ = PlayCatalogItemAsync(item);
        }
        catch { }
    }

    private void OnHoverPreviewDetailClicked(object sender, RoutedEventArgs e)
    {
        try
        {
            var item = _hoverCatalogItem;
            StopHoverPreview();
            if (item != null) ShowLibraryDetail(item);
        }
        catch { }
    }

    // ---------- live idle panel (no channel selected yet) ----------
    private void ShowLiveIdleIfNeeded()
    {
        try
        {
            if (_currentChannel != null) return;
            if (HomeWorkspaceGrid == null || HomeWorkspaceGrid.Visibility != Visibility.Visible) return;
            if (LiveLoadingPanel == null) return;
            if (LiveLoadingRing != null) { LiveLoadingRing.IsActive = false; LiveLoadingRing.Visibility = Visibility.Collapsed; }
            if (LiveLoadingTitle != null) LiveLoadingTitle.Text = "选择频道开始播放";
            if (LiveLoadingSubtitle != null)
                LiveLoadingSubtitle.Text = _settings.HoverPreviewEnabled
                    ? "鼠标停在频道上可静音预览 · 点按正式播放"
                    : "从左侧列表选择频道";
            SetLiveLoadingStatus("");
            LiveLoadingPanel.Visibility = Visibility.Visible;
        }
        catch { }
    }
}

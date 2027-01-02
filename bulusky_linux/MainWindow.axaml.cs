using Avalonia;
using Avalonia.Controls;
using Avalonia.Controls.Primitives;
using Avalonia.Input;
using Avalonia.Interactivity;
using Avalonia.Layout;
using Avalonia.Media;
using Avalonia.Media.Imaging;
using Avalonia.Platform;
using Avalonia.Styling;
using Avalonia.Threading;
using Avalonia.VisualTree;
using LibVLCSharp.Shared;
using System.Reflection;
using System.Runtime.InteropServices;

namespace Bulusky.Linux;

/// <summary>
/// Desktop main window. Layout is optimized for the Linux desktop form
/// factor (not copied from TV/phone): wide multi-column poster/channel
/// walls whose column count adapts to window width, a transparent left
/// info rail, mouse-hover preview, floating top bar over one continuous
/// background, and full-window playback with idle-hiding controls.
/// </summary>
public partial class MainWindow : Window
{
    private readonly HttpClient _http = new() { Timeout = TimeSpan.FromSeconds(30) };
    private readonly AppSettings _settings = SettingsStore.Load();
    private readonly PrivacyGate _privacy = new();
    private readonly DispatcherTimer _refreshTimer = new() { Interval = TimeSpan.FromMinutes(15) };
    private readonly DispatcherTimer _idleTimer = new() { Interval = TimeSpan.FromSeconds(3) };
    private readonly DispatcherTimer _hoverTimer = new() { Interval = TimeSpan.FromMilliseconds(700) };
    private readonly DispatcherTimer _splashTimer = new() { Interval = TimeSpan.FromMilliseconds(50) };

    private LibVLC? _libVlc;
    private MediaPlayer? _player;
    private MediaPlayer? _previewPlayer;

    private string _page = "Live"; // Live | Library | Favorites | Search | Settings
    private string _category = "全部";
    private string _mountFilter = "";
    private string _settingsCategory = "播放与画质";
    private string _searchQuery = "";
    private string _searchKind = "全部"; // 全部 | 直播 | 影视
    private string _searchYear = "";
    private List<MergedChannel> _channels = new();
    private List<MergedChannel> _visibleChannels = new();
    private List<MediaItem> _media = new();
    private List<Programme> _programmes = new();

    private MergedChannel? _currentChannel;
    private MediaItem? _currentMedia;
    private MediaItem? _detailItem;
    private int _routeIndex;
    private bool _softDecodeAttempt;
    private bool _triedSoft;
    private bool _isPlayingUi;
    private MergedChannel? _hoverChannel;
    private string? _capturingShortcut;
    private SyncReceiver? _syncReceiver;
    private int _splashTicks;
    private bool _isLight;
    private bool _initialLoadsStarted;

    // Library scan state (Android v20): cached wall first, background
    // incremental only when empty/incomplete/stale (>12h), manual = full.
    internal bool _isScanning;
    internal bool _libraryComplete;
    internal DateTime _libraryLastCompleteUtc = DateTime.MinValue;
    internal CancellationTokenSource? _scanCts;
    internal UniformGrid? _libraryGrid;
    internal readonly HashSet<string> _wallKeys = new();
    // Media-server session tokens: memory only, never persisted.
    private readonly Dictionary<string, string> _embyTokens = new();

    private readonly List<(UniformGrid Grid, double MinCardWidth)> _grids = new();
    private readonly Dictionary<string, Bitmap?> _imageCache = new();

    public MainWindow()
    {
        InitializeComponent();
        InitPlayer();
        WireChrome();
        ApplyAppearance();
        // Cached library wall first (complete or partial, marked as such);
        // heavy network work starts only after the splash animation has
        // had its first frames, so the animation is never skipped by a
        // busy first frame (Android v20 splash fix, desktop form).
        var snapshot = LibraryCache.LoadSnapshot();
        _media = snapshot.Items;
        _libraryComplete = snapshot.Complete;
        _libraryLastCompleteUtc = snapshot.LastCompleteUtc;
        ShowPage("Live");
        StartSplash();
        _refreshTimer.Tick += async (_, _) => await MaybeAutoRefreshAsync();
        _refreshTimer.Start();
        if (SettingsStore.LoadFailed)
            StatusText.Text = "原配置文件无法读取，已保留原文件，请检查配置目录";
        Closed += OnClosed;
    }

    private void InitPlayer()
    {
        try
        {
            RegisterLibVlcResolver();
            Core.Initialize();
            _libVlc = new LibVLC();
            _player = new MediaPlayer(_libVlc) { Volume = Math.Clamp(_settings.Volume, 0, 100) };
            PlayerView.MediaPlayer = _player;
            _player.EncounteredError += (_, _) => Dispatcher.UIThread.Post(OnPlaybackFailed);
            _player.Playing += (_, _) => Dispatcher.UIThread.Post(OnPlaybackStarted);
            _previewPlayer = new MediaPlayer(_libVlc) { Volume = 0, Mute = true };
            PreviewView.MediaPlayer = _previewPlayer;
        }
        catch
        {
            StatusText.Text = "播放组件未就绪：请先安装系统播放组件（Ubuntu 执行 sudo apt install vlc）后重启";
        }
        VolumeSlider.Value = Math.Clamp(_settings.Volume, 0, 100);
    }


    private static int _libVlcResolverRegistered;

    // Ubuntu's vlc package ships libvlc.so.5 only (libvlc.so is the -dev
    // symlink), while LibVLCSharp P/Invokes "libvlc". Map it explicitly;
    // other distros fall through to the default loader unchanged.
    private static void RegisterLibVlcResolver()
    {
        if (Interlocked.Exchange(ref _libVlcResolverRegistered, 1) != 0) return;
        NativeLibrary.SetDllImportResolver(typeof(Core).Assembly, (name, assembly, path) =>
        {
            if (name != "libvlc") return IntPtr.Zero;
            foreach (var candidate in new[] { "libvlc.so.5", "libvlc.so" })
                if (NativeLibrary.TryLoad(candidate, assembly, path, out var handle))
                    return handle;
            return IntPtr.Zero;
        });
    }

    private void WireChrome()
    {
        NavLiveButton.Click += (_, _) => ShowPage("Live");
        NavLibraryButton.Click += (_, _) => ShowPage("Library");
        NavFavoritesButton.Click += (_, _) => ShowPage("Favorites");
        NavSearchButton.Click += (_, _) => ShowPage("Search");
        NavSettingsButton.Click += (_, _) => ShowPage("Settings");
        BackButton.Click += (_, _) => StopPlayback(returnToBrowse: true);
        StopButton.Click += (_, _) => StopPlayback(returnToBrowse: true);
        PlayPauseButton.Click += (_, _) => TogglePlayPause();
        RouteButton.Click += (_, _) => NextRoute(manual: true);
        FavButton.Click += (_, _) => ToggleFavoriteCurrent();
        FullscreenButton.Click += (_, _) => ToggleFullscreen();
        PlaybackSettingsButton.Click += (_, _) => TogglePlaybackSettingsPanel();
        VolumeSlider.ValueChanged += (_, e) =>
        {
            if (_player is not null) _player.Volume = (int)e.NewValue;
            _settings.Volume = (int)e.NewValue;
        };
        DetailCloseButton.Click += (_, _) => DetailOverlay.IsVisible = false;
        DetailPlayButton.Click += (_, _) =>
        {
            if (_detailItem is not null) { DetailOverlay.IsVisible = false; PlayMedia(_detailItem); }
        };
        DetailLikeButton.Click += (_, _) =>
        {
            if (_detailItem is not null) ToggleLikedMedia(_detailItem);
        };
        KeyDown += OnKeyDown;
        PointerMoved += (_, _) => { if (_isPlayingUi) ShowControls(); };
        SizeChanged += (_, _) => UpdateGridColumns();
        ActualThemeVariantChanged += (_, _) =>
        {
            if (_settings.AppearanceMode == "System") { ApplyAppearance(); BuildRail(); BuildPage(); }
        };
        _idleTimer.Tick += (_, _) =>
        {
            _idleTimer.Stop();
            if (_isPlayingUi)
            {
                ControlsBar.IsVisible = false;
                if (WindowState == WindowState.FullScreen)
                    Cursor = new Cursor(StandardCursorType.None);
            }
        };
        _hoverTimer.Tick += (_, _) =>
        {
            _hoverTimer.Stop();
            if (_hoverChannel is not null && !_isPlayingUi) StartPreview(_hoverChannel);
        };
    }

    private void StartSplash()
    {
        var letters = new[]
        {
            SplashLetter0, SplashLetter1, SplashLetter2, SplashLetter3,
            SplashLetter4, SplashLetter5, SplashLetter6,
        };
        SplashIcon.RenderTransformOrigin = new RelativePoint(0.5, 0.5, RelativeUnit.Relative);
        _splashTimer.Tick += (_, _) =>
        {
            _splashTicks++;
            var t = _splashTicks;
            // Icon first (ticks 1-7), then whole letters B-u-l-u-s-k-y
            // one by one (each starts 2 ticks after the previous).
            SplashIcon.Opacity = Math.Clamp(t / 7.0, 0, 1);
            var scale = 0.82 + 0.18 * Math.Clamp(t / 7.0, 0, 1);
            SplashIcon.RenderTransform = new ScaleTransform(scale, scale);
            for (var i = 0; i < letters.Length; i++)
                letters[i].Opacity = Math.Clamp((t - (6 + i * 2)) / 3.0, 0, 1);
            SplashHint.Opacity = Math.Clamp((t - 20) / 4.0, 0, 1);
            if (t > 24) // brief hold, fade; ~1.5s total, never blocks browsing
                SplashOverlay.Opacity = Math.Max(0, 1 - (t - 24) / 6.0);
            if (t >= 30) EndSplash();
        };
        Opened += (_, _) => { if (SplashOverlay.IsVisible) _splashTimer.Start(); };
        SplashOverlay.PointerPressed += (_, _) => EndSplash();
        KeyDown += (_, _) => { if (SplashOverlay.IsVisible) EndSplash(); };
    }

    private void EndSplash()
    {
        if (!SplashOverlay.IsVisible) { StartInitialLoads(); return; }
        _splashTimer.Stop();
        SplashOverlay.IsVisible = false;
        StartInitialLoads();
    }

    /// <summary>First network work, deferred until the splash has played
    /// (or been skipped). Library: show cache, auto-scan only when the
    /// cache is empty / incomplete / older than 12h.</summary>
    private void StartInitialLoads()
    {
        if (_initialLoadsStarted) return;
        _initialLoadsStarted = true;
        if (_settings.Subscriptions.Count > 0) _ = LoadSubscriptionsAsync();
        var enabledMounts = _settings.Mounts.Count(m => m.Enabled);
        if (enabledMounts == 0) return;
        var stale = _libraryLastCompleteUtc == DateTime.MinValue ||
                    DateTime.UtcNow - _libraryLastCompleteUtc > TimeSpan.FromHours(12);
        if (_media.Count == 0 || !_libraryComplete || stale)
        {
            StatusText.Text = _media.Count > 0 && !_libraryComplete
                ? $"上次扫描未完成，已显示 {_media.Count} 部，正在后台增量续扫…"
                : _media.Count > 0
                    ? $"已显示上次扫描的 {_media.Count} 部，正在后台增量检查…"
                    : "正在扫描影视库…";
            _ = RefreshLibraryAsync(fullRefresh: false);
        }
        else
        {
            StatusText.Text = $"已显示上次扫描的 {_media.Count} 部";
        }
    }

    private void OnClosed(object? sender, EventArgs e)
    {
        try
        {
            if (_isScanning)
            {
                // Exit mid-scan: persist what is already on the wall as
                // incomplete so next launch shows it marked unfinished
                // instead of starting from zero.
                _scanCts?.Cancel();
                LibraryCache.SaveSnapshot(_media, complete: false, _libraryLastCompleteUtc);
            }
            _settings.Volume = _player?.Volume ?? _settings.Volume;
            SettingsStore.Save(_settings);
        }
        catch (Exception ex) { CrashLog.Append("close-save", ex); }
        _syncReceiver?.Dispose();
        _previewPlayer?.Stop(); _previewPlayer?.Dispose();
        _player?.Stop(); _player?.Dispose(); _libVlc?.Dispose(); _http.Dispose();
    }

    // ---------- appearance ----------
    private void ApplyAppearance()
    {
        var app = Application.Current;
        if (app is not null)
            app.RequestedThemeVariant = _settings.AppearanceMode == "System"
                ? ThemeVariant.Default : ThemeVariant.Dark;
        _isLight = _settings.AppearanceMode == "System" &&
                   ActualThemeVariant == ThemeVariant.Light;
        RootGrid.Background = _isLight
            ? Gradient("#EAF4FA", "#D8EDF7", "#EAF4FA")
            : Gradient("#07111F", "#0A2A44", "#07111F");
        // Top bar: icon only, no letters, no whole-bar tray (v20). The
        // icon asset is transparent, so it sits on the continuous
        // background in both themes without a white square.
        BackdropShade.Background = new SolidColorBrush(
            Color.Parse(_isLight ? "#B3EAF4FA" : "#B307111F"));
        // Honest downgrade: Avalonia acrylic blur is real for the detail
        // overlay (ExperimentalAcrylicBorder); cards are translucent
        // surfaces over the continuous background, not per-card blur.
        // Glass strength drives card translucency (see CardBrush).
    }

    private static LinearGradientBrush Gradient(string a, string b, string c) => new()
    {
        StartPoint = new RelativePoint(0, 0, RelativeUnit.Relative),
        EndPoint = new RelativePoint(1, 1, RelativeUnit.Relative),
        GradientStops =
        {
            new GradientStop(Color.Parse(a), 0),
            new GradientStop(Color.Parse(b), 0.55),
            new GradientStop(Color.Parse(c), 1),
        },
    };

    internal IBrush Fg() => new SolidColorBrush(Color.Parse(_isLight ? "#0B2438" : "#EAF7FF"));
    internal IBrush SubFg() => new SolidColorBrush(Color.Parse(_isLight ? "#3D6076" : "#B9D6E8"));
    internal IBrush AccentFg() => new SolidColorBrush(Color.Parse(_isLight ? "#0277A8" : "#8FD8F2"));

    internal IBrush CardBrush()
    {
        if (_settings.AppearanceMode == "Normal")
            return new SolidColorBrush(Color.Parse(_isLight ? "#FFFFFF" : "#10283E"));
        var alpha = (byte)Math.Clamp(210 - _settings.GlassStrengthPercent * 1.3, 60, 210);
        var baseColor = Color.Parse(_isLight ? "#FFFFFF" : "#12314A");
        return new SolidColorBrush(Color.FromArgb(alpha, baseColor.R, baseColor.G, baseColor.B));
    }

    // ---------- shared UI helpers ----------
    internal TextBlock Txt(string text, double size = 14, bool bold = false, IBrush? color = null) => new()
    {
        Text = text,
        FontSize = size,
        FontWeight = bold ? FontWeight.Bold : FontWeight.Normal,
        Foreground = color ?? Fg(),
        TextWrapping = TextWrapping.Wrap,
    };

    internal Button Btn(string text, Action onClick)
    {
        // Bare text button: no dark tray unfocused, hover/focus highlight
        // comes from the Window styles (Android v20).
        var button = new Button { Content = text, Foreground = Fg() };
        button.Classes.Add("bare");
        button.Click += (_, _) => onClick();
        return button;
    }

    internal void UpdateGridColumns()
    {
        var width = ContentScroll.Bounds.Width;
        if (width <= 0) width = Math.Max(600, Bounds.Width - 360);
        foreach (var (grid, minCard) in _grids)
            grid.Columns = Math.Max(1, (int)(width / minCard));
    }

    internal UniformGrid AdaptiveGrid(double minCardWidth)
    {
        var grid = new UniformGrid { Columns = 4 };
        _grids.Add((grid, minCardWidth));
        return grid;
    }

    /// <summary>Media-server session token for a mount, cached in memory
    /// only. Re-authenticates with the vault-decrypted password; the token
    /// itself is never written to disk.</summary>
    internal async Task<string> EnsureEmbyTokenAsync(MountConfig mount)
    {
        if (_embyTokens.TryGetValue(mount.Name, out var cached) && cached.Length > 0)
            return cached;
        var password = CredentialVault.Decrypt(
            mount.PasswordEncrypted, SettingsStore.KeyFilePath);
        using var http = MountHttp.Create(mount);
        var session = await EmbyClient.AuthenticateAsync(http, mount, password);
        _embyTokens[mount.Name] = session.AccessToken;
        return session.AccessToken;
    }

    internal void InvalidateEmbyToken(string mountName) =>
        _embyTokens.Remove(mountName);

    /// <summary>Append the in-memory token to a stored (token-free) media
    /// server URL at use time only.</summary>
    internal async Task<string> WithTokenAsync(MediaItem item, string url)
    {
        if (!MountKinds.IsMediaServer(item.Kind) || url.Length == 0) return url;
        if (url.Contains("api_key=", StringComparison.OrdinalIgnoreCase)) return url;
        var mount = _settings.Mounts.FirstOrDefault(m => m.Name == item.SourceName);
        if (mount is null) return url;
        var token = await EnsureEmbyTokenAsync(mount);
        return url + (url.Contains('?') ? "&" : "?") + "api_key=" + token;
    }

    internal async Task LoadImageAsync(Image image, string urlOrPath, string sourceName = "")
    {
        if (string.IsNullOrWhiteSpace(urlOrPath)) return;
        // Cache key is token-free so a token can never leak via the key.
        var cacheKey = LibraryLogic.StripTokenParams(urlOrPath);
        if (_imageCache.TryGetValue(cacheKey, out var cached))
        {
            if (cached is not null) image.Source = cached;
            return;
        }
        try
        {
            Bitmap? bitmap = null;
            if (!urlOrPath.StartsWith("http", StringComparison.OrdinalIgnoreCase))
            {
                if (File.Exists(urlOrPath)) bitmap = new Bitmap(urlOrPath);
            }
            else
            {
                var cachePath = LibraryCache.PosterCachePath(urlOrPath);
                if (File.Exists(cachePath))
                {
                    bitmap = new Bitmap(cachePath);
                }
                else
                {
                    var mount = _settings.Mounts.FirstOrDefault(m => m.Name == sourceName);
                    byte[] bytes;
                    if (mount is not null && mount.Kind == "WebDAV" && mount.Username.Length > 0)
                    {
                        // Basic + Digest, same as scanning (401 fix).
                        var password = CredentialVault.Decrypt(
                            mount.PasswordEncrypted, SettingsStore.KeyFilePath);
                        using var http = MountHttp.Create(mount);
                        bytes = await WebDavClient.GetBytesAsync(
                            http, urlOrPath, mount.Username, password);
                    }
                    else
                    {
                        var fetchUrl = urlOrPath;
                        if (mount is not null && MountKinds.IsMediaServer(mount.Kind))
                        {
                            var token = await EnsureEmbyTokenAsync(mount);
                            fetchUrl = LibraryLogic.StripTokenParams(urlOrPath) +
                                (urlOrPath.Contains('?') ? "&" : "?") + "api_key=" + token;
                        }
                        // Never dispose the shared _http client.
                        var ownedHttp = mount is not null ? MountHttp.Create(mount) : null;
                        try
                        {
                            using var req = new HttpRequestMessage(HttpMethod.Get, fetchUrl);
                            using var resp = await (ownedHttp ?? _http).SendAsync(req);
                            resp.EnsureSuccessStatusCode();
                            bytes = await resp.Content.ReadAsByteArrayAsync();
                        }
                        finally { ownedHttp?.Dispose(); }
                    }
                    try
                    {
                        Directory.CreateDirectory(LibraryCache.PosterDir);
                        await File.WriteAllBytesAsync(cachePath, bytes);
                    }
                    catch { /* offline cache best-effort */ }
                    bitmap = new Bitmap(new MemoryStream(bytes));
                }
            }
            _imageCache[cacheKey] = bitmap;
            if (bitmap is not null) image.Source = bitmap;
        }
        catch (Exception ex)
        {
            _imageCache[cacheKey] = null;
            CrashLog.Append("poster-load", ex);
        }
    }

    /// <summary>Darkened real-poster backdrop behind the wall (v20: alpha
    /// low + heavy shade so it never presses over the posters).</summary>
    internal void SetBackdrop(MediaItem? item)
    {
        if (item is null || item.PosterUrl.Length == 0 || _isPlayingUi)
        {
            BackdropImage.IsVisible = false;
            BackdropShade.IsVisible = false;
            return;
        }
        BackdropImage.IsVisible = true;
        BackdropShade.IsVisible = true;
        _ = LoadImageAsync(BackdropImage, item.PosterUrl, item.SourceName);
    }

    // ---------- subscriptions ----------
    private async Task MaybeAutoRefreshAsync()
    {
        if (!_settings.SubscriptionAutoUpdate || _settings.Subscriptions.Count == 0) return;
        if (DateTime.UtcNow - _settings.LastRefreshUtc <
            TimeSpan.FromHours(Math.Max(1, _settings.SubscriptionUpdateIntervalHours))) return;
        await LoadSubscriptionsAsync();
    }

    internal async Task LoadSubscriptionsAsync()
    {
        StatusText.Text = "正在更新订阅…";
        var all = new List<Channel>();
        var anySuccess = false;
        foreach (var url in _settings.Subscriptions)
        {
            try
            {
                var xtream = XtreamLogic.TryParse(url);
                if (xtream is not null)
                {
                    var categories = XtreamLogic.ParseCategories(
                        await _http.GetStringAsync(XtreamLogic.ApiUrl(xtream, "get_live_categories")));
                    var streams = await _http.GetStringAsync(
                        XtreamLogic.ApiUrl(xtream, "get_live_streams"));
                    all.AddRange(XtreamLogic.ParseLiveStreams(streams, xtream, categories));
                }
                else
                {
                    all.AddRange(SubscriptionLogic.ParseAuto(await _http.GetStringAsync(url)));
                }
                anySuccess = true;
            }
            catch { /* one source failing keeps the others */ }
        }
        if (anySuccess && all.Count > 0)
        {
            var merged = SubscriptionLogic.Merge(all);
            foreach (var channel in merged)
                channel.Routes.RemoveAll(r =>
                    ChannelLogic.IsPruned(_settings, r.Url, DateTime.UtcNow));
            _channels = merged.Where(c => c.Routes.Count > 0).ToList();
            _settings.LastRefreshUtc = DateTime.UtcNow;
            SettingsStore.Save(_settings);
            StatusText.Text = $"已导入 {_channels.Count} 个频道";
        }
        else
        {
            // Failure keeps the old list (final spec).
            StatusText.Text = _channels.Count > 0
                ? "订阅更新失败，已保留原频道列表"
                : "订阅更新失败，请检查链接和网络";
        }
        await LoadEpgAsync();
        if (_page == "Live") { BuildRail(); BuildPage(); }
    }

    private async Task LoadEpgAsync()
    {
        if (string.IsNullOrWhiteSpace(_settings.EpgUrl)) return;
        try { _programmes = EpgParser.Parse(await _http.GetStringAsync(_settings.EpgUrl)).ToList(); }
        catch { /* keep previous EPG */ }
    }

    internal string EpgNowText(MergedChannel channel)
    {
        if (_programmes.Count == 0) return "";
        var (now, next) = EpgParser.NowNext(_programmes, channel.TvgId, channel.Name, DateTimeOffset.Now);
        if (now is null) return "";
        return "正在播：" + now.Title + (next is null ? "" : "\n接下来：" + next.Title);
    }

    // ---------- playback ----------
    internal void PlayChannel(MergedChannel channel, int routeIndex = -1)
    {
        if (_privacy.OnChannelSwitch(_settings, _currentChannel, channel))
            StatusText.Text = "已自动上锁";
        _currentChannel = channel;
        _currentMedia = null;
        // Preferred quality picks a real marked route only (never upscale).
        if (routeIndex < 0)
            routeIndex = PlaybackLogic.PreferredRouteIndex(_settings, channel);
        _routeIndex = Math.Clamp(routeIndex, 0, channel.Routes.Count - 1);
        _softDecodeAttempt = PlaybackLogic.StartSoft(_settings, channel.Name);
        _triedSoft = _softDecodeAttempt;
        PlayCurrentRoute();
    }

    internal void PlayMedia(MediaItem item) => _ = PlayMediaAsync(item);

    private async Task PlayMediaAsync(MediaItem item)
    {
        _currentMedia = item;
        _currentChannel = null;
        _softDecodeAttempt = PlaybackLogic.StartSoft(
            _settings, LibraryLogic.DisplayTitle(item));
        _triedSoft = _softDecodeAttempt;
        try
        {
            // Resolve the in-memory token before handing the URL to LibVLC;
            // the stored item URL stays token-free.
            _currentMediaPlayUrl = await WithTokenAsync(item, item.Url);
        }
        catch (Exception ex)
        {
            CrashLog.Append("media-auth", ex);
            InvalidateEmbyToken(item.SourceName);
            StatusText.Text = "媒体服务器登录失败：" + PlaybackLogic.FriendlyError(ex);
            return;
        }
        PlayCurrentMedia();
    }

    private string _currentMediaPlayUrl = "";

    private void PlayCurrentRoute()
    {
        if (_currentChannel is null || _libVlc is null || _player is null) return;
        StopPreview();
        var route = _currentChannel.Routes[_routeIndex];
        using var media = new Media(_libVlc, new Uri(LibraryLogic.EscapeUrlForPlayback(route.Url)));
        foreach (var option in PlaybackLogic.MediaOptions(
                     route, _softDecodeAttempt, PlaybackLogic.BufferMs(_settings), "", ""))
            media.AddOption(option);
        _player.Play(media);
        EnterPlaybackUi();
        RouteButton.Content = $"线路 {_routeIndex + 1}/{_currentChannel.Routes.Count}";
        NowPlayingText.Text = $"正在连接：{_currentChannel.Name}" +
            (EpgNowText(_currentChannel).Length > 0 ? "\n" + EpgNowText(_currentChannel) : "");
        UpdateFavButton();
    }

    private void PlayCurrentMedia()
    {
        if (_currentMedia is null || _libVlc is null || _player is null) return;
        StopPreview();
        SetBackdrop(null);
        var playUrl = _currentMediaPlayUrl.Length > 0
            ? _currentMediaPlayUrl : _currentMedia.Url;
        var isLocal = !playUrl.StartsWith("http", StringComparison.OrdinalIgnoreCase);
        using var media = isLocal
            ? new Media(_libVlc, playUrl, FromType.FromPath)
            : new Media(_libVlc, new Uri(LibraryLogic.EscapeUrlForPlayback(playUrl)));
        var pseudo = new Channel(
            LibraryLogic.DisplayTitle(_currentMedia), "", "", _currentMedia.Url);
        // WebDAV playback credentials via LibVLC options (401 fix); the
        // password never enters a stored URL or the crash log.
        var httpUser = "";
        var httpPassword = "";
        if (_currentMedia.Kind == "WebDAV")
        {
            var mount = _settings.Mounts.FirstOrDefault(
                m => m.Name == _currentMedia.SourceName);
            if (mount is not null && mount.Username.Length > 0)
            {
                httpUser = mount.Username;
                httpPassword = CredentialVault.Decrypt(
                    mount.PasswordEncrypted, SettingsStore.KeyFilePath);
            }
        }
        foreach (var option in PlaybackLogic.MediaOptions(
                     pseudo, _softDecodeAttempt, PlaybackLogic.BufferMs(_settings),
                     httpUser, httpPassword))
            media.AddOption(option);
        _player.Play(media);
        EnterPlaybackUi();
        RouteButton.Content = "线路";
        NowPlayingText.Text = "正在连接：" + LibraryLogic.DisplayTitle(_currentMedia);
        UpdateFavButton();
    }

    private void EnterPlaybackUi()
    {
        _isPlayingUi = true;
        PlayerView.IsVisible = true;
        MainLayout.IsVisible = false; // floating top bar hides during playback
        PlayPauseButton.Content = "暂停";
        ShowControls();
    }

    private void ShowControls()
    {
        ControlsBar.IsVisible = true;
        Cursor = new Cursor(StandardCursorType.Arrow);
        _idleTimer.Stop();
        _idleTimer.Start();
    }

    internal void StopPlayback(bool returnToBrowse)
    {
        _player?.Stop();
        _isPlayingUi = false;
        _idleTimer.Stop();
        ControlsBar.IsVisible = false;
        PlayerView.IsVisible = false;
        Cursor = new Cursor(StandardCursorType.Arrow);
        if (WindowState == WindowState.FullScreen) WindowState = WindowState.Normal;
        if (returnToBrowse)
        {
            MainLayout.IsVisible = true;
            BuildRail();
            BuildPage();
        }
    }

    private void TogglePlayPause()
    {
        if (_player is null) return;
        if (_player.IsPlaying) { _player.Pause(); PlayPauseButton.Content = "播放"; }
        else { _player.Play(); PlayPauseButton.Content = "暂停"; }
        ShowControls();
    }

    internal void NextRoute(bool manual)
    {
        if (_currentChannel is null || _currentChannel.Routes.Count < 2)
        {
            if (manual) StatusText.Text = "这个频道只有一条线路";
            return;
        }
        _routeIndex = (_routeIndex + 1) % _currentChannel.Routes.Count;
        _softDecodeAttempt = PlaybackLogic.StartSoft(_settings, _currentChannel.Name);
        _triedSoft = _softDecodeAttempt;
        PlayCurrentRoute();
    }

    private void OnPlaybackStarted()
    {
        var name = _currentChannel?.Name ?? (_currentMedia is null ? null : LibraryLogic.DisplayTitle(_currentMedia));
        if (name is null) return;
        // Remember the decode mode that produced a picture for this channel.
        _settings.ChannelDecodeMode[name] = _softDecodeAttempt ? "soft" : "hard";
        if (_currentChannel is not null)
        {
            ChannelLogic.MarkSuccess(_settings, _currentChannel.Routes[_routeIndex].Url);
            if (!PrivacyGate.IsProtected(_settings, _currentChannel))
            {
                _settings.WatchHistory.Remove(name);
                _settings.WatchHistory.Insert(0, name);
                _settings.WatchHistory = _settings.WatchHistory.Take(100).ToList();
            }
            NowPlayingText.Text = "正在播放：" + name +
                (EpgNowText(_currentChannel).Length > 0 ? "\n" + EpgNowText(_currentChannel) : "");
        }
        else
        {
            _settings.MediaHistory.Remove(name);
            _settings.MediaHistory.Insert(0, name);
            _settings.MediaHistory = _settings.MediaHistory.Take(100).ToList();
            NowPlayingText.Text = "正在播放：" + name;
        }
        SettingsStore.Save(_settings);
        PlayPauseButton.Content = "暂停";
    }

    private void OnPlaybackFailed()
    {
        // Smart decode: hard first, one soft retry, then next route.
        if (!_triedSoft && !_softDecodeAttempt)
        {
            _softDecodeAttempt = true;
            _triedSoft = true;
            NowPlayingText.Text = "硬解失败，正在切换软解重试…";
            if (_currentChannel is not null) PlayCurrentRoute(); else PlayCurrentMedia();
            return;
        }
        if (_currentChannel is not null)
        {
            var route = _currentChannel.Routes[_routeIndex];
            var count = ChannelLogic.RegisterFailure(_settings, route.Url, DateTime.UtcNow);
            SettingsStore.Save(_settings);
            if (_currentChannel.Routes.Count > 1)
            {
                NowPlayingText.Text = count >= 3
                    ? "一条挂掉的线路已自动剔除，正在切换其他线路…"
                    : "这条线路播放失败，正在切换其他线路…";
                _routeIndex = (_routeIndex + 1) % _currentChannel.Routes.Count;
                _softDecodeAttempt = PlaybackLogic.StartSoft(_settings, _currentChannel.Name);
                _triedSoft = _softDecodeAttempt;
                PlayCurrentRoute();
                return;
            }
            NowPlayingText.Text = count >= 3
                ? "播放失败，这条线路已自动剔除，7 天后恢复重试"
                : $"播放失败：{_currentChannel.Name}，请稍后重试";
        }
        else if (_currentMedia is not null)
        {
            NowPlayingText.Text = $"播放失败：{LibraryLogic.DisplayTitle(_currentMedia)}，请检查来源是否在线";
        }
        ShowControls();
    }

    private void UpdateFavButton()
    {
        var liked = _currentChannel is not null
            ? _settings.FavoriteChannels.Contains(_currentChannel.Name)
            : _currentMedia is not null && _settings.LikedMedia.Contains(LibraryLogic.DisplayTitle(_currentMedia));
        FavButton.Content = liked ? "已喜欢" : "喜欢";
    }

    internal void ToggleFavoriteCurrent()
    {
        if (_currentChannel is not null)
        {
            if (!_settings.FavoriteChannels.Remove(_currentChannel.Name))
                _settings.FavoriteChannels.Add(_currentChannel.Name);
            SettingsStore.Save(_settings);
            UpdateFavButton();
        }
        else if (_currentMedia is not null)
        {
            ToggleLikedMedia(_currentMedia);
            UpdateFavButton();
        }
    }

    internal void ToggleLikedMedia(MediaItem item)
    {
        var title = LibraryLogic.DisplayTitle(item);
        if (!_settings.LikedMedia.Remove(title)) _settings.LikedMedia.Add(title);
        SettingsStore.Save(_settings);
        DetailLikeButton.Content = _settings.LikedMedia.Contains(title) ? "已喜欢" : "喜欢";
    }

    private void ToggleFullscreen() =>
        WindowState = WindowState == WindowState.FullScreen
            ? WindowState.Normal : WindowState.FullScreen;

    // ---------- hover preview (desktop mouse) ----------
    internal void OnChannelHover(MergedChannel channel)
    {
        _hoverChannel = channel;
        InfoTitle.Text = channel.Name;
        var lines = new List<string>();
        if (channel.Group.Length > 0) lines.Add(channel.Group);
        lines.Add(channel.Routes.Count > 1 ? $"{channel.Routes.Count} 条线路可切换" : "1 条线路");
        var epg = EpgNowText(channel);
        if (epg.Length > 0) lines.Add(epg);
        if (!_isPlayingUi) lines.Add("悬停片刻可静音预览，点击播放");
        InfoText.Text = string.Join("\n", lines);
        _hoverTimer.Stop();
        _hoverTimer.Start();
    }

    internal void OnChannelHoverExit(MergedChannel channel)
    {
        if (_hoverChannel == channel) _hoverChannel = null;
        _hoverTimer.Stop();
        StopPreview();
    }

    private void StartPreview(MergedChannel channel)
    {
        // Scanning pauses preview streaming (bandwidth/decoder contention).
        if (_isScanning) return;
        if (_libVlc is null || _previewPlayer is null) return;
        try
        {
            var route = channel.Routes[0];
            using var media = new Media(_libVlc, new Uri(LibraryLogic.EscapeUrlForPlayback(route.Url)));
            foreach (var option in PlaybackLogic.MediaOptions(
                         route, softDecode: true, bufferMs: 800, "", ""))
                media.AddOption(option);
            _previewPlayer.Play(media);
            PreviewBorder.IsVisible = true;
        }
        catch { PreviewBorder.IsVisible = false; }
    }

    internal void StopPreview()
    {
        _previewPlayer?.Stop();
        PreviewBorder.IsVisible = false;
    }

    // ---------- keyboard / customizable shortcuts ----------
    private void OnKeyDown(object? sender, KeyEventArgs e)
    {
        if (SplashOverlay.IsVisible)
        {
            EndSplash();
            e.Handled = true;
            return;
        }
        if (_capturingShortcut is not null)
        {
            CaptureShortcut(e.Key);
            e.Handled = true;
            return;
        }
        // Hidden security trigger: settings page only, F9 x5 within 3s.
        if (_page == "Settings" && e.Key == Key.F9 && !_isPlayingUi)
        {
            if (_privacy.RegisterTriggerPress(DateTime.UtcNow))
            {
                StatusText.Text = "安全与隐私已展开";
                BuildPage();
            }
            e.Handled = true;
            return;
        }
        if (e.Key == Key.Escape)
        {
            if (DetailOverlay.IsVisible) DetailOverlay.IsVisible = false;
            else if (WindowState == WindowState.FullScreen) WindowState = WindowState.Normal;
            else if (_isPlayingUi) StopPlayback(returnToBrowse: true);
            e.Handled = true;
            return;
        }
        // Don't steal keys while typing in a text box (except Escape/F-keys).
        if (FocusManager?.GetFocusedElement() is TextBox && e.Key < Key.F1) return;

        // Arrow-key spatial focus (keyboard/remote equivalence).
        if (e.Key is Key.Left or Key.Right or Key.Up or Key.Down &&
            FocusManager?.GetFocusedElement() is not Slider and not TextBox && !_isPlayingUi)
        {
            if (MoveFocusSpatial(e.Key)) e.Handled = true;
            return;
        }
        if (e.Key is Key.Enter or Key.Space &&
            FocusManager?.GetFocusedElement() is Border { Tag: Action activate })
        {
            activate();
            e.Handled = true;
            return;
        }
        var action = _settings.Shortcuts
            .FirstOrDefault(kv => Enum.TryParse<Key>(kv.Value, out var key) && key == e.Key).Key;
        if (action is null) return;
        switch (action)
        {
            case "Fullscreen": ToggleFullscreen(); break;
            case "PlayPause": if (_isPlayingUi) TogglePlayPause(); break;
            case "Mute": if (_player is not null) _player.Mute = !_player.Mute; break;
            case "Favorite": ToggleFavoriteCurrent(); break;
            case "NextRoute": NextRoute(manual: true); break;
            case "Stop": if (_isPlayingUi) StopPlayback(returnToBrowse: true); break;
            case "PrevChannel": StepChannel(-1); break;
            case "NextChannel": StepChannel(1); break;
        }
        if (_isPlayingUi) ShowControls();
        e.Handled = true;
    }

    internal Border MakeFocusable(Border card, Action activate)
    {
        card.Focusable = true;
        card.Tag = activate;
        var normal = card.BorderBrush;
        var normalThickness = card.BorderThickness;
        card.GotFocus += (_, _) =>
        {
            card.BorderBrush = AccentFg();
            card.BorderThickness = new Thickness(2);
        };
        card.LostFocus += (_, _) =>
        {
            card.BorderBrush = normal;
            card.BorderThickness = normalThickness;
        };
        return card;
    }

    private bool MoveFocusSpatial(Key key)
    {
        var candidates = new List<(Control Control, Rect Bounds)>();
        foreach (var visual in this.GetVisualDescendants())
        {
            if (visual is not Control control || !control.Focusable ||
                !control.IsVisible || !control.IsEnabled)
                continue;
            var origin = control.TranslatePoint(new Point(0, 0), this);
            if (origin is null) continue;
            var bounds = new Rect(origin.Value, control.Bounds.Size);
            if (bounds.Width <= 0 || bounds.Height <= 0) continue;
            var ancestor = control.Parent as Control;
            var hidden = false;
            while (ancestor is not null)
            {
                if (!ancestor.IsVisible) { hidden = true; break; }
                ancestor = ancestor.Parent as Control;
            }
            if (!hidden) candidates.Add((control, bounds));
        }
        if (candidates.Count == 0) return false;
        var focused = FocusManager?.GetFocusedElement() as Control;
        var current = candidates.FirstOrDefault(c => c.Control == focused);
        if (current.Control is null) return candidates[0].Control.Focus();
        var from = current.Bounds.Center;
        (Control Control, double Score)? best = null;
        foreach (var (control, bounds) in candidates)
        {
            if (control == focused) continue;
            var dx = bounds.Center.X - from.X;
            var dy = bounds.Center.Y - from.Y;
            var primary = key switch
            {
                Key.Left => -dx, Key.Right => dx, Key.Up => -dy, _ => dy,
            };
            if (primary <= 4) continue;
            var secondary = key is Key.Left or Key.Right ? Math.Abs(dy) : Math.Abs(dx);
            var score = primary + secondary * 2.5;
            if (best is null || score < best.Value.Score) best = (control, score);
        }
        return best is not null && best.Value.Control.Focus();
    }

    private void StepChannel(int delta)
    {
        if (_currentChannel is null || _visibleChannels.Count == 0) return;
        var index = _visibleChannels.IndexOf(_currentChannel);
        if (index < 0) return;
        var next = (index + delta + _visibleChannels.Count) % _visibleChannels.Count;
        PlayChannel(_visibleChannels[next]);
    }

    private void CaptureShortcut(Key key)
    {
        var action = _capturingShortcut!;
        _capturingShortcut = null;
        if (key == Key.Escape) { BuildPage(); return; }
        if (key == Key.F9)
        {
            StatusText.Text = "F9 是安全与隐私的隐藏触发键，不能用作快捷键";
            BuildPage();
            return;
        }
        _settings.Shortcuts[action] = key.ToString();
        SettingsStore.Save(_settings);
        StatusText.Text = "快捷键已保存";
        BuildPage();
    }

    internal void BeginCaptureShortcut(string action)
    {
        _capturingShortcut = action;
        StatusText.Text = "请按下新的按键（Esc 取消）";
        Focus();
    }

    // ---------- navigation ----------
    internal void ShowPage(string page)
    {
        _page = page;
        StopPreview();
        SetBackdrop(null);
        if (page != "Settings") _privacy.HideSection();
        foreach (var (button, key) in new[]
                 {
                     (NavLiveButton, "Live"), (NavLibraryButton, "Library"),
                     (NavFavoritesButton, "Favorites"), (NavSearchButton, "Search"),
                     (NavSettingsButton, "Settings"),
                 })
        {
            button.Classes.Remove("selected");
            if (key == page) button.Classes.Add("selected");
        }
        BuildRail();
        BuildPage();
    }
}

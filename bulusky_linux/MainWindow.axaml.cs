using System.Security.Cryptography;
using System.Text;
using Avalonia;
using Avalonia.Controls;
using Avalonia.Input;
using Avalonia.Interactivity;
using Avalonia.Threading;
using LibVLCSharp.Shared;

namespace Bulusky.Linux;

public partial class MainWindow : Window
{
    private readonly HttpClient _http = new();
    private readonly AppSettings _settings = SettingsStore.Load();
    private readonly DispatcherTimer _refreshTimer = new() { Interval = TimeSpan.FromMinutes(15) };
    private LibVLC? _libVlc;
    private MediaPlayer? _player;
    private List<Channel> _allChannels = new();
    private List<Channel> _visibleChannels = new();
    private List<Programme> _programmes = new();
    private Channel? _current;
    private int _routeIndex;

    public MainWindow()
    {
        InitializeComponent();
        Core.Initialize();
        _libVlc = new LibVLC();
        _player = new MediaPlayer(_libVlc) { Volume = Math.Clamp(_settings.Volume, 0, 100) };
        PlayerView.MediaPlayer = _player;
        _player.EncounteredError += (_, _) => Dispatcher.UIThread.Post(OnPlaybackFailed);
        _player.Playing += (_, _) => Dispatcher.UIThread.Post(OnPlaybackStarted);
        ImportButton.Click += ImportAsync;
        StopButton.Click += (_, _) => _player?.Stop();
        FavoriteButton.Click += ToggleFavorite;
        FullscreenButton.Click += (_, _) => ToggleFullscreen();
        ChannelList.SelectionChanged += PlaySelected;
        SearchBox.TextChanged += (_, _) => ApplyFilter();
        CategoryBox.SelectionChanged += (_, _) => ApplyFilter();
        KeyDown += OnKeyDown;
        _refreshTimer.Tick += async (_, _) => await MaybeAutoRefreshAsync();
        _refreshTimer.Start();
        if (_settings.Subscriptions.Count > 0)
        {
            SubscriptionBox.Text = _settings.Subscriptions[0];
            _ = LoadSubscriptionsAsync();
        }
        if (!string.IsNullOrWhiteSpace(_settings.EpgUrl)) EpgBox.Text = _settings.EpgUrl;
        Closed += (_, _) =>
        {
            _settings.Volume = _player?.Volume ?? _settings.Volume;
            SettingsStore.Save(_settings);
            _player?.Stop(); _player?.Dispose(); _libVlc?.Dispose(); _http.Dispose();
        };
    }

    private async void ImportAsync(object? sender, RoutedEventArgs e)
    {
        var url = SubscriptionBox.Text?.Trim() ?? "";
        if (!Uri.TryCreate(url, UriKind.Absolute, out _)) { StatusText.Text = "请输入有效的订阅链接"; return; }
        if (!_settings.Subscriptions.Contains(url)) _settings.Subscriptions.Add(url);
        var epg = EpgBox.Text?.Trim() ?? "";
        if (epg.Length > 0) _settings.EpgUrl = epg;
        SettingsStore.Save(_settings);
        await LoadSubscriptionsAsync();
    }

    private async Task LoadSubscriptionsAsync()
    {
        try
        {
            StatusText.Text = "正在导入订阅...";
            var merged = new Dictionary<string, Channel>(StringComparer.OrdinalIgnoreCase);
            foreach (var url in _settings.Subscriptions)
            {
                try
                {
                    var text = await _http.GetStringAsync(url);
                    foreach (var ch in M3uParser.Parse(text))
                    {
                        if (IsPruned(ch.Url)) continue;
                        var key = ch.Name.Trim().ToLowerInvariant();
                        if (!merged.ContainsKey(key)) merged[key] = ch;
                    }
                }
                catch { /* keep other subscriptions */ }
            }
            if (merged.Count > 0) _allChannels = merged.Values.ToList();
            _settings.LastRefreshUtc = DateTime.UtcNow;
            SettingsStore.Save(_settings);
            ApplyFilter();
            StatusText.Text = _allChannels.Count == 0 ? "订阅里没有可用频道" : $"已导入 {_allChannels.Count} 个频道";
            await LoadEpgAsync();
        }
        catch (Exception ex) { StatusText.Text = $"导入失败：{ex.Message}"; }
    }

    private async Task LoadEpgAsync()
    {
        if (string.IsNullOrWhiteSpace(_settings.EpgUrl)) return;
        try { _programmes = EpgParser.Parse(await _http.GetStringAsync(_settings.EpgUrl)).ToList(); }
        catch { _programmes = new List<Programme>(); }
    }

    private async Task MaybeAutoRefreshAsync()
    {
        if (!_settings.SubscriptionAutoUpdate || _settings.Subscriptions.Count == 0) return;
        if (DateTime.UtcNow - _settings.LastRefreshUtc < TimeSpan.FromHours(Math.Max(1, _settings.SubscriptionUpdateIntervalHours))) return;
        await LoadSubscriptionsAsync();
    }

    private void ApplyFilter()
    {
        var query = SearchBox.Text?.Trim() ?? "";
        var category = (CategoryBox.SelectedItem as ComboBoxItem)?.Content?.ToString() ?? "全部";
        _visibleChannels = _allChannels.Where(ch =>
            (query.Length == 0 || ch.Name.Contains(query, StringComparison.OrdinalIgnoreCase)) &&
            CategoryMatches(ch, category)).ToList();
        ChannelList.ItemsSource = _visibleChannels.Select(ch =>
            (_settings.FavoriteChannels.Contains(ch.Name) ? "★ " : "") +
            (string.IsNullOrWhiteSpace(ch.Group) ? ch.Name : $"{ch.Name}  ·  {ch.Group}")).ToList();
    }

    private bool CategoryMatches(Channel ch, string category)
    {
        if (category == "全部") return true;
        if (category == "喜欢") return _settings.FavoriteChannels.Contains(ch.Name);
        var text = (ch.Name + " " + ch.Group).ToLowerInvariant();
        return category switch
        {
            "电影" => ContainsAny(text, "movie", "电影", "影院", "cinema", "film"),
            "体育" => ContainsAny(text, "sport", "体育", "足球", "篮球", "cctv5"),
            "新闻" => ContainsAny(text, "news", "新闻", "cgtn", "cctv13"),
            "少儿" => ContainsAny(text, "kids", "少儿", "儿童", "卡通", "cctv14"),
            "时尚旅游" => ContainsAny(text, "fashion", "travel", "时尚", "旅游", "生活"),
            "国家" => ContainsAny(text, "cctv", "cgtn", "中国", "china"),
            "语言" => ContainsAny(text, "english", "中文", "français", "español", "العربية"),
            _ => true
        };
    }

    private static bool ContainsAny(string text, params string[] keys) => keys.Any(text.Contains);

    private void PlaySelected(object? sender, SelectionChangedEventArgs e)
    {
        var index = ChannelList.SelectedIndex;
        if (index < 0 || index >= _visibleChannels.Count) return;
        _current = _visibleChannels[index];
        _routeIndex = 0;
        PlayCurrent();
    }

    private void PlayCurrent()
    {
        if (_current is null || _libVlc is null || _player is null) return;
        using var media = new Media(_libVlc, new Uri(_current.Url));
        media.AddOption(":network-caching=3000");
        _player.Play(media);
        StatusText.Text = $"正在连接：{_current.Name}";
        UpdateEpgText();
    }

    private void OnPlaybackStarted()
    {
        if (_current is null) return;
        _settings.RouteFailCounts.Remove(RouteKey(_current.Url));
        _settings.WatchHistory.Remove(_current.Name);
        _settings.WatchHistory.Insert(0, _current.Name);
        _settings.WatchHistory = _settings.WatchHistory.Take(100).ToList();
        SettingsStore.Save(_settings);
        StatusText.Text = $"正在播放：{_current.Name}";
    }

    private void OnPlaybackFailed()
    {
        if (_current is null) return;
        if (_settings.AutoPruneDeadRoutes)
        {
            var key = RouteKey(_current.Url);
            var count = _settings.RouteFailCounts.GetValueOrDefault(key) + 1;
            _settings.RouteFailCounts[key] = count;
            if (count >= 3)
            {
                _settings.PrunedRoutes[key] = DateTime.UtcNow.AddDays(7);
                StatusText.Text = "一条挂掉的线路已自动剔除，7 天后恢复重试";
            }
            else StatusText.Text = $"播放失败：{_current.Name}（{count}/3）";
            SettingsStore.Save(_settings);
        }
    }

    private bool IsPruned(string url) =>
        _settings.AutoPruneDeadRoutes &&
        _settings.PrunedRoutes.TryGetValue(RouteKey(url), out var until) && until > DateTime.UtcNow;

    private static string RouteKey(string url) =>
        Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(url)))[..16];

    private void ToggleFavorite(object? sender, RoutedEventArgs e)
    {
        if (_current is null) { StatusText.Text = "先选择一个频道"; return; }
        if (!_settings.FavoriteChannels.Remove(_current.Name)) _settings.FavoriteChannels.Add(_current.Name);
        SettingsStore.Save(_settings);
        ApplyFilter();
    }

    private void UpdateEpgText()
    {
        if (_current is null || _programmes.Count == 0) { EpgText.Text = ""; return; }
        var now = DateTimeOffset.Now;
        var mine = _programmes.Where(p =>
            string.Equals(p.ChannelId, _current.Name, StringComparison.OrdinalIgnoreCase)).OrderBy(p => p.Start).ToList();
        var current = mine.FirstOrDefault(p => p.Start <= now && p.Stop > now);
        var next = mine.FirstOrDefault(p => p.Start > now);
        EpgText.Text = current is null ? "" :
            $"正在播：{current.Title}" + (next is null ? "" : $"\n接下来：{next.Title}");
    }

    private void ToggleFullscreen() =>
        WindowState = WindowState == WindowState.FullScreen ? WindowState.Normal : WindowState.FullScreen;

    private void OnKeyDown(object? sender, KeyEventArgs e)
    {
        if (e.Key == Key.F11) ToggleFullscreen();
        else if (e.Key == Key.Escape && WindowState == WindowState.FullScreen) WindowState = WindowState.Normal;
        else if (e.Key == Key.Space && _player is not null) { if (_player.IsPlaying) _player.Pause(); else _player.Play(); }
        else if (e.Key == Key.M && _player is not null) _player.Mute = !_player.Mute;
    }
}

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
                        if (ChannelLogic.IsPruned(_settings, ch.Url, DateTime.UtcNow)) continue;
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
            ChannelLogic.CategoryMatches(ch, category, _settings.FavoriteChannels)).ToList();
        ChannelList.ItemsSource = _visibleChannels.Select(ch =>
            (_settings.FavoriteChannels.Contains(ch.Name) ? "★ " : "") +
            (string.IsNullOrWhiteSpace(ch.Group) ? ch.Name : $"{ch.Name}  ·  {ch.Group}")).ToList();
    }

    private void PlaySelected(object? sender, SelectionChangedEventArgs e)
    {
        var index = ChannelList.SelectedIndex;
        if (index < 0 || index >= _visibleChannels.Count) return;
        _current = _visibleChannels[index];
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
        ChannelLogic.MarkSuccess(_settings, _current.Url);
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
            var count = ChannelLogic.RegisterFailure(_settings, _current.Url, DateTime.UtcNow);
            StatusText.Text = count >= 3
                ? "一条挂掉的线路已自动剔除，7 天后恢复重试"
                : $"播放失败：{_current.Name}（{count}/3）";
            SettingsStore.Save(_settings);
        }
    }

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

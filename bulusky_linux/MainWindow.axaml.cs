using Avalonia.Controls;
using Avalonia.Interactivity;
using LibVLCSharp.Shared;

namespace Bulusky.Linux;

public partial class MainWindow : Window
{
    private readonly HttpClient _http = new();
    private LibVLC? _libVlc;
    private MediaPlayer? _player;
    private IReadOnlyList<Channel> _channels = Array.Empty<Channel>();

    public MainWindow()
    {
        InitializeComponent();
        Core.Initialize();
        _libVlc = new LibVLC();
        _player = new MediaPlayer(_libVlc);
        PlayerView.MediaPlayer = _player;
        ImportButton.Click += ImportAsync;
        StopButton.Click += (_, _) => _player?.Stop();
        ChannelList.SelectionChanged += PlaySelected;
        Closed += (_, _) =>
        {
            _player?.Stop();
            _player?.Dispose();
            _libVlc?.Dispose();
            _http.Dispose();
        };
    }

    private async void ImportAsync(object? sender, RoutedEventArgs e)
    {
        var url = SubscriptionBox.Text?.Trim() ?? "";
        if (!Uri.TryCreate(url, UriKind.Absolute, out _))
        {
            StatusText.Text = "请输入有效的订阅链接";
            return;
        }
        try
        {
            StatusText.Text = "正在导入订阅...";
            var text = await _http.GetStringAsync(url);
            _channels = M3uParser.Parse(text);
            ChannelList.ItemsSource = _channels.Select(c =>
                string.IsNullOrWhiteSpace(c.Group) ? c.Name : $"{c.Name}  ·  {c.Group}").ToList();
            StatusText.Text = _channels.Count == 0 ? "订阅里没有可用频道" : $"已导入 {_channels.Count} 个频道";
        }
        catch (Exception ex)
        {
            StatusText.Text = $"导入失败：{ex.Message}";
        }
    }

    private void PlaySelected(object? sender, SelectionChangedEventArgs e)
    {
        var index = ChannelList.SelectedIndex;
        if (index < 0 || index >= _channels.Count || _libVlc is null || _player is null) return;
        var channel = _channels[index];
        using var media = new Media(_libVlc, new Uri(channel.Url));
        _player.Play(media);
        StatusText.Text = $"正在播放：{channel.Name}";
    }
}

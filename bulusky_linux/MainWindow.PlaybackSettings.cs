using Avalonia.Controls;
using Avalonia.Threading;

namespace Bulusky.Linux;

/// <summary>
/// 播放中设置面板（对齐 Windows 基准）：倍速、音轨、字幕轨、循环、
/// 睡眠计时、码率统计。数据全部来自 LibVLC 真实轨道/统计，不造假。
/// </summary>
public partial class MainWindow
{
    private bool _loopEnabled;
    private int _sleepMinutes;
    private bool _showStats;
    private DispatcherTimer? _sleepTimer;
    private DispatcherTimer? _statsTimer;

    private void TogglePlaybackSettingsPanel()
    {
        PlaybackSettingsPanel.IsVisible = !PlaybackSettingsPanel.IsVisible;
        if (PlaybackSettingsPanel.IsVisible) BuildPlaybackSettingsPanel();
    }

    private void BuildPlaybackSettingsPanel()
    {
        var stack = PlaybackSettingsStack;
        stack.Children.Clear();
        stack.Children.Add(Txt("播放设置", 18));

        var speed = _player?.Rate ?? 1f;
        stack.Children.Add(Btn($"播放速度 {speed:0.##}x", () =>
        {
            if (_player is null) return;
            var next = speed switch
            {
                < 0.75f => 0.75f,
                < 1f => 1f,
                < 1.25f => 1.25f,
                < 1.5f => 1.5f,
                < 2f => 2f,
                _ => 0.5f
            };
            _player.SetRate(next);
            BuildPlaybackSettingsPanel();
        }));

        // 音轨：LibVLC 真实轨道列表，全部列出不合并
        var audioTracks = _player?.AudioTrackDescription;
        if (audioTracks is { Length: > 0 })
        {
            stack.Children.Add(Txt("音轨", 14));
            foreach (var track in audioTracks)
            {
                var id = track.Id;
                var label = (id == _player!.AudioTrack ? "✓ " : "") + track.Name;
                stack.Children.Add(Btn(label, () =>
                {
                    _player?.SetAudioTrack(id);
                    BuildPlaybackSettingsPanel();
                }));
            }
        }
        else
        {
            stack.Children.Add(Txt("音轨：当前内容无可选音轨", 14));
        }

        // 字幕轨：含关闭字幕（Spu = -1）
        stack.Children.Add(Txt("字幕", 14));
        stack.Children.Add(Btn(
            (_player is not null && _player.Spu < 0 ? "✓ " : "") + "关闭字幕",
            () =>
            {
                _player?.SetSpu(-1);
                BuildPlaybackSettingsPanel();
            }));
        var spuTracks = _player?.SpuDescription;
        if (spuTracks is { Length: > 0 })
        {
            foreach (var track in spuTracks)
            {
                var id = track.Id;
                var label = (id == _player!.Spu ? "✓ " : "") + track.Name;
                stack.Children.Add(Btn(label, () =>
                {
                    _player?.SetSpu(id);
                    BuildPlaybackSettingsPanel();
                }));
            }
        }

        stack.Children.Add(Btn($"循环播放 {(_loopEnabled ? "开" : "关")}", () =>
        {
            _loopEnabled = !_loopEnabled;
            if (_player?.Media is not null)
                _player.Media.AddOption(_loopEnabled ? ":input-repeat=65535" : ":input-repeat=0");
            BuildPlaybackSettingsPanel();
        }));

        stack.Children.Add(Btn(
            $"睡眠计时 {(_sleepMinutes == 0 ? "关" : _sleepMinutes + " 分钟")}",
            () =>
            {
                _sleepMinutes = _sleepMinutes switch
                {
                    0 => 15,
                    15 => 30,
                    30 => 60,
                    _ => 0
                };
                _sleepTimer?.Stop();
                if (_sleepMinutes > 0)
                {
                    _sleepTimer = new DispatcherTimer
                    {
                        Interval = TimeSpan.FromMinutes(_sleepMinutes)
                    };
                    _sleepTimer.Tick += (_, _) =>
                    {
                        _sleepTimer?.Stop();
                        _player?.Pause();
                        _sleepMinutes = 0;
                    };
                    _sleepTimer.Start();
                }
                BuildPlaybackSettingsPanel();
            }));

        stack.Children.Add(Btn($"码率统计 {(_showStats ? "开" : "关")}", () =>
        {
            _showStats = !_showStats;
            StatsText.IsVisible = _showStats;
            _statsTimer?.Stop();
            if (_showStats)
            {
                UpdateStatsText();
                _statsTimer = new DispatcherTimer
                {
                    Interval = TimeSpan.FromSeconds(1)
                };
                _statsTimer.Tick += (_, _) => UpdateStatsText();
                _statsTimer.Start();
            }
            BuildPlaybackSettingsPanel();
        }));
    }

    private void UpdateStatsText()
    {
        if (_player?.Media is null)
        {
            StatsText.Text = "统计资料：暂无播放";
            return;
        }
        var stats = _player.Media.Statistics;
        var lines = new List<string>();
        foreach (var track in _player.Media.Tracks)
        {
            if (track.TrackType == LibVLCSharp.Shared.TrackType.Video)
            {
                var v = track.Data.Video;
                lines.Add($"视频 {v.Width}x{v.Height} {track.CodecName}");
                if (v.FrameRateDen > 0)
                    lines.Add($"帧率 {(double)v.FrameRateNum / v.FrameRateDen:0.00} fps");
            }
            else if (track.TrackType == LibVLCSharp.Shared.TrackType.Audio)
            {
                var a = track.Data.Audio;
                lines.Add($"音频 {track.CodecName} {a.Channels} 声道 {a.Rate} Hz");
            }
        }
        // LibVLC 统计：InputBitrate/DemuxBitrate 单位为 bytes/s 量级，
        // 换算 kbps 显示；丢帧为 DecodedVideo 与 DisplayedPictures 差值口径
        // 不冒充精确丢帧，只显示解码/显示帧数与丢失缓冲数。
        lines.Add($"输入码率 {stats.InputBitrate * 8 / 1000:0} kbps");
        lines.Add($"解复用码率 {stats.DemuxBitrate * 8 / 1000:0} kbps");
        lines.Add($"已解码视频帧 {stats.DecodedVideo}，已显示 {stats.DisplayedPictures}");
        lines.Add($"丢失音频缓冲 {stats.LostAbuffers}，丢失图片 {stats.LostPictures}");
        StatsText.Text = string.Join("\n", lines);
    }
}

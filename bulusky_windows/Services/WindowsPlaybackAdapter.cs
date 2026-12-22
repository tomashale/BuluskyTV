using BuluskyTV.Windows.Models;

namespace BuluskyTV.Windows.Services;

/// <summary>
/// Pluggable player engine interface so Media Foundation can be paired with or swapped
/// for a license-reviewed FFmpeg/LibVLC backend when MKV/DTS/MPEG-TS requires it.
/// </summary>
public interface IMediaPlayerEngine : IDisposable
{
    event EventHandler<string>? PlaybackError;
    DolbyVisionMode DolbyVisionMode { get; set; }
    void Play(ChannelItem channel);
    void Pause();
    void Stop();
    WindowsCapabilityReport ProbeCapability();
}

public sealed class MediaFoundationEngine : IMediaPlayerEngine
{
    public event EventHandler<string>? PlaybackError;
    public DolbyVisionMode DolbyVisionMode { get; set; } = DolbyVisionMode.Auto;

    public void Play(ChannelItem channel)
    {
        if (!Uri.TryCreate(channel.StreamUrl, UriKind.Absolute, out _))
        {
            PlaybackError?.Invoke(this, "无效的播放地址。");
            return;
        }
        // Native Windows.Media.Playback.MediaPlayer integration is wired in MainWindow
        // on Windows hosts where Windows App SDK runtime is available.
        if (channel.DetectedFormat is "mkv" or "mpeg-ts")
        {
            PlaybackError?.Invoke(
                this,
                $"提示：{channel.DetectedFormat.ToUpperInvariant()} 需确认系统媒体扩展或接入经许可审查的 FFmpeg 组件。"
            );
        }
    }

    public void Pause() { }

    public void Stop() { }

    public WindowsCapabilityReport ProbeCapability()
    {
        return new WindowsCapabilityReport(
            OsVersion: Environment.OSVersion.VersionString,
            HardwareDecodePreferred: true,
            Note: "实际 4K/HDR10/HDR10+/Dolby Vision 输出须在 Windows 真机通过 DXGI、GPU 驱动、显示器 EDID 与系统 HDR 设置联合检测。"
        );
    }

    public void Dispose() => Stop();
}

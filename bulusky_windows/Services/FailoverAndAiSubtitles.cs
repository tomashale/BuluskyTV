namespace BuluskyTV.Windows.Services;

public enum PlaybackKernel { Native, LibVlc }
public sealed record FailoverDecision(string Action, PlaybackKernel Kernel, string TargetUrl, string Reason);

public sealed class AutoFailoverCoordinator(int maxNativeRetries = 2)
{
    private List<string> _urls = [];
    private int _index;
    private int _retries;
    public PlaybackKernel ActiveKernel { get; private set; } = PlaybackKernel.Native;

    public void Configure(string primary, IEnumerable<string>? backups = null)
    {
        _urls = new[] { primary }.Concat(backups ?? []).Where(u => !string.IsNullOrWhiteSpace(u)).ToList();
        _index = 0; _retries = 0; ActiveKernel = PlaybackKernel.Native;
    }

    public FailoverDecision OnFailure(bool decoderUnsupported = false)
    {
        if (_urls.Count == 0) return new("give_up", ActiveKernel, "", "没有可用的播放源。");
        var current = _urls[_index];
        if (decoderUnsupported && ActiveKernel == PlaybackKernel.Native)
        {
            ActiveKernel = PlaybackKernel.LibVlc;
            return new("switch_libvlc", ActiveKernel, current, "原生解码不支持，已自动切至 LibVLC/FFmpeg。");
        }
        if (ActiveKernel == PlaybackKernel.Native && _retries < maxNativeRetries)
        {
            _retries++;
            return new("retry_native", ActiveKernel, current, $"原生内核重试（{_retries}/{maxNativeRetries}）。");
        }
        if (ActiveKernel == PlaybackKernel.Native)
        {
            ActiveKernel = PlaybackKernel.LibVlc;
            return new("switch_libvlc", ActiveKernel, current, "原生重试失败，已自动切至 LibVLC/FFmpeg。");
        }
        if (_index + 1 < _urls.Count)
        {
            _index++; _retries = 0; ActiveKernel = PlaybackKernel.Native;
            return new("switch_backup", ActiveKernel, _urls[_index], $"已自动切换至备用源 #{_index + 1}。");
        }
        return new("give_up", ActiveKernel, current, "所有内核与备用源均失败。");
    }
}

public sealed record AiSubtitleConfig(bool Enabled = false, string EndpointUrl = "", string TargetLanguage = "zh-CN");
public sealed record SubtitleCue(string Text, string? TranslatedText = null);

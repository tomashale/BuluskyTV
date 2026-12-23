using LibVLCSharp.Shared;

namespace BuluskyTV.Windows.Services;

public sealed class LibVlcFallbackService : IDisposable
{
    private readonly LibVLC _libVlc;
    public MediaPlayer Player { get; }

    public LibVlcFallbackService()
    {
        global::LibVLCSharp.Shared.Core.Initialize();
        _libVlc = new LibVLC("--network-caching=1500", "--rtsp-tcp", "--drop-late-frames");
        Player = new MediaPlayer(_libVlc);
    }

    public void Play(string streamUrl)
    {
        using var media = new Media(_libVlc, streamUrl, FromType.FromLocation);
        Player.Play(media);
    }

    public void Stop() => Player.Stop();

    public void Dispose()
    {
        Player.Dispose();
        _libVlc.Dispose();
    }
}

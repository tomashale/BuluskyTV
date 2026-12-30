using Avalonia;

namespace Bulusky.Linux;

internal static class Program
{
    [STAThread]
    public static void Main(string[] args)
    {
        // Crash log on disk from the very first frame (type + frames only,
        // no messages/URLs/credentials — see CrashLog).
        CrashLog.InstallGlobalHandlers();
        BuildAvaloniaApp().StartWithClassicDesktopLifetime(args);
    }

    public static AppBuilder BuildAvaloniaApp() =>
        AppBuilder.Configure<App>()
            .UsePlatformDetect()
            .WithInterFont()
            .LogToTrace();
}

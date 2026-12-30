// v20 sync (Android v20 parity): crash / scan-error log on disk.
// Only the exception type and stack frames (declaring type + method + line)
// are written. Exception messages are NEVER written: they can embed mount
// addresses, subscription URLs or credentials.
using System;
using System.Diagnostics;
using System.IO;
using System.Threading.Tasks;
using Microsoft.UI.Xaml;

namespace BuluskyTV.Windows.Services;

public static class CrashLog
{
    private static readonly object Gate = new();
    private static bool _installed;

    public static string LogPath => Path.Combine(
        Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
        "BuluskyTV", "bulusky_crash.log");

    // Install once from App startup. Handlers only log; they never mark an
    // unknown UI exception as handled (that would fake-continue in a broken
    // state). Unobserved task exceptions are observed after logging so a
    // background scan failure cannot take the whole app down.
    public static void Install()
    {
        lock (Gate)
        {
            if (_installed) return;
            _installed = true;
        }
        try
        {
            Application.Current.UnhandledException += (_, e) =>
                Append("ui-unhandled", e.Exception);
        }
        catch { }
        try
        {
            AppDomain.CurrentDomain.UnhandledException += (_, e) =>
                Append("appdomain-unhandled", e.ExceptionObject as Exception);
        }
        catch { }
        try
        {
            TaskScheduler.UnobservedTaskException += (_, e) =>
            {
                Append("unobserved-task", e.Exception);
                e.SetObserved();
            };
        }
        catch { }
    }

    public static void Append(string scope, Exception? ex)
    {
        if (ex == null) return;
        try
        {
            lock (Gate)
            {
                string dir = Path.GetDirectoryName(LogPath)!;
                Directory.CreateDirectory(dir);
                try
                {
                    var info = new FileInfo(LogPath);
                    if (info.Exists && info.Length > 1024 * 1024)
                        File.Move(LogPath, LogPath + ".old", true);
                }
                catch { }
                using var writer = new StreamWriter(LogPath, append: true);
                writer.WriteLine($"[{DateTimeOffset.Now:yyyy-MM-dd HH:mm:ss zzz}] {scope} {ex.GetType().FullName}");
                var trace = new StackTrace(ex, true);
                foreach (var frame in trace.GetFrames() ?? Array.Empty<StackFrame>())
                {
                    var method = frame.GetMethod();
                    if (method == null) continue;
                    string where = (method.DeclaringType?.FullName ?? "?") + "." + method.Name;
                    int line = frame.GetFileLineNumber();
                    writer.WriteLine(line > 0 ? $"  at {where} line {line}" : $"  at {where}");
                }
                if (ex.InnerException != null)
                    writer.WriteLine($"  inner: {ex.InnerException.GetType().FullName}");
            }
        }
        catch { /* logging must never crash the app */ }
    }
}

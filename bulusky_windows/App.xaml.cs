using Microsoft.UI.Xaml;

namespace BuluskyTV.Windows;

public partial class App : Application
{
    private Window? _window;

    public App()
    {
        // v20: crash log on disk (type + frames only, no messages/addresses)
        BuluskyTV.Windows.Services.CrashLog.Install();
        InitializeComponent();
    }

    protected override void OnLaunched(LaunchActivatedEventArgs args)
    {
        _window = new MainWindow();
        _window.Activate();
    }
}

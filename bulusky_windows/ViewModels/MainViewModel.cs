using System.ComponentModel;
using System.Runtime.CompilerServices;
using BuluskyTV.Windows.Models;
using BuluskyTV.Windows.Services;

namespace BuluskyTV.Windows.ViewModels;

public sealed class MainViewModel : INotifyPropertyChanged
{
    private readonly IMediaPlayerEngine _engine;
    private string _statusMessage = "就绪";
    private DolbyVisionMode _dolbyVisionMode = DolbyVisionMode.Auto;

    public MainViewModel(IMediaPlayerEngine engine)
    {
        _engine = engine;
        _engine.PlaybackError += (_, msg) => StatusMessage = msg;
        CapabilityNote = _engine.ProbeCapability().Note;
    }

    public string CapabilityNote { get; }
    public AutoFailoverCoordinator Failover { get; } = new();
    public AiSubtitleConfig AiSubtitleSettings { get; set; } = new();

    public string StatusMessage
    {
        get => _statusMessage;
        set
        {
            if (_statusMessage == value) return;
            _statusMessage = value;
            OnPropertyChanged();
        }
    }

    public DolbyVisionMode DolbyVisionMode
    {
        get => _dolbyVisionMode;
        set
        {
            if (_dolbyVisionMode == value) return;
            _dolbyVisionMode = value;
            _engine.DolbyVisionMode = value;
            OnPropertyChanged();
        }
    }

    public event PropertyChangedEventHandler? PropertyChanged;

    private void OnPropertyChanged([CallerMemberName] string? name = null) =>
        PropertyChanged?.Invoke(this, new PropertyChangedEventArgs(name));
}

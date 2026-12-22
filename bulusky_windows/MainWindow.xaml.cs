using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using BuluskyTV.Windows.Models;
using BuluskyTV.Windows.Services;
using BuluskyTV.Windows.ViewModels;

namespace BuluskyTV.Windows;

public sealed partial class MainWindow : Window
{
    public MainViewModel ViewModel { get; }

    public MainWindow()
    {
        InitializeComponent();
        ViewModel = new MainViewModel(new MediaFoundationEngine());
        var dev = UpdateAndDeviceService.DetectDevice("1.0.0", 100);
        StatusText.Text = $"Windows {dev.OsVersion} ({dev.Architecture}) | v{dev.AppVersionName} | {ViewModel.CapabilityNote}";
    }

    private void OnImportClicked(object sender, RoutedEventArgs e)
    {
        StatusText.Text = "请选择 M3U / M3U8 / XMLTV 文件或输入 Xtream Codes 参数。";
    }

    private void OnSearchClicked(object sender, RoutedEventArgs e)
    {
        StatusText.Text = "频道搜索入口（Ctrl+F）。";
    }

    private void OnDolbyVisionChanged(object sender, SelectionChangedEventArgs e)
    {
        if (sender is ComboBox cb && cb.SelectedItem is ComboBoxItem item)
        {
            ViewModel.DolbyVisionMode = item.Content?.ToString() switch
            {
                "ON" => DolbyVisionMode.On,
                "OFF" => DolbyVisionMode.Off,
                _ => DolbyVisionMode.Auto
            };
            StatusText.Text = $"Dolby Vision 模式已设为: {ViewModel.DolbyVisionMode}";
        }
    }
}

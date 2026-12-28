// v56: live focus-fullscreen preview (Cheal-approved dynamic benchmark).
// The native LibVLC child HWND always sits above XAML in the main window
// (airspace), so the floating UI lives in a separate transparent owned
// overlay window positioned exactly over the main client area. The video
// itself stays in the main window and expands to the full workspace;
// remote/mouse focus moves across the bottom channel cards, dwelling
// ~600 ms switches the fullscreen picture to that channel, and idle
// fades the overlay out into immersion.
using System;
using System.Collections.Generic;
using System.Linq;
using System.Runtime.InteropServices;
using System.Text.RegularExpressions;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Media.Animation;
using Microsoft.UI.Xaml.Media.Imaging;
using WinVirtualKey = global::Windows.System.VirtualKey;

namespace BuluskyTV.Windows;

public sealed partial class MainWindow
{
    private bool _liveFocusActive;
    private bool _liveFocusVisible;
    private bool _liveFocusPointerInside;
    private int _liveFocusIndex;
    private int _liveFocusCategoryIndex;
    private int _liveFocusDockIndex;
    private int _liveFocusZone; // 0 channel cards, 1 categories, 2 dock
    private Window? _liveFocusOverlay;
    private nint _liveFocusOverlayHwnd;
    private Grid? _liveFocusRoot;
    private StackPanel? _liveFocusCardsPanel;
    private ScrollViewer? _liveFocusCardsScroll;
    private StackPanel? _liveFocusCategoriesPanel;
    private readonly List<Border> _liveFocusCardBorders = new();
    private readonly List<ProgressBar?> _liveFocusCardProgress = new();
    private readonly List<Button> _liveFocusCategoryButtons = new();
    private readonly List<Button> _liveFocusDockButtons = new();
    // v71: hidden left drawer (categories + channel list) over fullscreen live
    private Border? _liveFocusDrawer;
    private WinUI.Composition.Hlsl.LiquidGlassBrush? _liveFocusGlassBrush;
    private StackPanel? _liveFocusDrawerCategoriesPanel;
    private StackPanel? _liveFocusDrawerListPanel;
    private ScrollViewer? _liveFocusDrawerScroll;
    private readonly List<Button> _liveFocusDrawerCategoryButtons = new();
    private readonly List<Border> _liveFocusDrawerRowBorders = new();
    private bool _liveFocusDrawerOpen;
    private int _liveFocusDrawerIndex;
    private TextBlock? _liveFocusClockText;
    private TextBlock? _liveFocusChannelText;
    private TextBlock? _liveFocusTitleText;
    private TextBlock? _liveFocusMetaText;
    private TextBlock? _liveFocusNextText;
    private ProgressBar? _liveFocusEpgProgress;
    private Border? _liveFocusStatusPill;
    private TextBlock? _liveFocusStatusText;
    private TextBlock? _liveFocusRouteText;
    private TextBlock? _liveFocusFavoriteText;
    private TextBlock? _liveFocusMuteText;
    private TextBlock? _liveFocusFullscreenText;
    private DispatcherTimer? _liveFocusDwellTimer;
    private DispatcherTimer? _liveFocusStatusTimer;
    private int _liveFocusDwellElapsedMs;
    private ChannelItem? _liveFocusDwellChannel;
    private Storyboard? _liveFocusFadeStoryboard;
    private DateTime _liveFocusLastEmptyClickAt = DateTime.MinValue;

    private static SolidColorBrush LiveFocusBrush(byte a, byte r, byte g, byte b)
        => new(global::Windows.UI.Color.FromArgb(a, r, g, b));

    // v72: same refraction material as the bottom dock Cheal approved, owned by
    // the overlay XAML root and shared by its floating surfaces (drawer, cards,
    // categories, top buttons, status pill). Appearance mode/slider sync in
    // ApplyAppearanceMode; Normal mode disables it to the solid fallback.
    private WinUI.Composition.Hlsl.LiquidGlassBrush LiveFocusGlassBrush()
    {
        _liveFocusGlassBrush ??= new WinUI.Composition.Hlsl.LiquidGlassBrush
        {
            FallbackColor = global::Windows.UI.Color.FromArgb(0xE6, 0x12, 0x16, 0x1B),
            BlurRadius = 9,
            RefractionStrength = 30,
            DispersionStrength = 0.7,
            CornerRadius = 20,
            BorderThickness = 1.5,
            HighlightStrength = 1.15,
            BezelWidth = 36,
            GlassThickness = 58,
            RefractiveIndex = 1.5,
            TintOpacity = 0.10,
            TintRed = 0.94,
            TintGreen = 0.97,
            TintBlue = 1.0,
            Saturation = 1.08,
        };
        return _liveFocusGlassBrush;
    }

    // ---------- transparent overlay window plumbing ----------

    private sealed class LiveFocusTransparentBackdrop : Microsoft.UI.Xaml.Media.SystemBackdrop
    {
        private global::Windows.UI.Composition.Compositor? _compositor;
        private global::Windows.UI.Composition.CompositionColorBrush? _brush;

        protected override void OnTargetConnected(
            Microsoft.UI.Composition.ICompositionSupportsSystemBackdrop connectedTarget, XamlRoot xamlRoot)
        {
            _compositor ??= new global::Windows.UI.Composition.Compositor();
            _brush = _compositor.CreateColorBrush(global::Windows.UI.Color.FromArgb(0, 0, 0, 0));
            connectedTarget.SystemBackdrop = _brush;
            base.OnTargetConnected(connectedTarget, xamlRoot);
        }

        protected override void OnTargetDisconnected(
            Microsoft.UI.Composition.ICompositionSupportsSystemBackdrop disconnectedTarget)
        {
            try { disconnectedTarget.SystemBackdrop = null; } catch { }
            try { _brush?.Dispose(); } catch { }
            _brush = null;
            base.OnTargetDisconnected(disconnectedTarget);
        }
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct LiveFocusRect { public int Left; public int Top; public int Right; public int Bottom; }
    [StructLayout(LayoutKind.Sequential)]
    private struct LiveFocusPoint { public int X; public int Y; }
    [StructLayout(LayoutKind.Sequential)]
    private struct LiveFocusMargins { public int Left; public int Right; public int Top; public int Bottom; }
    [StructLayout(LayoutKind.Sequential)]
    private struct LiveFocusBlurBehind
    {
        public int Flags;
        [MarshalAs(UnmanagedType.Bool)] public bool Enable;
        public nint Region;
        [MarshalAs(UnmanagedType.Bool)] public bool TransitionOnMaximized;
    }

    private delegate nint LiveFocusSubclassProc(nint hwnd, uint msg, nint wParam, nint lParam, nint subclassId, nint refData);
    private LiveFocusSubclassProc? _liveFocusSubclassProc; // kept alive for the subclass

    [DllImport("user32.dll", EntryPoint = "GetWindowLongPtrW")] private static extern nint GetWindowLongPtrLiveFocus(nint hwnd, int index);
    [DllImport("user32.dll", EntryPoint = "SetWindowLongPtrW")] private static extern nint SetWindowLongPtrLiveFocus(nint hwnd, int index, nint value);
    [DllImport("user32.dll")] private static extern bool SetWindowPos(nint hwnd, nint insertAfter, int x, int y, int cx, int cy, uint flags);
    [DllImport("user32.dll")] private static extern bool GetClientRect(nint hwnd, out LiveFocusRect rect);
    [DllImport("user32.dll")] private static extern bool ClientToScreen(nint hwnd, ref LiveFocusPoint point);
    [DllImport("user32.dll")] private static extern bool IsIconic(nint hwnd);
    [DllImport("user32.dll")] private static extern nint CreateRectRgn(int left, int top, int right, int bottom);
    [DllImport("user32.dll")] private static extern nint CreateSolidBrush(uint color);
    [DllImport("user32.dll")] private static extern int FillRect(nint hdc, ref LiveFocusRect rect, nint brush);
    [DllImport("gdi32.dll")] private static extern bool DeleteObject(nint obj);
    [DllImport("comctl32.dll")] private static extern bool SetWindowSubclass(nint hwnd, LiveFocusSubclassProc proc, nint subclassId, nint refData);
    [DllImport("comctl32.dll")] private static extern nint DefSubclassProc(nint hwnd, uint msg, nint wParam, nint lParam);
    [DllImport("dwmapi.dll")] private static extern int DwmExtendFrameIntoClientArea(nint hwnd, ref LiveFocusMargins margins);
    [DllImport("dwmapi.dll")] private static extern int DwmEnableBlurBehindWindow(nint hwnd, ref LiveFocusBlurBehind blur);

    private nint LiveFocusSubclass(nint hwnd, uint msg, nint wParam, nint lParam, nint subclassId, nint refData)
    {
        // WM_ERASEBKGND: paint black so DWM alpha treats the surface as
        // transparent instead of showing an opaque backdrop.
        if (msg == 0x0014 && GetClientRect(hwnd, out var rect))
        {
            nint brush = CreateSolidBrush(0);
            if (brush != IntPtr.Zero)
            {
                FillRect(wParam, ref rect, brush);
                DeleteObject(brush);
            }
            return 1;
        }
        return DefSubclassProc(hwnd, msg, wParam, lParam);
    }

    private void EnsureLiveFocusOverlay()
    {
        if (_liveFocusOverlay != null) return;
        try
        {
            var overlay = new Window
            {
                Title = "Bulusky",
                SystemBackdrop = new LiveFocusTransparentBackdrop(),
                ExtendsContentIntoTitleBar = true,
            };
            overlay.Content = BuildLiveFocusOverlayContent();
            try { ApplyAppearanceMode(); } catch { } // v72: sync overlay glass with mode/slider
            _liveFocusOverlay = overlay;
            _liveFocusOverlayHwnd = WinRT.Interop.WindowNative.GetWindowHandle(overlay);
            try
            {
                if (overlay.AppWindow?.Presenter is Microsoft.UI.Windowing.OverlappedPresenter presenter)
                {
                    presenter.SetBorderAndTitleBar(false, false);
                    presenter.IsResizable = false;
                    presenter.IsMaximizable = false;
                    presenter.IsMinimizable = false;
                }
                if (overlay.AppWindow != null) overlay.AppWindow.IsShownInSwitchers = false;
            }
            catch { }
            try
            {
                // Owned by the main window (stays above it, follows minimize),
                // tool-window + no-activate so keyboard focus never leaves main.
                const int GWL_EXSTYLE = -20;
                const long WS_EX_TOOLWINDOW = 0x00000080L;
                const long WS_EX_NOACTIVATE = 0x08000000L;
                const long WS_EX_APPWINDOW = 0x00040000L;
                long ex = (long)GetWindowLongPtrLiveFocus(_liveFocusOverlayHwnd, GWL_EXSTYLE);
                ex = (ex | WS_EX_TOOLWINDOW | WS_EX_NOACTIVATE) & ~WS_EX_APPWINDOW;
                SetWindowLongPtrLiveFocus(_liveFocusOverlayHwnd, GWL_EXSTYLE, (nint)ex);
                SetWindowLongPtrLiveFocus(_liveFocusOverlayHwnd, -8, _mainWindowHwnd); // GWLP_HWNDPARENT
                var margins = new LiveFocusMargins { Left = 0, Right = 0, Top = 0, Bottom = 0 };
                DwmExtendFrameIntoClientArea(_liveFocusOverlayHwnd, ref margins);
                nint region = CreateRectRgn(-2, -2, -1, -1);
                var blur = new LiveFocusBlurBehind { Flags = 0x1 | 0x2, Enable = true, Region = region, TransitionOnMaximized = false };
                DwmEnableBlurBehindWindow(_liveFocusOverlayHwnd, ref blur);
                if (region != IntPtr.Zero) DeleteObject(region);
                _liveFocusSubclassProc = LiveFocusSubclass;
                SetWindowSubclass(_liveFocusOverlayHwnd, _liveFocusSubclassProc, 1, IntPtr.Zero);
            }
            catch { }
            overlay.Closed += (_, _) =>
            {
                _liveFocusOverlay = null;
                _liveFocusOverlayHwnd = IntPtr.Zero;
                if (_liveFocusActive) ExitLiveFocusMode(restoreClassic: true);
            };
            overlay.Activate();
            SyncLiveFocusOverlayBounds();
            // Activation must stay with the main window for keyboard/remote.
            try { SetForegroundWindow(_mainWindowHwnd); } catch { }
        }
        catch
        {
            _liveFocusOverlay = null;
            _liveFocusOverlayHwnd = IntPtr.Zero;
        }
    }

    [DllImport("user32.dll")] private static extern bool SetForegroundWindow(nint hwnd);

    private void SyncLiveFocusOverlayBounds()
    {
        if (_liveFocusOverlayHwnd == IntPtr.Zero || _mainWindowHwnd == IntPtr.Zero) return;
        try
        {
            if (!_liveFocusActive || IsIconic(_mainWindowHwnd))
            {
                ShowWindow(_liveFocusOverlayHwnd, 0);
                return;
            }
            if (!GetClientRect(_mainWindowHwnd, out var rect)) return;
            var origin = new LiveFocusPoint { X = 0, Y = 0 };
            if (!ClientToScreen(_mainWindowHwnd, ref origin)) return;
            int width = Math.Max(1, rect.Right - rect.Left);
            int height = Math.Max(1, rect.Bottom - rect.Top);
            const uint SWP_NOACTIVATE = 0x0010;
            const uint SWP_SHOWWINDOW = 0x0040;
            SetWindowPos(_liveFocusOverlayHwnd, IntPtr.Zero, origin.X, origin.Y, width, height,
                SWP_NOACTIVATE | SWP_SHOWWINDOW);
            if (_liveFocusClockText != null) _liveFocusClockText.Text = DateTime.Now.ToString("HH:mm");
        }
        catch { }
    }

    private void CloseLiveFocusOverlay()
    {
        try { _liveFocusOverlay?.Close(); } catch { }
        _liveFocusOverlay = null;
        _liveFocusOverlayHwnd = IntPtr.Zero;
    }

    // ---------- overlay content (built in code, no extra XAML) ----------

    private static TextBlock LiveFocusText(string text, double size, bool bold = false,
        byte a = 255, byte r = 245, byte g = 248, byte b = 255, string? family = null)
    {
        var tb = new TextBlock
        {
            Text = text,
            FontSize = size,
            FontWeight = bold ? Microsoft.UI.Text.FontWeights.SemiBold : Microsoft.UI.Text.FontWeights.Normal,
            Foreground = LiveFocusBrush(a, r, g, b),
            TextTrimming = TextTrimming.CharacterEllipsis,
            MaxLines = 1,
        };
        if (!string.IsNullOrEmpty(family)) tb.FontFamily = new FontFamily(family);
        return tb;
    }

    private Button LiveFocusGlassButton(UIElement content, Action onClick, double radius = 16)
    {
        var btn = new Button
        {
            Content = content,
            Padding = new Thickness(14, 7, 14, 7),
            CornerRadius = new CornerRadius(radius),
            Background = LiveFocusGlassBrush(),
            BorderBrush = LiveFocusBrush(0, 0, 0, 0),
            BorderThickness = new Thickness(0),
            UseSystemFocusVisuals = false,
        };
        btn.Click += (_, _) => { _immersiveIdleTicks = 0; onClick(); };
        btn.PointerEntered += (_, _) => { _liveFocusPointerInside = true; _immersiveIdleTicks = 0; };
        return btn;
    }

    // v77: equal-size vector caption glyphs (12px, 1.4 stroke, optically centered)
    private Button LiveFocusCaptionButton(string kind, Action onClick)
    {
        var stroke = LiveFocusBrush(255, 255, 255, 255);
        var canvas = new Canvas { Width = 12, Height = 12 };
        if (kind == "min")
        {
            canvas.Children.Add(new Microsoft.UI.Xaml.Shapes.Line { X1 = 1, Y1 = 6, X2 = 11, Y2 = 6, Stroke = stroke, StrokeThickness = 1.4 });
        }
        else if (kind == "max")
        {
            canvas.Children.Add(new Microsoft.UI.Xaml.Shapes.Rectangle { Width = 10, Height = 10, Stroke = stroke, StrokeThickness = 1.4, Fill = LiveFocusBrush(0, 0, 0, 0) });
            Canvas.SetLeft(canvas.Children[0], 1); Canvas.SetTop(canvas.Children[0], 1);
        }
        else
        {
            canvas.Children.Add(new Microsoft.UI.Xaml.Shapes.Line { X1 = 1.5, Y1 = 1.5, X2 = 10.5, Y2 = 10.5, Stroke = stroke, StrokeThickness = 1.4 });
            canvas.Children.Add(new Microsoft.UI.Xaml.Shapes.Line { X1 = 10.5, Y1 = 1.5, X2 = 1.5, Y2 = 10.5, Stroke = stroke, StrokeThickness = 1.4 });
        }
        var btn = new Button
        {
            Content = canvas,
            Width = 40, Height = 34,
            Padding = new Thickness(0),
            CornerRadius = new CornerRadius(17),
            Background = LiveFocusBrush(0, 0, 0, 0),
            BorderThickness = new Thickness(0),
            UseSystemFocusVisuals = false,
            HorizontalContentAlignment = HorizontalAlignment.Center,
            VerticalContentAlignment = VerticalAlignment.Center,
        };
        btn.Click += (_, _) => { _immersiveIdleTicks = 0; onClick(); };
        btn.PointerEntered += (_, _) =>
        {
            _liveFocusPointerInside = true; _immersiveIdleTicks = 0;
            btn.Background = kind == "close" ? LiveFocusBrush(255, 0xE8, 0x11, 0x23) : LiveFocusBrush(60, 255, 255, 255);
        };
        btn.PointerExited += (_, _) => btn.Background = LiveFocusBrush(0, 0, 0, 0);
        return btn;
    }

    private UIElement BuildLiveFocusOverlayContent()
    {
        _liveFocusGlassBrush = null; // fresh brush for this overlay XAML root
        var root = new Grid { Background = LiveFocusBrush(0, 0, 0, 0), RequestedTheme = ElementTheme.Dark };
        _liveFocusRoot = root;
        root.PointerEntered += (_, _) => { _liveFocusPointerInside = true; _immersiveIdleTicks = 0; };
        root.PointerExited += (_, _) => { _liveFocusPointerInside = false; };
        root.PointerPressed += (_, e) =>
        {
            _immersiveIdleTicks = 0;
            // v71: click on empty screen toggles the hidden left drawer
            if (e.OriginalSource == root)
                SetLiveFocusDrawer(!_liveFocusDrawerOpen);
            // Double-click on empty overlay area toggles true fullscreen,
            // matching the existing immersive video behaviour.
            try
            {
                var point = e.GetCurrentPoint(root);
                if (point.Properties.IsLeftButtonPressed)
                {
                    var now = DateTime.Now;
                    if ((now - _liveFocusLastEmptyClickAt).TotalMilliseconds < 450)
                    {
                        SetFullscreen(!IsFullscreen());
                        _liveFocusLastEmptyClickAt = DateTime.MinValue;
                    }
                    else _liveFocusLastEmptyClickAt = now;
                }
            }
            catch { }
        };

        // Top/bottom scrims so info and cards stay readable over any picture.
        var topScrim = new Border { Height = 300, VerticalAlignment = VerticalAlignment.Top, IsHitTestVisible = false };
        var topGrad = new LinearGradientBrush { StartPoint = new global::Windows.Foundation.Point(0, 0), EndPoint = new global::Windows.Foundation.Point(0, 1) };
        topGrad.GradientStops.Add(new GradientStop { Color = global::Windows.UI.Color.FromArgb(0xB8, 2, 8, 14), Offset = 0 });
        topGrad.GradientStops.Add(new GradientStop { Color = global::Windows.UI.Color.FromArgb(0, 2, 8, 14), Offset = 1 });
        topScrim.Background = topGrad;
        root.Children.Add(topScrim);
        var bottomScrim = new Border { Height = 360, VerticalAlignment = VerticalAlignment.Bottom, IsHitTestVisible = false };
        var bottomGrad = new LinearGradientBrush { StartPoint = new global::Windows.Foundation.Point(0, 0), EndPoint = new global::Windows.Foundation.Point(0, 1) };
        bottomGrad.GradientStops.Add(new GradientStop { Color = global::Windows.UI.Color.FromArgb(0, 2, 8, 14), Offset = 0 });
        bottomGrad.GradientStops.Add(new GradientStop { Color = global::Windows.UI.Color.FromArgb(0xD9, 2, 8, 14), Offset = 1 });
        bottomScrim.Background = bottomGrad;
        root.Children.Add(bottomScrim);

        // Top bar: brand left; clock + home/settings/window capsule right.
        var topBar = new Grid { Margin = new Thickness(40, 26, 40, 0), VerticalAlignment = VerticalAlignment.Top };
        topBar.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        topBar.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        // v76: extracted 3D lockup (icon + letters) in live overlay top bar;
        // whole overlay (logo included) fades out while playing, wakes on input.
        var brand = new Image
        {
            Height = 44, Stretch = Microsoft.UI.Xaml.Media.Stretch.Uniform,
            HorizontalAlignment = HorizontalAlignment.Left, VerticalAlignment = VerticalAlignment.Center,
            Source = new Microsoft.UI.Xaml.Media.Imaging.BitmapImage(new Uri("ms-appx:///Assets/Logo/bulusky-logo-3d-dark.png")),
        };
        topBar.Children.Add(brand);

        var topRight = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 10, VerticalAlignment = VerticalAlignment.Center };
        Grid.SetColumn(topRight, 1);
        _liveFocusClockText = LiveFocusText(DateTime.Now.ToString("HH:mm"), 17, bold: true);
        _liveFocusClockText.VerticalAlignment = VerticalAlignment.Center;
        _liveFocusClockText.Margin = new Thickness(0, 0, 8, 0);
        topRight.Children.Add(_liveFocusClockText);
        topRight.Children.Add(LiveFocusGlassButton(LiveFocusText("首页", 14), () => OnTopNavLibraryClicked(this, new RoutedEventArgs())));
        topRight.Children.Add(LiveFocusGlassButton(LiveFocusText("设置", 14), () => OnToggleSettingsClicked(this, new RoutedEventArgs())));
        // v77: window buttons grouped in ONE glass capsule with equal vector
        // glyphs (Cheal: three separate circles with mismatched -/square/X
        // glyph sizes looked wrong next to Settings).
        var captionCapsule = new Border
        {
            CornerRadius = new CornerRadius(17),
            Background = LiveFocusGlassBrush(),
            BorderThickness = new Thickness(0),
            Padding = new Thickness(4, 0, 4, 0),
            VerticalAlignment = VerticalAlignment.Center,
        };
        var captionRow = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 2 };
        captionRow.Children.Add(LiveFocusCaptionButton("min", () => OnWinMinimizeClicked(this, new RoutedEventArgs())));
        captionRow.Children.Add(LiveFocusCaptionButton("max", () => OnWinMaximizeClicked(this, new RoutedEventArgs())));
        captionRow.Children.Add(LiveFocusCaptionButton("close", () => OnWinCloseClicked(this, new RoutedEventArgs())));
        captionCapsule.Child = captionRow;
        topRight.Children.Add(captionCapsule);
        topBar.Children.Add(topRight);
        root.Children.Add(topBar);

        // Programme info, top-left under the brand.
        var info = new StackPanel
        {
            Margin = new Thickness(42, 104, 0, 0),
            HorizontalAlignment = HorizontalAlignment.Left,
            VerticalAlignment = VerticalAlignment.Top,
            Spacing = 4, MaxWidth = 720,
        };
        _liveFocusChannelText = LiveFocusText("", 16, bold: true, a: 255, r: 0x5E, g: 0xEA, b: 0xD4);
        _liveFocusTitleText = LiveFocusText("", 46, bold: true, family: "SimSun");
        _liveFocusTitleText.MaxLines = 2;
        _liveFocusTitleText.TextWrapping = TextWrapping.Wrap;
        _liveFocusMetaText = LiveFocusText("", 15, a: 0xE6, r: 0xE2, g: 0xEE, b: 0xF5);
        _liveFocusEpgProgress = new ProgressBar
        {
            Width = 390, Height = 4, Minimum = 0, Maximum = 1, Value = 0,
            HorizontalAlignment = HorizontalAlignment.Left, Margin = new Thickness(0, 8, 0, 4),
            Foreground = LiveFocusBrush(255, 0x38, 0xE1, 0xFF),
            Background = LiveFocusBrush(0x47, 0xFF, 0xFF, 0xFF),
        };
        _liveFocusNextText = LiveFocusText("", 14, a: 0xD9, r: 0xCD, g: 0xDC, b: 0xE6);
        info.Children.Add(_liveFocusChannelText);
        info.Children.Add(_liveFocusTitleText);
        info.Children.Add(_liveFocusMetaText);
        info.Children.Add(_liveFocusEpgProgress);
        info.Children.Add(_liveFocusNextText);
        root.Children.Add(info);

        // Status pill (loading / failover / toast) above the category row.
        _liveFocusStatusText = LiveFocusText("", 14);
        _liveFocusStatusPill = new Border
        {
            Child = _liveFocusStatusText,
            Background = LiveFocusGlassBrush(),
            BorderThickness = new Thickness(0),
            CornerRadius = new CornerRadius(20), Padding = new Thickness(18, 8, 18, 8),
            HorizontalAlignment = HorizontalAlignment.Center, VerticalAlignment = VerticalAlignment.Bottom,
            Margin = new Thickness(0, 0, 0, 258), Visibility = Visibility.Collapsed, IsHitTestVisible = false,
        };
        root.Children.Add(_liveFocusStatusPill);

        // Bottom block: categories + dock row, then floating channel cards.
        var bottom = new StackPanel
        {
            VerticalAlignment = VerticalAlignment.Bottom,
            Margin = new Thickness(0, 0, 0, 26), Spacing = 14,
        };
        var row = new Grid { Margin = new Thickness(40, 0, 40, 0) };
        row.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        row.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        _liveFocusCategoriesPanel = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 10, VerticalAlignment = VerticalAlignment.Center };
        var catScroll = new ScrollViewer
        {
            Content = _liveFocusCategoriesPanel,
            HorizontalScrollMode = ScrollMode.Enabled, HorizontalScrollBarVisibility = ScrollBarVisibility.Hidden,
            VerticalScrollMode = ScrollMode.Disabled, VerticalScrollBarVisibility = ScrollBarVisibility.Disabled,
        };
        row.Children.Add(catScroll);
        var dock = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 8, VerticalAlignment = VerticalAlignment.Center };
        Grid.SetColumn(dock, 1);
        _liveFocusDockButtons.Clear();
        _liveFocusRouteText = LiveFocusText("线路", 14);
        _liveFocusFavoriteText = LiveFocusText("喜欢", 14);
        _liveFocusMuteText = LiveFocusText("静音", 14);
        _liveFocusFullscreenText = LiveFocusText("全屏", 14);
        var dockTexts = new[] { _liveFocusRouteText, _liveFocusFavoriteText, _liveFocusMuteText, _liveFocusFullscreenText };
        for (int i = 0; i < dockTexts.Length; i++)
        {
            int idx = i;
            var btn = LiveFocusGlassButton(dockTexts[i], () => ActivateLiveFocusDock(idx));
            btn.PointerEntered += (_, _) => { _liveFocusZone = 2; _liveFocusDockIndex = idx; RefreshLiveFocusVisuals(); };
            _liveFocusDockButtons.Add(btn);
            dock.Children.Add(btn);
        }
        // v70: category capsules back above the channel cards (Cheal: with
        // channels from many countries the cards need a category row).
        // Dock buttons stay off-tree; route/favorite/mute/fullscreen remain
        // in the classic layout via Esc.
        bottom.Children.Add(row);

        _liveFocusCardsPanel = new StackPanel
        {
            Orientation = Orientation.Horizontal, Spacing = 14,
            Padding = new Thickness(40, 10, 40, 12),
        };
        _liveFocusCardsScroll = new ScrollViewer
        {
            Content = _liveFocusCardsPanel,
            HorizontalScrollMode = ScrollMode.Enabled, HorizontalScrollBarVisibility = ScrollBarVisibility.Hidden,
            VerticalScrollMode = ScrollMode.Disabled, VerticalScrollBarVisibility = ScrollBarVisibility.Disabled,
        };
        bottom.Children.Add(_liveFocusCardsScroll);
        // v58: operation hint removed per Cheal (fig4).
        root.Children.Add(bottom);

        // v71: left drawer, hidden by default. Click screen or press OK to
        // show it; Esc / click again / picking a channel hides it. Live page
        // itself is fullscreen, the list floats over the picture.
        var drawerGrid = new Grid { RowSpacing = 14 };
        drawerGrid.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
        drawerGrid.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
        drawerGrid.RowDefinitions.Add(new RowDefinition { Height = new GridLength(1, GridUnitType.Star) });
        drawerGrid.Children.Add(LiveFocusText("频道", 22, bold: true));
        _liveFocusDrawerCategoriesPanel = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 8 };
        var drawerCatScroll = new ScrollViewer
        {
            Content = _liveFocusDrawerCategoriesPanel,
            HorizontalScrollMode = ScrollMode.Enabled, HorizontalScrollBarVisibility = ScrollBarVisibility.Hidden,
            VerticalScrollMode = ScrollMode.Disabled, VerticalScrollBarVisibility = ScrollBarVisibility.Disabled,
        };
        Grid.SetRow(drawerCatScroll, 1);
        drawerGrid.Children.Add(drawerCatScroll);
        _liveFocusDrawerListPanel = new StackPanel { Spacing = 4 };
        _liveFocusDrawerScroll = new ScrollViewer
        {
            Content = _liveFocusDrawerListPanel,
            HorizontalScrollMode = ScrollMode.Disabled, HorizontalScrollBarVisibility = ScrollBarVisibility.Disabled,
            VerticalScrollMode = ScrollMode.Enabled, VerticalScrollBarVisibility = ScrollBarVisibility.Hidden,
        };
        Grid.SetRow(_liveFocusDrawerScroll, 2);
        drawerGrid.Children.Add(_liveFocusDrawerScroll);
        _liveFocusDrawer = new Border
        {
            Child = drawerGrid,
            Width = 392,
            HorizontalAlignment = HorizontalAlignment.Left,
            VerticalAlignment = VerticalAlignment.Stretch,
            Background = LiveFocusGlassBrush(),
            BorderThickness = new Thickness(0),
            CornerRadius = new CornerRadius(24),
            Margin = new Thickness(16, 88, 0, 16),
            Padding = new Thickness(24, 22, 18, 22),
            Visibility = Visibility.Collapsed,
        };
        root.Children.Add(_liveFocusDrawer);
        return root;
    }

    // ---------- cards / categories / info ----------

    private void RebuildLiveFocusOverlay()
    {
        if (_liveFocusCardsPanel == null || _liveFocusCategoriesPanel == null) return;
        try
        {
            // Categories from the same source as the classic list.
            _liveFocusCategoriesPanel.Children.Clear();
            _liveFocusCategoryButtons.Clear();
            var cats = (ChannelCategoryListView?.ItemsSource as IEnumerable<ChannelCategoryItem>)?.ToList()
                       ?? new List<ChannelCategoryItem>();
            for (int i = 0; i < cats.Count; i++)
            {
                int idx = i;
                var cat = cats[i];
                var btn = LiveFocusGlassButton(
                    LiveFocusText(cat.Count > 0 ? $"{cat.Name}  {cat.Count}" : cat.Name, 15),
                    () => SelectLiveFocusCategory(idx), radius: 20);
                btn.PointerEntered += (_, _) => { _liveFocusZone = 1; _liveFocusCategoryIndex = idx; RefreshLiveFocusVisuals(); };
                _liveFocusCategoryButtons.Add(btn);
                _liveFocusCategoriesPanel.Children.Add(btn);
            }
            // v71: same categories inside the left drawer
            if (_liveFocusDrawerCategoriesPanel != null)
            {
                _liveFocusDrawerCategoriesPanel.Children.Clear();
                _liveFocusDrawerCategoryButtons.Clear();
                for (int i = 0; i < cats.Count; i++)
                {
                    int idx = i;
                    var cat = cats[i];
                    var btn = LiveFocusGlassButton(
                        LiveFocusText(cat.Count > 0 ? $"{cat.Name}  {cat.Count}" : cat.Name, 14),
                        () => SelectLiveFocusCategory(idx, fromDrawer: true), radius: 18);
                    _liveFocusDrawerCategoryButtons.Add(btn);
                    _liveFocusDrawerCategoriesPanel.Children.Add(btn);
                }
            }
            _liveFocusCategoryIndex = Math.Clamp(
                cats.FindIndex(c => c.Name == _selectedChannelCategory), 0, Math.Max(0, cats.Count - 1));

            _liveFocusCardsPanel.Children.Clear();
            _liveFocusCardBorders.Clear();
            _liveFocusCardProgress.Clear();
            for (int i = 0; i < _visibleChannels.Count; i++)
            {
                int idx = i;
                var channel = _visibleChannels[i];
                var card = BuildLiveFocusCard(channel, idx);
                _liveFocusCardsPanel.Children.Add(card);
            }
            // v71: drawer channel rows
            if (_liveFocusDrawerListPanel != null)
            {
                _liveFocusDrawerListPanel.Children.Clear();
                _liveFocusDrawerRowBorders.Clear();
                for (int i = 0; i < _visibleChannels.Count; i++)
                {
                    int idx = i;
                    var channel = _visibleChannels[i];
                    _liveFocusDrawerListPanel.Children.Add(BuildLiveFocusDrawerRow(channel, idx));
                }
                if (_liveFocusDrawer != null)
                    _liveFocusDrawer.Visibility = _liveFocusDrawerOpen ? Visibility.Visible : Visibility.Collapsed;
            }
            if (_visibleChannels.Count > 0)
                _liveFocusIndex = Math.Clamp(_liveFocusIndex, 0, _visibleChannels.Count - 1);
            RefreshLiveFocusVisuals();
            UpdateLiveFocusInfo();
            UpdateLiveFocusDockLabels();
            DispatcherQueue.TryEnqueue(() => ScrollLiveFocusCardIntoView(animate: false));
        }
        catch { }
    }

    private Button BuildLiveFocusDrawerRow(ChannelItem channel, int index)
    {
        var grid = new Grid { ColumnSpacing = 12, Height = 52 };
        grid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(40) });
        grid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        grid.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        int number = _allChannels.IndexOf(channel) + 1;
        var num = LiveFocusText(number > 0 ? number.ToString("00") : "--", 13, bold: true, r: 0x5E, g: 0xEA, b: 0xD4);
        num.VerticalAlignment = VerticalAlignment.Center;
        grid.Children.Add(num);
        var texts = new StackPanel { Spacing = 1, VerticalAlignment = VerticalAlignment.Center };
        Grid.SetColumn(texts, 1);
        texts.Children.Add(LiveFocusText(channel.Name, 16, bold: true));
        string programme = ParseLiveFocusProgramme(channel).Title;
        texts.Children.Add(LiveFocusText(
            string.IsNullOrWhiteSpace(programme) ? channel.Group : programme,
            12, a: 0xD9, r: 0xCD, g: 0xDC, b: 0xE6));
        grid.Children.Add(texts);
        if (channel == _currentChannel)
        {
            var badge = new Border
            {
                Background = LiveFocusBrush(255, 0xEF, 0x44, 0x44), CornerRadius = new CornerRadius(10),
                Padding = new Thickness(8, 1, 8, 2), VerticalAlignment = VerticalAlignment.Center,
                Child = LiveFocusText("直播中", 11, bold: true),
            };
            Grid.SetColumn(badge, 2);
            grid.Children.Add(badge);
        }
        var border = new Border
        {
            Child = grid,
            CornerRadius = new CornerRadius(12),
            Padding = new Thickness(12, 4, 12, 4),
            Background = LiveFocusBrush(0, 0, 0, 0),
            BorderBrush = LiveFocusBrush(0, 0, 0, 0),
            BorderThickness = new Thickness(1),
        };
        _liveFocusDrawerRowBorders.Add(border);
        var btn = new Button
        {
            Content = border, Padding = new Thickness(0),
            HorizontalAlignment = HorizontalAlignment.Stretch,
            HorizontalContentAlignment = HorizontalAlignment.Stretch,
            Background = LiveFocusBrush(0, 0, 0, 0), BorderThickness = new Thickness(0),
            CornerRadius = new CornerRadius(12), UseSystemFocusVisuals = false,
        };
        btn.PointerEntered += (_, _) =>
        {
            _liveFocusPointerInside = true;
            _immersiveIdleTicks = 0;
            _liveFocusZone = 3;
            _liveFocusDrawerIndex = index;
            RefreshLiveFocusVisuals();
        };
        btn.Click += (_, _) =>
        {
            _immersiveIdleTicks = 0;
            _liveFocusDrawerIndex = index;
            SetLiveFocusDrawer(false);
            if (channel != _currentChannel) PlayChannel(channel);
        };
        return btn;
    }

    // v71: show/hide the hidden left drawer over fullscreen live.
    private void SetLiveFocusDrawer(bool open)
    {
        _liveFocusDrawerOpen = open;
        _immersiveIdleTicks = 0;
        if (open)
        {
            if (!_liveFocusVisible) SetLiveFocusVisible(true);
            int currentIdx = _currentChannel == null ? -1 : _visibleChannels.IndexOf(_currentChannel);
            _liveFocusDrawerIndex = Math.Clamp(
                currentIdx >= 0 ? currentIdx : _liveFocusIndex, 0, Math.Max(0, _visibleChannels.Count - 1));
            _liveFocusZone = 3;
            _keyboardFocusPinned = true;
        }
        else if (_liveFocusZone == 3) _liveFocusZone = 0;
        if (_liveFocusDrawer != null)
            _liveFocusDrawer.Visibility = open ? Visibility.Visible : Visibility.Collapsed;
        RefreshLiveFocusVisuals();
        if (open) DispatcherQueue.TryEnqueue(ScrollLiveFocusDrawerIntoView);
    }

    private void ScrollLiveFocusDrawerIntoView()
    {
        try
        {
            if (_liveFocusDrawerScroll == null) return;
            double viewport = _liveFocusDrawerScroll.ActualHeight;
            if (viewport <= 0) return;
            double target = _liveFocusDrawerIndex * 56 - viewport / 2 + 28;
            _liveFocusDrawerScroll.ChangeView(null, Math.Max(0, target), null, true);
        }
        catch { }
    }

    private Button BuildLiveFocusCard(ChannelItem channel, int index)
    {
        var inner = new Grid { Width = 218, Height = 128 };
        inner.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
        inner.RowDefinitions.Add(new RowDefinition { Height = new GridLength(1, GridUnitType.Star) });
        inner.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });

        int number = _allChannels.IndexOf(channel) + 1;
        var top = new Grid();
        top.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        top.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        top.Children.Add(LiveFocusText(number > 0 ? number.ToString("00") : "--", 13, bold: true, r: 0x5E, g: 0xEA, b: 0xD4));
        if (channel == _currentChannel)
        {
            var badge = new Border
            {
                Background = LiveFocusBrush(255, 0xEF, 0x44, 0x44), CornerRadius = new CornerRadius(11),
                Padding = new Thickness(10, 2, 10, 3),
                Child = LiveFocusText("直播中", 12, bold: true),
            };
            Grid.SetColumn(badge, 1);
            top.Children.Add(badge);
        }
        inner.Children.Add(top);

        var middle = new StackPanel { Spacing = 3, VerticalAlignment = VerticalAlignment.Center };
        Grid.SetRow(middle, 1);
        var nameRow = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 10 };
        if (!string.IsNullOrWhiteSpace(channel.LogoUrl)
            && Uri.TryCreate(channel.LogoUrl, UriKind.Absolute, out var logoUri))
        {
            try
            {
                var logo = new Image
                {
                    Source = new BitmapImage(logoUri), Width = 34, Height = 34,
                    Stretch = Stretch.Uniform, VerticalAlignment = VerticalAlignment.Center,
                };
                logo.ImageFailed += (_, _) => logo.Visibility = Visibility.Collapsed;
                nameRow.Children.Add(logo);
            }
            catch { }
        }
        var nameText = LiveFocusText(channel.Name, 21, bold: true);
        nameText.MaxWidth = 168;
        nameText.VerticalAlignment = VerticalAlignment.Center;
        nameRow.Children.Add(nameText);
        middle.Children.Add(nameRow);
        string programme = ParseLiveFocusProgramme(channel).Title;
        middle.Children.Add(LiveFocusText(
            string.IsNullOrWhiteSpace(programme) ? channel.Group : programme,
            14, a: 0xD9, r: 0xCD, g: 0xDC, b: 0xE6));
        inner.Children.Add(middle);

        var progress = new ProgressBar
        {
            Height = 4, Minimum = 0, Maximum = 1,
            Value = channel == _currentChannel ? 1 : 0,
            Foreground = LiveFocusBrush(255, 0x34, 0xE0, 0x7A),
            Background = LiveFocusBrush(0x33, 0xFF, 0xFF, 0xFF),
        };
        Grid.SetRow(progress, 2);
        inner.Children.Add(progress);
        _liveFocusCardProgress.Add(progress);

        var border = new Border
        {
            Child = inner,
            CornerRadius = new CornerRadius(20),
            Padding = new Thickness(18, 14, 18, 12),
            Background = LiveFocusGlassBrush(),
            BorderBrush = LiveFocusBrush(0, 0, 0, 0),
            BorderThickness = new Thickness(0),
            RenderTransformOrigin = new global::Windows.Foundation.Point(0.5, 0.5),
            RenderTransform = new ScaleTransform { ScaleX = 1, ScaleY = 1 },
        };
        _liveFocusCardBorders.Add(border);

        var btn = new Button
        {
            Content = border, Padding = new Thickness(0),
            Background = LiveFocusBrush(0, 0, 0, 0), BorderThickness = new Thickness(0),
            CornerRadius = new CornerRadius(20), UseSystemFocusVisuals = false,
        };
        btn.PointerEntered += (_, _) =>
        {
            _liveFocusPointerInside = true;
            _immersiveIdleTicks = 0;
            _liveFocusZone = 0;
            if (index != _liveFocusIndex) MoveLiveFocusTo(index, dwell: true);
            else RefreshLiveFocusVisuals();
        };
        btn.Click += (_, _) =>
        {
            _immersiveIdleTicks = 0;
            _liveFocusZone = 0;
            _liveFocusIndex = index;
            CancelLiveFocusDwell();
            if (channel == _currentChannel) SetLiveFocusVisible(false);
            else PlayChannel(channel);
        };
        return btn;
    }

    private static (string Title, string Time) ParseLiveFocusProgramme(ChannelItem channel)
    {
        string now = channel.EpgNow ?? "";
        var match = Regex.Match(now, @"^正在播\s+(.+?)\s+(\d{2}:\d{2}-\d{2}:\d{2})$");
        if (match.Success) return (match.Groups[1].Value, match.Groups[2].Value);
        return (now.Replace("正在播 ", "").Trim(), "");
    }

    private ChannelItem? LiveFocusChannel
        => _liveFocusIndex >= 0 && _liveFocusIndex < _visibleChannels.Count
            ? _visibleChannels[_liveFocusIndex] : _currentChannel;

    private void UpdateLiveFocusInfo()
    {
        try
        {
            var channel = LiveFocusChannel;
            if (channel == null) return;
            var (title, time) = ParseLiveFocusProgramme(channel);
            if (_liveFocusChannelText != null) _liveFocusChannelText.Text = channel.Name;
            if (_liveFocusTitleText != null)
                _liveFocusTitleText.Text = string.IsNullOrWhiteSpace(title) ? channel.Name : title;
            if (_liveFocusMetaText != null)
            {
                string routes = channel.Routes.Count > 1 ? $" · {channel.Routes.Count} 条线路" : "";
                _liveFocusMetaText.Text = string.IsNullOrWhiteSpace(time)
                    ? $"{channel.Group}{routes}" : $"{time}{routes}";
            }
            if (_liveFocusEpgProgress != null)
            {
                _liveFocusEpgProgress.Value = Math.Clamp(channel.EpgProgress, 0, 1);
                _liveFocusEpgProgress.Visibility = channel.EpgProgress > 0
                    ? Visibility.Visible : Visibility.Collapsed;
            }
            if (_liveFocusNextText != null) _liveFocusNextText.Text = channel.EpgNext ?? "";
            if (_liveFocusClockText != null) _liveFocusClockText.Text = DateTime.Now.ToString("HH:mm");
        }
        catch { }
    }

    private void UpdateLiveFocusDockLabels()
    {
        try
        {
            if (_liveFocusRouteText != null)
                _liveFocusRouteText.Text = _currentChannel != null && _currentChannel.Routes.Count > 1
                    ? $"线路 {_currentRouteIndex + 1}/{_currentChannel.Routes.Count}" : "线路";
            if (_liveFocusFavoriteText != null)
                _liveFocusFavoriteText.Text = IsFavoriteTitle(_currentChannel?.Name) ? "已喜欢" : "喜欢";
            if (_liveFocusMuteText != null)
                _liveFocusMuteText.Text = _vlcPlayer != null && _vlcPlayer.Mute ? "取消静音" : "静音";
            if (_liveFocusFullscreenText != null)
                _liveFocusFullscreenText.Text = _isFullscreen ? "退出全屏" : "全屏";
        }
        catch { }
    }

    private void RefreshLiveFocusVisuals()
    {
        try
        {
            for (int i = 0; i < _liveFocusCardBorders.Count; i++)
            {
                bool focused = _liveFocusZone == 0 && i == _liveFocusIndex;
                bool current = i < _visibleChannels.Count && _visibleChannels[i] == _currentChannel;
                var border = _liveFocusCardBorders[i];
                border.BorderBrush = focused
                    ? LiveFocusBrush(255, 0x34, 0xE0, 0x7A)
                    : current ? LiveFocusBrush(0x99, 0x38, 0xE1, 0xFF)
                    : LiveFocusBrush(0, 0, 0, 0);
                border.BorderThickness = new Thickness(focused ? 2.5 : current ? 1 : 0);
                border.Background = LiveFocusGlassBrush();
                border.Opacity = focused || current ? 1 : 0.82;
                if (border.RenderTransform is ScaleTransform scale)
                {
                    scale.ScaleX = focused ? 1.07 : 1;
                    scale.ScaleY = focused ? 1.07 : 1;
                }
                if (i < _liveFocusCardProgress.Count && _liveFocusCardProgress[i] != null
                    && _liveFocusDwellChannel == null)
                    _liveFocusCardProgress[i]!.Value = current ? 1 : 0;
            }
            var cats = (ChannelCategoryListView?.ItemsSource as IEnumerable<ChannelCategoryItem>)?.ToList();
            for (int i = 0; i < _liveFocusCategoryButtons.Count; i++)
            {
                bool selected = cats != null && i < cats.Count && cats[i].Name == _selectedChannelCategory;
                bool focused = _liveFocusZone == 1 && i == _liveFocusCategoryIndex;
                var btn = _liveFocusCategoryButtons[i];
                btn.Background = selected
                    ? (Brush)MakeAuroraBrush() : (Brush)LiveFocusGlassBrush();
                btn.BorderBrush = focused
                    ? LiveFocusBrush(255, 0x34, 0xE0, 0x7A) : LiveFocusBrush(0x40, 0xFF, 0xFF, 0xFF);
                btn.BorderThickness = new Thickness(focused ? 2.5 : 1);
            }
            for (int i = 0; i < _liveFocusDrawerCategoryButtons.Count; i++)
            {
                bool selected = cats != null && i < cats.Count && cats[i].Name == _selectedChannelCategory;
                var btn = _liveFocusDrawerCategoryButtons[i];
                // Inside the glass drawer: translucent chip, not glass-on-glass.
                btn.Background = selected
                    ? (Brush)MakeAuroraBrush() : LiveFocusBrush(0x59, 0xFF, 0xFF, 0xFF);
                btn.BorderBrush = LiveFocusBrush(0, 0, 0, 0);
                btn.BorderThickness = new Thickness(0);
            }
            for (int i = 0; i < _liveFocusDrawerRowBorders.Count; i++)
            {
                bool focused = _liveFocusZone == 3 && i == _liveFocusDrawerIndex;
                bool current = i < _visibleChannels.Count && _visibleChannels[i] == _currentChannel;
                var border = _liveFocusDrawerRowBorders[i];
                border.Background = focused
                    ? LiveFocusBrush(0x59, 0x2B, 0xD9, 0xA7)
                    : current ? LiveFocusBrush(0x33, 0x38, 0xE1, 0xFF)
                    : LiveFocusBrush(0, 0, 0, 0);
                border.BorderBrush = focused
                    ? LiveFocusBrush(255, 0x34, 0xE0, 0x7A) : LiveFocusBrush(0, 0, 0, 0);
            }
            for (int i = 0; i < _liveFocusDockButtons.Count; i++)
            {
                bool focused = _liveFocusZone == 2 && i == _liveFocusDockIndex;
                _liveFocusDockButtons[i].BorderBrush = focused
                    ? LiveFocusBrush(255, 0x34, 0xE0, 0x7A) : LiveFocusBrush(0x40, 0xFF, 0xFF, 0xFF);
                _liveFocusDockButtons[i].BorderThickness = new Thickness(focused ? 2.5 : 1);
            }
        }
        catch { }
    }

    private void ScrollLiveFocusCardIntoView(bool animate = true)
    {
        try
        {
            if (_liveFocusCardsScroll == null || _liveFocusCardsPanel == null) return;
            double viewport = _liveFocusCardsScroll.ActualWidth;
            if (viewport <= 0) return;
            const double pitch = 232; // 218 card + 14 spacing
            double target = 40 + _liveFocusIndex * pitch + 109 - viewport / 2;
            double max = Math.Max(0, _liveFocusCardsPanel.ActualWidth - viewport);
            _liveFocusCardsScroll.ChangeView(Math.Clamp(target, 0, max), null, null, !animate);
        }
        catch { }
    }

    private void ShowLiveFocusStatus(string text, bool sticky = false)
    {
        try
        {
            if (_liveFocusStatusPill == null || _liveFocusStatusText == null) return;
            _liveFocusStatusText.Text = SanitizeUiText(text);
            _liveFocusStatusPill.Visibility = string.IsNullOrWhiteSpace(text)
                ? Visibility.Collapsed : Visibility.Visible;
            _liveFocusStatusTimer?.Stop();
            if (!sticky && !string.IsNullOrWhiteSpace(text))
            {
                _liveFocusStatusTimer ??= new DispatcherTimer { Interval = TimeSpan.FromSeconds(3) };
                _liveFocusStatusTimer.Tick -= OnLiveFocusStatusTimerTick;
                _liveFocusStatusTimer.Tick += OnLiveFocusStatusTimerTick;
                _liveFocusStatusTimer.Start();
            }
        }
        catch { }
    }

    private void OnLiveFocusStatusTimerTick(object? sender, object e)
    {
        _liveFocusStatusTimer?.Stop();
        if (_liveFocusStatusPill != null) _liveFocusStatusPill.Visibility = Visibility.Collapsed;
    }

    // ---------- enter / exit / visibility ----------

    private void EnterLiveFocusMode(ChannelItem? channel)
    {
        if (_isVodPlayback || channel == null || channel.QualityBadge == "VOD") return;
        if (_visibleChannels.Count == 0) return;
        bool wasActive = _liveFocusActive;
        _liveFocusActive = true;
        _liveFocusDrawerOpen = false; // v71: left list hidden by default
        int idx = _visibleChannels.IndexOf(channel);
        if (idx >= 0) _liveFocusIndex = idx;
        EnsureLiveFocusOverlay();
        if (_liveFocusOverlay == null)
        {
            // Overlay could not be created: stay in the classic layout rather
            // than hiding the channel list with nothing to replace it.
            _liveFocusActive = false;
            return;
        }
        ApplyLiveFocusLayout();
        RebuildLiveFocusOverlay();
        SetLiveFocusVisible(true, animate: wasActive);
        SyncLiveFocusOverlayBounds();
        UpdateVideoVisibility();
        ScheduleVideoBoundsSync();
    }

    private void ApplyLiveFocusLayout()
    {
        try
        {
            if (RootLayoutGrid != null && RootLayoutGrid.RowDefinitions.Count > 0)
                RootLayoutGrid.RowDefinitions[0].Height = new GridLength(0);
            if (TopNavBorder != null) TopNavBorder.Visibility = Visibility.Collapsed;
            if (HomeWorkspaceGrid != null)
            {
                HomeWorkspaceGrid.Margin = new Thickness(0);
                HomeWorkspaceGrid.ColumnSpacing = 0;
                if (HomeWorkspaceGrid.ColumnDefinitions.Count > 0)
                    HomeWorkspaceGrid.ColumnDefinitions[0].Width = new GridLength(0);
            }
            if (LeftChannelBorder != null) LeftChannelBorder.Visibility = Visibility.Collapsed;
            if (VodTitleBar != null) VodTitleBar.Visibility = Visibility.Collapsed;
            if (CinemaTrackStrip != null) CinemaTrackStrip.Visibility = Visibility.Collapsed;
            if (CinemaCapsuleOptionsBar != null) CinemaCapsuleOptionsBar.Visibility = Visibility.Collapsed;
            if (TrackSelectorPopup != null) TrackSelectorPopup.Visibility = Visibility.Collapsed;
            _activeCapsuleCategory = "";
        }
        catch { }
        UpdateVideoHostMargins();
    }

    private void ExitLiveFocusMode(bool restoreClassic)
    {
        if (!_liveFocusActive)
        {
            if (_liveFocusOverlayHwnd != IntPtr.Zero) ShowWindow(_liveFocusOverlayHwnd, 0);
            return;
        }
        _liveFocusActive = false;
        _liveFocusVisible = false;
        _liveFocusPointerInside = false;
        CancelLiveFocusDwell();
        if (_liveFocusOverlayHwnd != IntPtr.Zero) ShowWindow(_liveFocusOverlayHwnd, 0);
        if (!restoreClassic) return;
        try
        {
            _immersiveActive = false;
            _keyboardFocusPinned = false;
            _chromeVisible = true;
            _vodControlsVisible = true;
            bool showTop = !_isFullscreen;
            if (RootLayoutGrid != null && RootLayoutGrid.RowDefinitions.Count > 0)
                RootLayoutGrid.RowDefinitions[0].Height = new GridLength(showTop ? 72 : 0);
            if (TopNavBorder != null)
                TopNavBorder.Visibility = showTop ? Visibility.Visible : Visibility.Collapsed;
            if (HomeWorkspaceGrid != null)
            {
                HomeWorkspaceGrid.Margin = showTop ? new Thickness(14, 6, 14, 8) : new Thickness(0);
                HomeWorkspaceGrid.ColumnSpacing = showTop ? 12 : 0;
                if (HomeWorkspaceGrid.ColumnDefinitions.Count > 0)
                    HomeWorkspaceGrid.ColumnDefinitions[0].Width = new GridLength(showTop ? 308 : 0);
            }
            if (LeftChannelBorder != null)
                LeftChannelBorder.Visibility = showTop ? Visibility.Visible : Visibility.Collapsed;
            if (CinemaTrackStrip != null) CinemaTrackStrip.Visibility = Visibility.Visible;
            RefreshPlaybackDockButtons();
            SetImmersiveCursorVisible(true);
            if (_currentChannel != null) SyncChannelListSelection(_currentChannel);
        }
        catch { }
        UpdateVideoHostMargins();
        UpdateVideoVisibility();
        ScheduleVideoBoundsSync();
    }

    private void SetLiveFocusVisible(bool visible, bool animate = true)
    {
        if (!visible) _liveFocusDrawerOpen = false; // v71
        _liveFocusVisible = visible;
        _chromeVisible = visible;
        _vodControlsVisible = visible;
        if (visible) _immersiveIdleTicks = 0;
        ApplyLiveFocusLayout();
        SetImmersiveCursorVisible(visible);
        try
        {
            if (_liveFocusRoot == null) return;
            _liveFocusRoot.IsHitTestVisible = visible;
            _liveFocusFadeStoryboard?.Stop();
            if (!animate)
            {
                _liveFocusRoot.Opacity = visible ? 1 : 0;
            }
            else
            {
                var fade = new DoubleAnimation
                {
                    To = visible ? 1 : 0,
                    Duration = new Duration(TimeSpan.FromMilliseconds(visible ? 220 : 450)),
                    EasingFunction = new CubicEase { EasingMode = visible ? EasingMode.EaseOut : EasingMode.EaseIn },
                };
                Storyboard.SetTarget(fade, _liveFocusRoot);
                Storyboard.SetTargetProperty(fade, "Opacity");
                _liveFocusFadeStoryboard = new Storyboard();
                _liveFocusFadeStoryboard.Children.Add(fade);
                _liveFocusFadeStoryboard.Begin();
            }
            if (visible)
            {
                SyncLiveFocusOverlayBounds();
                RefreshLiveFocusVisuals();
                UpdateLiveFocusInfo();
                UpdateLiveFocusDockLabels();
            }
        }
        catch { }
        UpdateVideoHostMargins();
        ScheduleVideoBoundsSync();
    }

    // ---------- focus movement + dwell-to-switch ----------

    private void MoveLiveFocusTo(int index, bool dwell)
    {
        if (_visibleChannels.Count == 0) return;
        _liveFocusIndex = Math.Clamp(index, 0, _visibleChannels.Count - 1);
        _immersiveIdleTicks = 0;
        _keyboardFocusPinned = true;
        RefreshLiveFocusVisuals();
        UpdateLiveFocusInfo();
        ScrollLiveFocusCardIntoView();
        var channel = LiveFocusChannel;
        if (dwell && channel != null && channel != _currentChannel)
            ScheduleLiveFocusDwell(channel);
        else
            CancelLiveFocusDwell();
    }

    private void ScheduleLiveFocusDwell(ChannelItem channel)
    {
        CancelLiveFocusDwell();
        _liveFocusDwellChannel = channel;
        _liveFocusDwellElapsedMs = 0;
        _liveFocusDwellTimer ??= new DispatcherTimer { Interval = TimeSpan.FromMilliseconds(50) };
        _liveFocusDwellTimer.Tick -= OnLiveFocusDwellTick;
        _liveFocusDwellTimer.Tick += OnLiveFocusDwellTick;
        _liveFocusDwellTimer.Start();
    }

    private void CancelLiveFocusDwell()
    {
        _liveFocusDwellTimer?.Stop();
        _liveFocusDwellChannel = null;
        _liveFocusDwellElapsedMs = 0;
    }

    private void OnLiveFocusDwellTick(object? sender, object e)
    {
        var channel = _liveFocusDwellChannel;
        if (!_liveFocusActive || !_liveFocusVisible || channel == null
            || channel != LiveFocusChannel || channel == _currentChannel)
        {
            CancelLiveFocusDwell();
            RefreshLiveFocusVisuals();
            return;
        }
        _liveFocusDwellElapsedMs += 50;
        if (_liveFocusIndex < _liveFocusCardProgress.Count
            && _liveFocusCardProgress[_liveFocusIndex] != null)
            _liveFocusCardProgress[_liveFocusIndex]!.Value =
                Math.Clamp(_liveFocusDwellElapsedMs / 600.0, 0, 1);
        if (_liveFocusDwellElapsedMs >= 600)
        {
            CancelLiveFocusDwell();
            PlayChannel(channel);
        }
    }

    private void SelectLiveFocusCategory(int index, bool fromDrawer = false)
    {
        var cats = (ChannelCategoryListView?.ItemsSource as IEnumerable<ChannelCategoryItem>)?.ToList();
        if (cats == null || index < 0 || index >= cats.Count) return;
        _liveFocusCategoryIndex = index;
        _selectedChannelCategory = cats[index].Name;
        if (ChannelCategoryListView != null)
            ChannelCategoryListView.SelectedItem = cats[index];
        RefreshChannelList(ChannelSearchBox?.Text ?? ""); // rebuilds overlay via hook
        int currentIdx = _currentChannel == null ? -1 : _visibleChannels.IndexOf(_currentChannel);
        if (fromDrawer)
        {
            // v71: filtering from the drawer keeps it open for picking
            _liveFocusDrawerIndex = Math.Clamp(currentIdx >= 0 ? currentIdx : 0, 0, Math.Max(0, _visibleChannels.Count - 1));
            SetLiveFocusDrawer(true);
            return;
        }
        _liveFocusZone = 0;
        MoveLiveFocusTo(currentIdx >= 0 ? currentIdx : 0, dwell: currentIdx < 0);
    }

    private void ActivateLiveFocusDock(int index)
    {
        _immersiveIdleTicks = 0;
        switch (index)
        {
            case 0: ShowLiveFocusRouteFlyout(); break;
            case 1:
                OnCapFavoriteClicked(this, new RoutedEventArgs());
                UpdateLiveFocusDockLabels();
                break;
            case 2:
                OnCapMuteClicked(this, new RoutedEventArgs());
                UpdateLiveFocusDockLabels();
                break;
            case 3:
                OnCapFullscreenClicked(this, new RoutedEventArgs());
                DispatcherQueue.TryEnqueue(() =>
                {
                    SyncLiveFocusOverlayBounds();
                    UpdateLiveFocusDockLabels();
                });
                break;
        }
    }

    private void ShowLiveFocusRouteFlyout()
    {
        if (_currentChannel == null || _currentChannel.Routes.Count == 0)
        {
            ShowLiveFocusStatus("当前无频道线路可切换");
            return;
        }
        if (_liveFocusDockButtons.Count == 0) return;
        var flyout = new MenuFlyout();
        for (int i = 0; i < _currentChannel.Routes.Count; i++)
        {
            int route = i;
            string quality = _currentChannel.Routes[i].Quality;
            var item = new MenuFlyoutItem
            {
                Text = (route == _currentRouteIndex ? "✓ " : "")
                       + (string.IsNullOrWhiteSpace(quality) ? $"线路 {route + 1}" : $"线路 {route + 1} · {quality}"),
            };
            item.Click += (_, _) =>
            {
                if (_currentChannel != null)
                {
                    PlayChannel(_currentChannel, route, resetTriedRoutes: true);
                    ShowLiveFocusStatus($"已切换线路 {route + 1}/{_currentChannel.Routes.Count}");
                }
            };
            flyout.Items.Add(item);
        }
        flyout.ShowAt(_liveFocusDockButtons[0]);
    }

    private bool HandleLiveFocusKey(Microsoft.UI.Xaml.Input.KeyRoutedEventArgs ke)
    {
        if (!_liveFocusActive || _isVodPlayback) return false;
        if (SettingsOverlayPanel?.Visibility == Visibility.Visible
            || SearchOverlayPanel?.Visibility == Visibility.Visible
            || MediaBrowserGrid?.Visibility == Visibility.Visible) return false;
        if (ke.OriginalSource is TextBox || ke.OriginalSource is PasswordBox) return false;

        if (!_liveFocusVisible)
        {
            if (ke.Key == WinVirtualKey.Escape) return false; // GoBack exits focus mode
            SetLiveFocusVisible(true);
            // v71: remote OK summons the hidden left drawer
            if (ke.Key == WinVirtualKey.Enter || ke.Key == WinVirtualKey.GamepadA)
                SetLiveFocusDrawer(true);
            _keyboardFocusPinned = true;
            ke.Handled = true;
            return true;
        }

        _immersiveIdleTicks = 0;
        switch (ke.Key)
        {
            case WinVirtualKey.Tab:
                if (_liveFocusDrawerOpen) { SetLiveFocusDrawer(false); ke.Handled = true; return true; }
                _liveFocusZone = _liveFocusZone == 1 ? 0 : 1; // v70: cards <-> categories
                _keyboardFocusPinned = true;
                RefreshLiveFocusVisuals();
                ke.Handled = true;
                return true;
            case WinVirtualKey.Left:
            case WinVirtualKey.GamepadDPadLeft:
                MoveLiveFocusZone(-1);
                ke.Handled = true;
                return true;
            case WinVirtualKey.Right:
            case WinVirtualKey.GamepadDPadRight:
                MoveLiveFocusZone(1);
                ke.Handled = true;
                return true;
            case WinVirtualKey.Home:
                if (_liveFocusZone == 0) MoveLiveFocusTo(0, dwell: true);
                ke.Handled = true;
                return true;
            case WinVirtualKey.End:
                if (_liveFocusZone == 0) MoveLiveFocusTo(_visibleChannels.Count - 1, dwell: true);
                ke.Handled = true;
                return true;
            case WinVirtualKey.PageUp:
                if (_liveFocusZone == 0) MoveLiveFocusTo(_liveFocusIndex - 5, dwell: true);
                ke.Handled = true;
                return true;
            case WinVirtualKey.PageDown:
                if (_liveFocusZone == 0) MoveLiveFocusTo(_liveFocusIndex + 5, dwell: true);
                ke.Handled = true;
                return true;
            case WinVirtualKey.Up:
            case WinVirtualKey.GamepadDPadUp:
                if (_liveFocusZone == 3)
                {
                    _liveFocusDrawerIndex = Math.Clamp(_liveFocusDrawerIndex - 1, 0, Math.Max(0, _visibleChannels.Count - 1));
                    RefreshLiveFocusVisuals();
                    ScrollLiveFocusDrawerIntoView();
                    ke.Handled = true;
                    return true;
                }
                return false; // channel up shortcut
            case WinVirtualKey.Down:
            case WinVirtualKey.GamepadDPadDown:
                if (_liveFocusZone == 3)
                {
                    _liveFocusDrawerIndex = Math.Clamp(_liveFocusDrawerIndex + 1, 0, Math.Max(0, _visibleChannels.Count - 1));
                    RefreshLiveFocusVisuals();
                    ScrollLiveFocusDrawerIntoView();
                    ke.Handled = true;
                    return true;
                }
                return false; // channel down shortcut
            case WinVirtualKey.Enter:
            case WinVirtualKey.GamepadA:
                // v71: OK on the playing channel summons the left drawer;
                // OK inside the drawer plays the highlighted channel.
                if (_liveFocusZone == 3)
                {
                    var picked = _liveFocusDrawerIndex >= 0 && _liveFocusDrawerIndex < _visibleChannels.Count
                        ? _visibleChannels[_liveFocusDrawerIndex] : null;
                    SetLiveFocusDrawer(false);
                    if (picked != null && picked != _currentChannel) PlayChannel(picked);
                }
                else if (_liveFocusZone == 0 && LiveFocusChannel == _currentChannel)
                    SetLiveFocusDrawer(true);
                else
                    ActivateLiveFocusZone();
                ke.Handled = true;
                return true;
        }
        return false;
    }

    private void MoveLiveFocusZone(int delta)
    {
        _keyboardFocusPinned = true;
        switch (_liveFocusZone)
        {
            case 3:
                // v71: Left/Right inside the drawer switches category
                SelectLiveFocusCategory(
                    Math.Clamp(_liveFocusCategoryIndex + delta, 0, Math.Max(0, _liveFocusCategoryButtons.Count - 1)),
                    fromDrawer: true);
                break;
            case 1:
                _liveFocusCategoryIndex = Math.Clamp(
                    _liveFocusCategoryIndex + delta, 0,
                    Math.Max(0, _liveFocusCategoryButtons.Count - 1));
                RefreshLiveFocusVisuals();
                break;
            case 2:
                _liveFocusDockIndex = Math.Clamp(
                    _liveFocusDockIndex + delta, 0,
                    Math.Max(0, _liveFocusDockButtons.Count - 1));
                RefreshLiveFocusVisuals();
                break;
            default:
                MoveLiveFocusTo(_liveFocusIndex + delta, dwell: true);
                break;
        }
    }

    private void ActivateLiveFocusZone()
    {
        switch (_liveFocusZone)
        {
            case 1:
                SelectLiveFocusCategory(_liveFocusCategoryIndex);
                break;
            case 2:
                ActivateLiveFocusDock(_liveFocusDockIndex);
                break;
            default:
                var channel = LiveFocusChannel;
                if (channel == null) return;
                CancelLiveFocusDwell();
                if (channel == _currentChannel) SetLiveFocusVisible(false);
                else PlayChannel(channel);
                break;
        }
    }
}

using WinVirtualKey = global::Windows.System.VirtualKey;
using System;
using System.Globalization;
using System.CodeDom.Compiler;
using System.Collections.Generic;
using System.Collections.ObjectModel;
using System.ComponentModel;
using System.Diagnostics;
using System.IO.Compression;
using System.IO;
using System.Linq;
using System.Net;
using System.Net.Http;
using System.Net.Http.Headers;
using System.Net.Sockets;
using System.Runtime.CompilerServices;
using System.Runtime.InteropServices;
using System.Security.Cryptography;
using System.Threading;
using System.Text;
using System.Text.Json;
using System.Text.RegularExpressions;
using System.Threading.Tasks;
using System.Xml.Linq;
using LibVLCSharp.Shared;
using Microsoft.UI.Dispatching;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Controls.Primitives;
using Microsoft.UI.Xaml.Markup;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Media.Animation;
using Microsoft.UI.Xaml.Media.Imaging;
using QRCoder;
using WinRT;
using WinRT.BuluskyTV_WindowsVtableClasses;
using WinRT.Interop;
using Windows.ApplicationModel.DataTransfer;
using Windows.Foundation;
using Windows.Storage;
using Windows.Storage.Pickers;
using Windows.Storage.Streams;
using Windows.UI;
using Windows.UI.ViewManagement;

namespace BuluskyTV.Windows;

[WinRTRuntimeClassName("Microsoft.UI.Xaml.Markup.IComponentConnector")]
public sealed class ChannelCategoryItem { public string Name { get; set; } = ""; public int Count { get; set; } }
public sealed partial class MainWindow : Window
{
	public sealed class MountCredential
	{
		public string Type { get; set; } = "WebDAV";

		public string Url { get; set; } = string.Empty;

		public string Username { get; set; } = string.Empty;

		public string Password { get; set; } = string.Empty;

		// 网盘 RefreshToken/AccessToken/Cookie；内存明文，落盘 DPAPI 加密（见 SaveSettingsToDisk）
		public string Token { get; set; } = string.Empty;

		// 根目录路径（通用连接器/百度）或 WebDAV 子路径
		public string RootPath { get; set; } = string.Empty;

		// 非敏感标识：driveId / Emby userId / 已探测协议
		public string Extra { get; set; } = string.Empty;

		// v16 本地档案绑定：挂载成功自动绑定到本地 Bulusky 档案
		public bool VerifyCert { get; set; } = true; // v20 绿联自签证书开关，默认校验
		public string ProfileId { get; set; } = string.Empty;
		public string AccountName { get; set; } = string.Empty; // 网盘账号名（显示时脱敏）
		public string AvatarUrl { get; set; } = string.Empty;   // 网盘头像（无则首字母）
	}

	// v16 本地 Bulusky 档案：无后端、无云端注册。任一网盘/媒体服务器挂载成功
	// 自动创建/绑定，昵称取账号名脱敏，头像取网盘头像或首字母，多网盘合并同一档案。
	public sealed class LocalProfile
	{
		public string Id { get; set; } = string.Empty;
		public string DisplayName { get; set; } = string.Empty; // 已脱敏
		public string AvatarUrl { get; set; } = string.Empty;
		public string AvatarInitial { get; set; } = "B";
		public List<string> Sources { get; set; } = new List<string>();      // 已绑定来源类型标记
		public List<string> AccountKeys { get; set; } = new List<string>();  // 账号指纹哈希，不存明文账号
		public long CreatedAtUnix { get; set; }
		public long LastLoginAtUnix { get; set; }
	}

	public sealed class RouteItem
	{
		public string Url { get; set; } = string.Empty;

		public string Quality { get; set; } = string.Empty;

		// v73: per-route HTTP identity from the subscription itself
		// (#EXTVLCOPT / #KODIPROP / URL pipe headers / JSON fields).
		// LibVLC can really send User-Agent and Referer; dropping them
		// made anti-hotlink sources return 403/black screen.
		public string UserAgent { get; set; } = string.Empty;
		public string Referrer { get; set; } = string.Empty;
	}

	// v53: INotifyPropertyChanged so EPG/logo updates refresh live rows in place
	public sealed class ChannelItem : INotifyPropertyChanged
	{
		public event PropertyChangedEventHandler? PropertyChanged;
		private void Raise(string name) => PropertyChanged?.Invoke(this, new PropertyChangedEventArgs(name));

		public string CanonicalKey { get; set; } = string.Empty;

		private string _name = string.Empty;
		public string Name
		{
			get => _name;
			set { if (_name != value) { _name = value; Raise(nameof(Name)); Raise(nameof(LogoInitial)); } }
		}

		public string Group { get; set; } = "默认";

		public string QualityBadge { get; set; } = string.Empty;

		public List<RouteItem> Routes { get; set; } = new List<RouteItem>();

		public bool IsPrivacy { get; set; }

		// v20 EPG 匹配：订阅 tvg-id / tvg-name；v53 增加 tvg-logo 台标
		public string TvgId { get; set; } = string.Empty;

		public string TvgName { get; set; } = string.Empty;

		private string _logoUrl = string.Empty;
		public string LogoUrl
		{
			get => _logoUrl;
			set { if (_logoUrl != value) { _logoUrl = value; Raise(nameof(LogoUrl)); Raise(nameof(LogoVisibility)); Raise(nameof(LogoInitialVisibility)); } }
		}
		public Visibility LogoVisibility => string.IsNullOrWhiteSpace(_logoUrl) ? Visibility.Collapsed : Visibility.Visible;
		public Visibility LogoInitialVisibility => string.IsNullOrWhiteSpace(_logoUrl) ? Visibility.Visible : Visibility.Collapsed;
		public string LogoInitial => string.IsNullOrWhiteSpace(_name) ? "B" : _name.Trim().Substring(0, 1).ToUpperInvariant();

		private string _epgNow = string.Empty;
		public string EpgNow
		{
			get => _epgNow;
			set { if (_epgNow != value) { _epgNow = value; Raise(nameof(EpgNow)); Raise(nameof(EpgNowVisibility)); } }
		}
		public Visibility EpgNowVisibility => string.IsNullOrWhiteSpace(_epgNow) ? Visibility.Collapsed : Visibility.Visible;

		private string _epgNext = string.Empty;
		public string EpgNext
		{
			get => _epgNext;
			set { if (_epgNext != value) { _epgNext = value; Raise(nameof(EpgNext)); Raise(nameof(EpgNextVisibility)); } }
		}
		public Visibility EpgNextVisibility => string.IsNullOrWhiteSpace(_epgNext) ? Visibility.Collapsed : Visibility.Visible;

		private double _epgProgress;
		public double EpgProgress
		{
			get => _epgProgress;
			set { if (Math.Abs(_epgProgress - value) > 0.0001) { _epgProgress = value; Raise(nameof(EpgProgress)); Raise(nameof(EpgProgressVisibility)); } }
		}
		public Visibility EpgProgressVisibility => _epgProgress > 0 ? Visibility.Visible : Visibility.Collapsed;

		public string RoutesDisplay => Routes.Count > 1 ? $"{Routes.Count} 线路" : string.Empty;
	}

	public sealed class AppSettings
	{
                public string? PrivacyPinHash { get; set; }
		public int AppearanceModeIndex { get; set; } = 0; // 0液态玻璃 1正常 2跟随系统
		public int GlassStrengthPercent { get; set; } = 55;
		public List<string> SubscriptionSources { get; set; } = new List<string>();
		public bool SubscriptionAutoUpdate { get; set; } = true; // v82 follow publisher
		public int SubscriptionUpdateIntervalHours { get; set; } = 6; // v82
		public string SubscriptionLastRefreshUtc { get; set; } = string.Empty; // v82

		public string UpdateApiUrl { get; set; } = string.Empty;

		public bool HardwareDecode { get; set; } = true;

		public int DecodeModeIndex { get; set; } = 2; // v75: 0 soft, 1 hardware, 2 smart (default)
		public bool SmartDecodeMigrated { get; set; } = false; // v75 one-time migration from old hardware default
		public List<string> SoftwareDecodeChannels { get; set; } = new List<string>(); // v75 smart decode memory

		public int RenderBackendIndex { get; set; } = 0;

		public int HdrModeIndex { get; set; } = 0;

		public int DvPolicyIndex { get; set; } = 0;

		public double HdrNits { get; set; } = 1000.0;

		public double BufferSeconds { get; set; } = 10.0;

		public bool LowLatency { get; set; } = false;

		public bool ImmersiveMode { get; set; } = true;

		public bool DolbyEnabled { get; set; } = false;

		public int AudioPassthroughIndex { get; set; } = 0;

		public double PlaybackRate { get; set; } = 1.0;

		public bool AutoSkipIntro { get; set; } = true;

		public bool AutoNextEpisode { get; set; } = true;

		// v54 Netflix-style hover preview (home cards + live channels), default on; old settings.json without it defaults true
		public bool HoverPreviewEnabled { get; set; } = true;

		public List<string> MountedSources { get; set; } = new List<string>();

		public Dictionary<string, MountCredential> MountCredentials { get; set; } = new Dictionary<string, MountCredential>();

		public List<string> WatchHistory { get; set; } = new List<string>();

		// v49 favorites （喜欢的节目）: channel names / library titles, newest first
		public List<string> FavoriteTitles { get; set; } = new List<string>();

		// v51 customizable shortcuts: action id -> combo like "Ctrl+K" (empty = default)
		public Dictionary<string, string> ShortcutBindings { get; set; } = new Dictionary<string, string>();

		public List<string> SearchHistory { get; set; } = new List<string>();

		public List<LocalProfile> Profiles { get; set; } = new List<LocalProfile>();
		// v18 AI 接口（OpenAI 兼容）：Key 内存明文，落盘 DPAPI 加密，见 SaveSettingsToDisk
		public bool AiEnabled { get; set; } = false;
		public int AiProviderIndex { get; set; } = 1;
		public string AiBaseUrl { get; set; } = string.Empty;
		public string AiApiKey { get; set; } = string.Empty;
		public string AiModel { get; set; } = string.Empty;
		public string ActiveProfileId { get; set; } = string.Empty;
		// v20 EPG 节目单地址（手填；空则用订阅 x-tvg-url 自动发现）
		public string EpgUrl { get; set; } = string.Empty;
		// v20 智能分类整理持久化：标记 + 频道名->分组覆盖表
		public bool ChannelOrganized { get; set; } = false;
		public Dictionary<string, string> ChannelGroupOverrides { get; set; } = new Dictionary<string, string>();
		// v21 登录设备管理（本地无云端）：本机设备ID持久化、设备名单、主设备、移除墓碑
		public string LocalDeviceId { get; set; } = string.Empty;
		public List<DeviceRecord> Devices { get; set; } = new List<DeviceRecord>();
		public string MainDeviceId { get; set; } = string.Empty;
		public List<DeviceTombstone> RemovedDevices { get; set; } = new List<DeviceTombstone>();
		// v45: persist session switches
		public bool MergeChannels { get; set; } = true;
		public bool AutoFailover { get; set; } = true;
		public bool AutoPruneDeadRoutes { get; set; } = true; // v83 dead-route auto-prune
		public Dictionary<string, int> RouteFailCounts { get; set; } = new Dictionary<string, int>(); // v83 url-hash -> consecutive failures
		public Dictionary<string, string> PrunedRoutes { get; set; } = new Dictionary<string, string>(); // v83 url-hash -> expiry utc
		public bool AutoHideTopBar { get; set; } = false;
		public bool AutoHideLeftBar { get; set; } = false;
		public string AspectMode { get; set; } = "自适应";
	}

	public sealed class MediaEntry
	{
		public string Name { get; set; } = string.Empty;

		public string FullPath { get; set; } = string.Empty;

		public bool IsDirectory { get; set; }

		// 云盘文件直链提示（如 115 pickcode），播放前换直链
		public string RemoteHint { get; set; } = string.Empty;

		public string Icon => IsDirectory ? "\ud83d\udcc1" : "\ud83c\udfac";

		// v41: directory rows use aurora line icons, not yellow emoji folders
		public Visibility DirIconVisibility => IsDirectory ? Visibility.Visible : Visibility.Collapsed;
		public Visibility FileIconVisibility => IsDirectory ? Visibility.Collapsed : Visibility.Visible;
	}

	private readonly ObservableCollection<ChannelItem> _allChannels = new ObservableCollection<ChannelItem>();

	private readonly ObservableCollection<ChannelItem> _visibleChannels = new ObservableCollection<ChannelItem>();
	private string _selectedChannelCategory = "全部";
	private bool _refreshingCategories = false;

	private readonly ObservableCollection<string> _subscriptionSources = new ObservableCollection<string>();

	private readonly ObservableCollection<string> _mountedSources = new ObservableCollection<string>();

	private readonly Dictionary<string, MountCredential> _mountCreds = new Dictionary<string, MountCredential>();

	private string? _editingMountKey;

	private readonly Queue<string> _vlcLogTail = new Queue<string>();

	private readonly HttpClient _http = new HttpClient
	{
		Timeout = TimeSpan.FromSeconds(15.0)
	};

	private readonly string _dataDir = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "BuluskyTV");

        private bool _p01PrivacySessionUnlocked = false;






	private int _currentRouteIndex;

	private bool _failoverCancelled;

	private int _versionTapCount;








	private bool _qrListening;

	private readonly ObservableCollection<MediaEntry> _browserEntries = new ObservableCollection<MediaEntry>();


	private string _currentBrowsePath = string.Empty;
	// v27: 点播播放布局状态（与直播布局分离，返回影视库原位置）
	private bool _isVodPlayback;
	private bool _vodControlsVisible = true;
	private bool _updatingVodSeek;
	private double _savedLibraryScrollOffset;
	private DispatcherTimer? _vodUiTimer;
	private int _vodIdleTicks;
	private int _lastCursorX = -1;
	private int _lastCursorY = -1;
	// v28: 沉浸式播放（直播+点播）：播放后视频铺满、控件全隐藏，
	// 鼠标移动/触摸点按/方向键/任意键显现，3.5 秒无操作再隐藏。
	private bool _immersiveActive;
	private bool _chromeVisible = true;
	private int _immersiveIdleTicks;
	private bool _keyboardFocusPinned;
	private bool _lastLeftButtonDown;
	private DateTime _lastVideoClickAt = DateTime.MinValue;
	// v44: 真全屏状态（SetFullscreen 唯一入口维护，AppWindow.Changed 外部退出时同步）
	private bool _isFullscreen;
	private bool _cursorHiddenByImmersive;
	[DllImport("user32.dll")] private static extern int ShowCursor(bool bShow);
	[DllImport("user32.dll")] private static extern bool GetCursorPos(out VodCursorPoint lpPoint);
	[DllImport("user32.dll")] private static extern short GetAsyncKeyState(int vKey);
	private struct VodCursorPoint { public int X; public int Y; }

	private readonly Stack<string> _browseHistory = new Stack<string>();
	private AppSettings _settings = new AppSettings();
	private LibVLC? _libVlc;
	private MediaPlayer? _vlcPlayer;
	private ChannelItem? _currentChannel;
	private nint _mainWindowHwnd;
	private nint _videoHwnd;
	private DateTime _versionTapWindowStart;
	private MountCredential? _activeMount;
	// v25: 影视库扫描状态机（未挂载/扫描中/完成/失败/取消），顶部计数与首页共用同一口径
	private CancellationTokenSource? _libraryScanCts;
	private int _libraryScanGeneration;
	private bool _libraryScanning;
	private int _scanDirsDone;
	private int _scanVideosFound;
	private string _libraryScanSummary = "";
	private string _browseStatusText = "";
	private DateTime _lastScanUiRefresh = DateTime.MinValue;
	private readonly object _catalogMergeLock = new object();
	private TcpListener? _qrListener;
	private TcpListener? _syncListener;
	private CancellationTokenSource? _syncCts;
	private string? _syncPairCode;
	private DateTimeOffset _syncExpiresAt;
	private bool _syncConsumed;
	private readonly object _syncLock = new object();
	private DispatcherTimer? _autoHideTopTimer;
	private DispatcherTimer? _autoHideLeftTimer;
	private double _currentSpeedRate = 1.0;
	private int _playGeneration;
	private bool _videoReady; // v53: native HWND stays hidden until first Playing, so the XAML loading panel is not covered (airspace)
	private bool _failoverInFlight;
	// v73: a dead route often neither plays nor raises EncounteredError;
	// it just hangs in Opening/Buffering. The watchdog turns that hang
	// into a real failover instead of an endless black screen.
	private DispatcherTimer? _playWatchdogTimer;
	private int _playWatchdogGeneration;
	private DateTime _playAttemptStartedAt = DateTime.MinValue;
	private DateTime _playBufferingSince = DateTime.MinValue;
	private readonly Dictionary<string, string> _lastGoodRouteByChannel = new(StringComparer.OrdinalIgnoreCase);
	private readonly HashSet<int> _triedRouteIndexes = new(); // v73: failover wraps and tries every route once
	private readonly HashSet<string> _softwareDecodeTried = new(); // v74: channel|route already retried with software decode
	private bool _currentAttemptSoftwareDecode; // v74
	private bool _syncingChannelSelection;
	private DispatcherTimer? _channelPreviewTimer;
	private ChannelItem? _pendingPreviewChannel;
	private DispatcherTimer? _cinemaToastTimer;
	private BuluskyTV.Windows.Services.MediaCatalogItem? _detailCatalogItem;
	private bool _searchOpenedFromLibrary;
	private BuluskyTV.Windows.Services.MediaCatalogItem? _featuredCatalogItem;
	// v31 Hero 轮播：featured 列表（上限 5）+ 索引 + 6 秒自动推进计时
	private List<BuluskyTV.Windows.Services.MediaCatalogItem> _heroFeaturedItems = new();
	private int _heroFeaturedIndex;
	private DispatcherTimer? _heroCarouselTimer;
	private string _lastHeroAnimatedKey = "";
	private string? _p01PrivacyPinHash;
	private bool _chromeControllersInitialized;
	private bool _keyHandlerInitialized;
	private bool _settingsLoadFailed;
	// v30 防配置丢失：加载期间禁止任何保存（加载时给开关/下拉赋值会触发事件，
	// 事件处理函数若在此刻保存，内存挂载/订阅集合尚未填充，会把磁盘配置写空）
	private bool _loadingSettings;
	// v43: auto-save debounce; rebuild flag for decode/buffer/passthrough items
	private DispatcherTimer? _autoSaveTimer;
	private DispatcherTimer? _autoSaveToastTimer;
	private bool _autoSaveNeedsRebuild;
	private bool _autoSaveInProgress; // suppress AI text-field sync during auto-save
	private bool _resettingSettings; // reset: save defaults, do not read old UI values back
	private bool _syncingDolbySwitch; // programmatic Dolby sync must not schedule a second rebuild
	private bool _pendingSaveAfterLoad; // v30 加载中产生的待落盘变更（如设备补登记），加载完再保存
	// v30 区分「用户主动删掉最后一个挂载/订阅」与「内存意外为空」：
	// 只有主动删除路径置位，保存保护才允许把空状态写盘
	private bool _userDeletedLastMount;
	private bool _userRemovedLastSubscription;



















































































	private string SettingsPath => Path.Combine(_dataDir, "settings.json");

	[DllImport("user32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
	private static extern nint CreateWindowEx(int exStyle, string className, string windowName, int style, int x, int y, int width, int height, nint hWndParent, nint hMenu, nint hInstance, nint lpParam);

	[DllImport("user32.dll", SetLastError = true)]
	private static extern bool MoveWindow(nint hWnd, int x, int y, int width, int height, bool repaint);

	[DllImport("user32.dll", SetLastError = true)]
	private static extern bool ShowWindow(nint hWnd, int nCmdShow);

	[DllImport("user32.dll", SetLastError = true)]
	private static extern bool DestroyWindow(nint hWnd);

	[DllImport("user32.dll")]
	private static extern int GetSystemMetrics(int nIndex);

	public MainWindow()
	{
		InitializeComponent();
		// v78: extracted 3D logo as window/taskbar icon too
		try
		{
			string iconPath = Path.Combine(AppContext.BaseDirectory, "Assets", "app.ico");
			if (File.Exists(iconPath)) AppWindow.SetIcon(iconPath);
		}
		catch { }
		PlaySplashAnimationDeferred(); // v20 icon + whole letters, after first frame
		((Window)this).ExtendsContentIntoTitleBar = true;
		((ItemsControl)ChannelListView).ItemsSource = _visibleChannels;
		((ItemsControl)SubscriptionsListView).ItemsSource = _subscriptionSources;
		((ItemsControl)MountedSourcesListView).ItemsSource = _mountedSources;
		_mainWindowHwnd = WindowNative.GetWindowHandle((object)this);
		((Window)this).Closed += OnWindowClosed;
		LoadSettingsFromDisk();
		WireAutoSaveSettings(); // v43: after load, so load-time assignments never auto-save
		LoadCatalogCacheFromDisk(); // v35: cached catalog on wall immediately, background check later
		RefreshMountedListHeader(); // v20 已挂载分区计数
		RefreshMountTypeIconSelection("WebDAV"); // v20 默认选中图标
		KickPosterDownloadsForCachedCatalog(); // v58: fill missing posters with mount credentials
            _p01PrivacyPinHash = _settings.PrivacyPinHash;
		_glassOpacityPercent = Math.Clamp(_settings.GlassStrengthPercent, 25, 100);
		UpdateDisplayCapabilities();
		RebuildVlc();
		InitWindowAndChromeControllers();
		ApplyAppearanceMode();
		if (_subscriptionSources.Count > 0)
		{
			ReloadAllSubscriptionsAsync();
		}
		StartSubscriptionAutoUpdateTimer(); // v82 follow publisher while running
	}

	private void LoadSettingsFromDisk()
	{
		_loadingSettings = true;
		try { LoadSettingsFromDiskCore(); }
		finally { _loadingSettings = false; }
		// v30 加载全部完成、集合已填充后，再落盘加载期产生的变更
		if (_pendingSaveAfterLoad) { _pendingSaveAfterLoad = false; SaveSettingsToDisk(); }
	}

	private void LoadSettingsFromDiskCore()
	{
		_settingsLoadFailed = false;
		try
		{
			Directory.CreateDirectory(_dataDir);
			var opts = new JsonSerializerOptions { PropertyNameCaseInsensitive = true };
			bool loaded = false;
			if (File.Exists(SettingsPath))
			{
				try { _settings = JsonSerializer.Deserialize<AppSettings>(File.ReadAllText(SettingsPath), opts) ?? throw new InvalidDataException("empty settings"); loaded = true; }
				catch
				{
					// 主配置损坏：先留证，再尝试最近备份，绝不直接重置覆盖
					try { File.Copy(SettingsPath, SettingsPath + ".corrupt-" + DateTime.Now.ToString("yyyyMMddHHmmss"), true); } catch { }
					foreach (string bak in Directory.GetFiles(_dataDir, "settings.json.bak-*").OrderByDescending(f => f))
					{
						try { _settings = JsonSerializer.Deserialize<AppSettings>(File.ReadAllText(bak), opts) ?? throw new InvalidDataException(); loaded = true; break; } catch { }
					}
					if (!loaded) { _settingsLoadFailed = true; _settings = new AppSettings(); }
				}
			}
		}
		catch { _settingsLoadFailed = File.Exists(SettingsPath); if (!_settingsLoadFailed) _settings = new AppSettings(); }
		// v30 空集合自愈：旧配置/损坏配置可能把集合写成 null，按空集合处理不崩溃
		_settings.SubscriptionSources ??= new List<string>();
		_settings.MountedSources ??= new List<string>();
		_settings.MountCredentials ??= new Dictionary<string, MountCredential>();
		_settings.WatchHistory ??= new List<string>();
		_settings.FavoriteTitles ??= new List<string>();
		_settings.ShortcutBindings ??= new Dictionary<string, string>();
		_settings.SearchHistory ??= new List<string>();
		string path = Path.Combine(_dataDir, "sub_url.txt");
		if (_settings.SubscriptionSources.Count == 0 && File.Exists(path))
		{
			string text = File.ReadAllText(path).Trim();
			if (!string.IsNullOrWhiteSpace(text))
			{
				_settings.SubscriptionSources.Add(text);
			}
		}
		// v75: smart decode is real now. Old default was hardware (1) with a
		// disabled fake "AI decode" option; migrate that default once to
		// smart (2). An explicit soft choice (0) is kept.
		_settings.SoftwareDecodeChannels ??= new List<string>();
		if (!_settings.SmartDecodeMigrated)
		{
			if (_settings.DecodeModeIndex == 1) _settings.DecodeModeIndex = 2;
			_settings.SmartDecodeMigrated = true;
			_pendingSaveAfterLoad = true;
		}
		HardwareDecodeSwitch.IsOn = _settings.HardwareDecode;
		DecodeModeRadios.SelectedIndex = Math.Clamp(_settings.DecodeModeIndex, 0, 2);
		((Selector)RenderBackendCombo).SelectedIndex = Math.Clamp(_settings.RenderBackendIndex, 0, 1);
		((Selector)HdrModeCombo).SelectedIndex = Math.Clamp(_settings.HdrModeIndex, 0, 1);
		((Selector)DvPolicyCombo).SelectedIndex = Math.Clamp(_settings.DvPolicyIndex, 0, 2);
		((RangeBase)HdrNitsSlider).Value = Math.Clamp(_settings.HdrNits, 200.0, 2000.0);
		((RangeBase)BufferSecondsSlider).Value = Math.Clamp(_settings.BufferSeconds, 2.0, 30.0);
		LowLatencySwitch.IsOn = _settings.LowLatency;
		ImmersiveModeSwitch.IsOn = _settings.ImmersiveMode;
		DolbyEnableSwitch.IsOn = _settings.DolbyEnabled;
		TopDolbyQuickToggle.IsChecked = _settings.DolbyEnabled;
		if (AppearanceModeCombo != null) ((Selector)AppearanceModeCombo).SelectedIndex = Math.Clamp(_settings.AppearanceModeIndex, 0, 2);
		((Selector)AudioPassthroughCombo).SelectedIndex = Math.Clamp(_settings.AudioPassthroughIndex, 0, 2);
		AutoSkipIntroSwitch.IsOn = _settings.AutoSkipIntro;
		AutoNextEpisodeSwitch.IsOn = _settings.AutoNextEpisode;
		if (HoverPreviewSwitch != null) HoverPreviewSwitch.IsOn = _settings.HoverPreviewEnabled;
		MergeChannelsSwitch.IsOn = _settings.MergeChannels;
			SubAutoUpdateSwitch.IsOn = _settings.SubscriptionAutoUpdate;
			SubUpdateIntervalCombo.SelectedIndex = _settings.SubscriptionUpdateIntervalHours switch { 1 => 0, 3 => 1, 12 => 3, 24 => 4, _ => 2 };
			UpdateSubLastUpdateText();
		AutoFailoverSwitch.IsOn = _settings.AutoFailover;
			AutoPruneSwitch.IsOn = _settings.AutoPruneDeadRoutes;
			UpdatePrunedRoutesText();
		_autoHideTopBar = _settings.AutoHideTopBar;
		_autoHideLeftBar = _settings.AutoHideLeftBar;
		if (AutoHideTopBarSwitch != null) AutoHideTopBarSwitch.IsOn = _autoHideTopBar;
		if (AutoHideLeftBarSwitch != null) AutoHideLeftBarSwitch.IsOn = _autoHideLeftBar;
		_currentSpeedRate = _settings.PlaybackRate > 0 ? _settings.PlaybackRate : 1.0;
		if (PlaybackRateCombo != null) { string[] rates = { "0.5", "0.75", "1.0", "1.25", "1.5", "2.0", "3.0" }; int ri = Array.IndexOf(rates, _currentSpeedRate.ToString("0.##")); ((Selector)PlaybackRateCombo).SelectedIndex = ri >= 0 ? ri : 2; }
		if (!string.IsNullOrWhiteSpace(_settings.AspectMode)) { _currentAspectMode = _settings.AspectMode; if (CapAspectText != null) CapAspectText.Text = _currentAspectMode == "自适应" ? "画面模式" : _currentAspectMode; }
		_subscriptionSources.Clear();
		foreach (string subscriptionSource in _settings.SubscriptionSources)
		{
			_subscriptionSources.Add(subscriptionSource);
		}
		_mountedSources.Clear();
		foreach (string mountedSource in _settings.MountedSources)
		{
			_mountedSources.Add(mountedSource);
		}
		_mountCreds.Clear();
		if (_settings.MountCredentials != null)
		{
			foreach (KeyValuePair<string, MountCredential> mountCredential in _settings.MountCredentials)
			{
				var cred = mountCredential.Value;
				cred.Password = BuluskyTV.Windows.Services.SecretProtector.Unprotect(cred.Password);
				cred.Token = BuluskyTV.Windows.Services.SecretProtector.Unprotect(cred.Token);
				_mountCreds[mountCredential.Key] = cred;
			}
		}
		// v30 加载自愈：挂载列表被写空但凭据还在时，从凭据重建列表，不用重新挂载；
		// 反之有列表无凭据时明确提示，不假装正常
		bool rebuiltMountLabels = false;
		foreach (string credKey in _mountCreds.Keys)
		{
			if (!_mountedSources.Contains(credKey)) { _mountedSources.Add(credKey); rebuiltMountLabels = true; }
		}
		int orphanMountLabels = _mountedSources.Count(label => !_mountCreds.ContainsKey(label));
		if (_mountedSources.Count > 0) _userDeletedLastMount = false;
		if (_subscriptionSources.Count > 0) _userRemovedLastSubscription = false;
		if (MountStatusText != null)
		{
			if (rebuiltMountLabels)
				MountStatusText.Text = $"已从本机保存的凭据恢复 {_mountedSources.Count} 个挂载记录（挂载列表曾被写空，凭据还在，无需重新挂载）";
			else if (orphanMountLabels > 0)
				MountStatusText.Text = $"有 {orphanMountLabels} 个挂载记录缺少凭据（配置可能已损坏），请点该挂载的「编辑」重新填写账号密码/Token，或删除后重新挂载";
			else if (_mountedSources.Count == 0)
				MountStatusText.Text = "暂无已挂载影视库，如配置曾丢失请重新挂载";
		}
		_settings.Profiles ??= new List<LocalProfile>();
		// v16 迁移：旧版已有挂载自动建档绑定，不用重新登录
		bool migrateProfiles = _settings.Profiles.Count == 0;
		foreach (var kv in _mountCreds) BindMountToProfile(kv.Value, activate: migrateProfiles);
		if (string.IsNullOrEmpty(_settings.ActiveProfileId) && _settings.Profiles.Count > 0)
			_settings.ActiveProfileId = _settings.Profiles.OrderByDescending(p => p.LastLoginAtUnix).First().Id;
		_settings.AiApiKey = BuluskyTV.Windows.Services.SecretProtector.Unprotect(_settings.AiApiKey);
		LoadAiSettingsToUi();
		if (EpgUrlBox != null) EpgUrlBox.Text = _settings.EpgUrl ?? "";
		if (EpgUrlBoxInline != null) EpgUrlBoxInline.Text = _settings.EpgUrl ?? ""; // v63
		_settings.ChannelGroupOverrides ??= new Dictionary<string, string>();
		RefreshOrganizeStatus();
		bool deviceRegistryChanged = EnsureLocalDeviceRegistered(); // v21 旧版已有档案补登记本机
		RefreshProfileUi();
		if (deviceRegistryChanged) _pendingSaveAfterLoad = true; // v30 不在加载中直接保存
		RefreshHistoryCounts();
            if (!_keyHandlerInitialized && this.Content is UIElement rootEl) { _keyHandlerInitialized = true; rootEl.XYFocusKeyboardNavigation = Microsoft.UI.Xaml.Input.XYFocusKeyboardNavigationMode.Enabled; ApplyRemoteFocusVisuals(rootEl); rootEl.AddHandler(UIElement.KeyDownEvent, new Microsoft.UI.Xaml.Input.KeyEventHandler((_, ke) => { if (HandleShortcutCapture(ke)) return; if (SettingsOverlayPanel?.Visibility == Visibility.Visible) RegisterSettingsUnlockKeyPress(ke.Key); HandleFullscreenKey(ke); if (HandleLiveFocusKey(ke)) return; OnImmersiveKeyDown(ke); HandleRemoteBackKey(ke); HandleShortcutKeys(ke); }), true); }
            
                
	}

	// v30 保存保护用：只读磁盘现有配置做对照，读不到/损坏返回 null（不据此拦截正常保存）
	private AppSettings? TryReadDiskSettingsForGuard()
	{
		try
		{
			if (!File.Exists(SettingsPath)) return null;
			return JsonSerializer.Deserialize<AppSettings>(File.ReadAllText(SettingsPath),
				new JsonSerializerOptions { PropertyNameCaseInsensitive = true });
		}
		catch { return null; }
	}

	private bool SaveSettingsToDisk()
	{
		if (_loadingSettings) return false; // v30 加载期间禁止保存：集合尚未填充，保存必写空挂载/订阅
		if (_settingsLoadFailed) return false; // 加载失败时禁止保存覆盖原配置
		// v30 硬保护：内存挂载/订阅意外为空、但磁盘配置仍有时，禁止用空状态覆盖——
		// 把磁盘记录合并回内存再保存（选合并而非中止：本次其他设置照常保存，
		// 且界面与磁盘恢复一致；中止保存会让无关设置也存不进去）。
		// 用户主动删掉最后一个挂载/订阅时有标记置位，不会被误拦。
		foreach (string credKey in _mountCreds.Keys)
		{
			if (!_mountedSources.Contains(credKey)) _mountedSources.Add(credKey);
		}
		AppSettings? diskGuard = TryReadDiskSettingsForGuard();
		if (diskGuard != null)
		{
			bool restoredMounts = false;
			if (!_userDeletedLastMount && _mountedSources.Count == 0 && _mountCreds.Count == 0
			    && ((diskGuard.MountedSources?.Count ?? 0) > 0 || (diskGuard.MountCredentials?.Count ?? 0) > 0))
			{
				foreach (string label in diskGuard.MountedSources ?? new List<string>())
				{
					if (!string.IsNullOrWhiteSpace(label) && !_mountedSources.Contains(label)) _mountedSources.Add(label);
				}
				foreach (KeyValuePair<string, MountCredential> kv in diskGuard.MountCredentials ?? new Dictionary<string, MountCredential>())
				{
					if (kv.Value == null) continue;
					kv.Value.Password = BuluskyTV.Windows.Services.SecretProtector.Unprotect(kv.Value.Password);
					kv.Value.Token = BuluskyTV.Windows.Services.SecretProtector.Unprotect(kv.Value.Token);
					_mountCreds[kv.Key] = kv.Value;
					if (!_mountedSources.Contains(kv.Key)) _mountedSources.Add(kv.Key);
				}
				restoredMounts = _mountedSources.Count > 0;
			}
			else if (_mountedSources.Count > 0 && (diskGuard.MountCredentials?.Count ?? 0) > 0)
			{
				// 列表还在但凭据丢了：从磁盘补回缺失凭据（主动删除会同时删列表，不走这里）
				foreach (string label in _mountedSources)
				{
					if (!_mountCreds.ContainsKey(label)
					    && diskGuard.MountCredentials!.TryGetValue(label, out MountCredential? diskCred) && diskCred != null)
					{
						diskCred.Password = BuluskyTV.Windows.Services.SecretProtector.Unprotect(diskCred.Password);
						diskCred.Token = BuluskyTV.Windows.Services.SecretProtector.Unprotect(diskCred.Token);
						_mountCreds[label] = diskCred;
						restoredMounts = true;
					}
				}
			}
			if (restoredMounts && MountStatusText != null)
				MountStatusText.Text = "检测到内存挂载为空但本机配置仍有挂载记录，已自动恢复，未覆盖删除。";
			if (!_userRemovedLastSubscription && _subscriptionSources.Count == 0
			    && (diskGuard.SubscriptionSources?.Count ?? 0) > 0)
			{
				foreach (string sub in diskGuard.SubscriptionSources!)
				{
					if (!string.IsNullOrWhiteSpace(sub) && !_subscriptionSources.Contains(sub)) _subscriptionSources.Add(sub);
				}
			}
		}
		_settings.SubscriptionSources = _subscriptionSources.ToList();
		if (!_resettingSettings) // v43: reset writes defaults, never reads old UI values back
		{
		_settings.DecodeModeIndex = DecodeModeRadios.SelectedIndex;
		_settings.HardwareDecode = DecodeModeRadios.SelectedIndex != 0;
		HardwareDecodeSwitch.IsOn = _settings.HardwareDecode;
		_settings.RenderBackendIndex = ((Selector)RenderBackendCombo).SelectedIndex;
		_settings.HdrModeIndex = ((Selector)HdrModeCombo).SelectedIndex;
		_settings.DvPolicyIndex = ((Selector)DvPolicyCombo).SelectedIndex;
		_settings.HdrNits = ((RangeBase)HdrNitsSlider).Value;
		_settings.BufferSeconds = ((RangeBase)BufferSecondsSlider).Value;
		_settings.LowLatency = LowLatencySwitch.IsOn;
		_settings.ImmersiveMode = ImmersiveModeSwitch.IsOn;
		_settings.DolbyEnabled = DolbyEnableSwitch.IsOn;
		_settings.AudioPassthroughIndex = ((Selector)AudioPassthroughCombo).SelectedIndex;
		_settings.AutoSkipIntro = AutoSkipIntroSwitch.IsOn;
		_settings.AutoNextEpisode = AutoNextEpisodeSwitch.IsOn;
		_settings.HoverPreviewEnabled = HoverPreviewSwitch == null || HoverPreviewSwitch.IsOn;
		_settings.MergeChannels = MergeChannelsSwitch.IsOn;
			_settings.SubscriptionAutoUpdate = SubAutoUpdateSwitch.IsOn;
			_settings.SubscriptionUpdateIntervalHours = SubUpdateIntervalCombo.SelectedIndex switch { 0 => 1, 1 => 3, 3 => 12, 4 => 24, _ => 6 };
		_settings.AutoFailover = AutoFailoverSwitch.IsOn;
			_settings.AutoPruneDeadRoutes = AutoPruneSwitch.IsOn;
		_settings.AutoHideTopBar = AutoHideTopBarSwitch != null && AutoHideTopBarSwitch.IsOn;
		_settings.AutoHideLeftBar = AutoHideLeftBarSwitch != null && AutoHideLeftBarSwitch.IsOn;
		_settings.AppearanceModeIndex = AppearanceModeCombo != null ? Math.Clamp(((Selector)AppearanceModeCombo).SelectedIndex, 0, 2) : _settings.AppearanceModeIndex;
		_settings.GlassStrengthPercent = _glassOpacityPercent;
		SyncAiSettingsFromUi();
		}
		_settings.MountedSources = _mountedSources.ToList();
		_settings.MountCredentials = new Dictionary<string, MountCredential>(_mountCreds);
		// 落盘快照：密码与 Token/Cookie 用 DPAPI（当前 Windows 用户）加密，内存中保持明文供使用
		AppSettings snapshot;
		try
		{
			snapshot = JsonSerializer.Deserialize<AppSettings>(JsonSerializer.Serialize(_settings)) ?? _settings;
			snapshot.AiApiKey = BuluskyTV.Windows.Services.SecretProtector.Protect(_settings.AiApiKey);
			snapshot.MountCredentials = _mountCreds.ToDictionary(
				kv => kv.Key,
				kv => new MountCredential
				{
					Type = kv.Value.Type,
					Url = kv.Value.Url,
					Username = kv.Value.Username,
					Password = BuluskyTV.Windows.Services.SecretProtector.Protect(kv.Value.Password),
					Token = BuluskyTV.Windows.Services.SecretProtector.Protect(kv.Value.Token),
					RootPath = kv.Value.RootPath,
					VerifyCert = kv.Value.VerifyCert,
					Extra = kv.Value.Extra,
					ProfileId = kv.Value.ProfileId,
					AccountName = kv.Value.AccountName,
					AvatarUrl = kv.Value.AvatarUrl
				});
		}
		catch
		{
			return false; // 加密失败绝不明文落盘
		}
		Directory.CreateDirectory(_dataDir);
		try
		{
			if (File.Exists(SettingsPath))
			{
				File.Copy(SettingsPath, SettingsPath + ".bak-" + DateTime.Now.ToString("yyyyMMddHHmmssfff"), true);
				foreach (string old in Directory.GetFiles(_dataDir, "settings.json.bak-*").OrderByDescending(f => f).Skip(10)) { try { File.Delete(old); } catch { } } // v30 备份保留 3->10 份
			}
			string tmp = SettingsPath + ".tmp";
			File.WriteAllText(tmp, JsonSerializer.Serialize(snapshot, new JsonSerializerOptions { WriteIndented = true }));
			if (File.Exists(SettingsPath)) File.Replace(tmp, SettingsPath, null); else File.Move(tmp, SettingsPath);
		}
		catch { return false; }
		return true;
	}

	private void RefreshHistoryCounts()
	{
		int visibleHistory = _p01PrivacySessionUnlocked ? _settings.WatchHistory.Count : _settings.WatchHistory.Count(n => !_allChannels.Any(c => c.Name == n && IsChannelProtected(c)));
		WatchHistoryCountText.Text = $"当前记录：{visibleHistory} 条";
		SearchHistoryCountText.Text = $"当前记录：{_settings.SearchHistory.Count} 条";
	}

	private void UpdateDisplayCapabilities()
	{
		int systemMetrics = GetSystemMetrics(0);
		int systemMetrics2 = GetSystemMetrics(1);
		Grid videoHostGrid = VideoHostGrid;
		double? num;
		if (videoHostGrid == null)
		{
			num = null;
		}
		else
		{
			XamlRoot xamlRoot = ((UIElement)videoHostGrid).XamlRoot;
			num = ((xamlRoot != null) ? new double?(xamlRoot.RasterizationScale) : ((double?)null));
		}
		double value = num ?? 1.0;
		DisplayNameText.Text = "主显示器";
		DisplayResText.Text = $"逻辑 {systemMetrics} × {systemMetrics2}";
		DisplayHdrText.Text = "LibVLC 3.x 未暴露直通";
		DisplayNitsText.Text = "未读取";
		DisplayDepthText.Text = $"{value:0.##}x DPI";
		DisplayCheckBadgeText.Text = "● 已读取桌面参数";
		LastDetectTimeText.Text = $"检测于 {DateTime.Now:HH:mm:ss}";
	}

	private void RebuildVlc()
	{
		DisposeHoverPreviewPlayer(); // v54: preview player shares this LibVLC instance
		//IL_01b2: Unknown result type (might be due to invalid IL or missing references)
		//IL_01bc: Expected Obj, but got Unknown
		//IL_01db: Unknown result type (might be due to invalid IL or missing references)
		//IL_01e0: Unknown result type (might be due to invalid IL or missing references)
		//IL_01ed: Unknown result type (might be due to invalid IL or missing references)
		//IL_01fb: Expected Obj, but got Unknown
		try
		{
			MediaPlayer? vlcPlayer = _vlcPlayer;
			if (vlcPlayer != null)
			{
				vlcPlayer.Stop();
			}
			MediaPlayer? vlcPlayer2 = _vlcPlayer;
			if (vlcPlayer2 != null)
			{
				((Internal)vlcPlayer2).Dispose();
			}
			LibVLC? libVlc = _libVlc;
			if (libVlc != null)
			{
				((Internal)libVlc).Dispose();
			}
			_libVlc = null;
			_vlcPlayer = null;
			LibVLCSharp.Shared.Core.Initialize((string)null);
			if (_mainWindowHwnd == IntPtr.Zero)
			{
				_mainWindowHwnd = WindowNative.GetWindowHandle((object)this);
			}
			// v26: 每次重建销毁旧视频 HWND，避免旧 VLC vout 子窗口残留导致条纹/尺寸错位；
			// 样式 WS_CHILD|WS_VISIBLE|WS_CLIPSIBLINGS|WS_CLIPCHILDREN=0x56000000
			if (_videoHwnd != IntPtr.Zero) { DestroyWindow(_videoHwnd); _videoHwnd = IntPtr.Zero; }
			_videoHwnd = CreateWindowEx(0, "STATIC", "", 1442840576, 0, 0, 100, 100, _mainWindowHwnd, IntPtr.Zero, IntPtr.Zero, IntPtr.Zero);
			SyncVideoBounds();
			List<string> list = new List<string>();
			bool flag = _settings.DecodeModeIndex == 0 || !_settings.HardwareDecode;
			list.Add(flag ? "--avcodec-hw=none" : "--avcodec-hw=d3d11va");
			int value = (_settings.LowLatency ? 1000 : ((int)(_settings.BufferSeconds * 1000.0)));
			list.Add($"--network-caching={value}");
			list.Add($"--live-caching={value}");
			if (_settings.DolbyEnabled && _settings.AudioPassthroughIndex == 1)
			{
				list.Add("--spdif");
			}
			_libVlc = new LibVLC(list.ToArray());
			_libVlc.Log += (object? _, LogEventArgs e) =>
			{
				//IL_001b: Unknown result type (might be due to invalid IL or missing references)
				//IL_0020: Unknown result type (might be due to invalid IL or missing references)
				//IL_0021: Unknown result type (might be due to invalid IL or missing references)
				//IL_0023: Invalid comparison between Unknown and I4
				//IL_0025: Unknown result type (might be due to invalid IL or missing references)
				//IL_0027: Invalid comparison between Unknown and I4
				//IL_0077: Unknown result type (might be due to invalid IL or missing references)
				//IL_0104: Unknown result type (might be due to invalid IL or missing references)
				//IL_010a: Invalid comparison between Unknown and I4
				//IL_0120: Unknown result type (might be due to invalid IL or missing references)
				//IL_012a: Expected Obj, but got Unknown
				LogLevel level = e.Level;
				if ((int)level == 3 || (int)level == 4)
				{
					string item = $"[{DateTime.Now:HH:mm:ss}] {e.Level}: {e.Message}";
					lock (_vlcLogTail)
					{
						_vlcLogTail.Enqueue(item);
						if (_vlcLogTail.Count > 12)
						{
							_vlcLogTail.Dequeue();
						}
					}
					if ((int)e.Level == 4)
					{
						((Window)this).DispatcherQueue.TryEnqueue((DispatcherQueueHandler)(() =>
						{
							LastPlayerErrorText.Text = SanitizePlaybackErrorMessage(_currentChannel?.Name ?? "播放", e.Message);
						}));
					}
				}
			};
			_vlcPlayer = new MediaPlayer(_libVlc)
			{
				Hwnd = _videoHwnd,
				Volume = 80
			};
			_vlcPlayer.Playing += (object? _, EventArgs _) =>
			{
				//IL_000d: Unknown result type (might be due to invalid IL or missing references)
				//IL_0017: Expected Obj, but got Unknown
				((Window)this).DispatcherQueue.TryEnqueue((DispatcherQueueHandler)(() =>
				{
					_vlcPlayer.SetRate(_isVodPlayback ? (float)_settings.PlaybackRate : 1.0f); // v55: live always plays at 1x
					_videoReady = true; // v53
					_playBufferingSince = DateTime.MinValue; // v73
					if (_currentChannel != null && _currentChannel.QualityBadge != "VOD"
						&& _currentRouteIndex >= 0 && _currentRouteIndex < _currentChannel.Routes.Count)
						_lastGoodRouteByChannel[NormalizeChannelMergeKey(_currentChannel.Name)] =
							_currentChannel.Routes[_currentRouteIndex].Url; // v73: start from the route that worked next time
					bool wasLoading = HideLiveLoading();
					if (wasLoading && _currentChannel != null)
						ShowCinemaToast(string.IsNullOrWhiteSpace(_currentChannel.EpgNow) ? _currentChannel.Name : $"{_currentChannel.Name} · {_currentChannel.EpgNow}");
					HideFailoverBanner();
					EnterImmersivePlayback();
					UpdateVideoVisibility();
					ApplyAspectMode();
					SyncVideoBounds();
					ScheduleVideoBoundsSync();
					CheckLiveVideoTrackSoon(_playGeneration); // v74: Playing with no video track = black screen, retry/failover
				}));
			};
			_vlcPlayer.EncounteredError += (object? _, EventArgs _) =>
			{
				//IL_000d: Unknown result type (might be due to invalid IL or missing references)
				//IL_0017: Expected Obj, but got Unknown
				((Window)this).DispatcherQueue.TryEnqueue((DispatcherQueueHandler)(() =>
				{
					if (_currentChannel != null)
					{
						_videoReady = false; // v53: error -> loading panel back, HWND hidden
						StopPlayWatchdog(); // v73: failover below starts a fresh attempt
						ShowLiveLoading(_currentChannel);
						SetLiveLoadingStatus("播放中断，正在切换线路…");
						UpdateVideoVisibility();
					}
					TryFailoverNextRouteAsync();
				}));
			};
			// v53: loading status from real player events (no fake progress)
			_vlcPlayer.Opening += (object? _, EventArgs _) =>
			{
				((Window)this).DispatcherQueue.TryEnqueue((DispatcherQueueHandler)(() =>
				{
					if (!_videoReady) SetLiveLoadingStatus("正在打开直播流…");
				}));
			};
			_vlcPlayer.Buffering += (object? _, MediaPlayerBufferingEventArgs e) =>
			{
				float cache = e.Cache;
				((Window)this).DispatcherQueue.TryEnqueue((DispatcherQueueHandler)(() =>
				{
					if (cache < 100 && _playBufferingSince == DateTime.MinValue) _playBufferingSince = DateTime.UtcNow; // v73
					if (cache >= 100) _playBufferingSince = DateTime.MinValue;
					if (!_videoReady) SetLiveLoadingStatus($"正在缓冲 {cache:0}%");
				}));
			};
			string value2;
			if (_settings.DecodeModeIndex != 0)
			{
				value2 = ((_settings.DecodeModeIndex == 2) ? "智能解码(先硬解,无画面自动软解)" : "硬解 D3D11VA");
			}
			else
			{
				value2 = "软解";
			}
			string value3 = ((_settings.DolbyEnabled && _settings.AudioPassthroughIndex == 1) ? " | 直通(--spdif)" : "");
			DiagnosticStatusText.Text = $"LibVLC 已重建：{value2} | 缓冲 {value}ms{value3}";
		}
		catch (Exception ex)
		{
			DiagnosticStatusText.Text = "播放器初始化失败，请查看诊断";
		}
	}

	private void UpdateVideoVisibility()
	{
		//IL_001a: Unknown result type (might be due to invalid IL or missing references)
		//IL_0020: Invalid comparison between Unknown and I4
		//IL_0037: Unknown result type (might be due to invalid IL or missing references)
		//IL_003d: Invalid comparison between Unknown and I4
		if (_videoHwnd != IntPtr.Zero)
		{
			bool flag = (int)((UIElement)SettingsOverlayPanel).Visibility == 0;
                        bool flag2 = SplashOverlay != (Grid)null && (int)((UIElement)SplashOverlay).Visibility == 0;
                        bool flagLibrary = MediaBrowserGrid != null && MediaBrowserGrid.Visibility == Visibility.Visible;
                        bool flag3 = !flag && !flag2 && !flagLibrary && _currentChannel != null && _videoReady; // v53
			ShowWindow(_videoHwnd, flag3 ? 5 : 0);
			if (flag3)
			{
				SyncVideoBounds();
			}
		}
	}

	// v27: 视频区边距统一计算——顶部给点播标题条/故障横幅留位，底部给 dock 留位，
	// 原生 HWND 不遮 XAML 控件；点播控件自动隐藏时视频区扩满。
	private void UpdateVideoHostMargins()
	{
		if (VideoHostGrid == null) return;
		if (_liveFocusActive) { VideoHostGrid.Margin = new Thickness(0); if (LiveLoadingPanel != null) LiveLoadingPanel.Margin = new Thickness(0); SyncVideoBounds(); return; } // v56
		bool failover = FailoverBanner != null && FailoverBanner.Visibility == Visibility.Visible;
		bool capsuleOpen = CinemaCapsuleOptionsBar != null && CinemaCapsuleOptionsBar.Visibility == Visibility.Visible;
		// v28: 沉浸隐藏时视频扩满整个窗口内容区（故障横幅出现时仍留顶部条）
		if (_immersiveActive && !_chromeVisible)
			{
				// v32: 故障横幅改底部悬浮，沉浸隐藏时给底部留位免被原生视频窗遮住
			VideoHostGrid.Margin = new Thickness(0, 0, 0, failover ? 156 : 0);
			if (LiveLoadingPanel != null) LiveLoadingPanel.Margin = VideoHostGrid.Margin; // v53
			SyncVideoBounds();
			return;
		}
		// v42: 预留收紧——标题条 44+dock 约 110，旧值 top60/bottom150 把
		// 宿主区压成超宽比例，16:9 画面左右大黑边。扩展面板打开时右侧让位
		// 348，面板不压视频也不被原生 HWND 盖住（airspace）。
		double top = (_isVodPlayback && _vodControlsVisible ? 48 : 0);
		double bottom;
		if (_isVodPlayback && !_vodControlsVisible) bottom = 0;
		else if (capsuleOpen) bottom = _isVodPlayback ? 184 : 140;
		else bottom = _isVodPlayback ? 118 : 80;
		// v32: 故障横幅底部悬浮在 dock 上方，显示时视频区底部多留位不遮横幅
		if (failover) bottom = Math.Max(bottom, 156);
		double right = (TrackSelectorPopup != null && TrackSelectorPopup.Visibility == Visibility.Visible) ? 348 : 0;
		VideoHostGrid.Margin = new Thickness(0, top, right, bottom);
		if (LiveLoadingPanel != null) LiveLoadingPanel.Margin = VideoHostGrid.Margin; // v53
		SyncVideoBounds();
	}

	private DispatcherTimer? _failoverBannerTimer;
	// v32: 故障横幅统一显示入口——底部悬浮胶囊，显示后 10 秒自动隐藏，重复显示重置计时
	private void ShowFailoverBanner()
	{
		if (FailoverBanner == null) return;
		if (_liveFocusActive) { FailoverBanner.Visibility = Visibility.Collapsed; ShowLiveFocusStatus(FailoverStatusText?.Text ?? "正在切换线路…", sticky: true); }
		else FailoverBanner.Visibility = Visibility.Visible;
		UpdateVideoHostMargins();
		if (_failoverBannerTimer == null)
		{
			_failoverBannerTimer = new DispatcherTimer { Interval = TimeSpan.FromSeconds(10) };
			_failoverBannerTimer.Tick += (_, _) => HideFailoverBanner();
		}
		_failoverBannerTimer.Stop();
		_failoverBannerTimer.Start();
	}
	private void HideFailoverBanner()
	{
		_failoverBannerTimer?.Stop();
		if (FailoverBanner != null) FailoverBanner.Visibility = Visibility.Collapsed;
		if (_liveFocusActive) ShowLiveFocusStatus("");
		UpdateVideoHostMargins();
	}

	private void SyncVideoBounds()
	{
		//IL_0085: Unknown result type (might be due to invalid IL or missing references)
		//IL_008a: Unknown result type (might be due to invalid IL or missing references)
		//IL_008f: Unknown result type (might be due to invalid IL or missing references)
		if (_videoHwnd == IntPtr.Zero || ((UIElement)VideoHostGrid).XamlRoot == (XamlRoot)null || ((FrameworkElement)VideoHostGrid).ActualWidth <= 0.0 || ((FrameworkElement)VideoHostGrid).ActualHeight <= 0.0)
		{
			return;
		}
		try
		{
			double rasterizationScale = ((UIElement)VideoHostGrid).XamlRoot.RasterizationScale;
			Point val = ((UIElement)VideoHostGrid).TransformToVisual((UIElement)null).TransformPoint(new Point(0f, 0f));
			MoveWindow(_videoHwnd, (int)Math.Round(val.X * rasterizationScale), (int)Math.Round(val.Y * rasterizationScale), Math.Max(1, (int)Math.Round(((FrameworkElement)VideoHostGrid).ActualWidth * rasterizationScale)), Math.Max(1, (int)Math.Round(((FrameworkElement)VideoHostGrid).ActualHeight * rasterizationScale)), repaint: true);
		}
		catch
		{
		}
	}


	// v26: 播放开始后布局可能再变，延迟多次同步 HWND 尺寸，防止 vout 停留在旧尺寸
	private void ScheduleVideoBoundsSync()
	{
		foreach (int delay in new[] { 120, 350, 900 })
		{
			_ = Task.Delay(delay).ContinueWith(_ => ((Window)this).DispatcherQueue.TryEnqueue((DispatcherQueueHandler)(() => { SyncVideoBounds(); ApplyAspectMode(); })));
		}
	}

	// v26: 画面比例真生效。默认自适应=null/null 保持原始比例；填充=CropGeometry 裁切；拉伸=AspectRatio 设为宿主比例
	private void ApplyAspectMode()
	{
		if (_vlcPlayer == null) return;
		try
		{
			double w = ((FrameworkElement)VideoHostGrid).ActualWidth;
			double h = ((FrameworkElement)VideoHostGrid).ActualHeight;
			string hostRatio = (w > 0 && h > 0) ? $"{(int)Math.Round(w)}:{(int)Math.Round(h)}" : null;
			switch (_currentAspectMode)
			{
				case "16:9": _vlcPlayer.CropGeometry = null; _vlcPlayer.AspectRatio = "16:9"; break;
				case "4:3": _vlcPlayer.CropGeometry = null; _vlcPlayer.AspectRatio = "4:3"; break;
				case "填充": _vlcPlayer.AspectRatio = null; _vlcPlayer.CropGeometry = hostRatio; break;
				case "拉伸": _vlcPlayer.CropGeometry = null; _vlcPlayer.AspectRatio = hostRatio; break;
				default: _vlcPlayer.CropGeometry = null; _vlcPlayer.AspectRatio = null; break;
			}
		}
		catch { }
	}

	private void PlayChannel(ChannelItem channel, int routeIndex = -1, bool resetTriedRoutes = false, bool forceSoftwareDecode = false) // v73: -1 = last route that worked, else route 1; v74: software-decode retry
	{
		StopHoverPreview(); // v54
		if (channel.Routes.Count == 0) { ShowCinemaToast("该频道没有可用线路"); return; }
		int gen = ++_playGeneration;
		ClearSearchBoxForPlayback();
		// v27: 播直播频道时退出点播布局（点播条目 QualityBadge=VOD，由 PlayMediaEntry 先进点播布局）
		if (_isVodPlayback && channel.QualityBadge != "VOD") RestoreLiveLayout();
		bool targetProtected = IsChannelProtected(channel);
		if (!_p01PrivacySessionUnlocked && targetProtected) { ShowCinemaToast("受保护频道未解锁"); return; }
		// 从隐私频道切到普通频道：自动上锁重隐藏（先锁再播普通频道）
		if (_p01PrivacySessionUnlocked && _currentChannel != null && IsChannelProtected(_currentChannel) && !targetProtected)
		{
			LockProtectedSessionAuto(false);
		}
		if (_libVlc == (LibVLC)null || _vlcPlayer == null) RebuildVlc();
		if (_libVlc == (LibVLC)null || _vlcPlayer == null) { ShowCinemaToast("播放器初始化失败，请到诊断页查看"); return; }
		int resolvedRouteIndex = routeIndex;
		if (resolvedRouteIndex < 0)
		{
			resolvedRouteIndex = 0;
			if (channel.QualityBadge != "VOD"
				&& _lastGoodRouteByChannel.TryGetValue(NormalizeChannelMergeKey(channel.Name), out string? goodUrl))
			{
				int goodIndex = channel.Routes.FindIndex(r => string.Equals(r.Url, goodUrl, StringComparison.Ordinal));
				if (goodIndex >= 0) resolvedRouteIndex = goodIndex;
			}
		}
		resolvedRouteIndex = Math.Clamp(resolvedRouteIndex, 0, channel.Routes.Count - 1);
		RouteItem route = channel.Routes[resolvedRouteIndex];
		string preUrl = route.Url;
		if (!Uri.TryCreate(preUrl, UriKind.Absolute, out Uri preResult)) { ShowCinemaToast("该线路地址无效，请切换其他线路"); return; }
		if (routeIndex < 0 || resetTriedRoutes || _currentChannel != channel) { _triedRouteIndexes.Clear(); if (!forceSoftwareDecode) _softwareDecodeTried.Clear(); } // v74
		// v75 smart decode: channels remembered as software-only start soft.
		if (!forceSoftwareDecode && _settings.DecodeModeIndex == 2 && channel.QualityBadge != "VOD"
			&& (_settings.SoftwareDecodeChannels ?? new List<string>()).Contains(NormalizeChannelMergeKey(channel.Name)))
			forceSoftwareDecode = true;
		_currentAttemptSoftwareDecode = forceSoftwareDecode; // v74
		_triedRouteIndexes.Add(resolvedRouteIndex);
		_currentChannel = channel;
		_currentRouteIndex = resolvedRouteIndex;
		_failoverCancelled = false;
		_videoReady = false; // v53
		if (!targetProtected)
		{
			_settings.WatchHistory.Remove(channel.Name);
			_settings.WatchHistory.Insert(0, channel.Name);
			while (_settings.WatchHistory.Count > 100) _settings.WatchHistory.RemoveAt(_settings.WatchHistory.Count - 1);
			RefreshHistoryCounts();
			SaveSettingsToDisk(); // v49: history must survive restart for 我的
		}
		RefreshFavoriteButtons();
		if (channel.QualityBadge == "VOD") ExitLiveFocusMode(restoreClassic: false);
		else EnterLiveFocusMode(channel); // v56: fullscreen picture + floating cards
		ShowLiveLoading(channel); // v73: after overlay exists, so the status pill really shows
		// v58: strip userinfo from the media URI itself; credentials go via
		// :http-user/:http-pwd only, otherwise LibVLC still pops the Windows
		// credential dialog for WebDAV/OpenList mounts.
		Uri result = string.IsNullOrEmpty(preResult.UserInfo)
			? preResult
			: new UriBuilder(preResult) { UserName = "", Password = "" }.Uri;
		UpdateVideoVisibility();
		SyncVideoBounds();
		ApplyAspectMode();
		Media val = new Media(_libVlc, result, Array.Empty<string>());
		try
		{
			// v73: the subscription's own User-Agent/Referer win over our
			// default; anti-hotlink sources 403 without them.
			string userAgent = string.IsNullOrWhiteSpace(route.UserAgent)
				? "Mozilla/5.0 (Windows NT 10.0; Win64; x64) Bulusky" : route.UserAgent.Trim();
			val.AddOption(":http-user-agent=" + userAgent);
			if (!string.IsNullOrWhiteSpace(route.Referrer))
				val.AddOption(":http-referrer=" + route.Referrer.Trim());
			val.AddOption(":http-reconnect=true"); // v73: live streams drop; reconnect before giving up
			if (forceSoftwareDecode) val.AddOption(":avcodec-hw=none"); // v74: hardware decode black/striped picture fallback
			if (channel.QualityBadge != "VOD")
			{
				// v73: the global 10s buffer made every channel switch look
				// like a black-screen failure. Live starts with a short
				// prebuffer; VOD keeps the user's buffer setting.
				int liveCacheMs = _settings.LowLatency ? 1000 : 3000;
				val.AddOption($":network-caching={liveCacheMs}");
				val.AddOption($":live-caching={liveCacheMs}");
				if (preResult.Scheme.Equals("rtsp", StringComparison.OrdinalIgnoreCase))
					val.AddOption(":rtsp-tcp");
			}
			// v51: pass URL userinfo as explicit http auth, otherwise LibVLC pops the Windows credential dialog for WebDAV/OpenList
			if (!string.IsNullOrEmpty(preResult.UserInfo))
			{
				var ui = preResult.UserInfo.Split(new[] { ':' }, 2);
				val.AddOption(":http-user=" + Uri.UnescapeDataString(ui[0]));
				if (ui.Length > 1) val.AddOption(":http-pwd=" + Uri.UnescapeDataString(ui[1]));
			}
			_vlcPlayer.Play(val);
		}
		finally { ((IDisposable)val)?.Dispose(); }
		if (channel.QualityBadge != "VOD") StartPlayWatchdog(gen); else StopPlayWatchdog(); // v73
		SyncChannelListSelection(channel);
		UpdateLiveTitleInfo(channel);
		// v28: 开始播放即进沉浸（控件短暂可见后自动隐藏铺满）
		EnterImmersivePlayback();
	}

	// v73: live-route watchdog. EncounteredError alone is not enough:
	// dead/geo-blocked/IPv6-only routes commonly hang forever with a
	// black screen and no error event. After a bounded wait, treat the
	// route as failed and let the normal failover try the next one.
	private void StartPlayWatchdog(int generation)
	{
		_playAttemptStartedAt = DateTime.UtcNow;
		_playBufferingSince = DateTime.MinValue;
		_playWatchdogTimer ??= new DispatcherTimer { Interval = TimeSpan.FromSeconds(1) };
		_playWatchdogTimer.Stop();
		_playWatchdogTimer.Tick -= OnPlayWatchdogTick;
		_playWatchdogTimer.Tick += OnPlayWatchdogTick;
		_playWatchdogGeneration = generation;
		_playWatchdogTimer.Start();
	}

	private void StopPlayWatchdog()
	{
		_playWatchdogTimer?.Stop();
		_playBufferingSince = DateTime.MinValue;
	}

	private void OnPlayWatchdogTick(object? sender, object e)
	{
		try
		{
			if (_currentChannel == null || _currentChannel.QualityBadge == "VOD" || _failoverCancelled)
			{
				StopPlayWatchdog();
				return;
			}
			if (_playWatchdogGeneration != _playGeneration)
			{
				StopPlayWatchdog();
				return;
			}
			if (_vlcPlayer != null && _vlcPlayer.State == VLCState.Paused) return; // user pause is not a stall

			DateTime now = DateTime.UtcNow;
			double timeoutSeconds = _settings.LowLatency ? 9 : 12; // v73: live prebuffer is capped at 3s
			bool firstFrameTimeout = !_videoReady
				&& (now - _playAttemptStartedAt).TotalSeconds >= timeoutSeconds;
			bool stallTimeout = _videoReady
				&& _playBufferingSince != DateTime.MinValue
				&& (now - _playBufferingSince).TotalSeconds >= 18;
			if (!firstFrameTimeout && !stallTimeout)
			{
				if (!_videoReady && (now - _playAttemptStartedAt).TotalSeconds >= 5)
					SetLiveLoadingStatus($"线路 {_currentRouteIndex + 1}/{_currentChannel.Routes.Count} 仍在连接，超时会自动切下一条…");
				return;
			}

			StopPlayWatchdog();
			_videoReady = false;
			ShowLiveLoading(_currentChannel);
			SetLiveLoadingStatus(stallTimeout
				? "画面长时间缓冲，正在切换线路…"
				: $"线路 {_currentRouteIndex + 1}/{_currentChannel.Routes.Count} 连接超时，正在切换…");
			lock (_vlcLogTail)
			{
				_vlcLogTail.Enqueue($"[{DateTime.Now:HH:mm:ss}] Error: live route timeout after {timeoutSeconds:0}s");
				while (_vlcLogTail.Count > 12) _vlcLogTail.Dequeue();
			}
			UpdateVideoVisibility();
			TryFailoverNextRouteAsync();
		}
		catch { }
	}

	// v74: hardware decode (D3D11VA) can yield black/striped live picture on
	// some GPUs/codecs while audio plays. Before abandoning a route, retry it
	// once with software decode; only then move to the next route.
	private bool TrySoftwareDecodeRetry()
	{
		try
		{
			if (_currentChannel == null || _currentChannel.QualityBadge == "VOD") return false;
			if (_currentAttemptSoftwareDecode) return false;
			if (_settings.DecodeModeIndex != 2) return false; // v75: auto fallback is smart mode; soft/hardware choices are respected
			string key = NormalizeChannelMergeKey(_currentChannel.Name) + "|" + _currentRouteIndex;
			if (!_softwareDecodeTried.Add(key)) return false;
			var ch = _currentChannel; int idx = _currentRouteIndex;
			SetLiveLoadingStatus("智能解码：硬解无画面，正在用软解重试同一条线路…");
			FailoverStatusText.Text = $"{ch.Name}：硬解无画面，软解重试中";
			ShowFailoverBanner();
			DispatcherQueue.TryEnqueue(() => PlayChannel(ch, idx, forceSoftwareDecode: true));
			return true;
		}
		catch { return false; }
	}

	// v74: LibVLC can report Playing (audio) with zero video tracks; the old
	// code then hid the loading panel and showed black forever.
	private void CheckLiveVideoTrackSoon(int generation)
	{
		_ = Task.Delay(3500).ContinueWith(_ => DispatcherQueue.TryEnqueue(() =>
		{
			try
			{
				if (generation != _playGeneration || _currentChannel == null
					|| _currentChannel.QualityBadge == "VOD" || _failoverCancelled) return;
				if (_vlcPlayer == null || _vlcPlayer.State != VLCState.Playing) return;
					if (_vlcPlayer.VideoTrackCount > 0)
					{
						// v75 smart decode memory: remember which decode mode
						// actually produced picture for this channel.
						try
						{
							string key = NormalizeChannelMergeKey(_currentChannel.Name);
							_settings.SoftwareDecodeChannels ??= new List<string>();
							bool changed;
							if (_currentAttemptSoftwareDecode)
							{
								changed = !_settings.SoftwareDecodeChannels.Contains(key);
								if (changed) _settings.SoftwareDecodeChannels.Add(key);
							}
							else changed = _settings.SoftwareDecodeChannels.Remove(key);
							if (changed) SaveSettingsToDisk();
						}
						catch { }
						ClearRouteFailure(_currentChannel, _currentRouteIndex); // v83
						return; // real picture track
					}
				_videoReady = false;
				ShowLiveLoading(_currentChannel);
				SetLiveLoadingStatus("只有声音没有画面，正在重试…");
				UpdateVideoVisibility();
				lock (_vlcLogTail)
				{
					_vlcLogTail.Enqueue($"[{DateTime.Now:HH:mm:ss}] Error: playing with no video track");
					while (_vlcLogTail.Count > 12) _vlcLogTail.Dequeue();
				}
				if (!TrySoftwareDecodeRetry()) TryFailoverNextRouteAsync();
			}
			catch { }
		}));
	}

	// v83: dead-route auto-prune. Trigger rule: a route that fails playback
	// (error / watchdog timeout / no video track) 3 times in a row is pruned
	// for 7 days, then automatically retried. Success clears the count.
	// Pruned routes are filtered out after every subscription refresh, so
	// following the publisher does not resurrect dead routes. A channel is
	// never left with zero routes: its last route is kept.
	private static string RouteKey(RouteItem route)
	{
		var raw = $"{route.Url}|{route.UserAgent}|{route.Referrer}";
		return Convert.ToHexString(System.Security.Cryptography.SHA256.HashData(System.Text.Encoding.UTF8.GetBytes(raw))).Substring(0, 24);
	}
	private void UpdatePrunedRoutesText()
	{
		try {
			if (PrunedRoutesText == null) return;
			int n = (_settings.PrunedRoutes ?? new Dictionary<string, string>()).Count;
			PrunedRoutesText.Text = n > 0 ? $"已自动剔除 {n} 条挂掉的线路" : "暂无被剔除的线路";
		} catch { }
	}
	private void OnClearPrunedRoutesClicked(object sender, RoutedEventArgs e)
	{
		_settings.PrunedRoutes = new Dictionary<string, string>();
		_settings.RouteFailCounts = new Dictionary<string, int>();
		SaveSettingsToDisk();
		UpdatePrunedRoutesText();
		_ = ReloadAllSubscriptionsAsync();
	}
	private void ClearRouteFailure(ChannelItem? channel, int routeIndex)
	{
		try {
			if (channel == null || routeIndex < 0 || routeIndex >= channel.Routes.Count) return;
			var key = RouteKey(channel.Routes[routeIndex]);
			bool changed = (_settings.RouteFailCounts?.Remove(key) ?? false) | (_settings.PrunedRoutes?.Remove(key) ?? false);
			if (changed) { SaveSettingsToDisk(); UpdatePrunedRoutesText(); }
		} catch { }
	}
	private void RecordRouteFailure(ChannelItem? channel, int routeIndex)
	{
		try {
			if (!_settings.AutoPruneDeadRoutes || channel == null || channel.QualityBadge == "VOD") return;
			if (routeIndex < 0 || routeIndex >= channel.Routes.Count) return;
			_settings.RouteFailCounts ??= new Dictionary<string, int>();
			_settings.PrunedRoutes ??= new Dictionary<string, string>();
			var key = RouteKey(channel.Routes[routeIndex]);
			int count = _settings.RouteFailCounts.TryGetValue(key, out var c) ? c + 1 : 1;
			_settings.RouteFailCounts[key] = count;
			if (count >= 3 && channel.Routes.Count > 1)
			{
				_settings.PrunedRoutes[key] = DateTime.UtcNow.AddDays(7).ToString("o");
				channel.Routes.RemoveAt(routeIndex);
				if (_currentRouteIndex >= routeIndex) _currentRouteIndex--;
				_triedRouteIndexes.Clear();
				ShowCinemaToast($"{channel.Name}：一条挂掉的线路已自动剔除");
			}
			SaveSettingsToDisk();
			UpdatePrunedRoutesText();
		} catch { }
	}
	private void ApplyPrunedRoutes()
	{
		try {
			if (!_settings.AutoPruneDeadRoutes) return;
			_settings.PrunedRoutes ??= new Dictionary<string, string>();
			var now = DateTime.UtcNow;
			var expired = _settings.PrunedRoutes
				.Where(kv => !DateTime.TryParse(kv.Value, null, System.Globalization.DateTimeStyles.RoundtripKind, out var exp) || exp.ToUniversalTime() <= now)
				.Select(kv => kv.Key).ToList();
			foreach (var k in expired) { _settings.PrunedRoutes.Remove(k); _settings.RouteFailCounts?.Remove(k); }
			if (_settings.PrunedRoutes.Count == 0) { UpdatePrunedRoutesText(); return; }
			foreach (var ch in _allChannels)
			{
				if (ch.Routes.Count <= 1) continue;
				var kept = ch.Routes.Where(r => !_settings.PrunedRoutes.ContainsKey(RouteKey(r))).ToList();
				if (kept.Count > 0 && kept.Count < ch.Routes.Count) { ch.Routes.Clear(); ch.Routes.AddRange(kept); }
			}
			UpdatePrunedRoutesText();
		} catch { }
	}
	private async Task TryFailoverNextRouteAsync()
	{
		if (_failoverInFlight) return;
		_failoverInFlight = true;
		try { await TryFailoverNextRouteCoreAsync(); } finally { _failoverInFlight = false; }
	}
	private async Task TryFailoverNextRouteCoreAsync()
	{
		var failChannel = _currentChannel;
		int failRoute = _currentRouteIndex;
		int failGen = _playGeneration;
		if (_currentChannel == null || _failoverCancelled) return;
		if (TrySoftwareDecodeRetry()) return; // v74: same route, software decode first
		RecordRouteFailure(failChannel, failRoute); // v83 dead-route auto-prune trigger
		ToggleSwitch autoFailoverSwitch = AutoFailoverSwitch;
		if (autoFailoverSwitch != null && !autoFailoverSwitch.IsOn)
		{
			FailoverStatusText.Text = $"{_currentChannel.Name}：当前线路不可用，自动切换已关闭";
			SetLiveLoadingStatus("当前线路不可用，自动切换已关闭，可手动切线路重试");
			ShowFailoverBanner();
			return;
		}
		// v73: wrap around so starting from a remembered route still
		// tries every other route exactly once before giving up.
		int nextIdx = -1;
		for (int step = 1; step <= _currentChannel.Routes.Count; step++)
		{
			int candidate = (_currentRouteIndex + step) % _currentChannel.Routes.Count;
			if (!_triedRouteIndexes.Contains(candidate)) { nextIdx = candidate; break; }
		}
		if (nextIdx < 0)
		{
			string lastErr;
			lock (_vlcLogTail)
			{
				lastErr = _vlcLogTail.LastOrDefault() ?? "无详细日志";
			}
			FailoverStatusText.Text = _currentChannel.Routes.Count > 1
				? $"{_currentChannel.Name}：{_currentChannel.Routes.Count} 条线路都无法播放"
				: SanitizePlaybackErrorMessage(_currentChannel.Name, lastErr);
			SetLiveLoadingStatus("所有线路都无法播放，正在探测线路返回…"); // v75
			ShowFailoverBanner();
			_ = ProbeRoutesAfterFailureAsync(_currentChannel, _playGeneration); // v75
			return;
		}
		FailoverStatusText.Text = $"正在切换线路 {nextIdx + 1}/{_currentChannel.Routes.Count}...";
		ShowFailoverBanner();
		await Task.Delay(1200);
		if (!_failoverCancelled && _currentChannel == failChannel && _currentRouteIndex == failRoute && _playGeneration == failGen)
		{
			PlayChannel(failChannel!, nextIdx);
		}
	}

	// v75: soft decode not helping means the failure is at source/route
	// level, not decode. Probe each route once (same UA/Referer as playback)
	// and report only sanitized facts: HTTP status, HLS playlist/segment
	// presence, timeout, or network error kind. URLs/hosts never shown.
	private async Task ProbeRoutesAfterFailureAsync(ChannelItem channel, int generation)
	{
		try
		{
			var routes = channel.Routes.Take(6).ToList();
			var results = new string[routes.Count];
			using var gate = new SemaphoreSlim(3);
			await Task.WhenAll(routes.Select(async (route, idx) =>
			{
				await gate.WaitAsync();
				try { results[idx] = await ProbeOneRouteAsync(route); }
				catch { results[idx] = "探测失败"; }
				finally { gate.Release(); }
			}));
			string summary = string.Join(" · ", results.Select((r, i) => $"线路{i + 1}:{r}"));
			lock (_vlcLogTail)
			{
				_vlcLogTail.Enqueue($"[{DateTime.Now:HH:mm:ss}] Error: route probe {summary}");
				while (_vlcLogTail.Count > 12) _vlcLogTail.Dequeue();
			}
			DispatcherQueue.TryEnqueue(() =>
			{
				if (generation != _playGeneration || _currentChannel != channel) return;
				FailoverStatusText.Text = $"{channel.Name}：{summary}";
				SetLiveLoadingStatus("所有线路都无法播放 · " + summary);
				ShowFailoverBanner();
			});
		}
		catch { }
	}

	private async Task<string> ProbeOneRouteAsync(RouteItem route)
	{
		if (!Uri.TryCreate(route.Url, UriKind.Absolute, out Uri? uri) || uri == null) return "地址无效";
		if (uri.Scheme != "http" && uri.Scheme != "https") return uri.Scheme.ToUpperInvariant() + "流";
		try
		{
			using var cts = new CancellationTokenSource(TimeSpan.FromSeconds(6));
			var clean = string.IsNullOrEmpty(uri.UserInfo) ? uri
				: new UriBuilder(uri) { UserName = "", Password = "" }.Uri;
			using var req = new HttpRequestMessage(HttpMethod.Get, clean);
			req.Headers.TryAddWithoutValidation("User-Agent",
				string.IsNullOrWhiteSpace(route.UserAgent) ? "Mozilla/5.0 (Windows NT 10.0; Win64; x64) Bulusky" : route.UserAgent.Trim());
			if (!string.IsNullOrWhiteSpace(route.Referrer))
				req.Headers.TryAddWithoutValidation("Referer", route.Referrer.Trim());
			if (!string.IsNullOrEmpty(uri.UserInfo))
			{
				var ui = uri.UserInfo.Split(new[] { ':' }, 2);
				string token = Convert.ToBase64String(System.Text.Encoding.UTF8.GetBytes(
					Uri.UnescapeDataString(ui[0]) + ":" + (ui.Length > 1 ? Uri.UnescapeDataString(ui[1]) : "")));
				req.Headers.Authorization = new System.Net.Http.Headers.AuthenticationHeaderValue("Basic", token);
			}
			using var resp = await _http.SendAsync(req, HttpCompletionOption.ResponseHeadersRead, cts.Token);
			int code = (int)resp.StatusCode;
			if (!resp.IsSuccessStatusCode) return code.ToString();
			using var stream = await resp.Content.ReadAsStreamAsync(cts.Token);
			var buffer = new byte[65536];
			int read = await stream.ReadAsync(buffer, 0, buffer.Length, cts.Token);
			string head = System.Text.Encoding.UTF8.GetString(buffer, 0, Math.Max(0, read));
			if (head.Contains("#EXTM3U"))
			{
				bool hasSegment = head.Contains(".ts") || head.Contains(".m4s") || head.Contains("#EXTINF");
				bool hasVariant = head.Contains("#EXT-X-STREAM-INF");
				return hasSegment || hasVariant ? "200 HLS有分片" : "200 HLS无分片";
			}
			string media = resp.Content.Headers.ContentType?.MediaType ?? "";
			if (media.StartsWith("video/") || media.Contains("octet-stream")) return "200 视频流";
			return "200 " + (media.Length > 0 ? media : "未知内容");
		}
		catch (OperationCanceledException) { return "超时"; }
		catch (HttpRequestException ex)
		{
			string m = ex.Message.ToLowerInvariant();
			if (m.Contains("ssl") || m.Contains("certificate") || m.Contains("tls")) return "TLS错误";
			if (m.Contains("name") || m.Contains("dns") || m.Contains("host")) return "域名解析失败";
			if (m.Contains("refused")) return "连接被拒";
			return "网络错误";
		}
		catch { return "探测失败"; }
	}

	// v81: fixed live categories only (Cheal): 全部/国家/语言/电影/体育/新闻/少儿/时尚旅游.
	// Auto-classify by iptv-org channel database (country/categories/languages, matched by
	// tvg-id then normalised name), keyword rules as fallback. DB cached locally, weekly refresh.
	private static readonly string[] LiveCategoryNames = { "全部", "国家", "语言", "电影", "体育", "新闻", "少儿", "时尚旅游" };
	private sealed class IptvOrgEntry { public string Country = ""; public HashSet<string> Cats = new(); public HashSet<string> Langs = new(); }
	private Dictionary<string, IptvOrgEntry>? _iptvOrgById;
	private Dictionary<string, IptvOrgEntry>? _iptvOrgByName;
	private bool _iptvOrgLoading;
	private static string NormChannelName(string s)
	{
		var chars = s.ToLowerInvariant().Where(c => char.IsLetterOrDigit(c)).ToArray();
		var n = new string(chars);
		foreach (var w in new[] { "hd", "fhd", "uhd", "4k", "1080p", "720p", "高清", "超清", "频道" }) n = n.Replace(w, "");
		return n;
	}
	private IptvOrgEntry? IptvOrgMatch(ChannelItem ch)
	{
		if (_iptvOrgById == null) return null;
		if (!string.IsNullOrWhiteSpace(ch.TvgId) && _iptvOrgById.TryGetValue(ch.TvgId.Trim().ToLowerInvariant(), out var byId)) return byId;
		var key = NormChannelName(ch.Name ?? "");
		if (key.Length >= 2 && _iptvOrgByName != null && _iptvOrgByName.TryGetValue(key, out var byName)) return byName;
		return null;
	}
	private void EnsureIptvOrgDb()
	{
		if (_iptvOrgById != null || _iptvOrgLoading) return;
		_iptvOrgLoading = true;
		_ = Task.Run(async () =>
		{
			try
			{
				Directory.CreateDirectory(_dataDir);
				async Task<string> GetCached(string file, string url)
				{
					var path = Path.Combine(_dataDir, file);
					if (File.Exists(path) && DateTime.UtcNow - File.GetLastWriteTimeUtc(path) < TimeSpan.FromDays(7))
						return await File.ReadAllTextAsync(path);
					try
					{
						var json = await _http.GetStringAsync(url);
						var tmp = path + ".tmp"; await File.WriteAllTextAsync(tmp, json); File.Move(tmp, path, true);
						return json;
					}
					catch { return File.Exists(path) ? await File.ReadAllTextAsync(path) : ""; }
				}
				var channelsJson = await GetCached("iptvorg-channels.json", "https://iptv-org.github.io/api/channels.json");
				var feedsJson = await GetCached("iptvorg-feeds.json", "https://iptv-org.github.io/api/feeds.json");
				var byId = new Dictionary<string, IptvOrgEntry>();
				var byName = new Dictionary<string, IptvOrgEntry>();
				if (!string.IsNullOrEmpty(channelsJson))
				{
					using var doc = JsonDocument.Parse(channelsJson);
					foreach (var el in doc.RootElement.EnumerateArray())
					{
						var id = el.TryGetProperty("id", out var idEl) ? idEl.GetString() ?? "" : "";
						if (id.Length == 0) continue;
						var entry = new IptvOrgEntry { Country = el.TryGetProperty("country", out var cEl) ? cEl.GetString() ?? "" : "" };
						if (el.TryGetProperty("categories", out var catsEl) && catsEl.ValueKind == JsonValueKind.Array)
							foreach (var c in catsEl.EnumerateArray()) { var v = c.GetString(); if (!string.IsNullOrEmpty(v)) entry.Cats.Add(v); }
						byId[id.ToLowerInvariant()] = entry;
						var name = el.TryGetProperty("name", out var nEl) ? nEl.GetString() ?? "" : "";
						var nk = NormChannelName(name);
						if (nk.Length >= 2 && !byName.ContainsKey(nk)) byName[nk] = entry;
						if (el.TryGetProperty("alt_names", out var altEl) && altEl.ValueKind == JsonValueKind.Array)
							foreach (var a in altEl.EnumerateArray()) { var ak = NormChannelName(a.GetString() ?? ""); if (ak.Length >= 2 && !byName.ContainsKey(ak)) byName[ak] = entry; }
					}
				}
				if (!string.IsNullOrEmpty(feedsJson))
				{
					using var doc = JsonDocument.Parse(feedsJson);
					foreach (var el in doc.RootElement.EnumerateArray())
					{
						var chId = el.TryGetProperty("channel", out var chEl) ? chEl.GetString() ?? "" : "";
						if (!byId.TryGetValue(chId.ToLowerInvariant(), out var entry)) continue;
						if (el.TryGetProperty("languages", out var langEl) && langEl.ValueKind == JsonValueKind.Array)
							foreach (var l in langEl.EnumerateArray()) { var v = l.GetString(); if (!string.IsNullOrEmpty(v)) entry.Langs.Add(v); }
					}
				}
				_iptvOrgByName = byName;
				_iptvOrgById = byId;
				DispatcherQueue.TryEnqueue(() => RefreshChannelList(ChannelSearchBox?.Text ?? ""));
			}
			catch { _iptvOrgById = new Dictionary<string, IptvOrgEntry>(); _iptvOrgByName = new Dictionary<string, IptvOrgEntry>(); }
			finally { _iptvOrgLoading = false; }
		});
	}
	private static bool HasAny(string text, params string[] words)
		=> words.Any(w => text.Contains(w, StringComparison.OrdinalIgnoreCase));
	private string DetectCountry(ChannelItem ch)
	{
		var db = IptvOrgMatch(ch);
		if (db != null && db.Country.Length > 0) return db.Country.ToUpperInvariant();
		var t = $"{ch.Group} {ch.Name}";
		(string code, string[] words)[] map = {
			("CN", new[] { "中国", "内地", "国内", "央视", "CCTV", "CGTN", "卫视" }),
			("HK", new[] { "香港", "港澳", "TVB", "凤凰" }), ("TW", new[] { "台湾", "台视", "中视", "华视", "民视", "东森", "三立" }),
			("MO", new[] { "澳门" }), ("US", new[] { "美国", "USA", "America" }), ("GB", new[] { "英国", "UK", "BBC", "Britain" }),
			("JP", new[] { "日本", "Japan", "NHK" }), ("KR", new[] { "韩国", "Korea", "KBS", "SBS", "MBC" }),
			("FR", new[] { "法国", "France" }), ("DE", new[] { "德国", "Germany" }), ("ES", new[] { "西班牙", "Spain" }),
			("IT", new[] { "意大利", "Italy" }), ("RU", new[] { "俄罗斯", "Russia" }), ("IN", new[] { "印度", "India" }),
			("TH", new[] { "泰国", "Thailand" }), ("VN", new[] { "越南", "Vietnam" }), ("SG", new[] { "新加坡", "Singapore" }),
			("MY", new[] { "马来西亚", "Malaysia" }), ("ID", new[] { "印尼", "Indonesia" }), ("AU", new[] { "澳大利亚", "Australia" }),
			("CA", new[] { "加拿大", "Canada" }), ("BR", new[] { "巴西", "Brazil" }), ("MX", new[] { "墨西哥", "Mexico" }),
			("AE", new[] { "阿联酋", "迪拜", "Dubai" }), ("QA", new[] { "卡塔尔", "Qatar", "Al Jazeera" }),
		};
		foreach (var (code, words) in map) if (HasAny(t, words)) return code;
		return "";
	}
	private string DetectLanguage(ChannelItem ch)
	{
		var db = IptvOrgMatch(ch);
		if (db != null && db.Langs.Count > 0) return db.Langs.First();
		var t = $"{ch.Group} {ch.Name}";
		(string code, string[] words)[] map = {
			("zho", new[] { "中文", "普通话", "华语", "国语" }), ("yue", new[] { "粤语", "广东话" }),
			("eng", new[] { "英语", "英文", "English" }), ("spa", new[] { "西班牙语", "西语", "Spanish", "Español" }),
			("fra", new[] { "法语", "French", "Français" }), ("deu", new[] { "德语", "German", "Deutsch" }),
			("jpn", new[] { "日语", "Japanese" }), ("kor", new[] { "韩语", "Korean" }),
			("rus", new[] { "俄语", "Russian" }), ("ara", new[] { "阿拉伯语", "Arabic" }),
			("hin", new[] { "印地语", "Hindi" }), ("tha", new[] { "泰语", "Thai" }),
			("vie", new[] { "越南语", "Vietnamese" }), ("por", new[] { "葡萄牙语", "Portuguese" }),
			("ita", new[] { "意大利语", "Italian" }),
		};
		foreach (var (code, words) in map) if (HasAny(t, words)) return code;
		return "";
	}
	private bool ChannelInLiveCategory(ChannelItem ch, string cat)
	{
		if (cat == "全部") return true;
		if (cat == "国家") return DetectCountry(ch).Length > 0;
		if (cat == "语言") return DetectLanguage(ch).Length > 0;
		var db = IptvOrgMatch(ch);
		var t = $"{ch.Group} {ch.Name}";
		return cat switch
		{
			"电影" => (db?.Cats.Contains("movies") ?? false) || HasAny(t, "电影", "影院", "大片", "movie", "cinema", "film", "HBO", "CCTV-6", "CCTV6"),
			"体育" => (db?.Cats.Contains("sports") ?? false) || HasAny(t, "体育", "足球", "篮球", "英超", "西甲", "欧冠", "sport", "ESPN", "beIN", "NBA", "CCTV-5", "CCTV5"),
			"新闻" => (db?.Cats.Contains("news") ?? false) || HasAny(t, "新闻", "资讯", "财经", "news", "CNN", "CGTN", "CCTV-13", "CCTV13"),
			"少儿" => (db?.Cats.Contains("kids") ?? false) || HasAny(t, "少儿", "儿童", "动画", "卡通", "kids", "cartoon", "Disney", "Nick", "CCTV-14", "CCTV14"),
			"时尚旅游" => (db != null && db.Cats.Overlaps(new[] { "fashion", "lifestyle", "travel", "cooking", "outdoor" }))
				|| HasAny(t, "时尚", "旅游", "旅行", "生活", "美食", "家居", "fashion", "travel", "lifestyle", "food", "Discovery", "地理", "探索", "Nat Geo"),
			_ => false,
		};
	}
	private void RefreshChannelCategories()
	{
		if (ChannelCategoryListView == null || _refreshingCategories) return;
		EnsureIptvOrgDb();
		_refreshingCategories = true;
		try {
			var allowed = FilterProtectedChannels(_allChannels ?? Enumerable.Empty<ChannelItem>()).ToList();
			var cats = LiveCategoryNames
				.Select(name => new ChannelCategoryItem { Name = name, Count = allowed.Count(ch => ChannelInLiveCategory(ch, name)) })
				.Where(c => c.Name == "全部" || c.Count > 0).ToList();
			if (!cats.Any(i => i.Name == _selectedChannelCategory)) _selectedChannelCategory = "全部";
			ChannelCategoryListView.ItemsSource = cats;
			ChannelCategoryListView.SelectedItem = cats.FirstOrDefault(i => i.Name == _selectedChannelCategory);
		} finally { _refreshingCategories = false; }
	}
	private void SyncChannelListSelection(ChannelItem channel)
	{
		try {
			if (ChannelListView == null || !_visibleChannels.Contains(channel)) return;
			_syncingChannelSelection = true;
			ChannelListView.SelectedItem = channel;
			ChannelListView.ScrollIntoView(channel);
		} catch { } finally { _syncingChannelSelection = false; }
	}
	private void UpdateLiveTitleInfo(ChannelItem channel)
	{
		try {
			if (VodTitleText != null && !_isVodPlayback) VodTitleText.Text = string.IsNullOrWhiteSpace(channel.EpgNow) ? channel.Name : $"{channel.Name} · {channel.EpgNow}";
		} catch { }
	}

	// v53: live/VOD loading panel (XAML, shown while native HWND is hidden)
	private void ShowLiveLoading(ChannelItem channel)
	{
		try {
			if (LiveLoadingPanel == null) return;
			if (LiveLoadingRing != null) { LiveLoadingRing.Visibility = Visibility.Visible; LiveLoadingRing.IsActive = true; } // v54: idle panel hides it
			if (LiveLoadingTitle != null) LiveLoadingTitle.Text = channel.Name;
			if (LiveLoadingSubtitle != null)
				LiveLoadingSubtitle.Text = !string.IsNullOrWhiteSpace(channel.EpgNow) ? channel.EpgNow
					: channel.QualityBadge == "VOD" ? "正在加载影片" : channel.Group;
			LiveLoadingPanel.Visibility = Visibility.Visible;
			SetLiveLoadingStatus(channel.Routes.Count > 1
				? $"正在连接线路 {_currentRouteIndex + 1}/{channel.Routes.Count}"
				: "正在连接…"); // v73: keep route number in overlay pill too
		} catch { }
	}
	private bool HideLiveLoading()
	{
		try {
			if (LiveLoadingPanel == null || LiveLoadingPanel.Visibility != Visibility.Visible) return false;
			LiveLoadingPanel.Visibility = Visibility.Collapsed;
			if (_liveFocusActive) ShowLiveFocusStatus("");
			return true;
		} catch { return false; }
	}
	private void SetLiveLoadingStatus(string text)
	{
		try { if (LiveLoadingStatus != null) LiveLoadingStatus.Text = text; } catch { }
		if (_liveFocusActive && _currentChannel != null) ShowLiveFocusStatus($"{_currentChannel.Name} · {text}", sticky: true);
	}
	private void OnChannelCategorySelectionChanged(object sender, SelectionChangedEventArgs e)
	{
		if (_refreshingCategories) return;
		StopHoverPreview(); // v54
		if (ChannelCategoryListView?.SelectedItem is ChannelCategoryItem cat) {
			_selectedChannelCategory = cat.Name;
			RefreshChannelList(ChannelSearchBox?.Text ?? "");
		}
		DispatcherQueue.TryEnqueue(RefreshLiveSelectionVisuals);
	}
	private void RefreshChannelList(string keyword = "")
	{
		RefreshChannelCategories();
		var _allowedChannels = FilterProtectedChannels(_allChannels ?? Enumerable.Empty<ChannelItem>()).ToList();
		_visibleChannels.Clear();
		string kw = keyword.Trim();
		var filtered = _allowedChannels.Where((ChannelItem c) => ChannelInLiveCategory(c, _selectedChannelCategory) && (string.IsNullOrEmpty(kw) || c.Name.Contains(kw, StringComparison.OrdinalIgnoreCase) || c.Group.Contains(kw, StringComparison.OrdinalIgnoreCase)));
		if (_selectedChannelCategory == "国家") filtered = filtered.OrderBy(c => DetectCountry(c)).ThenBy(c => c.Name);
		else if (_selectedChannelCategory == "语言") filtered = filtered.OrderBy(c => DetectLanguage(c)).ThenBy(c => c.Name);
		foreach (ChannelItem item in filtered)
		{
			_visibleChannels.Add(item);
		}
		if (LiveEmptyPanel != null) LiveEmptyPanel.Visibility = _allChannels.Count == 0 ? Visibility.Visible : Visibility.Collapsed;
		ShowLiveIdleIfNeeded(); // v54: no black void before first channel pick
		if (_liveFocusActive) RebuildLiveFocusOverlay(); // v56
		DispatcherQueue.TryEnqueue(RefreshLiveSelectionVisuals);
	}

	private void OnAddSubscriptionUrlClicked(object sender, RoutedEventArgs e)
	{
		string text = SubscriptionUrlBox.Text?.Trim() ?? string.Empty;
		if (string.IsNullOrWhiteSpace(text))
		{
			SubscriptionStatusText.Text = "请输入订阅链接";
			return;
		}
		if (!_subscriptionSources.Contains(text))
		{
			_subscriptionSources.Add(text);
			_userRemovedLastSubscription = false; // v30
			SaveSettingsToDisk();
		}
		SubscriptionUrlBox.Text = "";
		SubscriptionStatusText.Text = $"已添加，当前共 {_subscriptionSources.Count} 个订阅源（点击「拉取并合并全部订阅」生效）";
	}

	private async void OnImportLocalPlaylistClicked(object sender, RoutedEventArgs e)
	{
		try
		{
			FileOpenPicker picker = new FileOpenPicker();
			InitializeWithWindow.Initialize((object)picker, _mainWindowHwnd);
			picker.FileTypeFilter.Add(".m3u");
			picker.FileTypeFilter.Add(".m3u8");
			picker.FileTypeFilter.Add(".txt");
			picker.FileTypeFilter.Add(".json");
			IReadOnlyList<StorageFile> files = await WindowsRuntimeSystemExtensions.AsTask(picker.PickMultipleFilesAsync());
			if (files == null || files.Count == 0)
			{
				return;
			}
			foreach (StorageFile f in files)
			{
				if (!_subscriptionSources.Contains(f.Path))
				{
					_subscriptionSources.Add(f.Path);
				}
			}
			if (_subscriptionSources.Count > 0) _userRemovedLastSubscription = false; // v30
			SaveSettingsToDisk();
			await ReloadAllSubscriptionsAsync();
		}
		catch (Exception ex)
		{
			Exception ex2 = ex;
			SubscriptionStatusText.Text = "导入本地文件失败：" + SanitizeUiText(ex2.Message);
		}
	}

	private void OnRemoveSubscriptionClicked(object sender, RoutedEventArgs e)
	{
		Button val = (Button)((sender is Button) ? sender : null);
		if (val != null && ((FrameworkElement)val).Tag is string item)
		{
			_subscriptionSources.Remove(item);
			if (_subscriptionSources.Count == 0) _userRemovedLastSubscription = true; // v30 主动移除，允许空状态落盘
			SaveSettingsToDisk();
			SubscriptionStatusText.Text = $"已移除订阅源，剩余 {_subscriptionSources.Count} 个";
		}
	}

	private async void OnReloadAllSubscriptionsClicked(object sender, RoutedEventArgs e)
	{
		await ReloadAllSubscriptionsAsync();
	}

	private bool _reloadingSubscriptions;
	private DispatcherTimer? _subAutoUpdateTimer;
	private void UpdateSubLastUpdateText()
	{
		try {
			if (SubLastUpdateText == null) return;
			SubLastUpdateText.Text = DateTime.TryParse(_settings.SubscriptionLastRefreshUtc, null, System.Globalization.DateTimeStyles.RoundtripKind, out var t)
				? $"上次更新 {t.ToLocalTime():MM-dd HH:mm}" : "尚未自动更新";
		} catch { }
	}
	private void StartSubscriptionAutoUpdateTimer()
	{
		_subAutoUpdateTimer = new DispatcherTimer { Interval = TimeSpan.FromMinutes(15) };
		_subAutoUpdateTimer.Tick += async (_, _) =>
		{
			if (!_settings.SubscriptionAutoUpdate || _subscriptionSources.Count == 0 || _reloadingSubscriptions) return;
			var due = !DateTime.TryParse(_settings.SubscriptionLastRefreshUtc, null, System.Globalization.DateTimeStyles.RoundtripKind, out var last)
				|| DateTime.UtcNow - last.ToUniversalTime() >= TimeSpan.FromHours(Math.Max(1, _settings.SubscriptionUpdateIntervalHours));
			if (due) await ReloadAllSubscriptionsAsync();
		};
		_subAutoUpdateTimer.Start();
	}
	private async Task ReloadAllSubscriptionsAsync()
	{
		if (_reloadingSubscriptions) return;
		if (_subscriptionSources.Count == 0)
		{
			SubscriptionStatusText.Text = "暂无订阅源，请先添加链接或导入本地文件";
			return;
		}
		((Control)ImportSubButton).IsEnabled = false;
		_reloadingSubscriptions = true;
		try
		{
			bool mergeDuplicates = MergeChannelsSwitch == null || MergeChannelsSwitch.IsOn;
			var parsedAll = new List<ChannelItem>();
			int okCount = 0;
			int failCount = 0;
			int emptyCount = 0;
			string? discoveredEpgUrl = null;
			var sources = _subscriptionSources.ToList();
			for (int i = 0; i < sources.Count; i++)
			{
				string src = sources[i];
				try
				{
					SubscriptionStatusText.Text = $"正在读取订阅源 {i + 1}/{sources.Count}...";
					if (IsXtreamSource(src))
					{
						var xtream = await FetchXtreamChannelsAsync(src);
						if (xtream.Count == 0) emptyCount++;
						else MergeParsedChannels(parsedAll, xtream, mergeDuplicates);
						okCount++;
						continue;
					}
					string content = await FetchSubscriptionTextAsync(src);
					if (discoveredEpgUrl == null)
					{
						var epgMatch = Regex.Match(content, "(?:x-tvg-url|url-tvg|tvg-url)=\"([^\"]+)\"", RegexOptions.IgnoreCase);
						if (epgMatch.Success) discoveredEpgUrl = epgMatch.Groups[1].Value.Trim();
					}
					Uri? baseUri = null;
					string cleanSource = SplitInlineRouteHeaders(src, out _, out _);
					if (Uri.TryCreate(cleanSource, UriKind.Absolute, out Uri sourceUri)
						&& (sourceUri.Scheme == Uri.UriSchemeHttp || sourceUri.Scheme == Uri.UriSchemeHttps))
						baseUri = sourceUri;
					// v73: parse every subscription separately. The old code
					// concatenated all sources and guessed ONE format for the
					// whole blob, so M3U+TXT/JSON mixes lost channels/routes.
					List<ChannelItem> parsed = ParseSubscriptionContent(content, mergeDuplicates, baseUri);
					if (parsed.Count == 0) emptyCount++;
					else MergeParsedChannels(parsedAll, parsed, mergeDuplicates);
					okCount++;
				}
				catch
				{
					failCount++;
				}
			}
			if (!string.IsNullOrWhiteSpace(discoveredEpgUrl)) _discoveredEpgUrl = discoveredEpgUrl;
			if (parsedAll.Count > 0)
			{
				var playingName = _currentChannel?.Name;
				_allChannels.Clear();
				foreach (ChannelItem c in parsedAll) _allChannels.Add(c);
				// v82: publisher update must not interrupt playback; rebind current
				// channel to the refreshed entry so failover uses new routes.
				if (!string.IsNullOrEmpty(playingName))
				{
					var rebound = _allChannels.FirstOrDefault(c => string.Equals(c.Name, playingName, StringComparison.OrdinalIgnoreCase));
					if (rebound != null) _currentChannel = rebound;
				}
				ApplyPrunedRoutes(); // v83 publisher refresh must not resurrect dead routes
				_settings.SubscriptionLastRefreshUtc = DateTime.UtcNow.ToString("o");
				SaveSettingsToDisk();
				UpdateSubLastUpdateText();
				ApplySavedOrganizationIfEnabled();
				RefreshChannelList(ChannelSearchBox.Text ?? "");
				SubscriptionStatusText.Text = $"成功 {okCount} / 失败 {failCount}：共 {_allChannels.Count} 个频道，{_allChannels.Sum(c => c.Routes.Count)} 条线路"
					+ (emptyCount > 0 ? $"（{emptyCount} 个源未解析到频道）" : "")
					+ (_settings.ChannelOrganized ? "（已应用智能整理）" : "");
			}
			else
			{
				// v73: a temporary network/format failure must not blank a
				// previously working channel list.
				SubscriptionStatusText.Text = _allChannels.Count > 0
					? $"订阅读取未得到频道（成功 {okCount} / 失败 {failCount}），已保留原 {_allChannels.Count} 个频道"
					: $"订阅读取未得到频道（成功 {okCount} / 失败 {failCount}），请检查订阅链接或文件格式";
			}
			_ = EnsureEpgLoadedAsync();
		}
		finally
		{
			_reloadingSubscriptions = false;
			((Control)ImportSubButton).IsEnabled = true;
		}
	}

	// v84: Xtream Codes subscription. Source forms:
	//   xtream://username:password@host:port
	//   http://host:port/player_api.php?username=..&password=..
	private static bool IsXtreamSource(string src)
		=> src.TrimStart().StartsWith("xtream://", StringComparison.OrdinalIgnoreCase)
			|| src.Contains("player_api.php", StringComparison.OrdinalIgnoreCase);
	private async Task<List<ChannelItem>> FetchXtreamChannelsAsync(string src)
	{
		string raw = src.Trim();
		string scheme = "http", host = "", user = "", pass = "";
		int port = 80;
		if (raw.StartsWith("xtream://", StringComparison.OrdinalIgnoreCase))
		{
			var uri = new Uri("http://" + raw.Substring("xtream://".Length));
			host = uri.Host; port = uri.Port > 0 ? uri.Port : 80;
			var ui = uri.UserInfo.Split(':', 2);
			user = Uri.UnescapeDataString(ui[0]);
			pass = ui.Length > 1 ? Uri.UnescapeDataString(ui[1]) : "";
		}
		else
		{
			var uri = new Uri(raw);
			scheme = uri.Scheme; host = uri.Host; port = uri.Port > 0 ? uri.Port : (scheme == "https" ? 443 : 80);
			foreach (var pair in uri.Query.TrimStart('?').Split('&'))
			{
				var kv = pair.Split('=', 2);
				if (kv.Length != 2) continue;
				if (kv[0] == "username") user = Uri.UnescapeDataString(kv[1]);
				if (kv[0] == "password") pass = Uri.UnescapeDataString(kv[1]);
			}
		}
		if (host.Length == 0 || user.Length == 0) throw new InvalidOperationException("Xtream 地址无效");
		string baseUrl = $"{scheme}://{host}:{port}";
		string api = $"{baseUrl}/player_api.php?username={Uri.EscapeDataString(user)}&password={Uri.EscapeDataString(pass)}";
		var catNames = new Dictionary<string, string>();
		try
		{
			using var catDoc = JsonDocument.Parse(await _http.GetStringAsync(api + "&action=get_live_categories"));
			foreach (var c in catDoc.RootElement.EnumerateArray())
			{
				string id = c.TryGetProperty("category_id", out var idEl) ? idEl.ToString() : "";
				string name = c.TryGetProperty("category_name", out var nEl) ? nEl.GetString() ?? "" : "";
				if (id.Length > 0) catNames[id] = name;
			}
		}
		catch { }
		using var doc = JsonDocument.Parse(await _http.GetStringAsync(api + "&action=get_live_streams"));
		var channels = new List<ChannelItem>();
		foreach (var el in doc.RootElement.EnumerateArray())
		{
			string name = el.TryGetProperty("name", out var nameEl) ? nameEl.GetString() ?? "" : "";
			string streamId = el.TryGetProperty("stream_id", out var sidEl) ? sidEl.ToString() : "";
			if (name.Length == 0 || streamId.Length == 0) continue;
			string catId = el.TryGetProperty("category_id", out var catEl) ? catEl.ToString() : "";
			channels.Add(new ChannelItem
			{
				Name = name,
				Group = catNames.TryGetValue(catId, out var g) && g.Length > 0 ? g : "Xtream",
				LogoUrl = el.TryGetProperty("stream_icon", out var iconEl) ? iconEl.GetString() ?? "" : "",
				TvgId = el.TryGetProperty("epg_channel_id", out var epgEl) ? epgEl.GetString() ?? "" : "",
				Routes = new List<RouteItem> { new RouteItem { Url = $"{baseUrl}/live/{Uri.EscapeDataString(user)}/{Uri.EscapeDataString(pass)}/{streamId}.ts" } },
			});
		}
		return channels;
	}
	private async Task<string> FetchSubscriptionTextAsync(string source)
	{
		if (File.Exists(source)) return await File.ReadAllTextAsync(source);
		string cleanSource = SplitInlineRouteHeaders(source, out string userAgent, out string referrer);
		if (!Uri.TryCreate(cleanSource, UriKind.Absolute, out Uri uri)
			|| (uri.Scheme != Uri.UriSchemeHttp && uri.Scheme != Uri.UriSchemeHttps))
			throw new InvalidOperationException("订阅地址无效");
		using var request = new HttpRequestMessage(HttpMethod.Get, uri);
		request.Headers.UserAgent.ParseAdd(string.IsNullOrWhiteSpace(userAgent)
			? "Mozilla/5.0 (Windows NT 10.0; Win64; x64) Bulusky" : userAgent);
		request.Headers.Accept.ParseAdd("text/plain, application/json, */*");
		if (!string.IsNullOrWhiteSpace(referrer)
			&& Uri.TryCreate(referrer, UriKind.Absolute, out Uri referrerUri))
			request.Headers.Referrer = referrerUri;
		using HttpResponseMessage response = await _http.SendAsync(request);
		response.EnsureSuccessStatusCode();
		return await response.Content.ReadAsStringAsync();
	}

	// v61/v73: M3U, TXT (group,#genre# + name,url) and JSON (channel
	// arrays / TVBox lives), each source parsed in its own format.
	private static List<ChannelItem> ParseSubscriptionContent(string content, bool mergeDuplicates, Uri? baseUri = null)
	{
		string text = (content ?? "").TrimStart('\uFEFF', ' ', '\r', '\n', '\t');
		if (text.StartsWith("[") || text.StartsWith("{"))
		{
			var json = ParseJsonChannels(text, mergeDuplicates, baseUri);
			if (json.Count > 0) return json;
		}
		if (text.Contains("#EXTINF:", StringComparison.OrdinalIgnoreCase)
			|| text.Contains("#EXTM3U", StringComparison.OrdinalIgnoreCase))
			return ParseM3u(text, mergeDuplicates, baseUri);
		if (text.Contains("#genre#", StringComparison.OrdinalIgnoreCase)
			|| Regex.IsMatch(text, @"^[^#\r\n]+,(?:https?|rtsp|rtmp|udp|rtp)://", RegexOptions.Multiline | RegexOptions.IgnoreCase))
		{
			var txt = ParseTxtChannels(text, mergeDuplicates, baseUri);
			if (txt.Count > 0) return txt;
		}
		return ParseM3u(text, mergeDuplicates, baseUri);
	}

	private static string NormalizeChannelMergeKey(string name)
		=> Regex.Replace(name ?? "", @"(4K|UHD|1080P|FHD|720P|HD|\s|\-|_)", "", RegexOptions.IgnoreCase).ToUpperInvariant();

	private static string CleanHeaderValue(string? value)
		=> (value ?? "").Replace("\r", "").Replace("\n", "").Trim().Trim('"', '\'');

	private static string SplitInlineRouteHeaders(string rawUrl, out string userAgent, out string referrer)
	{
		userAgent = "";
		referrer = "";
		string raw = (rawUrl ?? "").Trim().Trim('"', '\'');
		int pipe = raw.IndexOf('|');
		if (pipe < 0) return raw;
		string url = raw.Substring(0, pipe).Trim();
		string headerPart = raw.Substring(pipe + 1);
		foreach (string pair in headerPart.Split('&'))
		{
			int eq = pair.IndexOf('=');
			if (eq <= 0) continue;
			string key = pair.Substring(0, eq).Trim().ToLowerInvariant();
			string value = pair.Substring(eq + 1).Trim();
			try { value = Uri.UnescapeDataString(value); } catch { }
			value = CleanHeaderValue(value);
			if (key is "user-agent" or "ua" or "http-user-agent") userAgent = value;
			else if (key is "referer" or "referrer" or "http-referrer" or "http-referer") referrer = value;
		}
		return url;
	}

	private static bool IsSupportedStreamScheme(string scheme)
		=> scheme.Equals("http", StringComparison.OrdinalIgnoreCase)
			|| scheme.Equals("https", StringComparison.OrdinalIgnoreCase)
			|| scheme.Equals("rtsp", StringComparison.OrdinalIgnoreCase)
			|| scheme.Equals("rtmp", StringComparison.OrdinalIgnoreCase)
			|| scheme.Equals("rtmps", StringComparison.OrdinalIgnoreCase)
			|| scheme.Equals("udp", StringComparison.OrdinalIgnoreCase)
			|| scheme.Equals("rtp", StringComparison.OrdinalIgnoreCase)
			|| scheme.Equals("mms", StringComparison.OrdinalIgnoreCase)
			|| scheme.Equals("mmsh", StringComparison.OrdinalIgnoreCase);

	private static RouteItem? CreateRouteItem(string rawUrl, string quality, Uri? baseUri,
		string pendingUserAgent = "", string pendingReferrer = "")
	{
		string url = SplitInlineRouteHeaders(rawUrl, out string inlineUserAgent, out string inlineReferrer);
		url = url.Replace(" ", "%20");
		if (url.Length == 0) return null;
		if (!Uri.TryCreate(url, UriKind.Absolute, out Uri uri))
		{
			if (baseUri == null || !(url.Contains('/') || url.Contains('.'))) return null;
			if (!Uri.TryCreate(baseUri, url, out uri)) return null;
		}
		if (!IsSupportedStreamScheme(uri.Scheme)) return null;
		return new RouteItem
		{
			Url = uri.ToString(),
			Quality = quality ?? "",
			UserAgent = CleanHeaderValue(inlineUserAgent.Length > 0 ? inlineUserAgent : pendingUserAgent),
			Referrer = CleanHeaderValue(inlineReferrer.Length > 0 ? inlineReferrer : pendingReferrer),
		};
	}

	private static string RouteIdentity(RouteItem route)
		=> string.Join("\n", route.Url, route.UserAgent, route.Referrer);

	private static string InferRouteQuality(string name)
	{
		if (Regex.IsMatch(name ?? "", "(4K|UHD|2160)", RegexOptions.IgnoreCase)) return "4K";
		if (Regex.IsMatch(name ?? "", "(2K|1440)", RegexOptions.IgnoreCase)) return "2K";
		if (Regex.IsMatch(name ?? "", "(1080|FHD)", RegexOptions.IgnoreCase)) return "1080P";
		return "";
	}

	private static void AddParsedChannel(List<ChannelItem> list, Dictionary<string, ChannelItem> dict,
		string name, string group, string url, string logo, bool mergeDuplicates,
		Uri? baseUri = null, string userAgent = "", string referrer = "")
	{
		name = (name ?? "").Trim();
		if (name.Length == 0) return;
		RouteItem? route = CreateRouteItem(url, InferRouteQuality(name), baseUri, userAgent, referrer);
		if (route == null) return;
		string key = NormalizeChannelMergeKey(name);
		if (mergeDuplicates && dict.TryGetValue(key, out var existing))
		{
			if (!existing.Routes.Any(r => RouteIdentity(r) == RouteIdentity(route)))
				existing.Routes.Add(route);
			if (string.IsNullOrWhiteSpace(existing.LogoUrl) && !string.IsNullOrWhiteSpace(logo)) existing.LogoUrl = logo;
			return;
		}
		var ch = new ChannelItem
		{
			CanonicalKey = key,
			Name = name,
			Group = string.IsNullOrWhiteSpace(group) ? InferGroupFromName(name) : group.Trim(),
			QualityBadge = route.Quality,
			IsPrivacy = Regex.IsMatch((group ?? "") + name, @"(成人|私密|受限|18\+|XXX)", RegexOptions.IgnoreCase),
			LogoUrl = logo ?? "",
		};
		ch.Routes.Add(route);
		list.Add(ch);
		if (mergeDuplicates) dict[key] = ch;
	}

	private static void MergeParsedChannels(List<ChannelItem> target, List<ChannelItem> incoming, bool mergeDuplicates)
	{
		if (!mergeDuplicates)
		{
			target.AddRange(incoming);
			return;
		}
		var dict = new Dictionary<string, ChannelItem>(StringComparer.OrdinalIgnoreCase);
		foreach (ChannelItem channel in target)
		{
			string key = NormalizeChannelMergeKey(channel.Name);
			if (!dict.ContainsKey(key)) dict[key] = channel;
		}
		foreach (ChannelItem channel in incoming)
		{
			string key = NormalizeChannelMergeKey(channel.Name);
			if (!dict.TryGetValue(key, out var existing))
			{
				target.Add(channel);
				dict[key] = channel;
				continue;
			}
			foreach (RouteItem route in channel.Routes)
			{
				if (!existing.Routes.Any(r => RouteIdentity(r) == RouteIdentity(route)))
					existing.Routes.Add(route);
			}
			if (string.IsNullOrWhiteSpace(existing.LogoUrl)) existing.LogoUrl = channel.LogoUrl;
			if (string.IsNullOrWhiteSpace(existing.TvgId)) existing.TvgId = channel.TvgId;
			if (string.IsNullOrWhiteSpace(existing.TvgName)) existing.TvgName = channel.TvgName;
			if (string.IsNullOrWhiteSpace(existing.QualityBadge)) existing.QualityBadge = channel.QualityBadge;
			if ((string.IsNullOrWhiteSpace(existing.Group) || existing.Group == "默认")
				&& !string.IsNullOrWhiteSpace(channel.Group)) existing.Group = channel.Group;
			existing.IsPrivacy |= channel.IsPrivacy;
		}
	}

	private static List<ChannelItem> ParseTxtChannels(string content, bool mergeDuplicates, Uri? baseUri = null)
	{
		var list = new List<ChannelItem>();
		var dict = new Dictionary<string, ChannelItem>(StringComparer.OrdinalIgnoreCase);
		string group = "";
		foreach (var raw in content.Split(new[] { "\r\n", "\n" }, StringSplitOptions.RemoveEmptyEntries))
		{
			string line = raw.Trim();
			if (line.Length == 0) continue;
			if (line.Contains("#genre#", StringComparison.OrdinalIgnoreCase))
			{
				group = line.Split(',')[0].Trim();
				continue;
			}
			Match match = Regex.Match(line, @",(?=(?:https?|rtsp|rtmps?|udp|rtp|mms|mmsh)://|/)", RegexOptions.IgnoreCase);
			if (!match.Success || match.Index <= 0) continue;
			string name = line.Substring(0, match.Index).Trim();
			string urls = line.Substring(match.Index + 1).Trim();
			foreach (var u in urls.Split('#'))
				AddParsedChannel(list, dict, name, group, u, "", mergeDuplicates, baseUri);
		}
		return list;
	}

	private static List<ChannelItem> ParseJsonChannels(string content, bool mergeDuplicates, Uri? baseUri = null)
	{
		var list = new List<ChannelItem>();
		var dict = new Dictionary<string, ChannelItem>(StringComparer.OrdinalIgnoreCase);
		try
		{
			using var doc = System.Text.Json.JsonDocument.Parse(content);
			void Walk(System.Text.Json.JsonElement el, string group)
			{
				if (el.ValueKind == System.Text.Json.JsonValueKind.Array)
				{
					foreach (var item in el.EnumerateArray()) Walk(item, group);
					return;
				}
				if (el.ValueKind != System.Text.Json.JsonValueKind.Object) return;
				string Get(params string[] names)
				{
					foreach (var prop in el.EnumerateObject())
					{
						if (prop.Value.ValueKind != System.Text.Json.JsonValueKind.String) continue;
						if (names.Any(n => string.Equals(prop.Name, n, StringComparison.OrdinalIgnoreCase)))
							return prop.Value.GetString() ?? "";
					}
					return "";
				}
				string GetHeader(params string[] names)
				{
					string direct = Get(names);
					if (direct.Length > 0) return direct;
					foreach (var prop in el.EnumerateObject())
					{
						if (!string.Equals(prop.Name, "headers", StringComparison.OrdinalIgnoreCase)
							|| prop.Value.ValueKind != System.Text.Json.JsonValueKind.Object) continue;
						foreach (var header in prop.Value.EnumerateObject())
						{
							if (header.Value.ValueKind != System.Text.Json.JsonValueKind.String) continue;
							if (names.Any(n => string.Equals(header.Name, n, StringComparison.OrdinalIgnoreCase)))
								return header.Value.GetString() ?? "";
						}
					}
					return "";
				}
				string name = Get("name", "title", "channel", "tvg-name");
				string url = Get("url", "link", "stream", "playUrl", "address");
				string grp = Get("group", "group-title", "category", "type");
				if (name.Length > 0 && url.Length > 0)
				{
					string userAgent = GetHeader("user-agent", "userAgent", "ua", "http-user-agent");
					string referrer = GetHeader("referer", "referrer", "http-referrer", "http-referer");
					foreach (var u in url.Split('#'))
						AddParsedChannel(list, dict, name, grp.Length > 0 ? grp : group, u,
							Get("logo", "tvg-logo", "icon", "pic"), mergeDuplicates, baseUri, userAgent, referrer);
					return;
				}
				foreach (var prop in el.EnumerateObject())
				{
					if (prop.Value.ValueKind == System.Text.Json.JsonValueKind.Array
						|| prop.Value.ValueKind == System.Text.Json.JsonValueKind.Object)
						Walk(prop.Value, name.Length > 0 ? name : group);
				}
			}
			Walk(doc.RootElement, "");
		}
		catch { }
		return list;
	}

	private static List<ChannelItem> ParseM3u(string content, bool mergeDuplicates, Uri? baseUri = null)
	{
		var list = new List<ChannelItem>();
		var dict = new Dictionary<string, ChannelItem>(StringComparer.OrdinalIgnoreCase);
		// An HLS media/master playlist is one stream, not a channel list.
		if (content.Contains("#EXT-X-STREAM-INF", StringComparison.OrdinalIgnoreCase)
			|| content.Contains("#EXT-X-TARGETDURATION", StringComparison.OrdinalIgnoreCase))
			return list;

		string pendingName = "";
		string pendingGroup = "";
		string tvgId = "";
		string tvgName = "";
		string tvgLogo = "";
		string defaultUserAgent = "";
		string defaultReferrer = "";
		string pendingUserAgent = "";
		string pendingReferrer = "";
		bool hasPendingChannel = false;

		foreach (string rawLine in content.Split(new[] { "\r\n", "\n" }, StringSplitOptions.RemoveEmptyEntries))
		{
			string line = rawLine.Trim();
			if (line.Length == 0) continue;
			if (line.StartsWith("#EXTINF:", StringComparison.OrdinalIgnoreCase))
			{
				var attrs = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);
				foreach (Match attr in Regex.Matches(line, "([\\w-]+)\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s,]+))"))
				{
					string value = attr.Groups[2].Success ? attr.Groups[2].Value
						: attr.Groups[3].Success ? attr.Groups[3].Value : attr.Groups[4].Value;
					attrs[attr.Groups[1].Value] = value.Trim();
				}
				int comma = -1;
				bool inQuotes = false;
				for (int i = 0; i < line.Length; i++)
				{
					if (line[i] == '"') inQuotes = !inQuotes;
					else if (line[i] == ',' && !inQuotes) comma = i;
				}
				pendingName = comma >= 0 ? line.Substring(comma + 1).Trim() : "";
				pendingGroup = attrs.TryGetValue("group-title", out string? groupValue) ? groupValue : "";
				tvgId = attrs.TryGetValue("tvg-id", out string? idValue) ? idValue : "";
				tvgName = attrs.TryGetValue("tvg-name", out string? nameValue) ? nameValue : "";
				tvgLogo = attrs.TryGetValue("tvg-logo", out string? logoValue) ? logoValue : "";
				if (baseUri != null && tvgLogo.Length > 0
					&& !Uri.TryCreate(tvgLogo, UriKind.Absolute, out _)
					&& Uri.TryCreate(baseUri, tvgLogo, out Uri logoUri))
					tvgLogo = logoUri.ToString();
				pendingUserAgent = attrs.TryGetValue("http-user-agent", out string? uaValue) ? uaValue
					: attrs.TryGetValue("user-agent", out string? uaValue2) ? uaValue2 : defaultUserAgent;
				pendingReferrer = attrs.TryGetValue("http-referrer", out string? refValue) ? refValue
					: attrs.TryGetValue("referer", out string? refValue2) ? refValue2 : defaultReferrer;
				if (pendingName.Length == 0) pendingName = tvgName;
				hasPendingChannel = true;
				continue;
			}
			if (line.StartsWith("#EXTVLCOPT:", StringComparison.OrdinalIgnoreCase))
			{
				string opt = line.Substring("#EXTVLCOPT:".Length).Trim();
				int eq = opt.IndexOf('=');
				if (eq > 0)
				{
					string optKey = opt.Substring(0, eq).Trim().ToLowerInvariant();
					string value = CleanHeaderValue(opt.Substring(eq + 1));
					if (optKey == "http-user-agent")
					{
						if (hasPendingChannel) pendingUserAgent = value; else defaultUserAgent = value;
					}
					else if (optKey is "http-referrer" or "http-referer")
					{
						if (hasPendingChannel) pendingReferrer = value; else defaultReferrer = value;
					}
				}
				continue;
			}
			if (line.StartsWith("#KODIPROP:", StringComparison.OrdinalIgnoreCase))
			{
				string prop = line.Substring("#KODIPROP:".Length).Trim();
				int eq = prop.IndexOf('=');
				if (eq > 0)
				{
					string propKey = prop.Substring(0, eq).Trim().ToLowerInvariant();
					if (propKey.EndsWith("stream_headers") || propKey.EndsWith("manifest_headers"))
					{
						string headerPart = prop.Substring(eq + 1);
						foreach (string pair in headerPart.Split('&'))
						{
							int pairEq = pair.IndexOf('=');
							if (pairEq <= 0) continue;
							string headerKey = pair.Substring(0, pairEq).Trim().ToLowerInvariant();
							string headerValue = pair.Substring(pairEq + 1).Trim();
							try { headerValue = Uri.UnescapeDataString(headerValue); } catch { }
							headerValue = CleanHeaderValue(headerValue);
							if (headerKey is "user-agent" or "ua")
							{
								if (hasPendingChannel) pendingUserAgent = headerValue; else defaultUserAgent = headerValue;
							}
							else if (headerKey is "referer" or "referrer")
							{
								if (hasPendingChannel) pendingReferrer = headerValue; else defaultReferrer = headerValue;
							}
						}
					}
				}
				continue;
			}
			if (line.StartsWith("#EXTGRP:", StringComparison.OrdinalIgnoreCase))
			{
				string grp = line.Substring("#EXTGRP:".Length).Trim();
				if (grp.Length > 0) pendingGroup = grp;
				continue;
			}
			if (line.StartsWith("#")) continue;

			string channelName = string.IsNullOrWhiteSpace(pendingName) ? "未命名频道" : pendingName;
			string quality = InferRouteQuality(channelName);
			RouteItem? route = CreateRouteItem(line, quality, baseUri, pendingUserAgent, pendingReferrer);
			if (route == null) continue;
			string key = NormalizeChannelMergeKey(channelName);
			bool isPrivacy = Regex.IsMatch(pendingGroup + channelName, @"(成人|私密|受限|18\+|XXX)", RegexOptions.IgnoreCase);
			if (mergeDuplicates && dict.TryGetValue(key, out var existing))
			{
				if (string.IsNullOrWhiteSpace(existing.LogoUrl) && tvgLogo.Length > 0) existing.LogoUrl = tvgLogo;
				if (string.IsNullOrWhiteSpace(existing.TvgId) && tvgId.Length > 0) existing.TvgId = tvgId;
				if (string.IsNullOrWhiteSpace(existing.TvgName) && tvgName.Length > 0) existing.TvgName = tvgName;
				if (string.IsNullOrWhiteSpace(existing.QualityBadge)) existing.QualityBadge = quality;
				existing.IsPrivacy |= isPrivacy;
				if (!existing.Routes.Any(r => RouteIdentity(r) == RouteIdentity(route)))
					existing.Routes.Add(route);
			}
			else
			{
				var channel = new ChannelItem
				{
					CanonicalKey = key,
					Name = channelName,
					Group = string.IsNullOrWhiteSpace(pendingGroup) || pendingGroup == "默认"
						? InferGroupFromName(channelName) : pendingGroup.Trim(),
					QualityBadge = quality,
					IsPrivacy = isPrivacy,
					TvgId = tvgId,
					TvgName = tvgName,
					LogoUrl = tvgLogo,
				};
				channel.Routes.Add(route);
				list.Add(channel);
				if (mergeDuplicates) dict[key] = channel;
			}
			pendingName = "";
			pendingGroup = "";
			tvgId = "";
			tvgName = "";
			tvgLogo = "";
			pendingUserAgent = defaultUserAgent;
			pendingReferrer = defaultReferrer;
			hasPendingChannel = false;
		}
		return list;
	}

	private async void OnAddMountSourceClicked(object sender, RoutedEventArgs e)
	{
		object selectedItem = ((Selector)MountTypeCombo).SelectedItem;
		object obj = ((selectedItem is ComboBoxItem) ? selectedItem : null);
		string type = ((obj == null) ? null : ((ContentControl)obj).Content?.ToString()) ?? "挂载源";
		string addr = NormalizeInputText(MountAddressBox.Text);
		string user = NormalizeInputText(MountUsernameBox.Text);
		string pass = MountPasswordBox.Password ?? "";
		string mountToken = (MountTokenBox?.Password ?? "").Trim();
		string rootPath = NormalizeInputText(MountPathBox?.Text);
		addr = MountUrlWithDefaults(type, addr); // v20 飞牛8005/极空间8021/绿联9443/Emby8096，只填主机时补
		if (BuluskyTV.Windows.Services.CloudDriveService.IsCloudType(type))
		{
			await AddCloudMountAsync(type, addr, user, pass, mountToken, rootPath);
			return;
		}
		if (string.IsNullOrWhiteSpace(addr))
		{
			MountStatusText.Text = "请输入路径或服务器地址";
			return;
		}
		if (type == "本地目录")
		{
			if (!Directory.Exists(addr))
			{
				MountStatusText.Text = "目录不存在，请检查路径";
				return;
			}
			MountStatusText.Text = "正在扫描本地目录 ..."; int count; try { count = await Task.Run(() => Directory.EnumerateFiles(addr, "*.*", SearchOption.AllDirectories).Count((string f) => Regex.IsMatch(Path.GetExtension(f), "^\\.(mp4|mkv|avi|mov|ts|m2ts|flv|wmv|webm|rmvb|iso|strm)$", RegexOptions.IgnoreCase))).WaitAsync(TimeSpan.FromSeconds(15)); } catch (TimeoutException) { MountStatusText.Text = "本地目录扫描超时（15 秒），未登记挂载；请缩小目录后重试"; return; } catch (Exception) { MountStatusText.Text = "本地目录无法访问，请检查路径与权限"; return; }
			CommitMountEntry($"[本地目录] {MaskMountAddress(addr)}（发现 {count} 个视频）", new MountCredential
			{
				Type = "本地目录",
				Url = addr
			});
			MountStatusText.Text = $"本地目录挂载成功，扫描到 {count} 个视频";
			MountAddressBox.Text = "";
			SaveSettingsToDisk();
			return;
		}
		if (type == "SMB")
		{
			string unc = NormalizeSmbUnc(addr);
			if (!TryGetSmbShareRoot(unc, out string shareRoot))
			{
				MountStatusText.Text = "SMB 路径无效，请填 UNC 路径，如 \\\\server\\share\\Movies";
				return;
			}
			try
			{
				((Control)AddMountButton).IsEnabled = false;
				MountStatusText.Text = "正在连接 SMB 共享并枚举视频 ...";
				var cred = new MountCredential { Type = "SMB", Url = unc, Username = user, Password = pass };
				Task<int> countTask = Task.Run(() =>
				{
					int wnet = EnsureSmbSession(cred);
					if (!Directory.Exists(unc))
						throw new IOException(wnet != 0 && wnet != 85
							? $"无法访问该 SMB 共享（连接错误码 {wnet}），请检查共享名与账号密码"
							: "无法访问该 SMB 共享，请检查共享名、账号密码与网络");
					int n = 0;
					var opts = new EnumerationOptions { RecurseSubdirectories = true, IgnoreInaccessible = true };
					foreach (string f in Directory.EnumerateFiles(unc, "*.*", opts))
					{
						if (Regex.IsMatch(Path.GetExtension(f), "^\\.(mp4|mkv|avi|mov|ts|m2ts|flv|wmv|webm|rmvb|iso|strm)$", RegexOptions.IgnoreCase))
						{
							n++;
							if (n > 5000) break;
						}
					}
					return n;
				});
				int count;
				try
				{
					count = await countTask.WaitAsync(TimeSpan.FromSeconds(20));
				}
				catch (TimeoutException)
				{
					MountStatusText.Text = "SMB 连接超时（20 秒），未登记挂载；请检查服务器是否在线与防火墙";
					return;
				}
				string countText = count > 5000 ? "5000+" : count.ToString();
				string authLabel = string.IsNullOrEmpty(user) ? "匿名/现有凭据" : "账号已掩码";
				CommitMountEntry($"[SMB] {MaskMountAddress(unc)}（发现 {countText} 个视频 · {authLabel}）", cred);
				MountStatusText.Text = $"SMB 挂载成功，扫描到 {countText} 个视频";
				MountAddressBox.Text = "";
				MountPasswordBox.Password = "";
				SaveSettingsToDisk();
			}
			catch (Exception ex)
			{
				MountStatusText.Text = "SMB 连接失败：" + SanitizeUiText(ex.Message);
			}
			finally
			{
				((Control)AddMountButton).IsEnabled = true;
			}
			return;
		}
		if (type == "WebDAV")
		{
			string customPath = NormalizeInputText(MountPathBox?.Text);
			if (!TryNormalizeWebDavUrl(addr, customPath, out string normalized, out string urlError))
			{
				MountStatusText.Text = urlError;
				return;
			}
			addr = normalized;
			using var cts = new CancellationTokenSource(TimeSpan.FromSeconds(15));
			try
			{
				((Control)AddMountButton).IsEnabled = false;
				MountStatusText.Text = "正在用 PROPFIND 测试服务器（最长 15 秒）...";
				using var req = new HttpRequestMessage(new HttpMethod("PROPFIND"), addr);
				req.Headers.Add("Depth", "0");
				if (!string.IsNullOrEmpty(user))
				{
					string token = Convert.ToBase64String(Encoding.UTF8.GetBytes(user + ":" + pass));
					req.Headers.Authorization = new AuthenticationHeaderValue("Basic", token);
				}
				using HttpResponseMessage resp = await _http.SendAsync(req, HttpCompletionOption.ResponseHeadersRead, cts.Token);
				if (resp.StatusCode == HttpStatusCode.Unauthorized)
				{
					MountStatusText.Text = "鉴权失败（401）：请检查账号和密码是否正确";
					return;
				}
				int statusCode = (int)resp.StatusCode;
				if (statusCode == 200 || statusCode == 207)
				{
					string authLabel = (string.IsNullOrEmpty(user) ? "匿名" : "账号已掩码");
					CommitMountEntry($"[WebDAV] {MaskMountAddress(addr)}（已连通 · {authLabel}）", new MountCredential { Type = "WebDAV", Url = addr, Username = user, Password = pass });
					MountStatusText.Text = "WebDAV 连通成功";
					MountAddressBox.Text = "";
					MountPasswordBox.Password = "";
					SaveSettingsToDisk();
				}
				else
				{
					MountStatusText.Text = statusCode is 401 or 403 ? "账号密码不正确或无权访问" : statusCode == 404 ? "地址不存在，请检查服务器地址与路径" : "服务器暂时不可用，请稍后重试";
				}
				return;
			}
			catch (OperationCanceledException)
			{
				MountStatusText.Text = "WebDAV 连接超时（15 秒），未登记挂载；请检查服务器地址、端口与网络";
				return;
			}
			catch (HttpRequestException)
			{
				MountStatusText.Text = "WebDAV 无法连接服务器，请检查地址、端口、协议（http/https）与网络";
				return;
			}
			catch (Exception)
			{
				MountStatusText.Text = "WebDAV 连接失败，请检查地址格式与账号密码后重试";
				return;
			}
			finally
			{
				((Control)AddMountButton).IsEnabled = true;
			}
		}
		MountStatusText.Text = type + " 尚未实现，未登记挂载（不假装已接入）";
	}


	private static BuluskyTV.Windows.Services.CloudMountOptions ToCloudOptions(MountCredential cred) => new()
	{
		Type = cred.Type,
		Url = cred.Url,
		Username = cred.Username,
		Password = cred.Password,
		Token = cred.Token,
		RootPath = cred.RootPath,
		VerifyCert = cred.VerifyCert,
		Extra = cred.Extra
	};

	private static void ApplyCloudOptions(MountCredential cred, BuluskyTV.Windows.Services.CloudMountOptions opt)
	{
		cred.Token = opt.Token;
		cred.Extra = opt.Extra;
		cred.RootPath = opt.RootPath;
		if (!string.IsNullOrWhiteSpace(opt.AccountName)) cred.AccountName = opt.AccountName;
		if (!string.IsNullOrWhiteSpace(opt.AvatarUrl)) cred.AvatarUrl = opt.AvatarUrl;
	}

	private async Task AddCloudMountAsync(string type, string addr, string user, string pass, string token, string rootPath)
	{
		var cred = new MountCredential
		{
			Type = type,
			VerifyCert = type != "绿联云" || MountVerifyCertSwitch == null || MountVerifyCertSwitch.IsOn,
			Url = addr,
			Username = user,
			Password = pass,
			Token = token,
			RootPath = rootPath
		};
		// 编辑已有挂载且 Token 框为空时保留原 Token，避免误清
		if (string.IsNullOrEmpty(cred.Token) && !string.IsNullOrEmpty(_editingMountKey) &&
		    _mountCreds.TryGetValue(_editingMountKey, out var oldCred))
		{
			cred.Token = oldCred.Token;
			cred.Extra = oldCred.Extra;
		}
		var opt = ToCloudOptions(cred);
		using var cts = new CancellationTokenSource(TimeSpan.FromSeconds(30));
		try
		{
			((Control)AddMountButton).IsEnabled = false;
			MountStatusText.Text = $"正在真请求 {type} 校验凭据并列目录（最长 30 秒）...";
			var result = await BuluskyTV.Windows.Services.CloudDriveService.TestAsync(_http, opt, cts.Token);
			ApplyCloudOptions(cred, opt);
			string where = string.IsNullOrWhiteSpace(addr) ? "官方 API" : MaskMountAddress(addr);
			CommitMountEntry($"[{type}] {where}（{result.Message}）", cred);
			SaveSettingsToDisk();
			RefreshMediaSourceCombo();
			MountStatusText.Text = $"{type} 挂载成功：{result.Message}。已自动登录本地 Bulusky 档案「{ActiveProfile()?.DisplayName ?? "本地档案"}」，凭据加密保存本机不上传。";
			MountPasswordBox.Password = "";
			if (MountTokenBox != null) MountTokenBox.Password = "";
		}
		catch (OperationCanceledException)
		{
			MountStatusText.Text = $"{type} 连接超时（30 秒），未登记挂载；请检查网络、服务器地址与凭据";
		}
		catch (Exception ex)
		{
			MountStatusText.Text = SanitizeUiText(ex.Message);
		}
		finally
		{
			((Control)AddMountButton).IsEnabled = true;
		}
	}

	private static string NormalizeInputText(string? input, bool keepLines = false)
	{
		if (string.IsNullOrEmpty(input)) return string.Empty;
		var sb = new StringBuilder(input.Length);
		foreach (char c in input)
		{
			if (c == '\u3000' || c == '\u00A0') { sb.Append(' '); continue; }
			if (c >= '\uFF01' && c <= '\uFF5E') { sb.Append((char)(c - 0xFEE0)); continue; }
			if (char.IsControl(c) && c != '\r' && c != '\n' && c != '\t') continue;
			if (c >= '\u200B' && c <= '\u200F') continue;
			if (c == '\uFEFF') continue;
			sb.Append(c);
		}
		string t = sb.ToString();
		return keepLines ? t.Trim() : Regex.Replace(t, @"\s+", "").Trim();
	}

	private static bool TryNormalizeWebDavUrl(string rawAddr, string rawPath, out string normalized, out string error)
	{
		normalized = string.Empty; error = string.Empty;
		string addr = NormalizeInputText(rawAddr);
		addr = addr.Replace("：//", "://").Replace(":\\\\", "://");
		if (Regex.IsMatch(addr, @"^(https?):/{0,2}", RegexOptions.IgnoreCase) && !addr.Contains("://"))
			addr = Regex.Replace(addr, @"^(https?):/{0,2}", "$1://", RegexOptions.IgnoreCase);
		if (!addr.StartsWith("http://", StringComparison.OrdinalIgnoreCase) && !addr.StartsWith("https://", StringComparison.OrdinalIgnoreCase))
			addr = "http://" + addr;
		if (!Uri.TryCreate(addr, UriKind.Absolute, out Uri? uri) || uri == null)
		{ error = "地址格式不正确：请填如 https://example.com:5244/dav"; return false; }
		if (string.IsNullOrWhiteSpace(uri.Host))
		{ error = "地址缺少服务器域名或 IP，请检查冒号与斜杠是否写对"; return false; }
		string host = uri.Host;
		try
		{
			if (host.Any(c => c > 127))
				host = new IdnMapping().GetAscii(host);
		}
		catch
		{ error = "服务器域名含无法识别的字符，请检查域名拼写，不要混入中文标点或空格"; return false; }
		string path = uri.AbsolutePath;
		string customPath = NormalizeInputText(rawPath);
		if (string.IsNullOrWhiteSpace(path) || path == "/")
		{
			if (string.IsNullOrWhiteSpace(customPath)) customPath = "/dav";
			if (!customPath.StartsWith("/")) customPath = "/" + customPath;
			path = customPath;
		}
		string encodedPath = string.Join("/", path.Split('/').Select(seg => seg.Length == 0 ? seg : Uri.EscapeDataString(Uri.UnescapeDataString(seg))));
		var ub = new UriBuilder(uri.Scheme, host, uri.IsDefaultPort ? -1 : uri.Port, encodedPath);
		normalized = ub.Uri.ToString().TrimEnd('/');
		if (string.IsNullOrWhiteSpace(normalized))
		{ error = "地址拼接失败，请检查协议、域名、端口与路径"; return false; }
		return true;
	}

	private static string MaskMountAddress(string addr)
	{
		if (Uri.TryCreate(addr, UriKind.Absolute, out var u) && (u.Scheme == "http" || u.Scheme == "https"))
			return u.Scheme + "://" + u.Host + (u.IsDefaultPort ? "" : ":" + u.Port) + "/***";
		var name = System.IO.Path.GetFileName(addr.TrimEnd('\\', '/'));
		return string.IsNullOrWhiteSpace(name) ? "***" : "***\\" + name;
	}

	private void OnTopNavLiveClicked(object sender, RoutedEventArgs e)
	{
		StopHoverPreview(); // v54
		ExitImmersivePlayback();
		if (_isVodPlayback) RestoreLiveLayout();
		// 解锁后切回直播保留解锁，隐私频道可见；切普通频道时 PlayChannel 自动上锁。
		SettingsOverlayPanel.Visibility = Visibility.Collapsed;
		if (SearchOverlayPanel != null) SearchOverlayPanel.Visibility = Visibility.Collapsed;
		if (MediaBrowserGrid != null) MediaBrowserGrid.Visibility = Visibility.Collapsed;
		HomeWorkspaceGrid.Visibility = Visibility.Visible;
		SetActiveTopTab("live");
		RefreshChannelList(ChannelSearchBox?.Text ?? "");
		_ = EnsureEpgLoadedAsync(); // v53: retry EPG when entering Live
		StartEpgRefreshTimer(); // v53
		UpdateEpgHint(); // v53
		UpdateVideoVisibility();
		ShowLiveIdleIfNeeded(); // v54
		// v71: live page is fullscreen with the left list hidden;
		// click screen or press OK to summon the drawer.
		var liveEntry = (_currentChannel != null && _currentChannel.QualityBadge != "VOD")
			? _currentChannel
			: _visibleChannels.FirstOrDefault();
		if (liveEntry != null)
		{
			EnterLiveFocusMode(liveEntry);
			EnterImmersivePlayback();
		}
	}

	// ===== v24 remote / keyboard navigation =====
	// Arrows/Enter/Space are never intercepted here: XY focus moves between controls,
	// Button activates on Enter/Space, Slider adjusts with Left/Right, ComboBox opens
	// with Enter and picks with arrows natively. Only Escape (back) is handled.
	private void ApplyRemoteFocusVisuals(DependencyObject parent)
	{
		int count = Microsoft.UI.Xaml.Media.VisualTreeHelper.GetChildrenCount(parent);
		for (int i = 0; i < count; i++)
		{
			var child = Microsoft.UI.Xaml.Media.VisualTreeHelper.GetChild(parent, i);
			if (child is Control control)
			{
				control.UseSystemFocusVisuals = true;
				control.FocusVisualPrimaryBrush = new SolidColorBrush(global::Windows.UI.Color.FromArgb(255, 43, 217, 167));
				control.FocusVisualPrimaryThickness = new Thickness(3);
				control.FocusVisualSecondaryBrush = new SolidColorBrush(global::Windows.UI.Color.FromArgb(255, 3, 8, 26));
				control.FocusVisualSecondaryThickness = new Thickness(1);
			}
			ApplyRemoteFocusVisuals(child);
		}
	}

	private void FocusSettingsNav()
	{
		DispatcherQueue.TryEnqueue(() =>
		{
			if (SettingsNavList == null) return;
			int idx = Math.Clamp(((Selector)SettingsNavList).SelectedIndex, 0, 6);
			var item = SettingsNavList.ContainerFromIndex(idx) as Control;
			(item ?? (Control)SettingsNavList).Focus(FocusState.Programmatic);
		});
	}

	private bool IsInMainWindowTree(object? source)
	{
		var node = source as DependencyObject;
		while (node != null)
		{
			if (node == this.Content) return true;
			node = Microsoft.UI.Xaml.Media.VisualTreeHelper.GetParent(node);
		}
		return false;
	}

	private void HandleRemoteBackKey(Microsoft.UI.Xaml.Input.KeyRoutedEventArgs ke)
	{
		if (ke.Key != WinVirtualKey.Escape && ShortcutComboFromEvent(ke) != GetShortcutBinding("back")) return;
		// Open ComboBox dropdown: Escape only closes the dropdown (native), do not leave the page.
		if (ke.OriginalSource is ComboBox combo && combo.IsDropDownOpen) return;
		// ContentDialog / popup: Escape belongs to the dialog, not to page navigation.
		if (!IsInMainWindowTree(ke.OriginalSource)) return;
		GoBack();
		ke.Handled = true;
	}

	// v48: 我的 and 设置 are different pages sharing one panel shell.
	// Mine = profile + devices only (no category nav, no sub-tabs).
	// Settings = the 7 categories; profile no longer lives inside it.
	private bool _mineMode;
	private void ApplyMineMode(bool mine)
	{
		_mineMode = mine;
		if (SettingsNavCard != null) SettingsNavCard.Visibility = mine ? Visibility.Collapsed : Visibility.Visible;
		if (SettingsNavColumn != null) SettingsNavColumn.Width = new GridLength(mine ? 0 : 220);
		if (SettingsSubTabScroll != null) SettingsSubTabScroll.Visibility = mine ? Visibility.Collapsed : Visibility.Visible;
		if (mine)
		{
			foreach (var group in SettingsSubTabs())
				foreach (var t in group)
					if (t.Panel != null) t.Panel.Visibility = Visibility.Collapsed;
			if (PanelProfile != null) PanelProfile.Visibility = Visibility.Visible;
		}
	}

	private void OnToggleSettingsClicked(object sender, RoutedEventArgs e)
	{
		if (_isFullscreen) SetFullscreen(false); // v44: 全屏中进设置先退全屏，不困在无顶栏状态
		ExitImmersivePlayback();
		if (SearchOverlayPanel != null) SearchOverlayPanel.Visibility = Visibility.Collapsed;
		bool wasVisible = SettingsOverlayPanel.Visibility == Visibility.Visible;
		RefreshShortcutRows(); // v51
		if (wasVisible && !_mineMode)
		{
			SettingsOverlayPanel.Visibility = Visibility.Collapsed;
			if (MediaBrowserGrid != null) MediaBrowserGrid.Visibility = Visibility.Collapsed;
			HomeWorkspaceGrid.Visibility = Visibility.Visible;
			SetActiveTopTab("live");
			SyncHiddenPrivacySection();
			UpdateVideoVisibility();
			return;
		}
		// Open settings, or switch from 我的 to 设置 in place.
		ApplyMineMode(false);
		SettingsOverlayPanel.Visibility = Visibility.Visible;
		if (MediaBrowserGrid != null) MediaBrowserGrid.Visibility = Visibility.Collapsed;
		HomeWorkspaceGrid.Visibility = Visibility.Collapsed;
		SetActiveTopTab("settings");
		RefreshSettingsSubTabs();
		SyncHiddenPrivacySection();
		UpdateVideoVisibility();
		FocusSettingsNav();
	}

	private int _settingsSubIndex = 0;
	private (string Label, StackPanel Panel)[][] SettingsSubTabs() => new[]
	{
		new[] { ("播放", PanelPlayback), ("画质与HDR", PanelQualityHdr), ("解码", PanelDecode), ("数据与记录", PanelDataRecords) },
		new[] { ("订阅源", PanelSubscription), ("EPG", PanelEpg), ("线路策略", PanelLineStrategy) },
		new[] { ("文件源", PanelMediaLibrary), ("扫码同步", PanelSync), ("扫描刮削", PanelScanScrape) },
		new[] { ("音轨", PanelDolbyAudio), ("字幕", PanelSubtitle) },
		new[] { ("外观模式", PanelInterface), ("玻璃强度", PanelInterface), ("Logo", PanelLogo) },
		new[] { ("网络", PanelNetwork), ("缓存", PanelCache), ("诊断", PanelDiagnostics), ("快捷键", PanelShortcuts), ("AI接口", PanelAiSettings) },
		new[] { ("更新", PanelUpdate), ("许可证", PanelLicense) },
	};
	private DateTime _settingsCategoryChangedAt = DateTime.MinValue;
	private void OnSettingsCategoryChanged(object sender, SelectionChangedEventArgs e)
	{
		if (PanelQualityHdr == null || SettingsSubTabBar == null) return;
		_settingsCategoryChangedAt = DateTime.UtcNow;
		_settingsSubIndex = 0;
		RefreshSettingsSubTabs();
	}
	// v37: whole-row click reliability. SelectionChanged alone could miss
	// clicks landing on the stretched row area; ItemClick covers the row.
	// Guard against double refresh when both fire for one click.
	private void OnSettingsNavItemClicked(object sender, ItemClickEventArgs e)
	{
		int idx = SettingsNavList.Items.IndexOf(e.ClickedItem);
		if (idx < 0) return;
		if (SettingsNavList.SelectedIndex == idx)
		{
			if ((DateTime.UtcNow - _settingsCategoryChangedAt).TotalMilliseconds < 300) return;
			_settingsSubIndex = 0;
			RefreshSettingsSubTabs();
		}
		else SettingsNavList.SelectedIndex = idx;
	}
	private void RefreshSettingsSubTabs()
	{
		if (_mineMode)
		{
			foreach (var group in SettingsSubTabs())
				foreach (var t in group)
					if (t.Panel != null) t.Panel.Visibility = Visibility.Collapsed;
			if (PanelProfile != null) PanelProfile.Visibility = Visibility.Visible;
			return;
		}
		if (PanelProfile != null) PanelProfile.Visibility = Visibility.Collapsed;
		int cat = Math.Clamp(((Selector)SettingsNavList).SelectedIndex, 0, 6);
		var tabs = SettingsSubTabs()[cat];
		_settingsSubIndex = Math.Clamp(_settingsSubIndex, 0, tabs.Length - 1);
		bool subTabHadFocus = SettingsSubTabBar.Children.OfType<Button>().Any(b => b.FocusState != FocusState.Unfocused);
		Button? selectedSubTabButton = null;
		SettingsSubTabBar.Children.Clear();
		for (int i = 0; i < tabs.Length; i++)
		{
			int idx = i;
			bool sel = i == _settingsSubIndex;
			var btn = new Button
			{
				Content = tabs[i].Label,
				Padding = new Thickness(16, 7, 16, 7),
				Height = 36,
				CornerRadius = new CornerRadius(18),
				BorderThickness = new Thickness(0),
				Background = sel ? (Brush)MakeAuroraBrush() : RefractionGlassBrushResource(),
				Foreground = new SolidColorBrush(sel ? global::Windows.UI.Color.FromArgb(255, 4, 18, 14) : global::Windows.UI.Color.FromArgb(255, 245, 248, 255)),
				FontWeight = sel ? Microsoft.UI.Text.FontWeights.SemiBold : Microsoft.UI.Text.FontWeights.Normal,
			};
			btn.UseSystemFocusVisuals = true;
			btn.FocusVisualPrimaryBrush = new SolidColorBrush(global::Windows.UI.Color.FromArgb(255, 43, 217, 167));
			btn.FocusVisualPrimaryThickness = new Thickness(3);
			if (sel) selectedSubTabButton = btn;
			btn.Click += (_, _) => { _settingsSubIndex = idx; RefreshSettingsSubTabs(); };
			SettingsSubTabBar.Children.Add(btn);
		}
		foreach (var group in SettingsSubTabs())
			foreach (var t in group)
				if (t.Panel != null) t.Panel.Visibility = Visibility.Collapsed;
		var active = tabs[_settingsSubIndex].Panel;
		if (active != null) active.Visibility = Visibility.Visible;
		// v32: 打开网络页时刷新真实网络信息
		if (active == PanelNetwork) RefreshNetworkInfo();
		// v41: entering pages refreshes real status rows / LAN QR
		if (active == PanelLineStrategy) EnsureLanQr();
		if (active == PanelScanScrape) RefreshScanScrapeInfo();
		if (active == PanelCache) RefreshCacheInfo();
		if (active == PanelDiagnostics) RefreshDiagnosticsInfo();
		// v24: tabs sharing one panel scroll to their section instead of doing nothing
		// v41: sync is its own panel now, no shared-panel scroll positioning
		FrameworkElement? scrollTarget = null;
		if (cat == 4 && _settingsSubIndex == 1) scrollTarget = GlassStrengthSection;
		if (scrollTarget != null)
		{
			var target = scrollTarget;
			DispatcherQueue.TryEnqueue(() => target.StartBringIntoView());
		}
		else
		{
			// v36: 面板切换后等布局完成再回顶，避免旧滚动偏移残留把顶部说明切掉半行
			DispatcherQueue.TryEnqueue(() => SettingsScrollViewer?.ChangeView(null, 0, null, true));
		}
		// v36: 更新源状态行随配置如实显示（不显示地址本身）
		if (active == PanelUpdate && UpdateSourceStatusText != null)
			UpdateSourceStatusText.Text = string.IsNullOrWhiteSpace(_settings.UpdateApiUrl) ? "未配置更新源" : "已配置更新源";
		if (subTabHadFocus && selectedSubTabButton != null)
		{
			var focusBtn = selectedSubTabButton;
			DispatcherQueue.TryEnqueue(() => focusBtn.Focus(FocusState.Programmatic));
		}
	}

	// v32: 网络页真实信息——本机 IP/挂载汇总/订阅数/扫码同步端口，不显示任何账号凭据
	private void RefreshNetworkInfo()
	{
		try
		{
			string ip = "未检测到局域网地址";
			try
			{
				ip = System.Net.Dns.GetHostEntry(System.Net.Dns.GetHostName())
					.AddressList.FirstOrDefault(a => a.AddressFamily == System.Net.Sockets.AddressFamily.InterNetwork)?.ToString() ?? ip;
			}
			catch { }
			if (NetworkLocalIpText != null) NetworkLocalIpText.Text = ip;
			if (NetworkMountSummaryText != null)
			{
				if (_mountCreds.Count == 0) NetworkMountSummaryText.Text = "0 个";
				else
				{
					var byType = _mountCreds.Values.GroupBy(c => string.IsNullOrWhiteSpace(c.Type) ? "未知类型" : c.Type)
						.OrderByDescending(g => g.Count())
						.Select(g => $"{g.Key} {g.Count()}");
					NetworkMountSummaryText.Text = $"{_mountCreds.Count} 个（{string.Join("、", byType)}）";
				}
			}
			if (NetworkSubscriptionText != null) NetworkSubscriptionText.Text = $"{_subscriptionSources.Count} 个";
			if (NetworkSyncPortText != null) NetworkSyncPortText.Text = SyncPreferredPort.ToString();
		}
		catch { }
	}
	private void OnRefreshNetworkInfoClicked(object sender, RoutedEventArgs e) => RefreshNetworkInfo();

	// v41: real status rows for scan/cache/diagnostics pages (no fake data)
	private void RefreshScanScrapeInfo()
	{
		try
		{
			if (ScanMountCountText != null) ScanMountCountText.Text = $"{_mountCreds.Count} 个";
			if (ScanCacheCountText != null) ScanCacheCountText.Text = $"{_allCatalogItems.Count} 部";
			if (ScanLastResultText != null)
				ScanLastResultText.Text = _libraryScanning
					? $"正在扫描：已扫 {_scanDirsDone} 个目录，找到 {_scanVideosFound} 个视频，已上墙 {_allCatalogItems.Count} 部"
					: (string.IsNullOrEmpty(_libraryScanSummary) ? "本次启动尚未扫描" : _libraryScanSummary);
		}
		catch { }
	}
	private void RefreshDiagnosticsInfo()
	{
		try
		{
			if (DiagVersionText != null) DiagVersionText.Text = "2.12.39";
			if (DiagMountText != null) DiagMountText.Text = $"{_mountCreds.Count} 个";
			if (DiagSubscriptionText != null) DiagSubscriptionText.Text = $"{_subscriptionSources.Count} 个";
			if (DiagCatalogText != null) DiagCatalogText.Text = $"{_allCatalogItems.Count} 部";
		}
		catch { }
	}
	private async void RefreshCacheInfo()
	{
		try
		{
			if (CacheSizeValueText != null) CacheSizeValueText.Text = "计算中…";
			var (bytes, files) = await Task.Run(() => MeasureCacheFiles());
			if (CacheSizeValueText != null)
				CacheSizeValueText.Text = files == 0 ? "0 MB（无缓存文件）" : $"{bytes / 1024.0 / 1024.0:F2} MB · {files} 个文件";
		}
		catch
		{
			if (CacheSizeValueText != null) CacheSizeValueText.Text = "计算失败";
		}
	}
	private (long bytes, int files) MeasureCacheFiles()
	{
		long bytes = 0; int files = 0;
		string[] dirs = { "QrCache", "PosterCache", "Cache", "Temp", "posters" };
		foreach (string d in dirs)
		{
			string dir = Path.Combine(_dataDir, d);
			if (!Directory.Exists(dir)) continue;
			foreach (string f in Directory.EnumerateFiles(dir, "*", SearchOption.AllDirectories))
			{
				try { bytes += new FileInfo(f).Length; files++; } catch { }
			}
		}
		foreach (string legacyName in new[] { "BuluskyTV_Posters", "BuluskyTV_PosterCache" })
		{
			string posterTmp = Path.Combine(Path.GetTempPath(), legacyName);
			if (Directory.Exists(posterTmp))
				foreach (string f in Directory.EnumerateFiles(posterTmp, "*", SearchOption.AllDirectories))
				{
					try { bytes += new FileInfo(f).Length; files++; } catch { }
				}
		}
		try
		{
			foreach (string f in Directory.EnumerateFiles(_dataDir, "*.tmp"))
			{
				try { bytes += new FileInfo(f).Length; files++; } catch { }
			}
		}
		catch { }
		return (bytes, files);
	}

	// ===== v19 AI 接口（v18 基础上补齐豆包/DeepSeek/ChatGPT/Gemini/Muse 预设）（OpenAI 兼容，Services/AiService.cs）=====
	// 入口：设置→网络与缓存→AI接口；搜索页「AI找片」；影视库 Hero/详情「AI推荐」。
	// 隐私：只发送频道/影视标题与观看历史标题，绝不发送播放地址/账号/Token；受保护内容一律不发送（即使已解锁）。
	private bool _aiUiLoading;
	private CancellationTokenSource? _aiSearchCts;
	private CancellationTokenSource? _aiRecommendCts;

	private BuluskyTV.Windows.Services.AiConfig CurrentAiConfig() => new()
	{
		Enabled = _settings.AiEnabled,
		ProviderIndex = _settings.AiProviderIndex,
		BaseUrl = _settings.AiBaseUrl ?? "",
		ApiKey = _settings.AiApiKey ?? "",
		Model = _settings.AiModel ?? "",
	};

	private bool AiReady(out string reason)
	{
		string? err = BuluskyTV.Windows.Services.AiService.Validate(CurrentAiConfig(), requireEnabled: true);
		reason = err ?? "";
		return err == null;
	}

	private void LoadAiSettingsToUi()
	{
		if (AiProviderCombo == null) return;
		// v19 预设顺序变化：按已存 Base URL 纠正下标，避免老配置选错服务商（地址/模型/Key 本身不动）
		int inferred = BuluskyTV.Windows.Services.AiService.InferProviderIndex(_settings.AiBaseUrl);
		if (inferred >= 0) _settings.AiProviderIndex = inferred;
		_aiUiLoading = true;
		try
		{
			AiEnabledSwitch.IsOn = _settings.AiEnabled;
			((Selector)AiProviderCombo).SelectedIndex = Math.Clamp(_settings.AiProviderIndex, 0, BuluskyTV.Windows.Services.AiService.Presets.Length - 1);
			AiBaseUrlBox.Text = _settings.AiBaseUrl ?? "";
			AiApiKeyBox.Password = _settings.AiApiKey ?? "";
			AiModelBox.Text = _settings.AiModel ?? "";
		}
		finally { _aiUiLoading = false; }
		RefreshAiUiState();
	}

	private void SyncAiSettingsFromUi()
	{
		if (_aiUiLoading || AiProviderCombo == null) return;
		_settings.AiEnabled = AiEnabledSwitch.IsOn;
		_settings.AiProviderIndex = Math.Clamp(((Selector)AiProviderCombo).SelectedIndex, 0, BuluskyTV.Windows.Services.AiService.Presets.Length - 1);
		if (_autoSaveInProgress) return; // v43: auto-save never harvests half-typed AI text fields; explicit AI save button does
		_settings.AiBaseUrl = AiBaseUrlBox.Text?.Trim() ?? "";
		_settings.AiApiKey = AiApiKeyBox.Password ?? "";
		_settings.AiModel = AiModelBox.Text?.Trim() ?? "";
	}

	private void RefreshAiUiState()
	{
		var presets = BuluskyTV.Windows.Services.AiService.Presets;
		int idx = Math.Clamp(_settings.AiProviderIndex, 0, presets.Length - 1);
		if (AiProviderHintText != null) AiProviderHintText.Text = presets[idx].Hint;
		if (AiModelBox != null && presets[idx].ModelPlaceholder.Length > 0) AiModelBox.PlaceholderText = presets[idx].ModelPlaceholder;
		bool ready = AiReady(out string reason);
		string suffix = ready ? "" : "（未配置）";
		if (AiSearchButton != null && _aiSearchCts == null) AiSearchButton.Content = "AI找片" + suffix;
		if (LibraryAiRecommendBtn != null && _aiRecommendCts == null) LibraryAiRecommendBtn.Content = "AI推荐" + suffix;
		if (LibraryDetailAiBtn != null && _aiRecommendCts == null) LibraryDetailAiBtn.Content = "AI推荐" + suffix;
		if (AiStatusText != null && string.IsNullOrWhiteSpace(AiStatusText.Text) || AiStatusText != null && AiStatusText.Text == "尚未配置")
			AiStatusText.Text = ready
				? $"已配置：{presets[idx].Name} · 模型 {_settings.AiModel}，点「测试连接」验证。"
				: reason;
	}

	private void OnAiProviderChanged(object sender, SelectionChangedEventArgs e)
	{
		if (_aiUiLoading || AiProviderCombo == null) return;
		var presets = BuluskyTV.Windows.Services.AiService.Presets;
		int idx = Math.Clamp(((Selector)AiProviderCombo).SelectedIndex, 0, presets.Length - 1);
		_settings.AiProviderIndex = idx;
		// 选预设自动填 Base URL/模型（自定义不覆盖已填内容）
		if (idx < presets.Length - 1)
		{
			AiBaseUrlBox.Text = presets[idx].BaseUrl;
			AiModelBox.Text = presets[idx].Model;
		}
		if (AiProviderHintText != null) AiProviderHintText.Text = presets[idx].Hint;
		if (AiModelBox != null && presets[idx].ModelPlaceholder.Length > 0) AiModelBox.PlaceholderText = presets[idx].ModelPlaceholder;
		SyncAiSettingsFromUi();
		RefreshAiUiState();
	}

	private void OnAiSaveClicked(object sender, RoutedEventArgs e)
	{
		SyncAiSettingsFromUi();
		SaveSettingsToDisk();
		RefreshAiUiState();
		bool ready = AiReady(out string reason);
		AiStatusText.Text = ready
			? "AI 配置已保存（Key 已 DPAPI 加密落盘）。建议点「测试连接」确认可用。"
			: "AI 配置已保存，但还不能用：" + reason;
	}

	private void OnAiClearKeyClicked(object sender, RoutedEventArgs e)
	{
		AiApiKeyBox.Password = "";
		SyncAiSettingsFromUi();
		SaveSettingsToDisk();
		RefreshAiUiState();
		AiStatusText.Text = "API Key 已清除（本机加密存储中一并删除）。";
	}

	private async void OnAiTestClicked(object sender, RoutedEventArgs e)
	{
		SyncAiSettingsFromUi();
		SaveSettingsToDisk(); // 先保存再测，Key 不丢（DPAPI 加密）
		AiTestButton.IsEnabled = false;
		AiStatusText.Text = "正在真发请求测试连接…";
		try
		{
			var result = await BuluskyTV.Windows.Services.AiService.TestConnectionAsync(CurrentAiConfig());
			AiStatusText.Text = result.Message + (result.Ok && !_settings.AiEnabled ? "（记得打开上方启用开关）" : "");
		}
		finally
		{
			AiTestButton.IsEnabled = true;
			RefreshAiUiState();
		}
	}

	private void GoToAiSettings()
	{
		if (SearchOverlayPanel != null) SearchOverlayPanel.Visibility = Visibility.Collapsed;
		if (MediaBrowserGrid != null) MediaBrowserGrid.Visibility = Visibility.Collapsed;
		HomeWorkspaceGrid.Visibility = Visibility.Collapsed;
		ApplyMineMode(false);
		SettingsOverlayPanel.Visibility = Visibility.Visible;
		SetActiveTopTab("settings");
		if (SettingsNavList != null) ((Selector)SettingsNavList).SelectedIndex = 5; // 网络与缓存
		_settingsSubIndex = 4; // AI接口
		RefreshSettingsSubTabs();
		FocusSettingsNav();
		SyncHiddenPrivacySection();
		UpdateVideoVisibility();
	}

	private void OpenSettingsToCategory(int categoryIndex, int subIndex = 0)
	{
		if (_isFullscreen) SetFullscreen(false);
		if (SearchOverlayPanel != null) SearchOverlayPanel.Visibility = Visibility.Collapsed;
		if (MediaBrowserGrid != null) MediaBrowserGrid.Visibility = Visibility.Collapsed;
		HomeWorkspaceGrid.Visibility = Visibility.Collapsed;
		ApplyMineMode(false);
		SettingsOverlayPanel.Visibility = Visibility.Visible;
		SetActiveTopTab("settings");
		if (SettingsNavList != null) ((Selector)SettingsNavList).SelectedIndex = categoryIndex;
		_settingsSubIndex = subIndex;
		RefreshSettingsSubTabs();
		FocusSettingsNav();
		SyncHiddenPrivacySection();
		UpdateVideoVisibility();
	}

	// 受保护内容永不发送给 AI（即使隐私会话已解锁）
	private List<ChannelItem> AiVisibleChannels() =>
		(_allChannels ?? Enumerable.Empty<ChannelItem>())
			.Where(c => c != null && !c.IsPrivacy && !IsProtectedGroupName(c.Group) && !string.IsNullOrWhiteSpace(c.Name))
			.ToList();

	private List<BuluskyTV.Windows.Services.MediaCatalogItem> AiVisibleMedia() =>
		_allCatalogItems
			.Where(i => !string.IsNullOrWhiteSpace(i.Title)
				&& !IsProtectedGroupName(i.Category) && !IsProtectedGroupName(i.FolderPath ?? "") && !IsProtectedGroupName(i.Title))
			.ToList();

	private static List<string> MatchTitles<T>(List<string> aiTitles, List<T> items, Func<T, string> titleOf, int max)
	{
		var picked = new List<string>();
		var used = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
		foreach (string t in aiTitles)
		{
			var hit = items.FirstOrDefault(i => string.Equals(titleOf(i), t, StringComparison.OrdinalIgnoreCase))
				?? items.FirstOrDefault(i => titleOf(i).Contains(t, StringComparison.OrdinalIgnoreCase)
					|| t.Contains(titleOf(i), StringComparison.OrdinalIgnoreCase));
			if (hit == null) continue;
			string title = titleOf(hit);
			if (used.Add(title)) picked.Add(title);
			if (picked.Count >= max) break;
		}
		return picked;
	}

	private async void OnAiSearchClicked(object sender, RoutedEventArgs e)
	{
		if (_aiSearchCts != null) { _aiSearchCts.Cancel(); return; } // 运行中再点=取消
		if (!AiReady(out string reason))
		{
			if (SearchStatusText != null) SearchStatusText.Text = reason;
			GoToAiSettings();
			if (AiStatusText != null) AiStatusText.Text = reason;
			return;
		}
		string query = ChannelSearchBox?.Text?.Trim() ?? "";
		if (query.Length == 0)
		{
			if (SearchStatusText != null) SearchStatusText.Text = "先在顶部搜索框用一句话描述想看什么，如「适合下饭的国产喜剧」或「体育直播频道」，再点 AI找片。";
			ChannelSearchBox?.Focus(FocusState.Programmatic);
			return;
		}
		var channels = AiVisibleChannels();
		var media = AiVisibleMedia();
		if (channels.Count == 0 && media.Count == 0)
		{
			if (SearchStatusText != null) SearchStatusText.Text = "本地还没有频道/影视数据：先导入订阅或挂载影视库并刷新扫描，AI 只能从你库里真实存在的标题里挑。";
			return;
		}
		_aiSearchCts = new CancellationTokenSource();
		if (AiSearchButton != null) AiSearchButton.Content = "取消AI搜索";
		if (SearchStatusText != null) SearchStatusText.Text = "AI 正在从你的频道/影视库标题里挑选…（只发送标题）";
		try
		{
			var channelTitles = channels.Select(c => c.Name).Distinct(StringComparer.OrdinalIgnoreCase).Take(300).ToList();
			var mediaTitles = media.Select(i => i.Title).Distinct(StringComparer.OrdinalIgnoreCase).Take(300).ToList();
			string system = "你是播放器找片助手。只能从用户给出的标题清单中挑选，每行输出一个标题，必须与清单原文完全一致，不要编号、不要解释、不要编造清单外标题。最多20行，没有合适的就输出空。";
			string user = $"我想看：{query}\n\n【直播频道标题】\n{string.Join("\n", channelTitles)}\n\n【影视标题】\n{string.Join("\n", mediaTitles)}";
			var result = await BuluskyTV.Windows.Services.AiService.ChatAsync(
				CurrentAiConfig(), system, user, maxTokens: 600, timeoutSeconds: 60, _aiSearchCts.Token);
			if (!result.Ok)
			{
				if (SearchStatusText != null) SearchStatusText.Text = result.Message;
				return;
			}
			var aiTitles = BuluskyTV.Windows.Services.AiService.ParseTitleLines(result.Text);
			var pickedChannels = MatchTitles(aiTitles, channels, c => c.Name, 20)
				.Select(t => channels.First(c => c.Name == t)).ToList();
			var pickedMedia = MatchTitles(aiTitles, media, i => i.Title, 20)
				.Select(t => media.First(i => i.Title == t)).ToList();
			if (SearchChannelList != null) SearchChannelList.ItemsSource = pickedChannels;
			if (SearchMediaList != null) SearchMediaList.ItemsSource = pickedMedia;
			if (SearchStatusText != null)
				SearchStatusText.Text = pickedChannels.Count + pickedMedia.Count == 0
					? "AI 没在你的库里找到匹配的标题，换个说法再试，或先扩充订阅/影视库。"
					: $"AI 为你挑了频道 {pickedChannels.Count} 个 · 影视 {pickedMedia.Count} 部（均为库内真实标题），点击即可播放。";
		}
		finally
		{
			_aiSearchCts.Dispose();
			_aiSearchCts = null;
			RefreshAiUiState();
		}
	}

	private async void OnAiRecommendClicked(object sender, RoutedEventArgs e)
	{
		if (_aiRecommendCts != null) { _aiRecommendCts.Cancel(); return; }
		if (!AiReady(out string reason))
		{
			ShowCinemaToast(reason);
			GoToAiSettings();
			if (AiStatusText != null) AiStatusText.Text = reason;
			return;
		}
		var media = AiVisibleMedia();
		if (media.Count == 0)
		{
			ShowCinemaToast("影视库还没有数据：先挂载并刷新扫描，AI 只能推荐库内真实存在的片。");
			return;
		}
		var protectedNames = new HashSet<string>(
			(_allChannels ?? Enumerable.Empty<ChannelItem>()).Where(c => c.IsPrivacy || IsProtectedGroupName(c.Group)).Select(c => c.Name),
			StringComparer.OrdinalIgnoreCase);
		var history = _settings.WatchHistory
			.Where(h => !string.IsNullOrWhiteSpace(h) && !protectedNames.Contains(h) && !IsProtectedGroupName(h))
			.Distinct(StringComparer.OrdinalIgnoreCase).Take(30).ToList();
		if (history.Count == 0)
		{
			ShowCinemaToast("还没有观看历史：先看几部片，AI 再按你的口味从库里推荐。");
			return;
		}
		if (LibraryDetailPanel != null) LibraryDetailPanel.Visibility = Visibility.Collapsed;
		if (AiRecommendSection != null) AiRecommendSection.Visibility = Visibility.Visible;
		if (AiRecommendStatusText != null) AiRecommendStatusText.Text = "AI 正在按观看历史从库里挑选…（只发送标题）";
		_aiRecommendCts = new CancellationTokenSource();
		if (LibraryAiRecommendBtn != null) LibraryAiRecommendBtn.Content = "取消AI推荐";
		if (LibraryDetailAiBtn != null) LibraryDetailAiBtn.Content = "取消AI推荐";
		try
		{
			var libraryTitles = media.Select(i => i.Title).Distinct(StringComparer.OrdinalIgnoreCase).Take(300).ToList();
			string system = "你是播放器推荐助手。根据观看历史，从影视库标题清单中挑选最可能喜欢的，每行输出一个标题，必须与清单原文完全一致，不要编号、不要解释、不要编造、不要推荐已看过的。最多12行。";
			string user = $"【观看历史标题】\n{string.Join("\n", history)}\n\n【影视库标题清单】\n{string.Join("\n", libraryTitles)}";
			var result = await BuluskyTV.Windows.Services.AiService.ChatAsync(
				CurrentAiConfig(), system, user, maxTokens: 500, timeoutSeconds: 60, _aiRecommendCts.Token);
			if (!result.Ok)
			{
				if (AiRecommendStatusText != null) AiRecommendStatusText.Text = result.Message;
				return;
			}
			var aiTitles = BuluskyTV.Windows.Services.AiService.ParseTitleLines(result.Text);
			var picked = MatchTitles(aiTitles, media, i => i.Title, 12)
				.Select(t => media.First(i => i.Title == t)).ToList();
			if (AiRecommendRow != null) AiRecommendRow.ItemsSource = picked;
			if (AiRecommendStatusText != null)
				AiRecommendStatusText.Text = picked.Count == 0
					? "AI 没从库里挑出合适的，扩充影视库后再试。"
					: $"按你的观看历史推荐 {picked.Count} 部（均为库内真实影片），点击即可播放。";
		}
		finally
		{
			_aiRecommendCts.Dispose();
			_aiRecommendCts = null;
			RefreshAiUiState();
		}
	}

	private void OnSearchBoxGotFocus(object sender, RoutedEventArgs e)
	{
		if (SearchCapsule != null) { SearchCapsule.BorderBrush = new SolidColorBrush(global::Windows.UI.Color.FromArgb(255, 43, 217, 167)); SearchCapsule.Width = 260; }
		ShowSearchPage();
	}

	private void OnSearchBoxLostFocus(object sender, RoutedEventArgs e)
	{
		if (SearchCapsule != null) { SearchCapsule.BorderBrush = new SolidColorBrush(global::Windows.UI.Color.FromArgb(51, 255, 255, 255)); SearchCapsule.Width = 190; }
	}
	private void ShowSearchPage()
	{
		if (SearchOverlayPanel == null) return;
		_searchOpenedFromLibrary = MediaBrowserGrid?.Visibility == Visibility.Visible;
		if (_isFullscreen) SetFullscreen(false); // v44
		ExitImmersivePlayback();
		SettingsOverlayPanel.Visibility = Visibility.Collapsed;
		if (MediaBrowserGrid != null) MediaBrowserGrid.Visibility = Visibility.Collapsed;
		HomeWorkspaceGrid.Visibility = Visibility.Collapsed;
		SearchOverlayPanel.Visibility = Visibility.Visible;
		RefreshAiUiState();
		UpdateSearchResults(ChannelSearchBox?.Text?.Trim() ?? "");
	}
	private void OnCloseSearchClicked(object sender, RoutedEventArgs e)
	{
		if (SearchOverlayPanel != null) SearchOverlayPanel.Visibility = Visibility.Collapsed;
		if (_searchOpenedFromLibrary && MediaBrowserGrid != null)
		{
			MediaBrowserGrid.Visibility = Visibility.Visible;
			HomeWorkspaceGrid.Visibility = Visibility.Collapsed;
			SetActiveTopTab("library");
		}
		else
		{
			HomeWorkspaceGrid.Visibility = Visibility.Visible;
			SetActiveTopTab(_isVodPlayback ? "library" : "live");
		}
		UpdateVideoVisibility();
		if (_currentChannel != null && _vlcPlayer != null && _vlcPlayer.IsPlaying)
			EnterImmersivePlayback();
	}
	private void UpdateSearchResults(string text)
	{
		if (SearchChannelList == null || SearchMediaList == null) return;
		if (text.Length == 0)
		{
			SearchChannelList.ItemsSource = new List<ChannelItem>();
			SearchMediaList.ItemsSource = new List<BuluskyTV.Windows.Services.MediaCatalogItem>();
			if (SearchStatusText != null) SearchStatusText.Text = _settings.SearchHistory.Count > 0 ? "最近搜索：" + string.Join(" · ", _settings.SearchHistory.Take(5)) : "输入关键词搜索频道与影视";
			return;
		}
		var channelsAll = FilterProtectedChannels(_allChannels ?? Enumerable.Empty<ChannelItem>())
			.Where(c => (c.Name ?? "").Contains(text, StringComparison.OrdinalIgnoreCase) || (c.Group ?? "").Contains(text, StringComparison.OrdinalIgnoreCase) || (c.EpgNow ?? "").Contains(text, StringComparison.OrdinalIgnoreCase)).ToList();
		var mediaAll = _allCatalogItems
			.Where(i => _p01PrivacySessionUnlocked || (!IsProtectedGroupName(i.Category) && !IsProtectedGroupName(i.FolderPath ?? "") && !IsProtectedGroupName(i.Title ?? "")))
			.Where(i => (i.Title ?? "").Contains(text, StringComparison.OrdinalIgnoreCase) || (i.Category ?? "").Contains(text, StringComparison.OrdinalIgnoreCase) || (i.Genre ?? "").Contains(text, StringComparison.OrdinalIgnoreCase) || (i.Year ?? "").Contains(text)).ToList();
		SearchChannelList.ItemsSource = channelsAll.Take(200).ToList();
		SearchMediaList.ItemsSource = mediaAll.Take(200).ToList();
		if (SearchStatusText != null) SearchStatusText.Text = channelsAll.Count == 0 && mediaAll.Count == 0 ? "没有找到，换个关键词试试" : $"频道 {channelsAll.Count} 个 · 影视 {mediaAll.Count} 部" + (channelsAll.Count > 200 || mediaAll.Count > 200 ? "（各显示前 200）" : "");
	}
	private void OnSearchChannelClicked(object sender, ItemClickEventArgs e)
	{
		if (e.ClickedItem is ChannelItem ch) { OnCloseSearchClicked(sender, e); PlayChannel(ch); }
	}
	private void OnSearchMediaClicked(object sender, ItemClickEventArgs e)
	{
		if (e.ClickedItem is BuluskyTV.Windows.Services.MediaCatalogItem item)
		{
			if (SearchOverlayPanel != null) SearchOverlayPanel.Visibility = Visibility.Collapsed;
			if (MediaBrowserGrid != null) MediaBrowserGrid.Visibility = Visibility.Visible;
			ShowLibraryDetail(item);
		}
	}
	private void OnSearchBoxTextChanged(object sender, TextChangedEventArgs e)
	{
		if (_clearingSearchForPlayback) return;
		string text = ChannelSearchBox.Text?.Trim() ?? "";
		if (SearchOverlayPanel != null && SearchOverlayPanel.Visibility == Visibility.Visible) UpdateSearchResults(text);
		if (text.Length >= 2 && !_settings.SearchHistory.Contains(text))
		{
			_settings.SearchHistory.Insert(0, text);
			RefreshHistoryCounts();
            
                
		}
		RefreshChannelList(text);
	}

	private void OnChannelSelectionChanged(object sender, SelectionChangedEventArgs e)
	{
		if (!_syncingChannelSelection && ((Selector)ChannelListView).SelectedItem is ChannelItem channel && channel != _currentChannel)
		{
			// v45 focus preview: dwell 600ms before switching, rapid moves reset
			_pendingPreviewChannel = channel;
			_channelPreviewTimer ??= new DispatcherTimer { Interval = TimeSpan.FromMilliseconds(600) };
			_channelPreviewTimer.Tick -= OnChannelPreviewTimerTick;
			_channelPreviewTimer.Tick += OnChannelPreviewTimerTick;
			_channelPreviewTimer.Stop();
			_channelPreviewTimer.Start();
		}
		DispatcherQueue.TryEnqueue(RefreshLiveSelectionVisuals);
	}
	private void OnChannelPreviewTimerTick(object? sender, object e)
	{
		_channelPreviewTimer?.Stop();
		var ch = _pendingPreviewChannel;
		_pendingPreviewChannel = null;
		if (ch != null && ch != _currentChannel && HomeWorkspaceGrid?.Visibility == Visibility.Visible) PlayChannel(ch);
	}
	private void OnChannelItemClicked(object sender, ItemClickEventArgs e)
	{
		_channelPreviewTimer?.Stop();
		_pendingPreviewChannel = null;
		if (e.ClickedItem is ChannelItem channel) PlayChannel(channel);
	}
	private void OnLiveEmptyGoSubscriptionClicked(object sender, RoutedEventArgs e)
	{
		OpenSettingsToCategory(1);
	}

	private void OnPlaybackRateChanged(object sender, SelectionChangedEventArgs e)
	{
		ComboBox playbackRateCombo = PlaybackRateCombo;
		object obj = ((playbackRateCombo != null) ? ((Selector)playbackRateCombo).SelectedItem : null);
		ComboBoxItem val = (ComboBoxItem)((obj is ComboBoxItem) ? obj : null);
		if (val != null && double.TryParse(((FrameworkElement)val).Tag?.ToString(), out var result))
		{
			_settings.PlaybackRate = result;
			MediaPlayer? vlcPlayer = _vlcPlayer;
			if (vlcPlayer != null)
			{
				vlcPlayer.SetRate((float)result);
			}
			ScheduleAutoSave(rebuild: false); // v43
		}
	}

	private async System.Threading.Tasks.Task<bool> ConfirmClearAsync(string title, string content, string primaryText = "确认清除")
	{
		var dlg = new ContentDialog { Title = title, Content = content, PrimaryButtonText = primaryText, CloseButtonText = "取消", DefaultButton = ContentDialogButton.Close, XamlRoot = this.Content.XamlRoot };
		return await dlg.ShowAsync() == ContentDialogResult.Primary;
	}

	private async void OnClearWatchHistoryClicked(object sender, RoutedEventArgs e)
	{
		int n = _settings.WatchHistory.Count;
		if (!await ConfirmClearAsync("清空观看历史", $"将清除 {n} 条观看历史，确定吗？")) return;
		_settings.WatchHistory.Clear();
		RefreshHistoryCounts(); SaveSettingsToDisk(); RefreshMinePage();
		if (DataRecordsResultText != null) DataRecordsResultText.Text = $"已清空观看历史 {n} 条，当前 0 条";
	}

	private async void OnClearSearchHistoryClicked(object sender, RoutedEventArgs e)
	{
		int n = _settings.SearchHistory.Count;
		if (!await ConfirmClearAsync("清空搜索记录", $"将清除 {n} 条搜索记录，确定吗？")) return;
		_settings.SearchHistory.Clear();
		RefreshHistoryCounts(); SaveSettingsToDisk();
		if (DataRecordsResultText != null) DataRecordsResultText.Text = $"已清空搜索记录 {n} 条，当前 0 条";
	}

	private (long bytes, int files) ClearCacheFiles()
	{
		long bytes = 0; int files = 0;
		string[] dirs = { "QrCache", "PosterCache", "Cache", "Temp", "posters" };
		foreach (string d in dirs)
		{
			string dir = Path.Combine(_dataDir, d);
			if (!Directory.Exists(dir)) continue;
			foreach (string f in Directory.EnumerateFiles(dir, "*", SearchOption.AllDirectories))
			{
				try { bytes += new FileInfo(f).Length; File.Delete(f); files++; } catch { }
			}
		}
		// v35: new poster cache is _dataDir/PosterCache (in dirs above);
		// also clear both legacy Temp poster dirs.
		foreach (string legacyName in new[] { "BuluskyTV_Posters", "BuluskyTV_PosterCache" })
		{
			string posterTmp = Path.Combine(Path.GetTempPath(), legacyName);
			if (Directory.Exists(posterTmp)) foreach (string f in Directory.EnumerateFiles(posterTmp, "*", SearchOption.AllDirectories)) { try { bytes += new FileInfo(f).Length; File.Delete(f); files++; } catch { } }
		}
		foreach (string f in Directory.EnumerateFiles(_dataDir, "*.tmp"))
		{
			try { bytes += new FileInfo(f).Length; File.Delete(f); files++; } catch { }
		}
		return (bytes, files);
	}

	private async void OnClearCacheClicked(object sender, RoutedEventArgs e)
	{
		if (!await ConfirmClearAsync("清除缓存", "将清除海报、二维码与临时缓存，不动配置、挂载与订阅，确定吗？")) return;
		var (bytes, files) = await System.Threading.Tasks.Task.Run(() => ClearCacheFiles());
		string msg = $"已清除缓存 {files} 个文件，释放 {bytes / 1024.0 / 1024.0:F2} MB";
		ShowAutoSaveToast(msg);
		if (CacheResultText != null) CacheResultText.Text = msg;
		if (CacheSizeText != null) CacheSizeText.Text = msg;
		if (CacheSizeValueText != null) CacheSizeValueText.Text = "0 MB（无缓存文件）";
		if (DataRecordsResultText != null) DataRecordsResultText.Text = msg;
		if (ScanScrapeStatusText != null) ScanScrapeStatusText.Text = msg;
	}

	private async void OnClearSearchClicked(object sender, RoutedEventArgs e)
	{
		int n = _settings.SearchHistory.Count;
		if (!await ConfirmClearAsync("清除搜索", $"将清空搜索输入、结果与 {n} 条搜索历史，确定吗？")) return;
		if (ChannelSearchBox != null) ChannelSearchBox.Text = "";
		if (SearchChannelList != null) SearchChannelList.ItemsSource = null;
		if (SearchMediaList != null) SearchMediaList.ItemsSource = null;
		_settings.SearchHistory.Clear();
		RefreshHistoryCounts(); SaveSettingsToDisk();
		if (SearchStatusText != null) SearchStatusText.Text = $"已清除搜索与 {n} 条搜索历史";
	}

	private void OnDolbyQuickToggled(object sender, RoutedEventArgs e)
	{
		bool valueOrDefault = TopDolbyQuickToggle.IsChecked == true;
		if (DolbyEnableSwitch != (ToggleSwitch)null && DolbyEnableSwitch.IsOn != valueOrDefault)
		{
			_syncingDolbySwitch = true;
			try { DolbyEnableSwitch.IsOn = valueOrDefault; } finally { _syncingDolbySwitch = false; }
		}
		_settings.DolbyEnabled = valueOrDefault;
		if (_loadingSettings) return; // v30 加载赋值触发的事件不保存、不重建（根因修复）
		SaveSettingsToDisk();
		RebuildVlc();
	}

	private void OnDolbySwitchToggled(object sender, RoutedEventArgs e)
	{
		bool isOn = DolbyEnableSwitch.IsOn;
		if (TopDolbyQuickToggle != (ToggleButton)null && TopDolbyQuickToggle.IsChecked != isOn)
		{
			_syncingDolbySwitch = true;
			try { TopDolbyQuickToggle.IsChecked = isOn; } finally { _syncingDolbySwitch = false; }
		}
		_settings.DolbyEnabled = isOn;
		if (!_syncingDolbySwitch) ScheduleAutoSave(rebuild: true); // v43
	}

	private void OnHdrNitsChanged(object sender, Microsoft.UI.Xaml.Controls.Primitives.RangeBaseValueChangedEventArgs e)
	{
		if (HdrNitsValueText != (TextBlock)null)
		{
			HdrNitsValueText.Text = $"{(int)e.NewValue} nits";
		}
		ScheduleAutoSave(rebuild: false); // v43
	}

	private void OnBufferSecondsChanged(object sender, Microsoft.UI.Xaml.Controls.Primitives.RangeBaseValueChangedEventArgs e)
	{
		if (BufferSecondsLabel != (TextBlock)null)
		{
			BufferSecondsLabel.Text = $"{(int)e.NewValue} 秒";
		}
		ScheduleAutoSave(rebuild: true); // v43: buffer is a LibVLC startup option
	}

	private void OnRedetectDisplayClicked(object sender, RoutedEventArgs e)
	{
		UpdateDisplayCapabilities();
		ShowAutoSaveToast("已重新检测桌面分辨率与 DPI");
	}

	// v43: settings auto-save. Toggle/Combo/Slider/Radio changes debounce 500ms,
	// then persist via the existing SaveSettingsToDisk (which reads control values).
	// Decode/buffer/passthrough items also rebuild LibVLC and resume playback,
	// exactly what the old global save button did. Load-time events never schedule.
	private void WireAutoSaveSettings()
	{
		// rebuild group: LibVLC startup options
		HardwareDecodeSwitch.Toggled += (_, _) => ScheduleAutoSave(rebuild: true);
		DecodeModeRadios.SelectionChanged += (_, _) => ScheduleAutoSave(rebuild: true);
		LowLatencySwitch.Toggled += (_, _) => ScheduleAutoSave(rebuild: true);
		AudioPassthroughCombo.SelectionChanged += (_, _) => ScheduleAutoSave(rebuild: true);
		// save-only group (Buffer/HdrNits/Dolby/rate/appearance/glass schedule in their own handlers)
		RenderBackendCombo.SelectionChanged += (_, _) => ScheduleAutoSave(rebuild: false);
		HdrModeCombo.SelectionChanged += (_, _) => ScheduleAutoSave(rebuild: false);
		DvPolicyCombo.SelectionChanged += (_, _) => ScheduleAutoSave(rebuild: false);
		ImmersiveModeSwitch.Toggled += (_, _) => ScheduleAutoSave(rebuild: false);
		AutoSkipIntroSwitch.Toggled += (_, _) => ScheduleAutoSave(rebuild: false);
		AutoNextEpisodeSwitch.Toggled += (_, _) => ScheduleAutoSave(rebuild: false);
		if (HoverPreviewSwitch != null) HoverPreviewSwitch.Toggled += (_, _) => { if (!HoverPreviewSwitch.IsOn) StopHoverPreview(); ScheduleAutoSave(rebuild: false); };
		AiEnabledSwitch.Toggled += (_, _) => ScheduleAutoSave(rebuild: false);
		AiProviderCombo.SelectionChanged += (_, _) => ScheduleAutoSave(rebuild: false);
		MergeChannelsSwitch.Toggled += (_, _) => ScheduleAutoSave(rebuild: false);
			SubAutoUpdateSwitch.Toggled += (_, _) => ScheduleAutoSave(rebuild: false);
			SubUpdateIntervalCombo.SelectionChanged += (_, _) => ScheduleAutoSave(rebuild: false);
		AutoFailoverSwitch.Toggled += (_, _) => ScheduleAutoSave(rebuild: false);
			AutoPruneSwitch.Toggled += (_, _) => ScheduleAutoSave(rebuild: false);
		AutoHideTopBarSwitch.Toggled += (_, _) => ScheduleAutoSave(rebuild: false);
		AutoHideLeftBarSwitch.Toggled += (_, _) => ScheduleAutoSave(rebuild: false);
	}

	private void ScheduleAutoSave(bool rebuild)
	{
		if (_loadingSettings || _resettingSettings) return; // v30 lesson: load-time events never save
		_autoSaveNeedsRebuild |= rebuild;
		_autoSaveTimer ??= new DispatcherTimer { Interval = TimeSpan.FromMilliseconds(500) };
		_autoSaveTimer.Tick -= OnAutoSaveTimerTick;
		_autoSaveTimer.Tick += OnAutoSaveTimerTick;
		_autoSaveTimer.Stop();
		_autoSaveTimer.Start();
	}

	private void OnAutoSaveTimerTick(object? sender, object e)
	{
		_autoSaveTimer?.Stop();
		bool rebuild = _autoSaveNeedsRebuild;
		_autoSaveNeedsRebuild = false;
		_autoSaveInProgress = true;
		bool ok;
		try { ok = SaveSettingsToDisk(); }
		finally { _autoSaveInProgress = false; }
		if (!ok) { ShowAutoSaveToast("自动保存失败，请检查磁盘后重试"); return; }
		if (rebuild)
		{
			RebuildVlc();
			if (_currentChannel != null) PlayChannel(_currentChannel, _currentRouteIndex);
			ShowAutoSaveToast("已自动保存，播放器已重建");
		}
		else ShowAutoSaveToast("已自动保存");
	}

	private void ShowAutoSaveToast(string msg)
	{
		try
		{
			if (AutoSaveToast == null || AutoSaveToastText == null) return;
			AutoSaveToastText.Text = msg;
			AutoSaveToast.Visibility = Visibility.Visible;
			_autoSaveToastTimer ??= new DispatcherTimer { Interval = TimeSpan.FromSeconds(2) };
			_autoSaveToastTimer.Tick -= OnAutoSaveToastTimerTick;
			_autoSaveToastTimer.Tick += OnAutoSaveToastTimerTick;
			_autoSaveToastTimer.Stop();
			_autoSaveToastTimer.Start();
		}
		catch { }
	}

	private void OnAutoSaveToastTimerTick(object? sender, object e)
	{
		_autoSaveToastTimer?.Stop();
		if (AutoSaveToast != null) AutoSaveToast.Visibility = Visibility.Collapsed;
	}

	// v43: restore defaults lives in About -> Version page, with confirmation.
	// Mounts/subscriptions survive via the in-memory collections; the reset save
	// bypasses UI reads so defaults are not overwritten by old control values.
	private async void OnResetSettingsClicked(object sender, RoutedEventArgs e)
	{
		if (!await ConfirmClearAsync("恢复默认设置", "播放、画质、外观等设置将恢复默认值，并清除观看/搜索历史、AI 配置与隐私密码。已挂载影视库、订阅源、本地档案、登录设备、节目单地址与频道整理结果保留，确定吗？", "确认恢复")) return;
		var keepProfiles = _settings.Profiles; var keepDevices = _settings.Devices; var keepTomb = _settings.RemovedDevices;
		var keepEpg = _settings.EpgUrl; var keepUpdate = _settings.UpdateApiUrl;
		var keepOrganized = _settings.ChannelOrganized; var keepOverrides = _settings.ChannelGroupOverrides;
		var keepLocalDevice = _settings.LocalDeviceId; var keepMainDevice = _settings.MainDeviceId; var keepActiveProfile = _settings.ActiveProfileId;
		_settings = new AppSettings();
		_settings.Profiles = keepProfiles; _settings.Devices = keepDevices; _settings.RemovedDevices = keepTomb;
		_settings.EpgUrl = keepEpg; _settings.UpdateApiUrl = keepUpdate;
		_settings.ChannelOrganized = keepOrganized; _settings.ChannelGroupOverrides = keepOverrides;
		_settings.LocalDeviceId = keepLocalDevice; _settings.MainDeviceId = keepMainDevice; _settings.ActiveProfileId = keepActiveProfile;
		_autoHideTopBar = false; _autoHideLeftBar = false;
		_resettingSettings = true;
		bool ok;
		try { ok = SaveSettingsToDisk(); }
		finally { _resettingSettings = false; }
		LoadSettingsFromDisk();
		_p01PrivacyPinHash = _settings.PrivacyPinHash;
		_glassOpacityPercent = Math.Clamp(_settings.GlassStrengthPercent, 25, 100);
		ApplyGlassOpacity(_glassOpacityPercent);
		ApplyAppearanceMode();
		RebuildVlc();
		if (_currentChannel != null) PlayChannel(_currentChannel, _currentRouteIndex);
		ShowAutoSaveToast(ok ? "已恢复默认设置并重建播放器" : "恢复默认保存失败，请检查磁盘后重试");
	}

	// v84: real OTA. Default source is GitHub Releases of tomashale/BuluskyTV;
	// a custom UpdateApiUrl may return either GitHub release JSON or a plain
	// manifest {version,url,sha256,notes}. Download is SHA-256 verified when a
	// digest is provided, staged under LocalAppData, then a PowerShell updater
	// waits for exit, backs up the app folder, copies the new build over it
	// (config in LocalAppData is untouched) and relaunches.
	private async void OnCheckUpdateClicked(object sender, RoutedEventArgs e)
	{
		void Status(string t) { if (UpdateStatusText != null) UpdateStatusText.Text = t; }
		try
		{
			Status("正在检查更新...");
			string api = string.IsNullOrWhiteSpace(_settings.UpdateApiUrl)
				? "https://api.github.com/repos/tomashale/BuluskyTV/releases/latest"
				: _settings.UpdateApiUrl.Trim();
			using var req = new HttpRequestMessage(HttpMethod.Get, api);
			req.Headers.UserAgent.ParseAdd("BuluskyTV-Updater");
			req.Headers.Accept.ParseAdd("application/vnd.github+json, application/json");
			using var resp = await _http.SendAsync(req);
			if (resp.StatusCode == System.Net.HttpStatusCode.NotFound) { Status("暂无已发布的版本（GitHub Releases 为空）。"); return; }
			resp.EnsureSuccessStatusCode();
			string json = await resp.Content.ReadAsStringAsync();
			using var doc = JsonDocument.Parse(json);
			var root = doc.RootElement;
			string version = "", url = "", sha = "", notes = "";
			long assetSize = 0;
			if (root.TryGetProperty("tag_name", out var tagEl))
			{
				// v20: only a formal release counts; drafts/prereleases are
				// reported as "no formal version", never offered as updates.
				bool isDraft = root.TryGetProperty("draft", out var draftEl) && draftEl.ValueKind == JsonValueKind.True;
				bool isPrerelease = root.TryGetProperty("prerelease", out var preEl) && preEl.ValueKind == JsonValueKind.True;
				if (isDraft || isPrerelease) { Status("暂无正式版（最新发布为草稿/预发布，不作为在线更新）。"); return; }
				version = (tagEl.GetString() ?? "").Trim().TrimStart('v', 'V');
				notes = root.TryGetProperty("body", out var bodyEl) ? bodyEl.GetString() ?? "" : "";
				if (root.TryGetProperty("assets", out var assetsEl))
				{
					// Match this machine's architecture; exclude other OSes.
					string arch = System.Runtime.InteropServices.RuntimeInformation.OSArchitecture
						== System.Runtime.InteropServices.Architecture.Arm64 ? "arm64" : "x64";
					int bestScore = -1;
					foreach (var a in assetsEl.EnumerateArray())
					{
						string name = a.TryGetProperty("name", out var nEl) ? nEl.GetString() ?? "" : "";
						string lower = name.ToLowerInvariant();
						if (!lower.EndsWith(".zip")) continue;
						if (lower.Contains("darwin") || lower.Contains("macos") || lower.Contains("linux")
						    || lower.Contains("android") || lower.Contains("tvos") || lower.Contains("ios")) continue;
						bool isWindows = lower.Contains("windows") || lower.Contains("win-x64")
						    || lower.Contains("win-arm64") || lower.Contains("win64");
						if (!isWindows) continue;
						int score = lower.Contains(arch) ? 2
						    : (lower.Contains("x64") || lower.Contains("arm64") || lower.Contains("x86")) ? 0 : 1;
						if (score <= bestScore) continue;
						bestScore = score;
						url = a.TryGetProperty("browser_download_url", out var uEl) ? uEl.GetString() ?? "" : "";
						string digest = a.TryGetProperty("digest", out var dEl) ? dEl.GetString() ?? "" : "";
						sha = digest.StartsWith("sha256:", StringComparison.OrdinalIgnoreCase) ? digest.Substring(7) : digest;
						assetSize = a.TryGetProperty("size", out var sizeEl) && sizeEl.TryGetInt64(out long sz) ? sz : 0;
					}
					if (bestScore == 0) { url = ""; sha = ""; assetSize = 0; } // only wrong-arch packages
				}
			}
			else
			{
				version = root.TryGetProperty("version", out var vEl) ? (vEl.GetString() ?? "").Trim().TrimStart('v', 'V') : "";
				url = root.TryGetProperty("url", out var uEl2) ? uEl2.GetString() ?? "" : "";
				sha = root.TryGetProperty("sha256", out var sEl) ? sEl.GetString() ?? "" : "";
				notes = root.TryGetProperty("notes", out var nEl2) ? nEl2.GetString() ?? "" : "";
			}
			// Unified version compare incl. -fixNN segment (e.g. 2.12.39-fix84 < 2.12.39-fix85).
			static (int, int, int, int) ParseVer(string v)
			{
				v = v.Trim().TrimStart('v', 'V');
				var fix = 0;
				var dash = v.IndexOf('-');
				if (dash >= 0)
				{
					var m = System.Text.RegularExpressions.Regex.Match(v.Substring(dash), @"fix(\d+)");
					if (m.Success) fix = int.Parse(m.Groups[1].Value);
					v = v.Substring(0, dash);
				}
				var parts = v.Split('.');
				int P(int i) => i < parts.Length && int.TryParse(parts[i], out var n) ? n : 0;
				return (P(0), P(1), P(2), fix);
			}
			var infoVer = System.Reflection.Assembly.GetExecutingAssembly()
				.GetCustomAttributes(typeof(System.Reflection.AssemblyInformationalVersionAttribute), false)
				.OfType<System.Reflection.AssemblyInformationalVersionAttribute>().FirstOrDefault()?.InformationalVersion ?? "0.0.0";
			if (string.IsNullOrWhiteSpace(version)) { Status("未获取到正式版信息（更新源没有返回版本号）。"); return; }
			var currentVer = ParseVer(infoVer.Split('+')[0]);
			var latestVer = ParseVer(version);
			if (latestVer.CompareTo(currentVer) <= 0) { Status($"已是最新版本（当前 {infoVer.Split('+')[0]}）。"); return; }
			if (string.IsNullOrWhiteSpace(url) || !url.StartsWith("https://", StringComparison.OrdinalIgnoreCase)) { Status($"发现新版 {version}，但没有可用的 Windows 安装包。"); return; }
			var dialog = new ContentDialog
			{
				Title = $"发现新版 {version}",
				Content = (string.IsNullOrWhiteSpace(notes) ? "下载并安装？配置、订阅和挂载记录会保留（存于本机应用数据目录，不随程序覆盖）。"
					: notes.Substring(0, Math.Min(600, notes.Length)))
					+ (string.IsNullOrWhiteSpace(sha) ? "\n注意：该更新源未提供 SHA-256，下载后只能核对文件大小，无法做完整性校验。" : ""),
				PrimaryButtonText = "下载并安装",
				CloseButtonText = "稍后",
				XamlRoot = ((FrameworkElement)this.Content).XamlRoot,
			};
			if (await dialog.ShowAsync() != ContentDialogResult.Primary) { Status($"发现新版 {version}，已取消安装。"); return; }
			string updateDir = Path.Combine(_dataDir, "updates");
			Directory.CreateDirectory(updateDir);
			string zipPath = Path.Combine(updateDir, $"BuluskyTV-{version}.zip");
			Status($"正在下载 {version}...");
			// Dedicated client: the shared 15s timeout would kill any real
			// package download. Progress is reported from bytes received.
			using var dlHttp = new HttpClient { Timeout = TimeSpan.FromMinutes(30) };
			using (var dlReq = new HttpRequestMessage(HttpMethod.Get, url))
			{
				dlReq.Headers.UserAgent.ParseAdd("BuluskyTV-Updater");
				using var dlResp = await dlHttp.SendAsync(dlReq, HttpCompletionOption.ResponseHeadersRead);
				dlResp.EnsureSuccessStatusCode();
				long total = dlResp.Content.Headers.ContentLength ?? assetSize;
				await using var input = await dlResp.Content.ReadAsStreamAsync();
				await using var fs = File.Create(zipPath);
				var buffer = new byte[81920];
				long received = 0; int read; var lastReport = DateTime.UtcNow;
				while ((read = await input.ReadAsync(buffer)) > 0)
				{
					await fs.WriteAsync(buffer.AsMemory(0, read));
					received += read;
					if ((DateTime.UtcNow - lastReport).TotalMilliseconds >= 500)
					{
						lastReport = DateTime.UtcNow;
						Status(total > 0
							? $"正在下载 {version}… {received * 100 / total}%（{received / 1048576.0:0.0} / {total / 1048576.0:0.0} MB）"
							: $"正在下载 {version}… {received / 1048576.0:0.0} MB");
					}
				}
			}
			if (assetSize > 0 && new FileInfo(zipPath).Length != assetSize)
			{ Status("下载文件大小与发布记录不一致，已取消安装。"); return; }
			if (!string.IsNullOrWhiteSpace(sha))
			{
				Status("正在校验 SHA-256…");
				string actual;
				using (var hashStream = File.OpenRead(zipPath))
					actual = Convert.ToHexString(await System.Security.Cryptography.SHA256.HashDataAsync(hashStream));
				if (!string.Equals(actual, sha.Trim(), StringComparison.OrdinalIgnoreCase)) { Status("下载文件 SHA-256 校验失败，已取消安装。"); return; }
				Status("SHA-256 校验通过，正在准备安装…");
			}
			else Status("该更新源未提供 SHA-256，已核对文件大小，正在准备安装…");
			string staging = Path.Combine(updateDir, "staging");
			if (Directory.Exists(staging)) Directory.Delete(staging, true);
			ZipFile.ExtractToDirectory(zipPath, staging);
			string? exeDir = Directory.EnumerateFiles(staging, "BuluskyTV.Windows.exe", SearchOption.AllDirectories)
				.Select(Path.GetDirectoryName).FirstOrDefault();
			if (exeDir == null) { Status("安装包里没有找到 BuluskyTV.Windows.exe，已取消。"); return; }
			string appDir = AppContext.BaseDirectory.TrimEnd('\\');
			string backup = Path.Combine(updateDir, "backup-" + DateTime.Now.ToString("yyyyMMddHHmmss"));
			string script = Path.Combine(updateDir, "apply-update.ps1");
			static string PsQuote(string path) => "'" + path.Replace("'", "''") + "'";
			await File.WriteAllTextAsync(script,
				"Start-Sleep -Seconds 2\r\n" +
				$"Copy-Item -Path {PsQuote(appDir)} -Destination {PsQuote(backup)} -Recurse -Force -ErrorAction SilentlyContinue\r\n" +
				"try {\r\n" +
				// Never overwrite user data that might sit beside the exe.
				$"  Copy-Item -Path {PsQuote(exeDir + "\\*")} -Destination {PsQuote(appDir)} -Recurse -Force -Exclude 'settings.json','catalog-cache.json' -ErrorAction Stop\r\n" +
				"} catch {\r\n" +
				$"  Copy-Item -Path {PsQuote(backup + "\\*")} -Destination {PsQuote(appDir)} -Recurse -Force -ErrorAction SilentlyContinue\r\n" +
				"}\r\n" +
				$"Start-Process {PsQuote(Path.Combine(appDir, "BuluskyTV.Windows.exe"))}\r\n");
			Status("下载完成，正在安装并重启...");
			Process.Start(new ProcessStartInfo("powershell.exe", $"-NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -File \"{script}\"") { UseShellExecute = true });
			Application.Current.Exit();
		}
		catch (Exception ex)
		{
			BuluskyTV.Windows.Services.CrashLog.Append("check-update", ex);
			Status("检查更新失败，请稍后重试（日志已落盘）。");
			LastPlayerErrorText.Text = "更新检查失败：" + SanitizeUiText(ex.Message);
		}
	}


	private void OnVideoHostSizeChanged(object sender, SizeChangedEventArgs e)
	{
		try { if (LibraryHeroBanner != null) LibraryHeroBanner.Height = Math.Clamp(this.Bounds.Height * 0.78, 520, 820); } catch { }
		SyncVideoBounds();
		ApplyAspectMode(); // v42: 宿主尺寸变了所有模式重申比例，自适应贴边
	}

	private void OnCancelFailoverClicked(object sender, RoutedEventArgs e)
	{
		_failoverCancelled = true;
		HideFailoverBanner();
		SetLiveLoadingStatus("已取消切换线路，点其他频道重试"); // v53
	}

	private void OnWindowClosed(object sender, WindowEventArgs args)
	{
		try
		{
			// v20: exiting mid-scan keeps the scanned part (marked incomplete)
			if (_libraryScanning && _mountCreds.Count > 0)
				SaveCatalogCacheToDiskCore(CurrentMountLabels(), _allCatalogItems.ToList(),
					null, null, _mountCreds.Keys.ToList(), null, false);
			_failoverCancelled = true;
			CloseLiveFocusOverlay(); // v56
			try { _syncCts?.Cancel(); _syncListener?.Stop(); } catch { }
			MediaPlayer? vlcPlayer = _vlcPlayer;
			if (vlcPlayer != null)
			{
				vlcPlayer.Stop();
			}
			MediaPlayer? vlcPlayer2 = _vlcPlayer;
			if (vlcPlayer2 != null)
			{
				((Internal)vlcPlayer2).Dispose();
			}
			LibVLC? libVlc = _libVlc;
			if (libVlc != null)
			{
				((Internal)libVlc).Dispose();
			}
			if (_videoHwnd != IntPtr.Zero)
			{
				DestroyWindow(_videoHwnd);
			}
		}
		catch
		{
		}
	}

	private static string InferGroupFromName(string name)
	{
		if (string.IsNullOrWhiteSpace(name))
		{
			return "其他";
		}
		string input = name.Trim();
		if (Regex.IsMatch(input, "(CCTV[\\-\\s]*5|CCTV[\\-\\s]*16|体育|五星体育|劲爆体育|高尔夫|足球|篮球|NBA|英超|欧冠)", RegexOptions.IgnoreCase))
		{
			return "体育";
		}
		if (Regex.IsMatch(input, "(CCTV|CGTN)", RegexOptions.IgnoreCase))
		{
			return "央视";
		}
		if (Regex.IsMatch(input, "卫视"))
		{
			return "卫视";
		}
		if (Regex.IsMatch(input, "(CHC|电影|影院|剧场|影视|影迷|大片|动作电影|家庭影院)", RegexOptions.IgnoreCase))
		{
			return "影视";
		}
		if (Regex.IsMatch(input, "(少儿|卡通|动漫|动画|卡酷|炫动|嘉佳|金鹰卡通|哈哈)", RegexOptions.IgnoreCase))
		{
			return "少儿";
		}
		if (Regex.IsMatch(input, "(纪录|纪实|探索|地理|Discovery|NatGeo)", RegexOptions.IgnoreCase))
		{
			return "纪录";
		}
		if (Regex.IsMatch(input, "(新闻|资讯|财经|第一财经)", RegexOptions.IgnoreCase))
		{
			return "新闻";
		}
		if (Regex.IsMatch(input, "(音乐|戏曲|综艺|曲艺|相声)", RegexOptions.IgnoreCase))
		{
			return "综艺";
		}
		return "其他";
	}

	private async void OnSmartPasteMountClicked(object sender, RoutedEventArgs e)
	{
		try
		{
			DataPackageView dpv = Clipboard.GetContent();
			if (!dpv.Contains(StandardDataFormats.Text))
			{
				MountStatusText.Text = "剪贴板里没有文本内容";
				return;
			}
			string raw = NormalizeInputText(await WindowsRuntimeSystemExtensions.AsTask(dpv.GetTextAsync()), keepLines: true);
			if (string.IsNullOrWhiteSpace(raw))
			{
				MountStatusText.Text = "剪贴板内容为空";
				return;
			}
			string parsedUrl = "";
			string parsedUser = "";
			string parsedPass = "";
			Match urlMatch = Regex.Match(raw, "(https?:/{0,2}[^\\s,;]+|smb://[^\\s,;]+)", RegexOptions.IgnoreCase);
			if (urlMatch.Success)
			{
				parsedUrl = urlMatch.Groups[1].Value;
				if (parsedUrl.StartsWith("http:", StringComparison.OrdinalIgnoreCase) && !parsedUrl.StartsWith("http://", StringComparison.OrdinalIgnoreCase))
				{
					parsedUrl = "http://" + parsedUrl.Substring(5);
				}
				if (parsedUrl.StartsWith("https:", StringComparison.OrdinalIgnoreCase) && !parsedUrl.StartsWith("https://", StringComparison.OrdinalIgnoreCase))
				{
					parsedUrl = "https://" + parsedUrl.Substring(6);
				}
				if (Uri.TryCreate(parsedUrl, UriKind.Absolute, out Uri uri) && !string.IsNullOrEmpty(uri.UserInfo))
				{
					string[] parts = uri.UserInfo.Split(':', 2);
					parsedUser = Uri.UnescapeDataString(parts[0]);
					if (parts.Length > 1)
					{
						parsedPass = Uri.UnescapeDataString(parts[1]);
					}
					UriBuilder ub = new UriBuilder(uri)
					{
						UserName = "",
						Password = ""
					};
					parsedUrl = ub.Uri.ToString();
				}
			}
			else if (raw.StartsWith("\\\\", StringComparison.Ordinal))
			{
				parsedUrl = raw.Split('\r', '\n')[0].Trim();
				SelectMountTypeByName("SMB");
			}
			else if (Regex.IsMatch(raw, "^[A-Za-z]:\\\\"))
			{
				parsedUrl = raw.Split('\r', '\n')[0].Trim();
				((Selector)MountTypeCombo).SelectedIndex = 1;
			}
			if (string.IsNullOrEmpty(parsedUser))
			{
				Match uMatch = Regex.Match(raw, "(?:账号|账户|用户名|user(?:name)?)\\s*[:：=\\s]\\s*([^\\s,;]+)", RegexOptions.IgnoreCase);
				if (uMatch.Success)
				{
					parsedUser = uMatch.Groups[1].Value.Trim();
				}
			}
			if (string.IsNullOrEmpty(parsedPass))
			{
				Match pMatch = Regex.Match(raw, "(?:密码|口令|pass(?:word)?|pwd)\\s*[:：=\\s]\\s*([^\\s,;]+)", RegexOptions.IgnoreCase);
				if (pMatch.Success)
				{
					parsedPass = pMatch.Groups[1].Value.Trim();
				}
			}
			if (!string.IsNullOrEmpty(parsedUrl))
			{
				MountAddressBox.Text = parsedUrl;
				if (parsedUrl.StartsWith("smb://", StringComparison.OrdinalIgnoreCase)) SelectMountTypeByName("SMB");
			}
			if (!string.IsNullOrEmpty(parsedUser))
			{
				MountUsernameBox.Text = parsedUser;
			}
			if (!string.IsNullOrEmpty(parsedPass))
			{
				MountPasswordBox.Password = parsedPass;
			}
			Match tMatch = Regex.Match(raw, "(?:refresh[_ ]?token|access[_ ]?token|token|cookie)\\s*[:：=]\\s*(\\S+)", RegexOptions.IgnoreCase);
			if (tMatch.Success && MountTokenBox != null)
			{
				MountTokenBox.Password = tMatch.Groups[1].Value.Trim().Trim('"', '\'', ',');
			}
			if (string.IsNullOrEmpty(parsedUrl) && string.IsNullOrEmpty(parsedUser) && string.IsNullOrEmpty(parsedPass))
			{
				MountAddressBox.Text = raw;
				MountStatusText.Text = "未识别到标准账号密码格式，已原文填入地址框";
				return;
			}
			MountStatusText.Text = $"智能粘贴成功：地址{(string.IsNullOrEmpty(parsedUrl) ? "未提取" : "已填")} / 账号{(string.IsNullOrEmpty(parsedUser) ? "未提取" : "已填")} / 密码{(string.IsNullOrEmpty(parsedPass) ? "未提取" : "已填")}";
		}
		catch (Exception ex)
		{
			Exception ex2 = ex;
			MountStatusText.Text = "智能粘贴失败：" + SanitizeUiText(ex2.Message);
		}
	}

	private void OnStartQrMountClicked(object sender, RoutedEventArgs e)
	{
		if (_qrListening && _qrListener != null)
		{
			_qrListening = false;
			try
			{
				_qrListener.Stop();
			}
			catch
			{
			}
			_qrListener = null;
			((ContentControl)QrMountButton).Content = "扫码挂载";
			if (QrMountContainer != (Border)null)
			{
				((UIElement)QrMountContainer).Visibility = (Visibility)1;
			}
			MountStatusText.Text = "已关闭局域网扫码接收服务";
			return;
		}
		try
		{
			string localLanIp = GetLocalLanIp();
			int num = 18080;
			_qrListener = new TcpListener(IPAddress.Any, num);
			_qrListener.Start();
			_qrListening = true;
			string text = $"http://{localLanIp}:{num}/";
			((ContentControl)QrMountButton).Content = "停止接收";
			MountStatusText.Text = "请用手机扫码或访问 " + text + " 提交地址与账号密码";
			RenderQrCodeAsync(text);
			ListenQrMountLoopAsync(_qrListener);
		}
		catch (Exception ex)
		{
			_qrListening = false;
			_qrListener = null;
			MountStatusText.Text = "启动接收服务失败：" + SanitizeUiText(ex.Message);
		}
	}

	private async Task ListenQrMountLoopAsync(TcpListener listener)
	{
		while (_qrListening)
		{
			TcpClient client;
			try
			{
				client = await listener.AcceptTcpClientAsync();
			}
			catch
			{
				break;
			}
			Task.Run(async () =>
			{
				try
				{
					using (client)
					{
						using NetworkStream stream = client.GetStream();
						byte[] buf = new byte[8192];
						int read = await stream.ReadAsync(buf, 0, buf.Length);
						if (read <= 0)
						{
							return;
						}
						string raw = Encoding.UTF8.GetString(buf, 0, read);
						string firstLine = raw.Split("\r\n", 2)[0];
						string responseBody;
						if (firstLine.StartsWith("POST /submit", StringComparison.OrdinalIgnoreCase))
						{
							int bodyIdx = raw.IndexOf("\r\n\r\n", StringComparison.Ordinal);
							string body = ((bodyIdx >= 0) ? raw.Substring(bodyIdx + 4) : "");
							Dictionary<string, string> kv = (from p in body.Split('&')
								select p.Split('=', 2) into p
								where p.Length == 2
								select p).ToDictionary((string[] p) => p[0], (string[] p) => Uri.UnescapeDataString(p[1].Replace('+', ' ')));
							kv.TryGetValue("url", out var url);
							kv.TryGetValue("user", out var user);
							kv.TryGetValue("pass", out var pass);
							((Window)this).DispatcherQueue.TryEnqueue((DispatcherQueueHandler)(() =>
							{
								//IL_01a5: Unknown result type (might be due to invalid IL or missing references)
								//IL_01af: Expected Obj, but got Unknown
								if (!string.IsNullOrWhiteSpace(url))
								{
									MountAddressBox.Text = url;
									if (Regex.IsMatch(url.Trim(), "^[A-Za-z]:\\\\"))
									{
										SelectMountTypeByName("本地目录");
									}
									else
									{
										SelectMountTypeByName("WebDAV");
									}
								}
								MountUsernameBox.Text = user ?? "";
								MountPasswordBox.Password = pass ?? "";
								_qrListening = false;
								try
								{
									_qrListener?.Stop();
								}
								catch
								{
								}
								_qrListener = null;
								if (QrMountButton != (Button)null)
								{
									((ContentControl)QrMountButton).Content = "扫码挂载";
								}
								if (QrMountContainer != (Border)null)
								{
									((UIElement)QrMountContainer).Visibility = (Visibility)1;
								}
								MountStatusText.Text = "已收到扫码推送，正在自动校验并挂载...";
								OnAddMountSourceClicked(AddMountButton, new RoutedEventArgs());
							}));
							responseBody = "<meta charset='utf-8'><h3 style='font-family:sans-serif'>已推送到 Bulusky TV，正在自动校验并挂载。</h3>";
						}
						else
						{
							responseBody = "<!doctype html><html lang=\"zh\"><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">\n<title>Bulusky TV 推送挂载</title>\n<style>body{background:#061026;color:#f8fafc;font-family:sans-serif;padding:24px}input,button{width:100%;padding:12px;margin:8px 0;border-radius:10px;border:1px solid #22c8f0;background:#0e1b36;color:#fff;box-sizing:border-box}button{background:#22a8f0;color:#04101d;font-weight:bold;border:none}</style>\n</head><body><h3>推送 WebDAV / 挂载源到 Bulusky TV</h3>\n<form method=\"post\" action=\"/submit\">\n<input name=\"url\" placeholder=\"地址，如 http://ip:5244/dav\" required>\n<input name=\"user\" placeholder=\"账号（可留空）\">\n<input name=\"pass\" type=\"password\" placeholder=\"密码（可留空）\">\n<button type=\"submit\">推送到电脑端</button></form></body></html>";
						}
						byte[] bodyBytes = Encoding.UTF8.GetBytes(responseBody);
						string header = $"HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: {bodyBytes.Length}\r\nConnection: close\r\n\r\n";
						byte[] headerBytes = Encoding.ASCII.GetBytes(header);
						await stream.WriteAsync(headerBytes, 0, headerBytes.Length);
						await stream.WriteAsync(bodyBytes, 0, bodyBytes.Length);
					}
				}
				catch
				{
				}
			});
		}
	}

	private static string GetLocalLanIp()
	{
		try
		{
			using Socket socket = new Socket(AddressFamily.InterNetwork, SocketType.Dgram, ProtocolType.IP);
			socket.Connect("8.8.8.8", 65530);
			return ((IPEndPoint)socket.LocalEndPoint).Address.ToString();
		}
		catch
		{
			return "127.0.0.1";
		}
	}

	private async Task RenderQrCodeAsync(string url)
	{
		try
		{
			QRCodeGenerator qrGenerator = new QRCodeGenerator();
			try
			{
				QRCodeData qrData = qrGenerator.CreateQrCode(url, (QRCodeGenerator.ECCLevel)2, false, false, (QRCodeGenerator.EciMode)0, -1);
				try
				{
					PngByteQRCode qrCode = new PngByteQRCode(qrData);
					try
					{
						byte[] pngBytes = qrCode.GetGraphic(8, true);
						InMemoryRandomAccessStream stream = new InMemoryRandomAccessStream();
						try
						{
							DataWriter writer = new DataWriter(stream.GetOutputStreamAt(0uL));
							try
							{
								writer.WriteBytes(pngBytes);
								await WindowsRuntimeSystemExtensions.AsTask((IAsyncOperation<uint>)(object)writer.StoreAsync());
                                                          await WindowsRuntimeSystemExtensions.AsTask(writer.FlushAsync());
							}
							finally
							{
								((IDisposable)writer)?.Dispose();
							}
							BitmapImage bitmap = new BitmapImage();
							await WindowsRuntimeSystemExtensions.AsTask(((BitmapSource)bitmap).SetSourceAsync((IRandomAccessStream)(object)stream));
							QrMountImage.Source = (ImageSource)(object)bitmap;
							((UIElement)QrMountContainer).Visibility = (Visibility)0;
						}
						finally
						{
							((IDisposable)stream)?.Dispose();
						}
					}
					finally
					{
						((IDisposable)qrCode)?.Dispose();
					}
				}
				finally
				{
					((IDisposable)qrData)?.Dispose();
				}
			}
			finally
			{
				((IDisposable)qrGenerator)?.Dispose();
			}
		}
		catch (Exception ex)
		{
			Exception ex2 = ex;
			MountStatusText.Text = "二维码生成失败：" + SanitizeUiText(ex2.Message);
		}
	}

	// ===== v9 文件源分组 / SMB / 扫码同步（协议见 SYNC-PROTOCOL.txt）=====
	private const int SyncPreferredPort = 9979;
	private const int SyncPbkdf2Iterations = 210000;
	private const string SyncEndpoint = "/bulusky-sync/v1/push";
	private static readonly byte[] SyncAad = Encoding.UTF8.GetBytes("bulusky-sync/1");

	public sealed class SyncMount
	{
		public string Type { get; set; } = string.Empty;
		public string Url { get; set; } = string.Empty;
		public string Username { get; set; } = string.Empty;
		public string Password { get; set; } = string.Empty;
		public string Token { get; set; } = string.Empty;
		public string RootPath { get; set; } = string.Empty;
		public bool VerifyCert { get; set; } = true; // v20, old payloads default true
		public string Extra { get; set; } = string.Empty;
		public string Label { get; set; } = string.Empty;
		public string ProfileId { get; set; } = string.Empty;
		public string AccountName { get; set; } = string.Empty;
		public string AvatarUrl { get; set; } = string.Empty;
	}

	public sealed class SyncAppearance
	{
		public int AppearanceModeIndex { get; set; }
		public int GlassStrengthPercent { get; set; } = 85;
		public bool HardwareDecode { get; set; } = true;
		public int DecodeModeIndex { get; set; } = 1;
		public int RenderBackendIndex { get; set; }
		public int HdrModeIndex { get; set; }
		public int DvPolicyIndex { get; set; }
		public double HdrNits { get; set; } = 1000.0;
		public double BufferSeconds { get; set; } = 10.0;
		public bool LowLatency { get; set; }
		public bool ImmersiveMode { get; set; } = true;
		public bool DolbyEnabled { get; set; }
		public int AudioPassthroughIndex { get; set; }
		public bool AutoSkipIntro { get; set; } = true;
		public bool AutoNextEpisode { get; set; } = true;
	}

	public sealed class SyncProfile
	{
		public string Id { get; set; } = string.Empty;
		public string DisplayName { get; set; } = string.Empty;
		public string AvatarUrl { get; set; } = string.Empty;
		public string AvatarInitial { get; set; } = "B";
		public List<string> Sources { get; set; } = new List<string>();
		public List<string> AccountKeys { get; set; } = new List<string>();
		public long CreatedAtUnix { get; set; }
		public long LastLoginAtUnix { get; set; }
	}

	// v21 同步设备记录：只带设备名/平台/时间与主设备标记，不带任何凭据
	public sealed class SyncDevice
	{
		public string Id { get; set; } = string.Empty;
		public string Name { get; set; } = string.Empty;
		public string Platform { get; set; } = string.Empty;
		public string Kind { get; set; } = "unknown";
		public long FirstSeenUnix { get; set; }
		public long LastSyncUnix { get; set; }
		public bool IsMain { get; set; }
	}

	public sealed class SyncPayload
	{
		public int Version { get; set; } = 1;
		public string DeviceName { get; set; } = string.Empty;
		// v21 发送方设备身份（旧版载荷无此字段，接收端按未知设备处理不登记）
		public string SenderDeviceId { get; set; } = string.Empty;
		public string SenderPlatform { get; set; } = string.Empty;
		public string SenderKind { get; set; } = "unknown";
		public List<SyncDevice> Devices { get; set; } = new List<SyncDevice>();
		public List<DeviceTombstone> RemovedDevices { get; set; } = new List<DeviceTombstone>();
		public long SentAtUnix { get; set; }
		public List<string> SubscriptionSources { get; set; } = new List<string>();
		public List<SyncMount> Mounts { get; set; } = new List<SyncMount>();
		public List<string> WatchHistory { get; set; } = new List<string>();
		public List<string> SearchHistory { get; set; } = new List<string>();
		public SyncAppearance Appearance { get; set; } = new SyncAppearance();
		public List<SyncProfile> Profiles { get; set; } = new List<SyncProfile>();
		public string ActiveProfileId { get; set; } = string.Empty;
	}


	// 按文件源类型切换表单提示：每家填什么、Token 怎么来，明说不假装扫码登录
	private void UpdateMountFormForType(string type)
	{
		RefreshMountTypeIconSelection(type); // v20 8 图标切换单表单
		if (PickLocalFolderButton != null)
			PickLocalFolderButton.Visibility = type == "本地目录" ? Visibility.Visible : Visibility.Collapsed;
		if (MountVerifyCertSwitch != null)
			MountVerifyCertSwitch.Visibility = type == "绿联云" ? Visibility.Visible : Visibility.Collapsed;
		bool isLocal = type == "本地目录";
		bool isCloud = BuluskyTV.Windows.Services.CloudDriveService.IsCloudType(type);
		if (MountPathBox != null)
		{
			MountPathBox.IsEnabled = !isLocal;
			MountPathBox.PlaceholderText = type == "WebDAV" ? "子路径，如 /dav" : "根目录路径，如 /Movies（可空）";
			if (type == "WebDAV" && string.IsNullOrWhiteSpace(MountPathBox.Text)) MountPathBox.Text = "/dav";
			if (isCloud && MountPathBox.Text == "/dav") MountPathBox.Text = "/";
		}
		if (MountUsernameBox != null) MountUsernameBox.IsEnabled = !isLocal;
		if (MountPasswordBox != null) MountPasswordBox.IsEnabled = !isLocal;
		if (MountTokenBox != null) MountTokenBox.IsEnabled = isCloud;
		if (MountAddressBox != null)
		{
			MountAddressBox.PlaceholderText = type switch
			{
				"本地目录" => "本地目录路径，如 D:\\Movies",
				"SMB" => "UNC 路径，如 \\\\server\\share\\Movies（账号密码可选）",
				"Emby" => "Emby 服务器地址，如 192.168.1.10（自动补 :8096）",
				"Jellyfin" => "Jellyfin 服务器地址，如 192.168.1.10（自动补 :8096）",
				"飞牛影视" => "飞牛地址，如 192.168.1.10（自动补 http://…:8005）",
				"极空间影视" => "极空间地址，如 192.168.1.10（自动补 http://…:8021）",
				"绿联云" => "绿联地址，如 192.168.1.10（自动补 https://…:9443）",
				"阿里云盘" or "123云盘" or "百度网盘" => "官方 API 地址可留空",
				"115网盘" => "自定义 API 地址可留空（留空则用 Cookie 直连）",
				_ when isCloud => "自定义 API 地址，如 http://192.168.1.10:5244（AList/OpenList）或 NAS WebDAV 地址",
				_ => "https://example.com"
			};
		}
		if (MountUsernameBox != null)
		{
			MountUsernameBox.PlaceholderText = type switch
			{
				"123云盘" => "开放平台 ClientID（用 AccessToken 时可空）",
				"百度网盘" => "AppKey（用 AccessToken 时可空）",
				_ => "账号"
			};
		}
		if (MountPasswordBox != null)
		{
			MountPasswordBox.PlaceholderText = type switch
			{
				"123云盘" => "开放平台 ClientSecret（用 AccessToken 时可空）",
				"百度网盘" => "SecretKey（用 AccessToken 时可空）",
				"飞牛影视" or "绿联云" => "密码（可不填）",
				_ => "密码"
			};
		}
		if (MountTokenBox != null)
		{
			MountTokenBox.PlaceholderText = type switch
			{
				"阿里云盘" => "粘贴阿里云盘 RefreshToken",
				"123云盘" => "粘贴 123云盘 AccessToken（或上方填开放平台密钥）",
				"百度网盘" => "粘贴百度网盘 AccessToken（或 RefreshToken + AppKey/SecretKey）",
				"115网盘" => "粘贴 115 网页版 Cookie（或 Token）",
				"Emby" or "Jellyfin" => "无需填写，账号密码登录后自动保存令牌",
				_ when isCloud => "粘贴 Cookie / Token",
				_ => "RefreshToken / AccessToken / Cookie（网盘用，本地加密保存）"
			};
		}
		string help = type switch
		{
			"WebDAV" => "已选择 WebDAV：填服务器地址、子路径与账号密码后点「测试并挂载」。",
			"SMB" => "已选择 SMB：填 UNC 路径（\\\\server\\share\\path）与可选账号密码后点「测试并挂载」。",
			"Emby" => "Emby 真登录：填服务器地址（只填主机自动补 :8096）与账号密码，拉媒体库条目与海报，播放走服务器直链。令牌加密存本机。",
			"Jellyfin" => "Jellyfin 真登录：填服务器地址（只填主机自动补 :8096）与账号密码，拉媒体库条目与海报，播放走服务器直链。令牌加密存本机。",
			"飞牛影视" => "飞牛影视：只填主机自动补 http://…:8005，密码可不填；经通用连接器（AList/JSON/WebDAV）真请求列目录，无公开 API 不假装原生登录。",
			"极空间影视" => "极空间影视：只填主机自动补 http://…:8021；经通用连接器（AList/JSON/WebDAV）真请求列目录，无公开 API 不假装原生登录。",
			"绿联云" => "绿联云：只填主机自动补 https://…:9443，密码可不填；自签证书可在下方关闭证书校验（只对该挂载生效）。经通用连接器真请求列目录。",
			"本地目录" => "本地目录：点「选择文件夹」或填路径后点「测试并挂载」，递归扫描视频进海报墙。",
			"阿里云盘" => "阿里云盘：粘贴 RefreshToken（网页版登录后按 CLOUD-DRIVES.txt 获取），真调官方 API 列目录，播放前取直链。地址可留空。",
			"123云盘" => "123云盘：粘贴开放平台 AccessToken，或填 ClientID/ClientSecret 自动换取，真调官方 API。地址可留空。",
			"百度网盘" => "百度网盘：粘贴 AccessToken，或 RefreshToken 并填 AppKey/SecretKey 自动刷新，真调官方 API。根目录路径可填 /电影 等。",
			"115网盘" => "115网盘无公开 API：粘贴网页版 Cookie 可直连列目录；或填 AList/OpenList 等自定义 API 地址走通用连接器。不提供假扫码登录。",
			_ when isCloud => $"{type}无公开第三方 API，需自备：填自定义 API 地址（AList/OpenList 服务、通用 JSON 接口或 NAS WebDAV 地址）并粘贴 Cookie/Token，真请求列目录；失败会中文明示。不提供假扫码登录。",
			_ => "点下方文件源选择类型，按提示填写后测试并挂载。"
		};
		if (MountHelpText != null) MountHelpText.Text = help;
		MountStatusText.Text = help;
	}

	[StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode)]
	private struct NetResource
	{
		public int dwScope;
		public int dwType;
		public int dwDisplayType;
		public int dwUsage;
		public string? lpLocalName;
		public string lpRemoteName;
		public string? lpComment;
		public string? lpProvider;
	}

	[DllImport("mpr.dll", CharSet = CharSet.Unicode)]
	private static extern int WNetAddConnection2(ref NetResource netResource, string? password, string? username, int flags);

	private static string NormalizeSmbUnc(string addr)
	{
		string s = (addr ?? string.Empty).Trim();
		if (s.StartsWith("smb://", StringComparison.OrdinalIgnoreCase))
			s = "\\\\" + s.Substring(6).Replace('/', '\\');
		else if (s.StartsWith("//", StringComparison.Ordinal))
			s = "\\\\" + s.Substring(2).Replace('/', '\\');
		return s.TrimEnd('\\');
	}

	private static bool TryGetSmbShareRoot(string unc, out string root)
	{
		root = string.Empty;
		string[] parts = unc.Split(new[] { '\\' }, StringSplitOptions.RemoveEmptyEntries);
		if (!unc.StartsWith("\\\\", StringComparison.Ordinal) || parts.Length < 2) return false;
		root = "\\\\" + parts[0] + "\\" + parts[1];
		return true;
	}

	// 有账号时用 WNetAddConnection2 建立当前登录会话的 SMB 连接（flags=0，不写持久化映射）；
	// 返回 Win32 错误码，0/85(已连接) 视为可用；无账号返回 0 走匿名/现有凭据。
	private static int EnsureSmbSession(MountCredential cred)
	{
		if (cred == null || cred.Type != "SMB" || string.IsNullOrEmpty(cred.Username)) return 0;
		string unc = NormalizeSmbUnc(cred.Url);
		if (!TryGetSmbShareRoot(unc, out string root)) return 87; // ERROR_INVALID_PARAMETER
		var nr = new NetResource { dwType = 1, lpRemoteName = root }; // RESOURCETYPE_DISK
		return WNetAddConnection2(ref nr, cred.Password, cred.Username, 0);
	}

	private async void OnStartSyncReceiveClicked(object sender, RoutedEventArgs e)
	{
		if (_syncListener != null)
		{
			try { _syncCts?.Cancel(); } catch { }
			try { _syncListener.Stop(); } catch { }
			return; // 状态文案由监听循环收尾时统一设置
		}
		TcpListener? listener = null;
		CancellationTokenSource? cts = null;
		try
		{
			string code = RandomNumberGenerator.GetInt32(0, 1000000).ToString("D6");
			DateTimeOffset expires = DateTimeOffset.UtcNow.AddMinutes(5);
			try
			{
				listener = new TcpListener(IPAddress.Any, SyncPreferredPort);
				listener.Start();
			}
			catch (SocketException)
			{
				listener = new TcpListener(IPAddress.Any, 0); // 首选端口被占则用随机空闲端口
				listener.Start();
			}
			int port = ((IPEndPoint)listener.LocalEndpoint).Port;
			string ip = GetLocalLanIp();
			lock (_syncLock) { _syncConsumed = false; }
			_syncPairCode = code;
			_syncExpiresAt = expires;
			_syncListener = listener;
			cts = new CancellationTokenSource();
			cts.CancelAfter(TimeSpan.FromMinutes(5));
			_syncCts = cts;
			string qrJson = JsonSerializer.Serialize(new
			{
				app = "bulusky",
				kind = "sync-receive",
				version = 1,
				protocol = "bulusky-sync/1",
				host = ip,
				port = port,
				pairCode = code,
				expiresAtUnix = expires.ToUnixTimeSeconds(),
				endpoint = SyncEndpoint
			});
			RenderSyncQr(qrJson);
			SyncReceiveButton.Content = "停止接收";
			SyncPairInfoText.Text = $"地址 {ip}:{port} · 配对码 {code} · {expires.ToLocalTime():HH:mm:ss} 过期";
			SyncStatusText.Text = "等待另一端推送…（5 分钟内有效，成功或失败一次后配对码即失效）";
			string finalStatus = await ListenSyncLoopAsync(listener, code, expires, cts.Token);
			SyncStatusText.Text = finalStatus;
		}
		catch (Exception ex)
		{
			SyncStatusText.Text = "启动同步接收失败：" + SanitizeUiText(ex.Message);
		}
		finally
		{
			if (ReferenceEquals(_syncListener, listener)) _syncListener = null;
			if (ReferenceEquals(_syncCts, cts)) _syncCts = null;
			_syncPairCode = null;
			try { listener?.Stop(); } catch { }
			cts?.Dispose();
			if (SyncReceiveButton != null) SyncReceiveButton.Content = "生成二维码并等待接收";
			if (SyncQrContainer != null) SyncQrContainer.Visibility = Visibility.Collapsed;
			if (SyncPairInfoText != null) SyncPairInfoText.Text = string.Empty;
		}
	}

	private void RenderSyncQr(string content)
	{
		try
		{
			using var generator = new QRCodeGenerator();
			using var data = generator.CreateQrCode(content, QRCodeGenerator.ECCLevel.Q);
			using var png = new PngByteQRCode(data);
			byte[] bytes = png.GetGraphic(8);
			string qrDir = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "BuluskyTV", "QrCache");
			Directory.CreateDirectory(qrDir);
			string pngPath = Path.Combine(qrDir, "sync_qr_" + Guid.NewGuid().ToString("N") + ".png");
			File.WriteAllBytes(pngPath, bytes);
			SyncQrImage.Source = new BitmapImage(new Uri(pngPath));
			SyncQrContainer.Visibility = Visibility.Visible;
		}
		catch (Exception ex)
		{
			SyncStatusText.Text = "二维码生成失败：" + SanitizeUiText(ex.Message) + "（仍可手动输入地址与配对码）";
		}
	}

	private async Task<string> ListenSyncLoopAsync(TcpListener listener, string code, DateTimeOffset expires, CancellationToken ct)
	{
		while (!ct.IsCancellationRequested)
		{
			TcpClient client;
			try
			{
				client = await listener.AcceptTcpClientAsync(ct);
			}
			catch (OperationCanceledException)
			{
				break;
			}
			catch
			{
				break;
			}
			(bool consumed, string status) = await HandleSyncClientAsync(client, code, expires, ct);
			if (consumed) return status;
		}
		return DateTimeOffset.UtcNow >= expires
			? "同步接收已超时（5 分钟），服务已关闭，配对码失效；如需同步请重新生成。"
			: "已停止同步接收，配对码失效。";
	}

	private async Task<(bool, string)> HandleSyncClientAsync(TcpClient client, string code, DateTimeOffset expires, CancellationToken ct)
	{
		using (client)
		{
			try
			{
				using NetworkStream stream = client.GetStream();
				using var readCts = CancellationTokenSource.CreateLinkedTokenSource(ct);
				readCts.CancelAfter(TimeSpan.FromSeconds(20));
				byte[]? raw = await ReadHttpRequestAsync(stream, 2 * 1024 * 1024, readCts.Token);
				if (raw == null) return (false, string.Empty);
				string headerText = Encoding.ASCII.GetString(raw);
				int headerEnd = headerText.IndexOf("\r\n\r\n", StringComparison.Ordinal);
				if (headerEnd < 0) return (false, string.Empty);
				string firstLine = headerText.Substring(0, headerEnd).Split("\r\n")[0];
				string[] reqParts = firstLine.Split(' ');
				string method = reqParts.Length > 0 ? reqParts[0] : string.Empty;
				string path = reqParts.Length > 1 ? reqParts[1].Split('?')[0] : string.Empty;
				if (!string.Equals(method, "POST", StringComparison.OrdinalIgnoreCase) ||
				    !string.Equals(path, SyncEndpoint, StringComparison.Ordinal))
				{
					await WriteHttpJsonAsync(stream, 404, "{\"ok\":false,\"error\":\"not found\"}");
					return (false, string.Empty); // 非同步端点请求不消耗配对码
				}
				// 到达同步端点的第一次 POST 即消耗配对码：成功或失败后均失效
				bool alreadyConsumed;
				lock (_syncLock) { alreadyConsumed = _syncConsumed; _syncConsumed = true; }
				if (alreadyConsumed)
				{
					await WriteHttpJsonAsync(stream, 410, "{\"ok\":false,\"error\":\"pair code already used\"}");
					return (true, "同步失败：配对码已被使用，已失效；请重新生成。");
				}
				if (DateTimeOffset.UtcNow > expires)
				{
					await WriteHttpJsonAsync(stream, 410, "{\"ok\":false,\"error\":\"pair code expired\"}");
					return (true, "同步失败：配对码已过期（5 分钟），已失效；请重新生成。");
				}
				string body = Encoding.UTF8.GetString(raw, headerEnd + 4, raw.Length - headerEnd - 4);
				SyncPayload payload;
				try
				{
					payload = DecryptSyncEnvelope(body, code);
				}
				catch (CryptographicException)
				{
					await WriteHttpJsonAsync(stream, 401, "{\"ok\":false,\"error\":\"pair code mismatch or data corrupted\"}");
					return (true, "同步失败：配对码错误或数据损坏，已失效；请重新生成后再试。");
				}
				catch (Exception ex)
				{
					await WriteHttpJsonAsync(stream, 400, "{\"ok\":false,\"error\":\"invalid sync payload\"}");
					return (true, "同步失败：推送数据格式无效（" + SanitizeUiText(ex.Message) + "），配对码已失效；请重新生成。");
				}
				var tcs = new TaskCompletionSource<string>();
				DispatcherQueue.TryEnqueue(() =>
				{
					try { tcs.TrySetResult(ApplySyncPayload(payload)); }
					catch (Exception ex) { tcs.TrySetException(ex); }
				});
				string summary;
				try
				{
					summary = await tcs.Task.WaitAsync(TimeSpan.FromSeconds(30));
				}
				catch (Exception ex)
				{
					await WriteHttpJsonAsync(stream, 500, "{\"ok\":false,\"error\":\"merge failed\"}");
					return (true, "同步失败：合并配置出错（" + SanitizeUiText(ex.Message) + "），配对码已失效；请重新生成。");
				}
				await WriteHttpJsonAsync(stream, 200, "{\"ok\":true,\"message\":\"synced\"}");
				return (true, "同步成功：" + summary + "。配对码已失效。");
			}
			catch
			{
				return (false, string.Empty);
			}
		}
	}

	private static async Task<byte[]?> ReadHttpRequestAsync(NetworkStream stream, int maxBytes, CancellationToken ct)
	{
		using var ms = new MemoryStream();
		byte[] buf = new byte[16384];
		int headerEnd = -1;
		int contentLength = 0;
		while (ms.Length < maxBytes)
		{
			int read = await stream.ReadAsync(buf, 0, buf.Length, ct);
			if (read <= 0) break;
			ms.Write(buf, 0, read);
			if (headerEnd < 0)
			{
				string text = Encoding.ASCII.GetString(ms.ToArray());
				headerEnd = text.IndexOf("\r\n\r\n", StringComparison.Ordinal);
				if (headerEnd >= 0)
				{
					foreach (string line in text.Substring(0, headerEnd).Split("\r\n"))
					{
						if (line.StartsWith("Content-Length:", StringComparison.OrdinalIgnoreCase))
							int.TryParse(line.Substring(15).Trim(), out contentLength);
					}
					if (contentLength < 0 || contentLength > maxBytes) return null;
				}
			}
			if (headerEnd >= 0 && ms.Length >= headerEnd + 4 + contentLength) break;
		}
		return ms.Length == 0 ? null : ms.ToArray();
	}

	private static async Task WriteHttpJsonAsync(NetworkStream stream, int statusCode, string json)
	{
		byte[] bodyBytes = Encoding.UTF8.GetBytes(json);
		string reason = statusCode switch { 200 => "OK", 400 => "Bad Request", 401 => "Unauthorized", 404 => "Not Found", 410 => "Gone", _ => "Internal Server Error" };
		byte[] headerBytes = Encoding.ASCII.GetBytes($"HTTP/1.1 {statusCode} {reason}\r\nContent-Type: application/json; charset=utf-8\r\nContent-Length: {bodyBytes.Length}\r\nConnection: close\r\n\r\n");
		await stream.WriteAsync(headerBytes, 0, headerBytes.Length);
		await stream.WriteAsync(bodyBytes, 0, bodyBytes.Length);
		await stream.FlushAsync();
	}

	private static string EncryptSyncPayload(SyncPayload payload, string code)
	{
		byte[] salt = RandomNumberGenerator.GetBytes(16);
		byte[] nonce = RandomNumberGenerator.GetBytes(12);
		byte[] key = Rfc2898DeriveBytes.Pbkdf2(code, salt, SyncPbkdf2Iterations, HashAlgorithmName.SHA256, 32);
		byte[] plain = JsonSerializer.SerializeToUtf8Bytes(payload);
		byte[] cipher = new byte[plain.Length];
		byte[] tag = new byte[16];
		using (var aes = new AesGcm(key, 16))
		{
			aes.Encrypt(nonce, plain, cipher, tag, SyncAad);
		}
		CryptographicOperations.ZeroMemory(key);
		return JsonSerializer.Serialize(new
		{
			version = 1,
			algorithm = "PBKDF2-HMAC-SHA256+A256GCM",
			iterations = SyncPbkdf2Iterations,
			salt = Convert.ToBase64String(salt),
			nonce = Convert.ToBase64String(nonce),
			tag = Convert.ToBase64String(tag),
			ciphertext = Convert.ToBase64String(cipher)
		});
	}

	private static SyncPayload DecryptSyncEnvelope(string envelopeJson, string code)
	{
		using JsonDocument doc = JsonDocument.Parse(envelopeJson);
		JsonElement rootEl = doc.RootElement;
		int version = rootEl.GetProperty("version").GetInt32();
		if (version != 1) throw new InvalidDataException("unsupported sync version");
		int iterations = rootEl.GetProperty("iterations").GetInt32();
		if (iterations < 10000 || iterations > 1000000) throw new InvalidDataException("invalid iterations");
		byte[] salt = Convert.FromBase64String(rootEl.GetProperty("salt").GetString() ?? string.Empty);
		byte[] nonce = Convert.FromBase64String(rootEl.GetProperty("nonce").GetString() ?? string.Empty);
		byte[] tag = Convert.FromBase64String(rootEl.GetProperty("tag").GetString() ?? string.Empty);
		byte[] cipher = Convert.FromBase64String(rootEl.GetProperty("ciphertext").GetString() ?? string.Empty);
		if (salt.Length != 16 || nonce.Length != 12 || tag.Length != 16) throw new InvalidDataException("invalid salt/nonce/tag length");
		byte[] key = Rfc2898DeriveBytes.Pbkdf2(code, salt, iterations, HashAlgorithmName.SHA256, 32);
		byte[] plain = new byte[cipher.Length];
		try
		{
			using var aes = new AesGcm(key, 16);
			aes.Decrypt(nonce, cipher, tag, plain, SyncAad); // 配对码错误在此抛 CryptographicException
		}
		finally
		{
			CryptographicOperations.ZeroMemory(key);
		}
		SyncPayload? payload = JsonSerializer.Deserialize<SyncPayload>(plain,
			new JsonSerializerOptions { PropertyNameCaseInsensitive = true });
		if (payload == null || payload.Version != 1) throw new InvalidDataException("invalid sync payload version");
		payload.SubscriptionSources ??= new List<string>();
		payload.Mounts ??= new List<SyncMount>();
		payload.WatchHistory ??= new List<string>();
		payload.SearchHistory ??= new List<string>();
		payload.Appearance ??= new SyncAppearance();
		payload.Profiles ??= new List<SyncProfile>(); // 旧版载荷无档案字段，兼容
		payload.Devices ??= new List<SyncDevice>(); // v21 旧版载荷无设备字段，兼容
		payload.RemovedDevices ??= new List<DeviceTombstone>();
		return payload;
	}

	private SyncPayload BuildSyncPayload()
	{
		EnsureLocalDeviceRegistered(); // v21 发送前确保本机已登记，名单随同步合并
		long syncNow = DateTimeOffset.UtcNow.ToUnixTimeSeconds();
		return new SyncPayload
		{
			Version = 1,
			DeviceName = Environment.MachineName,
			SenderDeviceId = EnsureLocalDeviceId(),
			SenderPlatform = "Windows",
			SenderKind = "computer",
			Devices = (_settings.Devices ?? new List<DeviceRecord>()).Select(d => new SyncDevice
			{
				Id = d.Id, Name = d.Name, Platform = d.Platform, Kind = d.Kind,
				FirstSeenUnix = d.FirstSeenUnix,
				LastSyncUnix = d.Id == _settings.LocalDeviceId ? syncNow : d.LastSyncUnix,
				IsMain = d.Id == _settings.MainDeviceId
			}).ToList(),
			RemovedDevices = (_settings.RemovedDevices ?? new List<DeviceTombstone>())
				.Select(t => new DeviceTombstone { Id = t.Id, RemovedAtUnix = t.RemovedAtUnix }).ToList(),
			SentAtUnix = DateTimeOffset.UtcNow.ToUnixTimeSeconds(),
			SubscriptionSources = _subscriptionSources.ToList(),
			Mounts = _mountCreds.Select(kv => new SyncMount
			{
				Type = kv.Value.Type,
				Url = kv.Value.Url,
				Username = kv.Value.Username,
				Password = kv.Value.Password,
				Token = kv.Value.Token,
				RootPath = kv.Value.RootPath,
				VerifyCert = kv.Value.VerifyCert,
				Extra = kv.Value.Extra,
				Label = kv.Key,
				ProfileId = kv.Value.ProfileId,
				AccountName = kv.Value.AccountName,
				AvatarUrl = kv.Value.AvatarUrl
			}).ToList(),
			Profiles = (_settings.Profiles ?? new List<LocalProfile>()).Select(p => new SyncProfile
			{
				Id = p.Id, DisplayName = p.DisplayName, AvatarUrl = p.AvatarUrl,
				AvatarInitial = p.AvatarInitial, Sources = p.Sources.ToList(),
				AccountKeys = p.AccountKeys.ToList(),
				CreatedAtUnix = p.CreatedAtUnix, LastLoginAtUnix = p.LastLoginAtUnix
			}).ToList(),
			ActiveProfileId = _settings.ActiveProfileId,
			WatchHistory = _settings.WatchHistory.ToList(),
			SearchHistory = _settings.SearchHistory.ToList(),
			Appearance = new SyncAppearance
			{
				AppearanceModeIndex = AppearanceModeCombo != null ? Math.Clamp(((Selector)AppearanceModeCombo).SelectedIndex, 0, 2) : _settings.AppearanceModeIndex,
				GlassStrengthPercent = _glassOpacityPercent,
				HardwareDecode = HardwareDecodeSwitch.IsOn,
				DecodeModeIndex = DecodeModeRadios.SelectedIndex,
				RenderBackendIndex = ((Selector)RenderBackendCombo).SelectedIndex,
				HdrModeIndex = ((Selector)HdrModeCombo).SelectedIndex,
				DvPolicyIndex = ((Selector)DvPolicyCombo).SelectedIndex,
				HdrNits = ((RangeBase)HdrNitsSlider).Value,
				BufferSeconds = ((RangeBase)BufferSecondsSlider).Value,
				LowLatency = LowLatencySwitch.IsOn,
				ImmersiveMode = ImmersiveModeSwitch.IsOn,
				DolbyEnabled = DolbyEnableSwitch.IsOn,
				AudioPassthroughIndex = ((Selector)AudioPassthroughCombo).SelectedIndex,
				AutoSkipIntro = AutoSkipIntroSwitch.IsOn,
				AutoNextEpisode = AutoNextEpisodeSwitch.IsOn
			}
		};
	}

	// 必须在 UI 线程调用：合并订阅/挂载/观影记录/外观等设置并落盘，返回摘要
	private string ApplySyncPayload(SyncPayload payload)
	{
		int addedSubs = 0, addedMounts = 0, updatedMounts = 0, skippedMounts = 0;
		// v16 档案先合并：同 Id 或账号指纹重叠视为同一档案，多网盘合并
		_settings.Profiles ??= new List<LocalProfile>();
		var profileIdMap = new Dictionary<string, string>();
		foreach (SyncProfile sp in payload.Profiles ?? new List<SyncProfile>())
		{
			if (sp == null || string.IsNullOrWhiteSpace(sp.Id)) continue;
			var keys = sp.AccountKeys ?? new List<string>();
			LocalProfile? exist = _settings.Profiles.FirstOrDefault(p => p.Id == sp.Id)
				?? _settings.Profiles.FirstOrDefault(p => keys.Count > 0 && p.AccountKeys.Any(k => keys.Contains(k)));
			if (exist == null)
			{
				exist = new LocalProfile
				{
					Id = sp.Id, DisplayName = sp.DisplayName ?? "", AvatarUrl = sp.AvatarUrl ?? "",
					AvatarInitial = string.IsNullOrEmpty(sp.AvatarInitial) ? "B" : sp.AvatarInitial,
					Sources = (sp.Sources ?? new List<string>()).Distinct().ToList(),
					AccountKeys = keys.Distinct().ToList(),
					CreatedAtUnix = sp.CreatedAtUnix, LastLoginAtUnix = sp.LastLoginAtUnix
				};
				_settings.Profiles.Add(exist);
			}
			else
			{
				exist.Sources = exist.Sources.Concat(sp.Sources ?? new List<string>()).Distinct().ToList();
				exist.AccountKeys = exist.AccountKeys.Concat(keys).Distinct().ToList();
				if (string.IsNullOrEmpty(exist.AvatarUrl) && !string.IsNullOrEmpty(sp.AvatarUrl)) exist.AvatarUrl = sp.AvatarUrl;
				exist.LastLoginAtUnix = Math.Max(exist.LastLoginAtUnix, sp.LastLoginAtUnix);
			}
			profileIdMap[sp.Id] = exist.Id;
		}
		if (!string.IsNullOrEmpty(payload.ActiveProfileId) && profileIdMap.TryGetValue(payload.ActiveProfileId, out string mappedActive))
			_settings.ActiveProfileId = mappedActive;
		foreach (string raw in payload.SubscriptionSources)
		{
			string s = (raw ?? string.Empty).Trim();
			if (s.Length == 0 || s.Length > 2048) continue;
			if (!_subscriptionSources.Contains(s)) { _subscriptionSources.Add(s); addedSubs++; }
		}
		foreach (SyncMount m in payload.Mounts)
		{
			if (m == null ||
			    (string.IsNullOrWhiteSpace(m.Url) && string.IsNullOrWhiteSpace(m.Token)) ||
			    (m.Type != "WebDAV" && m.Type != "本地目录" && m.Type != "SMB" &&
			     !BuluskyTV.Windows.Services.CloudDriveService.IsCloudType(m.Type)))
			{
				skippedMounts++;
				continue;
			}
			KeyValuePair<string, MountCredential> existing = _mountCreds.FirstOrDefault(kv =>
				string.Equals(kv.Value.Type, m.Type, StringComparison.OrdinalIgnoreCase) &&
				string.Equals(kv.Value.Url, m.Url, StringComparison.OrdinalIgnoreCase) &&
				string.Equals(kv.Value.Username, m.Username ?? string.Empty, StringComparison.Ordinal));
			if (existing.Key != null)
			{
				existing.Value.Password = m.Password ?? string.Empty;
				existing.Value.Token = m.Token ?? string.Empty;
				existing.Value.RootPath = m.RootPath ?? string.Empty;
				existing.Value.VerifyCert = m.VerifyCert;
				existing.Value.Extra = m.Extra ?? string.Empty;
				existing.Value.AccountName = m.AccountName ?? existing.Value.AccountName;
				existing.Value.AvatarUrl = m.AvatarUrl ?? existing.Value.AvatarUrl;
				if (!string.IsNullOrEmpty(m.ProfileId) && profileIdMap.TryGetValue(m.ProfileId, out string mp1)) existing.Value.ProfileId = mp1;
				BindMountToProfile(existing.Value, activate: false);
				updatedMounts++;
				continue;
			}
			string label = string.IsNullOrWhiteSpace(m.Label)
				? $"[{m.Type}] {MaskMountAddress(m.Url)}（同步）"
				: m.Label.Trim();
			string uniqueLabel = label;
			int suffix = 2;
			while (_mountCreds.ContainsKey(uniqueLabel)) uniqueLabel = label + "（" + suffix++ + "）";
			_mountedSources.Add(uniqueLabel);
			_mountCreds[uniqueLabel] = new MountCredential
			{
				Type = m.Type,
				Url = m.Url ?? string.Empty,
				Username = m.Username ?? string.Empty,
				Password = m.Password ?? string.Empty,
				Token = m.Token ?? string.Empty,
				RootPath = m.RootPath ?? string.Empty,
				VerifyCert = m.VerifyCert,
				Extra = m.Extra ?? string.Empty,
				AccountName = m.AccountName ?? string.Empty,
				AvatarUrl = m.AvatarUrl ?? string.Empty,
				ProfileId = (!string.IsNullOrEmpty(m.ProfileId) && profileIdMap.TryGetValue(m.ProfileId, out string mp2)) ? mp2 : string.Empty
			};
			BindMountToProfile(_mountCreds[uniqueLabel], activate: false);
			addedMounts++;
		}
		_settings.WatchHistory = payload.WatchHistory
			.Concat(_settings.WatchHistory)
			.Where(s => !string.IsNullOrWhiteSpace(s))
			.Distinct(StringComparer.Ordinal)
			.Take(100).ToList();
		_settings.SearchHistory = payload.SearchHistory
			.Concat(_settings.SearchHistory)
			.Where(s => !string.IsNullOrWhiteSpace(s))
			.Distinct(StringComparer.Ordinal)
			.Take(100).ToList();
		SyncAppearance a = payload.Appearance;
		_settings.AppearanceModeIndex = Math.Clamp(a.AppearanceModeIndex, 0, 2);
		if (AppearanceModeCombo != null) ((Selector)AppearanceModeCombo).SelectedIndex = Math.Clamp(a.AppearanceModeIndex, 0, 2);
		_glassOpacityPercent = Math.Clamp(a.GlassStrengthPercent, 25, 100);
		if (GlassOpacitySlider != null) ((RangeBase)GlassOpacitySlider).Value = _glassOpacityPercent;
		HardwareDecodeSwitch.IsOn = a.HardwareDecode;
		DecodeModeRadios.SelectedIndex = Math.Clamp(a.DecodeModeIndex, 0, 2);
		((Selector)RenderBackendCombo).SelectedIndex = Math.Clamp(a.RenderBackendIndex, 0, 1);
		((Selector)HdrModeCombo).SelectedIndex = Math.Clamp(a.HdrModeIndex, 0, 1);
		((Selector)DvPolicyCombo).SelectedIndex = Math.Clamp(a.DvPolicyIndex, 0, 2);
		((RangeBase)HdrNitsSlider).Value = Math.Clamp(a.HdrNits, 200.0, 2000.0);
		((RangeBase)BufferSecondsSlider).Value = Math.Clamp(a.BufferSeconds, 2.0, 30.0);
		LowLatencySwitch.IsOn = a.LowLatency;
		ImmersiveModeSwitch.IsOn = a.ImmersiveMode;
		DolbyEnableSwitch.IsOn = a.DolbyEnabled;
		TopDolbyQuickToggle.IsChecked = a.DolbyEnabled;
		((Selector)AudioPassthroughCombo).SelectedIndex = Math.Clamp(a.AudioPassthroughIndex, 0, 2);
		AutoSkipIntroSwitch.IsOn = a.AutoSkipIntro;
		AutoNextEpisodeSwitch.IsOn = a.AutoNextEpisode;
		ApplyAppearanceMode();
		// v21 设备名单合并：墓碑先行防复活，发送方本人重新扫码视为重新配对
		_settings.Devices ??= new List<DeviceRecord>();
		_settings.RemovedDevices ??= new List<DeviceTombstone>();
		foreach (DeviceTombstone rt in payload.RemovedDevices ?? new List<DeviceTombstone>())
		{
			if (rt == null || string.IsNullOrWhiteSpace(rt.Id) || rt.Id == EnsureLocalDeviceId()) continue;
			DeviceTombstone? localTomb = _settings.RemovedDevices.FirstOrDefault(t => t.Id == rt.Id);
			if (localTomb == null) _settings.RemovedDevices.Add(new DeviceTombstone { Id = rt.Id, RemovedAtUnix = rt.RemovedAtUnix });
			else localTomb.RemovedAtUnix = Math.Max(localTomb.RemovedAtUnix, rt.RemovedAtUnix);
			DeviceRecord? doomed = _settings.Devices.FirstOrDefault(d => d.Id == rt.Id && d.LastSyncUnix <= rt.RemovedAtUnix);
			if (doomed != null) _settings.Devices.Remove(doomed);
			if (_settings.MainDeviceId == rt.Id && !_settings.Devices.Any(d => d.Id == rt.Id)) _settings.MainDeviceId = string.Empty;
		}
		string? incomingMainId = null;
		foreach (SyncDevice sd in payload.Devices ?? new List<SyncDevice>())
		{
			if (sd == null || string.IsNullOrWhiteSpace(sd.Id)) continue;
			MergeDeviceRecord(new DeviceRecord
			{
				Id = sd.Id, Name = sd.Name ?? string.Empty, Platform = sd.Platform ?? string.Empty,
				Kind = sd.Kind ?? "unknown", FirstSeenUnix = sd.FirstSeenUnix, LastSyncUnix = sd.LastSyncUnix
			}, isSenderItself: sd.Id == payload.SenderDeviceId);
			if (sd.IsMain) incomingMainId = sd.Id;
		}
		if (!string.IsNullOrWhiteSpace(payload.SenderDeviceId))
		{
			// 发送方本人登记：最近同步=本次同步时间；旧版无此字段则不登记未知设备
			MergeDeviceRecord(new DeviceRecord
			{
				Id = payload.SenderDeviceId,
				Name = string.IsNullOrWhiteSpace(payload.DeviceName) ? "未命名设备" : payload.DeviceName,
				Platform = string.IsNullOrWhiteSpace(payload.SenderPlatform) ? "未知平台" : payload.SenderPlatform,
				Kind = payload.SenderKind ?? "unknown",
				FirstSeenUnix = payload.SentAtUnix,
				LastSyncUnix = Math.Max(payload.SentAtUnix, DateTimeOffset.UtcNow.ToUnixTimeSeconds())
			}, isSenderItself: true);
		}
		EnsureLocalDeviceRegistered();
		// 主设备标记同步：对方名单里的主设备在本机仍存在时采用；本机刚手动改过也会在下次同步覆盖对方
		if (!string.IsNullOrEmpty(incomingMainId) && _settings.Devices.Any(d => d.Id == incomingMainId))
			_settings.MainDeviceId = incomingMainId;
		EnsureMainDevice();
		if (addedMounts > 0 || updatedMounts > 0) _userDeletedLastMount = false; // v30
		if (addedSubs > 0) _userRemovedLastSubscription = false; // v30
		RefreshProfileUi();
		SaveSettingsToDisk();
		RefreshHistoryCounts();
		RefreshMediaSourceCombo();
		if (addedSubs > 0) _ = ReloadAllSubscriptionsAsync();
		string diskNote = _settingsLoadFailed ? "；注意本机配置此前加载失败，未落盘覆盖" : "；已保存到本机";
		return $"新增订阅 {addedSubs}、新增挂载 {addedMounts}、更新挂载 {updatedMounts}" +
		       (skippedMounts > 0 ? $"、跳过不支持挂载 {skippedMounts}" : string.Empty) +
		       $"，观影记录合并为 {_settings.WatchHistory.Count} 条，外观等设置已应用{diskNote}";
	}

	private async void OnSendSyncClicked(object sender, RoutedEventArgs e)
	{
		string target = SyncTargetAddressBox.Text?.Trim() ?? string.Empty;
		string code = SyncTargetCodeBox.Text?.Trim() ?? string.Empty;
		if (!Regex.IsMatch(code, "^\\d{6}$"))
		{
			SyncStatusText.Text = "发送失败：请输入接收设备显示的 6 位数字配对码";
			return;
		}
		string urlText = target.Contains("://") ? target : "http://" + target;
		if (!Uri.TryCreate(urlText, UriKind.Absolute, out Uri? uri) || string.IsNullOrEmpty(uri.Host))
		{
			SyncStatusText.Text = "发送失败：对方地址无效，请填如 192.168.1.20:9979";
			return;
		}
		var builder = new UriBuilder(uri) { Path = SyncEndpoint, Query = string.Empty, Fragment = string.Empty };
		if (uri.IsDefaultPort) builder.Port = SyncPreferredPort;
		try
		{
			SyncSendButton.IsEnabled = false;
			SyncStatusText.Text = "正在用配对码加密并发送…（订阅与账号密码不以明文传输）";
			string envelope = EncryptSyncPayload(BuildSyncPayload(), code);
			using var http = new HttpClient { Timeout = TimeSpan.FromSeconds(20) };
			using var content = new StringContent(envelope, Encoding.UTF8, "application/json");
			using HttpResponseMessage resp = await http.PostAsync(builder.Uri, content);
			string respBody = await resp.Content.ReadAsStringAsync();
			if (resp.IsSuccessStatusCode)
			{
				SyncTargetCodeBox.Text = string.Empty;
				TouchLocalDeviceSync(); // v21 更新本机最近同步时间并落盘
				SyncStatusText.Text = "发送成功：对方已接收并合并配置，配对码已失效。";
			}
			else
			{
				SyncStatusText.Text = "发送失败：配对码可能已失效，请在对方重新生成。";
			}
		}
		catch (Exception ex)
		{
			SyncStatusText.Text = "发送失败：" + SanitizeUiText(ex.Message) + "（请确认两台设备同一局域网、对方正在等待接收）";
		}
		finally
		{
			SyncSendButton.IsEnabled = true;
		}
	}

	// ===== v16 本地 Bulusky 档案（无后端）=====
	// 任一网盘/媒体服务器/WebDAV/SMB/本地目录挂载成功自动创建或绑定本地档案，
	// 昵称取账号名脱敏，头像取网盘头像或首字母；多网盘同一账号合并同一档案。
	// 这是本地档案不是云端注册账号，凭据只加密存本机、绝不上传。
	private LocalProfile? ActiveProfile() =>
		(_settings.Profiles ?? new List<LocalProfile>()).FirstOrDefault(p => p.Id == _settings.ActiveProfileId);

	private static string MaskAccountName(string raw, string type)
	{
		string name = (raw ?? string.Empty).Trim();
		if (name.Length == 0) return type + "用户";
		int at = name.IndexOf('@');
		if (at > 0)
		{
			string head = name.Substring(0, at);
			string maskedHead = head.Length <= 2 ? head.Substring(0, 1) + "***" : head.Substring(0, 2) + "***";
			return maskedHead + name.Substring(at);
		}
		if (Regex.IsMatch(name, "^\\d{7,}$")) // 手机号等纯数字账号
			return name.Substring(0, 3) + "****" + name.Substring(name.Length - 4);
		if (name.Length <= 2) return name.Substring(0, 1) + "*";
		return name.Substring(0, 1) + "***" + name.Substring(name.Length - 1);
	}

	private static string AccountKeyFor(MountCredential cred)
	{
		string identity = !string.IsNullOrWhiteSpace(cred.Username) ? cred.Username.Trim().ToLowerInvariant()
			: !string.IsNullOrWhiteSpace(cred.AccountName) ? cred.AccountName.Trim().ToLowerInvariant()
			: !string.IsNullOrWhiteSpace(cred.Token) ? "token:" + cred.Token.Trim()
			: (cred.Url ?? string.Empty).Trim().ToLowerInvariant();
		byte[] hash = SHA256.HashData(Encoding.UTF8.GetBytes(cred.Type + "|" + identity));
		return cred.Type + ":" + Convert.ToHexString(hash).Substring(0, 24);
	}

	private LocalProfile BindMountToProfile(MountCredential cred, bool activate)
	{
		_settings.Profiles ??= new List<LocalProfile>();
		string key = AccountKeyFor(cred);
		LocalProfile? profile = _settings.Profiles.FirstOrDefault(p => p.AccountKeys.Contains(key))
			?? _settings.Profiles.FirstOrDefault(p => !string.IsNullOrEmpty(cred.ProfileId) && p.Id == cred.ProfileId);
		// 同一档案多网盘合并：已有活跃档案且新挂载未绑过任何档案时，并入活跃档案
		if (profile == null && activate && ActiveProfile() != null
		    && !_settings.Profiles.Any(p => p.AccountKeys.Contains(key)))
			profile = ActiveProfile();
		long now = DateTimeOffset.UtcNow.ToUnixTimeSeconds();
		if (profile == null)
		{
			string rawName = !string.IsNullOrWhiteSpace(cred.AccountName) ? cred.AccountName : cred.Username;
			profile = new LocalProfile
			{
				Id = Guid.NewGuid().ToString("N"),
				DisplayName = MaskAccountName(rawName, cred.Type),
				AvatarUrl = cred.AvatarUrl ?? string.Empty,
				AvatarInitial = InitialOf(rawName, cred.Type),
				CreatedAtUnix = now,
				LastLoginAtUnix = now
			};
			_settings.Profiles.Add(profile);
		}
		if (!profile.AccountKeys.Contains(key)) profile.AccountKeys.Add(key);
		if (!profile.Sources.Contains(cred.Type)) profile.Sources.Add(cred.Type);
		if (string.IsNullOrEmpty(profile.AvatarUrl) && !string.IsNullOrEmpty(cred.AvatarUrl))
			profile.AvatarUrl = cred.AvatarUrl;
		// 昵称仍是占位名时，用新账号名更新
		if (profile.DisplayName.EndsWith("用户") && (!string.IsNullOrWhiteSpace(cred.AccountName) || !string.IsNullOrWhiteSpace(cred.Username)))
		{
			string rawName = !string.IsNullOrWhiteSpace(cred.AccountName) ? cred.AccountName : cred.Username;
			profile.DisplayName = MaskAccountName(rawName, cred.Type);
			profile.AvatarInitial = InitialOf(rawName, cred.Type);
		}
		profile.LastLoginAtUnix = now;
		cred.ProfileId = profile.Id;
		if (activate || string.IsNullOrEmpty(_settings.ActiveProfileId))
			_settings.ActiveProfileId = profile.Id;
		EnsureLocalDeviceRegistered(); // v21 首次建档案自动注册本机为设备
		return profile;
	}

	private static string InitialOf(string rawName, string type)
	{
		string name = (rawName ?? string.Empty).Trim();
		if (name.Length == 0) name = type;
		return name.Substring(0, 1).ToUpperInvariant();
	}

	private void RefreshProfileUi()
	{
		LocalProfile? active = ActiveProfile();
		if (ProfileTopNameText != null)
			ProfileTopNameText.Text = active?.DisplayName ?? "未登录";
		if (ProfileTopInitialText != null)
			ProfileTopInitialText.Text = active?.AvatarInitial ?? "B";
		if (ProfileTopAvatarImage != null)
		{
			ProfileTopAvatarImage.Source = (!string.IsNullOrEmpty(active?.AvatarUrl)
				&& Uri.TryCreate(active!.AvatarUrl, UriKind.Absolute, out Uri? avatarUri))
				? new BitmapImage(avatarUri) : null;
		}
		if (ProfilePanelNameText != null)
			ProfilePanelNameText.Text = active == null ? "尚未登录本地档案" : active.DisplayName;
		if (ProfilePanelInitialText != null)
			ProfilePanelInitialText.Text = active?.AvatarInitial ?? "B";
		if (ProfilePanelAvatarImage != null)
		{
			ProfilePanelAvatarImage.Source = (!string.IsNullOrEmpty(active?.AvatarUrl)
				&& Uri.TryCreate(active!.AvatarUrl, UriKind.Absolute, out Uri? panelUri))
				? new BitmapImage(panelUri) : null;
		}
		if (ProfilePanelSourceText != null)
		{
			ProfilePanelSourceText.Text = active == null
				? "挂载网盘后自动创建"
				: "已绑定来源：" + string.Join("、", active.Sources)
				  + $" · 已挂载 {_mountCreds.Values.Count(c => c.ProfileId == active.Id)} 个文件源";
		}
		if (ProfileListPanel != null)
		{
			ProfileListPanel.Children.Clear();
			foreach (LocalProfile p in (_settings.Profiles ?? new List<LocalProfile>())
			         .OrderByDescending(p => p.LastLoginAtUnix))
			{
				bool isActive = p.Id == _settings.ActiveProfileId;
				var row = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 10 };
				row.Children.Add(new TextBlock
				{
					Text = (isActive ? "● " : "○ ") + p.DisplayName + "（" + string.Join("、", p.Sources) + "）",
					VerticalAlignment = VerticalAlignment.Center,
					Foreground = new SolidColorBrush(global::Windows.UI.Color.FromArgb(255, 245, 248, 255))
				});
				if (!isActive)
				{
					var switchBtn = new Button { Content = "切换", Tag = p.Id, Padding = new Thickness(14, 5, 14, 5), CornerRadius = new CornerRadius(999), BorderThickness = new Thickness(0), Background = RefractionGlassBrushResource(), Foreground = new SolidColorBrush(global::Windows.UI.Color.FromArgb(255, 245, 248, 255)) };
					switchBtn.Click += OnSwitchProfileClicked;
					row.Children.Add(switchBtn);
				}
				ProfileListPanel.Children.Add(row);
			}
		}
		if (ProfileSignOutButton != null)
			ProfileSignOutButton.IsEnabled = active != null;
		RefreshDevicesUi(); // v21 登录设备管理区随档案刷新
	}

	private void OnProfileButtonClicked(object sender, RoutedEventArgs e)
	{
		// v48: 我的 is its own page (profile + devices), not a settings category.
		if (_isFullscreen) SetFullscreen(false);
		ExitImmersivePlayback();
		if (SearchOverlayPanel != null) SearchOverlayPanel.Visibility = Visibility.Collapsed;
		ApplyMineMode(true);
		SettingsOverlayPanel.Visibility = Visibility.Visible;
		if (MediaBrowserGrid != null) MediaBrowserGrid.Visibility = Visibility.Collapsed;
		HomeWorkspaceGrid.Visibility = Visibility.Collapsed;
		SetActiveTopTab("mine");
		RefreshProfileUi();
		RefreshMinePage();
		SyncHiddenPrivacySection();
		UpdateVideoVisibility();
	}

	// ===== v49 我的：观看记录 + 喜欢的节目 (favorites), real stored data =====
	private bool IsFavoriteTitle(string? name) =>
		!string.IsNullOrWhiteSpace(name) && (_settings.FavoriteTitles ?? new List<string>()).Contains(name);

	private void ToggleFavoriteTitle(string? name)
	{
		if (string.IsNullOrWhiteSpace(name)) return;
		_settings.FavoriteTitles ??= new List<string>();
		if (_settings.FavoriteTitles.Remove(name))
			ShowCinemaToast($"已取消喜欢：{name}");
		else
		{
			_settings.FavoriteTitles.Insert(0, name);
			ShowCinemaToast($"已加入喜欢：{name}");
		}
		SaveSettingsToDisk();
		RefreshFavoriteButtons();
		if (_mineMode && SettingsOverlayPanel.Visibility == Visibility.Visible) RefreshMinePage();
	}

	private void RefreshFavoriteButtons()
	{
		bool dockFav = IsFavoriteTitle(_currentChannel?.Name);
		if (CapFavoriteIcon != null) CapFavoriteIcon.Glyph = dockFav ? "\uE735" : "\uE734";
		if (CapFavoriteText != null) CapFavoriteText.Text = dockFav ? "已喜欢" : "喜欢";
		if (_liveFocusActive) UpdateLiveFocusDockLabels(); // v56
		if (LibraryDetailFavBtn != null)
			LibraryDetailFavBtn.Content = IsFavoriteTitle(_detailCatalogItem?.Title) ? "★ 已喜欢" : "☆ 喜欢";
	}

	private void OnCapFavoriteClicked(object sender, RoutedEventArgs e)
	{
		if (_currentChannel == null) { ShowCinemaToast("先播放一个节目再点喜欢"); return; }
		if (IsChannelProtected(_currentChannel)) { ShowCinemaToast("受保护频道不能加入喜欢"); return; }
		ToggleFavoriteTitle(_currentChannel.Name);
	}

	private void OnDetailFavoriteClicked(object sender, RoutedEventArgs e)
	{
		if (_detailCatalogItem == null) return;
		ToggleFavoriteTitle(_detailCatalogItem.Title);
	}

	private FrameworkElement BuildMineCard(string name, bool isFavorite)
	{
		// Resolve against real library / channels; protected stays hidden while locked.
		var item = _allCatalogItems.FirstOrDefault(i => i.Title == name
			&& (_p01PrivacySessionUnlocked || (!IsProtectedGroupName(i.Category) && !IsProtectedGroupName(i.FolderPath ?? "") && !IsProtectedGroupName(i.Title ?? ""))));
		var channel = item == null
			? _allChannels.FirstOrDefault(ch => ch.Name == name && (_p01PrivacySessionUnlocked || !IsChannelProtected(ch)))
			: null;
		string subtitle = item != null ? (item.Category ?? "影视")
			: channel != null ? (string.IsNullOrWhiteSpace(channel.EpgNow) ? channel.Group : channel.EpgNow)
			: "已不在库中";
		var poster = new Grid { Width = 150, Height = 225 };
		var bg = new Border { CornerRadius = new CornerRadius(14) };
		bg.Background = new LinearGradientBrush
		{
			StartPoint = new global::Windows.Foundation.Point(0, 0),
			EndPoint = new global::Windows.Foundation.Point(1, 1),
			GradientStops =
			{
				new GradientStop { Color = global::Windows.UI.Color.FromArgb(255, 27, 42, 34), Offset = 0 },
				new GradientStop { Color = global::Windows.UI.Color.FromArgb(255, 13, 19, 15), Offset = 1 }
			}
		};
		poster.Children.Add(bg);
		poster.Children.Add(new TextBlock
		{
			Text = name, Foreground = new SolidColorBrush(global::Windows.UI.Color.FromArgb(255, 255, 255, 255)),
			FontFamily = new FontFamily("SimSun"), FontSize = 17, FontWeight = Microsoft.UI.Text.FontWeights.SemiBold,
			TextAlignment = TextAlignment.Center, TextWrapping = TextWrapping.Wrap,
			VerticalAlignment = VerticalAlignment.Center, Margin = new Thickness(14, 0, 14, 0)
		});
		if (item != null && !string.IsNullOrWhiteSpace(item.PosterDisplayPath))
		{
			try
			{
				poster.Children.Add(new Image
				{
					Source = new Microsoft.UI.Xaml.Media.Imaging.BitmapImage(new Uri(item.PosterDisplayPath)),
					Stretch = Stretch.UniformToFill
				});
			}
			catch { }
		}
		var stack = new StackPanel { Spacing = 6, Width = 150 };
		stack.Children.Add(poster);
		stack.Children.Add(new TextBlock
		{
			Text = name, FontSize = 14, FontWeight = Microsoft.UI.Text.FontWeights.SemiBold,
			Foreground = new SolidColorBrush(global::Windows.UI.Color.FromArgb(255, 245, 248, 255)),
			TextTrimming = TextTrimming.CharacterEllipsis
		});
		stack.Children.Add(new TextBlock
		{
			Text = subtitle, FontSize = 12,
			Foreground = new SolidColorBrush(global::Windows.UI.Color.FromArgb(255, 148, 163, 184)),
			TextTrimming = TextTrimming.CharacterEllipsis
		});
		var btn = new Button
		{
			Content = stack, Background = new SolidColorBrush(global::Windows.UI.Color.FromArgb(0, 0, 0, 0)),
			BorderThickness = new Thickness(0), Padding = new Thickness(0),
			HorizontalContentAlignment = HorizontalAlignment.Left
		};
		btn.Click += (_, _) =>
		{
			if (item != null)
			{
				OnTopNavLibraryClicked(this, new RoutedEventArgs());
				ShowLibraryDetail(item);
			}
			else if (channel != null)
			{
				OnTopNavLiveClicked(this, new RoutedEventArgs());
				PlayChannel(channel);
			}
			else ShowCinemaToast("这个节目已不在库中");
		};
		var wrap = new Grid();
		wrap.Children.Add(btn);
		var remove = new Button
		{
			Content = "✕", Width = 28, Height = 28, Padding = new Thickness(0),
			CornerRadius = new CornerRadius(14), BorderThickness = new Thickness(0),
			Background = new SolidColorBrush(global::Windows.UI.Color.FromArgb(160, 0, 0, 0)),
			Foreground = new SolidColorBrush(global::Windows.UI.Color.FromArgb(255, 255, 255, 255)),
			FontSize = 12, HorizontalAlignment = HorizontalAlignment.Right,
			VerticalAlignment = VerticalAlignment.Top, Margin = new Thickness(0, 6, 6, 0)
		};
		remove.Click += (_, _) =>
		{
			if (isFavorite) ToggleFavoriteTitle(name);
			else
			{
				_settings.WatchHistory.Remove(name);
				SaveSettingsToDisk();
				RefreshHistoryCounts();
				RefreshMinePage();
			}
		};
		wrap.Children.Add(remove);
		return wrap;
	}

	private void RefreshMinePage()
	{
		if (MineHistoryRow == null || MineFavoritesRow == null) return;
		var history = (_settings.WatchHistory ?? new List<string>())
			.Where(n => _p01PrivacySessionUnlocked || !_allChannels.Any(ch => ch.Name == n && IsChannelProtected(ch)))
			.Take(30).ToList();
		MineHistoryRow.Children.Clear();
		foreach (string name in history) MineHistoryRow.Children.Add(BuildMineCard(name, false));
		if (MineHistoryEmptyText != null)
			MineHistoryEmptyText.Visibility = history.Count == 0 ? Visibility.Visible : Visibility.Collapsed;
		var favorites = (_settings.FavoriteTitles ?? new List<string>())
			.Where(n => _p01PrivacySessionUnlocked || !_allChannels.Any(ch => ch.Name == n && IsChannelProtected(ch)))
			.Take(30).ToList();
		MineFavoritesRow.Children.Clear();
		foreach (string name in favorites) MineFavoritesRow.Children.Add(BuildMineCard(name, true));
		if (MineFavoritesEmptyText != null)
			MineFavoritesEmptyText.Visibility = favorites.Count == 0 ? Visibility.Visible : Visibility.Collapsed;
	}

	private void OnSwitchProfileClicked(object sender, RoutedEventArgs e)
	{
		if (sender is Button btn && btn.Tag is string id
		    && (_settings.Profiles ?? new List<LocalProfile>()).Any(p => p.Id == id))
		{
			_settings.ActiveProfileId = id;
			SaveSettingsToDisk(); // 只切档案，不动任何挂载
			RefreshProfileUi();
			if (ProfileStatusText != null)
				ProfileStatusText.Text = $"已切换到「{ActiveProfile()?.DisplayName}」";
		}
	}

	private void OnSignOutProfileClicked(object sender, RoutedEventArgs e)
	{
		// 退出档案只清活跃状态，不删挂载、不删凭据、不删档案本身
		_settings.ActiveProfileId = string.Empty;
		SaveSettingsToDisk();
		RefreshProfileUi();
		if (ProfileStatusText != null)
			ProfileStatusText.Text = "已退出档案，挂载保留。";
	}

	private void CommitMountEntry(string newLabel, MountCredential cred)
	{
		string? editedOldKey = string.IsNullOrEmpty(_editingMountKey) ? null : _editingMountKey;
		if (!string.IsNullOrEmpty(_editingMountKey))
		{
			int num = _mountedSources.IndexOf(_editingMountKey);
			_mountCreds.Remove(_editingMountKey);
			if (num >= 0)
			{
				_mountedSources[num] = newLabel;
			}
			else
			{
				_mountedSources.Add(newLabel);
			}
			_editingMountKey = null;
			if (AddMountButton != (Button)null)
			{
				((ContentControl)AddMountButton).Content = "测试并挂载";
			}
			if (CancelEditMountButton != (Button)null)
			{
				((UIElement)CancelEditMountButton).Visibility = (Visibility)1;
			}
		}
		else
		{
			_mountedSources.Add(newLabel);
		}
		_userDeletedLastMount = false; // v30 已有挂载，恢复保存保护
		RefreshMountedListHeader();
		BindMountToProfile(cred, activate: true); // v16 挂载成功自动登录本地档案
		_mountCreds[newLabel] = cred;
		RefreshProfileUi();
		// v35: 编辑挂载（地址/账号变更）删旧目录缓存段并重扫；新挂载标记待检查
		_catalogBackgroundRefreshDone = false;
		if (editedOldKey != null)
		{
			_allCatalogItems.RemoveAll(i => i.SourceMountKey == editedOldKey);
			RemoveCatalogCacheMount(editedOldKey);
			_ = ScanCatalogForActiveMountAsync(cred, forceFullScan: true);
		}
	}

	private void OnEditMountSourceClicked(object sender, RoutedEventArgs e)
	{
		Button val = (Button)((sender is Button) ? sender : null);
		if (val == null || !(((FrameworkElement)val).Tag is string text))
		{
			return;
		}
		_editingMountKey = text;
		if (_mountCreds.TryGetValue(text, out MountCredential value))
		{
			SelectMountTypeByName(value.Type);
			UpdateMountFormForType(value.Type);
			MountAddressBox.Text = value.Url;
			MountUsernameBox.Text = value.Username;
			MountPasswordBox.Password = value.Password;
			if (MountVerifyCertSwitch != null) MountVerifyCertSwitch.IsOn = value.VerifyCert;
			if (MountTokenBox != null) MountTokenBox.Password = value.Token;
			if (MountPathBox != null && !string.IsNullOrEmpty(value.RootPath)) MountPathBox.Text = value.RootPath;
		}
		else
		{
			Match match = Regex.Match(text, "^\\[([^\\]]+)\\]");
			if (match.Success)
			{
				SelectMountTypeByName(match.Groups[1].Value);
			}
			Match match2 = Regex.Match(text, "(https?://[^\\s（]+|[A-Za-z]:\\\\[^\\s（]+)");
			MountAddressBox.Text = (match2.Success ? match2.Groups[1].Value : string.Empty);
			MountUsernameBox.Text = string.Empty;
			MountPasswordBox.Password = string.Empty;
		}
		((ContentControl)AddMountButton).Content = "保存修改";
		((UIElement)CancelEditMountButton).Visibility = (Visibility)0;
		MountStatusText.Text = "正在编辑该挂载源，修改完成后点击「保存修改」重新校验并覆盖原记录";
	}

	private void OnCancelEditMountClicked(object sender, RoutedEventArgs e)
	{
		_editingMountKey = null;
		MountAddressBox.Text = string.Empty;
		MountUsernameBox.Text = string.Empty;
		MountPasswordBox.Password = string.Empty;
		if (MountTokenBox != null) MountTokenBox.Password = string.Empty;
		((ContentControl)AddMountButton).Content = "测试并挂载";
		((UIElement)CancelEditMountButton).Visibility = (Visibility)1;
		MountStatusText.Text = "已取消编辑";
	}

	private void OnDeleteMountSourceClicked(object sender, RoutedEventArgs e)
	{
		Button val = (Button)((sender is Button) ? sender : null);
		if (val != null && ((FrameworkElement)val).Tag is string text)
		{
			if (_editingMountKey == text)
			{
				OnCancelEditMountClicked(sender, e);
			}
			_mountCreds.Remove(text);
			_mountedSources.Remove(text);
			if (_mountedSources.Count == 0 && _mountCreds.Count == 0) _userDeletedLastMount = true; // v30 主动删除，允许空状态落盘
			_allCatalogItems.RemoveAll(i => i.SourceMountKey == text);
			RemoveCatalogCacheMount(text); // v35: 删挂载同步删目录缓存段
			if (_activeMount != null && !_mountCreds.ContainsValue(_activeMount)) _activeMount = null;
			SaveSettingsToDisk();
			RefreshMediaSourceCombo();
			RefreshProfileUi(); // 档案保留，只更新已挂载计数
			ApplyCatalogFilters();
			RefreshMountedListHeader();
			MountStatusText.Text = "已删除该挂载源，海报墙已移除其条目（本地档案保留）";
		}
	}

	private void OnRefreshMountSourceClicked(object sender, RoutedEventArgs e)
	{
		if (sender is Button btn && btn.Tag is string text &&
		    _mountCreds.TryGetValue(text, out MountCredential cred))
		{
			_activeMount = cred;
			MountStatusText.Text = $"正在刷新「{text}」并合并扫描全部已挂载源...";
			_metaCache.Clear();
			_ = ScanCatalogForActiveMountAsync(cred, forceFullScan: true); // v35 手动刷新强制全量
		}
	}

	private void SelectMountTypeByName(string typeName)
	{
		for (int i = 0; i < ((ItemsControl)MountTypeCombo).Items.Count; i++)
		{
			object obj = ((ItemsControl)MountTypeCombo).Items[i];
			ComboBoxItem val = (ComboBoxItem)((obj is ComboBoxItem) ? obj : null);
			if (val != null && string.Equals(((ContentControl)val).Content?.ToString(), typeName, StringComparison.OrdinalIgnoreCase))
			{
				((Selector)MountTypeCombo).SelectedIndex = i;
				break;
			}
		}
	}

	private void SetActiveTopTab(string tab)
	{
		// v33 完全照搬 Panda：首页/频道/直播/我的文字导航，选中绿字+绿下划线；
		// library->首页，live->直播，settings->我的（设置从我的进）。
		SolidColorBrush transparent = new SolidColorBrush(Color.FromArgb((byte)0, (byte)0, (byte)0, (byte)0));
		SolidColorBrush green = new SolidColorBrush(Color.FromArgb((byte)255, (byte)52, (byte)224, (byte)122));
		SolidColorBrush white = new SolidColorBrush(Color.FromArgb((byte)255, (byte)255, (byte)255, (byte)255));
		if (NavLibraryBtn != (Button)null)
		{
			((Control)NavLibraryBtn).Background = (Brush)(object)transparent;
			((Control)NavLibraryBtn).Foreground = (Brush)(object)((tab == "library") ? green : white);
		}
		if (NavLibraryUnderline != null)
			NavLibraryUnderline.Visibility = tab == "library" ? Visibility.Visible : Visibility.Collapsed;
		if (NavChannelBtn != (Button)null)
		{
			((Control)NavChannelBtn).Background = (Brush)(object)transparent;
			((Control)NavChannelBtn).Foreground = (Brush)(object)white;
		}
		if (NavLiveBtn != (Button)null)
		{
			((Control)NavLiveBtn).Background = (Brush)(object)transparent;
			((Control)NavLiveBtn).Foreground = (Brush)(object)((tab == "live") ? green : white);
		}
		if (NavLiveUnderline != null)
			NavLiveUnderline.Visibility = tab == "live" ? Visibility.Visible : Visibility.Collapsed;
		if (NavMineText != null)
			NavMineText.Foreground = (Brush)(object)((tab == "mine") ? green : white);
		if (NavMineUnderline != null)
			NavMineUnderline.Visibility = tab == "mine" ? Visibility.Visible : Visibility.Collapsed;
		// v34: top-right settings capsule, aurora highlight while in settings
		SolidColorBrush aurora = new SolidColorBrush(Color.FromArgb((byte)255, (byte)43, (byte)217, (byte)167));
		if (NavSettingsBtn != (Button)null)
		{
			// v20: unfocused = text only, no dark tray; selected page keeps a light accent tint
			((Control)NavSettingsBtn).Background = (Brush)(object)(tab == "settings"
				? new SolidColorBrush(Color.FromArgb((byte)51, (byte)43, (byte)217, (byte)167))
				: new SolidColorBrush(Color.FromArgb((byte)0, (byte)255, (byte)255, (byte)255)));
			((Control)NavSettingsBtn).BorderBrush = (Brush)(object)(tab == "settings"
				? aurora
				: new SolidColorBrush(Color.FromArgb((byte)0, (byte)255, (byte)255, (byte)255)));
		}
		if (NavSettingsIcon != null)
			NavSettingsIcon.Foreground = (Brush)(object)((tab == "settings") ? aurora : white);
		if (NavSettingsText != null)
			NavSettingsText.Foreground = (Brush)(object)((tab == "settings") ? aurora : white);
	}

	// v33 Panda「频道▾」下拉：选分类进影视库筛选页，复用首页+筛选现成路径
	private void OnNavChannelCategoryClicked(object sender, RoutedEventArgs e)
	{
		string cat = (sender is MenuFlyoutItem item && item.Tag is string tag && !string.IsNullOrWhiteSpace(tag)) ? tag : "全部";
		_selFilterCat = cat;
		OnTopNavLibraryClicked(sender, e);
		OnShowLibraryFilterClicked(sender, e);
		RebuildAllFilterPills();
		ApplyCatalogFilters();
	}

	private void RefreshMediaSourceCombo()
	{
		if (!(MediaSourceCombo == (ComboBox)null))
		{
			((ItemsControl)MediaSourceCombo).ItemsSource = _mountedSources;
			if (_mountedSources.Count > 0 && ((Selector)MediaSourceCombo).SelectedIndex < 0)
			{
				((Selector)MediaSourceCombo).SelectedIndex = 0;
			}
		}
	}

	private void OnMediaSourceComboChanged(object sender, SelectionChangedEventArgs e)
	{
		ComboBox mediaSourceCombo = MediaSourceCombo;
		if (((mediaSourceCombo != null) ? ((Selector)mediaSourceCombo).SelectedItem : null) is string displayText)
		{
			OpenMountByDisplayText(displayText);
		}
	}
        private List<BuluskyTV.Windows.Services.MediaCatalogItem> _allCatalogItems = new();
        // v35: persistent catalog index cache (catalog-cache.json next to
        // settings.json). Updating the app no longer forces a full rescan:
        // cached items go on the wall immediately, a background scan then
        // compares and only replaces what changed.
        private bool _catalogCacheLoaded;
        private bool _catalogBackgroundRefreshDone;
        private readonly Dictionary<string, DateTimeOffset> _catalogCacheSavedAtByMount =
            new(StringComparer.OrdinalIgnoreCase);
        private readonly object _catalogCacheLock = new object();
        // v37: cache saves run on a background chain (snapshot on caller,
        // JSON serialize + file IO off the UI thread); library refreshes
        // requested while settings is open are deferred via dirty flag.
        private Task _catalogCacheSaveChain = Task.CompletedTask;
        private bool _libraryHomeDirty;
        private string CatalogCachePath => Path.Combine(_dataDir, "catalog-cache.json");

        private sealed class CatalogCacheFile
        {
                public int Version { get; set; } = 1;
                public DateTimeOffset SavedAtUtc { get; set; }
                public Dictionary<string, CatalogCacheMount> Mounts { get; set; } = new();
        }
        private sealed class CatalogCacheMount
        {
                public DateTimeOffset SavedAtUtc { get; set; }
                // v20 completeness: null = legacy cache without metadata.
                // Partial saves set false and never refresh LastCompleteAtUtc,
                // so an interrupted scan cannot masquerade as complete.
                public bool? Complete { get; set; }
                public DateTimeOffset? LastCompleteAtUtc { get; set; }
                public List<CatalogCacheItem> Items { get; set; } = new();
        }
        private sealed class CatalogCacheItem
        {
                public string Id { get; set; } = "";
                public string Title { get; set; } = "";
                public string Category { get; set; } = "";
                public string Genre { get; set; } = "";
                public string Region { get; set; } = "";
                public string Year { get; set; } = "";
                public string Rating { get; set; } = "";
                public string SubtitleInfo { get; set; } = "";
                public string QualityTag { get; set; } = "";
                public string PosterUrl { get; set; } = "";
                public string? PosterLocalPath { get; set; }
                public string Overview { get; set; } = ""; // v59
                public string ReleaseDate { get; set; } = "";
                public int DurationMinutes { get; set; }
                public List<string> CastNames { get; set; } = new();
                public List<string> CastThumbUrls { get; set; } = new(); // v60
                public string BackdropUrl { get; set; } = "";
                public string? BackdropLocalPath { get; set; }
                public string PlayUrl { get; set; } = "";
                public string FolderPath { get; set; } = "";
                public string SourceName { get; set; } = "";
                public string SourceType { get; set; } = "";
                public string SourceMountKey { get; set; } = "";
                public string RemoteFileId { get; set; } = "";
                public DateTimeOffset LastModified { get; set; }
                public List<CatalogCacheEpisode> Episodes { get; set; } = new();
        }
        private sealed class CatalogCacheEpisode
        {
                public string Name { get; set; } = "";
                public string PlayUrl { get; set; } = "";
                public int Season { get; set; } = 1;
                public int Episode { get; set; } = 1;
                public long SizeBytes { get; set; }
        }

        private CatalogCacheFile? ReadCatalogCacheFile()
        {
                try
                {
                        if (!File.Exists(CatalogCachePath)) return null;
                        var cache = JsonSerializer.Deserialize<CatalogCacheFile>(
                                File.ReadAllText(CatalogCachePath),
                                new JsonSerializerOptions { PropertyNameCaseInsensitive = true });
                        if (cache == null || cache.Version < 1 || cache.Version > 1 || cache.Mounts == null)
                                return null;
                        return cache;
                }
                catch { return null; } // corrupt cache: ignore, full scan rewrites it
        }

        private HashSet<string> CurrentMountLabels() =>
                new(_mountedSources.Concat(_mountCreds.Keys), StringComparer.OrdinalIgnoreCase);

        // v74: a rescan builds fresh items with no PosterLocalPath/overview;
        // replacing the wall with them wiped every downloaded/scraped poster
        // (Popcorn keeps them locally and shows them offline). Carry the
        // preserved fields across by stable identity before replacing.
        private static void MergePreservedCatalogMetadata(
            List<BuluskyTV.Windows.Services.MediaCatalogItem> oldItems,
            List<BuluskyTV.Windows.Services.MediaCatalogItem> freshItems)
        {
            try
            {
                if (oldItems == null || freshItems == null || oldItems.Count == 0) return;
                var byKey = new Dictionary<string, BuluskyTV.Windows.Services.MediaCatalogItem>(StringComparer.OrdinalIgnoreCase);
                foreach (var o in oldItems)
                {
                    foreach (string key in CatalogIdentityKeys(o))
                        if (!byKey.ContainsKey(key)) byKey[key] = o;
                }
                foreach (var f in freshItems)
                {
                    BuluskyTV.Windows.Services.MediaCatalogItem? o = null;
                    foreach (string key in CatalogIdentityKeys(f))
                        if (byKey.TryGetValue(key, out o)) break;
                    if (o == null || ReferenceEquals(o, f)) continue;
                    if ((string.IsNullOrWhiteSpace(f.PosterLocalPath) || !File.Exists(f.PosterLocalPath))
                        && !string.IsNullOrWhiteSpace(o.PosterLocalPath) && File.Exists(o.PosterLocalPath))
                        f.PosterLocalPath = o.PosterLocalPath;
                    if ((string.IsNullOrWhiteSpace(f.BackdropLocalPath) || !File.Exists(f.BackdropLocalPath))
                        && !string.IsNullOrWhiteSpace(o.BackdropLocalPath) && File.Exists(o.BackdropLocalPath))
                        f.BackdropLocalPath = o.BackdropLocalPath;
                    if (string.IsNullOrWhiteSpace(f.PosterUrl)) f.PosterUrl = o.PosterUrl ?? "";
                    if (string.IsNullOrWhiteSpace(f.BackdropUrl)) f.BackdropUrl = o.BackdropUrl ?? "";
                    if (string.IsNullOrWhiteSpace(f.Overview)) f.Overview = o.Overview ?? "";
                    if (string.IsNullOrWhiteSpace(f.ReleaseDate)) f.ReleaseDate = o.ReleaseDate ?? "";
                    if (f.DurationMinutes <= 0) f.DurationMinutes = o.DurationMinutes;
                    if (string.IsNullOrWhiteSpace(f.Rating)) f.Rating = o.Rating ?? "";
                    if ((f.CastNames == null || f.CastNames.Count == 0) && o.CastNames != null && o.CastNames.Count > 0)
                    { f.CastNames = o.CastNames; f.CastThumbUrls = o.CastThumbUrls ?? new List<string>(); }
                }
            }
            catch { }
        }

        private static IEnumerable<string> CatalogIdentityKeys(BuluskyTV.Windows.Services.MediaCatalogItem i)
        {
            if (!string.IsNullOrWhiteSpace(i.PlayUrl)) yield return "url:" + i.PlayUrl.Trim();
            if (!string.IsNullOrWhiteSpace(i.RemoteFileId)) yield return "rid:" + i.SourceMountKey + "|" + i.RemoteFileId.Trim();
            yield return "ft:" + (i.FolderPath ?? "") + "|" + (i.Title ?? "").Trim();
        }

        // v74: posters already on disk must show immediately, even offline and
        // even if catalog-cache.json lost the paths. Re-attach by the same
        // title-hash / poster-url-hash file names the downloaders write.
        private int AttachLocalPosterCache(List<BuluskyTV.Windows.Services.MediaCatalogItem> items)
        {
            int attached = 0;
            try
            {
                string dir = Path.Combine(_dataDir, "PosterCache");
                if (!Directory.Exists(dir)) return 0;
                foreach (var item in items)
                {
                    if (!string.IsNullOrWhiteSpace(item.PosterLocalPath) && File.Exists(item.PosterLocalPath)) continue;
                    string? found = null;
                    string title = (item.Title ?? "").Trim();
                    if (title.Length > 0)
                    {
                        string hash = Convert.ToHexString(System.Security.Cryptography.SHA256.HashData(
                            System.Text.Encoding.UTF8.GetBytes(title))).Substring(0, 16);
                        string candidate = Path.Combine(dir, hash + ".jpg");
                        if (File.Exists(candidate) && new FileInfo(candidate).Length >= 1024) found = candidate;
                    }
                    if (found == null && !string.IsNullOrWhiteSpace(item.PosterUrl)
                        && item.PosterUrl.StartsWith("http", StringComparison.OrdinalIgnoreCase))
                    {
                        string hash = Convert.ToHexString(System.Security.Cryptography.SHA256.HashData(
                            System.Text.Encoding.UTF8.GetBytes(item.PosterUrl))).Substring(0, 16);
                        foreach (string ext in new[] { ".jpg", ".jpeg", ".png", ".webp" })
                        {
                            string candidate = Path.Combine(dir, hash + ext);
                            if (File.Exists(candidate) && new FileInfo(candidate).Length >= 1024) { found = candidate; break; }
                        }
                    }
                    if (found != null) { item.PosterLocalPath = found; attached++; }
                }
            }
            catch { }
            return attached;
        }

        private void LoadCatalogCacheFromDisk()
        {
                try
                {
                        var labels = CurrentMountLabels();
                        if (labels.Count == 0) return;
                        var cache = ReadCatalogCacheFile();
                        if (cache == null) return;
                        var items = new List<BuluskyTV.Windows.Services.MediaCatalogItem>();
                        bool cleaned = false;
                        foreach (var kv in cache.Mounts)
                        {
                                if (!labels.Contains(kv.Key) || kv.Value == null)
                                {
                                        cleaned = true; // mount deleted: its cache never shows
                                        continue;
                                }
                                _catalogCacheSavedAtByMount[kv.Key] = kv.Value.SavedAtUtc;
                                _catalogCompletenessByMount[kv.Key] = new CatalogCompleteness
                                {
                                        Complete = kv.Value.Complete,
                                        LastCompleteAtUtc = kv.Value.LastCompleteAtUtc
                                };
                                foreach (var dto in kv.Value.Items ?? new List<CatalogCacheItem>())
                                {
                                        if (dto == null) continue;
                                        items.Add(new BuluskyTV.Windows.Services.MediaCatalogItem
                                        {
                                                Id = string.IsNullOrWhiteSpace(dto.Id) ? Guid.NewGuid().ToString("N") : dto.Id,
                                                Title = dto.Title ?? "",
                                                Category = dto.Category ?? "",
                                                Genre = dto.Genre ?? "",
                                                Region = dto.Region ?? "",
                                                Year = dto.Year ?? "",
                                                Rating = dto.Rating ?? "",
                                                SubtitleInfo = dto.SubtitleInfo ?? "",
                                                QualityTag = dto.QualityTag ?? "",
                                                PosterUrl = dto.PosterUrl ?? "",
                                                PosterLocalPath = dto.PosterLocalPath,
                                                Overview = dto.Overview ?? "",
                                                ReleaseDate = dto.ReleaseDate ?? "",
                                                DurationMinutes = dto.DurationMinutes,
                                                CastNames = dto.CastNames ?? new List<string>(),
                                                CastThumbUrls = dto.CastThumbUrls ?? new List<string>(),
                                                BackdropUrl = dto.BackdropUrl ?? "",
                                                BackdropLocalPath = dto.BackdropLocalPath,
                                                PlayUrl = dto.PlayUrl ?? "",
                                                FolderPath = dto.FolderPath ?? "",
                                                SourceName = string.IsNullOrWhiteSpace(dto.SourceName) ? kv.Key : dto.SourceName,
                                                SourceType = dto.SourceType ?? "",
                                                SourceMountKey = kv.Key,
                                                RemoteFileId = dto.RemoteFileId ?? "",
                                                LastModified = dto.LastModified,
                                                Episodes = (dto.Episodes ?? new List<CatalogCacheEpisode>())
                                                        .Where(e => e != null)
                                                        .Select(e => new BuluskyTV.Windows.Services.MediaEpisodeItem
                                                        {
                                                                Name = e.Name ?? "",
                                                                PlayUrl = e.PlayUrl ?? "",
                                                                Season = e.Season,
                                                                Episode = e.Episode,
                                                                SizeBytes = e.SizeBytes
                                                        }).ToList()
                                        });
                                }
                        }
                        if (items.Count > 0)
                        {
                                // v20: cached wall first, always. Whether an
                                // incremental check runs is decided by the
                                // 12h / incomplete policy at scan entry.
                                AttachLocalPosterCache(items); // v74: offline posters from disk
                                _allCatalogItems = DedupeCatalogItems(
                                        items.OrderByDescending(i => i.LastModified).ToList());
                                _catalogCacheLoaded = true;
                                _libraryScanSummary = CatalogHasIncompleteCache
                                        ? $"上次扫描未完成，已显示 {_allCatalogItems.Count} 部，打开影视库后后台增量续扫"
                                        : $"已显示上次扫描的 {_allCatalogItems.Count} 部";
                        }
                        else if (cache.Mounts.Count > 0)
                        {
                                // Complete-but-empty segments still count as a
                                // loaded cache so the 12h policy can skip a
                                // pointless rescan of a truly empty library.
                                _catalogCacheLoaded = true;
                        }
                        if (cleaned) SaveCatalogCacheToDisk(new List<string>());
                }
                catch { /* cache is an accelerator only; failure falls back to scan */ }
        }

        // successfulLabels: mounts whose fresh scan may replace their cache
        // segment. Failed/cancelled mounts keep their old segment untouched.
        // forceRemoveLabels: segments to drop even if the label still exists
        // (mount edited). Atomic tmp+replace; failure never crashes.
        // v20 save modes per mount segment:
        //  successfulLabels = complete scan finished (deletions may apply)
        //  partialLabels    = interrupted/in-progress (Complete=false,
        //                     LastCompleteAtUtc preserved, empty partial
        //                     never overwrites a non-empty old segment)
        //  preserveLabels   = metadata/poster refresh only (completeness kept)
        //  all three null   = preserve every current mount (enrichment save)
        private void SaveCatalogCacheToDisk(
                IReadOnlyCollection<string>? successfulLabels = null,
                IReadOnlyCollection<string>? forceRemoveLabels = null,
                IReadOnlyCollection<string>? partialLabels = null,
                IReadOnlyCollection<string>? preserveLabels = null)
        {
                // v37: snapshot cheap references on the caller thread, then
                // queue the heavy work (read+deserialize old cache, DTO
                // conversion of 8000+ items, serialize, write) on a
                // background chain. Previously this ran synchronously on
                // the UI thread and froze settings clicks for seconds.
                var labelsSnapshot = CurrentMountLabels();
                var itemsSnapshot = _allCatalogItems.ToList();
                var successfulSnapshot = successfulLabels?.ToList();
                var forceRemoveSnapshot = forceRemoveLabels?.ToList();
                var partialSnapshot = partialLabels?.ToList();
                var preserveSnapshot = preserveLabels?.ToList();
                bool preserveAll = successfulLabels == null && partialLabels == null && preserveLabels == null;
                lock (_catalogCacheLock)
                {
                        var previous = _catalogCacheSaveChain;
                        _catalogCacheSaveChain = Task.Run(async () =>
                        {
                                try { await previous.ConfigureAwait(false); } catch { }
                                SaveCatalogCacheToDiskCore(labelsSnapshot, itemsSnapshot, successfulSnapshot, forceRemoveSnapshot, partialSnapshot, preserveSnapshot, preserveAll);
                        });
                }
        }

        private void SaveCatalogCacheToDiskCore(
                HashSet<string> labels,
                List<BuluskyTV.Windows.Services.MediaCatalogItem> allItems,
                IReadOnlyCollection<string>? successfulLabels,
                IReadOnlyCollection<string>? forceRemoveLabels,
                IReadOnlyCollection<string>? partialLabels,
                IReadOnlyCollection<string>? preserveLabels,
                bool preserveAll)
        {
                try
                {
                        lock (_catalogCacheLock)
                        {
                                Directory.CreateDirectory(_dataDir);
                                var cache = ReadCatalogCacheFile() ?? new CatalogCacheFile();
                                cache.Version = 1;
                                cache.SavedAtUtc = DateTimeOffset.UtcNow;
                                cache.Mounts ??= new Dictionary<string, CatalogCacheMount>();
                                foreach (string key in cache.Mounts.Keys
                                        .Where(k => !labels.Contains(k)
                                                || (forceRemoveLabels != null && forceRemoveLabels.Contains(k, StringComparer.OrdinalIgnoreCase)))
                                        .ToList())
                                {
                                        cache.Mounts.Remove(key);
                                        _catalogCacheSavedAtByMount.Remove(key);
                                        _catalogCompletenessByMount.Remove(key);
                                }
                                var completeSet = new HashSet<string>(
                                        successfulLabels ?? Array.Empty<string>(), StringComparer.OrdinalIgnoreCase);
                                var partialSet = new HashSet<string>(
                                        partialLabels ?? Array.Empty<string>(), StringComparer.OrdinalIgnoreCase);
                                var preserveSet = preserveAll
                                        ? new HashSet<string>(labels, StringComparer.OrdinalIgnoreCase)
                                        : new HashSet<string>(preserveLabels ?? Array.Empty<string>(), StringComparer.OrdinalIgnoreCase);
                                var toUpdate = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
                                toUpdate.UnionWith(completeSet);
                                toUpdate.UnionWith(partialSet);
                                toUpdate.UnionWith(preserveSet);
                                foreach (string label in toUpdate)
                                {
                                        if (!labels.Contains(label)) continue;
                                        if (forceRemoveLabels != null && forceRemoveLabels.Contains(label, StringComparer.OrdinalIgnoreCase)) continue;
                                        var mountItems = allItems
                                                .Where(i => string.Equals(i.SourceMountKey, label, StringComparison.OrdinalIgnoreCase))
                                                .ToList();
                                        cache.Mounts.TryGetValue(label, out var oldSegment);
                                        bool isComplete = completeSet.Contains(label);
                                        bool isPartial = !isComplete && partialSet.Contains(label);
                                        // Empty partial/preserve must not wipe a
                                        // non-empty saved segment.
                                        if (!isComplete && mountItems.Count == 0
                                                && oldSegment?.Items != null && oldSegment.Items.Count > 0)
                                                continue;
                                        var now = DateTimeOffset.UtcNow;
                                        bool? completeValue = isComplete ? true
                                                : isPartial ? false
                                                : oldSegment?.Complete;
                                        DateTimeOffset? lastComplete = isComplete ? now
                                                : oldSegment?.LastCompleteAtUtc;
                                        cache.Mounts[label] = new CatalogCacheMount
                                        {
                                                SavedAtUtc = now,
                                                Complete = completeValue,
                                                LastCompleteAtUtc = lastComplete,
                                                Items = mountItems.Select(i => new CatalogCacheItem
                                                {
                                                        Id = i.Id,
                                                        Title = i.Title ?? "",
                                                        Category = i.Category ?? "",
                                                        Genre = i.Genre ?? "",
                                                        Region = i.Region ?? "",
                                                        Year = i.Year ?? "",
                                                        Rating = i.Rating ?? "",
                                                        SubtitleInfo = i.SubtitleInfo ?? "",
                                                        QualityTag = i.QualityTag ?? "",
                                                        PosterUrl = i.PosterUrl ?? "",
                                                        PosterLocalPath = i.PosterLocalPath,
                                                        Overview = i.Overview ?? "",
                                                        ReleaseDate = i.ReleaseDate ?? "",
                                                        DurationMinutes = i.DurationMinutes,
                                                        CastNames = i.CastNames ?? new List<string>(),
                                                        CastThumbUrls = i.CastThumbUrls ?? new List<string>(),
                                                        BackdropUrl = i.BackdropUrl ?? "",
                                                        BackdropLocalPath = i.BackdropLocalPath,
                                                        PlayUrl = i.PlayUrl ?? "",
                                                        FolderPath = i.FolderPath ?? "",
                                                        SourceName = i.SourceName ?? "",
                                                        SourceType = i.SourceType ?? "",
                                                        SourceMountKey = label,
                                                        RemoteFileId = i.RemoteFileId ?? "",
                                                        LastModified = i.LastModified,
                                                        Episodes = (i.Episodes ?? new List<BuluskyTV.Windows.Services.MediaEpisodeItem>())
                                                                .Select(e => new CatalogCacheEpisode
                                                                {
                                                                        Name = e.Name ?? "",
                                                                        PlayUrl = e.PlayUrl ?? "",
                                                                        Season = e.Season,
                                                                        Episode = e.Episode,
                                                                        SizeBytes = e.SizeBytes
                                                                }).ToList()
                                                }).ToList()
                                        };
                                        _catalogCacheSavedAtByMount[label] = now;
                                        _catalogCompletenessByMount[label] = new CatalogCompleteness
                                        {
                                                Complete = completeValue,
                                                LastCompleteAtUtc = lastComplete
                                        };
                                }
                                string tmp = CatalogCachePath + ".tmp";
                                File.WriteAllText(tmp, JsonSerializer.Serialize(cache));
                                File.Move(tmp, CatalogCachePath, true);
                                _catalogCacheLoaded = cache.Mounts.Count > 0;
                        }
                }
                catch { /* write failure: keep running on in-memory catalog */ }
        }

        private void RemoveCatalogCacheMount(string label)
        {
                if (string.IsNullOrWhiteSpace(label)) return;
                _catalogCacheSavedAtByMount.Remove(label);
                _catalogCompletenessByMount.Remove(label);
                SaveCatalogCacheToDisk(new List<string>(), new[] { label });
                if (_allCatalogItems.Count == 0) _catalogCacheLoaded = false;
        }

        // Scan item Ids are fresh Guids every scan, so equivalence uses a
        // stable key (mount + remote id + play url + folder + title) plus
        // LastModified, not the Id set.
        private static bool CatalogItemsEquivalent(
                List<BuluskyTV.Windows.Services.MediaCatalogItem> a,
                List<BuluskyTV.Windows.Services.MediaCatalogItem> b)
        {
                if (a.Count != b.Count) return false;
                static List<string> Keys(List<BuluskyTV.Windows.Services.MediaCatalogItem> items) => items
                        .Select(i => string.Join("|", i.SourceMountKey, i.RemoteFileId, i.PlayUrl,
                                i.FolderPath, i.Title, i.LastModified.UtcTicks.ToString(), i.PosterUrl,
                                i.BackdropUrl, i.Overview, i.Rating)) // v60: NFO metadata counts as change
                        .OrderBy(k => k, StringComparer.OrdinalIgnoreCase).ToList();
                return Keys(a).SequenceEqual(Keys(b), StringComparer.OrdinalIgnoreCase);
        }

        private bool _filterPillsInitialized = false;
        private string _selFilterCat = "全部";
        private string _selFilterSort = "最新更新";
        private string _selFilterGenre = "全部";
        private string _selFilterRegion = "全部";
        private string _selFilterYear = "全部";

        private void EnsureFilterPillsInitialized()
        {
                if (_filterPillsInitialized) return;
                _filterPillsInitialized = true;
                RebuildAllFilterPills();
        }

        private void RebuildAllFilterPills()
        {
                BuildPillRow(FilterCategoryPanel, new[] { "全部", "电视剧", "电影", "动漫", "综艺", "演唱会", "纪录片" }, _selFilterCat, v => { _selFilterCat = v; RebuildAllFilterPills(); ApplyCatalogFilters(); });
                BuildPillRow(FilterSortPanel, new[] { "最新更新", "最新上映", "影片评分" }, _selFilterSort, v => { _selFilterSort = v; RebuildAllFilterPills(); ApplyCatalogFilters(); });
                BuildPillRow(FilterGenrePanel, DistinctFilterOptions(i => i.Genre, new[] { "剧情", "喜剧", "动作", "悬疑", "战争", "科幻", "动画" }), _selFilterGenre, v => { _selFilterGenre = v; RebuildAllFilterPills(); ApplyCatalogFilters(); });
                BuildPillRow(FilterRegionPanel, DistinctFilterOptions(i => i.Region, new[] { "中国大陆", "中国香港", "中国台湾", "欧美", "韩国", "日本" }), _selFilterRegion, v => { _selFilterRegion = v; RebuildAllFilterPills(); ApplyCatalogFilters(); });
                BuildPillRow(FilterYearPanel, DistinctYearOptions(), _selFilterYear, v => { _selFilterYear = v; RebuildAllFilterPills(); ApplyCatalogFilters(); });
        }

        private string[] DistinctFilterOptions(Func<BuluskyTV.Windows.Services.MediaCatalogItem, string> pick, string[] fallback)
        {
                var vals = _allCatalogItems.Select(pick).Where(v => !string.IsNullOrWhiteSpace(v) && v != "未分类").Distinct().OrderBy(v => v).ToList();
                if (vals.Count == 0) vals = fallback.ToList();
                vals.Insert(0, "全部");
                return vals.ToArray();
        }
        private string[] DistinctYearOptions()
        {
                var years = _allCatalogItems.Select(i => i.Year).Where(y => int.TryParse(y, out _)).Distinct().OrderByDescending(y => y).ToList();
                var opts = new List<string> { "全部" };
                opts.AddRange(years.Take(12));
                if (years.Any(y => int.Parse(y) < 2020)) opts.Add("2010年代");
                if (years.Any(y => int.Parse(y) < 2010)) opts.Add("2000年代");
                return opts.ToArray();
        }
        private void BuildPillRow(StackPanel? panel, string[] options, string selected, Action<string> onSelect)
        {
                if (panel == null) return;
                panel.Children.Clear();
                foreach (var opt in options)
                {
                        bool isSel = opt == selected;
                        var btn = new Button
                        {
                                Content = opt,
                                CornerRadius = new CornerRadius(16),
                                Padding = new Thickness(14, 4, 14, 4),
                                FontSize = 13,
                                BorderThickness = new Thickness(0),
                                Background = isSel
                                        ? (Brush)new Microsoft.UI.Xaml.Media.SolidColorBrush(global::Windows.UI.Color.FromArgb(255, 43, 217, 167))
                                        : (Brush)new Microsoft.UI.Xaml.Media.SolidColorBrush(global::Windows.UI.Color.FromArgb(0, 0, 0, 0)), // v20 unfocused: text only
                                Foreground = new Microsoft.UI.Xaml.Media.SolidColorBrush(
                                        isSel ? global::Windows.UI.Color.FromArgb(255, 4, 16, 29)
                                              : global::Windows.UI.Color.FromArgb(225, 255, 255, 255)),
                                FontWeight = isSel ? Microsoft.UI.Text.FontWeights.Bold : Microsoft.UI.Text.FontWeights.Normal
                        };
                        string captured = opt;
                        btn.Click += (_, _) => onSelect(captured);
                        panel.Children.Add(btn);
                }
        }

        private void OnToggleLibraryViewModeClicked(object sender, RoutedEventArgs e)
        {
                if (PosterWallPanel == null || DirectoryModePanel == null || ToggleLibraryViewBtn == null) return;
                bool toDir = PosterWallPanel.Visibility == Visibility.Visible;
                PosterWallPanel.Visibility = toDir ? Visibility.Collapsed : Visibility.Visible;
                DirectoryModePanel.Visibility = toDir ? Visibility.Visible : Visibility.Collapsed;
                ToggleLibraryViewBtn.Content = toDir ? "海报墙模式" : "目录模式";
                if (LibraryHeroDirBtn != null) LibraryHeroDirBtn.Content = ToggleLibraryViewBtn.Content;
                // v31: 首页去工具行；目录模式显示头部行，切回海报墙按首页/筛选页决定
                if (LibraryHeaderBar != null)
                        LibraryHeaderBar.Visibility = toDir || LibraryHomePanel == null || LibraryHomePanel.Visibility != Visibility.Visible
                                ? Visibility.Visible : Visibility.Collapsed;
        }

        private void OnClearCatalogFiltersClicked(object sender, RoutedEventArgs e)
        {
                _selFilterCat = "全部"; _selFilterGenre = "全部"; _selFilterRegion = "全部"; _selFilterYear = "全部"; _selFilterSort = "最新更新";
                RebuildAllFilterPills(); ApplyCatalogFilters();
        }

        // 海报墙合并扫描 v25：多源并行、增量上墙、可见进度、可取消、失败源明示不阻塞
        // v35: 有本地缓存且非强制刷新时走后台检查——不清空墙、不增量替换，
        // 扫完比对，有变化才替换上墙并更新缓存；无变化明示已是最新。
        private async Task ScanCatalogForActiveMountAsync(MountCredential cred, bool forceFullScan = false)
        {
                EnsureFilterPillsInitialized();
                // v20 auto policy: cached wall first; only scan when the cache
                // is empty / last scan incomplete / last complete scan is
                // older than 12h. Manual refresh (forceFullScan) always scans.
                if (!forceFullScan && _mountCreds.Count > 0 && !ShouldAutoScanCatalog(out _))
                {
                        _catalogBackgroundRefreshDone = true;
                        _libraryScanSummary = _allCatalogItems.Count > 0
                                ? $"已显示上次完整扫描的 {_allCatalogItems.Count} 部（12 小时内不重扫，点「刷新扫描」可全量）"
                                : "上次完整扫描未发现视频（12 小时内不重扫，点「刷新扫描」可全量）";
                        UpdateLibraryStatusText();
                        RefreshLibraryHome();
                        return;
                }
                string autoReason = "";
                if (!forceFullScan) ShouldAutoScanCatalog(out autoReason);
                StopHoverPreview(); // v20: no preview streaming while scanning
                int generation = Interlocked.Increment(ref _libraryScanGeneration);
                try { _libraryScanCts?.Cancel(); } catch { }
                var cts = new CancellationTokenSource();
                _libraryScanCts = cts;
                var ct = cts.Token;
                bool background = !forceFullScan && _catalogCacheLoaded && _allCatalogItems.Count > 0;
                _libraryScanning = true;
                _scanDirsDone = 0;
                _scanVideosFound = 0;
                _libraryScanSummary = background
                        ? (CatalogHasIncompleteCache
                                ? $"上次扫描未完成，已显示 {_allCatalogItems.Count} 部，正在后台增量续扫…"
                                : $"已显示上次扫描的 {_allCatalogItems.Count} 部，正在后台增量检查（{autoReason}）…")
                        : "";
                if (LibraryScanProgress != null)
                        LibraryScanProgress.Visibility = background ? Visibility.Collapsed : Visibility.Visible;
                UpdateLibraryStatusText();
                if (!background) RefreshLibraryHome();

                var mounts = _mountCreds.Count > 0
                        ? _mountCreds.Select(kv => (Label: kv.Key, Cred: kv.Value)).ToList()
                        : new List<(string Label, MountCredential Cred)> { (cred?.Type ?? "影视库", cred) };
                var perSource = new List<string>();
                var failures = new List<string>();
                var successfulLabels = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
                var backgroundScanned = new Dictionary<string, List<BuluskyTV.Windows.Services.MediaCatalogItem>>(StringComparer.OrdinalIgnoreCase);
                bool credsChanged = false;
                var perSourceDirs = new Dictionary<string, int>();
                var perSourceVideos = new Dictionary<string, int>();
                var progressedLabels = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
                DateTime lastPartialSaveUtc = DateTime.MinValue;

                void OnSourceProgress(string label, MountCredential mount, int dirs, int videos, List<BuluskyTV.Windows.Services.MediaCatalogItem> snapshot)
                {
                        if (generation != _libraryScanGeneration || ct.IsCancellationRequested) return;
                        foreach (var item in snapshot)
                        {
                                item.SourceName = label;
                                item.SourceType = mount.Type;
                                item.SourceMountKey = label;
                                if (mount.Type != "Emby" && mount.Type != "Jellyfin") item.Rating = "";
                        }
                        lock (_catalogMergeLock)
                        {
                                perSourceDirs[label] = dirs;
                                perSourceVideos[label] = videos;
                                _scanDirsDone = perSourceDirs.Values.Sum();
                                _scanVideosFound = perSourceVideos.Values.Sum();
                                progressedLabels.Add(label);
                                backgroundScanned[label] = snapshot; // latest complete-result candidate
                                // v20 union merge in both modes: wall positions
                                // stay put, count never rolls back, deletions
                                // wait for the mount's complete result.
                                var oldMountItems = _allCatalogItems
                                        .Where(i => string.Equals(i.SourceMountKey, label, StringComparison.OrdinalIgnoreCase))
                                        .ToList();
                                MergePreservedCatalogMetadata(oldMountItems, snapshot);
                                AttachLocalPosterCache(snapshot);
                                var mergedMount = MergeCatalogBatch(oldMountItems, snapshot);
                                _allCatalogItems = _allCatalogItems
                                        .Where(i => !string.Equals(i.SourceMountKey, label, StringComparison.OrdinalIgnoreCase))
                                        .Concat(mergedMount)
                                        .ToList();
                        }
                        // v20 partial persistence, throttled: a crash/exit
                        // mid-scan restarts from what was already scanned.
                        var nowUtc = DateTime.UtcNow;
                        if ((nowUtc - lastPartialSaveUtc).TotalSeconds >= 8)
                        {
                                lastPartialSaveUtc = nowUtc;
                                List<string> partialNow;
                                lock (_catalogMergeLock) partialNow = progressedLabels.ToList();
                                SaveCatalogCacheToDisk(partialLabels: partialNow);
                        }
                        var now = DateTime.UtcNow;
                        if ((now - _lastScanUiRefresh).TotalMilliseconds < 1500) return; // v20: calmer wall during scan
                        _lastScanUiRefresh = now;
                        DispatcherQueue.TryEnqueue(() =>
                        {
                                if (generation != _libraryScanGeneration) return;
                                UpdateLibraryStatusText();
                                RefreshLibraryHome();
                                if (LibraryFilterPanel != null && LibraryFilterPanel.Visibility == Visibility.Visible)
                                        ApplyCatalogFilters();
                        });
                }

                async Task ScanOneSourceAsync(string label, MountCredential mount)
                {
                        if (mount == null) return;
                        try
                        {
                                List<BuluskyTV.Windows.Services.MediaCatalogItem> scanned;
                                if (mount.Type == "本地目录" || mount.Type == "SMB")
                                {
                                        if (mount.Type == "SMB") EnsureSmbSession(mount);
                                        scanned = await Task.Run(() => BuluskyTV.Windows.Services.WebDavLibraryService.ScanLocalDirectory(
                                                mount.Url, int.MaxValue,
                                                (d, v, snap) => OnSourceProgress(label, mount, d, v, snap), ct), ct);
                                }
                                else if (BuluskyTV.Windows.Services.CloudDriveService.IsCloudType(mount.Type))
                                {
                                        var opt = ToCloudOptions(mount);
                                        scanned = await BuluskyTV.Windows.Services.CloudDriveService.ScanAsync(
                                                _http, opt, label, ct,
                                                (d, v, snap) => OnSourceProgress(label, mount, d, v, snap));
                                        ApplyCloudOptions(mount, opt);
                                        credsChanged = true;
                                }
                                else
                                {
                                        scanned = await BuluskyTV.Windows.Services.WebDavLibraryService.ScanRecursiveAsync(
                                                _http, mount.Url, mount.Username, mount.Password,
                                                12, int.MaxValue, ct,
                                                (d, v, snap) => OnSourceProgress(label, mount, d, v, snap));
                                }
                                int doneDirs;
                                lock (_catalogMergeLock) doneDirs = perSourceDirs.TryGetValue(label, out var dd) ? dd : 0;
                                OnSourceProgress(label, mount, doneDirs, scanned.Count, scanned);
                                lock (_catalogMergeLock)
                                {
                                        perSource.Add($"{mount.Type} {scanned.Count} 部");
                                        successfulLabels.Add(label);
                                }
                                // v20: poster downloads wait until the whole
                                // scan ends (bandwidth for the scan itself).
                        }
                        catch (OperationCanceledException) { }
                        catch (Exception ex)
                        {
                                // v20 single-mount isolation: keep its merged
                                // wall, log frames only, keep scanning others.
                                BuluskyTV.Windows.Services.CrashLog.Append("library-scan-mount", ex);
                                lock (_catalogMergeLock) failures.Add($"{label}：扫描异常，已保留上次结果（日志已落盘）");
                        }
                }

                try
                {
                        await Task.WhenAll(mounts.Select(m => ScanOneSourceAsync(m.Label, m.Cred)));
                }
                catch (Exception ex)
                {
                        // Outer guard: per-mount failures are already isolated;
                        // anything escaping here keeps the wall and is logged.
                        BuluskyTV.Windows.Services.CrashLog.Append("library-scan", ex);
                }
                if (generation != _libraryScanGeneration) return;
                _libraryScanning = false;
                if (credsChanged) SaveSettingsToDisk();
                if (LibraryScanProgress != null) LibraryScanProgress.Visibility = Visibility.Collapsed;
                bool cancelled = ct.IsCancellationRequested;
                if (!cancelled) _catalogBackgroundRefreshDone = true;
                bool catalogChanged = false;
                var partialLabels = progressedLabels
                        .Where(l => !successfulLabels.Contains(l)).ToList();
                if (!cancelled && successfulLabels.Count > 0)
                {
                        // Only a mount that completed may replace its segment:
                        // this is the single point where deleted titles leave.
                        lock (_catalogMergeLock)
                        {
                                foreach (string label in successfulLabels)
                                {
                                        if (!backgroundScanned.TryGetValue(label, out var fresh)) continue;
                                        var oldItems = _allCatalogItems
                                                .Where(i => string.Equals(i.SourceMountKey, label, StringComparison.OrdinalIgnoreCase))
                                                .ToList();
                                        MergePreservedCatalogMetadata(oldItems, fresh);
                                        AttachLocalPosterCache(fresh);
                                        _allCatalogItems = _allCatalogItems
                                                .Where(i => !string.Equals(i.SourceMountKey, label, StringComparison.OrdinalIgnoreCase))
                                                .Concat(DedupeCatalogItems(fresh))
                                                .ToList();
                                }
                                // One stable re-sort at the very end, never per batch.
                                _allCatalogItems = _allCatalogItems
                                        .OrderByDescending(i => i.LastModified).ToList();
                        }
                        SaveCatalogCacheToDisk(successfulLabels,
                                partialLabels: partialLabels.Count > 0 ? partialLabels : null);
                        catalogChanged = true;
                }
                else if (partialLabels.Count > 0)
                {
                        // Cancelled / all failed: persist what was scanned as
                        // explicitly incomplete; next open shows it and resumes.
                        SaveCatalogCacheToDisk(partialLabels: partialLabels);
                        catalogChanged = _allCatalogItems.Count > 0;
                }
                if (cancelled)
                {
                        _libraryScanSummary = $"扫描已取消（未完成），已显示 {_allCatalogItems.Count} 部，下次打开后台增量续扫";
                }
                else if (_allCatalogItems.Count == 0 && failures.Count > 0)
                        _libraryScanSummary = "扫描失败：" + string.Join("；", failures) + "。可点「刷新扫描」重试，或点「目录模式」检查挂载目录";
                else if (_allCatalogItems.Count == 0)
                        _libraryScanSummary = "扫描完成，未发现视频：请确认挂载目录里有视频文件（mp4/mkv 等），或点「目录模式」查看目录结构";
                else if (background && failures.Count == 0)
                        _libraryScanSummary = $"影视库已是最新（共 {_allCatalogItems.Count} 部）";
                else
                        _libraryScanSummary = $"共 {_allCatalogItems.Count} 部影片（{string.Join(" · ", perSource)}）" +
                                (failures.Count > 0 ? $"；{failures.Count} 个源未完成，已保留其上次结果：{string.Join("；", failures)}" : "");
                // Poster downloads only after scanning ends (v20).
                if (!cancelled)
                {
                        foreach (var m in mounts)
                        {
                                if (!successfulLabels.Contains(m.Label) || m.Cred == null) continue;
                                var wallItems = _allCatalogItems
                                        .Where(i => string.Equals(i.SourceMountKey, m.Label, StringComparison.OrdinalIgnoreCase))
                                        .ToList();
                                if (wallItems.Any(i => !string.IsNullOrEmpty(i.PosterUrl) && (string.IsNullOrEmpty(i.PosterLocalPath) || !File.Exists(i.PosterLocalPath))))
                                        _ = DownloadPostersInBackgroundAsync(m.Cred, wallItems, generation);
                        }
                }
                UpdateLibraryStatusText();
                RefreshLibraryHome();
                if (LibraryFilterPanel != null && LibraryFilterPanel.Visibility == Visibility.Visible)
                        ApplyCatalogFilters();
                if (catalogChanged)
                        _ = Task.Run(() => EnrichCatalogMetadataAsync(_allCatalogItems));
        }

        // v25: 顶部状态单一口径——扫描进度/结果为主，目录模式条目数单独标注，不互相覆盖
        private void UpdateLibraryStatusText()
        {
                if (MediaBrowserStatusText == null) return;
                string main;
                if (_libraryScanning && _catalogCacheLoaded && _allCatalogItems.Count > 0)
                        main = CatalogHasIncompleteCache
                                ? $"上次扫描未完成，已显示 {_allCatalogItems.Count} 部，正在后台增量续扫…（已扫 {_scanDirsDone} 个目录）"
                                : $"已显示上次扫描的 {_allCatalogItems.Count} 部，正在后台增量检查…（已扫 {_scanDirsDone} 个目录）";
                else if (_libraryScanning)
                        main = $"正在扫描影视库：已扫 {_scanDirsDone} 个目录，找到 {_scanVideosFound} 个视频，已上墙 {_allCatalogItems.Count} 部（可点 Hero「取消扫描」停止）";
                else if (!string.IsNullOrEmpty(_libraryScanSummary))
                        main = _libraryScanSummary;
                else if (_mountCreds.Count == 0 && _mountedSources.Count == 0)
                        main = "暂无已挂载源，请先到「设置 → 影视库与网盘」添加";
                else
                        main = $"共 {_allCatalogItems.Count} 部影片";
                MediaBrowserStatusText.Text = string.IsNullOrEmpty(_browseStatusText)
                        ? main
                        : main + " ｜ " + _browseStatusText;
                // v31: Hero 左上小字只在扫描中/失败摘要/无挂载时显示，不遮挡画面
                if (LibraryHeroStatusText != null)
                {
                        bool noMount = _mountCreds.Count == 0 && _mountedSources.Count == 0;
                        bool failed = !_libraryScanning && !string.IsNullOrEmpty(_libraryScanSummary) && _libraryScanSummary.Contains("失败");
                        LibraryHeroStatusText.Text = main;
                        // v35: 有缓存上墙时后台检查只走小字状态，不压 Hero
                        LibraryHeroStatusText.Visibility = ((_libraryScanning && _allCatalogItems.Count == 0) || failed || noMount)
                                ? Visibility.Visible : Visibility.Collapsed;
                }
        }

        // v58: on startup with a cached catalog, immediately fill missing
        // posters using each mount's saved credentials (no scan needed).
        private void KickPosterDownloadsForCachedCatalog()
        {
                try
                {
                        if (_allCatalogItems.Count == 0) return;
                        AttachLocalPosterCache(_allCatalogItems); // v74
                        foreach (var kv in _mountCreds)
                        {
                                var items = _allCatalogItems
                                        .Where(i => string.Equals(i.SourceMountKey, kv.Key, StringComparison.OrdinalIgnoreCase))
                                        .ToList();
                                if (items.Any(i => !string.IsNullOrEmpty(i.PosterUrl) &&
                                        (string.IsNullOrEmpty(i.PosterLocalPath) || !File.Exists(i.PosterLocalPath))))
                                        _ = DownloadPostersInBackgroundAsync(kv.Value, items, _libraryScanGeneration);
                        }
                        _ = Task.Run(() => EnrichCatalogMetadataAsync(_allCatalogItems));
                }
                catch { }
        }

        private async Task DownloadPostersInBackgroundAsync(MountCredential mount, List<BuluskyTV.Windows.Services.MediaCatalogItem> scanned, int generation)
        {
                try
                {
                        var all = scanned.Where(x =>
                                (!string.IsNullOrEmpty(x.PosterUrl) &&
                                x.PosterUrl.StartsWith("http", StringComparison.OrdinalIgnoreCase) &&
                                (string.IsNullOrEmpty(x.PosterLocalPath) || !File.Exists(x.PosterLocalPath)))
                                || (!string.IsNullOrEmpty(x.BackdropUrl) &&
                                x.BackdropUrl.StartsWith("http", StringComparison.OrdinalIgnoreCase) &&
                                (string.IsNullOrEmpty(x.BackdropLocalPath) || !File.Exists(x.BackdropLocalPath)))).ToList(); // v58+v60
                        if (all.Count == 0) return;
                        // v32: 优先下 Hero featured、继续观看（观看历史命中）、最近添加前 60 部，其余随后；
                        // 大库不再等全部海报下完才上墙
                        var featured = _heroFeaturedItems.Where(f => all.Contains(f)).ToList();
                        var historyTitles = new HashSet<string>(_settings.WatchHistory ?? new List<string>());
                        var cont = all.Where(x => historyTitles.Contains(x.Title) && !featured.Contains(x)).ToList();
                        var recent60 = all.OrderByDescending(x => x.LastModified).Take(60)
                                .Where(x => !featured.Contains(x) && !cont.Contains(x)).ToList();
                        var rest = all.Where(x => !featured.Contains(x) && !cont.Contains(x) && !recent60.Contains(x))
                                .OrderByDescending(x => x.LastModified).ToList();
                        var targets = featured.Concat(cont).Concat(recent60).Concat(rest).ToList();
                        using var gate = new SemaphoreSlim(8);
                        int doneCount = 0;
                        var lastRefresh = DateTimeOffset.UtcNow;
                        var refreshLock = new object();
                        void MaybeRefresh(bool force)
                        {
                                bool should;
                                lock (refreshLock)
                                {
                                        var now = DateTimeOffset.UtcNow;
                                        should = force || doneCount % 48 == 0 || (now - lastRefresh).TotalSeconds >= 4; // v37: wider throttle
                                        if (should) lastRefresh = now;
                                }
                                if (!should) return;
                                DispatcherQueue.TryEnqueue(() => RefreshLibraryHome()); // v58
                        }
                        await Task.WhenAll(targets.Select(async item =>
                        {
                                await gate.WaitAsync();
                                try
                                {
                                        string? dlUser = string.IsNullOrEmpty(mount.Username) ? null : mount.Username;
                                        string? dlPass = string.IsNullOrEmpty(mount.Username) ? null : mount.Password;
                                        if (!string.IsNullOrEmpty(item.PosterUrl))
                                            item.PosterLocalPath = await BuluskyTV.Windows.Services.WebDavLibraryService.DownloadPosterToCacheAsync(
                                                    _http, item.PosterUrl, dlUser, dlPass); // v58
                                        if (!string.IsNullOrEmpty(item.BackdropUrl) &&
                                            (string.IsNullOrEmpty(item.BackdropLocalPath) || !File.Exists(item.BackdropLocalPath)))
                                            item.BackdropLocalPath = await BuluskyTV.Windows.Services.WebDavLibraryService.DownloadPosterToCacheAsync(
                                                    _http, item.BackdropUrl, dlUser, dlPass); // v60 fanart
                                }
                                catch { }
                                finally { gate.Release(); }
                                // v32/v37: 每完成 48 个或每 4 秒增量刷新一次首页（generation 守卫；设置页打开时 RefreshLibraryHome 自动延后）
                                System.Threading.Interlocked.Increment(ref doneCount);
                                MaybeRefresh(false);
                        }));
                        MaybeRefresh(true);
                        // v35+v74: 海报本地路径写回目录缓存，下次启动直接显示；
                        // even if a newer scan started, saving the current wall
                        // for this label is safe and stops poster paths being lost.
                        string? posterLabel = scanned.FirstOrDefault()?.SourceMountKey;
                        if (!string.IsNullOrWhiteSpace(posterLabel))
                                SaveCatalogCacheToDisk(preserveLabels: new[] { posterLabel! }); // v20 posters only, completeness unchanged
                }
                catch { }
        }

        // 海报墙/搜索/Hero 点击播放：云盘条目播放前真取直链，失败中文明示不假装播放
        private async Task PlayCatalogItemAsync(BuluskyTV.Windows.Services.MediaCatalogItem item, int episodeIndex = -1)
        {
                if (item == null) return;
                MountCredential? cred = null;
                if (!string.IsNullOrEmpty(item.SourceMountKey))
                        _mountCreds.TryGetValue(item.SourceMountKey, out cred);
                cred ??= _activeMount;
                string playUrl = item.PlayUrl ?? "";
                try
                {
                        if (cred != null && BuluskyTV.Windows.Services.CloudDriveService.IsCloudType(cred.Type))
                        {
                                if (MediaBrowserStatusText != null) MediaBrowserStatusText.Text = $"正在从{item.SourceType}取播放直链...";
                                var opt = ToCloudOptions(cred);
                                playUrl = await BuluskyTV.Windows.Services.CloudDriveService.ResolvePlayUrlAsync(
                                        _http, opt, item.RemoteFileId, item.PlayUrl);
                                ApplyCloudOptions(cred, opt);
                                SaveSettingsToDisk();
                        }
                }
                catch (Exception ex)
                {
                        if (MediaBrowserStatusText != null)
                                MediaBrowserStatusText.Text = "取播放直链失败：" + SanitizeUiText(ex.Message);
                        ShowCinemaToast("取播放直链失败，请看影视库状态提示");
                        return;
                }
                if (episodeIndex >= 0 && item.Episodes != null && episodeIndex < item.Episodes.Count)
                {
                        playUrl = item.Episodes[episodeIndex].PlayUrl ?? playUrl;
                }
                else if (string.IsNullOrWhiteSpace(playUrl))
                {
                        playUrl = item.Episodes?.FirstOrDefault()?.PlayUrl ?? "";
                }
                if (string.IsNullOrWhiteSpace(playUrl))
                {
                        if (MediaBrowserStatusText != null) MediaBrowserStatusText.Text = "该条目没有可用播放地址，请刷新扫描后重试";
                        return;
                }
                if (cred != null) _activeMount = cred;
                _currentCatalogItem = item;
                _currentEpisodeIndex = episodeIndex >= 0 ? episodeIndex : ((item.Episodes != null && item.Episodes.Count > 0 && string.IsNullOrWhiteSpace(item.PlayUrl)) ? 0 : -1);
                if (SearchOverlayPanel != null) SearchOverlayPanel.Visibility = Visibility.Collapsed;
                if (LibraryDetailPanel != null) LibraryDetailPanel.Visibility = Visibility.Collapsed;
                PlayMediaEntry(new MediaEntry { Name = item.Title, FullPath = playUrl, IsDirectory = false });
        }
        private static readonly System.Collections.Concurrent.ConcurrentDictionary<string, (string PosterPath, string Rating)> _metaCache = new();


        private int _enrichInFlight; // v74: startup + scan-complete used to run two scrapes at once
        private readonly System.Collections.Concurrent.ConcurrentDictionary<string, DateTime> _metaFailedUntil = new(); // v74

        // v74 scrape rewrite. Old version: sequential, first 160 titles only,
        // re-searched iTunes even when the poster file was already on disk,
        // and only refreshed/saved if the grid happened to be visible - so
        // posters "never loaded". Now: local cache first (offline), hero +
        // newest first, 600 titles, 6-way parallel, cards update in place
        // via INotifyPropertyChanged as each poster lands, cache always saved.
        private async Task EnrichCatalogMetadataAsync(List<BuluskyTV.Windows.Services.MediaCatalogItem> items)
        {
                if (items == null || items.Count == 0) return;
                if (System.Threading.Interlocked.Exchange(ref _enrichInFlight, 1) == 1) return;
                try
                {
                        var dir = Path.Combine(_dataDir, "PosterCache");
                        Directory.CreateDirectory(dir);
                        AttachLocalPosterCache(items);

                        var featured = _heroFeaturedItems.ToList();
                        var targets = items
                                .Where(i => (string.IsNullOrWhiteSpace(i.PosterLocalPath) || !File.Exists(i.PosterLocalPath))
                                        || string.IsNullOrWhiteSpace(i.Overview))
                                .OrderByDescending(i => featured.Contains(i))
                                .ThenByDescending(i => i.LastModified)
                                .GroupBy(i => (i.Title ?? "").Trim(), StringComparer.OrdinalIgnoreCase)
                                .Select(g => g.First())
                                .Take(600)
                                .ToList();

                        using var gate = new SemaphoreSlim(6);
                        await Task.WhenAll(targets.Select(async item =>
                        {
                                // v20: enrichment yields bandwidth while a scan runs
                                while (_libraryScanning) await Task.Delay(1000);
                                await gate.WaitAsync();
                                try { await EnrichOneCatalogItemAsync(item, dir); }
                                catch { }
                                finally { gate.Release(); }
                        }));

                        DispatcherQueue.TryEnqueue(() =>
                        {
                                try
                                {
                                        if (MediaBrowserGrid != null && MediaBrowserGrid.Visibility == Visibility.Visible)
                                        {
                                                RefreshLibraryHome();
                                                RenderHomeDetail(_featuredCatalogItem);
                                                if (LibraryFilterPanel != null && LibraryFilterPanel.Visibility == Visibility.Visible)
                                                        ApplyCatalogFilters();
                                        }
                                        SaveCatalogCacheToDisk(); // v74: always persist scraped posters/metadata
                                }
                                catch { }
                        });
                }
                catch { }
                finally { System.Threading.Interlocked.Exchange(ref _enrichInFlight, 0); }
        }

        private async Task EnrichOneCatalogItemAsync(
                BuluskyTV.Windows.Services.MediaCatalogItem item, string posterDir)
        {
                string key = (item.Title ?? "").Trim();
                if (key.Length == 0) return;
                if (_metaFailedUntil.TryGetValue(key, out var until) && DateTime.UtcNow < until
                        && string.IsNullOrWhiteSpace(item.PosterLocalPath)) return;

                var hash = Convert.ToHexString(System.Security.Cryptography.SHA256.HashData(
                        System.Text.Encoding.UTF8.GetBytes(key))).Substring(0, 16);
                var localImg = Path.Combine(posterDir, hash + ".jpg");
                bool hasPoster = !string.IsNullOrWhiteSpace(item.PosterLocalPath) && File.Exists(item.PosterLocalPath);
                if (!hasPoster && File.Exists(localImg) && new FileInfo(localImg).Length >= 1024)
                {
                        item.PosterLocalPath = localImg; // v74: already scraped, offline hit
                        hasPoster = true;
                        if (!string.IsNullOrWhiteSpace(item.Overview)) return;
                }
                if (_metaCache.TryGetValue(key, out var cached) && File.Exists(cached.PosterPath))
                {
                        if (!hasPoster) item.PosterLocalPath = cached.PosterPath;
                        if (string.IsNullOrWhiteSpace(item.Rating)) item.Rating = cached.Rating;
                        hasPoster = true;
                        if (!string.IsNullOrWhiteSpace(item.Overview)) return;
                }

                // Title variants: full, then without year/quality noise.
                var variants = new List<string> { key };
                string stripped = System.Text.RegularExpressions.Regex.Replace(key,
                        @"[\[\(（【]?\b(19\d{2}|20[0-2]\d)\b[\]\)）】]?", "").Trim(' ', '-', '·');
                stripped = System.Text.RegularExpressions.Regex.Replace(stripped,
                        @"(2160p|1080p|720p|4K|HDR|HEVC|x265|x264|REMUX|WEB-DL|BluRay|国语|中字|双语).*$", "",
                        System.Text.RegularExpressions.RegexOptions.IgnoreCase).Trim(' ', '-', '·');
                if (stripped.Length > 0 && !variants.Contains(stripped)) variants.Add(stripped);

                string Norm(string s) => System.Text.RegularExpressions.Regex.Replace(
                        (s ?? "").ToLowerInvariant(), @"[\s\-·:：,，.。!！?？'’""《》【】\[\]\(\)（）]", "");

                string? artUrl = null;
                bool searchedOk = false;
                foreach (string variant in variants)
                {
                        if (!string.IsNullOrWhiteSpace(artUrl) && !string.IsNullOrWhiteSpace(item.Overview)) break;
                        foreach (string media in new[] { "movie", "tvShow" })
                        {
                                try
                                {
                                        var q = Uri.EscapeDataString(variant);
                                        var apiUrl = $"https://itunes.apple.com/search?term={q}&media={media}&limit=8&country=CN";
                                        var json = await _http.GetStringAsync(apiUrl);
                                        searchedOk = true;
                                        using var doc = System.Text.Json.JsonDocument.Parse(json);
                                        if (!doc.RootElement.TryGetProperty("results", out var results)) continue;
                                        foreach (var r in results.EnumerateArray())
                                        {
                                                string track = r.TryGetProperty("trackName", out var tn) ? tn.GetString() ?? ""
                                                        : (r.TryGetProperty("collectionName", out var cn) ? cn.GetString() ?? "" : "");
                                                if (track.Length == 0) continue;
                                                string rel = r.TryGetProperty("releaseDate", out var rd) ? rd.GetString() ?? "" : "";
                                                string tn2 = Norm(track), kn = Norm(variant);
                                                bool titleOk = tn2 == kn || tn2.Contains(kn) || kn.Contains(tn2);
                                                bool yearOk = string.IsNullOrWhiteSpace(item.Year) || rel.StartsWith(item.Year)
                                                        || (int.TryParse(item.Year, out int y) && rel.Length >= 4
                                                            && int.TryParse(rel.Substring(0, 4), out int ry) && Math.Abs(ry - y) <= 1);
                                                if (!titleOk || !yearOk) continue;
                                                if (string.IsNullOrWhiteSpace(artUrl) && r.TryGetProperty("artworkUrl100", out var au))
                                                        artUrl = au.GetString();
                                                if (string.IsNullOrWhiteSpace(item.Overview))
                                                {
                                                        if (r.TryGetProperty("longDescription", out var ld) && !string.IsNullOrWhiteSpace(ld.GetString())) item.Overview = ld.GetString()!;
                                                        else if (r.TryGetProperty("shortDescription", out var sd) && !string.IsNullOrWhiteSpace(sd.GetString())) item.Overview = sd.GetString()!;
                                                }
                                                if (string.IsNullOrWhiteSpace(item.ReleaseDate) && rel.Length >= 10)
                                                        item.ReleaseDate = rel.Substring(0, 10);
                                                if (item.DurationMinutes <= 0 && r.TryGetProperty("trackTimeMillis", out var tm)
                                                        && tm.TryGetInt64(out var ms) && ms > 0)
                                                        item.DurationMinutes = (int)Math.Round(ms / 60000.0);
                                                if ((string.IsNullOrWhiteSpace(item.Genre) || item.Genre == "未分类")
                                                        && r.TryGetProperty("primaryGenreName", out var pg))
                                                        item.Genre = pg.GetString() ?? item.Genre;
                                                break;
                                        }
                                }
                                catch { /* offline / provider error: do not mark as no-match */ }
                                if (!string.IsNullOrWhiteSpace(artUrl) && !string.IsNullOrWhiteSpace(item.Overview)) break;
                        }
                }

                if (!hasPoster && !string.IsNullOrWhiteSpace(artUrl))
                {
                        try
                        {
                                artUrl = artUrl.Replace("100x100bb", "400x600bb");
                                var bytes = await _http.GetByteArrayAsync(artUrl);
                                if (bytes.Length >= 1024)
                                {
                                        string tmp = localImg + ".tmp";
                                        await File.WriteAllBytesAsync(tmp, bytes);
                                        File.Move(tmp, localImg, true);
                                        item.PosterLocalPath = localImg; // INPC: card updates now
                                        _metaCache[key] = (localImg, item.Rating ?? "");
                                        hasPoster = true;
                                        if (ReferenceEquals(item, _featuredCatalogItem))
                                                DispatcherQueue.TryEnqueue(() => { RenderHeroItem(); });
                                }
                        }
                        catch { }
                }
                if (!hasPoster && searchedOk)
                        _metaFailedUntil[key] = DateTime.UtcNow.AddHours(6); // retry later, not every scan
        }

        private void ApplyCatalogFilters()
        {
                if (MediaPosterGrid == null) return;
                // v37: same deferral as RefreshLibraryHome (sorting 8000+
                // items + resetting the poster grid while settings is open
                // made category clicks feel dead)
                if (SettingsOverlayPanel != null && SettingsOverlayPanel.Visibility == Visibility.Visible)
                {
                        _libraryHomeDirty = true;
                        return;
                }
                IEnumerable<BuluskyTV.Windows.Services.MediaCatalogItem> q = _allCatalogItems;

                if (_selFilterCat != "全部") q = q.Where(i => i.Category == _selFilterCat);
                if (_selFilterGenre != "全部") q = q.Where(i => i.Genre == _selFilterGenre);
                if (_selFilterRegion != "全部") q = q.Where(i => i.Region == _selFilterRegion);
                if (_selFilterYear != "全部")
                {
                        if (_selFilterYear.EndsWith("年代") && int.TryParse(_selFilterYear.Substring(0, 4), out int start))
                                q = q.Where(i => int.TryParse(i.Year, out int y) && y >= start && y < start + 10);
                        else
                                q = q.Where(i => i.Year == _selFilterYear);
                }

                // v20: while scanning keep wall order (no per-batch reshuffle
                // stealing scroll/focus); the chosen sort reapplies at scan end.
                if (!_libraryScanning)
                {
                        q = _selFilterSort switch
                        {
                                "最新上映" => q.OrderByDescending(i => i.Year),
                                "影片评分" => q.OrderByDescending(i => double.TryParse(i.Rating, out var r) ? r : 0),
                                _ => q.OrderByDescending(i => i.LastModified)
                        };
                }

                var list = q.ToList();
                MediaPosterGrid.ItemsSource = list;
                if (FilterEmptyText != null) FilterEmptyText.Visibility = list.Count == 0 ? Visibility.Visible : Visibility.Collapsed;
                RefreshLibraryHome();
                if (!_libraryScanning && MediaBrowserStatusText != null && LibraryFilterPanel != null && LibraryFilterPanel.Visibility == Visibility.Visible)
                {
                        MediaBrowserStatusText.Text = _allCatalogItems.Count == 0
                                ? (string.IsNullOrEmpty(_libraryScanSummary) ? "当前目录下未扫描到视频文件（可点右上角「目录模式」检查路径）" : _libraryScanSummary)
                                : $"已加载 {_allCatalogItems.Count} 部 · 当前筛选显示 {list.Count} 部 · 筛选：{_selFilterCat}/{_selFilterGenre}/{_selFilterRegion}/{_selFilterYear}";
                }
        }


        private void ShowLibraryHome()
        {
                // v31: 首页去工具行，筛选/目录/刷新入口在 Hero 右上角
                if (LibraryHeaderBar != null) LibraryHeaderBar.Visibility = Visibility.Collapsed;
                if (LibraryHomePanel != null) LibraryHomePanel.Visibility = Visibility.Visible;
                if (LibraryFilterPanel != null) LibraryFilterPanel.Visibility = Visibility.Collapsed;
                if (LibraryPageTitle != null) LibraryPageTitle.Text = "影视库";
                if (LibraryFilterBtn != null) LibraryFilterBtn.Visibility = Visibility.Visible;
                if (LibraryHomeBtn != null) LibraryHomeBtn.Visibility = Visibility.Collapsed;
                if (ClearFilterBtn != null) ClearFilterBtn.Visibility = Visibility.Collapsed;
                RefreshLibraryHome();
        }
        private void OnShowLibraryHomeClicked(object sender, RoutedEventArgs e) => ShowLibraryHome();
        private void OnShowLibraryFilterClicked(object sender, RoutedEventArgs e)
        {
                EnsureFilterPillsInitialized();
                if (LibraryHeaderBar != null) LibraryHeaderBar.Visibility = Visibility.Visible;
                if (LibraryHomePanel != null) LibraryHomePanel.Visibility = Visibility.Collapsed;
                if (LibraryFilterPanel != null) LibraryFilterPanel.Visibility = Visibility.Visible;
                if (LibraryPageTitle != null) LibraryPageTitle.Text = "影片筛选";
                if (LibraryFilterBtn != null) LibraryFilterBtn.Visibility = Visibility.Collapsed;
                if (LibraryHomeBtn != null) LibraryHomeBtn.Visibility = Visibility.Visible;
                if (ClearFilterBtn != null) ClearFilterBtn.Visibility = Visibility.Visible;
                ApplyCatalogFilters();
        }
        // v32: 横排滚动位置保留——增量刷海报重绑 ItemsSource 不把用户横滑位置打回开头
        private static ScrollViewer? FindRowScrollViewer(DependencyObject? root)
        {
                try
                {
                        if (root == null) return null;
                        if (root is ScrollViewer sv) return sv;
                        int n = Microsoft.UI.Xaml.Media.VisualTreeHelper.GetChildrenCount(root);
                        for (int i = 0; i < n; i++)
                        {
                                var hit = FindRowScrollViewer(Microsoft.UI.Xaml.Media.VisualTreeHelper.GetChild(root, i));
                                if (hit != null) return hit;
                        }
                }
                catch { }
                return null;
        }
        private static double CaptureRowOffset(ListView? row)
        {
                try { return FindRowScrollViewer(row)?.HorizontalOffset ?? 0; } catch { return 0; }
        }
        private void RestoreRowOffset(ListView? row, double offset)
        {
                if (row == null || offset <= 0) return;
                DispatcherQueue.TryEnqueue(() =>
                {
                        try { FindRowScrollViewer(row)?.ChangeView(offset, null, null, true); } catch { }
                });
        }

        private void RefreshLibraryHome()
        {
                // v37: while settings is open, defer the heavy home rebind
                // (filter+group 8000+ items, reset three rows, hero sync);
                // it runs once when returning to the library.
                if (SettingsOverlayPanel != null && SettingsOverlayPanel.Visibility == Visibility.Visible)
                {
                        _libraryHomeDirty = true;
                        return;
                }
                _libraryHomeDirty = false;
                double recentOffset = CaptureRowOffset(RecentAddedRow);
                double catOffset = CaptureRowOffset(CategoryRow);
                var visible = _allCatalogItems.Where(i => _p01PrivacySessionUnlocked || (!IsProtectedGroupName(i.Category) && !IsProtectedGroupName(i.FolderPath ?? "") && !IsProtectedGroupName(i.Title ?? ""))).ToList();
                var recent = (_libraryScanning ? visible : visible.OrderByDescending(i => i.LastModified).ToList()).Take(20).ToList();
                // v55: Continue Watching row removed from library home; watch history remains in Mine.
                if (RecentAddedRow != null) RecentAddedRow.ItemsSource = recent;
                if (RecentSection != null) RecentSection.Visibility = Visibility.Collapsed; // v59: replaced by HomeDetailSection
                var catGroup = visible.GroupBy(i => i.Category).OrderByDescending(g => g.Count()).FirstOrDefault();
                if (CategoryRow != null) CategoryRow.ItemsSource = catGroup?.Take(20).ToList() ?? new List<BuluskyTV.Windows.Services.MediaCatalogItem>();
                if (CategorySection != null) CategorySection.Visibility = catGroup == null || !catGroup.Any() ? Visibility.Collapsed : Visibility.Visible;
                if (CategoryTitle != null) CategoryTitle.Text = catGroup?.Key ?? "分类";
                // v48: hero pool comes from the whole library, poster-first.
                // (Was: continue-watching only, so one poster-less title made
                // a black hero with no carousel.)
                if (_libraryScanning && _featuredCatalogItem != null && visible.Contains(_featuredCatalogItem))
                {
                        // v20: hero stays put during scan batches
                        RenderHomeDetail(_featuredCatalogItem);
                        RestoreRowOffset(RecentAddedRow, recentOffset);
                        RestoreRowOffset(CategoryRow, catOffset);
                        return;
                }
                var heroSource = visible
                        .OrderByDescending(i => !string.IsNullOrWhiteSpace(i.PosterLocalPath) || !string.IsNullOrWhiteSpace(i.PosterUrl))
                        .ThenByDescending(i => i.LastModified)
                        .Take(30).ToList();
                SyncLibraryHeroBanner(heroSource);
                RenderHomeDetail(_featuredCatalogItem); // v59
                RestoreRowOffset(RecentAddedRow, recentOffset);
                RestoreRowOffset(CategoryRow, catOffset);
        }
        private void OnLibraryHeroDetailClicked(object sender, RoutedEventArgs e)
        {
                if (_featuredCatalogItem != null) ShowLibraryDetail(_featuredCatalogItem);
        }
        // v59: film detail block under the top preview area (replaces recent row),
        // following Cheal's example: title, rating/date/duration, genre/quality/size,
        // play button, synopsis, cast. Only real fields; empty sections hide.
        private void RenderHomeDetail(BuluskyTV.Windows.Services.MediaCatalogItem? item)
        {
                try
                {
                        if (HomeDetailSection == null) return;
                        if (item == null) { HomeDetailSection.Visibility = Visibility.Collapsed; return; }
                        HomeDetailSection.Visibility = Visibility.Visible;
                        HomeDetailTitle.Text = item.DisplayTitle;
                        var meta = new List<string>();
                        if (!string.IsNullOrWhiteSpace(item.Rating)) meta.Add("评分 " + item.Rating.Trim());
                        if (!string.IsNullOrWhiteSpace(item.ReleaseDate)) meta.Add(item.ReleaseDate.Trim());
                        else if (!string.IsNullOrWhiteSpace(item.Year)) meta.Add(item.Year.Trim());
                        if (item.DurationMinutes > 0)
                                meta.Add(item.DurationMinutes >= 60
                                        ? $"{item.DurationMinutes / 60}小时{item.DurationMinutes % 60}分钟"
                                        : $"{item.DurationMinutes}分钟");
                        HomeDetailMeta.Text = string.Join("  |  ", meta);
                        HomeDetailMeta.Visibility = meta.Count > 0 ? Visibility.Visible : Visibility.Collapsed;
                        var sub = new List<string>();
                        foreach (var v in new[] { item.Genre, item.Category, item.Region })
                                if (!string.IsNullOrWhiteSpace(v) && v != "未分类" && !sub.Contains(v.Trim())) sub.Add(v.Trim());
                        if (!string.IsNullOrWhiteSpace(item.QualityTag)) sub.Add(item.QualityTag.Trim());
                        if (item.TotalSizeBytes > 0)
                                sub.Add(item.TotalSizeBytes >= 1L << 30
                                        ? $"{item.TotalSizeBytes / (double)(1L << 30):0.00} GB"
                                        : $"{item.TotalSizeBytes / (double)(1L << 20):0} MB");
                        if (item.Episodes != null && item.Episodes.Count > 1) sub.Add($"共 {item.Episodes.Count} 集");
                        if (!string.IsNullOrWhiteSpace(item.SourceType)) sub.Add(item.SourceType.Trim());
                        HomeDetailSubMeta.Text = string.Join("  |  ", sub);
                        HomeDetailSubMeta.Visibility = sub.Count > 0 ? Visibility.Visible : Visibility.Collapsed;
                        bool fav = IsFavoriteTitle(item.Title);
                        if (HomeDetailFavBtn != null) HomeDetailFavBtn.Content = fav ? "★ 喜欢" : "☆ 喜欢";
                        HomeDetailOverview.Text = !string.IsNullOrWhiteSpace(item.Overview)
                                ? item.Overview.Trim()
                                : "暂无剧情简介（刮削到简介后自动显示）。" +
                                  (string.IsNullOrWhiteSpace(item.FolderPath) ? "" : $" 资源位置：{item.FolderPath}");
                        var cast = (item.CastNames ?? new List<string>()).Where(c => !string.IsNullOrWhiteSpace(c)).Take(6).ToList();
                        HomeDetailCastTitle.Visibility = cast.Count > 0 ? Visibility.Visible : Visibility.Collapsed;
                        HomeDetailCastRow.Visibility = cast.Count > 0 ? Visibility.Visible : Visibility.Collapsed;
                        HomeDetailCastRow.Children.Clear();
                        for (int castIdx = 0; castIdx < cast.Count; castIdx++)
                        {
                                var name = cast[castIdx];
                                var cell = new StackPanel { Spacing = 6, Width = 84 };
                                var avatar = new Border
                                {
                                        Width = 72, Height = 72, CornerRadius = new CornerRadius(36),
                                        Background = new SolidColorBrush(global::Windows.UI.Color.FromArgb(255, 27, 42, 34)),
                                        HorizontalAlignment = HorizontalAlignment.Center,
                                        Child = new TextBlock
                                        {
                                                Text = name.Trim().Substring(0, Math.Min(1, name.Trim().Length)),
                                                Foreground = new SolidColorBrush(global::Windows.UI.Color.FromArgb(255, 255, 255, 255)),
                                                FontSize = 26, FontWeight = Microsoft.UI.Text.FontWeights.SemiBold,
                                                HorizontalAlignment = HorizontalAlignment.Center,
                                                VerticalAlignment = VerticalAlignment.Center,
                                        },
                                };
                                // v60: real actor thumb from NFO when present
                                string thumbUrl = item.CastThumbUrls != null && castIdx < item.CastThumbUrls.Count
                                        ? item.CastThumbUrls[castIdx] : "";
                                if (!string.IsNullOrWhiteSpace(thumbUrl) &&
                                    (thumbUrl.StartsWith("http", StringComparison.OrdinalIgnoreCase) || File.Exists(thumbUrl)))
                                {
                                        try
                                        {
                                                avatar.Child = new Image
                                                {
                                                        Source = new Microsoft.UI.Xaml.Media.Imaging.BitmapImage(new Uri(thumbUrl)),
                                                        Stretch = Microsoft.UI.Xaml.Media.Stretch.UniformToFill,
                                                        Width = 72, Height = 72,
                                                };
                                        }
                                        catch { }
                                }
                                cell.Children.Add(avatar);
                                cell.Children.Add(new TextBlock
                                {
                                        Text = name.Trim(), Foreground = new SolidColorBrush(global::Windows.UI.Color.FromArgb(255, 231, 238, 245)),
                                        FontSize = 13, TextAlignment = TextAlignment.Center, TextWrapping = TextWrapping.Wrap, MaxLines = 2,
                                });
                                HomeDetailCastRow.Children.Add(cell);
                        }
                }
                catch { }
        }

        private void OnHomeDetailPlayClicked(object sender, RoutedEventArgs e)
        {
                StopHoverPreview();
                if (_featuredCatalogItem != null) _ = PlayCatalogItemAsync(_featuredCatalogItem);
        }

        private void OnHomeDetailFavoriteClicked(object sender, RoutedEventArgs e)
        {
                if (_featuredCatalogItem == null) return;
                ToggleFavoriteTitle(_featuredCatalogItem.Title);
                RenderHomeDetail(_featuredCatalogItem);
        }

        private void OnHomeDetailMoreClicked(object sender, RoutedEventArgs e)
        {
                StopHoverPreview();
                if (_featuredCatalogItem != null) ShowLibraryDetail(_featuredCatalogItem);
        }

        private void ShowLibraryDetail(BuluskyTV.Windows.Services.MediaCatalogItem item)
        {
                if (LibraryDetailPanel == null) return;
                _detailCatalogItem = item;
                LibraryDetailTitle.Text = item.DisplayTitle;
                var parts = new List<string>();
                if (!string.IsNullOrWhiteSpace(item.Year)) parts.Add(item.Year);
                if (!string.IsNullOrWhiteSpace(item.Rating)) parts.Add("评分 " + item.Rating);
                if (!string.IsNullOrWhiteSpace(item.QualityTag)) parts.Add(item.QualityTag);
                foreach (var v in new[] { item.Category, item.Genre, item.Region })
                        if (!string.IsNullOrWhiteSpace(v) && v != "未分类" && !parts.Contains(v)) parts.Add(v);
                LibraryDetailMeta.Text = string.Join(" · ", parts);
                LibraryDetailFolder.Text = string.IsNullOrEmpty(item.SourceType) ? "" : $"来源：{item.SourceName}";
                LibraryDetailPosterTitle.Text = item.DisplayTitle;
                try { LibraryDetailPosterImg.Source = string.IsNullOrWhiteSpace(item.PosterDisplayPath) ? null : new Microsoft.UI.Xaml.Media.Imaging.BitmapImage(new Uri(item.PosterDisplayPath)); } catch { LibraryDetailPosterImg.Source = null; }
                var eps = item.Episodes ?? new List<BuluskyTV.Windows.Services.MediaEpisodeItem>();
                LibraryDetailEpisodes.ItemsSource = eps;
                LibraryDetailEpisodes.Visibility = eps.Count > 1 ? Visibility.Visible : Visibility.Collapsed;
                LibraryDetailEpisodesTitle.Visibility = eps.Count > 1 ? Visibility.Visible : Visibility.Collapsed;
                if (eps.Count > 1) LibraryDetailEpisodesTitle.Text = $"选集（共 {eps.Count} 集）";
                LibraryDetailPanel.Visibility = Visibility.Visible;
                RefreshFavoriteButtons();
        }
        private void OnDetailPlayClicked(object sender, RoutedEventArgs e)
        {
                if (_detailCatalogItem != null) _ = PlayCatalogItemAsync(_detailCatalogItem);
        }
        private void OnDetailEpisodeClicked(object sender, ItemClickEventArgs e)
        {
                if (_detailCatalogItem != null && e.ClickedItem is BuluskyTV.Windows.Services.MediaEpisodeItem ep)
                {
                        int idx = _detailCatalogItem.Episodes?.IndexOf(ep) ?? -1;
                        _ = PlayCatalogItemAsync(_detailCatalogItem, idx);
                }
        }
        private void OnLibraryMoreClicked(object sender, RoutedEventArgs e)
        {
                string tag = (sender as FrameworkElement)?.Tag?.ToString() ?? "";
                if (tag == "category" && !string.IsNullOrWhiteSpace(CategoryTitle?.Text)) _selFilterCat = CategoryTitle.Text;
                if (tag == "recent") _selFilterSort = "最新更新";
                EnsureFilterPillsInitialized();
                RebuildAllFilterPills();
                OnShowLibraryFilterClicked(sender, e);
        }
        private void OnLibraryDetailCloseClicked(object sender, RoutedEventArgs e)
        {
                if (LibraryDetailPanel != null) LibraryDetailPanel.Visibility = Visibility.Collapsed;
        }
        private void OnMountTypeComboChanged(object sender, SelectionChangedEventArgs e)
        {
                if (_loadingSettings) return;
                try { string t = (MountTypeCombo?.SelectedItem as ComboBoxItem)?.Content?.ToString() ?? "WebDAV"; UpdateMountFormForType(t); } catch { }
        }
        private void OnPosterItemClicked(object sender, ItemClickEventArgs e)
        {
                if (e.ClickedItem is BuluskyTV.Windows.Services.MediaCatalogItem item)
                {
                        ShowLibraryDetail(item);
                }
        }

	private void OnTopNavLibraryClicked(object sender, RoutedEventArgs e)
	{
                StopHoverPreview(); // v54
                if (_isFullscreen) SetFullscreen(false); // v44: 回影视库先退全屏
                // v27: 点顶栏「影视库」直接回影视库首页（海报墙），不清一级级上级；
                // 点播中先暂停退出点播布局。目录状态重置到根，下次进目录模式从根开始。
                ExitImmersivePlayback();
                if (_isVodPlayback) { try { _vlcPlayer?.SetPause(true); } catch { } RestoreLiveLayout(); }
                EnsureFilterPillsInitialized();
                if (PosterWallPanel != null) PosterWallPanel.Visibility = Visibility.Visible;
                if (DirectoryModePanel != null) DirectoryModePanel.Visibility = Visibility.Collapsed;
                if (ToggleLibraryViewBtn != null) ToggleLibraryViewBtn.Content = "目录模式";
                if (LibraryHeroDirBtn != null) LibraryHeroDirBtn.Content = "目录模式";
                _browseHistory.Clear();
                if (_activeMount != null && !string.IsNullOrEmpty(_currentBrowsePath) && _currentBrowsePath != _activeMount.Url)
                        BrowseDirectoryAsync(_activeMount, _activeMount.Url);
                if (LibraryHomePanel != null)
                        DispatcherQueue.TryEnqueue(() => LibraryHomePanel.ChangeView(null, 0, null, true));
                if (SearchOverlayPanel != null) SearchOverlayPanel.Visibility = Visibility.Collapsed;
                ShowLibraryHome();
		((UIElement)SettingsOverlayPanel).Visibility = (Visibility)1;
		((UIElement)HomeWorkspaceGrid).Visibility = (Visibility)1;
		((UIElement)MediaBrowserGrid).Visibility = (Visibility)0;
		((ItemsControl)MediaBrowserListView).ItemsSource = _browserEntries;
		SetActiveTopTab("library");
		UpdateVideoVisibility();
		RefreshMediaSourceCombo();
		if (_mountedSources.Count == 0)
		{
			MediaBrowserStatusText.Text = "暂无已挂载源，请先到「设置 → 影视库与网盘」添加";
		}
		else if (_activeMount == null)
		{
			ComboBox mediaSourceCombo = MediaSourceCombo;
			if (((mediaSourceCombo != null) ? ((Selector)mediaSourceCombo).SelectedItem : null) is string displayText)
			{
				OpenMountByDisplayText(displayText);
			}
		}
		else if (!_libraryScanning && (!_catalogBackgroundRefreshDone || ShouldAutoScanCatalog(out _))) // v20 12h/incomplete re-check on open
		{
			// v35: 有缓存先上墙，后台检查一次；无缓存走全量扫描
			_ = ScanCatalogForActiveMountAsync(_activeMount);
		}
		// v37: flush refreshes deferred while settings was open
		if (_libraryHomeDirty) { _libraryHomeDirty = false; ApplyCatalogFilters(); }
		UpdateLibraryStatusText();
	}

	private void OpenMountByDisplayText(string displayText)
	{
		((UIElement)SettingsOverlayPanel).Visibility = (Visibility)1;
		((UIElement)HomeWorkspaceGrid).Visibility = (Visibility)1;
		((UIElement)MediaBrowserGrid).Visibility = (Visibility)0;
		((ItemsControl)MediaBrowserListView).ItemsSource = _browserEntries;
		SetActiveTopTab("library");
		UpdateVideoVisibility();
		if (_mountCreds.TryGetValue(displayText, out MountCredential value))
		{
			_activeMount = value;
			_browseHistory.Clear();
			BrowseDirectoryAsync(value, value.Url);
                        if (!_libraryScanning && (!_catalogBackgroundRefreshDone || ShouldAutoScanCatalog(out _)))
                                _ = ScanCatalogForActiveMountAsync(value);
			return;
		}
		Match match = Regex.Match(displayText, "(https?://[^\\s（]+|\\\\\\\\[^\\s（]+|[A-Za-z]:\\\\[^\\s（]+)");
		if (match.Success)
		{
			string value2 = match.Groups[1].Value;
			string type = value2.StartsWith("\\\\", StringComparison.Ordinal) ? "SMB" : (Regex.IsMatch(value2, "^[A-Za-z]:\\\\") ? "本地目录" : "WebDAV");
			MountCredential mountCredential = (_activeMount = new MountCredential
			{
				Type = type,
				Url = value2
			});
			_browseHistory.Clear();
			BrowseDirectoryAsync(mountCredential, mountCredential.Url);
                        _ = ScanCatalogForActiveMountAsync(mountCredential);
		}
		else
		{
			MediaBrowserStatusText.Text = "该旧记录未保存完整路径或账号密码，请点「修改 → 保存修改」补全一次";
		}
	}

	private async Task BrowseDirectoryAsync(MountCredential cred, string targetPath)
	{
		_browserEntries.Clear();
		_currentBrowsePath = targetPath;
		UpdateBrowseBreadcrumb(cred, targetPath);
		_browseStatusText = "目录模式：正在读取当前目录..."; UpdateLibraryStatusText();
		try
		{
			if (BuluskyTV.Windows.Services.CloudDriveService.IsCloudType(cred.Type))
			{
				string parentId = (string.IsNullOrEmpty(targetPath) || targetPath == cred.Url) ? "" : targetPath;
				_currentBrowsePath = parentId;
				var opt = ToCloudOptions(cred);
				var entries = await BuluskyTV.Windows.Services.CloudDriveService.ListAsync(_http, opt, parentId);
				ApplyCloudOptions(cred, opt);
				foreach (var entry in entries.OrderByDescending(e => e.IsDirectory).ThenBy(e => e.Name))
				{
					if (!entry.IsDirectory && !BuluskyTV.Windows.Services.CloudDriveService.IsVideoName(entry.Name))
						continue;
					_browserEntries.Add(new MediaEntry
					{
						Name = entry.Name,
						FullPath = entry.Id,
						IsDirectory = entry.IsDirectory,
						RemoteHint = entry.DirectPlayUrl
					});
				}
				_browseStatusText = _browserEntries.Count == 0
					? $"目录模式：当前目录未发现视频或子文件夹（来源：{cred.Type}）"
					: $"目录模式：当前目录共 {_browserEntries.Count} 项（文件夹+视频，来源：{cred.Type}，点击文件夹进入，点击视频取直链播放）";
				UpdateLibraryStatusText();
				return;
			}
			if (cred.Type == "本地目录" || cred.Type == "SMB")
			{
				if (cred.Type == "SMB") EnsureSmbSession(cred);
				if (!Directory.Exists(targetPath))
				{
					_browseStatusText = "目录模式：目录不存在或无权访问：" + MaskMountAddress(targetPath) + "（SMB 请检查共享名与账号密码）"; UpdateLibraryStatusText();
					return;
				}
				foreach (string dir in from d in Directory.GetDirectories(targetPath)
					orderby d
					select d)
				{
					_browserEntries.Add(new MediaEntry
					{
						Name = Path.GetFileName(dir),
						FullPath = dir,
						IsDirectory = true
					});
				}
				foreach (string file in from f in Directory.GetFiles(targetPath)
					orderby f
					select f)
				{
					if (Regex.IsMatch(Path.GetExtension(file), "^\\.(mp4|mkv|avi|mov|ts|m2ts|flv|wmv|webm|rmvb|iso|strm)$", RegexOptions.IgnoreCase))
					{
						_browserEntries.Add(new MediaEntry
						{
							Name = Path.GetFileName(file),
							FullPath = file,
							IsDirectory = false
						});
					}
				}
				_browseStatusText = $"目录模式：当前目录共 {_browserEntries.Count} 项（文件夹+视频，点击文件夹进入，点击视频播放）"; UpdateLibraryStatusText();
				return;
			}
			string reqUrl = targetPath.EndsWith("/") ? targetPath : (targetPath + "/");
                        using HttpRequestMessage req = new HttpRequestMessage(new HttpMethod("PROPFIND"), reqUrl);
			req.Headers.Add("Depth", "1");
			if (!string.IsNullOrEmpty(cred.Username))
			{
				string token = Convert.ToBase64String(Encoding.UTF8.GetBytes(cred.Username + ":" + cred.Password));
				req.Headers.Authorization = new AuthenticationHeaderValue("Basic", token);
			}
			using HttpResponseMessage resp = await _http.SendAsync(req);
			if (!resp.IsSuccessStatusCode)
			{
				_browseStatusText = "目录模式：读取目录失败，请确认地址与账号密码"; UpdateLibraryStatusText();
				return;
			}
			XDocument doc = XDocument.Parse(await resp.Content.ReadAsStringAsync());
			XNamespace dav = "DAV:";
			Uri baseUri = new Uri(targetPath.EndsWith("/") ? targetPath : (targetPath + "/"));
			List<MediaEntry> items = new List<MediaEntry>();
			foreach (XElement response in doc.Descendants(dav + "response"))
			{
				string href = response.Element(dav + "href")?.Value;
				if (string.IsNullOrWhiteSpace(href))
				{
					continue;
				}
				Uri fullUri = new Uri(baseUri, href);
				if (!(fullUri.AbsolutePath.TrimEnd('/') == baseUri.AbsolutePath.TrimEnd('/')))
				{
					bool isDir = response.Descendants(dav + "collection").Any() || href.EndsWith("/");
					string name = Uri.UnescapeDataString(fullUri.AbsolutePath.TrimEnd('/').Split('/').LastOrDefault() ?? href);
					if (isDir || Regex.IsMatch(Path.GetExtension(name), "^\\.(mp4|mkv|avi|mov|ts|m2ts|flv|wmv|webm|rmvb|iso|strm)$", RegexOptions.IgnoreCase))
					{
						items.Add(new MediaEntry
						{
							Name = name,
							FullPath = fullUri.ToString(),
							IsDirectory = isDir
						});
					}
				}
			}
			foreach (MediaEntry item in from i in items
				orderby i.IsDirectory descending, i.Name
				select i)
			{
				_browserEntries.Add(item);
			}
			_browseStatusText = ((items.Count == 0) ? "目录模式：当前目录未发现视频或子文件夹" : $"目录模式：当前目录共 {items.Count} 项（文件夹+视频，点击文件夹进入，点击视频直接播放）"); UpdateLibraryStatusText();
		}
		catch (Exception ex)
		{
			Exception ex2 = ex;
			_browseStatusText = "目录模式：读取目录出错：" + SanitizeUiText(ex2.Message); UpdateLibraryStatusText();
		}
	}

	private void OnMediaBrowserItemClicked(object sender, ItemClickEventArgs e)
	{
		if (!(e.ClickedItem is MediaEntry mediaEntry) || _activeMount == null)
		{
			return;
		}
		if (mediaEntry.IsDirectory)
		{
			_browseHistory.Push(_currentBrowsePath);
			BrowseDirectoryAsync(_activeMount, mediaEntry.FullPath);
			return;
		}
		if (BuluskyTV.Windows.Services.CloudDriveService.IsCloudType(_activeMount.Type))
		{
			_ = PlayBrowseCloudEntryAsync(mediaEntry);
			return;
		}
		PlayMediaEntry(mediaEntry);
        }

	private async Task PlayBrowseCloudEntryAsync(MediaEntry mediaEntry)
	{
		if (_activeMount == null) return;
		try
		{
			MediaBrowserStatusText.Text = $"正在从{_activeMount.Type}取播放直链...";
			var opt = ToCloudOptions(_activeMount);
			string playUrl = await BuluskyTV.Windows.Services.CloudDriveService.ResolvePlayUrlAsync(
				_http, opt, mediaEntry.FullPath, mediaEntry.RemoteHint);
			ApplyCloudOptions(_activeMount, opt);
			SaveSettingsToDisk();
			if (string.IsNullOrWhiteSpace(playUrl))
			{
				MediaBrowserStatusText.Text = "该文件没有可用播放直链，请刷新目录后重试";
				return;
			}
			PlayMediaEntry(new MediaEntry { Name = mediaEntry.Name, FullPath = playUrl, IsDirectory = false });
		}
		catch (Exception ex)
		{
			MediaBrowserStatusText.Text = "取播放直链失败：" + SanitizeUiText(ex.Message);
		}
	}


        // v55: playback dock is context-specific. Live is not a film:
        // no subtitle/audio/speed/aspect/settings adjustments there.
        // VOD keeps film controls; voice lives beside search in the top bar.
        private void RefreshPlaybackDockButtons()
        {
                bool vod = _isVodPlayback;
                // v71: live dock bar removed per Cheal; the strip is VOD-only now.
                if (CinemaTrackStrip != null)
                        CinemaTrackStrip.Visibility = (vod && _chromeVisible) ? Visibility.Visible : Visibility.Collapsed;
                if (CapVoiceBtn != null) CapVoiceBtn.Visibility = Visibility.Collapsed;
                if (CapQualityBtn != null) CapQualityBtn.Visibility = vod ? Visibility.Collapsed : Visibility.Visible;
                if (CapSubtitleBtn != null) CapSubtitleBtn.Visibility = vod ? Visibility.Visible : Visibility.Collapsed;
                if (CapAudioBtn != null) CapAudioBtn.Visibility = vod ? Visibility.Visible : Visibility.Collapsed;
                if (CapSpeedBtn != null) CapSpeedBtn.Visibility = vod ? Visibility.Visible : Visibility.Collapsed;
                if (CapAspectBtn != null) CapAspectBtn.Visibility = vod ? Visibility.Visible : Visibility.Collapsed;
                if (CapSettingsBtn != null) CapSettingsBtn.Visibility = Visibility.Collapsed;
                if (CapFavoriteBtn != null) CapFavoriteBtn.Visibility = Visibility.Visible;
                if (CapMuteBtn != null) CapMuteBtn.Visibility = Visibility.Visible;
                if (CapFullscreenBtn != null) CapFullscreenBtn.Visibility = Visibility.Visible;
                if (!vod)
                {
                        if (CinemaCapsuleOptionsBar != null) CinemaCapsuleOptionsBar.Visibility = Visibility.Collapsed;
                        _activeCapsuleCategory = "";
                        SetTrackSelectorVisible(false);
                        try { _vlcPlayer?.SetRate(1.0f); } catch { }
                }
        }

        // ===== v27 点播播放布局 =====
        private void EnterVodPlayback(string title)
        {
                ExitLiveFocusMode(restoreClassic: false); // v56
                if (LibraryHomePanel != null) _savedLibraryScrollOffset = LibraryHomePanel.VerticalOffset;
                _isVodPlayback = true;
                ClearSearchBoxForPlayback();
                _vodControlsVisible = true;
                _vodIdleTicks = 0;
                if (SearchOverlayPanel != null) SearchOverlayPanel.Visibility = Visibility.Collapsed;
                SettingsOverlayPanel.Visibility = Visibility.Collapsed;
                if (MediaBrowserGrid != null) MediaBrowserGrid.Visibility = Visibility.Collapsed;
                HomeWorkspaceGrid.Visibility = Visibility.Visible;
                // 隐藏直播分类栏+频道列表，视频区占满主体
                if (LeftChannelBorder != null) LeftChannelBorder.Visibility = Visibility.Collapsed;
                if (HomeWorkspaceGrid.ColumnDefinitions.Count > 0)
                        HomeWorkspaceGrid.ColumnDefinitions[0].Width = new GridLength(0);
                HomeWorkspaceGrid.ColumnSpacing = 0;
                // v44: 全屏隐藏中进下一集保持隐藏，不把标题条/dock 顶出来
                if (VodTitleBar != null) VodTitleBar.Visibility = _chromeVisible ? Visibility.Visible : Visibility.Collapsed;
                if (VodTitleText != null) { VodTitleText.Text = title ?? ""; ToolTipService.SetToolTip(VodTitleText, title ?? ""); }
                if (VodControlsRow != null) VodControlsRow.Visibility = Visibility.Visible;
                if (CinemaTrackStrip != null) CinemaTrackStrip.Visibility = _chromeVisible ? Visibility.Visible : Visibility.Collapsed;
                RefreshPlaybackDockButtons(); // v55
                SetActiveTopTab("library");
                UpdateVideoHostMargins();
                UpdateVideoVisibility();
                StartVodUiTimer();
                // v28: 不自动抢焦点（焦点在控件上会阻止自动隐藏）；键盘/遥控显现时再落焦点
        }

        private void RestoreLiveLayout()
        {
                _isVodPlayback = false;
                _vodControlsVisible = _chromeVisible;
                if (!_immersiveActive) _vodUiTimer?.Stop();
                // v28: 沉浸隐藏中切回直播布局不把左栏顶出来，显现时统一恢复
                // v44: 真全屏里左栏永不显现，浮现只有 dock
                bool showLeft = _chromeVisible && !_isFullscreen;
                if (LeftChannelBorder != null)
                        LeftChannelBorder.Visibility = showLeft
                                ? (_autoHideLeftBar && !_immersiveActive ? Visibility.Collapsed : Visibility.Visible)
                                : Visibility.Collapsed;
                if (HomeWorkspaceGrid.ColumnDefinitions.Count > 0)
                        HomeWorkspaceGrid.ColumnDefinitions[0].Width = new GridLength(showLeft ? 308 : 0);
                HomeWorkspaceGrid.ColumnSpacing = showLeft ? 12 : 0;
                if (VodTitleBar != null) VodTitleBar.Visibility = Visibility.Collapsed;
                if (VodControlsRow != null) VodControlsRow.Visibility = Visibility.Collapsed;
                if (CinemaTrackStrip != null)
                        CinemaTrackStrip.Visibility = _chromeVisible ? Visibility.Visible : Visibility.Collapsed;
                RefreshPlaybackDockButtons(); // v55
                UpdateVideoHostMargins();
        }

        // 返回影视库刚才的位置：目录层级/海报墙滚动位置都保留（MediaBrowserGrid 内部状态未动）
        private void ExitVodPlaybackToLibrary()
        {
                if (_isFullscreen) SetFullscreen(false); // v44: 返回影视库先退全屏恢复顶栏
                try { _vlcPlayer?.SetPause(true); } catch { }
                ExitImmersivePlayback();
                RestoreLiveLayout();
                HomeWorkspaceGrid.Visibility = Visibility.Collapsed;
                if (MediaBrowserGrid != null) MediaBrowserGrid.Visibility = Visibility.Visible;
                SetActiveTopTab("library");
                UpdateVideoVisibility();
                if (LibraryHomePanel != null && LibraryHomePanel.Visibility == Visibility.Visible)
                        DispatcherQueue.TryEnqueue(() => LibraryHomePanel.ChangeView(null, _savedLibraryScrollOffset, null, true));
                ShowCinemaToast("已暂停并返回影视库");
        }

        private void StartVodUiTimer()
        {
                if (_vodUiTimer == null)
                {
                        _vodUiTimer = new DispatcherTimer { Interval = TimeSpan.FromMilliseconds(250) };
                        _vodUiTimer.Tick += (_, _) => VodUiTick();
                }
                _vodUiTimer.Start();
        }

        private static string FormatVodTime(long ms)
        {
                if (ms < 0) ms = 0;
                var t = TimeSpan.FromMilliseconds(ms);
                return t.TotalHours >= 1 ? $"{(int)t.TotalHours}:{t.Minutes:00}:{t.Seconds:00}" : $"{t.Minutes:00}:{t.Seconds:00}";
        }

        private void VodUiTick()
        {
                if (_vlcPlayer == null) return;
                if (!_isVodPlayback) { ImmersiveTick(); return; }
                // 进度条/时间/暂停按钮状态
                try
                {
                        long len = _vlcPlayer.Length;
                        long time = _vlcPlayer.Time;
                        _updatingVodSeek = true;
                        if (VodSeekSlider != null)
                        {
                                VodSeekSlider.IsEnabled = len > 0;
                                VodSeekSlider.Value = len > 0 ? Math.Clamp(time * 1000.0 / len, 0, 1000) : 0;
                        }
                        _updatingVodSeek = false;
                        if (VodTimeText != null)
                                VodTimeText.Text = len > 0 ? $"{FormatVodTime(time)} / {FormatVodTime(len)}" : "直播流无进度";
                        if (VodPauseBtn != null)
                                VodPauseBtn.Content = _vlcPlayer.IsPlaying ? "暂停" : "继续";
                }
                catch { _updatingVodSeek = false; }
                ImmersiveTick();
        }

        // ===== v28 沉浸式播放（直播+点播）=====
        // 播放后视频铺满整个窗口内容区、所有控件隐藏；鼠标移动/手指点按/
        // 遥控方向键/任意键显现，3.5 秒无操作再隐藏。显现时恢复原布局
        // （原生视频 HWND 会盖住 XAML 覆盖层 airspace，不能做悬浮覆盖，
        // 故显现=顶栏/左栏/dock 回到原位、视频区相应让位，不遮挡控件）。
        private void EnterImmersivePlayback()
        {
                if (_currentChannel == null) return;
                if (HomeWorkspaceGrid == null || HomeWorkspaceGrid.Visibility != Visibility.Visible) return;
                if (SettingsOverlayPanel != null && SettingsOverlayPanel.Visibility == Visibility.Visible) return;
                if (MediaBrowserGrid != null && MediaBrowserGrid.Visibility == Visibility.Visible) return;
                if (SearchOverlayPanel != null && SearchOverlayPanel.Visibility == Visibility.Visible) return;
                // v44: 窗口内沉浸受设置开关控制（旧版开关只存不用）；真全屏强制沉浸不受开关影响
                if (!_isFullscreen && !_settings.ImmersiveMode) return;
                bool wasActive = _immersiveActive;
                _immersiveActive = true;
                _keyboardFocusPinned = false;
                if (_isFullscreen && wasActive && !_chromeVisible)
                {
                        // v44: 全屏中切频道/下一集保持隐藏铺满，不把控件顶出来、不退出全屏
                        _immersiveIdleTicks = 0;
                }
                else if (!wasActive || !_chromeVisible)
                {
                        // 刚开始播放：控件短暂可见（约 1.5 秒）后自动隐藏铺满
                        SetChromeVisible(true);
                        _immersiveIdleTicks = 6;
                }
                else
                {
                        _immersiveIdleTicks = 0;
                }
                StartVodUiTimer();
        }

        private void ExitImmersivePlayback()
        {
                if (_liveFocusActive) { ExitLiveFocusMode(restoreClassic: true); _immersiveActive = false; _keyboardFocusPinned = false; if (_isVodPlayback) StartVodUiTimer(); else _vodUiTimer?.Stop(); return; } // v56
                if (!_immersiveActive) { return; }
                _immersiveActive = false;
                _keyboardFocusPinned = false;
                // v44: 点播进度条靠同一计时器，退沉浸不能停表（旧版进度会冻住）
                if (_isVodPlayback) StartVodUiTimer(); else _vodUiTimer?.Stop();
                SetChromeVisible(true);
        }

        private void SetChromeVisible(bool visible)
        {
                if (_liveFocusActive) { SetLiveFocusVisible(visible); return; } // v56: overlay fades, video stays fullscreen
                _chromeVisible = visible;
                _vodControlsVisible = visible;
                if (visible) _immersiveIdleTicks = 0;
                // v44: 真全屏里顶栏导航永不显现（行高恒 0），鼠标浮现只回
                // 标题条+dock；窗口内沉浸显现恢复 72，拖动/窗口按钮随顶栏恢复。
                bool showTopNav = visible && !_isFullscreen;
                if (RootLayoutGrid != null && RootLayoutGrid.RowDefinitions.Count > 0)
                        RootLayoutGrid.RowDefinitions[0].Height = new GridLength(showTopNav ? 72 : 0);
                if (TopNavBorder != null)
                        TopNavBorder.Visibility = showTopNav
                                ? ((_autoHideTopBar && !_immersiveActive && SettingsOverlayPanel.Visibility != Visibility.Visible) ? Visibility.Collapsed : Visibility.Visible)
                                : Visibility.Collapsed;
                if (HomeWorkspaceGrid != null)
                {
                        // v44: 全屏工作区边距归零，显现控件也不留四周大边框
                        HomeWorkspaceGrid.Margin = showTopNav ? new Thickness(14, 6, 14, 8) : new Thickness(0);
                        HomeWorkspaceGrid.ColumnSpacing = visible && !_isVodPlayback && !_isFullscreen ? 12 : 0;
                        if (HomeWorkspaceGrid.ColumnDefinitions.Count > 0)
                                HomeWorkspaceGrid.ColumnDefinitions[0].Width = new GridLength(visible && !_isVodPlayback && !_isFullscreen ? 308 : 0);
                }
                if (LeftChannelBorder != null)
                        LeftChannelBorder.Visibility = visible && !_isVodPlayback && !_isFullscreen
                                ? (_autoHideLeftBar && !_immersiveActive ? Visibility.Collapsed : Visibility.Visible)
                                : Visibility.Collapsed;
                if (VodTitleBar != null)
                        VodTitleBar.Visibility = visible && _isVodPlayback ? Visibility.Visible : Visibility.Collapsed;
                // v68: chrome wake must not resurrect the dock on the idle page
                RefreshPlaybackDockButtons();
                if (!visible)
                {
                        if (CinemaCapsuleOptionsBar != null) CinemaCapsuleOptionsBar.Visibility = Visibility.Collapsed;
                        if (TrackSelectorPopup != null) TrackSelectorPopup.Visibility = Visibility.Collapsed;
                }
                // v44: 控件隐藏时鼠标指针一起隐藏，显现/退出立即恢复
                SetImmersiveCursorVisible(visible);
                UpdateVideoHostMargins();
                ScheduleVideoBoundsSync();
        }

        // v44: ShowCursor 是系统计数器，隐藏压到负、恢复抬回非负，标志位防重复压栈
        private void SetImmersiveCursorVisible(bool visible)
        {
                try
                {
                        if (!visible && !_cursorHiddenByImmersive)
                        {
                                for (int i = 0; i < 32 && ShowCursor(false) >= 0; i++) { }
                                _cursorHiddenByImmersive = true;
                        }
                        else if (visible && _cursorHiddenByImmersive)
                        {
                                for (int i = 0; i < 32 && ShowCursor(true) < 0; i++) { }
                                _cursorHiddenByImmersive = false;
                        }
                }
                catch { _cursorHiddenByImmersive = false; }
        }

        private void ShowChrome(bool focusControls)
        {
                if (_liveFocusActive) { if (!_liveFocusVisible) SetLiveFocusVisible(true); else _immersiveIdleTicks = 0; if (focusControls) _keyboardFocusPinned = true; return; } // v56
                if (!_chromeVisible) SetChromeVisible(true);
                else _immersiveIdleTicks = 0;
                if (focusControls)
                {
                        _keyboardFocusPinned = true;
                        DispatcherQueue.TryEnqueue(() =>
                        {
                                if (_isVodPlayback) VodPauseBtn?.Focus(FocusState.Programmatic);
                                else if (ChannelListView != null && ChannelListView.SelectedItem != null)
                                {
                                        var item = ChannelListView.ContainerFromItem(ChannelListView.SelectedItem) as Control;
                                        (item ?? (Control)ChannelListView).Focus(FocusState.Programmatic);
                                }
                                else CapQualityBtn?.Focus(FocusState.Programmatic); // v55: live dock focus starts on route
                        });
                }
        }

        private bool ChromeInteractionPinned()
        {
                // 暂停、故障横幅、胶囊选项/轨道选择打开、键盘焦点在控件上：不隐藏
                try
                {
                        if (_vlcPlayer == null || !_vlcPlayer.IsPlaying) return true;
                        if (FailoverBanner != null && FailoverBanner.Visibility == Visibility.Visible) return true;
                        if (CinemaCapsuleOptionsBar != null && CinemaCapsuleOptionsBar.Visibility == Visibility.Visible) return true;
                        if (TrackSelectorPopup != null && TrackSelectorPopup.Visibility == Visibility.Visible) return true;
                        if (_liveFocusActive && _liveFocusVisible && (_liveFocusPointerInside || _liveFocusDwellChannel != null)) return true; // v56
                        if (_keyboardFocusPinned && ChromeFocusInside()) return true;
                        var focused = Microsoft.UI.Xaml.Input.FocusManager.GetFocusedElement(Content.XamlRoot);
                        if (focused is ComboBox combo && combo.IsDropDownOpen) return true;
                }
                catch { }
                return false;
        }

        private bool ChromeFocusInside()
        {
                try
                {
                        var focused = Microsoft.UI.Xaml.Input.FocusManager.GetFocusedElement(Content.XamlRoot) as DependencyObject;
                        while (focused != null)
                        {
                                if (focused == CinemaTrackStrip || focused == VodTitleBar ||
                                    focused == TopNavBorder || focused == LeftChannelBorder) return true;
                                focused = Microsoft.UI.Xaml.Media.VisualTreeHelper.GetParent(focused);
                        }
                }
                catch { }
                return false;
        }

        private void ImmersiveTick()
        {
                if (_liveFocusActive) SyncLiveFocusOverlayBounds(); // v56: follow move/resize/fullscreen
                if (!_immersiveActive) return;
                // v44: 窗口内关掉沉浸开关立即恢复控件；真全屏不受开关影响
                if (!_isFullscreen && !_settings.ImmersiveMode) { ExitImmersivePlayback(); return; }
                try
                {
                        bool activity = false;
                        // 鼠标移动（视频区是原生 HWND，XAML PointerMoved 收不到，轮询光标）
                        if (GetCursorPos(out var pt))
                        {
                                if (_lastCursorX >= 0 && (pt.X != _lastCursorX || pt.Y != _lastCursorY))
                                        activity = true;
                                _lastCursorX = pt.X; _lastCursorY = pt.Y;
                        }
                        // 手指点按/鼠标单击：触摸会提升为鼠标左键，轮询左键按下边沿，
                        // 点在原生视频窗口上也能检测；单击只显现控件，不暂停/播放。
                        bool leftDown = (GetAsyncKeyState(0x01) & 0x8000) != 0;
                        bool fullscreenToggled = false;
                        if (leftDown && !_lastLeftButtonDown)
                        {
                                activity = true;
                                // 隐藏状态下双击视频区切换真全屏（单击只显现，不误触暂停）
                                var now = DateTime.Now;
                                if (!_chromeVisible && (now - _lastVideoClickAt).TotalMilliseconds < 450)
                                {
                                        SetFullscreen(!IsFullscreen());
                                        fullscreenToggled = true;
                                        _lastVideoClickAt = DateTime.MinValue;
                                }
                                else
                                {
                                        _lastVideoClickAt = now;
                                }
                        }
                        _lastLeftButtonDown = leftDown;
                        if (activity)
                        {
                                _keyboardFocusPinned = false;
                                // v44: 双击进全屏当帧不再显现控件，保持立即铺满
                                if (!fullscreenToggled) ShowChrome(false);
                                return;
                        }
                        // 暂停时控件必须可见
                        if ((_vlcPlayer == null || !_vlcPlayer.IsPlaying) && !_chromeVisible)
                        {
                                ShowChrome(false);
                                return;
                        }
                        if (_chromeVisible && !ChromeInteractionPinned())
                        {
                                // 250ms 一 tick，12 tick = 3 秒无操作自动隐藏（v44）
                                if (++_immersiveIdleTicks >= 12) SetChromeVisible(false);
                        }
                        else
                        {
                                _immersiveIdleTicks = 0;
                        }
                }
                catch { }
        }

        // 键盘/遥控：隐藏状态下任意键（Esc 除外）先显现并落焦点，不直接切台/激活；
        // 显现状态下方向键等导航键钉住焦点不自动隐藏，其余键重置隐藏计时。
        // v44: F11 切换真全屏（播放工作区内；设置/搜索/影视库页不响应，退出全屏除外）
        private void HandleFullscreenKey(Microsoft.UI.Xaml.Input.KeyRoutedEventArgs ke)
        {
                bool bound = ShortcutComboFromEvent(ke) == GetShortcutBinding("fullscreen");
                bool f11Fallback = ke.Key == WinVirtualKey.F11 && !ShortcutComboTakenByOther("F11", "fullscreen");
                if (!bound && !f11Fallback) return;
                bool overlayOpen = (SettingsOverlayPanel != null && SettingsOverlayPanel.Visibility == Visibility.Visible)
                        || (SearchOverlayPanel != null && SearchOverlayPanel.Visibility == Visibility.Visible)
                        || (MediaBrowserGrid != null && MediaBrowserGrid.Visibility == Visibility.Visible);
                if (overlayOpen && !_isFullscreen) return;
                SetFullscreen(!IsFullscreen());
                ke.Handled = true;
        }

        private void OnImmersiveKeyDown(Microsoft.UI.Xaml.Input.KeyRoutedEventArgs ke)
        {
                if (ke.Handled || !_immersiveActive || ke.Key == WinVirtualKey.Escape) return;
                if (SettingsOverlayPanel != null && SettingsOverlayPanel.Visibility == Visibility.Visible) return;
                if (!_chromeVisible)
                {
                        ShowChrome(true);
                        ke.Handled = true;
                        return;
                }
                _immersiveIdleTicks = 0;
                if (ke.Key == WinVirtualKey.Up || ke.Key == WinVirtualKey.Down ||
                    ke.Key == WinVirtualKey.Left || ke.Key == WinVirtualKey.Right ||
                    ke.Key == WinVirtualKey.Tab || ke.Key == WinVirtualKey.Enter ||
                    ke.Key == WinVirtualKey.Space || ke.Key == WinVirtualKey.GamepadDPadUp ||
                    ke.Key == WinVirtualKey.GamepadDPadDown || ke.Key == WinVirtualKey.GamepadDPadLeft ||
                    ke.Key == WinVirtualKey.GamepadDPadRight || ke.Key == WinVirtualKey.GamepadA)
                {
                        _keyboardFocusPinned = true;
                }
        }

        private bool VodFocusInsideControls() => ChromeFocusInside();
        private bool VodFocusInsideControlsLegacy()
        {
                try
                {
                        var focused = Microsoft.UI.Xaml.Input.FocusManager.GetFocusedElement(Content.XamlRoot) as DependencyObject;
                        while (focused != null)
                        {
                                if (focused == CinemaTrackStrip || focused == VodTitleBar) return true;
                                focused = Microsoft.UI.Xaml.Media.VisualTreeHelper.GetParent(focused);
                        }
                }
                catch { }
                return false;
        }

        private void SetVodControlsVisible(bool visible) => SetChromeVisible(visible);

        private bool IsFullscreen()
        {
                try
                {
                        var hwnd = WinRT.Interop.WindowNative.GetWindowHandle(this);
                        var appWin = Microsoft.UI.Windowing.AppWindow.GetFromWindowId(Microsoft.UI.Win32Interop.GetWindowIdFromWindow(hwnd));
                        return appWin?.Presenter?.Kind == Microsoft.UI.Windowing.AppWindowPresenterKind.FullScreen;
                }
                catch { return false; }
        }

        private void OnVodBackClicked(object sender, RoutedEventArgs e) => ExitVodPlaybackToLibrary();
        private void OnVodFullscreenClicked(object sender, RoutedEventArgs e) => SetFullscreen(!IsFullscreen());
        private void OnVodPauseClicked(object sender, RoutedEventArgs e)
        {
                if (_vlcPlayer == null) return;
                try { _vlcPlayer.SetPause(_vlcPlayer.IsPlaying); } catch { }
                _vodIdleTicks = 0;
        }
        private void OnVodSeekBackClicked(object sender, RoutedEventArgs e) { SeekBy(-30); _vodIdleTicks = 0; }
        private void OnVodSeekForwardClicked(object sender, RoutedEventArgs e) { SeekBy(30); _vodIdleTicks = 0; }
        private void OnVodSeekSliderChanged(object sender, Microsoft.UI.Xaml.Controls.Primitives.RangeBaseValueChangedEventArgs e)
        {
                if (_updatingVodSeek || _vlcPlayer == null) return;
                try
                {
                        if (_vlcPlayer.Length > 0)
                                _vlcPlayer.Position = (float)Math.Clamp(e.NewValue / 1000.0, 0, 1);
                }
                catch { }
                _vodIdleTicks = 0;
        }

        private void PlayMediaEntry(MediaEntry mediaEntry)
        {
                StopHoverPreview(); // v54
                if (_activeMount == null || mediaEntry == null) return;
                string text = mediaEntry.FullPath;
		if (_activeMount.Type == "WebDAV" && !string.IsNullOrEmpty(_activeMount.Username))
		{
			UriBuilder uriBuilder = new UriBuilder(text)
			{
				UserName = _activeMount.Username,
				Password = _activeMount.Password
			};
			text = uriBuilder.Uri.ToString();
		}
		ChannelItem channelItem = new ChannelItem
		{
			Name = mediaEntry.Name,
			QualityBadge = "VOD"
		};
		channelItem.Routes.Add(new RouteItem
		{
			Url = text,
			Quality = "VOD"
		});
		// v27: 点播进点播布局（隐藏直播左栏、片名+进度条），不再跳直播页
		EnterVodPlayback(mediaEntry.Name);
		PlayChannel(channelItem);
	}

	// v27: 目录面包屑（不显示完整服务器地址，只显示层级与当前文件夹名）
	private void UpdateBrowseBreadcrumb(MountCredential cred, string targetPath)
	{
		if (MediaBrowserPathText == null) return;
		bool isRoot = string.IsNullOrEmpty(targetPath) || targetPath == cred.Url;
		if (isRoot) { MediaBrowserPathText.Text = "当前目录：根目录"; return; }
		string name = targetPath.TrimEnd('/', '\\').Split('/', '\\').LastOrDefault() ?? "";
		try { name = Uri.UnescapeDataString(name); } catch { }
		MediaBrowserPathText.Text = $"当前目录：根目录 / … / {name}（第 {_browseHistory.Count + 1} 层，点「回影视库首页」直接回首页）";
	}

	private void OnMediaBrowserHomeClicked(object sender, RoutedEventArgs e)
	{
		_browseHistory.Clear();
		if (_activeMount != null) BrowseDirectoryAsync(_activeMount, _activeMount.Url);
		if (PosterWallPanel != null) PosterWallPanel.Visibility = Visibility.Visible;
		if (DirectoryModePanel != null) DirectoryModePanel.Visibility = Visibility.Collapsed;
		if (ToggleLibraryViewBtn != null) ToggleLibraryViewBtn.Content = "目录模式";
		if (LibraryHeroDirBtn != null) LibraryHeroDirBtn.Content = "目录模式";
		ShowLibraryHome();
	}

	private void OnMediaBrowserUpClicked(object sender, RoutedEventArgs e)
	{
		if (_activeMount != null && _browseHistory.Count > 0)
		{
			string targetPath = _browseHistory.Pop();
			BrowseDirectoryAsync(_activeMount, targetPath);
		}
	}

	private void OnMediaBrowserRefreshClicked(object sender, RoutedEventArgs e)
	{
		var cred = _activeMount ?? _mountCreds.Values.FirstOrDefault();
		if (cred == null)
		{
			_libraryScanSummary = "暂无已挂载源，请先到「设置 → 影视库与网盘」添加后再刷新扫描";
			UpdateLibraryStatusText();
			RefreshLibraryHome();
			return;
		}
		_metaCache.Clear();
		_ = ScanCatalogForActiveMountAsync(cred, forceFullScan: true); // v35 手动刷新强制全量
	}

	// v24: Settings > Library > Scan & scrape - real rescan of all mounted sources
	private async void OnRescanCatalogClicked(object sender, RoutedEventArgs e)
	{
		if (_mountCreds.Count == 0)
		{
			if (ScanScrapeStatusText != null) ScanScrapeStatusText.Text = "尚未挂载任何影视库：先到「文件源」挂载 WebDAV/本地目录/网盘后再重新扫描。";
			return;
		}
		if (ScanScrapeStatusText != null) ScanScrapeStatusText.Text = "正在递归全量重新扫描全部已挂载源，请稍候...";
		try
		{
			_metaCache.Clear();
			var cred = _activeMount ?? _mountCreds.Values.First();
			await ScanCatalogForActiveMountAsync(cred, forceFullScan: true); // v35 手动重新扫描强制全量
			if (ScanScrapeStatusText != null)
				ScanScrapeStatusText.Text = string.IsNullOrEmpty(_libraryScanSummary) ? ("扫描完成，共 " + _allCatalogItems.Count + " 部") : _libraryScanSummary;
		}
		catch (Exception ex)
		{
			if (ScanScrapeStatusText != null) ScanScrapeStatusText.Text = "重新扫描失败：" + SanitizeUiText(ex.Message);
		}
	}


        private string _activeTrackMode = "quality";
        private string _selectedQualityMode = "自适应";
        private bool _autoHideTopBar = false;
        private bool _autoHideLeftBar = false;
        private int _glassOpacityPercent = 85;

        private void InitWindowAndChromeControllers()
        {
                if (_chromeControllersInitialized) return;
                _chromeControllersInitialized = true;
                try { ExtendsContentIntoTitleBar = true; } catch { } // 不用整条顶栏作拖动区，避免覆盖按钮；空白处 PointerPressed 拖动
                try
                {
                        var hwnd = WinRT.Interop.WindowNative.GetWindowHandle(this);
                        var winId = Microsoft.UI.Win32Interop.GetWindowIdFromWindow(hwnd);
                        var appWin = Microsoft.UI.Windowing.AppWindow.GetFromWindowId(winId);
                        if (appWin != null)
                        {
                                appWin.Changed += (_, _) =>
                                {
                                        // v44: 系统侧退出/进入全屏时同步状态，恢复顶栏与光标
                                        bool fsNow = appWin.Presenter?.Kind == Microsoft.UI.Windowing.AppWindowPresenterKind.FullScreen;
                                        if (fsNow != _isFullscreen)
                                        {
                                                _isFullscreen = fsNow;
                                                if (VodFullscreenBtn != null) VodFullscreenBtn.Content = fsNow ? "退出全屏" : "全屏";
                                                if (!fsNow) { SetImmersiveCursorVisible(true); SetChromeVisible(true); }
                                        }
                                        SyncLiveFocusOverlayBounds(); // v56
                                        if (MaxIconGrid != null && RestoreIconGrid != null && appWin.Presenter is Microsoft.UI.Windowing.OverlappedPresenter op)
                                        {
                                                // v40: vector icons, toggle maximize/restore grids (shared center)
                                                bool maximized = op.State == Microsoft.UI.Windowing.OverlappedPresenterState.Maximized;
                                                MaxIconGrid.Visibility = maximized ? Visibility.Collapsed : Visibility.Visible;
                                                RestoreIconGrid.Visibility = maximized ? Visibility.Visible : Visibility.Collapsed;
                                        }
                                };
                        }
                }
                catch { }

                _autoHideTopTimer = new DispatcherTimer { Interval = TimeSpan.FromSeconds(5) };
                _autoHideTopTimer.Tick += (_, _) =>
                {
                        _autoHideTopTimer.Stop();
                        if (_autoHideTopBar && TopNavBorder != null && SettingsOverlayPanel.Visibility != Visibility.Visible)
                        {
                                TopNavBorder.Visibility = Visibility.Collapsed;
                        }
                };

                _autoHideLeftTimer = new DispatcherTimer { Interval = TimeSpan.FromSeconds(5) };
                _autoHideLeftTimer.Tick += (_, _) =>
                {
                        _autoHideLeftTimer.Stop();
                        if (_autoHideLeftBar && LeftChannelBorder != null && HomeWorkspaceGrid.Visibility == Visibility.Visible)
                        {
                                LeftChannelBorder.Visibility = Visibility.Collapsed;
                        }
                };

                if (Content is UIElement rootEl)
                {
                        rootEl.PointerMoved += OnRootPointerMovedForAutoHide;
                }
                // v33 设计发挥接线：卡片悬停放大、设置整行条描边
                WireCardHover(RecentAddedRow);
                WireCardHover(CategoryRow);
                WireCardHover(AiRecommendRow);
                WireCardHover(MediaPosterGrid);
                WireHoverPreviewInit(); // v54
                WireSettingsRowHover();
                DispatcherQueue.TryEnqueue(RefreshLiveSelectionVisuals);
                if (TopNavBorder != null)
                {
                        TopNavBorder.PointerPressed += OnTopNavPointerPressedForDrag;
                        TopNavBorder.PointerEntered += (_, _) => { _autoHideTopTimer?.Stop(); TopNavBorder.Visibility = Visibility.Visible; };
                        TopNavBorder.PointerExited += (_, _) => ScheduleTopAutoHide();
                }
                if (LeftChannelBorder != null)
                {
                        LeftChannelBorder.PointerEntered += (_, _) => { _autoHideLeftTimer?.Stop(); LeftChannelBorder.Visibility = Visibility.Visible; };
                        LeftChannelBorder.PointerExited += (_, _) => ScheduleLeftAutoHide();
                }

                ApplyGlassOpacity(_glassOpacityPercent > 0 ? _glassOpacityPercent : 85);
                ApplyChromeAutoHideState();
        }

        [DllImport("user32.dll")] private static extern bool ReleaseCapture();
        [DllImport("user32.dll")] private static extern nint SendMessage(nint hWnd, int msg, nint wParam, nint lParam);
        private void OnTopNavPointerPressedForDrag(object sender, Microsoft.UI.Xaml.Input.PointerRoutedEventArgs e)
        {
                // 只有点在顶栏空白/Logo 区才拖动，按钮/搜索框不拦截
                if (e.OriginalSource is Button || e.OriginalSource is TextBox || e.OriginalSource is FontIcon || e.OriginalSource is TextBlock) return;
                try { ReleaseCapture(); SendMessage(_mainWindowHwnd, 0x00A1, 2, 0); } catch { }
        }

        private void OnRootPointerMovedForAutoHide(object sender, Microsoft.UI.Xaml.Input.PointerRoutedEventArgs e)
        {
                if (_immersiveActive) { _keyboardFocusPinned = false; ShowChrome(false); return; }
                var pt = e.GetCurrentPoint(Content as UIElement).Position;
                if (_autoHideTopBar && pt.Y <= 18 && TopNavBorder != null)
                {
                        _autoHideTopTimer?.Stop();
                        TopNavBorder.Visibility = Visibility.Visible;
                        ScheduleTopAutoHide();
                }
                if (_autoHideLeftBar && pt.X <= 18 && LeftChannelBorder != null && HomeWorkspaceGrid.Visibility == Visibility.Visible)
                {
                        _autoHideLeftTimer?.Stop();
                        LeftChannelBorder.Visibility = Visibility.Visible;
                        ScheduleLeftAutoHide();
                }
        }

        private void ScheduleTopAutoHide()
        {
                if (!_autoHideTopBar) return;
                _autoHideTopTimer?.Stop();
                _autoHideTopTimer?.Start();
        }

        private void ScheduleLeftAutoHide()
        {
                if (!_autoHideLeftBar) return;
                _autoHideLeftTimer?.Stop();
                _autoHideLeftTimer?.Start();
        }

        private void ApplyChromeAutoHideState()
        {
                if (AutoHideTopBarSwitch != null && AutoHideTopBarSwitch.IsOn != _autoHideTopBar)
                        AutoHideTopBarSwitch.IsOn = _autoHideTopBar;
                if (AutoHideLeftBarSwitch != null && AutoHideLeftBarSwitch.IsOn != _autoHideLeftBar)
                        AutoHideLeftBarSwitch.IsOn = _autoHideLeftBar;

                if (_immersiveActive) return; // v28: 沉浸播放期间顶栏/左栏由沉浸逻辑统一控制
                if (TopNavBorder != null)
                        TopNavBorder.Visibility = (_autoHideTopBar && SettingsOverlayPanel.Visibility != Visibility.Visible) ? Visibility.Collapsed : Visibility.Visible;
                if (LeftChannelBorder != null)
                        LeftChannelBorder.Visibility = _autoHideLeftBar ? Visibility.Collapsed : Visibility.Visible;
        }

        private void OnAutoHideChromeToggled(object sender, RoutedEventArgs e)
        {
                _autoHideTopBar = AutoHideTopBarSwitch?.IsOn == true;
                _autoHideLeftBar = AutoHideLeftBarSwitch?.IsOn == true;
                ApplyChromeAutoHideState();
        }

        // 玻璃强度只调 Acrylic 染色浓度（真背景采样），禁止改 Opacity 冒充玻璃。
        private void ApplyGlassOpacity(int percent)
        {
                int clamped = Math.Clamp(percent, 25, 100);
                _glassOpacityPercent = clamped;
                if (GlassOpacitySlider != null && Math.Abs(GlassOpacitySlider.Value - clamped) > 0.1)
                        GlassOpacitySlider.Value = clamped;
                if (GlassOpacityValueText != null)
                        GlassOpacityValueText.Text = $"{clamped}%";
                ApplyAppearanceMode();
        }

        private void OnGlassOpacitySliderChanged(object sender, Microsoft.UI.Xaml.Controls.Primitives.RangeBaseValueChangedEventArgs e)
        {
                ApplyGlassOpacity((int)Math.Round(e.NewValue));
                ScheduleAutoSave(rebuild: false); // v43
        }

        private void OnAppearanceModeChanged(object sender, SelectionChangedEventArgs e)
        {
                if (AppearanceModeCombo != null) _settings.AppearanceModeIndex = Math.Clamp(((Selector)AppearanceModeCombo).SelectedIndex, 0, 2);
                ApplyAppearanceMode();
                ScheduleAutoSave(rebuild: false); // v43
        }

        private bool IsSystemTransparencyReduced()
        {
                try { return !new global::Windows.UI.ViewManagement.UISettings().AdvancedEffectsEnabled; } catch { return false; }
        }


        // v33 Bulusky 签名极光渐变：青 #38E1FF -> 绿 #34E07A；dark=true 为浅底深青绿版
        private static LinearGradientBrush MakeAuroraBrush(bool dark = false)
        {
                var brush = new LinearGradientBrush { StartPoint = new global::Windows.Foundation.Point(0, 0), EndPoint = new global::Windows.Foundation.Point(1, 0) };
                brush.GradientStops.Add(new GradientStop { Color = dark ? global::Windows.UI.Color.FromArgb(255, 14, 122, 94) : global::Windows.UI.Color.FromArgb(255, 56, 225, 255), Offset = 0 });
                brush.GradientStops.Add(new GradientStop { Color = dark ? global::Windows.UI.Color.FromArgb(255, 14, 122, 62) : global::Windows.UI.Color.FromArgb(255, 52, 224, 122), Offset = 1 });
                return brush;
        }

        private static System.Collections.Generic.IEnumerable<T> FindDescendants<T>(DependencyObject? root) where T : DependencyObject
        {
                if (root == null) yield break;
                int n = 0;
                try { n = Microsoft.UI.Xaml.Media.VisualTreeHelper.GetChildrenCount(root); } catch { yield break; }
                for (int i = 0; i < n; i++)
                {
                        DependencyObject child;
                        try { child = Microsoft.UI.Xaml.Media.VisualTreeHelper.GetChild(root, i); } catch { continue; }
                        if (child is T hit) yield return hit;
                        foreach (var sub in FindDescendants<T>(child)) yield return sub;
                }
        }

        // v33 卡片悬停/焦点发挥：放大 1.04 + 海报 2px 白描边（容器事件，稳妥实现）
        private void WireCardHover(ListViewBase? list)
        {
                if (list == null) return;
                list.ContainerContentChanging += (_, args) =>
                {
                        try
                        {
                                var c = args.ItemContainer;
                                if (c == null || (c.Tag as string) == "cardHoverWired") return;
                                c.Tag = "cardHoverWired";
                                c.RenderTransformOrigin = new global::Windows.Foundation.Point(0.5, 0.5);
                                var scale = new Microsoft.UI.Xaml.Media.ScaleTransform { ScaleX = 1, ScaleY = 1 };
                                c.RenderTransform = scale;
                                void SetHover(bool on)
                                {
                                        scale.ScaleX = on ? 1.04 : 1.0;
                                        scale.ScaleY = on ? 1.04 : 1.0;
                                        var imgBorder = FindDescendants<Border>(c).FirstOrDefault(b => b.BorderThickness.Left == 2);
                                        if (imgBorder != null)
                                                imgBorder.BorderBrush = new SolidColorBrush(on
                                                        ? global::Windows.UI.Color.FromArgb(255, 255, 255, 255)
                                                        : global::Windows.UI.Color.FromArgb(0, 0, 0, 0));
                                }
                                c.PointerEntered += (_, _) => { SetHover(true); OnCatalogCardHoverEntered(c); };
                                c.PointerExited += (_, _) => { SetHover(false); OnHoverElementExited(); };
                                c.GotFocus += (_, _) => { SetHover(true); OnCatalogCardHoverEntered(c); };
                                c.LostFocus += (_, _) => { SetHover(false); OnHoverElementExited(); };
                        }
                        catch { }
                };
        }

        // v33 设置整行条悬停/焦点白描边（Tag=SettingsRow 的 Border 批量挂）
        private void WireSettingsRowHover()
        {
                try
                {
                        foreach (var row in FindDescendants<Border>(SettingsOverlayPanel).Where(b => (b.Tag as string) == "SettingsRow"))
                        {
                                if ((row.Name ?? "") == "rowHoverWired") continue;
                                void SetRow(bool on) => row.BorderBrush = new SolidColorBrush(on
                                        ? global::Windows.UI.Color.FromArgb(255, 255, 255, 255)
                                        : global::Windows.UI.Color.FromArgb(0, 0, 0, 0));
                                row.PointerEntered += (_, _) => SetRow(true);
                                row.PointerExited += (_, _) => SetRow(false);
                                row.GotFocus += (_, _) => SetRow(true);
                                row.LostFocus += (_, _) => SetRow(false);
                        }
                }
                catch { }
        }

        // v33 直播选中态：分类胶囊极光渐变底黑字；频道行左竖条极光+白字，未选中 muted
        private void RefreshLiveSelectionVisuals()
        {
                try
                {
                        if (ChannelCategoryListView != null)
                        {
                                foreach (var item in ChannelCategoryListView.Items)
                                {
                                        if (ChannelCategoryListView.ContainerFromItem(item) is not ListViewItem c) continue;
                                        bool sel = ReferenceEquals(item, ChannelCategoryListView.SelectedItem);
                                        var pill = FindDescendants<Border>(c).FirstOrDefault(b => b.CornerRadius.TopLeft == 16 && b.Child is StackPanel);
                                        if (pill != null)
                                                pill.Background = sel ? (Brush)MakeAuroraBrush()
                                                        : new SolidColorBrush(global::Windows.UI.Color.FromArgb(26, 255, 255, 255));
                                        foreach (var t in FindDescendants<TextBlock>(c))
                                                t.Foreground = new SolidColorBrush(sel
                                                        ? global::Windows.UI.Color.FromArgb(255, 10, 18, 14)
                                                        : global::Windows.UI.Color.FromArgb(255, 245, 248, 255));
                                }
                        }
                        if (ChannelListView != null)
                        {
                                foreach (var item in ChannelListView.Items)
                                {
                                        if (ChannelListView.ContainerFromItem(item) is not ListViewItem c) continue;
                                        bool sel = ReferenceEquals(item, ChannelListView.SelectedItem);
                                        var bar = FindDescendants<Border>(c).FirstOrDefault(b => b.Width == 3);
                                        if (bar != null) bar.Opacity = sel ? 1 : 0;
                                        // v53: selected row gets a translucent teal background (row border = Padding.Left 12)
                                        var rowBorder = FindDescendants<Border>(c).FirstOrDefault(b => b.Padding.Left >= 12 && b.CornerRadius.TopLeft == 10);
                                        if (rowBorder != null)
                                                rowBorder.Background = new SolidColorBrush(sel
                                                        ? global::Windows.UI.Color.FromArgb(38, 43, 217, 167)
                                                        : global::Windows.UI.Color.FromArgb(0, 0, 0, 0));
                                        // v53: logo initial is now the first TextBlock; pick the tagged channel name
                                        var name = FindDescendants<TextBlock>(c).FirstOrDefault(t => (t.Tag as string) == "ChannelName")
                                                ?? FindDescendants<TextBlock>(c).FirstOrDefault();
                                        if (name != null)
                                                name.Foreground = new SolidColorBrush(sel
                                                        ? global::Windows.UI.Color.FromArgb(255, 255, 255, 255)
                                                        : global::Windows.UI.Color.FromArgb(255, 168, 179, 192));
                                }
                        }
                }
                catch { }
        }

        // v72: shared bottom-dock refraction brush for code-built controls.
        private Brush RefractionGlassBrushResource()
        {
                try
                {
                        if (RootLayoutGrid?.Resources.TryGetValue("RefractionGlassBrush", out var brush) == true
                                && brush is Brush refraction)
                                return refraction;
                }
                catch { }
                return new SolidColorBrush(global::Windows.UI.Color.FromArgb(230, 18, 22, 27));
        }

        private void ApplyAppearanceMode()
        {
                int mode = Math.Clamp(_settings.AppearanceModeIndex, 0, 2);
                bool reduced = IsSystemTransparencyReduced();
                bool useGlass = mode == 0 ? !reduced : mode == 2 ? !reduced : false;
                double tint = Math.Clamp(_glassOpacityPercent, 25, 100) / 100.0;
                // v64: mutate the shared GlassDockBrush instance every glass surface
                // references, so slider + appearance mode really change the material.
                // (Previously panel/dock brushes were created and never assigned.)
                try
                {
                        if (RootLayoutGrid?.Resources.TryGetValue("GlassDockBrush", out var res) == true
                                && res is AcrylicBrush glass)
                        {
                                glass.TintColor = global::Windows.UI.Color.FromArgb(255, 26, 33, 41);
                                glass.TintOpacity = useGlass ? Math.Clamp(tint * 0.55, 0.15, 0.45) : 1.0;
                                glass.TintLuminosityOpacity = useGlass ? 0.92 : 1.0;
                                glass.FallbackColor = global::Windows.UI.Color.FromArgb(255, 18, 22, 27);
                        }
                        // v72: refraction material follows appearance mode + slider everywhere;
                        // Normal / reduce-transparency disables the effect (solid FallbackColor).
                        if (RootLayoutGrid?.Resources.TryGetValue("RefractionGlassBrush", out var refr) == true
                                && refr is WinUI.Composition.Hlsl.LiquidGlassBrush liquid)
                        {
                                liquid.IsEnabled = useGlass;
                                liquid.TintOpacity = useGlass ? Math.Clamp(tint * 0.14, 0.02, 0.14) : 0.0;
                                try { liquid.RasterizationScale = RootLayoutGrid.XamlRoot?.RasterizationScale ?? 1.0; } catch { }
                        }
                        // Live overlay is a separate XAML root, so it owns a separate
                        // brush instance (never share one across roots/scales).
                        if (_liveFocusGlassBrush != null)
                        {
                                _liveFocusGlassBrush.IsEnabled = useGlass;
                                _liveFocusGlassBrush.TintOpacity = useGlass ? Math.Clamp(0.04 + tint * 0.10, 0.06, 0.14) : 0.0;
                                try { _liveFocusGlassBrush.RasterizationScale = _liveFocusRoot?.XamlRoot?.RasterizationScale ?? RootLayoutGrid?.XamlRoot?.RasterizationScale ?? 1.0; } catch { }
                        }
                }
                catch { }
                if (TopNavBorder != null) { TopNavBorder.Opacity = 1.0; } // v76: floating glass top bar keeps refraction brush; hidden while playing via SetChromeVisible
                if (LeftChannelBorder != null) LeftChannelBorder.Opacity = 1.0; // v72: left panel uses the same refraction brush as the bottom dock
                if (SettingsOverlayPanel != null) SettingsOverlayPanel.Opacity = 1.0;
                if (LiquidBackdropLayer != null) { LiquidBackdropLayer.IsHitTestVisible = false; LiquidBackdropLayer.Opacity = useGlass ? 1.0 : 0.0; } // v79: Normal mode is fully plain - no glow layer, no borders
                // 深浅 logo：深色玻璃/正常深面板用亮版；系统浅色且正常模式用深版
                bool lightTheme = false;
                try { lightTheme = Application.Current.RequestedTheme == ApplicationTheme.Light; } catch { }
                bool darkLogo = lightTheme && !useGlass;
                // v76: extracted 3D lockup (icon + letters, transparent) in the
                // floating top bar; dark/light variant follows appearance.
                if (TopLogoImage != null)
                {
                        string logoFile = darkLogo ? "bulusky-logo-3d-light.png" : "bulusky-logo-3d-dark.png";
                        TopLogoImage.Source = new BitmapImage(new Uri("ms-appx:///Assets/Logo/" + logoFile));
                }
                if (GlassOpacitySlider != null) GlassOpacitySlider.IsEnabled = useGlass;
        }

        // v35: window caption buttons inside glass capsule; hover fill,
        // close button hover is Windows-red with white vector X.
        private void OnWinCaptionButtonPointerEntered(object sender, Microsoft.UI.Xaml.Input.PointerRoutedEventArgs e)
        {
                if (sender is not Button btn) return;
                bool isClose = btn == WinCloseBtn;
                btn.Background = new SolidColorBrush(isClose
                        ? global::Windows.UI.Color.FromArgb(255, 232, 17, 35)
                        : global::Windows.UI.Color.FromArgb(51, 255, 255, 255));
        }
        private void OnWinCaptionButtonPointerExited(object sender, Microsoft.UI.Xaml.Input.PointerRoutedEventArgs e)
        {
                if (sender is not Button btn) return;
                btn.Background = new SolidColorBrush(global::Windows.UI.Color.FromArgb(0, 0, 0, 0));
        }
        private void OnWinMinimizeClicked(object sender, RoutedEventArgs e)
        {
                try
                {
                        var hwnd = WinRT.Interop.WindowNative.GetWindowHandle(this);
                        var winId = Microsoft.UI.Win32Interop.GetWindowIdFromWindow(hwnd);
                        var appWin = Microsoft.UI.Windowing.AppWindow.GetFromWindowId(winId);
                        if (appWin?.Presenter is Microsoft.UI.Windowing.OverlappedPresenter op)
                                op.Minimize();
                }
                catch { }
        }

        private void OnWinMaximizeClicked(object sender, RoutedEventArgs e)
        {
                try
                {
                        var hwnd = WinRT.Interop.WindowNative.GetWindowHandle(this);
                        var winId = Microsoft.UI.Win32Interop.GetWindowIdFromWindow(hwnd);
                        var appWin = Microsoft.UI.Windowing.AppWindow.GetFromWindowId(winId);
                        if (appWin?.Presenter is Microsoft.UI.Windowing.OverlappedPresenter op)
                        {
                                if (op.State == Microsoft.UI.Windowing.OverlappedPresenterState.Maximized)
                                        op.Restore();
                                else
                                        op.Maximize();
                        }
                }
                catch { }
        }

        private void OnWinCloseClicked(object sender, RoutedEventArgs e)
        {
                Close();
        }

        // v42: 扩展面板显隐统一入口——打开时视频区右侧让位，面板不压进度条/时间
        private void SetTrackSelectorVisible(bool visible)
        {
                if (TrackSelectorPopup != null)
                        TrackSelectorPopup.Visibility = visible ? Visibility.Visible : Visibility.Collapsed;
                UpdateVideoHostMargins();
        }

        private void OnQualityButtonClicked(object sender, RoutedEventArgs e)
        {
                _activeTrackMode = "quality";
                TrackSelectorTitle.Text = "选择画质策略";
                LoadExternalSubtitleBtn.Visibility = Visibility.Collapsed;
                if (TranslateSubtitleBtn != null) TranslateSubtitleBtn.Visibility = Visibility.Collapsed;
                TrackSelectorListView.ItemsSource = _currentChannel == null ? new List<string> { "无线路" } : _currentChannel.Routes.Select((r, i) => $"线路 {i + 1} · {r.Quality}").ToList();
                SetTrackSelectorVisible(TrackSelectorPopup.Visibility != Visibility.Visible);
        }

        private void OnAudioTrackButtonClicked(object sender, RoutedEventArgs e)
        {
                _activeTrackMode = "audio";
                TrackSelectorTitle.Text = "切换音轨";
                LoadExternalSubtitleBtn.Visibility = Visibility.Collapsed;
                if (TranslateSubtitleBtn != null) TranslateSubtitleBtn.Visibility = Visibility.Collapsed;
                var list = new List<string> { "自动 / 默认音轨" };
                try
                {
                        var tracks = _vlcPlayer?.AudioTrackDescription;
                        if (tracks != null)
                        {
                                foreach (var t in tracks)
                                {
                                        if (t.Id > 0) list.Add($"[{t.Id}] {CleanTrackLabel(t.Name, t.Id)}");
                                }
                        }
                }
                catch { }
                TrackSelectorListView.ItemsSource = list;
                SetTrackSelectorVisible(true);
        }

        private void OnSubtitleTrackButtonClicked(object sender, RoutedEventArgs e)
        {
                _activeTrackMode = "subtitle";
                TrackSelectorTitle.Text = "切换字幕";
                LoadExternalSubtitleBtn.Visibility = Visibility.Visible;
                if (TranslateSubtitleBtn != null) TranslateSubtitleBtn.Visibility = Visibility.Visible;
                var list = new List<string> { "关闭字幕 (-1)" };
                try
                {
                        var tracks = _vlcPlayer?.SpuDescription;
                        if (tracks != null)
                        {
                                foreach (var t in tracks)
                                {
                                        if (t.Id > 0) list.Add($"[{t.Id}] {CleanTrackLabel(t.Name, t.Id)}");
                                }
                        }
                }
                catch { }
                TrackSelectorListView.ItemsSource = list;
                SetTrackSelectorVisible(true);
        }

        private void OnTrackSelectorItemClicked(object sender, ItemClickEventArgs e)
        {
                var chosen = e.ClickedItem?.ToString() ?? "";
                if (_activeTrackMode == "settings")
                {
                        if (chosen.Contains("重置")) { _currentSpeedRate = 1.0; _settings.PlaybackRate = 1.0; _vlcPlayer?.SetRate(1.0f); if (CapSpeedText != null) CapSpeedText.Text = "倍速"; _currentAspectMode = "自适应"; _settings.AspectMode = "自适应"; ApplyAspectMode(); ScheduleAutoSave(rebuild: false); ShowCinemaToast("已重置为自适应画面与 1.0 倍速"); }
                        else if (chosen.Contains("关闭字幕")) { _vlcPlayer?.SetSpu(-1); if (CapSubtitleText != null) CapSubtitleText.Text = "字幕: 关"; }
                        else if (chosen.Contains("完整设置")) { OpenSettingsToCategory(0); }
                }
                else if (_activeTrackMode == "quality")
                {
                        var m = System.Text.RegularExpressions.Regex.Match(chosen, @"线路\s*(\d+)");
                        if (m.Success && int.TryParse(m.Groups[1].Value, out int routeNo) && _currentChannel != null)
                        {
                                _selectedQualityMode = chosen;
                                CapQualityText.Text = chosen;
                                PlayChannel(_currentChannel, routeNo - 1, resetTriedRoutes: true);
                        }
                }
                else if (_activeTrackMode == "audio")
                {
                        var m = System.Text.RegularExpressions.Regex.Match(chosen, @"^\[(\d+)\]");
                        if (m.Success && int.TryParse(m.Groups[1].Value, out int trackId) && _vlcPlayer != null)
                        {
                                _vlcPlayer.SetAudioTrack(trackId);
                                CapAudioText.Text = $"音轨: {CleanTrackLabel(chosen, trackId)}";
                        }
                }
                else if (_activeTrackMode == "subtitle")
                {
                        CapSubtitleText.Text = chosen.StartsWith("关闭") ? "字幕: 关" : $"字幕: {chosen}";
                        if (_vlcPlayer != null)
                        {
                                if (chosen.StartsWith("关闭"))
                                        _vlcPlayer.SetSpu(-1);
                                else
                                {
                                        var m = System.Text.RegularExpressions.Regex.Match(chosen, @"^\[(\d+)\]");
                                        if (m.Success && int.TryParse(m.Groups[1].Value, out int spuId))
                                                _vlcPlayer.SetSpu(spuId);
                                }
                        }
                }
                SetTrackSelectorVisible(false);
        }

        private async void OnLoadExternalSubtitleClicked(object sender, RoutedEventArgs e)
        {
                try
                {
                        var picker = new global::Windows.Storage.Pickers.FileOpenPicker();
                        var hwnd = WinRT.Interop.WindowNative.GetWindowHandle(this);
                        WinRT.Interop.InitializeWithWindow.Initialize(picker, hwnd);
                        picker.FileTypeFilter.Add(".srt");
                        picker.FileTypeFilter.Add(".ass");
                        picker.FileTypeFilter.Add(".ssa");
                        picker.FileTypeFilter.Add(".vtt");
                        var file = await picker.PickSingleFileAsync();
                        if (file != null && _vlcPlayer != null)
                        {
                                _externalSubtitlePath = file.Path;
                                _vlcPlayer.AddSlave(LibVLCSharp.Shared.MediaSlaveType.Subtitle, new Uri(file.Path).AbsoluteUri, true);
                                CapSubtitleText.Text = $"字幕: {file.Name}";
                                SetTrackSelectorVisible(false);
                        }
                }
                catch { }
        }

        private void OnCloseTrackSelectorClicked(object sender, RoutedEventArgs e)
        {
                SetTrackSelectorVisible(false);
        }

        private string _activeCapsuleCategory = "";
        private string _currentQualityLabel = "原画";
        private string _currentSubtitleLabel = "关闭字幕";
        private string _currentAudioLabel = "默认音轨";
        private string _currentAspectMode = "自适应";
        private bool _clearingSearchForPlayback;

        // v42: 进入播放清搜索残留词，回 placeholder；TextChanged 不刷新列表防打断播放
        private void ClearSearchBoxForPlayback()
        {
                try
                {
                        if (ChannelSearchBox != null && !string.IsNullOrEmpty(ChannelSearchBox.Text))
                        {
                                _clearingSearchForPlayback = true;
                                ChannelSearchBox.Text = "";
                                _clearingSearchForPlayback = false;
                                RefreshChannelList("");
                        }
                }
                catch { _clearingSearchForPlayback = false; }
        }

        private void ShowCinemaToast(string msg)
        {
            msg = SanitizeUiText(msg);
            if (_liveFocusActive) ShowLiveFocusStatus(msg); // v56
                if (CinemaStatusToast != null) CinemaStatusToast.Text = msg;
                _cinemaToastTimer ??= new DispatcherTimer { Interval = TimeSpan.FromSeconds(3) };
                _cinemaToastTimer.Tick -= OnCinemaToastTimerTick;
                _cinemaToastTimer.Tick += OnCinemaToastTimerTick;
                _cinemaToastTimer.Stop();
                _cinemaToastTimer.Start();
        }
        private void OnCinemaToastTimerTick(object? sender, object e)
        {
                _cinemaToastTimer?.Stop();
                if (CinemaStatusToast != null) CinemaStatusToast.Text = "";
        }

        private void RenderCapsuleOptions(string category, IEnumerable<string> options, string selectedValue, Action<string> onSelect)
        {
                if (CinemaCapsuleOptionsBar == null || CinemaCapsuleItemsPanel == null) return;
                if (_activeCapsuleCategory == category && CinemaCapsuleOptionsBar.Visibility == Visibility.Visible)
                {
                        CinemaCapsuleOptionsBar.Visibility = Visibility.Collapsed;
                        _activeCapsuleCategory = "";
                        UpdateVideoHostMargins();
                        return;
                }
                _activeCapsuleCategory = category;
                CinemaCapsuleItemsPanel.Children.Clear();
                foreach (var opt in options)
                {
                        bool isSel = string.Equals(opt, selectedValue, StringComparison.OrdinalIgnoreCase);
                        var btn = new Button
                        {
                                Padding = new Thickness(16, 8, 16, 8),
                                CornerRadius = new CornerRadius(14),
                                Background = new Microsoft.UI.Xaml.Media.SolidColorBrush(
                                        isSel ? global::Windows.UI.Color.FromArgb(51, 43, 217, 167) : global::Windows.UI.Color.FromArgb(26, 255, 255, 255)),
                                BorderBrush = new Microsoft.UI.Xaml.Media.SolidColorBrush(
                                        isSel ? global::Windows.UI.Color.FromArgb(255, 43, 217, 167) : global::Windows.UI.Color.FromArgb(38, 255, 255, 255)),
                                BorderThickness = new Thickness(1)
                        };
                        var row = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 6 };
                        row.Children.Add(new FontIcon
                        {
                                Glyph = "\uE73E",
                                FontSize = 12,
                                Width = 14,
                                VerticalAlignment = VerticalAlignment.Center,
                                Opacity = isSel ? 1 : 0,
                                Foreground = new Microsoft.UI.Xaml.Media.SolidColorBrush(global::Windows.UI.Color.FromArgb(255, 43, 217, 167))
                        });
                        row.Children.Add(new TextBlock
                        {
                                Text = opt,
                                FontSize = 13,
                                FontWeight = isSel ? Microsoft.UI.Text.FontWeights.SemiBold : Microsoft.UI.Text.FontWeights.Normal,
                                Foreground = new Microsoft.UI.Xaml.Media.SolidColorBrush(
                                        global::Windows.UI.Color.FromArgb(255, 241, 245, 249))
                        });
                        btn.Content = row;
                        var captured = opt;
                        btn.Click += (_, _) =>
                        {
                                onSelect(captured);
                                CinemaCapsuleOptionsBar.Visibility = Visibility.Collapsed;
                                _activeCapsuleCategory = "";
                                UpdateVideoHostMargins();
                        };
                        CinemaCapsuleItemsPanel.Children.Add(btn);
                }
                CinemaCapsuleOptionsBar.Visibility = Visibility.Visible;
                UpdateVideoHostMargins();
        }

        private void OnCapMuteClicked(object sender, RoutedEventArgs e)
        {
                if (_vlcPlayer == null) return;
                bool mute = !_vlcPlayer.Mute;
                _vlcPlayer.Mute = mute;
                if (CapMuteText != null) CapMuteText.Text = mute ? "取消静音" : "静音";
                if (CapMuteIcon != null) CapMuteIcon.Glyph = mute ? "\uE74F" : "\uE767";
        }
        private void OnCapFullscreenClicked(object sender, RoutedEventArgs e)
        {
                SetFullscreen(!_isFullscreen);
        }
        private void OnCapQualityClicked(object sender, RoutedEventArgs e)
        {
                // 画质=真实线路切换：列出当前频道全部线路，选中即 PlayChannel 切线；无多线路明说。
                if (_currentChannel == null || _currentChannel.Routes.Count == 0)
                {
                        ShowCinemaToast("当前无频道线路可切换");
                        return;
                }
                var options = _currentChannel.Routes.Select((r, i) => string.IsNullOrWhiteSpace(r.Quality) ? $"线路 {i + 1}" : $"线路 {i + 1} · {r.Quality}").ToList();
                string selected = options[Math.Clamp(_currentRouteIndex, 0, options.Count - 1)];
                RenderCapsuleOptions("quality", options, selected, chosen =>
                {
                        int idx = options.IndexOf(chosen);
                        if (idx >= 0 && _currentChannel != null)
                        {
                                _currentQualityLabel = chosen;
                                if (CapQualityText != null) CapQualityText.Text = chosen;
                                PlayChannel(_currentChannel, idx, resetTriedRoutes: true);
                                ShowCinemaToast($"已切换{chosen}（共 {options.Count} 条）");
                        }
                });
        }

        // v42: 轨道名清洗——"[4771] Track 4 - [Chinese]" -> "中文"，
        // 去 id/Track N 噪声，语言转中文，保留简繁/双语等可区分信息。
        private static string CleanTrackLabel(string? raw, int fallbackIndex)
        {
                string name = (raw ?? "").Trim();
                name = System.Text.RegularExpressions.Regex.Replace(name, @"^\[\d+\]\s*", "");
                name = System.Text.RegularExpressions.Regex.Replace(name, @"(?i)^track\s*\d+\s*[-–—:]?\s*", "");
                name = name.Trim().Trim('[', ']').Trim();
                var langMap = new (string Key, string Zh)[]
                {
                        ("chinese simplified", "中文·简体"), ("simplified chinese", "中文·简体"),
                        ("chinese traditional", "中文·繁体"), ("traditional chinese", "中文·繁体"),
                        ("chinese", "中文"), ("mandarin", "国语"), ("cantonese", "粤语"),
                        ("english", "英文"), ("spanish", "西班牙语"), ("japanese", "日文"),
                        ("korean", "韩文"), ("french", "法语"), ("german", "德语"),
                        ("russian", "俄语"), ("portuguese", "葡萄牙语"), ("italian", "意大利语"),
                        ("arabic", "阿拉伯语"), ("hindi", "印地语"), ("thai", "泰语"),
                        ("vietnamese", "越南语"), ("indonesian", "印尼语"),
                };
                string lower = name.ToLowerInvariant();
                foreach (var (key, zh) in langMap)
                {
                        if (lower == key) return zh;
                        if (lower.StartsWith(key))
                        {
                                string rest = name.Substring(key.Length).Trim(' ', '-', '[', ']', '(', ')');
                                rest = rest.Replace("Simplified", "简体").Replace("Traditional", "繁体");
                                return string.IsNullOrWhiteSpace(rest) ? zh : zh + "·" + rest;
                        }
                }
                name = name.Replace("Simplified", "简体").Replace("Traditional", "繁体");
                return string.IsNullOrWhiteSpace(name) ? $"轨道 {fallbackIndex}" : name;
        }

        private static List<string> DedupeTrackLabels(List<string> labels)
        {
                var seen = new Dictionary<string, int>();
                for (int i = 0; i < labels.Count; i++)
                {
                        if (seen.TryGetValue(labels[i], out int n))
                        {
                                seen[labels[i]] = n + 1;
                                labels[i] = labels[i] + " ·" + (n + 1);
                        }
                        else seen[labels[i]] = 1;
                }
                return labels;
        }

        private void OnCapSubtitleClicked(object sender, RoutedEventArgs e)
        {
                var list = new List<string> { "关闭字幕" }; // 只列真实字幕轨
                var ids = new List<int> { -1 };
                try
                {
                        var tracks = _vlcPlayer?.SpuDescription;
                        if (tracks != null)
                        {
                                foreach (var t in tracks)
                                {
                                        if (t.Id > 0 && !string.IsNullOrWhiteSpace(t.Name))
                                        {
                                                ids.Add(t.Id);
                                                list.Add(CleanTrackLabel(t.Name, ids.Count - 1));
                                        }
                                }
                        }
                }
                catch { }
                DedupeTrackLabels(list);
                RenderCapsuleOptions("subtitle", list, _currentSubtitleLabel, chosen =>
                {
                        _currentSubtitleLabel = chosen;
                        if (CapSubtitleText != null) CapSubtitleText.Text = chosen == "关闭字幕" ? "字幕" : chosen;
                        try
                        {
                                int idx = list.IndexOf(chosen);
                                if (idx >= 0 && idx < ids.Count) _vlcPlayer?.SetSpu(ids[idx]);
                        }
                        catch { }
                        ShowCinemaToast(chosen == "关闭字幕" ? "已关闭字幕" : $"字幕: {chosen}");
                });
        }

        private void OnCapAudioClicked(object sender, RoutedEventArgs e)
        {
                var list = new List<string> { "默认音轨" };
                var ids = new List<int> { -1 };
                try
                {
                        var tracks = _vlcPlayer?.AudioTrackDescription;
                        if (tracks != null)
                        {
                                foreach (var t in tracks)
                                {
                                        if (t.Id > 0 && !string.IsNullOrWhiteSpace(t.Name))
                                        {
                                                ids.Add(t.Id);
                                                list.Add(CleanTrackLabel(t.Name, ids.Count - 1));
                                        }
                                }
                        }
                }
                catch { }
                DedupeTrackLabels(list);
                RenderCapsuleOptions("audio", list, _currentAudioLabel, chosen =>
                {
                        _currentAudioLabel = chosen;
                        if (CapAudioText != null) CapAudioText.Text = chosen == "默认音轨" ? "音轨" : chosen;
                        try
                        {
                                int idx = list.IndexOf(chosen);
                                if (idx > 0 && idx < ids.Count) _vlcPlayer?.SetAudioTrack(ids[idx]);
                        }
                        catch { }
                        ShowCinemaToast($"音轨: {chosen}");
                });
        }

        private void OnCapSpeedClicked(object sender, RoutedEventArgs e)
        {
                var rates = new[] { "0.5", "0.75", "1.0", "1.25", "1.5", "2.0", "3.0" };
                RenderCapsuleOptions("speed", rates, _currentSpeedRate.ToString("0.##"), chosen =>
                {
                        if (double.TryParse(chosen, System.Globalization.NumberStyles.Any, System.Globalization.CultureInfo.InvariantCulture, out double r))
                        {
                                _currentSpeedRate = r;
                                _settings.PlaybackRate = r;
                                if (CapSpeedText != null) CapSpeedText.Text = r == 1.0 ? "倍速" : $"{r:0.##}x";
                                try { _vlcPlayer?.SetRate((float)r); } catch { }
                                ScheduleAutoSave(rebuild: false);
                                ShowCinemaToast($"倍速: {r:0.##}x");
                        }
                });
        }

        private void OnCapAspectClicked(object sender, RoutedEventArgs e)
        {
                RenderCapsuleOptions("aspect", new[] { "自适应", "16:9", "4:3", "填充", "拉伸" }, _currentAspectMode, chosen =>
                {
                        _currentAspectMode = chosen;
                        _settings.AspectMode = chosen;
                        if (CapAspectText != null) CapAspectText.Text = chosen == "自适应" ? "画面模式" : chosen;
                        ScheduleAutoSave(rebuild: false);
                        ApplyAspectMode();
                        SyncVideoBounds();
                        ShowCinemaToast($"画面模式: {chosen}");
                });
        }

        private void OnCapSettingsClicked(object sender, RoutedEventArgs e)
        {
                if (TrackSelectorPopup == null || TrackSelectorListView == null || LoadExternalSubtitleBtn == null) return;
                _activeTrackMode = "settings";
                TrackSelectorTitle.Text = "播放扩展设置";
                LoadExternalSubtitleBtn.Visibility = Visibility.Visible;
                if (TranslateSubtitleBtn != null) TranslateSubtitleBtn.Visibility = Visibility.Visible;
                TrackSelectorListView.ItemsSource = new[] { "重置为原画 + 1.0x", "关闭字幕", "打开完整设置面板" };
                SetTrackSelectorVisible(TrackSelectorPopup.Visibility != Visibility.Visible);
        }

        private void OnRegenerateLanPairClicked(object sender, RoutedEventArgs e) => EnsureLanQr(forceToast: true);

        // v41: LAN pairing QR auto-generates on entering the page; address must
        // be the real LAN IP (phones cannot reach 127.0.0.1). Failure is stated,
        // never a blank white frame. QR content/protocol unchanged.
        private async void EnsureLanQr(bool forceToast = false)
        {
                try
                {
                        string ip = GetLocalLanIp();
                        if (string.IsNullOrWhiteSpace(ip) || ip == "127.0.0.1")
                        {
                                if (LanQrCodeImage != null) LanQrCodeImage.Source = null;
                                if (LanPairAddressText != null) LanPairAddressText.Text = "未检测到局域网地址";
                                if (LanQrStatusText != null) LanQrStatusText.Text = "请连接 Wi-Fi 或网线后点「重新配对」；手机与本机需在同一局域网。";
                                return;
                        }
                        string url = $"http://{ip}:9979/";
                        if (LanPairAddressText != null) LanPairAddressText.Text = url;
                        bool ok = await RefreshLanQrVisualAsync(url);
                        if (LanQrStatusText != null)
                                LanQrStatusText.Text = ok ? "用手机扫码打开上面的局域网地址。" : "二维码生成失败，请点「重新配对」重试。";
                        if (ok && forceToast) ShowCinemaToast("已刷新局域网配对二维码");
                }
                catch (Exception ex)
                {
                        if (LanQrCodeImage != null) LanQrCodeImage.Source = null;
                        if (LanQrStatusText != null) LanQrStatusText.Text = "二维码生成失败：" + SanitizeUiText(ex.Message);
                }
        }


        // v31 Hero 轮播（Panda 版式）：featured 上限 5、优先有海报者、6 秒自动推进、
        // 手动 ‹ › 循环切换；数据只用挂载真实资源，无真实评分不显示评分徽章，
        // Genre/Region 为「未分类」或空不显示，Hero 不显示文件夹路径。
        private void SyncLibraryHeroBanner(IEnumerable<BuluskyTV.Windows.Services.MediaCatalogItem> items)
        {
                var all = (items ?? Enumerable.Empty<BuluskyTV.Windows.Services.MediaCatalogItem>())
                        .Where(i => i != null).ToList();
                // 去重（同一对象/同标题+播放地址只留一张），有海报者优先，上限 5
                var seen = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
                var deduped = new List<BuluskyTV.Windows.Services.MediaCatalogItem>();
                foreach (var item in all)
                {
                        string key = CatalogAddressKey(item);
                        if (key.Length == 0) key = "title:" + (item.Title ?? "");
                        if (seen.Add((item.SourceMountKey ?? "") + "|" + key)) deduped.Add(item);
                }
                var featured = deduped
                        .OrderByDescending(i => !string.IsNullOrWhiteSpace(i.PosterLocalPath) || !string.IsNullOrWhiteSpace(i.PosterUrl))
                        .Take(5).ToList();
                // 扫描增量反复调用时保持当前项索引，避免闪烁/打回第一张
                int keepIndex = _featuredCatalogItem == null ? -1 : featured.IndexOf(_featuredCatalogItem);
                _heroFeaturedItems = featured;
                _heroFeaturedIndex = keepIndex >= 0 ? keepIndex
                        : Math.Clamp(_heroFeaturedIndex, 0, Math.Max(0, featured.Count - 1));
                if (featured.Count == 0) _heroFeaturedIndex = 0;
                RenderHeroItem();
                UpdateHeroCarouselTimer();
        }

        private void RenderHeroItem()
        {
                if (LibraryHeroTitle == null || LibraryHeroMeta == null || LibraryHeroFolder == null) return;
                var first = _heroFeaturedItems.Count == 0 ? null
                        : _heroFeaturedItems[Math.Clamp(_heroFeaturedIndex, 0, _heroFeaturedItems.Count - 1)];
                _featuredCatalogItem = first;
                if (LibraryHeroPager != null)
                        LibraryHeroPager.Visibility = _heroFeaturedItems.Count > 1 ? Visibility.Visible : Visibility.Collapsed;
                if (LibraryHeroPageText != null && _heroFeaturedItems.Count > 0)
                        LibraryHeroPageText.Text = $"{_heroFeaturedIndex + 1} / {_heroFeaturedItems.Count}";
                // v33 分页细进度段：当前段极光渐变，其余半透明；段数=轮播总数
                var heroSegs = new[] { LibraryHeroSeg0, LibraryHeroSeg1, LibraryHeroSeg2, LibraryHeroSeg3, LibraryHeroSeg4 };
                for (int i = 0; i < heroSegs.Length; i++)
                {
                        if (heroSegs[i] == null) continue;
                        heroSegs[i].Visibility = i < _heroFeaturedItems.Count ? Visibility.Visible : Visibility.Collapsed;
                        heroSegs[i].Background = i == _heroFeaturedIndex ? (Brush)MakeAuroraBrush()
                                : new SolidColorBrush(global::Windows.UI.Color.FromArgb(77, 255, 255, 255));
                }
                if (first == null)
                {
                        RenderHomeDetail(null); // v74: detail follows hero
                        // v25: 空状态分四种明示，不再一律「暂无资源请挂载」
                        LibraryHeroTitle.Text = "影视库";
                        if (LibraryHeroBadge != null) LibraryHeroBadge.Text = "精选推荐";
                        if (LibraryHeroRatingBadge != null) LibraryHeroRatingBadge.Visibility = Visibility.Collapsed;
                        LibraryHeroFolder.Visibility = Visibility.Visible;
                        bool hasMount = _mountCreds.Count > 0 || _mountedSources.Count > 0;
                        if (_libraryScanning)
                        {
                                LibraryHeroMeta.Text = $"正在扫描影视库：已扫 {_scanDirsDone} 个目录，找到 {_scanVideosFound} 个视频，影片会逐步出现在这里";
                                LibraryHeroFolder.Text = "大库需要一些时间；也可点右上角「目录模式」直接进文件夹播放";
                                if (LibraryHeroMountBtn != null) LibraryHeroMountBtn.Content = "取消扫描";
                        }
                        else if (!hasMount)
                        {
                                LibraryHeroMeta.Text = "暂无资源，请到设置挂载网盘或本地目录";
                                LibraryHeroFolder.Text = "";
                                if (LibraryHeroMountBtn != null) LibraryHeroMountBtn.Content = "去挂载影视库";
                        }
                        else if (!string.IsNullOrEmpty(_libraryScanSummary) && _libraryScanSummary.Contains("失败"))
                        {
                                LibraryHeroMeta.Text = _libraryScanSummary;
                                LibraryHeroFolder.Text = "已挂载但扫描没成功；检查网络/账号后重试，或点右上角「目录模式」直接进文件夹";
                                if (LibraryHeroMountBtn != null) LibraryHeroMountBtn.Content = "重试扫描";
                        }
                        else
                        {
                                LibraryHeroMeta.Text = "已挂载，但未扫描到视频：请确认挂载目录里有 mp4/mkv 等视频文件";
                                LibraryHeroFolder.Text = "可点右上角「目录模式」查看目录结构，或重新扫描";
                                if (LibraryHeroMountBtn != null) LibraryHeroMountBtn.Content = "重新扫描";
                        }
                        if (LibraryHeroPosterImg != null) LibraryHeroPosterImg.Source = null;
                        if (LibraryHeroPosterCard != null) LibraryHeroPosterCard.Visibility = Visibility.Collapsed;
                        if (LibraryHeroPlayBtn != null) LibraryHeroPlayBtn.Visibility = Visibility.Collapsed;
                        if (LibraryHeroDetailBtn != null) LibraryHeroDetailBtn.Visibility = Visibility.Collapsed;
                        if (LibraryHeroMountBtn != null) LibraryHeroMountBtn.Visibility = Visibility.Visible;
                        return;
                }
                if (LibraryHeroPlayBtn != null) LibraryHeroPlayBtn.Visibility = Visibility.Visible;
                if (LibraryHeroDetailBtn != null) LibraryHeroDetailBtn.Visibility = Visibility.Visible;
                if (LibraryHeroMountBtn != null) LibraryHeroMountBtn.Visibility = Visibility.Collapsed;
                if (LibraryHeroBadge != null)
                        LibraryHeroBadge.Text = first.Category switch
                        {
                                "电视剧" => "剧集精选",
                                "电影" => "电影精选",
                                "动漫" => "动漫精选",
                                "综艺" => "综艺精选",
                                "纪录片" => "纪录精选",
                                _ => "精选推荐"
                        };
                LibraryHeroTitle.Text = first.DisplayTitle;
                if (LibraryHeroPosterCard != null) LibraryHeroPosterCard.Visibility = Visibility.Collapsed; // v80 whole-screen: no boxed poster card
                if (LibraryHeroPosterCardTitle != null) LibraryHeroPosterCardTitle.Text = first.DisplayTitle;
                // 金色评分徽章：仅真实评分非空时显示；meta 只拼真实非空字段
                bool hasRating = !string.IsNullOrWhiteSpace(first.Rating);
                if (LibraryHeroRatingBadge != null)
                        LibraryHeroRatingBadge.Visibility = hasRating ? Visibility.Visible : Visibility.Collapsed;
                if (LibraryHeroRatingText != null) LibraryHeroRatingText.Text = hasRating ? first.Rating.Trim() : "";
                var metaParts = new List<string>();
                if (!string.IsNullOrWhiteSpace(first.Year)) metaParts.Add(first.Year.Trim());
                if (!string.IsNullOrWhiteSpace(first.Region) && first.Region.Trim() != "未分类") metaParts.Add(first.Region.Trim());
                if (!string.IsNullOrWhiteSpace(first.Genre) && first.Genre.Trim() != "未分类") metaParts.Add(first.Genre.Trim());
                LibraryHeroMeta.Text = metaParts.Count > 0 ? string.Join(" · ", metaParts) : (first.Category ?? "");
                // v31: Hero 不再显示文件夹路径（空状态引导文案才显示该行）
                LibraryHeroFolder.Text = "";
                LibraryHeroFolder.Visibility = Visibility.Collapsed;
                try
                {
                        var imgSrc = !string.IsNullOrWhiteSpace(first.BackdropLocalPath) && System.IO.File.Exists(first.BackdropLocalPath)
                                ? first.BackdropLocalPath
                                : first.PosterDisplayPath; // v60: fanart first, local only
                        if (LibraryHeroPosterImg != null)
                        {
                                LibraryHeroPosterImg.Source = string.IsNullOrWhiteSpace(imgSrc)
                                        ? null
                                        : new Microsoft.UI.Xaml.Media.Imaging.BitmapImage(new Uri(imgSrc));
                                if (LibraryHeroPosterCardImg != null)
                                        LibraryHeroPosterCardImg.Source = string.IsNullOrWhiteSpace(imgSrc)
                                                ? null
                                                : new Microsoft.UI.Xaml.Media.Imaging.BitmapImage(new Uri(imgSrc));
                                // v33 Hero 发挥：切换交叉淡入 450ms + 6 秒缓慢缩放 1.0->1.04（与轮播同步）
                                string heroKey = (first.Title ?? "") + "|" + (imgSrc ?? "");
                                if (!string.IsNullOrWhiteSpace(imgSrc) && heroKey != _lastHeroAnimatedKey)
                                {
                                        _lastHeroAnimatedKey = heroKey;
                                        try
                                        {
                                                var sb = new Storyboard();
                                                var fade = new DoubleAnimation { From = 0.2, To = 0.55, Duration = new Duration(TimeSpan.FromMilliseconds(450)) }; // v20 backdrop stays dimmed
                                                Storyboard.SetTarget(fade, LibraryHeroPosterImg);
                                                Storyboard.SetTargetProperty(fade, "Opacity");
                                                sb.Children.Add(fade);
                                                if (LibraryHeroPosterScale != null)
                                                {
                                                        var sx = new DoubleAnimation { From = 1.0, To = 1.04, Duration = new Duration(TimeSpan.FromSeconds(6)) };
                                                        Storyboard.SetTarget(sx, LibraryHeroPosterScale);
                                                        Storyboard.SetTargetProperty(sx, "ScaleX");
                                                        sb.Children.Add(sx);
                                                        var sy = new DoubleAnimation { From = 1.0, To = 1.04, Duration = new Duration(TimeSpan.FromSeconds(6)) };
                                                        Storyboard.SetTarget(sy, LibraryHeroPosterScale);
                                                        Storyboard.SetTargetProperty(sy, "ScaleY");
                                                        sb.Children.Add(sy);
                                                }
                                                sb.Begin();
                                        }
                                        catch { LibraryHeroPosterImg.Opacity = 0.55; }
                                }
                        }
                }
                catch
                {
                        if (LibraryHeroPosterImg != null) LibraryHeroPosterImg.Source = null;
                        if (LibraryHeroPosterCardImg != null) LibraryHeroPosterCardImg.Source = null;
                }
                RenderHomeDetail(first); // v74: carousel/manual step must move the detail block too (was left on previous film)
        }

        private void UpdateHeroCarouselTimer()
        {
                if (_heroFeaturedItems.Count <= 1)
                {
                        _heroCarouselTimer?.Stop();
                        return;
                }
                if (_heroCarouselTimer == null)
                {
                        _heroCarouselTimer = new DispatcherTimer { Interval = TimeSpan.FromSeconds(6) };
                        _heroCarouselTimer.Tick += (_, _) =>
                        {
                                // 仅影视库首页可见时推进，离开页面不空转切换
                                if (_heroFeaturedItems.Count <= 1
                                        || MediaBrowserGrid == null || MediaBrowserGrid.Visibility != Visibility.Visible
                                        || LibraryHomePanel == null || LibraryHomePanel.Visibility != Visibility.Visible)
                                        return;
                                _heroFeaturedIndex = (_heroFeaturedIndex + 1) % _heroFeaturedItems.Count;
                                RenderHeroItem();
                        };
                }
                if (!_heroCarouselTimer.IsEnabled) _heroCarouselTimer.Start();
        }

        private void StepHeroCarousel(int delta)
        {
                if (_heroFeaturedItems.Count <= 1) return;
                _heroFeaturedIndex = (_heroFeaturedIndex + delta + _heroFeaturedItems.Count) % _heroFeaturedItems.Count;
                RenderHeroItem();
                // 手动切换重置计时，下一张从现在起再等 6 秒
                if (_heroCarouselTimer != null) { _heroCarouselTimer.Stop(); _heroCarouselTimer.Start(); }
        }

        private void OnLibraryHeroPrevClicked(object sender, RoutedEventArgs e) => StepHeroCarousel(-1);
        private void OnLibraryHeroNextClicked(object sender, RoutedEventArgs e) => StepHeroCarousel(1);

        private void OnLibraryHeroMountClicked(object sender, RoutedEventArgs e)
        {
                // v25: Hero 主按钮随空状态切换：取消扫描 / 重试·重新扫描 / 去挂载
                if (_libraryScanning)
                {
                        try { _libraryScanCts?.Cancel(); } catch { }
                        return;
                }
                if ((_mountCreds.Count > 0 || _mountedSources.Count > 0) && _allCatalogItems.Count == 0)
                {
                        var cred = _activeMount ?? _mountCreds.Values.FirstOrDefault();
                        if (cred != null) { _ = ScanCatalogForActiveMountAsync(cred); return; }
                }
                if (SearchOverlayPanel != null) SearchOverlayPanel.Visibility = Visibility.Collapsed;
                if (MediaBrowserGrid != null) MediaBrowserGrid.Visibility = Visibility.Collapsed;
                HomeWorkspaceGrid.Visibility = Visibility.Collapsed;
                ApplyMineMode(false);
                SettingsOverlayPanel.Visibility = Visibility.Visible;
                SetActiveTopTab("settings");
                if (SettingsNavList != null) ((Selector)SettingsNavList).SelectedIndex = 2;
                FocusSettingsNav();
                SyncHiddenPrivacySection();
                UpdateVideoVisibility();
        }
        private void OnLibraryHeroPlayClicked(object sender, RoutedEventArgs e)
        {
                if (_featuredCatalogItem == null) return;
                _ = PlayCatalogItemAsync(_featuredCatalogItem);
        }

        private async Task<bool> RefreshLanQrVisualAsync(string url)
        {
                try
                {
                        using var generator = new QRCodeGenerator();
                        using var data = generator.CreateQrCode(url, QRCodeGenerator.ECCLevel.Q);
                        using var png = new PngByteQRCode(data);
                        byte[] bytes = png.GetGraphic(8);
                        using var stream = new InMemoryRandomAccessStream();
                        using (var writer = new DataWriter(stream.GetOutputStreamAt(0)))
                        {
                                writer.WriteBytes(bytes);
                                await writer.StoreAsync();
                                await writer.FlushAsync();
                                writer.DetachStream();
                        }
                        stream.Seek(0);
                        var bitmap = new BitmapImage();
                        await bitmap.SetSourceAsync(stream);
                        if (LanQrCodeImage != null) LanQrCodeImage.Source = bitmap;
                        return true;
                }
                catch { return false; }
        }
        
        // P0_1_SecurityGateInitialized
        private readonly List<DateTime> _p01SecretKeyPresses = new List<DateTime>();
        // 切入直播保留解锁；离开隐私频道切普通频道自动上锁


                private static string SanitizePlaybackErrorMessage(string channelName, string reason, int? httpStatusCode = null)
        {
            string text = reason ?? string.Empty;
            text = System.Text.RegularExpressions.Regex.Replace(text, @"https?://[^\s'""<>\]\)]+", "[已隐藏地址]");
            text = System.Text.RegularExpressions.Regex.Replace(text, @"\b(?:\d{1,3}\.){3}\d{1,3}(?::\d+)?\b", "[已隐藏节点]");
            string codePart = httpStatusCode switch { 401 or 403 => "（账号密码不正确或无权访问）", 404 => "（地址不存在）", >= 500 => "（服务器暂时不可用）", _ => string.Empty };
            string prefix = string.IsNullOrWhiteSpace(channelName) ? "播放提示" : SanitizeUiText(channelName);
            return $"{prefix}：线路不可用{codePart}，请切换其他线路或稍后重试";
        }

        private static string SanitizeUiText(string reason)
        {
            string text = reason ?? "";
            text = System.Text.RegularExpressions.Regex.Replace(text, @"(?i)\b(?:https?|rtsp|rtmp|udp|file)://[^\s'""<>\]\)]+", "[已隐藏地址]");
            text = System.Text.RegularExpressions.Regex.Replace(text, @"\\\\[^\s'""<>]+", "[已隐藏路径]");
            text = System.Text.RegularExpressions.Regex.Replace(text, @"(?i)\b[a-z]:\\[^\s'""<>]+", "[已隐藏路径]");
            text = System.Text.RegularExpressions.Regex.Replace(text, @"\b(?:\d{1,3}\.){3}\d{1,3}(?::\d+)?\b", "[已隐藏节点]");
            text = System.Text.RegularExpressions.Regex.Replace(text, @"(?i)(token|key|password|passwd|auth)=[^&\s]+", "$1=[已隐藏]");
            text = System.Text.RegularExpressions.Regex.Replace(text, @"(?i)HTTP\s*(401|403)", "账号密码不正确或无权访问");
            text = System.Text.RegularExpressions.Regex.Replace(text, @"(?i)HTTP\s*404", "地址不存在");
            text = System.Text.RegularExpressions.Regex.Replace(text, @"(?i)HTTP\s*(5\d\d)", "服务器暂时不可用");
            text = System.Text.RegularExpressions.Regex.Replace(text, @"(?i)HTTP\s*\d{3}", "请求失败");
            if (System.Text.RegularExpressions.Regex.IsMatch(text, @"(?i)timed? ?out|timeout")) text = "连接超时，请检查网络后重试";
            else if (System.Text.RegularExpressions.Regex.IsMatch(text, @"(?i)no such host|name or service not known|nodename")) text = "找不到服务器，请检查地址与网络";
            else if (System.Text.RegularExpressions.Regex.IsMatch(text, @"(?i)connection refused|actively refused")) text = "服务器拒绝连接，请稍后重试";
            else if (System.Text.RegularExpressions.Regex.IsMatch(text, @"(?i)unauthorized|forbidden")) text = "账号密码不正确或无权访问";
            return text.Length > 160 ? text.Substring(0, 160) + "…" : text;
        }

        private static bool IsProtectedGroupName(string? groupName)
        {
                if (string.IsNullOrWhiteSpace(groupName)) return false;
                string g = groupName.Trim().ToLowerInvariant();
                return g.Contains("18+") || g.Contains("成人") || g.Contains("私密") || g.Contains("隐私") || g.Contains("nsfw") || g.Contains("adult");
        }

        private IEnumerable<ChannelItem> FilterProtectedChannels(IEnumerable<ChannelItem>? source)
        {
                if (source == null) return Enumerable.Empty<ChannelItem>();
                if (_p01PrivacySessionUnlocked) return source;
                return source.Where(c => c != null && !c.IsPrivacy && !IsProtectedGroupName(c.Group));
        }

        private void HandleShortcutKeys(Microsoft.UI.Xaml.Input.KeyRoutedEventArgs ke)
        {
                try
                {
                        string combo = ShortcutComboFromEvent(ke);
                        if (combo == GetShortcutBinding("search")) { if (_liveFocusActive) ExitLiveFocusMode(restoreClassic: true); ChannelSearchBox?.Focus(FocusState.Programmatic); ke.Handled = true; return; } // v56
                        var focused = Microsoft.UI.Xaml.Input.FocusManager.GetFocusedElement(this.Content.XamlRoot);
                        if (focused is TextBox || focused is PasswordBox || focused is ComboBox) return;
                        if (SettingsOverlayPanel?.Visibility == Visibility.Visible) return;
                        if ((ke.Key == WinVirtualKey.Escape || combo == GetShortcutBinding("back")) && LibraryDetailPanel?.Visibility == Visibility.Visible) { LibraryDetailPanel.Visibility = Visibility.Collapsed; ke.Handled = true; return; }
                        if (combo == GetShortcutBinding("playPause") && _vlcPlayer != null && (_currentChannel != null || _isVodPlayback))
                        {
                                bool pause = _vlcPlayer.IsPlaying;
                                _vlcPlayer.SetPause(pause);
                                ShowCinemaToast(pause ? "已暂停" : "继续播放");
                                ke.Handled = true; return;
                        }
                        bool chanDown = combo == GetShortcutBinding("channelDown");
                        if ((chanDown || combo == GetShortcutBinding("channelUp")) && HomeWorkspaceGrid?.Visibility == Visibility.Visible && !_isVodPlayback && _visibleChannels.Count > 0)
                        {
                                int idx = _currentChannel == null ? -1 : _visibleChannels.IndexOf(_currentChannel);
                                int next = chanDown ? Math.Min(idx + 1, _visibleChannels.Count - 1) : Math.Max(idx - 1, 0);
                                if (next >= 0 && next != idx) { if (_liveFocusActive) { if (!_liveFocusVisible) SetLiveFocusVisible(true); _liveFocusZone = 0; MoveLiveFocusTo(next, dwell: true); } else { SyncChannelListSelection(_visibleChannels[next]); PlayChannel(_visibleChannels[next]); } ke.Handled = true; } // v56
                        }
                }
                catch { }
        }

        // ===== v51 customizable shortcuts =====
        private static readonly (string Id, string Label, string Default)[] ShortcutDefs =
        {
                ("search", "聚焦搜索框", "Ctrl+K"),
                ("channelUp", "上一个频道（直播）", "Up"),
                ("channelDown", "下一个频道（直播）", "Down"),
                ("playPause", "暂停 / 继续播放", "Space"),
                ("fullscreen", "全屏 / 退出全屏", "F11"),
                ("back", "返回 / 关闭详情", "Escape"),
        };
        private string? _capturingShortcutAction;

        private string GetShortcutBinding(string action)
        {
                var def = ShortcutDefs.FirstOrDefault(d => d.Id == action);
                if (_settings.ShortcutBindings != null
                    && _settings.ShortcutBindings.TryGetValue(action, out var custom)
                    && !string.IsNullOrWhiteSpace(custom)) return custom;
                return def.Default ?? "";
        }

        private bool ShortcutComboTakenByOther(string combo, string exceptAction) =>
                ShortcutDefs.Any(d => d.Id != exceptAction && GetShortcutBinding(d.Id) == combo);

        private static bool ShortcutModifierDown(WinVirtualKey key) =>
                (Microsoft.UI.Input.InputKeyboardSource.GetKeyStateForCurrentThread(key)
                 & global::Windows.UI.Core.CoreVirtualKeyStates.Down) != 0;

        // Returns "" for modifier-only presses; otherwise e.g. "Ctrl+K", "Space", "F11".
        private static string ShortcutComboFromEvent(Microsoft.UI.Xaml.Input.KeyRoutedEventArgs ke)
        {
                var key = ke.Key;
                if (key == WinVirtualKey.Control || key == WinVirtualKey.Shift || key == WinVirtualKey.Menu
                    || key == WinVirtualKey.LeftWindows || key == WinVirtualKey.RightWindows
                    || key == WinVirtualKey.LeftControl || key == WinVirtualKey.RightControl
                    || key == WinVirtualKey.LeftShift || key == WinVirtualKey.RightShift
                    || key == WinVirtualKey.LeftMenu || key == WinVirtualKey.RightMenu) return "";
                var parts = new List<string>();
                if (ShortcutModifierDown(WinVirtualKey.Control)) parts.Add("Ctrl");
                if (ShortcutModifierDown(WinVirtualKey.Menu)) parts.Add("Alt");
                if (ShortcutModifierDown(WinVirtualKey.Shift)
                    && key != WinVirtualKey.Up && key != WinVirtualKey.Down
                    && key != WinVirtualKey.Left && key != WinVirtualKey.Right) parts.Add("Shift");
                parts.Add(key.ToString());
                return string.Join("+", parts);
        }

        private static string ShortcutDisplay(string combo) => string.Join(" + ",
                combo.Split('+').Select(part => part switch
                {
                        "Escape" => "Esc", "Up" => "↑", "Down" => "↓",
                        "Left" => "←", "Right" => "→", _ => part
                }));

        private bool HandleShortcutCapture(Microsoft.UI.Xaml.Input.KeyRoutedEventArgs ke)
        {
                if (_capturingShortcutAction == null) return false;
                string action = _capturingShortcutAction;
                if (ke.Key == WinVirtualKey.Escape)
                {
                        _capturingShortcutAction = null;
                        RefreshShortcutRows();
                        ke.Handled = true;
                        return true;
                }
                string combo = ShortcutComboFromEvent(ke);
                if (string.IsNullOrEmpty(combo)) { ke.Handled = true; return true; } // wait for non-modifier
                _capturingShortcutAction = null;
                ke.Handled = true;
                if (combo == "F9" || combo.EndsWith("+F9"))
                {
                        ShowCinemaToast("F9 已保留，不能设为快捷键");
                }
                else if (combo == "Escape" && action != "back")
                {
                        ShowCinemaToast("Esc 保留为返回，不能设给其他功能");
                }
                else if (ShortcutComboTakenByOther(combo, action))
                {
                        var other = ShortcutDefs.First(d => d.Id != action && GetShortcutBinding(d.Id) == combo);
                        ShowCinemaToast($"「{ShortcutDisplay(combo)}」已被「{other.Label}」占用");
                }
                else
                {
                        _settings.ShortcutBindings ??= new Dictionary<string, string>();
                        _settings.ShortcutBindings[action] = combo;
                        SaveSettingsToDisk();
                        ShowCinemaToast($"快捷键已改为 {ShortcutDisplay(combo)}");
                }
                RefreshShortcutRows();
                return true;
        }

        private void RefreshShortcutRows()
        {
                if (ShortcutRowsPanel == null) return;
                ShortcutRowsPanel.Children.Clear();
                foreach (var def in ShortcutDefs)
                {
                        var row = new Grid { ColumnSpacing = 12 };
                        row.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
                        row.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
                        var label = new TextBlock
                        {
                                Text = def.Label, FontSize = 15, VerticalAlignment = VerticalAlignment.Center,
                                Foreground = new SolidColorBrush(global::Windows.UI.Color.FromArgb(255, 226, 232, 240))
                        };
                        bool capturing = _capturingShortcutAction == def.Id;
                        var btn = new Button
                        {
                                Content = capturing ? "按下新键…（Esc 取消）" : ShortcutDisplay(GetShortcutBinding(def.Id)),
                                MinWidth = 170, Padding = new Thickness(16, 8, 16, 8), CornerRadius = new CornerRadius(10),
                                Background = capturing
                                        ? (Brush)new SolidColorBrush(global::Windows.UI.Color.FromArgb(255, 14, 116, 144))
                                        : RefractionGlassBrushResource(),
                                BorderThickness = new Thickness(0),
                                Foreground = new SolidColorBrush(global::Windows.UI.Color.FromArgb(255, 255, 255, 255)),
                                FontSize = 14
                        };
                        string id = def.Id;
                        btn.Click += (_, _) => { _capturingShortcutAction = id; RefreshShortcutRows(); };
                        Grid.SetColumn(label, 0);
                        Grid.SetColumn(btn, 1);
                        row.Children.Add(label);
                        row.Children.Add(btn);
                        ShortcutRowsPanel.Children.Add(row);
                }
        }

        private void OnResetShortcutsClicked(object sender, RoutedEventArgs e)
        {
                _capturingShortcutAction = null;
                _settings.ShortcutBindings = new Dictionary<string, string>();
                SaveSettingsToDisk();
                RefreshShortcutRows();
                ShowCinemaToast("快捷键已恢复默认");
        }

        private void RegisterSettingsUnlockKeyPress(WinVirtualKey key)
        {
                if (SettingsOverlayPanel?.Visibility != Visibility.Visible || _mineMode) return;
                bool isTriggerKey = key == WinVirtualKey.F9 || key == WinVirtualKey.Application;
                if (!isTriggerKey) return;

                var now = DateTime.UtcNow;
                _p01SecretKeyPresses.RemoveAll(t => (now - t).TotalSeconds > 3.0);
                _p01SecretKeyPresses.Add(now);

                if (_p01SecretKeyPresses.Count >= 5)
                {
                        _p01SecretKeyPresses.Clear();
                        _ = PromptPrivacySessionUnlockAsync();
                }
        }

        private async Task PromptPrivacySessionUnlockAsync()
        {
                try
                {
                        if (this.Content?.XamlRoot == null) return;
                                                if (string.IsNullOrWhiteSpace(_p01PrivacyPinHash))
                        {
                                _p01PrivacySessionUnlocked = true;
                                SyncHiddenPrivacySection();
                                RefreshChannelList(ChannelSearchBox?.Text ?? "");
                                RefreshHistoryCounts();
                                ShowCinemaToast("已进入受保护隐藏栏目（可在该栏目内可选设置密码）");
                                return;
                        }

                        var verifyBox = new PasswordBox { PlaceholderText = "请输入访问密码" };
                        var verifyDlg = new ContentDialog
                        {
                                Title = "受保护分组访问验证",
                                Content = verifyBox,
                                PrimaryButtonText = "验证解锁",
                                CloseButtonText = "取消",
                                XamlRoot = this.Content.XamlRoot
                        };
                        if (await verifyDlg.ShowAsync() != ContentDialogResult.Primary) return;
                        if (string.IsNullOrEmpty(verifyBox.Password) || !BuluskyTV.Windows.Services.SecurityService.VerifyPassword(verifyBox.Password, _p01PrivacyPinHash))
                        {
                                ShowCinemaToast("密码错误或为空，拒绝解锁");
                                return;
                        }
                        _p01PrivacySessionUnlocked = true;
                        SyncHiddenPrivacySection();
                        RefreshChannelList(ChannelSearchBox?.Text ?? "");
                        RefreshHistoryCounts();
                        ShowCinemaToast("密码校验通过，已解锁受保护分组");
                }
                catch { }
        }

        private void SyncHiddenPrivacySection()
        {
            if (HiddenPrivacyPanel != null)
            {
                HiddenPrivacyPanel.Visibility = _p01PrivacySessionUnlocked ? Visibility.Visible : Visibility.Collapsed;
            }
            if (PrivacyStatusText != null)
            {
                bool hasPin = !string.IsNullOrWhiteSpace(_p01PrivacyPinHash);
                PrivacyStatusText.Text = _p01PrivacySessionUnlocked
                    ? (hasPin ? "当前已解锁受保护隐藏栏目（密码保护已启用，切普通频道自动上锁）。" : "当前已解锁受保护隐藏栏目（未设密码，可点击下方按钮可选设置密码；切普通频道自动上锁）。")
                    : "受保护隐藏栏目当前已上锁。";
            }
        }

        private void LockProtectedSessionAuto(bool refreshChannels = true)
        {
            _p01PrivacySessionUnlocked = false;
            SyncHiddenPrivacySection();
            RefreshHistoryCounts();
            if (refreshChannels) RefreshChannelList(ChannelSearchBox?.Text ?? "");
        }

        private async void OnSetPrivacyPinClicked(object sender, RoutedEventArgs e)
        {
            if (this.Content is not UIElement root) return;
            var p1Box = new PasswordBox { PlaceholderText = "输入新访问密码" };
            var p2Box = new PasswordBox { PlaceholderText = "再次确认新访问密码" };
            var panel = new StackPanel { Spacing = 10, Children = { p1Box, p2Box } };
            var dlg = new ContentDialog
            {
                Title = "设置受保护栏目密码（可选）",
                Content = panel,
                PrimaryButtonText = "保存密码",
                CloseButtonText = "取消",
                DefaultButton = ContentDialogButton.Primary,
                XamlRoot = root.XamlRoot
            };
            var res = await dlg.ShowAsync();
            if (res != ContentDialogResult.Primary) return;
            if (string.IsNullOrWhiteSpace(p1Box.Password))
            {
                ShowCinemaToast("密码不能为空，未设置密码");
                return;
            }
            if (p1Box.Password != p2Box.Password)
            {
                ShowCinemaToast("两次输入的密码不一致，未设置密码");
                return;
            }
            _p01PrivacyPinHash = BuluskyTV.Windows.Services.SecurityService.HashPassword(p1Box.Password);
            _settings.PrivacyPinHash = _p01PrivacyPinHash;
            SaveSettingsToDisk();
            SyncHiddenPrivacySection();
            ShowCinemaToast("已保存密码保护（下次触发将校验密码）");
        }

        private void OnClearPrivacyPinClicked(object sender, RoutedEventArgs e)
        {
            _p01PrivacyPinHash = null;
            _settings.PrivacyPinHash = null;
            SaveSettingsToDisk();
            SyncHiddenPrivacySection();
            ShowCinemaToast("已清除密码，保留触发直接进入隐藏栏目");
        }

        private void OnLockPrivacyNowClicked(object sender, RoutedEventArgs e)
        {
            LockProtectedSessionAuto(true);
            ShowCinemaToast("已上锁并隐藏受保护栏目");
        }

        private bool IsChannelProtected(ChannelItem? ch)
        {
            if (ch == null) return false;
            if (ch.IsPrivacy) return true;
            return IsProtectedGroupName(ch.Group);
        }

        private void LockOnLeavingPrivacyChannel(ChannelItem? nextChannel)
        {
            if (!_p01PrivacySessionUnlocked) return;
            if (_currentChannel != null && IsChannelProtected(_currentChannel) && !IsChannelProtected(nextChannel))
            {
                LockProtectedSessionAuto(true);
                ShowCinemaToast("已离开隐私频道，自动上锁并隐藏受保护内容");
            }
        }
}

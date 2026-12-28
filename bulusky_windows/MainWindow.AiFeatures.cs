// v20 五个 AI 功能（混合方案）：本地规则打底，无网无 Key 可用基础版；配 AI 增强听懂人话。
// 1 语音控制 2 节目单问答 3 字幕翻译 4 智能分类整理 5 故障诊断。
// 隐私红线：只发送频道/影视/节目/字幕文本，绝不发送播放地址、订阅链接、账号、Token；
// 受保护内容一律不发送给 AI、不参与整理改名改组（即使隐私会话已解锁）。
using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.RegularExpressions;
using System.Threading;
using System.Threading.Tasks;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Windows.Media.SpeechRecognition;

namespace BuluskyTV.Windows;

public sealed partial class MainWindow
{
    // ===== 共享状态 =====
    private readonly BuluskyTV.Windows.Services.XmltvEpgService _epgService = new();
    private string _discoveredEpgUrl = "";
    private bool _epgLoading;
    private DispatcherTimer? _epgRefreshTimer; // v53: 5-min EPG refresh/retry
    private string? _externalSubtitlePath;
    private CancellationTokenSource? _subtitleTranslateCts;
    private BuluskyTV.Windows.Services.MediaCatalogItem? _currentCatalogItem;
    private int _currentEpisodeIndex = -1;
    private bool _voiceListening;

    public sealed class EpgAskItem
    {
        public string Display { get; set; } = "";
        public ChannelItem? Channel { get; set; }
    }

    private void AiFeatureToast(string msg)
    {
        ShowCinemaToast(msg);
    }

    // ================= 1. 语音控制 =================
    // Windows.Media.SpeechRecognition（WinRT，unpackaged WinUI3 可调用 RecognizeAsync 无 UI 版）。
    // 识别不可用/无麦克风权限/在线语音未开启时如实中文引导，并降级为同一解析器的文字指令输入。
    private async void OnVoiceCommandClicked(object sender, RoutedEventArgs e)
    {
        if (this.Content?.XamlRoot == null) return;
        var inputBox = new TextBox
        {
            PlaceholderText = "说或输入指令，如：放央视五套 / 音量大点 / 暂停 / 快进 / 下一集 / 切线路 / 全屏",
            AcceptsReturn = false,
        };
        var statusText = new TextBlock
        {
            Text = "正在聆听，请说话…（识别不可用时可直接打字）",
            TextWrapping = TextWrapping.Wrap,
            FontSize = 12,
        };
        var listenBtn = new Button { Content = "重新聆听" };
        var panel = new StackPanel { Spacing = 10 };
        panel.Children.Add(inputBox);
        panel.Children.Add(statusText);
        panel.Children.Add(listenBtn);
        var dlg = new ContentDialog
        {
            Title = "语音控制",
            Content = panel,
            PrimaryButtonText = "执行",
            CloseButtonText = "关闭",
            DefaultButton = ContentDialogButton.Primary,
            XamlRoot = this.Content.XamlRoot,
        };
        bool autoExecute = false;
        bool dialogOpen = true;
        async Task ListenAsync()
        {
            if (_voiceListening) return;
            _voiceListening = true;
            listenBtn.IsEnabled = false;
            statusText.Text = "正在聆听，请说话…";
            try
            {
                string? heard = await RecognizeSpeechOnceAsync(statusText);
                if (!string.IsNullOrWhiteSpace(heard))
                {
                    inputBox.Text = heard;
                    if (dialogOpen)
                    {
                        statusText.Text = $"听到：{heard}，正在执行…";
                        autoExecute = true;
                        dlg.Hide();
                    }
                }
            }
            finally
            {
                _voiceListening = false;
                listenBtn.IsEnabled = true;
            }
        }
        listenBtn.Click += async (_, _) => await ListenAsync();
        var showTask = dlg.ShowAsync();
        _ = ListenAsync();
        var result = await showTask;
        dialogOpen = false;
        string command = inputBox.Text?.Trim() ?? "";
        if ((autoExecute || result == ContentDialogResult.Primary) && command.Length > 0)
        {
            string feedback = await ExecuteVoiceCommandAsync(command);
            AiFeatureToast(feedback);
        }
    }

    private async Task<string?> RecognizeSpeechOnceAsync(TextBlock statusText)
    {
        SpeechRecognizer? recognizer = null;
        try
        {
            recognizer = new SpeechRecognizer();
            recognizer.Constraints.Add(new SpeechRecognitionTopicConstraint(SpeechRecognitionScenario.Dictation, "dictation"));
            SpeechRecognitionCompilationResult compiled = await recognizer.CompileConstraintsAsync();
            if (compiled.Status != SpeechRecognitionResultStatus.Success)
            {
                statusText.Text = "语音识别初始化失败（" + compiled.Status + "）。请确认 Windows 设置 → 隐私和安全性 → 语音 已开启在线语音识别，或直接在上方打字输入指令。";
                return null;
            }
            SpeechRecognitionResult result = await recognizer.RecognizeAsync();
            if (result.Status == SpeechRecognitionResultStatus.Success && !string.IsNullOrWhiteSpace(result.Text))
                return result.Text.Trim();
            statusText.Text = result.Status switch
            {
                SpeechRecognitionResultStatus.MicrophoneUnavailable =>
                    "没有可用麦克风：请连接麦克风并在 Windows 设置 → 隐私和安全性 → 麦克风 允许桌面应用访问。也可直接打字输入指令。",
                SpeechRecognitionResultStatus.TimeoutExceeded =>
                    "没听到声音，已超时。再点「重新聆听」或直接打字输入指令。",
                SpeechRecognitionResultStatus.UserCanceled => "已取消聆听，可直接打字输入指令。",
                _ => "没听清或在线语音未开启（" + result.Status + "）。请确认 Windows 设置 → 隐私和安全性 → 语音 已开启在线语音识别、麦克风已允许，再点「重新聆听」；也可直接打字输入指令。",
            };
            return null;
        }
        catch (UnauthorizedAccessException)
        {
            statusText.Text = "语音/麦克风权限被拒绝：请到 Windows 设置 → 隐私和安全性 → 语音 打开在线语音识别，并在隐私和安全性 → 麦克风 打开「允许桌面应用访问麦克风」。也可直接打字输入指令。";
            return null;
        }
        catch (Exception ex)
        {
            statusText.Text = "语音识别不可用（" + SanitizeUiText(ex.Message) + "）。若是未同意在线语音：Windows 设置 → 隐私和安全性 → 语音 打开在线语音识别，麦克风在隐私和安全性 → 麦克风 允许桌面应用。已降级为文字指令：在上方输入指令点「执行」即可，解析规则相同。";
            return null;
        }
        finally
        {
            recognizer?.Dispose();
        }
    }

    // 规则解析优先；规则听不懂且配了 AI 时发 AI 解析意图 JSON，再执行本地动作。
    private async Task<string> ExecuteVoiceCommandAsync(string rawCommand)
    {
        string cmd = NormalizeCommand(rawCommand);
        if (cmd.Length == 0) return "没听清指令，请再说一遍，如「放央视五套」。";
        string? feedback = TryExecuteRuleCommand(cmd);
        if (feedback != null) return feedback;
        if (AiReady(out _))
        {
            string? aiFeedback = await ExecuteAiIntentAsync(rawCommand);
            if (aiFeedback != null) return aiFeedback;
            return $"AI 也没听懂「{rawCommand}」。试试：放+频道名、音量大点、暂停、快进、下一集、切线路、全屏。";
        }
        return $"没听懂「{rawCommand}」。规则指令：放+频道/片名、音量大/小/静音、暂停/继续、快进/快退、下一集/上一集、切线路、全屏/退出全屏、返回。配了 AI 后还能听懂口语说法。";
    }

    private static string NormalizeCommand(string raw)
    {
        string s = (raw ?? "").Trim();
        s = Regex.Replace(s, "[，。！？、,.!?；;：:\\s]+", "");
        s = s.Replace("央视", "CCTV").Replace("中央电视台", "CCTV");
        string[] numerals = { "一", "二", "三", "四", "五", "六", "七", "八", "九", "十" };
        for (int i = 0; i < numerals.Length; i++)
            s = s.Replace("CCTV" + numerals[i] + "套", "CCTV-" + (i + 1));
        s = Regex.Replace(s, @"(?i)cctv(\d+)", "CCTV-$1");
        return s;
    }

    private string? TryExecuteRuleCommand(string cmd)
    {
        string lower = cmd.ToLowerInvariant();
        // 节目单问答走同一入口
        if (cmd.Contains("节目单") || cmd.Contains("有什么节目") || cmd.Contains("今晚有什么") || cmd.Contains("现在播什么") || cmd.Contains("正在播什么"))
        {
            ShowSearchPage();
            _ = AskEpgAsync(cmd);
            return "正在查节目单，结果在搜索页。";
        }
        if (ContainsAny(cmd, "音量大", "声音大", "大声点", "调大音量", "音量调大")) return AdjustVolume(+10);
        if (ContainsAny(cmd, "音量小", "声音小", "小声点", "调小音量", "音量调小")) return AdjustVolume(-10);
        if (cmd.Contains("静音")) return ToggleMute(true);
        if (cmd.Contains("取消静音") || cmd.Contains("恢复声音")) return ToggleMute(false);
        if (ContainsAny(cmd, "暂停", "停一下", "先停")) return SetPaused(true);
        if (ContainsAny(cmd, "继续播放", "继续", "接着放", "恢复播放")) return SetPaused(false);
        if (cmd.Contains("快进")) return SeekBy(ParseSeekSeconds(cmd, 30));
        if (cmd.Contains("快退") || cmd.Contains("倒退") || cmd.Contains("回退")) return SeekBy(-ParseSeekSeconds(cmd, 30));
        if (cmd.Contains("下一集")) return PlayEpisodeOffset(+1);
        if (cmd.Contains("上一集")) return PlayEpisodeOffset(-1);
        if (ContainsAny(cmd, "切线路", "换线路", "切换线路", "换一条线")) return SwitchToNextRoute("已按语音指令切换");
        if (cmd.Contains("退出全屏") || cmd.Contains("取消全屏")) return SetFullscreen(false);
        if (cmd.Contains("全屏")) return SetFullscreen(true);
        if (cmd == "返回" || cmd.Contains("返回上一页") || cmd.Contains("回到直播")) return GoBack();
        if (cmd.Contains("诊断")) { ShowDiagnosisDialog(); return "已打开播放诊断。"; }
        if (cmd.Contains("下一个频道") || cmd.Contains("换台") || cmd.Contains("下一个台")) return PlayChannelOffset(+1);
        if (cmd.Contains("上一个频道") || cmd.Contains("上一个台")) return PlayChannelOffset(-1);
        // 播放目标：放/打开/播放/看 + 名称
        string? target = ExtractPlayTarget(cmd);
        if (target != null) return PlayByName(target);
        // 直接说频道/片名也能播（精确命中才执行，避免误触发）
        var exact = FindChannelByName(cmd, exactOnly: true);
        if (exact != null) { PlayChannel(exact); return $"正在播放频道：{exact.Name}"; }
        return null;
    }

    private static bool ContainsAny(string s, params string[] keys) => keys.Any(k => s.Contains(k));

    private static int ParseSeekSeconds(string cmd, int fallback)
    {
        var m = Regex.Match(cmd, @"(\d+)\s*(分钟|分|秒)");
        if (!m.Success) return fallback;
        int n = int.Parse(m.Groups[1].Value);
        return m.Groups[2].Value.StartsWith("分") ? n * 60 : n;
    }

    private static string? ExtractPlayTarget(string cmd)
    {
        foreach (string verb in new[] { "打开", "播放", "放一下", "放", "看一下", "看", "切换到", "换到", "调到" })
        {
            int idx = cmd.IndexOf(verb, StringComparison.Ordinal);
            if (idx >= 0)
            {
                string rest = cmd[(idx + verb.Length)..].Trim();
                rest = Regex.Replace(rest, "(频道|电视台|台)$", "");
                if (rest.Length >= 2) return rest;
                if (rest.Length == 1 && verb.Length >= 2) return rest;
            }
        }
        return null;
    }

    private ChannelItem? FindChannelByName(string name, bool exactOnly)
    {
        string key = NormalizeChannelKey(name);
        var channels = FilterProtectedChannels(_allChannels).ToList();
        var exact = channels.FirstOrDefault(c => NormalizeChannelKey(c.Name) == key);
        if (exact != null || exactOnly) return exact;
        return channels.FirstOrDefault(c => { string ck = NormalizeChannelKey(c.Name); return ck.Length >= 2 && (ck.Contains(key) || key.Contains(ck)); });
    }

    private string PlayByName(string target)
    {
        var channel = FindChannelByName(target, exactOnly: false);
        if (channel != null)
        {
            OnCloseSearchClicked(this, new RoutedEventArgs());
            if (SettingsOverlayPanel != null) SettingsOverlayPanel.Visibility = Visibility.Collapsed;
            if (MediaBrowserGrid != null) MediaBrowserGrid.Visibility = Visibility.Collapsed;
            HomeWorkspaceGrid.Visibility = Visibility.Visible;
            PlayChannel(channel);
            return $"正在播放频道：{channel.Name}（线路 {_currentRouteIndex + 1}/{channel.Routes.Count}）";
        }
        var media = AiVisibleMedia().FirstOrDefault(i =>
            i.Title.Contains(target, StringComparison.OrdinalIgnoreCase)
            || target.Contains(i.Title, StringComparison.OrdinalIgnoreCase));
        if (media != null)
        {
            _ = PlayCatalogItemAsync(media);
            return $"正在播放影视：{media.Title}";
        }
        return $"没找到「{target}」：本地频道和影视库里都没有这个名字，先确认订阅/影视库已导入。";
    }

    private string AdjustVolume(int delta)
    {
        if (_vlcPlayer == null) return "播放器还没初始化，先播放任意频道再调音量。";
        try
        {
            int v = Math.Clamp(_vlcPlayer.Volume + delta, 0, 100);
            _vlcPlayer.Volume = v;
            _vlcPlayer.Mute = false;
            return $"音量已调到 {v}。";
        }
        catch { return "调音量失败，播放器状态异常。"; }
    }

    private string ToggleMute(bool mute)
    {
        if (_vlcPlayer == null) return "播放器还没初始化。";
        try { _vlcPlayer.Mute = mute; return mute ? "已静音。" : "已取消静音。"; }
        catch { return "静音切换失败。"; }
    }

    private string SetPaused(bool pause)
    {
        if (_vlcPlayer == null || _currentChannel == null) return "当前没有在播放的内容。";
        try
        {
            _vlcPlayer.SetPause(pause);
            return pause ? $"已暂停：{_currentChannel.Name}" : $"继续播放：{_currentChannel.Name}";
        }
        catch { return "暂停/继续失败。"; }
    }

    private string SeekBy(int seconds)
    {
        if (_vlcPlayer == null || _currentChannel == null) return "当前没有在播放的内容。";
        try
        {
            long length = _vlcPlayer.Length;
            if (length <= 0) return "当前是直播流，没有可快进/快退的进度。";
            long target = Math.Clamp(_vlcPlayer.Time + seconds * 1000L, 0, length);
            _vlcPlayer.Time = target;
            return seconds >= 0 ? $"已快进 {seconds} 秒。" : $"已快退 {-seconds} 秒。";
        }
        catch { return "快进/快退失败，当前源可能不支持拖动。"; }
    }

    private string PlayEpisodeOffset(int offset)
    {
        var item = _currentCatalogItem;
        if (item == null || item.Episodes == null || item.Episodes.Count == 0)
            return "当前不是剧集播放（或该剧没有分集数据），没有上一集/下一集。";
        int next = _currentEpisodeIndex + offset;
        if (next < 0) return "已经是第一集了。";
        if (next >= item.Episodes.Count) return $"已经是最后一集了（共 {item.Episodes.Count} 集）。";
        if (_activeMount == null) return "当前剧集来源已断开，重新从影视库打开后再切集。";
        var ep = item.Episodes[next];
        if (string.IsNullOrWhiteSpace(ep.PlayUrl)) return "这一集没有可用播放地址，刷新扫描后再试。";
        _currentEpisodeIndex = next;
        PlayMediaEntry(new MediaEntry { Name = $"{item.Title} {ep.Name}", FullPath = ep.PlayUrl, IsDirectory = false });
        return $"正在播放第 {next + 1}/{item.Episodes.Count} 集：{ep.Name}";
    }

    private string PlayChannelOffset(int offset)
    {
        var channels = FilterProtectedChannels(_allChannels).ToList();
        if (channels.Count == 0) return "还没有频道，先导入订阅。";
        int idx = _currentChannel == null ? -1 : channels.IndexOf(_currentChannel);
        int next = idx < 0 ? 0 : (idx + offset + channels.Count) % channels.Count;
        PlayChannel(channels[next]);
        return $"已切换到频道：{channels[next].Name}";
    }

    private string SwitchToNextRoute(string prefix)
    {
        if (_currentChannel == null) return "当前没有在播放的频道。";
        if (_currentChannel.Routes.Count <= 1) return $"「{_currentChannel.Name}」只有 1 条线路，没有可切换的备用线路。";
        int next = (_currentRouteIndex + 1) % _currentChannel.Routes.Count;
        PlayChannel(_currentChannel, next, resetTriedRoutes: true);
        return $"{prefix}到线路 {next + 1}/{_currentChannel.Routes.Count}。";
    }

    // v44 真全屏：不只换 presenter——进入即强制沉浸并立即隐藏顶栏/标题条/dock，
    // 视频预留归零铺满；鼠标移动/触摸只浮现标题条+dock（顶栏永不回），3 秒无
    // 操作再隐藏且光标一起隐藏；暂停常显。Esc/退出全屏恢复窗口布局与预留。
    // 原生视频 HWND 会盖住 XAML 浮层（airspace），故浮现时动态预留标题 48+
    // dock 118 让位、隐藏归零，效果等价且控件永不被视频盖住。
    private string SetFullscreen(bool fullscreen)
    {
        try
        {
            var hwnd = WinRT.Interop.WindowNative.GetWindowHandle(this);
            var winId = Microsoft.UI.Win32Interop.GetWindowIdFromWindow(hwnd);
            var appWin = Microsoft.UI.Windowing.AppWindow.GetFromWindowId(winId);
            if (appWin == null) return "全屏切换失败。";
            appWin.SetPresenter(fullscreen
                ? Microsoft.UI.Windowing.AppWindowPresenterKind.FullScreen
                : Microsoft.UI.Windowing.AppWindowPresenterKind.Overlapped);
            _isFullscreen = fullscreen;
            if (VodFullscreenBtn != null) VodFullscreenBtn.Content = fullscreen ? "退出全屏" : "全屏";
            if (fullscreen)
            {
                bool canImmersive = _currentChannel != null
                    && HomeWorkspaceGrid != null && HomeWorkspaceGrid.Visibility == Visibility.Visible
                    && (SettingsOverlayPanel == null || SettingsOverlayPanel.Visibility != Visibility.Visible)
                    && (MediaBrowserGrid == null || MediaBrowserGrid.Visibility != Visibility.Visible)
                    && (SearchOverlayPanel == null || SearchOverlayPanel.Visibility != Visibility.Visible);
                if (canImmersive)
                {
                    if (!_isVodPlayback && _currentChannel != null) EnterLiveFocusMode(_currentChannel); // v56
                    EnterImmersivePlayback();
                    SetChromeVisible(false);
                }
            }
            else
            {
                SetImmersiveCursorVisible(true);
                if (_immersiveActive && !_settings.ImmersiveMode) ExitImmersivePlayback();
                else SetChromeVisible(true);
                _immersiveIdleTicks = 0;
            }
            UpdateVideoHostMargins();
            ScheduleVideoBoundsSync();
            DispatcherQueue.TryEnqueue(SyncLiveFocusOverlayBounds); // v56
            _ = Task.Delay(350).ContinueWith(_ => DispatcherQueue.TryEnqueue(SyncLiveFocusOverlayBounds));
            return fullscreen ? "已进入全屏，移动鼠标显示控件，按 Esc 退出。" : "已退出全屏。";
        }
        catch { return "全屏切换失败。"; }
    }

    private string GoBack()
    {
        // v27 Esc 优先级：退出全屏 > 关对话框/下拉（HandleRemoteBackKey 已拦）> 返回上一页
        if (IsFullscreen()) return SetFullscreen(false);
        if (_liveFocusActive && _liveFocusDrawerOpen) { SetLiveFocusDrawer(false); return "已收起频道列表。"; } // v71
        if (_liveFocusActive && _liveFocusVisible) { SetLiveFocusVisible(false); return "已进入沉浸播放，移动鼠标或按任意键显示频道卡。"; } // v56
        if (_liveFocusActive) { ExitLiveFocusMode(restoreClassic: true); _immersiveActive = false; return "已返回频道列表。"; } // v56
        // v28: 直播沉浸中 Esc 先退出沉浸回原布局（点播 Esc 仍回影视库原位置）
        if (!_isVodPlayback && _immersiveActive)
        {
            ExitImmersivePlayback();
            return "已退出沉浸播放，控件恢复显示。";
        }
        if (_isVodPlayback)
        {
            ExitVodPlaybackToLibrary();
            return "已返回影视库。";
        }
        if (SearchOverlayPanel != null && SearchOverlayPanel.Visibility == Visibility.Visible)
        {
            OnCloseSearchClicked(this, new RoutedEventArgs());
            return "已返回直播。";
        }
        if (SettingsOverlayPanel != null && SettingsOverlayPanel.Visibility == Visibility.Visible)
        {
            OnTopNavLiveClicked(this, new RoutedEventArgs());
            return "已返回直播。";
        }
        if (MediaBrowserGrid != null && MediaBrowserGrid.Visibility == Visibility.Visible)
        {
            OnTopNavLiveClicked(this, new RoutedEventArgs());
            return "已返回直播。";
        }
        return SetFullscreen(false);
    }

    private async Task<string?> ExecuteAiIntentAsync(string rawCommand)
    {
        var channelTitles = AiVisibleChannels().Select(c => c.Name).Distinct(StringComparer.OrdinalIgnoreCase).Take(200).ToList();
        var mediaTitles = AiVisibleMedia().Select(i => i.Title).Distinct(StringComparer.OrdinalIgnoreCase).Take(100).ToList();
        string system = "你是播放器语音指令解析器。把用户的话解析成一个 JSON，不要输出任何其他文字。" +
            "格式：{\"action\":\"play|pause|resume|volume_up|volume_down|mute|unmute|seek_forward|seek_back|next_episode|prev_episode|switch_route|fullscreen|exit_fullscreen|back|epg|unknown\",\"target\":\"频道或影视标题（play 时必填，必须从清单原文选）\",\"seconds\":30,\"question\":\"节目单问题原文（epg 时填）\"}。" +
            "听不懂就 action=unknown。不要编造清单外标题。";
        string user = $"用户说：{rawCommand}\n\n【频道清单】\n{string.Join("\n", channelTitles)}\n\n【影视清单】\n{string.Join("\n", mediaTitles)}";
        var result = await BuluskyTV.Windows.Services.AiService.ChatAsync(
            CurrentAiConfig(), system, user, maxTokens: 200, timeoutSeconds: 30);
        if (!result.Ok) return "AI 解析失败：" + result.Message;
        try
        {
            int start = result.Text.IndexOf('{');
            int end = result.Text.LastIndexOf('}');
            if (start < 0 || end <= start) return null;
            using JsonDocument doc = JsonDocument.Parse(result.Text[start..(end + 1)]);
            var root = doc.RootElement;
            string action = root.TryGetProperty("action", out var a) ? a.GetString() ?? "" : "";
            string target = root.TryGetProperty("target", out var t) ? t.GetString() ?? "" : "";
            int seconds = root.TryGetProperty("seconds", out var s) && s.TryGetInt32(out int sv) ? Math.Clamp(sv, 5, 3600) : 30;
            string question = root.TryGetProperty("question", out var q) ? q.GetString() ?? rawCommand : rawCommand;
            if (action == "epg") return await AskEpgFromVoiceAsync(question);
            return action switch
            {
                "play" when target.Length > 0 => PlayByName(target),
                "pause" => SetPaused(true),
                "resume" => SetPaused(false),
                "volume_up" => AdjustVolume(+10),
                "volume_down" => AdjustVolume(-10),
                "mute" => ToggleMute(true),
                "unmute" => ToggleMute(false),
                "seek_forward" => SeekBy(seconds),
                "seek_back" => SeekBy(-seconds),
                "next_episode" => PlayEpisodeOffset(+1),
                "prev_episode" => PlayEpisodeOffset(-1),
                "switch_route" => SwitchToNextRoute("AI 已切换"),
                "fullscreen" => SetFullscreen(true),
                "exit_fullscreen" => SetFullscreen(false),
                "back" => GoBack(),
                _ => null,
            };
        }
        catch { return null; }
    }

    private async Task<string> AskEpgFromVoiceAsync(string question)
    {
        ShowSearchPage();
        await AskEpgAsync(question);
        return "已按你的问题查节目单，结果在搜索页，可点击跳频道。";
    }

    // ================= 2. 节目单问答（EPG 真接通） =================
    // EPG 来源：订阅 M3U 头 x-tvg-url/url-tvg 自动发现，或设置→订阅与节目单→EPG 手填 XMLTV 地址。
    // 无 EPG 数据时明说先导入，绝不编节目。配 AI 时 AI 理解问题+组织回答，候选节目仍来自本地 EPG。
    private async Task EnsureEpgLoadedAsync(bool force = false)
    {
        StartEpgRefreshTimer(); // v53
        if (_epgLoading) return;
        if (_epgService.HasData && !force) { UpdateEpgHint(); return; }
        string url = !string.IsNullOrWhiteSpace(_settings.EpgUrl) ? _settings.EpgUrl.Trim() : _discoveredEpgUrl.Trim();
        if (url.Length == 0) { UpdateEpgHint(); return; } // v53: no source -> honest hint, not silent
        _epgLoading = true;
        try
        {
            int count = url.StartsWith("http", StringComparison.OrdinalIgnoreCase)
                ? await _epgService.LoadFromUrlAsync(url)
                : await _epgService.LoadFromFileAsync(url); // v61: local XMLTV file
            if (EpgStatusText != null)
                EpgStatusText.Text = count > 0
                    ? $"已加载节目单：{_epgService.SourceSummary}。可在搜索页点「问节目单」提问。"
                    : "节目单地址已读取但没有解析出节目，请确认是 XMLTV 格式（.xml/.xml.gz）。";
        }
        catch (Exception ex)
        {
            if (EpgStatusText != null)
                EpgStatusText.Text = "节目单加载失败：" + SanitizeUiText(ex.Message) + "。请检查 EPG 地址后重试。";
        }
        finally { _epgLoading = false; }
        RefreshChannelEpgNow();
        UpdateEpgHint(); // v53
        SyncEpgBoxes(); // v63
    }

    // v53: honest one-line hint near the category chips when there is no programme guide.
    // Hidden once real EPG data is loaded. Never fabricates programmes.
    private void UpdateEpgHint()
    {
        // v61: hint sentence removed per Cheal; EPG state lives in Settings -> EPG tab.
        try { if (EpgHintText != null) EpgHintText.Visibility = Visibility.Collapsed; } catch { }
    }

    // v53: every 5 minutes refresh now/next/progress, or retry loading if still no data.
    private void StartEpgRefreshTimer()
    {
        try
        {
            if (_epgRefreshTimer != null) return;
            _epgRefreshTimer = new DispatcherTimer { Interval = TimeSpan.FromMinutes(5) };
            _epgRefreshTimer.Tick += (_, _) =>
            {
                if (_epgService.HasData) RefreshChannelEpgNow();
                else _ = EnsureEpgLoadedAsync();
                UpdateEpgHint();
            };
            _epgRefreshTimer.Start();
        }
        catch { }
    }

    // v45: EPG now/next into live list rows (real data only, blank when unmatched)
    private void RefreshChannelEpgNow()
    {
        try
        {
            if (!_epgService.HasData) { UpdateEpgHint(); return; }
            var now = DateTimeOffset.Now;
            var progs = _epgService.QueryPrograms(now.AddHours(-6), now.AddHours(6));
            var byId = new Dictionary<string, ChannelItem>(StringComparer.OrdinalIgnoreCase);
            var byName = new Dictionary<string, ChannelItem>(StringComparer.OrdinalIgnoreCase);
            foreach (var ch in _allChannels)
            {
                if (!string.IsNullOrWhiteSpace(ch.TvgId)) byId.TryAdd(ch.TvgId.Trim(), ch);
                byName.TryAdd(ch.Name, ch);
                if (!string.IsNullOrWhiteSpace(ch.TvgName)) byName.TryAdd(ch.TvgName.Trim(), ch);
                string nk = NormalizeChannelKey(ch.Name); if (nk.Length > 0) byName.TryAdd(nk, ch);
            }
            foreach (var ch in _allChannels) { ch.EpgNow = ""; ch.EpgNext = ""; ch.EpgProgress = 0; }
            // v53: collect airing + earliest upcoming programme per channel, then apply
            var airing = new Dictionary<ChannelItem, BuluskyTV.Windows.Services.XmltvProgram>();
            var upcoming = new Dictionary<ChannelItem, BuluskyTV.Windows.Services.XmltvProgram>();
            foreach (var prog in progs)
            {
                ChannelItem? ch = null;
                if (!byId.TryGetValue(prog.ChannelId, out ch))
                {
                    string dn = _epgService.ChannelDisplayName(prog.ChannelId);
                    if (dn.Length > 0) byName.TryGetValue(dn, out ch);
                    if (ch == null) byName.TryGetValue(prog.ChannelId, out ch);
                    if (ch == null && dn.Length > 0) byName.TryGetValue(NormalizeChannelKey(dn), out ch);
                }
                if (ch == null || IsChannelProtected(ch)) continue;
                if (prog.IsAiring(now))
                {
                    if (!airing.ContainsKey(ch)) airing[ch] = prog;
                }
                else if (prog.Start > now)
                {
                    if (!upcoming.TryGetValue(ch, out var cur) || prog.Start < cur.Start) upcoming[ch] = prog;
                }
            }
            foreach (var kv in airing)
            {
                var prog = kv.Value;
                kv.Key.EpgNow = $"正在播 {prog.Title} {prog.Start.LocalDateTime:HH:mm}-{prog.Stop.LocalDateTime:HH:mm}";
                double total = (prog.Stop - prog.Start).TotalSeconds;
                kv.Key.EpgProgress = total > 0 ? Math.Clamp((now - prog.Start).TotalSeconds / total, 0, 1) : 0;
            }
            foreach (var kv in upcoming)
            {
                var prog = kv.Value;
                kv.Key.EpgNext = $"接下来 {prog.Start.LocalDateTime:HH:mm} {prog.Title}";
            }
            RefreshChannelList(ChannelSearchBox?.Text ?? "");
            if (_liveFocusActive) { RebuildLiveFocusOverlay(); UpdateLiveFocusInfo(); } // v56
            if (_currentChannel != null) UpdateLiveTitleInfo(_currentChannel);
            UpdateEpgHint();
        }
        catch { }
    }

    private async void OnSaveEpgUrlInlineClicked(object sender, RoutedEventArgs e)
    {
        // v63: EPG box sits right under the subscription import row.
        if (EpgUrlBox != null && EpgUrlBoxInline != null) EpgUrlBox.Text = EpgUrlBoxInline.Text;
        OnSaveEpgUrlClicked(sender, e);
    }

    private void SyncEpgBoxes()
    {
        try
        {
            string val = _settings.EpgUrl ?? "";
            if (EpgUrlBox != null && EpgUrlBox.Text != val) EpgUrlBox.Text = val;
            if (EpgUrlBoxInline != null && EpgUrlBoxInline.Text != val) EpgUrlBoxInline.Text = val;
            if (EpgStatusTextInline != null && EpgStatusText != null)
                EpgStatusTextInline.Text = EpgStatusText.Text;
        }
        catch { }
    }

    private async void OnSaveEpgUrlClicked(object sender, RoutedEventArgs e)
    {
        _settings.EpgUrl = EpgUrlBox?.Text?.Trim() ?? "";
        SaveSettingsToDisk();
        if (_settings.EpgUrl.Length == 0 && _discoveredEpgUrl.Length == 0)
        {
            if (EpgStatusText != null) EpgStatusText.Text = "未填写 EPG 地址，订阅里也没有 x-tvg-url，暂无节目单数据。";
            return;
        }
        if (EpgStatusText != null) EpgStatusText.Text = "正在加载节目单…";
        await EnsureEpgLoadedAsync(force: true);
    }

    // v61: import a local XMLTV file (.xml/.xml.gz) as the EPG source.
    private async void OnImportEpgFileClicked(object sender, RoutedEventArgs e)
    {
        try
        {
            var picker = new global::Windows.Storage.Pickers.FileOpenPicker();
            var hwnd = WinRT.Interop.WindowNative.GetWindowHandle(this);
            WinRT.Interop.InitializeWithWindow.Initialize(picker, hwnd);
            picker.FileTypeFilter.Add(".xml");
            picker.FileTypeFilter.Add(".gz");
            var file = await picker.PickSingleFileAsync();
            if (file == null) return;
            _settings.EpgUrl = file.Path;
            if (EpgUrlBox != null) EpgUrlBox.Text = file.Path;
            SaveSettingsToDisk();
            if (EpgStatusText != null) EpgStatusText.Text = "正在加载本地节目单…";
            await EnsureEpgLoadedAsync(force: true);
        }
        catch (Exception ex)
        {
            if (EpgStatusText != null) EpgStatusText.Text = "导入节目单失败：" + SanitizeUiText(ex.Message);
        }
    }

    // v61: category capsules scroll with arrows / mouse wheel.
    private void ScrollCategoryStrip(double delta)
    {
        try
        {
            var sv = FindDescendants<ScrollViewer>(ChannelCategoryListView).FirstOrDefault();
            sv?.ChangeView(Math.Max(0, sv.HorizontalOffset + delta), null, null, false);
        }
        catch { }
    }
    private void OnCategoryScrollLeftClicked(object sender, RoutedEventArgs e) => ScrollCategoryStrip(-220);
    private void OnCategoryScrollRightClicked(object sender, RoutedEventArgs e) => ScrollCategoryStrip(220);

    private async void OnAskEpgClicked(object sender, RoutedEventArgs e)
    {
        string question = ChannelSearchBox?.Text?.Trim() ?? "";
        if (question.Length == 0)
        {
            if (SearchStatusText != null)
                SearchStatusText.Text = "先在顶部搜索框输入问题，如「今晚有什么球赛」「八点哪个台演电视剧」「现在播什么」，再点问节目单。";
            ChannelSearchBox?.Focus(FocusState.Programmatic);
            return;
        }
        await AskEpgAsync(question);
    }

    private async Task AskEpgAsync(string question)
    {
        if (EpgAskPanel != null) EpgAskPanel.Visibility = Visibility.Visible;
        if (EpgAskAnswerText != null) EpgAskAnswerText.Text = "正在查本地节目单…";
        if (EpgAskList != null) EpgAskList.ItemsSource = new List<EpgAskItem>();
        await EnsureEpgLoadedAsync();
        if (!_epgService.HasData)
        {
            string msg = "还没有节目单数据，无法回答（不会编节目）。请先到 设置 → 订阅与节目单 → EPG 填写 XMLTV 节目单地址并加载；如果订阅源带 x-tvg-url，刷新订阅后会自动拉取。";
            if (EpgAskAnswerText != null) EpgAskAnswerText.Text = msg;
            if (SearchStatusText != null) SearchStatusText.Text = msg;
            return;
        }
        var (from, to, windowLabel) = ParseEpgTimeWindow(question);
        var keywords = ExtractEpgKeywords(question);
        var candidates = QueryEpgCandidates(from, to, keywords, max: 60);
        if (candidates.Count == 0 && keywords.Count > 0)
            candidates = QueryEpgCandidates(from, to, new List<string>(), max: 60);
        if (EpgAskList != null) EpgAskList.ItemsSource = candidates;
        string ruleAnswer = candidates.Count == 0
            ? $"{windowLabel}在节目单里没查到节目（节目单可能只覆盖部分频道/日期），换个时间或先更新节目单。"
            : $"{windowLabel}共查到 {candidates.Count} 条相关节目（本地节目单真实数据），点击任意一条跳到对应频道。";
        if (EpgAskAnswerText != null) EpgAskAnswerText.Text = ruleAnswer;
        if (SearchStatusText != null) SearchStatusText.Text = ruleAnswer;
        // AI 增强：理解问题 + 基于候选节目组织回答；只发节目/频道标题与时间。
        if (candidates.Count > 0 && AiReady(out _))
        {
            if (EpgAskAnswerText != null) EpgAskAnswerText.Text = ruleAnswer + " AI 正在整理回答…";
            var lines = candidates.Take(40).Select(c => c.Display).ToList();
            string system = "你是播放器节目单助手。只能根据给出的节目清单回答，不要编造清单外节目。用简体中文简短回答，推荐最符合问题的几条并说明时间与频道。";
            string user = $"问题：{question}\n\n【{windowLabel}节目清单】\n{string.Join("\n", lines)}";
            var result = await BuluskyTV.Windows.Services.AiService.ChatAsync(
                CurrentAiConfig(), system, user, maxTokens: 500, timeoutSeconds: 45);
            if (EpgAskAnswerText != null)
                EpgAskAnswerText.Text = result.Ok
                    ? result.Text + "\n（下方为本地节目单真实结果，点击跳频道）"
                    : ruleAnswer + "（AI 整理失败：" + result.Message + "）";
        }
    }

    private List<EpgAskItem> QueryEpgCandidates(DateTimeOffset from, DateTimeOffset to, List<string> keywords, int max)
    {
        var channelByTvgId = new Dictionary<string, ChannelItem>(StringComparer.OrdinalIgnoreCase);
        var channelByName = new Dictionary<string, ChannelItem>(StringComparer.OrdinalIgnoreCase);
        foreach (var ch in FilterProtectedChannels(_allChannels))
        {
            if (!string.IsNullOrWhiteSpace(ch.TvgId) && !channelByTvgId.ContainsKey(ch.TvgId.Trim()))
                channelByTvgId[ch.TvgId.Trim()] = ch;
            if (!channelByName.ContainsKey(ch.Name)) channelByName[ch.Name] = ch;
            if (!string.IsNullOrWhiteSpace(ch.TvgName) && !channelByName.ContainsKey(ch.TvgName.Trim())) channelByName[ch.TvgName.Trim()] = ch;
            string nk = NormalizeChannelKey(ch.Name);
            if (nk.Length > 0 && !channelByName.ContainsKey(nk)) channelByName[nk] = ch;
            string tk = NormalizeChannelKey(ch.TvgName ?? "");
            if (tk.Length > 0 && !channelByName.ContainsKey(tk)) channelByName[tk] = ch;
        }
        var items = new List<EpgAskItem>();
        foreach (var prog in _epgService.QueryPrograms(from, to))
        {
            ChannelItem? channel = null;
            if (!channelByTvgId.TryGetValue(prog.ChannelId, out channel))
            {
                string displayName = _epgService.ChannelDisplayName(prog.ChannelId);
                if (displayName.Length > 0) channelByName.TryGetValue(displayName, out channel);
                if (channel == null) channelByName.TryGetValue(prog.ChannelId, out channel);
                if (channel == null && displayName.Length > 0) channelByName.TryGetValue(NormalizeChannelKey(displayName), out channel);
                if (channel == null) channelByName.TryGetValue(NormalizeChannelKey(prog.ChannelId), out channel);
            }
            if (channel == null || IsChannelProtected(channel)) continue;
            if (keywords.Count > 0)
            {
                string hay = prog.Title + " " + prog.Description + " " + channel.Name + " " + channel.Group;
                if (!keywords.Any(k => hay.Contains(k, StringComparison.OrdinalIgnoreCase))) continue;
            }
            string time = prog.Start.LocalDateTime.ToString("MM-dd HH:mm") + "-" + prog.Stop.LocalDateTime.ToString("HH:mm");
            string airing = prog.IsAiring(DateTimeOffset.Now) ? " · 正在播" : "";
            items.Add(new EpgAskItem
            {
                Display = $"{time}  {channel.Name}  《{prog.Title}》{airing}",
                Channel = channel,
            });
            if (items.Count >= max) break;
        }
        return items;
    }

    private static (DateTimeOffset from, DateTimeOffset to, string label) ParseEpgTimeWindow(string q)
    {
        DateTime today = DateTime.Today;
        DateTimeOffset At(int dayOffset, int hour) =>
            new DateTimeOffset(today.AddDays(dayOffset).AddHours(hour), TimeZoneInfo.Local.GetUtcOffset(today));
        var hourMatch = Regex.Match(q, @"(\d{1,2})\s*点");
        string[] cnHours = { "零", "一", "二", "三", "四", "五", "六", "七", "八", "九", "十", "十一", "十二" };
        int? hour = null;
        if (hourMatch.Success && int.TryParse(hourMatch.Groups[1].Value, out int h) && h >= 0 && h <= 23) hour = h;
        else
        {
            for (int i = cnHours.Length - 1; i >= 1; i--)
            {
                if (q.Contains(cnHours[i] + "点")) { hour = i; break; }
            }
        }
        int dayOffset = q.Contains("明天") ? 1 : 0;
        string dayLabel = dayOffset == 1 ? "明天" : "今天";
        if (hour.HasValue)
        {
            int hh = hour.Value;
            if (ContainsAny(q, "晚上", "今晚", "夜里") && hh < 12) hh += 12;
            if (q.Contains("下午") && hh < 12) hh += 12;
            return (At(dayOffset, hh), At(dayOffset, hh).AddHours(2), $"{dayLabel}{hh}点前后");
        }
        if (q.Contains("今晚") || q.Contains("晚上")) return (At(0, 18), At(1, 0), "今晚");
        if (q.Contains("明晚")) return (At(1, 18), At(2, 0), "明晚");
        if (q.Contains("下午")) return (At(dayOffset, 12), At(dayOffset, 18), dayLabel + "下午");
        if (q.Contains("上午") || q.Contains("早上")) return (At(dayOffset, 6), At(dayOffset, 12), dayLabel + "上午");
        if (q.Contains("中午")) return (At(dayOffset, 11), At(dayOffset, 14), dayLabel + "中午");
        if (q.Contains("明天")) return (At(1, 0), At(2, 0), "明天");
        // 默认：现在正在播 + 接下来 3 小时
        var now = DateTimeOffset.Now;
        return (now.AddMinutes(-5), now.AddHours(3), "现在及接下来3小时");
    }

    private static List<string> ExtractEpgKeywords(string q)
    {
        var map = new (string[] triggers, string[] keywords)[]
        {
            (new[] { "球赛", "足球", "英超", "西甲", "欧冠", "世界杯" }, new[] { "足球", "英超", "西甲", "欧冠", "世界杯", "体育" }),
            (new[] { "篮球", "NBA", "CBA" }, new[] { "篮球", "NBA", "CBA", "体育" }),
            (new[] { "体育", "比赛", "赛事" }, new[] { "体育", "比赛", "赛事", "足球", "篮球" }),
            (new[] { "电影", "大片" }, new[] { "电影", "影院", "大片" }),
            (new[] { "电视剧", "连续剧", "剧" }, new[] { "电视剧", "剧场", "连续剧" }),
            (new[] { "新闻" }, new[] { "新闻", "资讯" }),
            (new[] { "少儿", "动画", "卡通", "儿童" }, new[] { "少儿", "动画", "卡通", "儿童" }),
            (new[] { "综艺" }, new[] { "综艺" }),
            (new[] { "纪录", "纪录片" }, new[] { "纪录", "纪实" }),
            (new[] { "音乐", "演唱会" }, new[] { "音乐", "演唱会", "歌曲" }),
            (new[] { "财经", "股票" }, new[] { "财经", "股票", "经济" }),
        };
        var result = new List<string>();
        foreach (var (triggers, keywords) in map)
        {
            if (triggers.Any(t => q.Contains(t, StringComparison.OrdinalIgnoreCase)))
                result.AddRange(keywords);
        }
        if (result.Count == 0)
        {
            string cleaned = Regex.Replace(q, "(今晚|明天|明晚|下午|上午|早上|中午|晚上|现在|正在|有什么|哪个台|哪個台|播什么|演什么|节目单|节目|请问|帮我|查一下|看看|的|吗|呢|啊)", "");
            cleaned = Regex.Replace(cleaned, @"\d{1,2}点|[一二三四五六七八九十]+点", "").Trim();
            if (cleaned.Length >= 2) result.Add(cleaned);
        }
        return result.Distinct(StringComparer.OrdinalIgnoreCase).ToList();
    }

    private void OnEpgAskItemClicked(object sender, ItemClickEventArgs e)
    {
        if (e.ClickedItem is EpgAskItem item && item.Channel != null)
        {
            OnCloseSearchClicked(sender, e);
            PlayChannel(item.Channel);
            AiFeatureToast($"已跳到频道：{item.Channel.Name}");
        }
    }


    // ================= 3. 字幕翻译 =================
    // 外挂字幕（.srt/.vtt/.ass）解析后分批只发字幕文本给 AI 译成中文，
    // 结果按源文件 SHA256 缓存本地双语 .srt，再以 LibVLC slave 挂载显示（真显示路径）。
    // 无外挂字幕先选文件；无 AI 明说去配置（翻译必须有模型，不假装本地能译）。
    private sealed class SubtitleCueItem
    {
        public TimeSpan Start;
        public TimeSpan End;
        public string Text = "";
        public string Translated = "";
    }

    private async void OnTranslateSubtitleClicked(object sender, RoutedEventArgs e)
    {
        if (_subtitleTranslateCts != null) { _subtitleTranslateCts.Cancel(); return; }
        if (!AiReady(out string reason))
        {
            AiFeatureToast("字幕翻译需要 AI 模型：" + reason);
            if (SubtitleTranslateStatusText != null) SubtitleTranslateStatusText.Text = "字幕翻译需要 AI 模型：" + reason;
            GoToAiSettings();
            if (AiStatusText != null) AiStatusText.Text = reason;
            return;
        }
        string? path = _externalSubtitlePath;
        if (string.IsNullOrWhiteSpace(path) || !File.Exists(path))
        {
            AiFeatureToast("尚未加载外挂字幕，请先选择字幕文件（.srt/.ass/.vtt）");
            path = await PickSubtitleFileAsync();
            if (path == null)
            {
                if (SubtitleTranslateStatusText != null) SubtitleTranslateStatusText.Text = "未选择字幕文件，翻译已取消。先加载外挂字幕再点翻译。";
                return;
            }
            _externalSubtitlePath = path;
        }
        await TranslateSubtitleAsync(path);
    }

    private async Task<string?> PickSubtitleFileAsync()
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
            return file?.Path;
        }
        catch { return null; }
    }

    private async Task TranslateSubtitleAsync(string path)
    {
        if (this.Content?.XamlRoot == null) return;
        List<SubtitleCueItem> cues;
        string cachePath;
        try
        {
            byte[] bytes = await File.ReadAllBytesAsync(path);
            string hash = Convert.ToHexString(SHA256.HashData(bytes)).ToLowerInvariant();
            string cacheDir = Path.Combine(_dataDir, "subtitle-cache");
            Directory.CreateDirectory(cacheDir);
            cachePath = Path.Combine(cacheDir, hash + ".zh-bilingual.srt");
            if (File.Exists(cachePath))
            {
                ApplyTranslatedSubtitle(cachePath, "已使用本地缓存的双语字幕（不重复花钱）");
                return;
            }
            string content = DecodeSubtitleText(bytes);
            cues = ParseSubtitleCues(content, Path.GetExtension(path).ToLowerInvariant());
        }
        catch (Exception ex)
        {
            AiFeatureToast("读取字幕文件失败：" + SanitizeUiText(ex.Message));
            return;
        }
        if (cues.Count == 0)
        {
            AiFeatureToast("没解析出字幕条目：确认文件是 .srt/.vtt/.ass 且有时间轴。");
            if (SubtitleTranslateStatusText != null) SubtitleTranslateStatusText.Text = "没解析出字幕条目，未发送任何内容。";
            return;
        }
        var progressText = new TextBlock { Text = $"共 {cues.Count} 条字幕，准备翻译…", TextWrapping = TextWrapping.Wrap };
        var dlg = new ContentDialog
        {
            Title = "AI 翻译字幕",
            Content = progressText,
            PrimaryButtonText = "取消翻译",
            XamlRoot = this.Content.XamlRoot,
        };
        _subtitleTranslateCts = new CancellationTokenSource();
        var cts = _subtitleTranslateCts;
        dlg.PrimaryButtonClick += (_, args) => { args.Cancel = true; cts.Cancel(); };
        var showTask = dlg.ShowAsync();
        int done = 0;
        string? failReason = null;
        try
        {
            const int batchSize = 40;
            for (int i = 0; i < cues.Count; i += batchSize)
            {
                cts.Token.ThrowIfCancellationRequested();
                var batch = cues.Skip(i).Take(batchSize).ToList();
                string system = "你是字幕翻译。把每行字幕译成简体中文，保持行数与编号不变，格式严格为「编号|译文」，每行一条，不要解释、不要合并行。专有名词可保留原文。";
                string user = string.Join("\n", batch.Select((c, idx) => $"{idx + 1}|{c.Text.Replace("\n", " ")}"));
                var result = await BuluskyTV.Windows.Services.AiService.ChatAsync(
                    CurrentAiConfig(), system, user, maxTokens: 3000, timeoutSeconds: 120, cts.Token);
                if (!result.Ok) { failReason = result.Message; break; }
                var translated = ParseTranslatedLines(result.Text, batch.Count);
                if (translated == null) { failReason = "AI 返回格式不对（行数对不上），已停止，未写入缓存。换个模型再试。"; break; }
                for (int j = 0; j < batch.Count; j++) batch[j].Translated = translated[j];
                done += batch.Count;
                progressText.Text = $"翻译进度 {done}/{cues.Count} 条（只发送字幕文本）…";
                if (SubtitleTranslateStatusText != null) SubtitleTranslateStatusText.Text = progressText.Text;
            }
            if (failReason == null)
            {
                var sb = new StringBuilder();
                for (int i = 0; i < cues.Count; i++)
                {
                    sb.AppendLine((i + 1).ToString());
                    sb.AppendLine($"{FormatSrtTime(cues[i].Start)} --> {FormatSrtTime(cues[i].End)}");
                    sb.AppendLine(cues[i].Text);
                    if (cues[i].Translated.Length > 0 && cues[i].Translated != cues[i].Text)
                        sb.AppendLine(cues[i].Translated);
                    sb.AppendLine();
                }
                await File.WriteAllTextAsync(cachePath, sb.ToString(), new UTF8Encoding(false));
            }
        }
        catch (OperationCanceledException)
        {
            failReason = "已取消翻译，未写入缓存（已译部分不保存，下次重新翻译）。";
        }
        finally
        {
            dlg.Hide();
            _subtitleTranslateCts.Dispose();
            _subtitleTranslateCts = null;
        }
        await showTask;
        if (failReason != null)
        {
            AiFeatureToast("字幕翻译失败：" + failReason);
            if (SubtitleTranslateStatusText != null) SubtitleTranslateStatusText.Text = "字幕翻译失败：" + failReason;
            return;
        }
        ApplyTranslatedSubtitle(cachePath, $"双语字幕已生成并挂载（{cues.Count} 条，已缓存本地）");
    }

    private void ApplyTranslatedSubtitle(string srtPath, string message)
    {
        if (_vlcPlayer == null)
        {
            AiFeatureToast(message + "。但当前播放器未初始化，先播放影片后字幕会自动挂载需重新点翻译（走缓存不花钱）。");
            if (SubtitleTranslateStatusText != null) SubtitleTranslateStatusText.Text = message + "（播放器未初始化，未挂载）";
            return;
        }
        try
        {
            _vlcPlayer.AddSlave(LibVLCSharp.Shared.MediaSlaveType.Subtitle, new Uri(srtPath).AbsoluteUri, true);
            if (CapSubtitleText != null) CapSubtitleText.Text = "字幕: 双语(中)";
            SetTrackSelectorVisible(false);
            AiFeatureToast(message);
            if (SubtitleTranslateStatusText != null) SubtitleTranslateStatusText.Text = message;
        }
        catch (Exception ex)
        {
            AiFeatureToast("双语字幕挂载失败：" + SanitizeUiText(ex.Message));
        }
    }

    private static string DecodeSubtitleText(byte[] bytes)
    {
        using var ms = new MemoryStream(bytes);
        using var reader = new StreamReader(ms, Encoding.UTF8, detectEncodingFromByteOrderMarks: true);
        string text = reader.ReadToEnd();
        int replacements = text.Count(ch => ch == '�');
        if (replacements > 20)
        {
            try
            {
                string gb = Encoding.GetEncoding("GB18030").GetString(bytes);
                if (gb.Count(ch => ch == '�') < replacements) return gb;
            }
            catch { /* 无 GB18030 代码页时保持 UTF-8 结果 */ }
        }
        return text;
    }

    private static List<SubtitleCueItem> ParseSubtitleCues(string content, string ext)
    {
        var cues = new List<SubtitleCueItem>();
        if (ext == ".ass" || ext == ".ssa")
        {
            foreach (string raw in content.Split('\n'))
            {
                string line = raw.Trim();
                if (!line.StartsWith("Dialogue:", StringComparison.OrdinalIgnoreCase)) continue;
                string[] parts = line["Dialogue:".Length..].Split(',', 10);
                if (parts.Length < 10) continue;
                if (!TryParseAssTime(parts[1].Trim(), out var start) || !TryParseAssTime(parts[2].Trim(), out var end)) continue;
                string text = Regex.Replace(parts[9], @"\{[^}]*\}", "").Replace("\\N", "\n").Replace("\\n", "\n").Trim();
                if (text.Length > 0) cues.Add(new SubtitleCueItem { Start = start, End = end, Text = text });
            }
            return cues;
        }
        // srt / vtt
        string normalized = content.Replace("\r\n", "\n").Replace("\r", "\n");
        foreach (string block in Regex.Split(normalized, @"\n\s*\n"))
        {
            var lines = block.Split('\n').Select(l => l.Trim()).Where(l => l.Length > 0).ToList();
            int timeIdx = lines.FindIndex(l => l.Contains("-->"));
            if (timeIdx < 0) continue;
            var m = Regex.Match(lines[timeIdx], @"(\d{1,2}:\d{2}:\d{2}[.,]\d{1,3}|\d{1,2}:\d{2}[.,]\d{1,3})\s*-->\s*(\d{1,2}:\d{2}:\d{2}[.,]\d{1,3}|\d{1,2}:\d{2}[.,]\d{1,3})");
            if (!m.Success) continue;
            if (!TryParseSrtTime(m.Groups[1].Value, out var start) || !TryParseSrtTime(m.Groups[2].Value, out var end)) continue;
            string text = string.Join("\n", lines.Skip(timeIdx + 1));
            text = Regex.Replace(text, "<[^>]+>", "").Trim();
            if (text.Length > 0) cues.Add(new SubtitleCueItem { Start = start, End = end, Text = text });
        }
        return cues;
    }

    private static bool TryParseSrtTime(string raw, out TimeSpan ts)
    {
        ts = default;
        string s = raw.Replace(',', '.');
        string[] parts = s.Split(':');
        try
        {
            if (parts.Length == 3)
            {
                ts = new TimeSpan(0, int.Parse(parts[0]), int.Parse(parts[1]), 0)
                     + TimeSpan.FromSeconds(double.Parse(parts[2], System.Globalization.CultureInfo.InvariantCulture));
                return true;
            }
            if (parts.Length == 2)
            {
                ts = new TimeSpan(0, 0, int.Parse(parts[0]), 0)
                     + TimeSpan.FromSeconds(double.Parse(parts[1], System.Globalization.CultureInfo.InvariantCulture));
                return true;
            }
        }
        catch { }
        return false;
    }

    private static bool TryParseAssTime(string raw, out TimeSpan ts)
    {
        ts = default;
        string[] parts = raw.Split(':');
        if (parts.Length != 3) return false;
        try
        {
            ts = new TimeSpan(0, int.Parse(parts[0]), int.Parse(parts[1]), 0)
                 + TimeSpan.FromSeconds(double.Parse(parts[2], System.Globalization.CultureInfo.InvariantCulture));
            return true;
        }
        catch { return false; }
    }

    private static string FormatSrtTime(TimeSpan ts) =>
        $"{(int)ts.TotalHours:00}:{ts.Minutes:00}:{ts.Seconds:00},{ts.Milliseconds:000}";

    private static List<string>? ParseTranslatedLines(string text, int expected)
    {
        var map = new Dictionary<int, string>();
        foreach (string raw in text.Split('\n'))
        {
            string line = raw.Trim();
            var m = Regex.Match(line, @"^(\d+)\s*[|｜]\s*(.*)$");
            if (m.Success && int.TryParse(m.Groups[1].Value, out int idx))
                map[idx] = m.Groups[2].Value.Trim();
        }
        if (map.Count < expected) return null;
        var list = new List<string>();
        for (int i = 1; i <= expected; i++)
        {
            if (!map.TryGetValue(i, out string? v)) return null;
            list.Add(v);
        }
        return list;
    }


    // ================= 4. 智能分类整理 =================
    // 规则归类 + 同名归一化合并多线路；规则认不出的配 AI 时批量问 AI（只发频道名）。
    // 先预览（改多少/合并多少）确认后应用并持久化（organized 标记 + 分组覆盖表，刷新订阅后自动再应用）；
    // 可撤销恢复原分类。受保护频道不发 AI、不改组、不合并，隐藏状态不动。
    private static readonly string[] OrganizeCategories =
        { "央视", "卫视", "地方", "体育", "电影", "电视剧", "少儿", "新闻", "综艺", "纪录", "音乐", "海外", "其他" };

    private static string NormalizeChannelKey(string name)
    {
        string s = (name ?? "").Trim().ToUpperInvariant();
        s = Regex.Replace(s, @"[\[\(（【][^\]\)）】]*[\]\)）】]", "");
        s = Regex.Replace(s, @"(?i)(4K|UHD|2160P?|2K|1440P?|1080P?|FHD|720P?|HD|SD|HEVC|H\.?265|H\.?264|IPV6|IPV4|高清|标清|超清|蓝光|线路\s*\d*|备用\s*\d*|备份|测试)", "");
        s = Regex.Replace(s, @"[\s\-_·•|/\\:：]+", "");
        return s;
    }

    private static string ClassifyChannelRule(string name, string group)
    {
        string n = name ?? "";
        string g = group ?? "";
        string hay = n + " " + g;
        if (Regex.IsMatch(hay, @"(?i)(CCTV[\-\s]*5\+?|CCTV[\-\s]*16|体育|足球|篮球|NBA|CBA|英超|西甲|欧冠|世界杯|高尔夫|网球|F1|赛车|ESPN|五星体育|劲爆体育)")) return "体育";
        if (Regex.IsMatch(hay, @"(?i)(少儿|卡通|动漫|动画|卡酷|炫动|嘉佳|金鹰卡通|哈哈|CCTV[\-\s]*14|DISNEY|NICKELODEON|CARTOON)")) return "少儿";
        if (Regex.IsMatch(hay, @"(?i)(新闻|资讯|财经|第一财经|CCTV[\-\s]*13|CGTN|CNN|BBC|凤凰资讯)")) return "新闻";
        if (Regex.IsMatch(hay, @"(?i)(纪录|纪实|探索|地理|DISCOVERY|NATGEO|国家地理|CCTV[\-\s]*9|CCTV[\-\s]*10)")) return "纪录";
        if (Regex.IsMatch(hay, @"(?i)(音乐|戏曲|曲艺|相声|MTV|CCTV[\-\s]*15)")) return "音乐";
        if (Regex.IsMatch(hay, @"(?i)(电视剧|剧场|剧集|连续剧|CCTV[\-\s]*8)")) return "电视剧";
        if (Regex.IsMatch(hay, @"(?i)(CHC|电影|影院|影视|影迷|大片|家庭影院|动作电影|CCTV[\-\s]*6|HBO|CINEMAX)")) return "电影";
        if (Regex.IsMatch(hay, @"(?i)(综艺|娱乐|CCTV[\-\s]*3)")) return "综艺";
        if (Regex.IsMatch(hay, @"(?i)(湖南卫视|浙江卫视|江苏卫视|东方卫视|北京卫视|深圳卫视|广东卫视|山东卫视|安徽卫视|湖北卫视|四川卫视|河南卫视|河北卫视|辽宁卫视|黑龙江卫视|吉林卫视|天津卫视|重庆卫视|贵州卫视|云南卫视|广西卫视|陕西卫视|山西卫视|江西卫视|福建东南卫视|东南卫视|宁夏卫视|青海卫视|甘肃卫视|内蒙古卫视|新疆卫视|西藏卫视|海南卫视|兵团卫视|厦门卫视|延边卫视|康巴卫视|三沙卫视|农林卫视|卫视)")) return "卫视";
        if (Regex.IsMatch(hay, @"(?i)(CCTV|CGTN|央视|中央)")) return "央视";
        if (Regex.IsMatch(hay, @"(?i)(港澳台|香港|澳门|台湾|TVB|VIU|HOY|RTHK|凤凰|翡翠|明珠|台视|中视|华视|民视|公视|三立|东森|中天|海外|国际|美国|英国|日本|韩国|KBS|SBS|MBC|NHK|ARIRANG)")) return "海外";
        if (Regex.IsMatch(hay, @"(北京|上海|广东|广州|深圳|天津|重庆|河北|山西|辽宁|吉林|黑龙江|江苏|浙江|安徽|福建|江西|山东|河南|湖北|湖南|海南|四川|贵州|云南|陕西|甘肃|青海|台湾|内蒙古|广西|西藏|宁夏|新疆|成都|武汉|西安|南京|杭州|苏州|长沙|郑州|青岛|大连|宁波|厦门|昆明|合肥|福州|哈尔滨|长春|沈阳|济南|太原|石家庄|南昌|南宁|贵阳|兰州|海口|呼和浩特|乌鲁木齐|拉萨|银川|西宁|地方|都市|民生|公共|生活|科教|文旅|城市)")) return "地方";
        if (Regex.IsMatch(n, @"^[A-Za-z0-9\s\-_&+.]+$") && n.Any(char.IsLetter)) return "海外";
        return "其他";
    }

    private sealed class OrganizePlan
    {
        public List<ChannelItem> Result = new();
        public int Reclassified;
        public int MergedAway;
        public int UnknownCount;
        public int AiClassified;
        public Dictionary<string, string> Overrides = new(StringComparer.OrdinalIgnoreCase);
        public List<string> Examples = new();
    }

    private OrganizePlan BuildOrganizePlan(Dictionary<string, string>? aiGroups)
    {
        var plan = new OrganizePlan();
        var protectedChannels = _allChannels.Where(c => IsChannelProtected(c)).ToList();
        var normal = _allChannels.Where(c => !IsChannelProtected(c)).ToList();
        var byKey = new Dictionary<string, ChannelItem>(StringComparer.OrdinalIgnoreCase);
        foreach (var ch in normal)
        {
            string key = NormalizeChannelKey(ch.Name);
            if (key.Length == 0) key = ch.Name;
            string newGroup = ClassifyChannelRule(ch.Name, ch.Group);
            if (newGroup == "其他")
            {
                plan.UnknownCount++;
                if (aiGroups != null && aiGroups.TryGetValue(ch.Name, out string? aiGroup)
                    && OrganizeCategories.Contains(aiGroup) && aiGroup != "其他")
                {
                    newGroup = aiGroup;
                    plan.AiClassified++;
                }
                else if (_settings.ChannelGroupOverrides.TryGetValue(ch.Name, out string? saved)
                         && OrganizeCategories.Contains(saved))
                {
                    newGroup = saved;
                }
            }
            if (byKey.TryGetValue(key, out var existing))
            {
                plan.MergedAway++;
                foreach (var route in ch.Routes)
                {
                    if (!existing.Routes.Any(r => RouteIdentity(r) == RouteIdentity(route)))
                        existing.Routes.Add(route);
                }
                if (plan.Examples.Count < 8)
                    plan.Examples.Add($"合并「{ch.Name}」→「{existing.Name}」多线路（现 {existing.Routes.Count} 条）");
                plan.Overrides[ch.Name] = existing.Group;
                continue;
            }
            var copy = new ChannelItem
            {
                CanonicalKey = ch.CanonicalKey,
                Name = ch.Name,
                Group = newGroup,
                QualityBadge = ch.QualityBadge,
                IsPrivacy = ch.IsPrivacy,
                TvgId = ch.TvgId,
                TvgName = ch.TvgName,
                LogoUrl = ch.LogoUrl,
                Routes = new List<RouteItem>(ch.Routes),
            };
            byKey[key] = copy;
            plan.Result.Add(copy);
            plan.Overrides[ch.Name] = newGroup;
            if (!string.Equals(ch.Group, newGroup, StringComparison.Ordinal))
            {
                plan.Reclassified++;
                if (plan.Examples.Count < 8)
                    plan.Examples.Add($"「{ch.Name}」{ch.Group} → {newGroup}");
            }
        }
        plan.Result.AddRange(protectedChannels);
        return plan;
    }

    private async void OnOrganizeChannelsClicked(object sender, RoutedEventArgs e)
    {
        if (_allChannels.Count == 0)
        {
            AiFeatureToast("还没有频道，先导入订阅再整理。");
            return;
        }
        var plan = BuildOrganizePlan(null);
        string aiNote = AiReady(out _)
            ? (plan.UnknownCount > 0 ? $"其中 {plan.UnknownCount} 个规则认不出，确认后会先批量问 AI 归类（只发频道名）。" : "全部频道规则都能归类，不需要问 AI。")
            : $"其中 {plan.UnknownCount} 个规则认不出将归入「其他」（未配 AI；配 AI 后可自动归类）。";
        string preview =
            $"频道总数 {_allChannels.Count} → 整理后 {plan.Result.Count}（合并重复 {plan.MergedAway} 个为多线路）\n" +
            $"重新归类 {plan.Reclassified} 个。{aiNote}\n" +
            "受保护频道不参与整理、不发送给 AI，隐藏状态不动。\n\n示例：\n" +
            string.Join("\n", plan.Examples.Take(8));
        if (this.Content?.XamlRoot == null) return;
        var dlg = new ContentDialog
        {
            Title = "整理频道预览",
            Content = new ScrollViewer
            {
                MaxHeight = 420,
                Content = new TextBlock { Text = preview, TextWrapping = TextWrapping.Wrap },
            },
            PrimaryButtonText = "确认整理",
            CloseButtonText = "取消",
            DefaultButton = ContentDialogButton.Primary,
            XamlRoot = this.Content.XamlRoot,
        };
        if (await dlg.ShowAsync() != ContentDialogResult.Primary) return;
        // AI 归类未知频道
        if (plan.UnknownCount > 0 && AiReady(out _))
        {
            var unknownNames = _allChannels
                .Where(c => !IsChannelProtected(c) && ClassifyChannelRule(c.Name, c.Group) == "其他")
                .Select(c => c.Name).Distinct(StringComparer.OrdinalIgnoreCase).Take(240).ToList();
            var aiGroups = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);
            AiFeatureToast($"正在让 AI 归类 {unknownNames.Count} 个未知频道（只发频道名）…");
            for (int i = 0; i < unknownNames.Count; i += 80)
            {
                var chunk = unknownNames.Skip(i).Take(80).ToList();
                string system = "你是电视频道分类器。把每个频道名归入且仅归入这些分类之一：" + string.Join("、", OrganizeCategories) +
                                "。每行输出「频道名|分类」，频道名必须与输入原文一致，不要解释。认不出就归其他。";
                var result = await BuluskyTV.Windows.Services.AiService.ChatAsync(
                    CurrentAiConfig(), system, string.Join("\n", chunk), maxTokens: 2000, timeoutSeconds: 60);
                if (!result.Ok)
                {
                    AiFeatureToast("AI 归类失败（" + result.Message + "），未知频道先归入其他，规则整理照常应用。");
                    break;
                }
                foreach (string raw in result.Text.Split('\n'))
                {
                    var m = Regex.Match(raw.Trim(), @"^(.+?)\s*[|｜]\s*(.+)$");
                    if (m.Success) aiGroups[m.Groups[1].Value.Trim()] = m.Groups[2].Value.Trim();
                }
            }
            plan = BuildOrganizePlan(aiGroups);
        }
        ApplyOrganizePlan(plan, persist: true);
        AiFeatureToast($"整理完成：{plan.Result.Count} 个频道，合并 {plan.MergedAway} 个重复，重新归类 {plan.Reclassified} 个" +
                        (plan.AiClassified > 0 ? $"，AI 归类 {plan.AiClassified} 个" : "") + "。刷新订阅后自动保持，可撤销。");
    }

    private void ApplyOrganizePlan(OrganizePlan plan, bool persist)
    {
        _allChannels.Clear();
        foreach (var ch in plan.Result) _allChannels.Add(ch);
        if (persist)
        {
            _settings.ChannelOrganized = true;
            _settings.ChannelGroupOverrides = plan.Overrides;
            SaveSettingsToDisk();
        }
        RefreshChannelList(ChannelSearchBox?.Text ?? "");
        RefreshOrganizeStatus();
    }

    // 刷新订阅后自动再应用整理结果（不问 AI，用已存覆盖表）
    private void ApplySavedOrganizationIfEnabled()
    {
        if (!_settings.ChannelOrganized || _allChannels.Count == 0) return;
        var plan = BuildOrganizePlan(null);
        _allChannels.Clear();
        foreach (var ch in plan.Result) _allChannels.Add(ch);
    }

    private async void OnUndoOrganizeClicked(object sender, RoutedEventArgs e)
    {
        if (!_settings.ChannelOrganized)
        {
            AiFeatureToast("当前没有应用整理结果，无需撤销。");
            return;
        }
        if (_subscriptionSources.Count == 0)
        {
            AiFeatureToast("没有订阅源可重新加载，无法恢复原分类；重新导入订阅后整理标记会自动清除。");
            _settings.ChannelOrganized = false;
            _settings.ChannelGroupOverrides = new Dictionary<string, string>();
            SaveSettingsToDisk();
            RefreshOrganizeStatus();
            return;
        }
        _settings.ChannelOrganized = false;
        _settings.ChannelGroupOverrides = new Dictionary<string, string>();
        SaveSettingsToDisk();
        RefreshOrganizeStatus();
        AiFeatureToast("已撤销整理，正在按订阅原分类重新加载…");
        await ReloadAllSubscriptionsAsync();
        AiFeatureToast("已恢复订阅原分类。");
    }

    private void RefreshOrganizeStatus()
    {
        if (OrganizeStatusText == null) return;
        OrganizeStatusText.Text = _settings.ChannelOrganized
            ? $"整理已应用并持久化（覆盖 {_settings.ChannelGroupOverrides.Count} 个频道分组），刷新订阅后自动保持。点「撤销整理」恢复原分类。"
            : "尚未整理：规则归类（央视/卫视/地方/体育/电影/电视剧/少儿/新闻/综艺/纪录/音乐/海外）+ 重复频道合并多线路；认不出的配 AI 后批量归类。";
    }

    // ================= 5. 故障诊断 =================
    // 本地规则按错误日志/HTTP 状态/线路数给原因与建议；配 AI 时 AI 通俗解释补充。
    // 错误信息一律脱敏（隐藏地址/IP），发给 AI 的也只有脱敏后的诊断事实。
    private void OnDiagnoseClicked(object sender, RoutedEventArgs e) => ShowDiagnosisDialog();

    private void OnSwitchRouteClicked(object sender, RoutedEventArgs e)
    {
        AiFeatureToast(SwitchToNextRoute("已切换"));
    }

    private (string title, string body, string factsForAi) BuildDiagnosis()
    {
        string channelName = _currentChannel?.Name ?? "（未播放）";
        int routeCount = _currentChannel?.Routes.Count ?? 0;
        string logTail;
        lock (_vlcLogTail) logTail = string.Join("\n", _vlcLogTail.TakeLast(6));
        string sanitizedLog = Regex.Replace(logTail, @"https?://[^\s'""<>\]\)]+", "[已隐藏地址]");
        sanitizedLog = Regex.Replace(sanitizedLog, @"\b(?:\d{1,3}\.){3}\d{1,3}(?::\d+)?\b", "[已隐藏节点]");
        string lower = sanitizedLog.ToLowerInvariant();
        var causes = new List<string>();
        var httpMatch = Regex.Match(sanitizedLog, @"\b(401|403|404|407|429|500|502|503|504)\b");
        if (httpMatch.Success)
        {
            causes.Add(httpMatch.Groups[1].Value switch
            {
                "401" => "源返回 401 未授权：订阅可能过期，或该源需要账号/Token/特殊请求头（headers）。建议更新订阅链接。",
                "403" => "源返回 403 被拒绝：常见于防盗链（需要特定 User-Agent/Referer 请求头）或地区限制。建议换线路或更新订阅。",
                "404" => "源返回 404 不存在：这条线路地址已失效。建议切下一条线路或刷新订阅。",
                "429" => "源返回 429 请求太频繁：稍等几分钟再试，或切线路。",
                _ => $"源服务器返回 {httpMatch.Groups[1].Value} 错误：源站临时故障，稍后重试或切线路。",
            });
        }
        if (lower.Contains("timeout") || lower.Contains("timed out"))
            causes.Add("连接超时：源站无响应或你的网络到源站不通。建议切线路、检查网络/代理。");
        if (lower.Contains("connection refused") || lower.Contains("could not connect") || lower.Contains("failed to connect"))
            causes.Add("连接被拒绝/连不上：源站端口关闭或地址已变更。建议切线路或刷新订阅。");
        if (lower.Contains("name or service not known") || lower.Contains("no such host") || lower.Contains("dns"))
            causes.Add("域名解析失败：源域名失效或本地 DNS 异常。建议切线路、换 DNS 或刷新订阅。");
        if (lower.Contains("ssl") || lower.Contains("certificate") || lower.Contains("tls"))
            causes.Add("HTTPS 证书/加密握手失败：源站证书异常。建议切线路。");
        if (lower.Contains("codec") || lower.Contains("decoder") || lower.Contains("unsupported") || lower.Contains("format"))
            causes.Add("格式/编码不支持：该源编码当前解码方式处理不了。建议在设置里切换硬解/软解，或切线路。");
        if (lower.Contains("unauthorized") || lower.Contains("forbidden") || lower.Contains("authentication"))
            causes.Add("鉴权失败：源需要账号、Token 或特殊请求头。建议更新订阅或换源。");
        if (causes.Count == 0)
            causes.Add(logTail.Length == 0
                ? "暂无播放错误日志：先播放该频道等它失败后，再点诊断会更准确。"
                : "未匹配到明确错误类型，多数是源失效或网络波动。建议先切下一条线路，还不行就刷新订阅。");
        string routeInfo = routeCount == 0
            ? "当前频道没有线路数据。"
            : $"当前线路 {_currentRouteIndex + 1}/{routeCount}" + (routeCount > 1 ? "，可一键切下一条。" : "，只有 1 条线路，切不了，建议刷新订阅或换源。");
        string body = $"频道：{channelName}\n{routeInfo}\n\n可能原因与建议：\n" +
                      string.Join("\n", causes.Select((c, i) => $"{i + 1}. {c}")) +
                      (sanitizedLog.Length > 0 ? "\n\n最近错误日志（已脱敏）：\n" + sanitizedLog : "");
        string facts = $"频道名：{channelName}；线路 {_currentRouteIndex + 1}/{routeCount}；规则诊断：{string.Join("；", causes)}";
        return ("播放诊断", body, facts);
    }

    private async void ShowDiagnosisDialog()
    {
        if (this.Content?.XamlRoot == null) return;
        var (title, body, facts) = BuildDiagnosis();
        var bodyText = new TextBlock { Text = body, TextWrapping = TextWrapping.Wrap };
        var aiText = new TextBlock { Text = "", TextWrapping = TextWrapping.Wrap };
        var switchBtn = new Button { Content = "切下一条线路重试" };
        var aiBtn = new Button { Content = AiReady(out _) ? "AI 通俗解释" : "AI 通俗解释（未配置）" };
        var btnRow = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 10 };
        btnRow.Children.Add(switchBtn);
        btnRow.Children.Add(aiBtn);
        var panel = new StackPanel { Spacing = 12 };
        panel.Children.Add(new ScrollViewer { MaxHeight = 380, Content = bodyText });
        panel.Children.Add(btnRow);
        panel.Children.Add(aiText);
        var dlg = new ContentDialog
        {
            Title = title,
            Content = panel,
            CloseButtonText = "关闭",
            XamlRoot = this.Content.XamlRoot,
        };
        switchBtn.Click += (_, _) =>
        {
            string feedback = SwitchToNextRoute("已切换");
            AiFeatureToast(feedback);
            dlg.Hide();
        };
        aiBtn.Click += async (_, _) =>
        {
            if (!AiReady(out string reason))
            {
                aiText.Text = "AI 未配置：" + reason + "（上方规则诊断不依赖 AI，可直接照做）";
                return;
            }
            aiBtn.IsEnabled = false;
            aiText.Text = "AI 正在把诊断说成人话…（只发送脱敏诊断事实）";
            var result = await BuluskyTV.Windows.Services.AiService.ChatAsync(
                CurrentAiConfig(),
                "你是播放器故障助手。用简体中文通俗解释故障原因，并给用户能自己操作的分步建议，不要编造未给出的信息，不要提及任何地址。",
                facts, maxTokens: 500, timeoutSeconds: 45);
            aiText.Text = result.Ok ? "AI 解释：\n" + result.Text : "AI 解释失败：" + result.Message;
            aiBtn.IsEnabled = true;
        };
        await dlg.ShowAsync();
    }
}

using Avalonia;
using Avalonia.Controls;
using Avalonia.Input;
using Avalonia.Layout;
using Avalonia.Media;
using Avalonia.Threading;

namespace Bulusky.Linux;

/// <summary>Page builders: live wall, library poster wall + Hero, favorites,
/// search. Desktop layout: adaptive multi-column grids, left info rail.
/// Library scanning follows Android v20: cached wall first, background
/// incremental only when empty/incomplete/stale, batch merge never rolls
/// the count back, partial results are throttled to disk marked
/// incomplete, deletions only after a complete scan, manual refresh is
/// the only full rescan.</summary>
public partial class MainWindow
{
    private StackPanel? _searchResults;

    internal void BuildRail()
    {
        RailPanel.Children.Clear();
        switch (_page)
        {
            case "Live":
                RailPanel.Children.Add(Txt("直播分类", 15, bold: true, AccentFg()));
                foreach (var category in ChannelLogic.FixedCategories)
                {
                    var captured = category;
                    var button = Btn(category, () =>
                    {
                        _category = captured;
                        BuildRail();
                        BuildPage();
                    });
                    button.HorizontalAlignment = HorizontalAlignment.Stretch;
                    button.HorizontalContentAlignment = HorizontalAlignment.Left;
                    if (category == _category) button.Classes.Add("selected");
                    RailPanel.Children.Add(button);
                }
                InfoTitle.Text = _channels.Count > 0 ? "选择频道播放" : "还没有频道";
                InfoText.Text = _channels.Count > 0
                    ? "悬停频道可在左侧静音预览，点击全屏播放。同一频道的多条线路会自动合并。"
                    : "到「设置」添加订阅链接，支持 M3U、TXT、JSON 和 Xtream。";
                break;
            case "Library":
                RailPanel.Children.Add(Txt("影视来源", 15, bold: true, AccentFg()));
                var allButton = Btn("全部来源", () => { _mountFilter = ""; BuildRail(); BuildPage(); });
                allButton.HorizontalAlignment = HorizontalAlignment.Stretch;
                allButton.HorizontalContentAlignment = HorizontalAlignment.Left;
                if (_mountFilter.Length == 0) allButton.Classes.Add("selected");
                RailPanel.Children.Add(allButton);
                foreach (var mount in _settings.Mounts)
                {
                    var captured = mount.Name;
                    var label = mount.Enabled ? mount.Name : mount.Name + "（已停用）";
                    var button = Btn(label, () =>
                    {
                        _mountFilter = captured;
                        BuildRail();
                        BuildPage();
                    });
                    button.HorizontalAlignment = HorizontalAlignment.Stretch;
                    button.HorizontalContentAlignment = HorizontalAlignment.Left;
                    if (_mountFilter == captured) button.Classes.Add("selected");
                    RailPanel.Children.Add(button);
                }
                var refresh = Btn(_isScanning ? "正在扫描…" : "刷新扫描（全量）",
                    () => _ = RefreshLibraryAsync(fullRefresh: true));
                refresh.HorizontalAlignment = HorizontalAlignment.Stretch;
                refresh.HorizontalContentAlignment = HorizontalAlignment.Left;
                RailPanel.Children.Add(refresh);
                if (_isScanning)
                {
                    var cancel = Btn("取消扫描", CancelLibraryScan);
                    cancel.HorizontalAlignment = HorizontalAlignment.Stretch;
                    cancel.HorizontalContentAlignment = HorizontalAlignment.Left;
                    RailPanel.Children.Add(cancel);
                }
                var manage = Btn("管理挂载", () => ShowPage("Settings"));
                manage.HorizontalAlignment = HorizontalAlignment.Stretch;
                manage.HorizontalContentAlignment = HorizontalAlignment.Left;
                RailPanel.Children.Add(manage);
                InfoTitle.Text = "你的影视库";
                InfoText.Text = LibraryStatusLine() +
                    "\n海报和简介只来自你挂载的来源（NFO 优先），没有内置内容，也不会编造评分。";
                break;
            case "Favorites":
                RailPanel.Children.Add(Txt("收藏", 15, bold: true, AccentFg()));
                InfoTitle.Text = "收藏与历史";
                InfoText.Text = "喜欢的内容和观看历史都在这里，点击即可继续播放。";
                break;
            case "Search":
                RailPanel.Children.Add(Txt("搜索", 15, bold: true, AccentFg()));
                InfoTitle.Text = "搜索全部内容";
                InfoText.Text = "同时搜索直播频道和挂载影视库；筛选只用真实来源数据（年份、来源），不编造类型和评分。";
                break;
            case "Settings":
                RailPanel.Children.Add(Txt("设置", 15, bold: true, AccentFg()));
                foreach (var category in SettingsCategories)
                {
                    var captured = category;
                    var button = Btn(category, () =>
                    {
                        _settingsCategory = captured;
                        BuildRail();
                        BuildPage();
                    });
                    button.HorizontalAlignment = HorizontalAlignment.Stretch;
                    button.HorizontalContentAlignment = HorizontalAlignment.Left;
                    if (category == _settingsCategory) button.FontWeight = FontWeight.Bold;
                    RailPanel.Children.Add(button);
                }
                InfoTitle.Text = _settingsCategory;
                InfoText.Text = "左侧选择分类，右侧只显示这一类设置。";
                break;
        }
    }

    private string LibraryStatusLine()
    {
        if (_isScanning) return $"正在扫描，已显示 {_media.Count} 部（数量不会回退）";
        if (_media.Count == 0) return "还没有扫描结果";
        return _libraryComplete
            ? $"已显示上次完整扫描的 {_media.Count} 部"
            : $"上次扫描未完成，已显示 {_media.Count} 部";
    }

    internal void BuildPage()
    {
        PagePanel.Children.Clear();
        _grids.Clear();
        if (_page != "Library") _libraryGrid = null;
        switch (_page)
        {
            case "Live": BuildLivePage(); break;
            case "Library": BuildLibraryPage(); break;
            case "Favorites": BuildFavoritesPage(); break;
            case "Search": BuildSearchPage(); break;
            case "Settings": BuildSettingsPage(); break;
        }
        UpdateGridColumns();
    }

    private StackPanel HeaderRow(string title, string subtitle, Control? action = null)
    {
        var grid = new Grid { ColumnDefinitions = new ColumnDefinitions("*,Auto") };
        var stack = new StackPanel { Spacing = 2 };
        stack.Children.Add(Txt(title, 26, bold: true));
        if (subtitle.Length > 0) stack.Children.Add(Txt(subtitle, 13, color: SubFg()));
        grid.Children.Add(stack);
        if (action is not null)
        {
            Grid.SetColumn(action, 1);
            action.VerticalAlignment = VerticalAlignment.Center;
            grid.Children.Add(action);
        }
        var wrapper = new StackPanel();
        wrapper.Children.Add(grid);
        return wrapper;
    }

    // ---------- live ----------
    private void BuildLivePage()
    {
        _visibleChannels = _channels.Where(c =>
            _privacy.ChannelVisible(_settings, c) &&
            ChannelLogic.CategoryMatches(
                new Channel(c.Name, c.Group, c.Logo, c.First.Url),
                _category, _settings.FavoriteChannels))
            .ToList();

        PagePanel.Children.Add(HeaderRow("直播",
            _channels.Count == 0 ? "还没有导入频道" : $"{_category} · {_visibleChannels.Count} 个频道",
            Btn("刷新订阅", () => _ = LoadSubscriptionsAsync())));

        if (_channels.Count == 0)
        {
            PagePanel.Children.Add(Txt(
                "还没有频道。到「设置」添加订阅链接（M3U / TXT / JSON / Xtream），多源会自动合并，同名频道可切换线路。",
                15, color: SubFg()));
            PagePanel.Children.Add(Btn("去设置添加订阅", () => ShowPage("Settings")));
            return;
        }
        if (_visibleChannels.Count == 0)
        {
            PagePanel.Children.Add(Txt("这个分类下暂时没有频道，换个分类试试。", 15, color: SubFg()));
            return;
        }

        var grid = AdaptiveGrid(238);
        foreach (var channel in _visibleChannels.Take(600))
            grid.Children.Add(ChannelCard(channel));
        PagePanel.Children.Add(grid);
        if (_visibleChannels.Count > 600)
            PagePanel.Children.Add(Txt(
                $"频道较多，已显示前 600 个（共 {_visibleChannels.Count} 个），用搜索可以快速定位。",
                13, color: SubFg()));
    }

    private Border ChannelCard(MergedChannel channel)
    {
        var stack = new StackPanel { Spacing = 6 };
        if (channel.Logo.Length > 0)
        {
            var logo = new Image { Height = 52, Stretch = Stretch.Uniform, HorizontalAlignment = HorizontalAlignment.Left };
            stack.Children.Add(logo);
            _ = LoadImageAsync(logo, channel.Logo);
        }
        var liked = _settings.FavoriteChannels.Contains(channel.Name);
        stack.Children.Add(Txt((liked ? "★ " : "") + channel.Name, 16, bold: true));
        var meta = channel.Group;
        if (channel.Routes.Count > 1)
            meta += (meta.Length > 0 ? " · " : "") + $"{channel.Routes.Count} 条线路";
        if (meta.Length > 0) stack.Children.Add(Txt(meta, 12, color: SubFg()));
        var epg = EpgNowText(channel);
        if (epg.Length > 0) stack.Children.Add(Txt(epg.Split('\n')[0], 12, color: AccentFg()));

        var card = new Border
        {
            Background = CardBrush(),
            CornerRadius = new CornerRadius(16),
            Padding = new Thickness(16, 14),
            Margin = new Thickness(6),
            Child = stack,
            Cursor = new Cursor(StandardCursorType.Hand),
        };
        card.PointerEntered += (_, _) => OnChannelHover(channel);
        card.PointerExited += (_, _) => OnChannelHoverExit(channel);
        card.PointerPressed += (_, _) => PlayChannel(channel);
        MakeFocusable(card, () => PlayChannel(channel));
        return card;
    }

    // ---------- library scan engine (Android v20口径) ----------
    internal void CancelLibraryScan() => _scanCts?.Cancel();

    /// <summary>Scan enabled mounts (or one mount). Incremental merge by
    /// default; fullRefresh is the manual full rescan and the only path
    /// where deletions are applied for every mount. A single mount failing
    /// keeps its old wall and never crashes the page.</summary>
    internal async Task RefreshLibraryAsync(
        bool fullRefresh = false, string? onlyMountName = null)
    {
        if (_isScanning) return;
        var mounts = _settings.Mounts
            .Where(m => m.Enabled &&
                        (onlyMountName is null || m.Name == onlyMountName))
            .ToList();
        if (mounts.Count == 0)
        {
            StatusText.Text = _settings.Mounts.Count == 0
                ? "还没有挂载来源"
                : "挂载都已停用，启用后再扫描";
            return;
        }
        _isScanning = true;
        StatusText.Text = fullRefresh
            ? "正在全量刷新扫描影视库…"
            : "正在后台增量扫描影视库…";
        StopPreview(); // scanning pauses preview streaming
        _scanCts = new CancellationTokenSource();
        var ct = _scanCts.Token;
        var byMount = _media.GroupBy(m => m.SourceName)
            .ToDictionary(g => g.Key, g => g.ToList());
        var failures = 0;
        var allComplete = true;
        var cancelled = false;
        var lastPublish = DateTime.MinValue;
        var lastPartialSave = DateTime.MinValue;
        Task? partialSaveTask = null;

        void Publish(bool force)
        {
            var now = DateTime.UtcNow;
            if (!force && now - lastPublish < TimeSpan.FromMilliseconds(1500)) return;
            lastPublish = now;
            // Stable order: existing wall order is kept by MergeItems,
            // new items append. No re-sort, no page rebuild, no focus or
            // scroll theft while scanning — only append new cards.
            _media = LibraryLogic.Dedupe(byMount.Values.SelectMany(v => v));
            StatusText.Text = $"正在扫描影视库，已发现 {_media.Count} 部…";
            AppendWallItems();
            if (now - lastPartialSave >= TimeSpan.FromSeconds(8))
            {
                lastPartialSave = now;
                var snapshotItems = _media;
                var lastComplete = _libraryLastCompleteUtc;
                partialSaveTask = Task.Run(() => LibraryCache.SaveSnapshot(
                    snapshotItems, complete: false, lastComplete));
            }
        }

        try
        {
            foreach (var mount in mounts)
            {
                ct.ThrowIfCancellationRequested();
                var captured = mount;
                var lastMerge = DateTime.MinValue;
                void OnBatch(List<MediaItem> batch)
                {
                    // Local scans call back from a background thread; all
                    // wall/status work must run on the UI thread. Batches
                    // are cumulative, so throttling merges loses nothing.
                    if (!Dispatcher.UIThread.CheckAccess())
                    {
                        Dispatcher.UIThread.Post(() => OnBatch(batch));
                        return;
                    }
                    var now = DateTime.UtcNow;
                    if (now - lastMerge < TimeSpan.FromMilliseconds(1500)) return;
                    lastMerge = now;
                    var old = byMount.GetValueOrDefault(captured.Name) ?? new List<MediaItem>();
                    byMount[captured.Name] = LibraryLogic.MergeItems(old, batch);
                    Publish(force: false);
                }
                try
                {
                    var password = CredentialVault.Decrypt(
                        mount.PasswordEncrypted, SettingsStore.KeyFilePath);
                    ScanResult result;
                    if (mount.Kind == "WebDAV")
                    {
                        using var http = MountHttp.Create(mount);
                        result = await WebDavClient.ScanAsync(http, mount, password, ct, OnBatch);
                    }
                    else if (MountKinds.IsMediaServer(mount.Kind))
                    {
                        using var http = MountHttp.Create(mount);
                        var session = await EmbyClient.AuthenticateAsync(http, mount, password, ct);
                        _embyTokens[mount.Name] = session.AccessToken;
                        result = await EmbyClient.FetchItemsAsync(http, mount, session, ct, OnBatch);
                    }
                    else if (mount.Kind == "Local")
                    {
                        result = await LocalLibrary.ScanAsync(mount, ct, OnBatch);
                    }
                    else
                    {
                        // Unknown/SMB kinds are never saved as usable; if one
                        // arrives via sync it is reported, not faked.
                        failures++;
                        allComplete = false;
                        continue;
                    }
                    if (result.Complete)
                    {
                        // Deletions apply only here: complete success.
                        byMount[mount.Name] = result.Items;
                    }
                    else
                    {
                        allComplete = false;
                        var old = byMount.GetValueOrDefault(mount.Name) ?? new List<MediaItem>();
                        byMount[mount.Name] = LibraryLogic.MergeItems(old, result.Items);
                    }
                    Publish(force: true);
                }
                catch (OperationCanceledException)
                {
                    cancelled = true;
                    allComplete = false;
                    break;
                }
                catch (Exception ex)
                {
                    // Single-mount isolation: keep its old wall, log without
                    // credentials, continue with the other mounts.
                    failures++;
                    allComplete = false;
                    CrashLog.Append("library-scan", ex);
                    StatusText.Text =
                        $"来源「{mount.Name}」扫描异常，已保留上次结果（日志已落盘）";
                }
            }
        }
        finally
        {
            _media = LibraryLogic.Dedupe(byMount.Values.SelectMany(v => v));
            var complete = !cancelled && failures == 0 && allComplete &&
                (onlyMountName is null || _libraryComplete);
            _libraryComplete = complete;
            if (partialSaveTask is not null)
            {
                try { await partialSaveTask; } catch { /* final save below wins */ }
            }
            var finalItems = _media;
            var lastComplete = _libraryLastCompleteUtc;
            await Task.Run(() => LibraryCache.SaveSnapshot(
                finalItems, complete, lastComplete));
            if (complete) _libraryLastCompleteUtc = DateTime.UtcNow;
            _isScanning = false;
            _scanCts.Dispose();
            _scanCts = null;
            StatusText.Text = cancelled
                ? $"扫描已取消，已显示扫到的 {_media.Count} 部（未完成，下次打开会续扫）"
                : failures > 0
                    ? $"影视库共 {_media.Count} 部；{failures} 个来源扫描异常，已保留其上次结果"
                    : complete
                        ? $"影视库扫描完成，共 {_media.Count} 部"
                        : $"影视库共 {_media.Count} 部（本次未完全扫完，已保留全部已发现内容）";
            if (_page is "Library" or "Favorites" or "Search")
            {
                var offset = ContentScroll.Offset;
                BuildRail();
                BuildPage();
                ContentScroll.Offset = offset;
            }
            else if (_page == "Settings")
            {
                BuildRail();
            }
        }
    }

    /// <summary>Append-only wall update during scanning: existing cards
    /// never move, focus/scroll are untouched.</summary>
    private void AppendWallItems()
    {
        if (_page != "Library" || _libraryGrid is null) return;
        foreach (var item in VisibleMedia())
        {
            if (_libraryGrid.Children.Count >= 600) break;
            if (_wallKeys.Add(LibraryLogic.ItemKey(item)))
                _libraryGrid.Children.Add(PosterCard(item));
        }
        UpdateGridColumns();
    }

    private List<MediaItem> VisibleMedia() =>
        LibraryLogic.Dedupe(_media.Where(m =>
            _mountFilter.Length == 0 || m.SourceName == _mountFilter));

    private void BuildLibraryPage()
    {
        var visible = VisibleMedia();
        var actions = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 4 };
        if (_isScanning)
            actions.Children.Add(Btn("取消扫描", CancelLibraryScan));
        actions.Children.Add(Btn("刷新扫描", () => _ = RefreshLibraryAsync(fullRefresh: true)));
        actions.Children.Add(Btn("管理挂载", () => ShowPage("Settings")));
        PagePanel.Children.Add(HeaderRow("影视库",
            _settings.Mounts.Count == 0 ? "还没有挂载来源" : LibraryStatusLine(),
            actions));

        if (_settings.Mounts.Count == 0)
        {
            PagePanel.Children.Add(Txt(
                "还没有挂载。到「设置 → 影视库与网盘」添加 WebDAV、Emby、Jellyfin、飞牛、绿联、极空间或本地目录，海报墙只展示你自己来源里的影片。",
                15, color: SubFg()));
            PagePanel.Children.Add(Btn("去设置添加挂载", () => ShowPage("Settings")));
            return;
        }
        if (visible.Count == 0)
        {
            PagePanel.Children.Add(Txt(_isScanning
                ? "正在扫描，影片会陆续出现在这里…"
                : "这个来源里暂时没有影片，点「刷新扫描」重新扫描，或换个来源。",
                15, color: SubFg()));
            // Still create the grid so batches can append without rebuild.
            _libraryGrid = AdaptiveGrid(196);
            _wallKeys.Clear();
            PagePanel.Children.Add(_libraryGrid);
            return;
        }

        // Hero from a real mounted item with a real poster; never fabricated.
        var hero = visible.FirstOrDefault(m => m.PosterUrl.Length > 0);
        if (hero is not null) PagePanel.Children.Add(HeroBanner(hero));

        _libraryGrid = AdaptiveGrid(196);
        _wallKeys.Clear();
        foreach (var item in visible.Take(600))
        {
            _wallKeys.Add(LibraryLogic.ItemKey(item));
            _libraryGrid.Children.Add(PosterCard(item));
        }
        PagePanel.Children.Add(_libraryGrid);
        if (visible.Count > 600)
            PagePanel.Children.Add(Txt(
                $"影片较多，已显示前 600 部（共 {visible.Count} 部），用搜索可以快速定位。",
                13, color: SubFg()));
    }

    private Border HeroBanner(MediaItem item)
    {
        var title = LibraryLogic.DisplayTitle(item);
        // Darkened real poster (v20): low alpha + heavy shade.
        var poster = new Image
        {
            Stretch = Stretch.UniformToFill, Height = 300, Opacity = 0.5,
        };
        _ = LoadImageAsync(poster, item.PosterUrl, item.SourceName);
        var overlay = new StackPanel
        {
            Spacing = 8,
            Margin = new Thickness(28),
            VerticalAlignment = VerticalAlignment.Bottom,
            HorizontalAlignment = HorizontalAlignment.Left,
            MaxWidth = 640,
        };
        overlay.Children.Add(Txt(title, 32, bold: true,
            new SolidColorBrush(Color.Parse("#FFFFFF"))));
        var meta = string.Join(" · ", new[]
        {
            item.Year > 0 ? item.Year.ToString() : "", item.SourceName,
        }.Where(s => s.Length > 0));
        if (meta.Length > 0)
            overlay.Children.Add(Txt(meta, 14, color: new SolidColorBrush(Color.Parse("#CFEFFF"))));
        if (item.Overview.Length > 0)
            overlay.Children.Add(Txt(
                item.Overview.Length > 160 ? item.Overview[..160] + "…" : item.Overview,
                14, color: new SolidColorBrush(Color.Parse("#E6F5FC"))));
        overlay.Children.Add(Btn("播放", () => PlayMedia(item)));

        var grid = new Grid();
        grid.Children.Add(poster);
        grid.Children.Add(new Border { Background = new SolidColorBrush(Color.Parse("#99040A14")) });
        grid.Children.Add(overlay);
        return new Border
        {
            CornerRadius = new CornerRadius(22),
            ClipToBounds = true,
            Child = grid,
            Margin = new Thickness(6, 0, 6, 6),
        };
    }

    private Border PosterCard(MediaItem item)
    {
        var title = LibraryLogic.DisplayTitle(item);
        var stack = new StackPanel { Spacing = 6 };
        var posterHost = new Border
        {
            CornerRadius = new CornerRadius(12),
            ClipToBounds = true,
            Height = 250,
            Background = CardBrush(),
        };
        if (item.PosterUrl.Length > 0)
        {
            var poster = new Image { Stretch = Stretch.UniformToFill };
            posterHost.Child = poster;
            _ = LoadImageAsync(poster, item.PosterUrl, item.SourceName);
        }
        else
        {
            // No poster in the source: title tile only, no fake artwork.
            posterHost.Child = new TextBlock
            {
                Text = title,
                FontSize = 18,
                FontWeight = FontWeight.Bold,
                Foreground = SubFg(),
                TextWrapping = TextWrapping.Wrap,
                Margin = new Thickness(14),
                VerticalAlignment = VerticalAlignment.Center,
            };
        }
        stack.Children.Add(posterHost);
        var liked = _settings.LikedMedia.Contains(title);
        stack.Children.Add(Txt((liked ? "★ " : "") + title, 15, bold: true));
        var meta = string.Join(" · ", new[]
        {
            item.Year > 0 ? item.Year.ToString() : "", item.SourceName,
        }.Where(s => s.Length > 0));
        if (meta.Length > 0) stack.Children.Add(Txt(meta, 12, color: SubFg()));

        var card = new Border
        {
            Padding = new Thickness(6),
            Margin = new Thickness(2),
            Child = stack,
            Cursor = new Cursor(StandardCursorType.Hand),
        };
        card.PointerEntered += (_, _) =>
        {
            InfoTitle.Text = title;
            InfoText.Text = string.Join("\n", new[]
            {
                meta,
                item.Overview.Length > 220 ? item.Overview[..220] + "…" : item.Overview,
                "点击查看详情",
            }.Where(s => s.Length > 0));
            SetBackdrop(item);
        };
        card.PointerExited += (_, _) => SetBackdrop(null);
        card.PointerPressed += (_, _) => OpenDetail(item);
        MakeFocusable(card, () => OpenDetail(item));
        return card;
    }

    internal void OpenDetail(MediaItem item)
    {
        _detailItem = item;
        var title = LibraryLogic.DisplayTitle(item);
        DetailTitle.Text = title;
        DetailMeta.Text = string.Join(" · ", new[]
        {
            item.Year > 0 ? item.Year.ToString() : "", item.SourceName,
            MountKinds.Of(item.Kind).Label,
        }.Where(s => s.Length > 0));
        DetailOverview.Text = item.Overview.Length > 0
            ? item.Overview
            : "这个来源没有提供简介。";
        DetailLikeButton.Content = _settings.LikedMedia.Contains(title) ? "已喜欢" : "喜欢";
        DetailPoster.Source = null;
        if (item.PosterUrl.Length > 0) _ = LoadImageAsync(DetailPoster, item.PosterUrl, item.SourceName);
        DetailOverlay.IsVisible = true;
    }

    // ---------- favorites = likes + history ----------
    private void BuildFavoritesPage()
    {
        PagePanel.Children.Add(HeaderRow("收藏", "喜欢与观看历史",
            Btn("清除历史", () =>
            {
                _settings.WatchHistory.Clear();
                _settings.MediaHistory.Clear();
                SettingsStore.Save(_settings);
                BuildPage();
            })));

        var likedChannels = _privacy.VisibleNames(_settings, _channels, _settings.FavoriteChannels);
        PagePanel.Children.Add(Txt("喜欢", 19, bold: true));
        if (likedChannels.Count == 0 && _settings.LikedMedia.Count == 0)
            PagePanel.Children.Add(Txt("还没有喜欢的内容，播放时点「喜欢」就会收藏到这里。", 14, color: SubFg()));
        foreach (var name in likedChannels)
        {
            var captured = name;
            PagePanel.Children.Add(ListRow("★ 直播 · " + name, () => PlayChannelByName(captured)));
        }
        foreach (var title in _settings.LikedMedia)
        {
            var captured = title;
            PagePanel.Children.Add(ListRow("★ 影片 · " + title, () => OpenMediaByTitle(captured)));
        }

        var historyChannels = _privacy.VisibleNames(_settings, _channels, _settings.WatchHistory);
        PagePanel.Children.Add(Txt("观看历史", 19, bold: true));
        if (historyChannels.Count == 0 && _settings.MediaHistory.Count == 0)
            PagePanel.Children.Add(Txt("还没有观看记录，播放频道或影片后会出现在这里。", 14, color: SubFg()));
        foreach (var name in historyChannels.Take(30))
        {
            var captured = name;
            PagePanel.Children.Add(ListRow("直播 · " + name, () => PlayChannelByName(captured)));
        }
        foreach (var title in _settings.MediaHistory.Take(30))
        {
            var captured = title;
            PagePanel.Children.Add(ListRow("影片 · " + title, () => OpenMediaByTitle(captured)));
        }
    }

    private Border ListRow(string text, Action onClick)
    {
        var row = new Border
        {
            Background = CardBrush(),
            CornerRadius = new CornerRadius(12),
            Padding = new Thickness(16, 12),
            Margin = new Thickness(0, 2),
            Child = Txt(text, 15),
            Cursor = new Cursor(StandardCursorType.Hand),
        };
        row.PointerPressed += (_, _) => onClick();
        MakeFocusable(row, onClick);
        return row;
    }

    private void PlayChannelByName(string name)
    {
        var channel = _channels.FirstOrDefault(c =>
            string.Equals(c.Name, name, StringComparison.OrdinalIgnoreCase) &&
            _privacy.ChannelVisible(_settings, c));
        if (channel is null)
        {
            StatusText.Text = "这个频道当前不在列表里，刷新订阅后再试";
            return;
        }
        PlayChannel(channel);
    }

    private void OpenMediaByTitle(string title)
    {
        var item = _media.FirstOrDefault(m =>
            string.Equals(LibraryLogic.DisplayTitle(m), title, StringComparison.OrdinalIgnoreCase) ||
            string.Equals(m.Title, title, StringComparison.OrdinalIgnoreCase));
        if (item is null)
        {
            StatusText.Text = "这部影片当前不在影视库里，刷新影视库后再试";
            return;
        }
        OpenDetail(item);
    }

    // ---------- search: channels + library, real-metadata filters only ----------
    private void BuildSearchPage()
    {
        PagePanel.Children.Add(HeaderRow("搜索", "直播频道 + 挂载影视库"));
        var box = new TextBox
        {
            Watermark = "搜索频道或影片",
            Text = _searchQuery,
            MinWidth = 420,
            HorizontalAlignment = HorizontalAlignment.Left,
        };
        box.TextChanged += (_, _) =>
        {
            _searchQuery = box.Text?.Trim() ?? "";
            RefreshSearchResults();
        };
        PagePanel.Children.Add(box);

        var kindRow = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 4 };
        foreach (var kind in new[] { "全部", "直播", "影视" })
        {
            var captured = kind;
            var button = Btn(kind, () =>
            {
                _searchKind = captured;
                BuildPage();
            });
            if (_searchKind == kind) button.Classes.Add("selected");
            kindRow.Children.Add(button);
        }
        PagePanel.Children.Add(kindRow);

        // Year filter only from years actually present in mounted metadata.
        var years = _media.Where(m => m.Year > 0).Select(m => m.Year)
            .Distinct().OrderByDescending(y => y).Take(12).ToList();
        if (years.Count > 0)
        {
            var yearRow = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 4 };
            var allYears = Btn("全部年份", () => { _searchYear = ""; BuildPage(); });
            if (_searchYear.Length == 0) allYears.Classes.Add("selected");
            yearRow.Children.Add(allYears);
            foreach (var year in years)
            {
                var captured = year.ToString();
                var button = Btn(captured, () => { _searchYear = captured; BuildPage(); });
                if (_searchYear == captured) button.Classes.Add("selected");
                yearRow.Children.Add(button);
            }
            PagePanel.Children.Add(yearRow);
        }

        _searchResults = new StackPanel { Spacing = 14 };
        PagePanel.Children.Add(_searchResults);
        RefreshSearchResults();
    }

    private void RefreshSearchResults()
    {
        if (_searchResults is null) return;
        _searchResults.Children.Clear();
        var query = _searchQuery;
        if (query.Length == 0 && _searchYear.Length == 0)
        {
            _searchResults.Children.Add(Txt(
                "输入关键词开始搜索。受保护分组在锁定时不会出现在结果里。",
                14, color: SubFg()));
            return;
        }
        if (_searchKind is "全部" or "直播")
        {
            var channels = _channels.Where(c =>
                _privacy.ChannelVisible(_settings, c) &&
                (query.Length == 0 ||
                 c.Name.Contains(query, StringComparison.OrdinalIgnoreCase) ||
                 c.Group.Contains(query, StringComparison.OrdinalIgnoreCase)))
                .Take(120).ToList();
            _searchResults.Children.Add(Txt($"直播频道（{channels.Count}）", 17, bold: true));
            if (channels.Count == 0)
                _searchResults.Children.Add(Txt("没有匹配的频道。", 14, color: SubFg()));
            var grid = AdaptiveGrid(238);
            foreach (var channel in channels) grid.Children.Add(ChannelCard(channel));
            _searchResults.Children.Add(grid);
        }
        if (_searchKind is "全部" or "影视")
        {
            var media = LibraryLogic.Dedupe(_media.Where(m =>
                (_searchYear.Length == 0 || m.Year.ToString() == _searchYear) &&
                (query.Length == 0 ||
                 LibraryLogic.DisplayTitle(m).Contains(query, StringComparison.OrdinalIgnoreCase) ||
                 m.Title.Contains(query, StringComparison.OrdinalIgnoreCase) ||
                 m.Overview.Contains(query, StringComparison.OrdinalIgnoreCase) ||
                 m.SourceName.Contains(query, StringComparison.OrdinalIgnoreCase))))
                .Take(240).ToList();
            _searchResults.Children.Add(Txt($"影视库（{media.Count}）", 17, bold: true));
            if (media.Count == 0)
                _searchResults.Children.Add(Txt("没有匹配的影片。", 14, color: SubFg()));
            var grid = AdaptiveGrid(196);
            foreach (var item in media) grid.Children.Add(PosterCard(item));
            _searchResults.Children.Add(grid);
        }
        UpdateGridColumns();
    }
}

using Avalonia;
using Avalonia.Controls;
using Avalonia.Input;
using Avalonia.Layout;
using Avalonia.Media;

namespace Bulusky.Linux;

/// <summary>Page builders: live wall, library poster wall + Hero, 我的.
/// Desktop layout: adaptive multi-column grids, left info rail content.</summary>
public partial class MainWindow
{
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
                    if (category == _category) button.FontWeight = FontWeight.Bold;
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
                if (_mountFilter.Length == 0) allButton.FontWeight = FontWeight.Bold;
                RailPanel.Children.Add(allButton);
                foreach (var mount in _settings.Mounts)
                {
                    var captured = mount.Name;
                    var button = Btn(mount.Name, () =>
                    {
                        _mountFilter = captured;
                        BuildRail();
                        BuildPage();
                    });
                    button.HorizontalAlignment = HorizontalAlignment.Stretch;
                    button.HorizontalContentAlignment = HorizontalAlignment.Left;
                    if (_mountFilter == captured) button.FontWeight = FontWeight.Bold;
                    RailPanel.Children.Add(button);
                }
                var refresh = Btn("刷新影视库", () => _ = RefreshLibraryAsync());
                refresh.HorizontalAlignment = HorizontalAlignment.Stretch;
                RailPanel.Children.Add(refresh);
                InfoTitle.Text = "你的影视库";
                InfoText.Text = "海报和简介只来自你挂载的来源（NFO 优先），没有内置内容，也不会编造评分。";
                break;
            case "Mine":
                RailPanel.Children.Add(Txt("我的", 15, bold: true, AccentFg()));
                InfoTitle.Text = "历史与喜欢";
                InfoText.Text = "观看历史和喜欢的内容都在这里，点击即可继续播放。";
                break;
            case "Settings":
                RailPanel.Children.Add(Txt("设置", 15, bold: true, AccentFg()));
                InfoTitle.Text = "全部设置";
                InfoText.Text = "订阅、挂载、外观、解码、快捷键和局域网同步都在右侧。";
                break;
        }
    }

    internal void BuildPage()
    {
        PagePanel.Children.Clear();
        _grids.Clear();
        switch (_page)
        {
            case "Live": BuildLivePage(); break;
            case "Library": BuildLibraryPage(); break;
            case "Mine": BuildMinePage(); break;
            case "Settings": BuildSettingsPage(); break;
        }
        UpdateGridColumns();
    }

    private StackPanel HeaderRow(string title, string subtitle, Button? action = null)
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
        var query = SearchBox.Text?.Trim() ?? "";
        _visibleChannels = _channels.Where(c =>
            _privacy.ChannelVisible(_settings, c) &&
            ChannelLogic.CategoryMatches(
                new Channel(c.Name, c.Group, c.Logo, c.First.Url),
                _category, _settings.FavoriteChannels) &&
            (query.Length == 0 || c.Name.Contains(query, StringComparison.OrdinalIgnoreCase)))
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
            PagePanel.Children.Add(Txt("这个分类下暂时没有频道，换个分类或清空搜索试试。", 15, color: SubFg()));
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
        return card;
    }

    // ---------- library ----------
    internal async Task RefreshLibraryAsync()
    {
        if (_settings.Mounts.Count == 0) return;
        StatusText.Text = "正在刷新影视库…";
        var fresh = new List<MediaItem>();
        var failures = 0;
        foreach (var mount in _settings.Mounts)
        {
            try
            {
                var password = CredentialVault.Decrypt(
                    mount.PasswordEncrypted, SettingsStore.KeyFilePath);
                var items = mount.Kind switch
                {
                    "WebDAV" => await WebDavClient.ScanAsync(_http, mount, password),
                    "Emby" or "Jellyfin" => await FetchEmbyAsync(mount, password),
                    "Local" => LocalLibrary.Scan(mount),
                    _ => new List<MediaItem>(),
                };
                fresh.AddRange(items);
            }
            catch
            {
                failures++;
                // Keep the cached items for a source that is temporarily down.
                fresh.AddRange(_media.Where(m => m.SourceName == mount.Name));
            }
        }
        _media = fresh;
        LibraryCache.SaveIndex(_media);
        StatusText.Text = failures == 0
            ? $"影视库已更新，共 {_media.Count} 部"
            : $"影视库已更新，共 {_media.Count} 部；{failures} 个来源暂时连不上，已保留缓存";
        if (_page == "Library") { BuildRail(); BuildPage(); }
    }

    private async Task<List<MediaItem>> FetchEmbyAsync(MountConfig mount, string password)
    {
        var session = await EmbyClient.AuthenticateAsync(_http, mount, password);
        return await EmbyClient.FetchItemsAsync(_http, mount, session);
    }

    private List<MediaItem> VisibleMedia()
    {
        var query = SearchBox.Text?.Trim() ?? "";
        return _media.Where(m =>
            (_mountFilter.Length == 0 || m.SourceName == _mountFilter) &&
            (query.Length == 0 || m.Title.Contains(query, StringComparison.OrdinalIgnoreCase)))
            .ToList();
    }

    private void BuildLibraryPage()
    {
        var visible = VisibleMedia();
        PagePanel.Children.Add(HeaderRow("影视库",
            _media.Count == 0 ? "还没有挂载来源" : $"共 {visible.Count} 部",
            Btn("刷新", () => _ = RefreshLibraryAsync())));

        if (_settings.Mounts.Count == 0)
        {
            PagePanel.Children.Add(Txt(
                "还没有挂载。到「设置」添加 WebDAV、Emby、Jellyfin 或本地目录，海报墙只展示你自己来源里的影片。",
                15, color: SubFg()));
            PagePanel.Children.Add(Btn("去设置添加挂载", () => ShowPage("Settings")));
            return;
        }
        if (visible.Count == 0)
        {
            PagePanel.Children.Add(Txt("这个来源里暂时没有影片，点「刷新」重新扫描，或换个来源。", 15, color: SubFg()));
            return;
        }

        // Hero from a real mounted item with a real poster; never fabricated.
        var hero = visible.FirstOrDefault(m => m.PosterUrl.Length > 0);
        if (hero is not null) PagePanel.Children.Add(HeroBanner(hero));

        var grid = AdaptiveGrid(196);
        foreach (var item in visible.Take(600))
            grid.Children.Add(PosterCard(item));
        PagePanel.Children.Add(grid);
        if (visible.Count > 600)
            PagePanel.Children.Add(Txt(
                $"影片较多，已显示前 600 部（共 {visible.Count} 部），用搜索可以快速定位。",
                13, color: SubFg()));
    }

    private Border HeroBanner(MediaItem item)
    {
        var poster = new Image { Stretch = Stretch.UniformToFill, Height = 300 };
        _ = LoadImageAsync(poster, item.PosterUrl, item.SourceName);
        var overlay = new StackPanel
        {
            Spacing = 8,
            Margin = new Thickness(28),
            VerticalAlignment = VerticalAlignment.Bottom,
            HorizontalAlignment = HorizontalAlignment.Left,
            MaxWidth = 640,
        };
        overlay.Children.Add(Txt(item.Title, 32, bold: true,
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
        grid.Children.Add(new Border { Background = new SolidColorBrush(Color.Parse("#66040A14")) });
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
                Text = item.Title,
                FontSize = 18,
                FontWeight = FontWeight.Bold,
                Foreground = SubFg(),
                TextWrapping = TextWrapping.Wrap,
                Margin = new Thickness(14),
                VerticalAlignment = VerticalAlignment.Center,
            };
        }
        stack.Children.Add(posterHost);
        var liked = _settings.LikedMedia.Contains(item.Title);
        stack.Children.Add(Txt((liked ? "★ " : "") + item.Title, 15, bold: true));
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
            InfoTitle.Text = item.Title;
            InfoText.Text = string.Join("\n", new[]
            {
                meta,
                item.Overview.Length > 220 ? item.Overview[..220] + "…" : item.Overview,
                "点击查看详情",
            }.Where(s => s.Length > 0));
        };
        card.PointerPressed += (_, _) => OpenDetail(item);
        return card;
    }

    internal void OpenDetail(MediaItem item)
    {
        _detailItem = item;
        DetailTitle.Text = item.Title;
        DetailMeta.Text = string.Join(" · ", new[]
        {
            item.Year > 0 ? item.Year.ToString() : "", item.SourceName, item.Kind,
        }.Where(s => s.Length > 0));
        DetailOverview.Text = item.Overview.Length > 0
            ? item.Overview
            : "这个来源没有提供简介。";
        DetailLikeButton.Content = _settings.LikedMedia.Contains(item.Title) ? "已喜欢" : "喜欢";
        DetailPoster.Source = null;
        if (item.PosterUrl.Length > 0) _ = LoadImageAsync(DetailPoster, item.PosterUrl, item.SourceName);
        DetailOverlay.IsVisible = true;
    }

    // ---------- 我的 = history + likes ----------
    private void BuildMinePage()
    {
        PagePanel.Children.Add(HeaderRow("我的", "观看历史与喜欢",
            Btn("清除历史", () =>
            {
                _settings.WatchHistory.Clear();
                _settings.MediaHistory.Clear();
                SettingsStore.Save(_settings);
                BuildPage();
            })));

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
        return row;
    }

    private void PlayChannelByName(string name)
    {
        var channel = _channels.FirstOrDefault(c =>
            string.Equals(c.Name, name, StringComparison.OrdinalIgnoreCase));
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
            string.Equals(m.Title, title, StringComparison.OrdinalIgnoreCase));
        if (item is null)
        {
            StatusText.Text = "这部影片当前不在影视库里，刷新影视库后再试";
            return;
        }
        OpenDetail(item);
    }
}

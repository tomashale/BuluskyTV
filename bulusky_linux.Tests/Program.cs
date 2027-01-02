using Bulusky.Linux;

// Isolate settings I/O in a throwaway config dir before touching SettingsStore.
var cfg = Path.Combine(Path.GetTempPath(), "bulusky-linux-tests-" + Guid.NewGuid().ToString("N"));
Environment.SetEnvironmentVariable("XDG_CONFIG_HOME", cfg);
Environment.SetEnvironmentVariable("HOME", cfg);

int passed = 0, failed = 0;
void Check(string name, bool ok)
{
    if (ok) { passed++; Console.WriteLine($"[PASS] {name}"); }
    else { failed++; Console.WriteLine($"[FAIL] {name}"); }
}

// ---- M3U parsing ----
var m3u = """
#EXTM3U
#EXTINF:-1 tvg-id="cctv1" tvg-logo="http://img/cctv1.png" group-title="央视",CCTV-1 综合
http://example.com/cctv1.m3u8
#EXTINF:-1 group-title="Movies",Film Channel
http://example.com/film.m3u8
#EXTINF:-1,No Group Channel
http://example.com/plain.m3u8
""";
var channels = M3uParser.Parse(m3u);
Check("M3U parses 3 channels", channels.Count == 3);
Check("M3U name/group/logo", channels[0].Name == "CCTV-1 综合" && channels[0].Group == "央视" && channels[0].Logo == "http://img/cctv1.png");
Check("M3U url kept", channels[1].Url == "http://example.com/film.m3u8");
Check("M3U missing group is empty", channels[2].Group == "" && channels[2].Logo == "");

// ---- EPG parsing with timezone ----
var xml = """
<tv>
  <programme start="20261228190000 +0800" stop="20261228193000 +0800" channel="CCTV-1 综合">
    <title>新闻联播</title>
  </programme>
  <programme start="20261228120000 +0000" stop="20261228130000 +0000" channel="Film Channel">
    <title>Movie</title>
  </programme>
</tv>
""";
var progs = EpgParser.Parse(xml);
Check("EPG parses 2 programmes", progs.Count == 2);
Check("EPG +0800 offset applied", progs[0].Start.Offset == TimeSpan.FromHours(8) && progs[0].Start.Hour == 19);
Check("EPG same instant across zones", progs[0].Start.UtcDateTime == new DateTime(2026, 12, 28, 11, 0, 0, DateTimeKind.Utc));

// ---- Fixed categories ----
var favs = new List<string> { "Film Channel" };
Check("category 全部 matches all", ChannelLogic.CategoryMatches(channels[0], "全部", favs));
Check("category 电影 matches Movies group", ChannelLogic.CategoryMatches(channels[1], "电影", favs));
Check("category 电影 rejects CCTV", !ChannelLogic.CategoryMatches(channels[0], "电影", favs));
Check("category 喜欢 uses favorites", ChannelLogic.CategoryMatches(channels[1], "喜欢", favs)
    && !ChannelLogic.CategoryMatches(channels[0], "喜欢", favs));
Check("category 国家 matches CCTV", ChannelLogic.CategoryMatches(channels[0], "国家", favs));

// ---- Dead-route prune: 3 failures -> pruned 7 days ----
var settings = new AppSettings();
var now = new DateTime(2026, 12, 28, 12, 0, 0, DateTimeKind.Utc);
var url = "http://example.com/dead.m3u8";
Check("failure 1 counted, not pruned", ChannelLogic.RegisterFailure(settings, url, now) == 1
    && !ChannelLogic.IsPruned(settings, url, now));
Check("failure 2 counted, not pruned", ChannelLogic.RegisterFailure(settings, url, now) == 2
    && !ChannelLogic.IsPruned(settings, url, now));
Check("failure 3 prunes route", ChannelLogic.RegisterFailure(settings, url, now) == 3
    && ChannelLogic.IsPruned(settings, url, now));
Check("prune expires after 7 days", !ChannelLogic.IsPruned(settings, url, now.AddDays(7).AddMinutes(1)));
ChannelLogic.MarkSuccess(settings, url);
Check("success clears fail count", !settings.RouteFailCounts.ContainsKey(ChannelLogic.RouteKey(url)));
var off = new AppSettings { AutoPruneDeadRoutes = false };
Check("prune off means no counting", ChannelLogic.RegisterFailure(off, url, now) == 0
    && !ChannelLogic.IsPruned(off, url, now));

// ---- Settings save / load / backup ----
var toSave = new AppSettings { Volume = 55, FavoriteChannels = { "Film Channel" } };
SettingsStore.Save(toSave);
var loaded = SettingsStore.Load();
Check("settings round-trip", loaded.Volume == 55 && loaded.FavoriteChannels.Contains("Film Channel"));
toSave.Volume = 66;
SettingsStore.Save(toSave);
var configRoot = cfg; // XDG_CONFIG_HOME set above; SettingsStore honours it first
var settingsFile = Path.Combine(configRoot, "Bulusky", "settings.json");
Console.WriteLine($"settings file: {settingsFile}");
Check("settings backup written", File.Exists(settingsFile + ".bak"));
Check("settings second save wins", SettingsStore.Load().Volume == 66);
Check("no temp file left behind", !File.Exists(settingsFile + ".tmp"));

// ---- M3U UA/Referer pass-through ----
var m3uHeaders = """
#EXTM3U
#EXTINF:-1 group-title="G",Header Channel
#EXTVLCOPT:http-user-agent=MyAgent/1.0
#EXTVLCOPT:http-referrer=https://ref.example/
http://example.com/h.m3u8
#EXTINF:-1,Suffix Channel
http://example.com/s.m3u8|User-Agent=SuffixAgent&Referer=https://s.example/
""";
var headerChannels = M3uParser.Parse(m3uHeaders);
Check("EXTVLCOPT UA/referer parsed", headerChannels[0].UserAgent == "MyAgent/1.0"
    && headerChannels[0].Referer == "https://ref.example/");
Check("URL suffix UA/referer parsed", headerChannels[1].Url == "http://example.com/s.m3u8"
    && headerChannels[1].UserAgent == "SuffixAgent");
var mediaOptions = PlaybackLogic.MediaOptions(headerChannels[0], softDecode: false);
Check("LibVLC options carry UA/referer/hw", mediaOptions.Contains(":http-user-agent=MyAgent/1.0")
    && mediaOptions.Contains(":http-referrer=https://ref.example/")
    && mediaOptions.Contains(":avcodec-hw=any"));
Check("soft decode option", PlaybackLogic.MediaOptions(headerChannels[0], true)
    .Contains(":avcodec-hw=none"));

// ---- TXT / JSON subscriptions + merge ----
var txt = """
央视,#genre#
CCTV-1,http://a.example/cctv1.m3u8,http://b.example/cctv1.m3u8
电影频道,http://a.example/movie.m3u8
""";
var txtChannels = SubscriptionLogic.ParseAuto(txt);
Check("TXT genre + multi-route parsed", txtChannels.Count == 3
    && txtChannels[0].Group == "央视");
var jsonSub = """{"channels":[{"name":"CCTV-1","url":"http://c.example/cctv1.m3u8","group":"央视","logo":"http://img/1.png"}]}""";
var jsonChannels = SubscriptionLogic.ParseAuto(jsonSub);
Check("JSON subscription parsed", jsonChannels.Count == 1 && jsonChannels[0].Logo == "http://img/1.png");
var merged = SubscriptionLogic.Merge(txtChannels.Concat(jsonChannels));
var cctv = merged.First(c => c.Name == "CCTV-1");
Check("same-name merge keeps 3 routes", cctv.Routes.Count == 3);
Check("merge dedupes identical URL",
    SubscriptionLogic.Merge(txtChannels.Concat(txtChannels))
        .First(c => c.Name == "CCTV-1").Routes.Count == 2);

// ---- Xtream ----
var xtream = XtreamLogic.TryParse("http://host.example:8080/get.php?username=u1&password=p1&type=m3u_plus");
Check("Xtream get.php recognized", xtream is not null && xtream.Username == "u1"
    && xtream.BaseUrl == "http://host.example:8080");
Check("plain M3U URL is not Xtream",
    XtreamLogic.TryParse("http://host.example/list.m3u") is null);
var xtreamCats = XtreamLogic.ParseCategories("""[{"category_id":"5","category_name":"体育"}]""");
var xtreamStreams = XtreamLogic.ParseLiveStreams(
    """[{"name":"Sport HD","stream_id":42,"category_id":"5","stream_icon":"http://img/s.png","epg_channel_id":"sport"}]""",
    xtream!, xtreamCats);
Check("Xtream stream URL/group/logo", xtreamStreams.Count == 1
    && xtreamStreams[0].Group == "体育"
    && xtreamStreams[0].Url == "http://host.example:8080/live/u1/p1/42.ts");

// ---- Fixed categories complete ----
Check("fixed categories are the final 8",
    ChannelLogic.FixedCategories.SequenceEqual(
        new[] { "全部", "国家", "语言", "电影", "体育", "新闻", "少儿", "时尚旅游" }));

// ---- Smart decode memory ----
var decodeSettings = new AppSettings();
Check("hard decode first by default", !PlaybackLogic.StartSoft(decodeSettings, "CCTV-1"));
decodeSettings.ChannelDecodeMode["CCTV-1"] = "soft";
Check("per-channel soft memory wins", PlaybackLogic.StartSoft(decodeSettings, "CCTV-1"));
decodeSettings.HardwareDecodePreferred = false;
Check("soft preference applies to new channels", PlaybackLogic.StartSoft(decodeSettings, "Other"));

// ---- Friendly errors: Chinese, no codes/URLs ----
var friendly = PlaybackLogic.FriendlyError(
    new HttpRequestException("GET http://secret.example/x failed 403", null,
        System.Net.HttpStatusCode.Forbidden));
Check("friendly error hides url/code", !friendly.Contains("secret") && !friendly.Contains("403")
    && friendly.Contains("权限"));

// ---- Privacy gate ----
var privacySettings = new AppSettings { ProtectedGroups = { "私密" } };
var gate = new PrivacyGate();
var t0 = new DateTime(2026, 12, 29, 0, 0, 0, DateTimeKind.Utc);
for (var i = 0; i < 4; i++) gate.RegisterTriggerPress(t0.AddMilliseconds(i * 200));
Check("4 presses do not reveal", !gate.SectionRevealed);
Check("5th press within 3s reveals", gate.RegisterTriggerPress(t0.AddMilliseconds(900))
    && gate.SectionRevealed);
var slowGate = new PrivacyGate();
for (var i = 0; i < 5; i++) slowGate.RegisterTriggerPress(t0.AddSeconds(i * 2));
Check("slow presses do not reveal", !slowGate.SectionRevealed);
var secretChannel = new MergedChannel { Name = "Secret", Group = "私密" };
secretChannel.Routes.Add(new Channel("Secret", "私密", "", "http://x.example/s.m3u8"));
var normalChannel = new MergedChannel { Name = "CCTV-1", Group = "央视" };
normalChannel.Routes.Add(new Channel("CCTV-1", "央视", "", "http://x.example/c.m3u8"));
Check("protected hidden while locked", !gate.ChannelVisible(privacySettings, secretChannel)
    && gate.ChannelVisible(privacySettings, normalChannel));
Check("unlock without password", gate.TryUnlock(privacySettings, null) && gate.Unlocked);
gate.HideSection();
Check("hiding section keeps unlock for Live", !gate.SectionRevealed && gate.Unlocked);
Check("protected visible when unlocked", gate.ChannelVisible(privacySettings, secretChannel));
Check("protected->normal auto-locks",
    gate.OnChannelSwitch(privacySettings, secretChannel, normalChannel) && !gate.Unlocked);
PrivacyGate.SetPassword(privacySettings, "correct horse");
Check("password verify ok", PrivacyGate.VerifyPassword(privacySettings, "correct horse"));
Check("password verify rejects wrong", !PrivacyGate.VerifyPassword(privacySettings, "wrong"));
Check("locked favorites hide protected",
    gate.VisibleNames(privacySettings, new[] { secretChannel, normalChannel },
        new[] { "Secret", "CCTV-1" }).SequenceEqual(new[] { "CCTV-1" }));

// ---- Library parsing ----
var (cleanTitle, cleanYear) = LibraryLogic.CleanTitle("The.Movie.2024.2160p.WEB-DL.x265.mkv");
Check("title cleaned with year", cleanTitle == "The Movie" && cleanYear == 2024);
Check("year at stem end extracted and stripped",
    LibraryLogic.CleanTitle("Movie.2024.mkv") == ("Movie", 2024));
Check("bare-year title kept as title",
    LibraryLogic.CleanTitle("1917.mkv") == ("1917", 0));
Check("year inside real title kept, release year stripped",
    LibraryLogic.CleanTitle("2001.A.Space.Odyssey.1968.1080p.mkv")
        == ("2001 A Space Odyssey", 1968));
var nfo = NfoParser.Parse(
    "<movie><title>真实片名</title><plot>简介</plot><year>2023</year>" +
    "<thumb aspect=\"poster\">http://img/p.jpg</thumb></movie>");
Check("NFO parsed", nfo.Title == "真实片名" && nfo.Year == 2023 && nfo.Poster == "http://img/p.jpg");
var propfind = WebDavClient.ParsePropfind("""
<?xml version="1.0"?><d:multistatus xmlns:d="DAV:">
<d:response><d:href>/dav/Movies/</d:href><d:propstat><d:prop><d:displayname>Movies</d:displayname><d:resourcetype><d:collection/></d:resourcetype></d:prop></d:propstat></d:response>
<d:response><d:href>/dav/Movies/Film.2024.mkv</d:href><d:propstat><d:prop><d:displayname>Film.2024.mkv</d:displayname><d:resourcetype/></d:prop></d:propstat></d:response>
</d:multistatus>
""");
Check("WebDAV propfind parsed", propfind.Count == 2 && propfind[0].IsDirectory
    && !propfind[1].IsDirectory && propfind[1].DisplayName == "Film.2024.mkv");
var embyItems = EmbyClient.ParseItems(
    """{"Items":[{"Id":"9","Name":"Film","ProductionYear":2024,"Overview":"简介","ImageTags":{"Primary":"abc"}}]}""",
    new EmbyClient.Session("http://emby.example:8096", "user1", "tok"),
    new MountConfig { Name = "家里", Kind = "Emby" });
Check("Emby item stream/poster urls", embyItems.Count == 1
    && embyItems[0].Url.Contains("/Videos/9/stream")
    && embyItems[0].PosterUrl.Contains("/Items/9/Images/Primary"));

// ---- Credential vault ----
var vaultKey = Path.Combine(cfg, "test-vault.key");
var encrypted = CredentialVault.Encrypt("p@ssw0rd", vaultKey);
Check("vault encrypts and decrypts", encrypted.Length > 0 && !encrypted.Contains("p@ssw0rd")
    && CredentialVault.Decrypt(encrypted, vaultKey) == "p@ssw0rd");

// ---- LAN sync crypto + merge (bulusky-sync/1) ----
var sender = new AppSettings
{
    Subscriptions = { "http://a.example/list.m3u" },
    WatchHistory = { "CCTV-1" },
    AppearanceMode = "Normal",
    GlassStrengthPercent = 40,
};
sender.Mounts.Add(new MountConfig
{
    Name = "NAS", Kind = "WebDAV", Url = "https://dav.example/dav",
    Username = "u", PasswordEncrypted = CredentialVault.Encrypt("davpass", SettingsStore.KeyFilePath),
});
var payload = SyncLogic.BuildPayload(sender, "LinuxBox");
Check("sync payload carries mount password for encryption",
    payload.Mounts.Count == 1 && payload.Mounts[0].Password == "davpass");
var envelope = SyncLogic.EncryptEnvelope(payload, "123456");
Check("envelope hides plaintext", !envelope.Contains("davpass") && !envelope.Contains("list.m3u"));
var decrypted = SyncLogic.DecryptEnvelope(envelope, "123456");
Check("sync round-trip", decrypted.SubscriptionSources.Contains("http://a.example/list.m3u"));
var wrongCodeThrew = false;
try { SyncLogic.DecryptEnvelope(envelope, "654321"); }
catch { wrongCodeThrew = true; }
Check("wrong pair code cannot decrypt", wrongCodeThrew);
var receiver = new AppSettings { Subscriptions = { "http://old.example/x.m3u" } };
var mergeResult = SyncLogic.Merge(receiver, decrypted);
Check("sync merge unions subscriptions", mergeResult.AddedSubscriptions == 1
    && receiver.Subscriptions.Count == 2);
Check("sync merge adds mount with encrypted password", mergeResult.AddedMounts == 1
    && receiver.Mounts[0].PasswordEncrypted.Length > 0
    && !receiver.Mounts[0].PasswordEncrypted.Contains("davpass"));
Check("sync merge applies appearance", receiver.AppearanceMode == "Normal"
    && receiver.GlassStrengthPercent == 40);
var qr = SyncLogic.QrContent("192.168.1.20", 9979, "123456", 1767225900);
Check("QR content matches protocol", qr.Contains("\"protocol\":\"bulusky-sync/1\"")
    && qr.Contains("\"pairCode\":\"123456\""));
Check("receiver address parsing", SyncLogic.ParseReceiverAddress("192.168.1.20") == ("192.168.1.20", 9979)
    && SyncLogic.ParseReceiverAddress("192.168.1.20:1234") == ("192.168.1.20", 1234));

// ---- Settings defaults / normalize ----
var normalized = new AppSettings { AppearanceMode = "Bogus", GlassStrengthPercent = 999 };
normalized.Normalize();
Check("normalize clamps and defaults", normalized.AppearanceMode == "Glass"
    && normalized.GlassStrengthPercent == 100
    && normalized.Shortcuts["Fullscreen"] == "F11"
    && normalized.DeviceId.Length > 0);


// ---- Android v20 sync: mount defaults / titles / dedupe / merge ----
Check("FnOS host gets http 8005",
    MountUrlDefaults.Normalize("FnOS", "192.168.1.20") == "http://192.168.1.20:8005");
Check("UGREEN host gets https 9443",
    MountUrlDefaults.Normalize("UGREEN", "nas.local") == "https://nas.local:9443");
Check("ZSpace host gets http 8021",
    MountUrlDefaults.Normalize("ZSpace", "192.168.1.21") == "http://192.168.1.21:8021");
Check("explicit port/path never overwritten",
    MountUrlDefaults.Normalize("FnOS", "http://192.168.1.20:9000/custom")
        == "http://192.168.1.20:9000/custom");
Check("WebDAV bare host keeps empty path (no /dav default)",
    MountUrlDefaults.Normalize("WebDAV", "dav.example.com")
        == "https://dav.example.com");
Check("WebDAV explicit path preserved",
    MountUrlDefaults.Normalize("WebDAV", "https://dav.example.com/custom")
        == "https://dav.example.com/custom");
Check("WebDAV explicit /dav preserved",
    MountUrlDefaults.Normalize("WebDAV", "dav.example.com/dav")
        == "https://dav.example.com/dav");
Check("playback URL escapes Chinese and spaces",
    LibraryLogic.EscapeUrlForPlayback("https://nas.example/电影/测试 影片 (2024).mkv")
        == "https://nas.example/%E7%94%B5%E5%BD%B1/%E6%B5%8B%E8%AF%95%20%E5%BD%B1%E7%89%87%20%282024%29.mkv");
Check("playback URL keeps existing escapes",
    LibraryLogic.EscapeUrlForPlayback("https://nas.example/%E7%94%B5%E5%BD%B1/a%20b.mkv?static=true")
        == "https://nas.example/%E7%94%B5%E5%BD%B1/a%20b.mkv?static=true");
Check("junk title filtered to folder name",
    LibraryLogic.DisplayTitle(new MediaItem
    {
        Title = "来自链接分享", SourceName = "NAS",
        Url = "https://dav.example/dav/星际穿越/movie.mkv",
    }) == "星际穿越");
Check("real title kept",
    LibraryLogic.DisplayTitle(new MediaItem { Title = "星际穿越" }) == "星际穿越");
var dupA = new MediaItem { Title = "电影和电视剧", SourceName = "NAS", Url = "https://x.example/a.mkv" };
var dupB = new MediaItem { Title = "电影和电视剧", SourceName = "NAS", Url = "https://x.example/a.mkv" };
var sameNameOther = new MediaItem { Title = "电影和电视剧", SourceName = "NAS", Url = "https://x.example/b.mkv" };
Check("same-address duplicate deduped, same-name kept",
    LibraryLogic.Dedupe(new[] { dupA, dupB, sameNameOther }).Count == 2);
Check("incremental merge never rolls back",
    LibraryLogic.MergeItems(new[] { dupA, sameNameOther }, new[] { dupB }).Count == 2);
Check("token params stripped",
    LibraryLogic.StripTokenParams("https://x.example/v?static=true&api_key=SECRET")
        == "https://x.example/v?static=true");

// ---- Library cache completeness + token-free disk form ----
var cacheItems = new List<MediaItem>
{
    new() { Title = "片", SourceName = "Emby1", Kind = "Emby",
            Url = "https://emby.example/Videos/1/stream?static=true&api_key=SECRET",
            PosterUrl = "https://emby.example/Items/1/Images/Primary?api_key=SECRET" },
};
LibraryCache.SaveSnapshot(cacheItems, complete: false, DateTime.MinValue);
var cachePath = Path.Combine(cfg, "Bulusky", "library-cache.json");
Check("cache file actually written", File.Exists(cachePath));
var cacheText = File.Exists(cachePath) ? File.ReadAllText(cachePath) : "SECRET";
Check("cache on disk holds no token", !cacheText.Contains("SECRET"));
var snapshot = LibraryCache.LoadSnapshot();
Check("partial snapshot marked incomplete",
    snapshot.Items.Count == 1 && !snapshot.Complete && snapshot.HasMetadata);
LibraryCache.SaveSnapshot(cacheItems, complete: true, DateTime.MinValue);
snapshot = LibraryCache.LoadSnapshot();
Check("complete snapshot records last-complete time",
    snapshot.Complete && snapshot.LastCompleteUtc > DateTime.MinValue);

// ---- WebDAV Digest header (401 fix) ----
var digest = WebDavClient.BuildDigestHeader(
    "realm=\"dav\", nonce=\"abc123\", qop=\"auth\", algorithm=MD5",
    "user", "pass", "https://dav.example/dav/");
Check("digest header built", digest is not null
    && digest.StartsWith("Digest ") && digest.Contains("response=")
    && digest.Contains("qop=auth") && !digest.Contains("pass"));

// ---- Online update: version compare + per-arch asset pick ----
Check("fix segment compares numerically",
    UpdateLogic.CompareVersions("2.12.39-fix84", "2.12.39-fix9") > 0
    && UpdateLogic.CompareVersions("2.12.39", "2.12.39-fix1") < 0
    && UpdateLogic.CompareVersions("v2.13.0", "2.12.39-fix84") > 0);
var assets = new List<UpdateLogic.ReleaseAsset>
{
    new("bulusky-linux_2.13.0_amd64.deb", "https://x.example/a.deb", 1, ""),
    new("bulusky-linux_2.13.0_arm64.deb", "https://x.example/b.deb", 1, ""),
    new("Bulusky-windows-x64.zip", "https://x.example/c.zip", 1, ""),
};
Check("x64 picks amd64 deb, arm64 picks arm64 deb",
    UpdateLogic.PickLinuxAsset(assets, "x64")?.Name.Contains("amd64") == true
    && UpdateLogic.PickLinuxAsset(assets, "arm64")?.Name.Contains("arm64") == true);
Check("prerelease is not a formal release",
    UpdateLogic.ParseRelease(
        "{\"tag_name\":\"v9.9.9\",\"prerelease\":true,\"assets\":[]}") is null);

// ---- Backup clobber guard: corrupt main must not overwrite good .bak ----
var guardSettings = new AppSettings { Volume = 41 };
SettingsStore.Save(guardSettings);
guardSettings.Volume = 42;
SettingsStore.Save(guardSettings); // .bak now holds Volume=41
File.WriteAllText(settingsFile, "{ corrupt !!!");
var recovered = SettingsStore.Load();
Check("corrupt main recovers from backup",
    recovered.Volume == 41 && SettingsStore.RecoveredFromBackup);
SettingsStore.Save(recovered);
Check("good backup survives save after recovery",
    File.ReadAllText(settingsFile + ".bak").Contains("41")
    && SettingsStore.Load().Volume == 41);

// ---- Episode natural sort + promo/01 titles (v21) ----
Check("natural sort puts ep2 before ep10",
    new[] { "第10集.mkv", "第2集.mkv", "第1集.mkv" }
        .OrderBy(n => n, LibraryLogic.NaturalNameComparer.Instance)
        .SequenceEqual(new[] { "第1集.mkv", "第2集.mkv", "第10集.mkv" }));
Check("01 title falls back to folder name",
    LibraryLogic.DisplayTitle(new MediaItem
    {
        Title = "01", SourceName = "NAS",
        Url = "https://dav.example/dav/星际穿越/01.mkv",
    }) == "星际穿越");
Check("promo title falls back to folder name",
    LibraryLogic.DisplayTitle(new MediaItem
    {
        Title = "最新地址发布页防迷路", SourceName = "NAS",
        Url = "https://dav.example/dav/星际穿越/movie.mkv",
    }) == "星际穿越");
Check("real title containing 广告 as work name kept only if not promo marker",
    !LibraryLogic.IsJunkTitle("星际穿越"));

Console.WriteLine($"RESULT: {passed} passed, {failed} failed");
return failed == 0 ? 0 : 1;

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

Console.WriteLine($"RESULT: {passed} passed, {failed} failed");
return failed == 0 ? 0 : 1;

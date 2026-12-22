namespace BuluskyTV.Windows.Services;

public enum LibrarySortMode
{
    NameAsc, NameDesc, YearDesc, RatingDesc, RecentDesc, EpisodeAsc
}

public sealed record LibraryItem(
    string Id,
    string Title,
    string StreamUrl,
    string? PosterUrl = null,
    int? Year = null,
    double Rating = 0.0,
    int Season = 1,
    int Episode = 1,
    long LastWatchedTs = 0L);

public static class MediaLibraryService
{
    public static string BuildTmdbSearchUrl(string query, string apiKey, string language = "zh-CN") =>
        $"https://api.themoviedb.org/3/search/multi?api_key={Uri.EscapeDataString(apiKey)}&language={Uri.EscapeDataString(language)}&query={Uri.EscapeDataString(query)}";

    public static List<LibraryItem> FilterAndSort(
        IEnumerable<LibraryItem> items,
        string query = "",
        LibrarySortMode sortMode = LibrarySortMode.NameAsc)
    {
        var q = (query ?? "").Trim();
        var filtered = string.IsNullOrEmpty(q)
            ? items
            : items.Where(x => x.Title.Contains(q, StringComparison.OrdinalIgnoreCase));

        return sortMode switch
        {
            LibrarySortMode.NameDesc => filtered.OrderByDescending(x => x.Title, StringComparer.OrdinalIgnoreCase).ToList(),
            LibrarySortMode.YearDesc => filtered.OrderByDescending(x => x.Year ?? 0).ThenBy(x => x.Title).ToList(),
            LibrarySortMode.RatingDesc => filtered.OrderByDescending(x => x.Rating).ThenBy(x => x.Title).ToList(),
            LibrarySortMode.RecentDesc => filtered.OrderByDescending(x => x.LastWatchedTs).ThenBy(x => x.Title).ToList(),
            LibrarySortMode.EpisodeAsc => filtered.OrderBy(x => x.Season).ThenBy(x => x.Episode).ToList(),
            _ => filtered.OrderBy(x => x.Title, StringComparer.OrdinalIgnoreCase).ToList()
        };
    }
}

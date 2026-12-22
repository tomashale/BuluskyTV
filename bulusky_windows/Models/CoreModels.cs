namespace BuluskyTV.Windows.Models;

public enum PlatformType
{
    AndroidMobile,
    AndroidTv,
    Ios,
    Ipados,
    Macos,
    Windows
}

public enum ChannelStatus
{
    Unchecked,
    Available,
    CheckFailed,
    NetworkError,
    AuthFailed,
    TemporarilyUnreachable,
    UnsupportedFormat
}

public enum ChannelCategory
{
    Domestic,
    Overseas,
    HkMoTw,
    Sports,
    News,
    Movies,
    TvSeries,
    Kids,
    Music,
    Adult,
    Other
}

public enum HdrType
{
    Sdr,
    Hlg,
    Hdr10,
    Hdr10Plus,
    DolbyVisionP5,
    DolbyVisionP7,
    DolbyVisionP8
}

public enum DolbyVisionMode
{
    Auto,
    On,
    Off
}

public sealed record ChannelItem(
    string Id,
    string ChannelKey,
    string SubscriptionId,
    string Name,
    string StreamUrl,
    string? TvgId = null,
    string? TvgName = null,
    string? LogoUrl = null,
    string? RawGroup = null,
    ChannelCategory Category = ChannelCategory.Other,
    bool CategoryManualOverride = false,
    ChannelStatus Status = ChannelStatus.Unchecked,
    string? StatusMessage = null,
    IReadOnlyDictionary<string, string>? HttpHeaders = null,
    string? DetectedFormat = null
);

public sealed record ImportIssue(int LineNumber, string Reason, string RawSnippet = "");

public sealed record ImportReport(
    string SubscriptionId,
    string DetectedFormat,
    int TotalEntries,
    int ParsedChannels,
    int SkippedInvalid,
    int DuplicateCount,
    string? EpgUrl,
    IReadOnlyList<ImportIssue> Issues
);

public sealed record WindowsCapabilityReport(
    string OsVersion,
    bool HardwareDecodePreferred,
    string Note
);

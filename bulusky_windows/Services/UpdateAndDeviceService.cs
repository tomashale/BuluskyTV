using System.Runtime.InteropServices;
using BuluskyTV.Windows.Models;

namespace BuluskyTV.Windows.Services;

public sealed record DeviceVersionInfo(
    PlatformType Platform,
    string OsVersion,
    string Architecture,
    string AppVersionName,
    int AppVersionCode
);

public sealed record OtaManifest(
    PlatformType Platform,
    string VersionName,
    int VersionCode,
    string DownloadUrl,
    string Sha256,
    string MinOsVersion,
    string ReleaseNotes,
    bool Mandatory
);

public sealed record UpdateCheckResult(
    bool HasUpdate,
    bool IsCompatible,
    string Message
);

public static class UpdateAndDeviceService
{
    public static DeviceVersionInfo DetectDevice(string appVersionName = "1.0.0", int appVersionCode = 100)
    {
        return new DeviceVersionInfo(
            Platform: PlatformType.Windows,
            OsVersion: Environment.OSVersion.Version.ToString(),
            Architecture: RuntimeInformation.OSArchitecture.ToString(),
            AppVersionName: appVersionName,
            AppVersionCode: appVersionCode
        );
    }

    public static UpdateCheckResult EvaluateUpdate(OtaManifest manifest, DeviceVersionInfo device)
    {
        if (manifest.Platform != device.Platform)
            return new UpdateCheckResult(false, false, "更新清单平台不匹配。");

        if (!manifest.DownloadUrl.StartsWith("https://", StringComparison.OrdinalIgnoreCase))
            return new UpdateCheckResult(false, false, "更新地址必须使用 HTTPS。");

        if (manifest.Sha256.Trim().Length != 64)
            return new UpdateCheckResult(false, false, "更新包 SHA-256 校验摘要格式无效。");

        if (CompareVersion(device.OsVersion, manifest.MinOsVersion) < 0)
            return new UpdateCheckResult(
                manifest.VersionCode > device.AppVersionCode,
                false,
                $"发现新版本 {manifest.VersionName}，但需要 Windows >= {manifest.MinOsVersion}（当前 {device.OsVersion}）。"
            );

        if (manifest.VersionCode <= device.AppVersionCode)
            return new UpdateCheckResult(false, true, $"当前已是最新版本 {device.AppVersionName}。");

        return new UpdateCheckResult(
            true,
            true,
            $"发现可升级新版本 {manifest.VersionName}（须校验数字签名与 SHA-256）。"
        );
    }

    private static int CompareVersion(string a, string b)
    {
        var pa = a.Split('.').Select(s => int.TryParse(s, out var v) ? v : 0).ToArray();
        var pb = b.Split('.').Select(s => int.TryParse(s, out var v) ? v : 0).ToArray();
        var len = Math.Max(pa.Length, pb.Length);
        for (var i = 0; i < len; i++)
        {
            var va = i < pa.Length ? pa[i] : 0;
            var vb = i < pb.Length ? pb[i] : 0;
            if (va != vb) return va.CompareTo(vb);
        }
        return 0;
    }
}

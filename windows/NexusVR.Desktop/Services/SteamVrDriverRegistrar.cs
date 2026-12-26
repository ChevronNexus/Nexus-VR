using System.Diagnostics;
using System.IO;
using System.Text.Json;
using System.Text.Json.Nodes;

namespace NexusVR.Desktop.Services;

public sealed record DriverPackageInfo(
    bool Found,
    string PackageDir,
    string DllPath,
    string ManifestPath);

public sealed record DriverRegistrationResult(
    bool Success,
    string Message,
    string? RegisteredPath);

/// <summary>
/// Manages OpenVR external_drivers registration inside %LOCALAPPDATA%\openvr\openvrpaths.vrpath
/// without requiring administrator rights or overwriting Valve SteamVR files.
/// </summary>
public static class SteamVrDriverRegistrar
{
    public static string DefaultOpenVrPathsFile => Path.Combine(
        Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
        "openvr",
        "openvrpaths.vrpath");

    public static DriverPackageInfo FindBundledDriverPackage(string? baseDirOverride = null)
    {
        string baseDir = baseDirOverride ?? AppContext.BaseDirectory;
        var candidates = new List<string>
        {
            Path.Combine(baseDir, "OpenVRDriver", "nexusvr")
        };

        // Also check repository layout when running directly from dev build or unit tests
        var dir = new DirectoryInfo(baseDir);
        for (int depth = 0; depth < 7 && dir is not null; depth++, dir = dir.Parent)
        {
            candidates.Add(Path.Combine(dir.FullName, "NexusVR.OpenVRDriver", "driver_pkg", "nexusvr"));
            candidates.Add(Path.Combine(dir.FullName, "windows", "NexusVR.OpenVRDriver", "driver_pkg", "nexusvr"));
        }

        foreach (string candidate in candidates)
        {
            string full = Path.GetFullPath(candidate);
            string dll = Path.Combine(full, "bin", "win64", "driver_nexusvr.dll");
            string manifest = Path.Combine(full, "driver.vrdrivermanifest");
            if (File.Exists(dll) && File.Exists(manifest))
            {
                return new DriverPackageInfo(true, full, dll, manifest);
            }
        }

        string fallback = candidates[0];
        return new DriverPackageInfo(
            false,
            fallback,
            Path.Combine(fallback, "bin", "win64", "driver_nexusvr.dll"),
            Path.Combine(fallback, "driver.vrdrivermanifest"));
    }

    public static string? GetRegisteredDriverPath(string? vrPathFile = null)
    {
        string pathFile = vrPathFile ?? DefaultOpenVrPathsFile;
        if (!File.Exists(pathFile)) return null;

        try
        {
            var root = JsonNode.Parse(File.ReadAllText(pathFile)) as JsonObject;
            var drivers = root?["external_drivers"] as JsonArray;
            if (drivers is null) return null;

            foreach (var entry in drivers)
            {
                string? val = entry?.GetValue<string>();
                if (!string.IsNullOrWhiteSpace(val) &&
                    val.Contains("nexusvr", StringComparison.OrdinalIgnoreCase))
                {
                    return val;
                }
            }
        }
        catch
        {
            // Ignore malformed vrpath JSON
        }
        return null;
    }

    public static DriverRegistrationResult RegisterDriver(string? driverPackageDir = null, string? vrPathFile = null)
    {
        string pkgDir = driverPackageDir ?? FindBundledDriverPackage().PackageDir;
        pkgDir = Path.GetFullPath(pkgDir);
        string dllPath = Path.Combine(pkgDir, "bin", "win64", "driver_nexusvr.dll");
        string manifestPath = Path.Combine(pkgDir, "driver.vrdrivermanifest");

        if (!File.Exists(dllPath) || !File.Exists(manifestPath))
        {
            return new DriverRegistrationResult(false, $"Missing driver_nexusvr.dll or driver.vrdrivermanifest at {pkgDir}", null);
        }

        string pathFile = vrPathFile ?? DefaultOpenVrPathsFile;
        string parent = Path.GetDirectoryName(pathFile)!;
        Directory.CreateDirectory(parent);

        JsonObject root = LoadOrCreateVrPathsRoot(pathFile, parent);
        var ext = root["external_drivers"] as JsonArray ?? new JsonArray();

        // Remove stale/duplicate nexusvr registrations before appending clean path
        for (int i = ext.Count - 1; i >= 0; i--)
        {
            string? val = ext[i]?.GetValue<string>();
            if (!string.IsNullOrWhiteSpace(val) &&
                val.Contains("nexusvr", StringComparison.OrdinalIgnoreCase))
            {
                ext.RemoveAt(i);
            }
        }
        ext.Add(pkgDir);
        root["external_drivers"] = ext;

        WriteIndentedJson(pathFile, root);

        return new DriverRegistrationResult(true, $"Registered NexusVR OpenVR driver at {pkgDir}", pkgDir);
    }

    public static DriverRegistrationResult UnregisterDriver(string? vrPathFile = null)
    {
        string pathFile = vrPathFile ?? DefaultOpenVrPathsFile;
        if (!File.Exists(pathFile))
        {
            return new DriverRegistrationResult(true, "No openvrpaths.vrpath file found; driver already unregistered.", null);
        }

        JsonObject root = LoadOrCreateVrPathsRoot(pathFile, Path.GetDirectoryName(pathFile)!);
        var ext = root["external_drivers"] as JsonArray;
        int removed = 0;
        if (ext is not null)
        {
            for (int i = ext.Count - 1; i >= 0; i--)
            {
                string? val = ext[i]?.GetValue<string>();
                if (!string.IsNullOrWhiteSpace(val) &&
                    val.Contains("nexusvr", StringComparison.OrdinalIgnoreCase))
                {
                    ext.RemoveAt(i);
                    removed++;
                }
            }
            root["external_drivers"] = ext;
            WriteIndentedJson(pathFile, root);
        }

        return new DriverRegistrationResult(
            true,
            removed > 0 ? "Removed NexusVR driver from OpenVR external_drivers." : "NexusVR driver was not registered.",
            null);
    }

    private static void WriteIndentedJson(string pathFile, JsonObject root)
    {
        using var fs = File.Create(pathFile);
        using var writer = new Utf8JsonWriter(fs, new JsonWriterOptions { Indented = true });
        root.WriteTo(writer);
    }

    public static bool IsSteamVrProcessRunning() =>
        Process.GetProcessesByName("vrserver").Length > 0 ||
        Process.GetProcessesByName("vrmonitor").Length > 0;

    private static JsonObject LoadOrCreateVrPathsRoot(string pathFile, string openVrDir)
    {
        if (File.Exists(pathFile))
        {
            try
            {
                if (JsonNode.Parse(File.ReadAllText(pathFile)) is JsonObject existing)
                {
                    return existing;
                }
            }
            catch
            {
                // Recreate corrupt registry cleanly
            }
        }

        return new JsonObject
        {
            ["config"] = new JsonArray { Path.Combine(openVrDir, "config") },
            ["external_drivers"] = new JsonArray(),
            ["jsonid"] = "vrpathreg",
            ["log"] = new JsonArray { Path.Combine(openVrDir, "logs") },
            ["runtime"] = new JsonArray(),
            ["version"] = 1
        };
    }
}

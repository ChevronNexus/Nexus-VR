using System.Diagnostics;
using System.IO;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using Microsoft.Win32;

namespace NexusVR.Desktop.Services;

public sealed record NetworkAdapterInfo(
    string Name,
    string Description,
    string IpAddress,
    string Kind,
    bool IsEligibleForVr);

public sealed record GpuMetrics(
    string Name,
    string DriverVersion,
    int UtilizationPct,
    int MemoryUsedMb,
    int MemoryTotalMb,
    int TemperatureC,
    bool NvencAvailable);

public sealed record SteamVrStatus(
    bool SteamInstalled,
    bool SteamVrInstalled,
    bool DriverRegistered,
    bool BundledDriverFound,
    bool SteamVrRunning,
    string SteamVrPath,
    string RegisteredDriverPath,
    string BundledDriverPath,
    string StatusSummary);

public static class SystemInspector
{
    public static List<NetworkAdapterInfo> InspectAdapters()
    {
        var list = new List<NetworkAdapterInfo>();
        try
        {
            foreach (var nic in NetworkInterface.GetAllNetworkInterfaces())
            {
                if (nic.OperationalStatus != OperationalStatus.Up) continue;
                if (nic.NetworkInterfaceType == NetworkInterfaceType.Loopback) continue;

                var props = nic.GetIPProperties();
                var ipv4 = props.UnicastAddresses
                    .FirstOrDefault(a => a.Address.AddressFamily == AddressFamily.InterNetwork)
                    ?.Address.ToString();

                if (string.IsNullOrEmpty(ipv4)) continue;

                string descLower = $"{nic.Name} {nic.Description}".ToLowerInvariant();
                bool isUsb = descLower.Contains("rndis") || descLower.Contains("ndis") ||
                             descLower.Contains("usb") || descLower.Contains("android") ||
                             descLower.Contains("tether");
                bool isWifi = nic.NetworkInterfaceType == NetworkInterfaceType.Wireless80211 ||
                              descLower.Contains("wi-fi") || descLower.Contains("wifi");
                bool isEthernet = nic.NetworkInterfaceType == NetworkInterfaceType.Ethernet && !isUsb;

                string kind = isUsb ? "Wired USB Tethering"
                    : isWifi ? "Wi-Fi Adapter (5 GHz Policy)"
                    : isEthernet ? "Wired Ethernet LAN"
                    : "Virtual / Other";

                bool eligible = isUsb || isWifi || isEthernet;
                list.Add(new NetworkAdapterInfo(nic.Name, nic.Description, ipv4, kind, eligible));
            }
        }
        catch
        {
            // Return whatever adapters could be enumerated
        }
        return list
            .OrderByDescending(a => a.Kind.StartsWith("Wired USB", StringComparison.Ordinal))
            .ThenByDescending(a => a.IsEligibleForVr)
            .ToList();
    }

    public static async Task<(bool Ok, string Message)> EnsureFirewallPortsOpenAsync()
    {
        try
        {
            string exe = Process.GetCurrentProcess().MainModule?.FileName ?? "";
            string psScript =
                "Remove-NetFirewallRule -DisplayName 'NexusVR_Desktop_Ports' -ErrorAction SilentlyContinue; " +
                "New-NetFirewallRule -DisplayName 'NexusVR_Desktop_Ports' -Direction Inbound -Action Allow -Profile Any -Protocol TCP -LocalPort 50500 | Out-Null; " +
                "New-NetFirewallRule -DisplayName 'NexusVR_Desktop_Ports' -Direction Inbound -Action Allow -Profile Any -Protocol UDP -LocalPort 50499,50501 | Out-Null; " +
                (string.IsNullOrEmpty(exe)
                    ? ""
                    : $"New-NetFirewallRule -DisplayName 'NexusVR_Desktop_Ports' -Direction Outbound -Action Allow -Profile Any -Program '{exe}' | Out-Null; ") +
                "New-NetFirewallRule -DisplayName 'NexusVR_Desktop_Ports' -Direction Outbound -Action Allow -Profile Any -Protocol UDP -RemotePort 50502,50503 | Out-Null";

            using var proc = Process.Start(new ProcessStartInfo
            {
                FileName = "powershell.exe",
                Arguments = $"-NoProfile -ExecutionPolicy Bypass -Command \"{psScript}\"",
                Verb = "runas",
                UseShellExecute = true,
                WindowStyle = ProcessWindowStyle.Hidden
            });
            if (proc is null)
            {
                return (false, "Elevation cancelled.");
            }
            await proc.WaitForExitAsync();
            return proc.ExitCode == 0
                ? (true, "Firewall rules opened for USB Tethering & Wi-Fi (Ports 50499–50503, Public+Private).")
                : (false, $"Firewall helper exited with code {proc.ExitCode}.");
        }
        catch (Exception ex)
        {
            return (false, $"Firewall update cancelled or failed: {ex.Message}");
        }
    }

    public static async Task<GpuMetrics> QueryGpuMetricsAsync()
    {
        string smiPath = Path.Combine(Environment.SystemDirectory, "nvidia-smi.exe");
        if (!File.Exists(smiPath))
        {
            return new GpuMetrics("Integrated / Standard DirectX GPU", "—", 0, 0, 0, 0, false);
        }

        try
        {
            using var proc = new Process
            {
                StartInfo = new ProcessStartInfo
                {
                    FileName = smiPath,
                    Arguments = "--query-gpu=name,driver_version,utilization.gpu,memory.used,memory.total,temperature.gpu --format=csv,noheader,nounits",
                    RedirectStandardOutput = true,
                    UseShellExecute = false,
                    CreateNoWindow = true
                }
            };
            proc.Start();
            string output = await proc.StandardOutput.ReadToEndAsync();
            await proc.WaitForExitAsync();

            var line = output.Split('\n', StringSplitOptions.RemoveEmptyEntries).FirstOrDefault();
            if (!string.IsNullOrWhiteSpace(line))
            {
                var p = line.Split(',').Select(s => s.Trim()).ToArray();
                if (p.Length >= 6)
                {
                    int.TryParse(p[2], out int util);
                    int.TryParse(p[3], out int memUsed);
                    int.TryParse(p[4], out int memTotal);
                    int.TryParse(p[5], out int temp);
                    return new GpuMetrics(p[0], p[1], util, memUsed, memTotal, temp, true);
                }
            }
        }
        catch
        {
            // Fallback gracefully
        }
        return new GpuMetrics("NVIDIA GPU (NVENC Ready)", "—", 0, 0, 0, 0, true);
    }

    public static SteamVrStatus InspectSteamVr(OpenVrDriverRuntimeStatus? runtimeStatus = null)
    {
        string steamPath = string.Empty;
        try
        {
            using var key = Registry.CurrentUser.OpenSubKey(@"Software\Valve\Steam");
            steamPath = key?.GetValue("SteamPath")?.ToString() ?? string.Empty;
        }
        catch
        {
            // Registry optional
        }

        var candidateVrDirs = new List<string>();
        if (!string.IsNullOrEmpty(steamPath))
        {
            candidateVrDirs.Add(Path.Combine(steamPath.Replace('/', '\\'), "steamapps", "common", "SteamVR"));
        }
        candidateVrDirs.Add(@"C:\Program Files (x86)\Steam\steamapps\common\SteamVR");
        candidateVrDirs.Add(@"D:\Softwere\Steam\steamapps\common\SteamVR");
        candidateVrDirs.Add(@"D:\SteamLibrary\steamapps\common\SteamVR");
        candidateVrDirs.Add(@"E:\SteamLibrary\steamapps\common\SteamVR");
        candidateVrDirs.Add(@"G:\SteamLibrary\steamapps\common\SteamVR");

        string? foundVr = candidateVrDirs.FirstOrDefault(Directory.Exists);
        bool steamInstalled = !string.IsNullOrEmpty(steamPath) || Directory.Exists(@"D:\Softwere\Steam") ||
                              Directory.Exists(@"C:\Program Files (x86)\Steam");

        var bundled = SteamVrDriverRegistrar.FindBundledDriverPackage();
        string? regPath = SteamVrDriverRegistrar.GetRegisteredDriverPath();
        bool regValid = !string.IsNullOrEmpty(regPath) &&
                        File.Exists(Path.Combine(regPath, "bin", "win64", "driver_nexusvr.dll"));
        bool steamVrRunning = SteamVrDriverRegistrar.IsSteamVrProcessRunning() || (runtimeStatus?.DriverAlive ?? false);

        string summary = runtimeStatus?.DriverAlive == true
            ? $"OpenVR Driver Active • HMD {(runtimeStatus.HmdActivated ? "Ready" : "Standby")} • {runtimeStatus.ControllersActivated} Controllers"
            : foundVr is not null
                ? (regValid ? "SteamVR Ready • NexusVR Driver Registered" : "SteamVR Installed • Click Register Driver")
                : (regValid
                    ? (steamInstalled ? "Driver Registered • Install SteamVR in Steam to Play" : "NexusVR Driver Registered")
                    : (steamInstalled ? "Steam Detected • Driver Ready to Register" : "OpenVR Driver Built • Ready"));

        return new SteamVrStatus(
            SteamInstalled: steamInstalled,
            SteamVrInstalled: foundVr is not null,
            DriverRegistered: regValid,
            BundledDriverFound: bundled.Found,
            SteamVrRunning: steamVrRunning,
            SteamVrPath: foundVr ?? "Not installed",
            RegisteredDriverPath: regPath ?? "Not registered",
            BundledDriverPath: bundled.PackageDir,
            StatusSummary: summary);
    }
}

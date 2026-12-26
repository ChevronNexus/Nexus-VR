using System.Diagnostics;
using System.IO;
using System.Text;
using System.Text.Json;
using Microsoft.UI;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Controls.Primitives;
using Microsoft.UI.Xaml.Media;
using Microsoft.Web.WebView2.Core;
using NexusVR.Desktop.Protocol;
using NexusVR.Desktop.Services;
using Windows.UI;

namespace NexusVR.Desktop;

public sealed partial class MainWindow : Window
{
    private readonly NexusOpenVrBridge _openVrBridge;
    private readonly DesktopGamepadService _pcGamepad;
    private readonly NexusMediaStreamer _mediaStreamer;
    private readonly NexusHostServer _host;
    private readonly StringBuilder _logBuilder = new();
    private readonly DispatcherTimer _perfTimer;
    private bool _webViewReady;
    private bool _uiInitialized;
    private bool _controllersEnabled = true;

    public MainWindow()
    {
        _openVrBridge = new NexusOpenVrBridge();
        _pcGamepad = new DesktopGamepadService();
        _mediaStreamer = new NexusMediaStreamer(_openVrBridge);
        _host = new NexusHostServer(openVrBridge: _openVrBridge, pcGamepad: _pcGamepad, mediaStreamer: _mediaStreamer);

        InitializeComponent();
        _uiInitialized = true;

        // Ensure generous initial window dimensions so all dashboard cards and the 3D inspector fit cleanly
        try
        {
            AppWindow.Resize(new Windows.Graphics.SizeInt32(1440, 880));
        }
        catch { }

        SyncOpenVrBridgeConfig();
        UpdateStreamingSummary();
        InitializeKeyMappingSelectors();

        // Start PC Gamepad listener & NexusVR Protocol v1 Windows Host immediately
        _pcGamepad.SnapshotUpdated += OnPcGamepadSnapshot;
        if (ControllerLayoutWidget is not null)
        {
            ControllerLayoutWidget.KeyBindingChanged += (srcBit, dstBit) =>
            {
                _pcGamepad.SetKeyMapping(srcBit, dstBit);
                UpdateKeyMapSummary();
            };
            ControllerLayoutWidget.ResetBindingsRequested += () => ResetKeyMap_Click(this, new RoutedEventArgs());
        }
        _pcGamepad.RecenterRequested += () => DispatcherQueue.TryEnqueue(() =>
        {
            _host.RecenterDesktopView();
            _pcGamepad.RecenterGyro();
            PushEnvironmentState();
        });
        _pcGamepad.Start();

        _mediaStreamer.LogMessage += OnHostLog;
        _mediaStreamer.StatsUpdated += OnMediaStatsUpdated;

        _host.LogMessage += OnHostLog;
        _host.SnapshotUpdated += OnHostSnapshot;
        _host.PointerTargetChanged += ptr => DispatcherQueue.TryEnqueue(() =>
        {
            if (DefaultPointerBox is not null && DefaultPointerBox.SelectedIndex != (int)ptr)
            {
                DefaultPointerBox.SelectedIndex = Math.Clamp((int)ptr, 0, 2);
            }
        });
        _host.StickPointerChanged += enabled => DispatcherQueue.TryEnqueue(() =>
        {
            if (RightStickAimToggle is not null && RightStickAimToggle.IsOn != enabled)
            {
                RightStickAimToggle.IsOn = enabled;
            }
        });
        _host.TestEnvironmentRequested += enable => DispatcherQueue.TryEnqueue(() =>
        {
            SelectNavTab("environment");
            if (FirstPersonToggle is not null) FirstPersonToggle.IsOn = enable;
            if (StereoAlignToggle is not null && enable) StereoAlignToggle.IsOn = false;
            try
            {
                if (AppWindow.Presenter is Microsoft.UI.Windowing.OverlappedPresenter op && enable)
                {
                    op.Maximize();
                }
            }
            catch { }
            PushEnvironmentState();
        });
        _host.Start();

        _perfTimer = new DispatcherTimer { Interval = TimeSpan.FromSeconds(1) };
        _perfTimer.Tick += async (_, _) => await RefreshHardwareInfoAsync();
        _perfTimer.Start();

        Closed += (_, _) =>
        {
            _perfTimer.Stop();
            _mediaStreamer.Dispose();
            _host.Dispose();
            _pcGamepad.Dispose();
            _openVrBridge.Dispose();
        };

        _ = InitializeEnvironmentWebViewAsync();
        _ = RefreshHardwareInfoAsync();
    }

    private async Task InitializeEnvironmentWebViewAsync()
    {
        try
        {
            await EnvironmentWebView.EnsureCoreWebView2Async();
            string envDir = Path.Combine(AppContext.BaseDirectory, "Assets", "VirtualEnvironment");
            if (Directory.Exists(envDir))
            {
                EnvironmentWebView.CoreWebView2.SetVirtualHostNameToFolderMapping(
                    "nexus.local",
                    envDir,
                    CoreWebView2HostResourceAccessKind.Allow);
                EnvironmentWebView.Source = new Uri("https://nexus.local/index.html");
                EnvironmentWebView.NavigationCompleted += (_, _) =>
                {
                    _webViewReady = true;
                    PushEnvironmentState();
                };
            }
        }
        catch (Exception ex)
        {
            AppendLog($"[{DateTime.Now:HH:mm:ss}] WebView2 3D viewport init warning: {ex.Message}");
        }
    }

    private void NavView_SelectionChanged(NavigationView sender, NavigationViewSelectionChangedEventArgs args)
    {
        if (args.SelectedItemContainer is not NavigationViewItem item) return;
        string tag = item.Tag?.ToString() ?? "home";
        ShowSection(tag);
    }

    private void ShowSection(string tag)
    {
        SectionHome.Visibility = tag == "home" ? Visibility.Visible : Visibility.Collapsed;
        SectionSteamVr.Visibility = tag == "steamvr" ? Visibility.Visible : Visibility.Collapsed;
        SectionControllers.Visibility = tag == "controllers" ? Visibility.Visible : Visibility.Collapsed;
        SectionEnvironment.Visibility = tag == "environment" ? Visibility.Visible : Visibility.Collapsed;
        SectionStreaming.Visibility = tag == "streaming" ? Visibility.Visible : Visibility.Collapsed;
        SectionSystem.Visibility = tag == "system" ? Visibility.Visible : Visibility.Collapsed;

        (HeaderTitle.Text, HeaderSubtitle.Text) = tag switch
        {
            "home" => ("Control Center", "Chevron Nexus • Local-First PC VR Host"),
            "controllers" => ("Controllers & Key Binding", "Pointer Aim, PC Gamepad Calibration & Live Diagram"),
            "steamvr" => ("SteamVR & Optics", "OpenVR Driver Status, HMD Profile & Launch Guide"),
            "environment" => ("3D Environment", "Interactive Diorama Preview, Stereo Alignment & Calibration"),
            "streaming" => ("Streaming Pipeline", "Hardware Video Encoder (NVENC / QSV / AMF) & Audio"),
            "system" => ("System & Diagnostics", "Device Hub, GPU / Network Status, Event Log & About"),
            _ => ("Control Center", "Nexus VR Desktop")
        };

        if (tag == "environment")
        {
            PushEnvironmentState();
        }
    }

    private void SelectNavTab(string tag)
    {
        var match = NavView.MenuItems.OfType<NavigationViewItem>().FirstOrDefault(i => i.Tag?.ToString() == tag);
        if (match is not null)
        {
            NavView.SelectedItem = match;
        }
    }

    private void OnHostLog(string line)
    {
        DispatcherQueue.TryEnqueue(() => AppendLog(line));
    }

    private void AppendLog(string line)
    {
        _logBuilder.AppendLine(line);
        if (_logBuilder.Length > 12000)
        {
            _logBuilder.Remove(0, 4000);
        }
        if (SystemLogBox is not null)
        {
            SystemLogBox.Text = _logBuilder.ToString();
        }
    }

    private void OnHostSnapshot(HostTelemetrySnapshot snap)
    {
        DispatcherQueue.TryEnqueue(() =>
        {
            if (snap.ClientConnected)
            {
                TopStatusDot.Fill = new SolidColorBrush(Color.FromArgb(255, 34, 197, 94));
                TopStatusText.Text = $"{snap.ClientName} • {snap.RttMs}ms • {snap.TrackingHz} Hz";
                HomeHeroDevice.Text = snap.ClientName;
                HomeHeroSub.Text = $"Linked via {snap.ConnectionMode} ({snap.ClientIp}) • {snap.DisplayWidth}x{snap.DisplayHeight} @ {snap.PreferredRefreshHz}Hz";
                HomeAndroidState.Text = $"Connected ({snap.ClientIp})";
                HomeHeadsetRecog.Text = $"Headset Recognized: {snap.PreferredCodec} • IPD {snap.ClientIpdMm:F1}mm";
                HomeConnMethod.Text = snap.ConnectionMode;
                HomeConnQuality.Text = $"Ping: {snap.RttMs} ms • Tracking: {snap.TrackingHz} Hz";
                HubDeviceInfo.Text = $"Device: {snap.ClientName}\nIP: {snap.ClientIp}\nTransport: {snap.ConnectionMode}\nDisplay: {snap.DisplayWidth}x{snap.DisplayHeight} @ {snap.PreferredRefreshHz} Hz\nCodecs: {snap.SupportedCodecs}\nIPD: {snap.ClientIpdMm:F1} mm";
            }
            else
            {
                TopStatusDot.Fill = new SolidColorBrush(Color.FromArgb(255, 245, 158, 11));
                TopStatusText.Text = snap.ServerRunning ? "Listening • Waiting for Android" : "Host Stopped";
                HomeHeroDevice.Text = "No Android Headset Connected";
                HomeHeroSub.Text = "Connect your phone via USB-C Tethering or 5 GHz Wi-Fi on port :50500.";
                HomeAndroidState.Text = "Disconnected";
                HomeHeadsetRecog.Text = "Headset Recognition: Standby";
                HomeConnMethod.Text = "USB / 5 GHz Policy Ready";
                HomeConnQuality.Text = "Ping: — • Telemetry: 0 Hz";
                HubDeviceInfo.Text = "Waiting for Android Nexus VR client on TCP :50500 / UDP :50499...";
            }

            string btnLabels = _controllersEnabled ? NexusProtocol.FormatButtons(snap.ButtonMask) : "Disabled (OFF)";
            var pcPad = _pcGamepad.Current;
            HomeControllerStatus.Text = !_controllersEnabled
                ? "Controllers: OFF (HMD-Only Mode)"
                : snap.ClientConnected
                    ? (pcPad.Connected ? $"Phone + {pcPad.DeviceName} Active" : "Left & Right Virtual Controllers Active")
                    : (pcPad.Connected ? $"PC Gamepad Active ({pcPad.DeviceName})" : "Standby (Touch / HID / PC Gamepad Ready)");
            HomeControllerInputs.Text = _controllersEnabled
                ? $"Inputs: {btnLabels} • Stick ({snap.StickX:F2}, {snap.StickY:F2})"
                : "Inputs muted • Toggle ON to re-enable controllers";
            ControllersLiveStatus.Text = _controllersEnabled
                ? $"Active Buttons: {btnLabels} • Left Stick: ({snap.StickX:F2}, {snap.StickY:F2})"
                : "Controllers Disabled (OFF) — SteamVR virtual controllers hidden";

            HomePoseAngles.Text = $"Yaw {snap.YawDeg:F0}° • Pitch {snap.PitchDeg:F0}° • Roll {snap.RollDeg:F0}°";
            HomePacketsCount.Text = $"Packets Received: {snap.PacketsReceived}";
            PerfStreamDetails.Text = $"Protocol Port: TCP :50500 / UDP :50501\nTracking Rate: {snap.TrackingHz} Hz\nRound-Trip Ping: {(snap.ClientConnected ? $"{snap.RttMs} ms" : "—")}\nTotal Packets: {snap.PacketsReceived}";

            if (SectionEnvironment.Visibility == Visibility.Visible)
            {
                PushEnvironmentState(snap);
            }

            if (_controllersEnabled)
            {
                ControllerLayoutWidget?.UpdateInputState(
                    snap.ButtonMask,
                    snap.StickX,
                    snap.StickY,
                    pcPad.Connected ? pcPad.RightStickX : 0f,
                    pcPad.Connected ? pcPad.RightStickY : 0f,
                    transportHint: pcPad.Connected ? pcPad.TransportMode : null,
                    deviceName: snap.ClientConnected ? (pcPad.Connected ? $"{snap.ClientName} + {pcPad.DeviceName}" : snap.ClientName) : pcPad.DeviceName);
            }
            else
            {
                ControllerLayoutWidget?.UpdateInputState(0, 0f, 0f, 0f, 0f, deviceName: "Controllers Disabled");
            }
        });
    }

    private void OnPcGamepadSnapshot(DesktopGamepadSnapshot pcPad)
    {
        // Always push live PC gamepad inputs + gyro to OpenVR SHM immediately
        _host.PublishHeartbeatToOpenVr();

        DispatcherQueue.TryEnqueue(() =>
        {
            string pcBtns = NexusProtocol.FormatButtons(pcPad.ButtonMask);
            string gyroStatusText = pcPad.GyroActive
                ? (pcPad.IsCalibratingGyro
                    ? $"CALIBRATING BIAS {(int)(pcPad.CalibrationProgress * 100)}% (Keep Still...)"
                    : $"ACTIVE @ {pcPad.GyroRateHz} Hz (Y {pcPad.YawDeg:F0}° • P {pcPad.PitchDeg:F0}° • R {pcPad.RollDeg:F0}°)")
                : (pcPad.GyroSupported ? "Standby" : "Not Exposed in Current Mode");
            PcGamepadSummaryText.Text = pcPad.Connected
                ? $"Device: {pcPad.DeviceName}\nTransport: {pcPad.TransportMode}\nGyro: {gyroStatusText}\nButtons: {pcBtns}\nSticks: L({pcPad.LeftStickX:F2}, {pcPad.LeftStickY:F2}) • R({pcPad.RightStickX:F2}, {pcPad.RightStickY:F2})"
                : "No PC Gamepad detected yet. Connect via Bluetooth (Y+HOME LED4 for Gyro) or 2.4 GHz Dongle / USB-C.";

            if (!_host.Latest.ClientConnected)
            {
                if (!_controllersEnabled)
                {
                    HomeControllerStatus.Text = "Controllers: OFF (HMD-Only Mode)";
                    HomeControllerInputs.Text = "Inputs muted • Toggle ON to re-enable controllers";
                    ControllersLiveStatus.Text = "Controllers Disabled (OFF) — SteamVR virtual controllers hidden";
                    return;
                }
                HomeControllerStatus.Text = pcPad.Connected
                    ? $"PC Gamepad Active ({pcPad.DeviceName})"
                    : "Standby (Touch / HID / PC Gamepad Ready)";
                HomeControllerInputs.Text = $"Inputs: {pcBtns} • Stick ({pcPad.LeftStickX:F2}, {pcPad.LeftStickY:F2})";
                ControllersLiveStatus.Text = $"Active Buttons: {pcBtns} • Left Stick: ({pcPad.LeftStickX:F2}, {pcPad.LeftStickY:F2})";

                if (SectionEnvironment.Visibility == Visibility.Visible)
                {
                    PushEnvironmentState(_host.Latest with
                    {
                        ButtonMask = pcPad.ButtonMask,
                        StickX = pcPad.LeftStickX,
                        StickY = pcPad.LeftStickY
                    });
                }

                ControllerLayoutWidget?.UpdateInputState(
                    pcPad.ButtonMask,
                    pcPad.LeftStickX,
                    pcPad.LeftStickY,
                    pcPad.RightStickX,
                    pcPad.RightStickY,
                    transportHint: pcPad.Connected ? pcPad.TransportMode : null,
                    deviceName: pcPad.Connected ? pcPad.DeviceName : "PC Standby");
            }
        });
    }

    private async Task RefreshHardwareInfoAsync()
    {
        // Keep Desktop -> OpenVR Shared Memory heartbeat alive even between phone frames
        _host.PublishHeartbeatToOpenVr();

        var driverRuntime = _openVrBridge.ReadDriverStatus();
        var steam = SystemInspector.InspectSteamVr(driverRuntime);
        var gpu = await SystemInspector.QueryGpuMetricsAsync();
        var adapters = SystemInspector.InspectAdapters();

        HomeSteamVrStatus.Text = driverRuntime.DriverAlive
            ? "SteamVR Driver Active"
            : steam.SteamVrInstalled
                ? (steam.DriverRegistered ? "SteamVR Ready" : "SteamVR Installed")
                : (steam.DriverRegistered ? "OpenVR Driver Registered" : "OpenVR Driver Ready");
        HomeSteamVrDetail.Text = steam.StatusSummary;

        SteamVrDetailsText.Text =
            $"Steam Installed: {steam.SteamInstalled}\n" +
            $"SteamVR Path: {steam.SteamVrPath}\n" +
            $"Bundled Driver (driver_nexusvr.dll): {(steam.BundledDriverFound ? $"Found ({steam.BundledDriverPath})" : "Not Found")}\n" +
            $"OpenVR Registration: {(steam.DriverRegistered ? $"Registered ({steam.RegisteredDriverPath})" : "Not Registered")}\n" +
            $"Summary: {steam.StatusSummary}";

        SteamVrDriverRuntimeText.Text =
            $"Shared Memory IPC: {(driverRuntime.ShmActive ? "Connected (Local\\NexusVR_DriverState_v1)" : "Unavailable")}\n" +
            $"OpenVR Driver Loaded: {(driverRuntime.DriverAlive ? $"Yes (SteamVR PID {driverRuntime.SteamVrProcessId})" : "Standby (Waiting for vrserver.exe)")}\n" +
            $"Virtual HMD: {(driverRuntime.HmdActivated ? $"Active (ID #{driverRuntime.HmdObjectId})" : "Idle")}\n" +
            $"Virtual Controllers: {driverRuntime.ControllersActivated} Activated (L=#{driverRuntime.LeftControllerId}, R=#{driverRuntime.RightControllerId})\n" +
            $"Driver Frames / Virtual Presents: {driverRuntime.FramesSubmitted} frames • {driverRuntime.VirtualDisplayPresents} presents\n" +
            $"Haptic Queue (L / R): {driverRuntime.PendingHapticLeftUs} us / {driverRuntime.PendingHapticRightUs} us";

        RegisterDriverBtn.IsEnabled = steam.BundledDriverFound;
        UnregisterDriverBtn.IsEnabled = steam.DriverRegistered;

        HomeGpuStatus.Text = gpu.NvencAvailable ? $"NVENC Ready: {gpu.Name}" : gpu.Name;
        PerfGpuDetails.Text = $"GPU: {gpu.Name} (Driver {gpu.DriverVersion})\nUtilization: {gpu.UtilizationPct}% • Temp: {gpu.TemperatureC}°C\nVRAM: {gpu.MemoryUsedMb} / {gpu.MemoryTotalMb} MB\nNVENC Hardware Encoder: {(gpu.NvencAvailable ? "Available" : "Unavailable")}";

        var sb = new StringBuilder();
        string? usbSummary = null;
        string? lanSummary = null;
        foreach (var nic in adapters)
        {
            sb.AppendLine($"[{(nic.IsEligibleForVr ? "ELIGIBLE" : "SKIP")}] {nic.Name} ({nic.Kind}) -> {nic.IpAddress}");
            if (usbSummary is null && nic.Kind.StartsWith("Wired USB", StringComparison.Ordinal))
            {
                usbSummary = $"USB IP: {nic.IpAddress} ({nic.Name})";
            }
            else if (lanSummary is null && nic.IsEligibleForVr)
            {
                lanSummary = $"LAN IP: {nic.IpAddress} ({nic.Name})";
            }
        }
        if (sb.Length == 0) sb.AppendLine("No active non-loopback IPv4 adapters found.");
        NetworkAdaptersText.Text = sb.ToString();
        if (HomeUsbEndpointText is not null)
        {
            HomeUsbEndpointText.Text = usbSummary ?? lanSummary ?? "Plug USB-C & enable Android USB Tethering";
        }
    }

    private void SyncOpenVrBridgeConfig()
    {
        if (IpdSlider is null || HeadsetFovSlider is null || CtrlOffsetSlider is null ||
            TrackingModeBox is null || ControllerMappingBox is null)
        {
            return;
        }

        uint trackingMode = (uint)Math.Max(0, TrackingModeBox.SelectedIndex);
        uint ctrlMode = (uint)Math.Max(0, ControllerMappingBox.SelectedIndex);
        uint pointerTarget = (uint)Math.Clamp(DefaultPointerBox?.SelectedIndex ?? 0, 0, 2);

        _openVrBridge.Config = new OpenVrBridgeConfig(
            TrackingMode: trackingMode,
            ControllerEmulationMode: ctrlMode,
            FovHorizontalDeg: (float)HeadsetFovSlider.Value,
            IpdMm: (float)IpdSlider.Value,
            ControllerSpacingMeters: (float)CtrlOffsetSlider.Value,
            RefreshRateHz: 90f,
            DisplayWidth: 2400u,
            DisplayHeight: 1080u,
            ControllersEnabled: _controllersEnabled,
            DefaultPointerTarget: pointerTarget);
        _host.ControllersEnabled = _controllersEnabled;
        _host.PublishHeartbeatToOpenVr();
    }

    private void ToggleControllersBtn_Click(object sender, RoutedEventArgs e)
    {
        ApplyControllersEnabled(!_controllersEnabled);
    }

    private void ControllersEnabledToggle_Toggled(object sender, RoutedEventArgs e)
    {
        if (ControllersEnabledToggle is null) return;
        if (ControllersEnabledToggle.IsOn != _controllersEnabled)
        {
            ApplyControllersEnabled(ControllersEnabledToggle.IsOn);
        }
    }

    private void ApplyControllersEnabled(bool enabled)
    {
        _controllersEnabled = enabled;
        if (ControllersEnabledToggle is not null && ControllersEnabledToggle.IsOn != enabled)
        {
            ControllersEnabledToggle.IsOn = enabled;
        }
        if (HomeControllersToggleBtn is not null)
        {
            HomeControllersToggleBtn.Content = enabled ? "ON" : "OFF";
            HomeControllersToggleBtn.Background = new SolidColorBrush(
                enabled ? Color.FromArgb(255, 22, 163, 74) : Color.FromArgb(255, 100, 116, 139));
        }

        if (enabled)
        {
            _pcGamepad.Start();
        }
        else
        {
            _pcGamepad.Stop();
        }

        SyncOpenVrBridgeConfig();
        OnHostSnapshot(_host.Latest);
        AppendLog($"[{DateTime.Now:HH:mm:ss}] Controllers {(enabled ? "ENABLED (ON)" : "DISABLED (OFF)")}.");
    }

    private void PushEnvironmentState(HostTelemetrySnapshot? snapOverride = null)
    {
        if (!_webViewReady || EnvironmentWebView.CoreWebView2 is null) return;
        var snap = snapOverride ?? _host.Latest;

        string theme = (RoomThemeBox.SelectedItem as ComboBoxItem)?.Tag?.ToString() ?? "diorama";
        string trackingMode = (TrackingModeBox.SelectedItem as ComboBoxItem)?.Content?.ToString() ?? "3DoF Game Rotation";

        string json = JsonSerializer.Serialize(new
        {
            theme,
            stereoPreview = StereoAlignToggle.IsOn,
            firstPerson = FirstPersonToggle?.IsOn ?? false,
            ipdMm = IpdSlider.Value,
            playAreaMeters = PlayAreaSlider.Value,
            trackingMode,
            controllerOffset = CtrlOffsetSlider.Value,
            quat = new[] { snap.QuatX, snap.QuatY, snap.QuatZ, snap.QuatW },
            yaw = snap.YawDeg,
            pitch = snap.PitchDeg,
            roll = snap.RollDeg,
            btnMask = snap.ButtonMask,
            stickX = snap.StickX,
            stickY = snap.StickY,
            connected = snap.ClientConnected
        });

        _ = EnvironmentWebView.ExecuteScriptAsync($"window.NexusEnv && window.NexusEnv.updateState({json});");
    }

    private void StartVrButton_Click(object sender, RoutedEventArgs e)
    {
        bool next = !_host.Latest.VrSessionActive;
        _host.SetVrSessionActive(next);
        string text = next ? "Stop VR" : "Start VR";
        TopStartVrBtn.Content = text;
        HomeStartVrBtn.Content = next ? "Stop VR Session" : "Start VR Session";
    }

    private void OpenEnvironmentShortcut_Click(object sender, RoutedEventArgs e)
    {
        SelectNavTab("environment");
    }

    private void OpenControllersShortcut_Click(object sender, RoutedEventArgs e) => SelectNavTab("controllers");
    private void OpenSteamVrShortcut_Click(object sender, RoutedEventArgs e) => SelectNavTab("steamvr");
    private void OpenStreamingShortcut_Click(object sender, RoutedEventArgs e) => SelectNavTab("streaming");
    private void OpenSystemShortcut_Click(object sender, RoutedEventArgs e) => SelectNavTab("system");

    private async void FixFirewallBtn_Click(object sender, RoutedEventArgs e)
    {
        AppendLog($"[{DateTime.Now:HH:mm:ss}] Opening Windows Firewall ports for USB Tethering & Wi-Fi...");
        var (ok, msg) = await SystemInspector.EnsureFirewallPortsOpenAsync();
        AppendLog($"[{DateTime.Now:HH:mm:ss}] {(ok ? "OK" : "Notice")}: {msg}");
    }

    private void RightStickAimToggle_Toggled(object sender, RoutedEventArgs e)
    {
        if (!_uiInitialized || RightStickAimToggle is null) return;
        _host.StickPointerFallbackEnabled = RightStickAimToggle.IsOn;
        _host.PublishHeartbeatToOpenVr();
        AppendLog($"[{DateTime.Now:HH:mm:ss}] Right-Stick Pointer Aim (No-Gyro): {(RightStickAimToggle.IsOn ? "ON" : "OFF")}.");
    }

    private void RecenterPointerAim_Click(object sender, RoutedEventArgs e)
    {
        _host.RecenterPointerAim();
        _pcGamepad.RecenterGyro();
        _host.PublishHeartbeatToOpenVr();
        AppendLog($"[{DateTime.Now:HH:mm:ss}] Recentered controller pointer forward.");
    }

    private void HostToggleBtn_Click(object sender, RoutedEventArgs e)
    {
        _host.Stop();
        _host.Start();
    }

    private void RecenterBtn_Click(object sender, RoutedEventArgs e)
    {
        _host.RecenterDesktopView();
        _pcGamepad.RecenterGyro();
        PushEnvironmentState();
    }

    private void RecenterPcGamepad_Click(object sender, RoutedEventArgs e)
    {
        _pcGamepad.RecenterGyro();
        AppendLog($"[{DateTime.Now:HH:mm:ss}] PC Gamepad gyro recentered.");
    }

    private void CalibratePcGamepad_Click(object sender, RoutedEventArgs e)
    {
        _pcGamepad.CalibrateGyro();
        AppendLog($"[{DateTime.Now:HH:mm:ss}] PC Gamepad gyro calibration started — keep controller still for 1 second.");
    }

    private void InitializeKeyMappingSelectors()
    {
        UpdateKeyMapSummary();
    }

    private void KeyMapPreset_Changed(object sender, SelectionChangedEventArgs e)
    {
        if (!_uiInitialized || KeyMapPresetBox?.SelectedItem is not ComboBoxItem item) return;
        string preset = item.Tag?.ToString() ?? "standard";
        _pcGamepad.ApplyKeyMappingPreset(preset);
        UpdateKeyMapSummary();
        AppendLog($"[{DateTime.Now:HH:mm:ss}] Applied PC gamepad key mapping preset: {item.Content}");
    }

    private void ResetKeyMap_Click(object sender, RoutedEventArgs e)
    {
        if (KeyMapPresetBox is not null) KeyMapPresetBox.SelectedIndex = 0;
        _pcGamepad.ApplyKeyMappingPreset("standard");
        UpdateKeyMapSummary();
        AppendLog($"[{DateTime.Now:HH:mm:ss}] Reset PC gamepad key mapping to Standard VR.");
    }

    private void UpdateKeyMapSummary()
    {
        if (KeyMapSummaryText is null) return;
        var map = _pcGamepad.CurrentKeyMapping;
        var pairs = new List<string>();
        foreach (var src in DesktopGamepadKeyMapper.SourceInputs)
        {
            uint dstBit = map.TryGetValue(src.Bit, out uint t) ? t : src.Bit;
            string dstLabel = DesktopGamepadKeyMapper.TargetActions.FirstOrDefault(a => a.Bit == dstBit).Label ?? "Default";
            pairs.Add($"{src.Key}->{dstLabel}");
        }
        KeyMapSummaryText.Text = "Active Bindings: " + string.Join(" | ", pairs);
        ControllerLayoutWidget?.SetKeyMappingState(map);
    }

    private void ResetCamBtn_Click(object sender, RoutedEventArgs e)
    {
        if (_webViewReady && EnvironmentWebView.CoreWebView2 is not null)
        {
            _ = EnvironmentWebView.ExecuteScriptAsync("window.NexusEnv && window.NexusEnv.resetCamera();");
        }
    }

    private void MaximizeEnvBtn_Click(object sender, RoutedEventArgs e)
    {
        if (FirstPersonToggle is not null)
        {
            FirstPersonToggle.IsOn = !FirstPersonToggle.IsOn;
        }
        try
        {
            if (AppWindow.Presenter is Microsoft.UI.Windowing.OverlappedPresenter op)
            {
                if (op.State == Microsoft.UI.Windowing.OverlappedPresenterState.Maximized)
                    op.Restore();
                else
                    op.Maximize();
            }
        }
        catch { }
        PushEnvironmentState();
    }

    private async void RegisterSteamVrDriver_Click(object sender, RoutedEventArgs e)
    {
        var res = SteamVrDriverRegistrar.RegisterDriver();
        SteamVrActionFeedback.Text = res.Message;
        AppendLog($"[{DateTime.Now:HH:mm:ss}] {res.Message}");
        await RefreshHardwareInfoAsync();
    }

    private async void UnregisterSteamVrDriver_Click(object sender, RoutedEventArgs e)
    {
        var res = SteamVrDriverRegistrar.UnregisterDriver();
        SteamVrActionFeedback.Text = res.Message;
        AppendLog($"[{DateTime.Now:HH:mm:ss}] {res.Message}");
        await RefreshHardwareInfoAsync();
    }

    private void LaunchSteamVr_Click(object sender, RoutedEventArgs e)
    {
        var steam = SystemInspector.InspectSteamVr();
        if (steam.SteamVrInstalled)
        {
            if (!steam.DriverRegistered)
            {
                SteamVrDriverRegistrar.RegisterDriver();
            }
            Process.Start(new ProcessStartInfo("steam://rungameid/250820") { UseShellExecute = true });
            SteamVrActionFeedback.Text = "Launching SteamVR (steam://rungameid/250820)...";
            AppendLog($"[{DateTime.Now:HH:mm:ss}] Launched SteamVR.");
        }
        else if (steam.SteamInstalled)
        {
            Process.Start(new ProcessStartInfo("steam://install/250820") { UseShellExecute = true });
            SteamVrActionFeedback.Text = "SteamVR is not installed yet — opened SteamVR install prompt in Steam.";
        }
        else
        {
            SteamVrActionFeedback.Text = "Install Steam and SteamVR first, then register the NexusVR driver.";
        }
    }

    private void HeadsetSetting_Changed(object sender, RangeBaseValueChangedEventArgs e)
    {
        if (_uiInitialized) SyncOpenVrBridgeConfig();
    }

    private void ControllerSetting_Changed(object sender, SelectionChangedEventArgs e)
    {
        if (_uiInitialized) SyncOpenVrBridgeConfig();
    }

    private void EnvSetting_Changed(object sender, SelectionChangedEventArgs e)
    {
        SyncOpenVrBridgeConfig();
        PushEnvironmentState();
    }

    private void EnvStereo_Toggled(object sender, RoutedEventArgs e) => PushEnvironmentState();

    private void EnvSlider_Changed(object sender, RangeBaseValueChangedEventArgs e)
    {
        if (IpdValueLabel is not null) IpdValueLabel.Text = $"{IpdSlider.Value:F1} mm";
        SyncOpenVrBridgeConfig();
        PushEnvironmentState();
    }

    private void StreamingSetting_Changed(object sender, SelectionChangedEventArgs e) => UpdateStreamingSummary();
    private void StreamingSlider_Changed(object sender, RangeBaseValueChangedEventArgs e) => UpdateStreamingSummary();
    private void StreamingToggle_Changed(object sender, RoutedEventArgs e) => UpdateStreamingSummary();

    private void UpdateStreamingSummary()
    {
        if (BitrateLabel is null || HomeStreamingQuality is null || CodecBox is null) return;
        int mbps = (int)BitrateSlider.Value;
        BitrateLabel.Text = $"{mbps} Mbps";
        int codecIdx = CodecBox.SelectedIndex;
        byte codecId = codecIdx switch
        {
            1 => NexusProtocol.VideoCodecH264,
            2 => NexusProtocol.VideoCodecAv1,
            _ => NexusProtocol.VideoCodecHevc
        };
        string codec = codecIdx switch
        {
            1 => "H.264",
            2 => "AV1",
            _ => "HEVC"
        };
        bool mirrorDesk = DesktopMirrorToggle?.IsOn ?? true;
        bool audioOn = AudioStreamToggle?.IsOn ?? true;
        bool wifiGuard = WiFiGuardToggle?.IsOn ?? true;

        var snap = _host.Latest;
        int targetW = snap.DisplayWidth >= 1280 ? Math.Min(snap.DisplayWidth, 2560) : 1920;
        int targetH = snap.DisplayHeight >= 720 ? Math.Min(snap.DisplayHeight, 1440) : 1080;
        int targetHz = snap.PreferredRefreshHz >= 60 ? snap.PreferredRefreshHz : 90;

        _mediaStreamer.UpdateEncodingSettings(targetW, targetH, targetHz, mbps, codecId, mirrorDesk, audioOn, wifiGuard);
        HomeStreamingQuality.Text = $"{codec} • {(snap.ConnectionMode.Contains("WIFI", StringComparison.OrdinalIgnoreCase) && wifiGuard ? Math.Min(mbps, 35) : mbps)} Mbps • {targetHz} Hz";
    }

    private void OnMediaStatsUpdated(MediaStreamStats m)
    {
        DispatcherQueue.TryEnqueue(() =>
        {
            if (StreamingLiveStatusText is null) return;
            StreamingLiveStatusText.Text = m.StreamingActive
                ? $"Active: {m.SourceMode} • {m.ActiveEncoder}\nVideo UDP :50502 -> {m.Width}x{m.Height} @ {m.VideoFps} FPS ({m.CodecLabel} {m.BitrateMbps} Mbps, {m.VideoFramesSent} frames)\nAudio UDP :50503 -> {(m.AudioActive ? $"WASAPI 48kHz Stereo ({m.AudioPacketsSent} pkts)" : "Standby")}"
                : "Pipeline: Standby • Connect Android to start UDP :50502/:50503";

            if (m.StreamingActive && HomeStreamingQuality is not null)
            {
                HomeStreamingQuality.Text = $"{m.CodecLabel} • {m.Width}x{m.Height} @ {m.VideoFps} FPS";
            }
        });
    }

    private async void RefreshSystemInfo_Click(object sender, RoutedEventArgs e) => await RefreshHardwareInfoAsync();

    private void OpenWebsite_Click(object sender, RoutedEventArgs e)
    {
        Process.Start(new ProcessStartInfo("https://www.ChevronNexus.com") { UseShellExecute = true });
    }

    private void OpenGitHub_Click(object sender, RoutedEventArgs e)
    {
        Process.Start(new ProcessStartInfo("https://github.com/ChevronNexus") { UseShellExecute = true });
    }

    private void OpenInstagram_Click(object sender, RoutedEventArgs e)
    {
        Process.Start(new ProcessStartInfo("https://www.instagram.com/chevron_nexus") { UseShellExecute = true });
    }
}

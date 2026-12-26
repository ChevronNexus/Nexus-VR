using Microsoft.UI;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Shapes;
using NexusVR.Desktop.Protocol;
using NexusVR.Desktop.Services;
using Windows.UI;

namespace NexusVR.Desktop.Controls;

/// <summary>
/// Interactive wireframe visualizer displaying Nintendo Switch Pro or XInput #1 controller
/// outlines with live telemetry highlights and click-to-bind diagram key mapping.
/// </summary>
public sealed partial class ControllerLayoutControl : UserControl
{
    private enum LayoutSelection
    {
        Auto,
        SwitchPro,
        XInput
    }

    private LayoutSelection _selection = LayoutSelection.Auto;
    private bool _resolvedSwitchPro = true;
    private string _selectedSlotTag = "face_right";
    private IReadOnlyDictionary<uint, uint> _currentMapping = DesktopGamepadKeyMapper.CreatePreset("standard");
    private readonly List<(Button Btn, uint ActionBit)> _actionChips = new();

    public event Action<uint, uint>? KeyBindingChanged;
    public event Action? ResetBindingsRequested;

    private static readonly SolidColorBrush IdleFill = new(Color.FromArgb(255, 17, 24, 39));
    private static readonly SolidColorBrush IdleWellFill = new(Color.FromArgb(255, 11, 18, 32));
    private static readonly SolidColorBrush ActiveFill = new(Color.FromArgb(255, 14, 165, 233));
    private static readonly SolidColorBrush ActiveAltFill = new(Color.FromArgb(255, 34, 197, 94));
    private static readonly SolidColorBrush IdleStroke = new(Color.FromArgb(255, 226, 232, 240));
    private static readonly SolidColorBrush ActiveStroke = new(Color.FromArgb(255, 125, 211, 252));
    private static readonly SolidColorBrush StickRingIdleStroke = new(Color.FromArgb(255, 226, 232, 240));
    private static readonly SolidColorBrush ModeActiveBg = new(Color.FromArgb(255, 43, 141, 255));
    private static readonly SolidColorBrush ModeIdleBg = new(Color.FromArgb(255, 22, 30, 46));
    private static readonly SolidColorBrush WhiteBrush = new(Colors.White);
    private static readonly SolidColorBrush MutedBrush = new(Color.FromArgb(255, 203, 213, 225));
    private static readonly SolidColorBrush DefaultBindBrush = new(Color.FromArgb(255, 148, 163, 184));
    private static readonly SolidColorBrush CustomBindBrush = new(Color.FromArgb(255, 251, 191, 36));
    private static readonly SolidColorBrush SelectedBindBrush = new(Color.FromArgb(255, 56, 189, 248));

    public ControllerLayoutControl()
    {
        InitializeComponent();
        BuildDiagramActionChips();
        ApplyModeVisuals();
        RefreshBindingVisuals();
    }

    private void BuildDiagramActionChips()
    {
        DiagramActionButtonsRow.Children.Clear();
        _actionChips.Clear();
        foreach (var act in DesktopGamepadKeyMapper.TargetActions)
        {
            uint targetBit = act.Bit;
            string shortLabel = act.Label.Replace("VR Button ", "VR ").Replace("VR Thumbstick ", "VR ");
            var btn = new Button
            {
                Content = shortLabel,
                Padding = new Thickness(8, 4, 8, 4),
                FontSize = 11,
                CornerRadius = new CornerRadius(6),
                Background = ModeIdleBg,
                Foreground = MutedBrush
            };
            btn.Click += (_, _) =>
            {
                uint srcBit = ResolveSlotBit(_selectedSlotTag);
                KeyBindingChanged?.Invoke(srcBit, targetBit);
            };
            DiagramActionButtonsRow.Children.Add(btn);
            _actionChips.Add((btn, targetBit));
        }
    }

    private void ModeButton_Click(object sender, RoutedEventArgs e)
    {
        if (sender is not Button { Tag: string tag }) return;
        _selection = tag switch
        {
            "switch" => LayoutSelection.SwitchPro,
            "xinput" => LayoutSelection.XInput,
            _ => LayoutSelection.Auto
        };
        if (_selection == LayoutSelection.SwitchPro) _resolvedSwitchPro = true;
        else if (_selection == LayoutSelection.XInput) _resolvedSwitchPro = false;
        ApplyModeVisuals();
        RefreshBindingVisuals();
    }

    private void DiagramButton_PointerPressed(object sender, PointerRoutedEventArgs e)
    {
        if (sender is FrameworkElement { Tag: string slot })
        {
            _selectedSlotTag = slot;
            RefreshBindingVisuals();
        }
    }

    private void ResetDiagramBindings_Click(object sender, RoutedEventArgs e)
    {
        ResetBindingsRequested?.Invoke();
    }

    /// <summary>
    /// Updates the displayed key bindings and selected slot highlight on the gamepad diagram.
    /// </summary>
    public void SetKeyMappingState(IReadOnlyDictionary<uint, uint> mapping)
    {
        _currentMapping = mapping;
        RefreshBindingVisuals();
    }

    /// <summary>
    /// Updates highlighted buttons, stick dots, and auto-detected shell outline.
    /// </summary>
    public void UpdateInputState(
        uint buttonMask,
        float leftStickX,
        float leftStickY,
        float rightStickX,
        float rightStickY,
        string? transportHint = null,
        string? deviceName = null)
    {
        if (_selection == LayoutSelection.Auto && !string.IsNullOrWhiteSpace(transportHint))
        {
            bool looksXInput = transportHint.Contains("XInput", StringComparison.OrdinalIgnoreCase);
            bool looksSwitch = transportHint.Contains("Switch", StringComparison.OrdinalIgnoreCase)
                            || transportHint.Contains("HID", StringComparison.OrdinalIgnoreCase);
            bool nextIsSwitch = looksXInput ? false : (looksSwitch || _resolvedSwitchPro);
            if (nextIsSwitch != _resolvedSwitchPro)
            {
                _resolvedSwitchPro = nextIsSwitch;
                ApplyModeVisuals();
                RefreshBindingVisuals();
            }
        }

        bool trig = (buttonMask & NexusProtocol.BtnTrigger) != 0;
        bool grip = (buttonMask & NexusProtocol.BtnGrip) != 0;
        bool menu = (buttonMask & NexusProtocol.BtnMenu) != 0;
        bool l3 = (buttonMask & NexusProtocol.BtnThumbL) != 0;
        bool r3 = (buttonMask & NexusProtocol.BtnThumbR) != 0;
        bool btnA = (buttonMask & NexusProtocol.BtnA) != 0;
        bool btnB = (buttonMask & NexusProtocol.BtnB) != 0;
        bool btnX = (buttonMask & NexusProtocol.BtnX) != 0;
        bool btnY = (buttonMask & NexusProtocol.BtnY) != 0;

        SetShapeActive(BtnLeftTriggerPath, grip);
        SetShapeActive(BtnLeftBumperPath, grip);
        SetShapeActive(BtnRightTriggerPath, trig);
        SetShapeActive(BtnRightBumperPath, trig);

        if (_resolvedSwitchPro)
        {
            SetShapeActive(FaceTopShape, btnX);
            SetShapeActive(FaceLeftShape, btnY);
            SetShapeActive(FaceRightShape, btnA);
            SetShapeActive(FaceBottomShape, btnB);
            SetShapeActive(BtnSwitchPlus, menu);
        }
        else
        {
            SetShapeActive(FaceTopShape, btnY);
            SetShapeActive(FaceLeftShape, btnX);
            SetShapeActive(FaceRightShape, btnB);
            SetShapeActive(FaceBottomShape, btnA);
            SetShapeActive(BtnXboxMenu, menu);
        }

        LeftStickWell.Fill = l3 ? ActiveFill : IdleWellFill;
        LeftStickRing.Stroke = l3 ? ActiveStroke : StickRingIdleStroke;
        RightStickWell.Fill = r3 ? ActiveFill : IdleWellFill;
        RightStickRing.Stroke = r3 ? ActiveStroke : StickRingIdleStroke;

        Canvas.SetLeft(LeftStickDot, 170.0 + Math.Clamp(leftStickX, -1f, 1f) * 15.0);
        Canvas.SetTop(LeftStickDot, 116.0 - Math.Clamp(leftStickY, -1f, 1f) * 15.0);
        Canvas.SetLeft(RightStickDot, 350.0 + Math.Clamp(rightStickX, -1f, 1f) * 15.0);
        Canvas.SetTop(RightStickDot, 182.0 - Math.Clamp(rightStickY, -1f, 1f) * 15.0);

        SetBorderActive(BtnDpadUp, (buttonMask & NexusProtocol.BtnDpadUp) != 0);
        SetBorderActive(BtnDpadDown, (buttonMask & NexusProtocol.BtnDpadDown) != 0);
        SetBorderActive(BtnDpadLeft, (buttonMask & NexusProtocol.BtnDpadLeft) != 0);
        SetBorderActive(BtnDpadRight, (buttonMask & NexusProtocol.BtnDpadRight) != 0);

        string activeNames = NexusProtocol.FormatButtons(buttonMask);
        string src = string.IsNullOrWhiteSpace(deviceName) ? "Standby" : deviceName;
        LayoutActiveSummary.Text = $"{src} • Mask 0x{buttonMask:X4} ({activeNames})";
        LayoutStickReadout.Text = $"L ({leftStickX:F2}, {leftStickY:F2})  •  R ({rightStickX:F2}, {rightStickY:F2})";
    }

    private uint ResolveSlotBit(string slotTag) => slotTag switch
    {
        "grip" => NexusProtocol.BtnGrip,
        "trigger" => NexusProtocol.BtnTrigger,
        "l3" => NexusProtocol.BtnThumbL,
        "r3" => NexusProtocol.BtnThumbR,
        "menu" => NexusProtocol.BtnMenu,
        "face_top" => _resolvedSwitchPro ? NexusProtocol.BtnX : NexusProtocol.BtnY,
        "face_left" => _resolvedSwitchPro ? NexusProtocol.BtnY : NexusProtocol.BtnX,
        "face_right" => _resolvedSwitchPro ? NexusProtocol.BtnA : NexusProtocol.BtnB,
        "face_bottom" => _resolvedSwitchPro ? NexusProtocol.BtnB : NexusProtocol.BtnA,
        _ => NexusProtocol.BtnA
    };

    private string ResolveSlotDisplayName(string slotTag) => slotTag switch
    {
        "grip" => _resolvedSwitchPro ? "L / ZL" : "LB / LT",
        "trigger" => _resolvedSwitchPro ? "R / ZR" : "RB / RT",
        "l3" => "L3",
        "r3" => "R3",
        "menu" => _resolvedSwitchPro ? "+" : "Menu",
        "face_top" => _resolvedSwitchPro ? "X" : "Y",
        "face_left" => _resolvedSwitchPro ? "Y" : "X",
        "face_right" => _resolvedSwitchPro ? "A" : "B",
        "face_bottom" => _resolvedSwitchPro ? "B" : "A",
        _ => "Button"
    };

    private void RefreshBindingVisuals()
    {
        UpdateSlotCallout(BindLeftShoulderText, "grip", _resolvedSwitchPro ? "L" : "LB");
        UpdateSlotCallout(BindRightShoulderText, "trigger", _resolvedSwitchPro ? "R" : "RB");
        UpdateSlotCallout(BindL3Text, "l3", "L3");
        UpdateSlotCallout(BindR3Text, "r3", "R3");
        UpdateSlotCallout(BindMenuText, "menu", _resolvedSwitchPro ? "+" : "Menu");
        UpdateSlotCallout(BindFaceTopText, "face_top", _resolvedSwitchPro ? "X" : "Y");
        UpdateSlotCallout(BindFaceLeftText, "face_left", _resolvedSwitchPro ? "Y" : "X");
        UpdateSlotCallout(BindFaceRightText, "face_right", _resolvedSwitchPro ? "A" : "B");
        UpdateSlotCallout(BindFaceBottomText, "face_bottom", _resolvedSwitchPro ? "B" : "A");

        // Move selection halo onto the chosen button
        (double cx, double cy, double size) = _selectedSlotTag switch
        {
            "grip" => (175.0, 48.0, 52.0),
            "trigger" => (438.0, 48.0, 52.0),
            "l3" => (180.0, 126.0, 56.0),
            "r3" => (360.0, 192.0, 56.0),
            "menu" => (_resolvedSwitchPro ? 370.0 : 351.0, _resolvedSwitchPro ? 88.0 : 125.0, 32.0),
            "face_top" => (440.0, 100.0, 38.0),
            "face_left" => (408.0, 128.0, 38.0),
            "face_right" => (472.0, 128.0, 38.0),
            "face_bottom" => (440.0, 156.0, 38.0),
            _ => (472.0, 128.0, 38.0)
        };
        SelectionHalo.Width = size;
        SelectionHalo.Height = size;
        Canvas.SetLeft(SelectionHalo, cx - size / 2.0);
        Canvas.SetTop(SelectionHalo, cy - size / 2.0);

        uint selSrc = ResolveSlotBit(_selectedSlotTag);
        uint selDst = _currentMapping.TryGetValue(selSrc, out uint mapped) ? mapped : selSrc;
        string dstLabel = DesktopGamepadKeyMapper.TargetActions.FirstOrDefault(a => a.Bit == selDst).Label ?? "Default";
        SelectedKeyBindLabel.Text = $"Selected Diagram Button: {ResolveSlotDisplayName(_selectedSlotTag)}  ->  {dstLabel}";

        foreach (var (btn, actionBit) in _actionChips)
        {
            bool active = actionBit == selDst;
            btn.Background = active ? ModeActiveBg : ModeIdleBg;
            btn.Foreground = active ? WhiteBrush : MutedBrush;
        }
    }

    private void UpdateSlotCallout(TextBlock tb, string slotTag, string keyLabel)
    {
        uint srcBit = ResolveSlotBit(slotTag);
        uint dstBit = _currentMapping.TryGetValue(srcBit, out uint mapped) ? mapped : srcBit;
        tb.Text = $"{keyLabel} -> {DesktopGamepadKeyMapper.FormatShortTag(dstBit)}";
        if (_selectedSlotTag == slotTag)
        {
            tb.Foreground = SelectedBindBrush;
        }
        else if (dstBit != srcBit)
        {
            tb.Foreground = CustomBindBrush;
        }
        else
        {
            tb.Foreground = DefaultBindBrush;
        }
    }

    private void ApplyModeVisuals()
    {
        bool sw = _resolvedSwitchPro;

        WireframeTitleText.Text = sw ? "Nintendo Switch Pro Controller" : "XInput Controller #1";
        SwitchShellGroup.Visibility = sw ? Visibility.Visible : Visibility.Collapsed;
        SwitchCenterButtons.Visibility = sw ? Visibility.Visible : Visibility.Collapsed;
        XInputShellGroup.Visibility = sw ? Visibility.Collapsed : Visibility.Visible;
        XInputCenterButtons.Visibility = sw ? Visibility.Collapsed : Visibility.Visible;

        LblLeftBumper.Text = sw ? "L" : "LB";
        LblRightBumper.Text = sw ? "R" : "RB";
        LblLeftTrigger.Text = sw ? "ZL" : "LT";
        LblRightTrigger.Text = sw ? "ZR" : "RT";

        FaceTopLabel.Text = sw ? "X" : "Y";
        FaceLeftLabel.Text = sw ? "Y" : "X";
        FaceRightLabel.Text = sw ? "A" : "B";
        FaceBottomLabel.Text = sw ? "B" : "A";

        StyleModeButton(BtnModeAuto, _selection == LayoutSelection.Auto);
        StyleModeButton(BtnModeSwitch, _selection == LayoutSelection.SwitchPro);
        StyleModeButton(BtnModeXInput, _selection == LayoutSelection.XInput);
    }

    private static void StyleModeButton(Button btn, bool active)
    {
        btn.Background = active ? ModeActiveBg : ModeIdleBg;
        btn.Foreground = active ? WhiteBrush : MutedBrush;
    }

    private static void SetShapeActive(Shape shape, bool active)
    {
        shape.Fill = active ? ActiveAltFill : IdleFill;
        shape.Stroke = active ? ActiveStroke : IdleStroke;
    }

    private static void SetBorderActive(Border border, bool active)
    {
        border.Background = active ? ActiveAltFill : IdleFill;
        border.BorderBrush = active ? ActiveStroke : IdleStroke;
    }
}

package com.nexusvr.mobile.ui.components

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexusvr.mobile.device.GamepadInputKey
import com.nexusvr.mobile.device.GamepadKeyMappings
import com.nexusvr.mobile.device.GamepadVrAction
import com.nexusvr.mobile.protocol.NexusProtocol
import com.nexusvr.mobile.ui.theme.NexusBlue
import com.nexusvr.mobile.ui.theme.NexusCyan
import com.nexusvr.mobile.ui.theme.NexusSuccess
import com.nexusvr.mobile.ui.theme.NexusTextPrimary
import com.nexusvr.mobile.ui.theme.NexusTextSecondary

enum class ControllerLayoutStyle(val label: String) {
    AUTO("Auto"),
    SWITCH_PRO("Switch Pro"),
    XINPUT("XInput #1")
}

private data class DiagramTarget(
    val key: GamepadInputKey,
    val cx: Float,
    val cy: Float,
    val hitRadius: Float
)

/**
 * Interactive wireframe controller visualizer supporting both Nintendo Switch Pro and
 * XInput #1 outlines with live telemetry highlights and tap-to-bind diagram key mapping.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ControllerLayoutCard(
    deviceName: String,
    buttonMask: Int,
    leftX: Float,
    leftY: Float,
    rightX: Float,
    rightY: Float,
    leftTrigger: Float,
    rightTrigger: Float,
    activeLabels: String,
    keyMapping: Map<GamepadInputKey, GamepadVrAction> = GamepadKeyMappings.defaultMap(),
    onRemapKey: (GamepadInputKey, GamepadVrAction) -> Unit = { _, _ -> },
    onResetMapping: () -> Unit = {}
) {
    var mode by remember { mutableStateOf(ControllerLayoutStyle.AUTO) }
    var selectedKey by remember { mutableStateOf(GamepadInputKey.BTN_A) }

    val resolvedSwitch = when (mode) {
        ControllerLayoutStyle.SWITCH_PRO -> true
        ControllerLayoutStyle.XINPUT -> false
        ControllerLayoutStyle.AUTO -> {
            val lower = deviceName.lowercase()
            lower.contains("switch") || lower.contains("pro controller") || lower.contains("cosmic")
        }
    }

    val targets = remember(resolvedSwitch) {
        listOf(
            DiagramTarget(GamepadInputKey.BTN_LT, 184f, 44f, 44f),
            DiagramTarget(GamepadInputKey.BTN_RT, 436f, 44f, 44f),
            DiagramTarget(GamepadInputKey.BTN_L3, 180f, 126f, 38f),
            DiagramTarget(GamepadInputKey.BTN_R3, 360f, 192f, 38f),
            DiagramTarget(
                GamepadInputKey.BTN_MENU,
                if (resolvedSwitch) 370f else 352f,
                if (resolvedSwitch) 88f else 125f,
                26f
            ),
            DiagramTarget(if (resolvedSwitch) GamepadInputKey.BTN_X else GamepadInputKey.BTN_Y, 440f, 98f, 22f),
            DiagramTarget(if (resolvedSwitch) GamepadInputKey.BTN_Y else GamepadInputKey.BTN_X, 408f, 126f, 22f),
            DiagramTarget(if (resolvedSwitch) GamepadInputKey.BTN_A else GamepadInputKey.BTN_B, 472f, 126f, 22f),
            DiagramTarget(if (resolvedSwitch) GamepadInputKey.BTN_B else GamepadInputKey.BTN_A, 440f, 154f, 22f)
        )
    }

    NexusCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                Text("Controller Layout & Key Binding", fontWeight = FontWeight.SemiBold, fontSize = 15.sp, color = NexusTextPrimary)
                Text(
                    text = if (resolvedSwitch) "Switch Pro • Tap any button on diagram to bind" else "XInput #1 • Tap any button on diagram to bind",
                    fontSize = 12.sp,
                    color = NexusTextSecondary
                )
            }
            StatusPill(
                label = if (buttonMask != 0) activeLabels else "Idle",
                color = if (buttonMask != 0) NexusSuccess else NexusCyan
            )
        }

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            ControllerLayoutStyle.entries.forEach { option ->
                NeumorphicChip(
                    label = option.label,
                    selected = mode == option,
                    onClick = { mode = option }
                )
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(Color(0xFF070A0F))
                .border(1.dp, Color(0xFF1E293B), RoundedCornerShape(14.dp))
                .padding(8.dp)
        ) {
            val labelPaint = remember {
                Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    textAlign = Paint.Align.CENTER
                    typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                }
            }

            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(620f / 350f)
                    .pointerInput(targets) {
                        detectTapGestures { tap ->
                            val vx = tap.x * 620f / size.width.coerceAtLeast(1)
                            val vy = tap.y * 350f / size.height.coerceAtLeast(1)
                            val hit = targets
                                .map { t ->
                                    val dx = vx - t.cx
                                    val dy = vy - t.cy
                                    t to (dx * dx + dy * dy)
                                }
                                .filter { (t, d2) -> d2 <= t.hitRadius * t.hitRadius }
                                .minByOrNull { (_, d2) -> d2 }
                                ?.first
                            if (hit != null) {
                                selectedKey = hit.key
                            }
                        }
                    }
            ) {
                val sx = size.width / 620f
                val sy = size.height / 350f
                val ox = 30f
                fun px(x: Float) = (x + ox) * sx
                fun rawPx(x: Float) = x * sx
                fun py(y: Float) = y * sy
                fun sc(v: Float) = v * ((sx + sy) * 0.5f)

                val wireColor = Color(0xFFE2E8F0)
                val mutedWire = Color(0xFF475569)
                val idleFill = Color(0xFF111827)
                val wellFill = Color(0xFF0B1220)
                val activeGreen = NexusSuccess
                val activeCyan = NexusCyan
                val defaultMap = GamepadKeyMappings.defaultMap()

                fun resolvedAction(k: GamepadInputKey): GamepadVrAction =
                    keyMapping[k] ?: defaultMap[k] ?: GamepadVrAction.NONE

                val isTrig = (buttonMask and NexusProtocol.BTN_TRIGGER) != 0 || rightTrigger > 0.25f
                val isGrip = (buttonMask and NexusProtocol.BTN_GRIP) != 0 || leftTrigger > 0.25f
                val isA = (buttonMask and NexusProtocol.BTN_A) != 0
                val isB = (buttonMask and NexusProtocol.BTN_B) != 0
                val isX = (buttonMask and NexusProtocol.BTN_X) != 0
                val isY = (buttonMask and NexusProtocol.BTN_Y) != 0
                val isMenu = (buttonMask and NexusProtocol.BTN_MENU) != 0
                val isL3 = (buttonMask and NexusProtocol.BTN_THUMB_L) != 0
                val isR3 = (buttonMask and NexusProtocol.BTN_THUMB_R) != 0

                // Title
                labelPaint.color = android.graphics.Color.rgb(226, 232, 240)
                labelPaint.textSize = sc(16f)
                drawContext.canvas.nativeCanvas.drawText(
                    if (resolvedSwitch) "Nintendo Switch Pro Controller" else "XInput Controller #1",
                    px(280f),
                    py(18f),
                    labelPaint
                )

                // Top Triggers & Bumpers
                drawShoulder(
                    cx = px(154f), cy = py(44f), w = rawPx(74f), h = py(20f),
                    label = if (resolvedSwitch) "L / ZL" else "LB / LT",
                    active = isGrip, activeColor = activeGreen, idleFill = idleFill, wire = wireColor,
                    paint = labelPaint, textPx = sc(10f), strokePx = sc(2f)
                )
                drawShoulder(
                    cx = px(406f), cy = py(44f), w = rawPx(74f), h = py(20f),
                    label = if (resolvedSwitch) "R / ZR" else "RB / RT",
                    active = isTrig, activeColor = activeGreen, idleFill = idleFill, wire = wireColor,
                    paint = labelPaint, textPx = sc(10f), strokePx = sc(2f)
                )

                // Outer Controller Shell
                val shell = Path().apply {
                    if (resolvedSwitch) {
                        moveTo(px(160f), py(58f))
                        quadraticTo(px(280f), py(48f), px(400f), py(58f))
                        cubicTo(px(435f), py(63f), px(455f), py(85f), px(465f), py(122f))
                        cubicTo(px(482f), py(190f), px(495f), py(270f), px(468f), py(308f))
                        cubicTo(px(446f), py(332f), px(410f), py(322f), px(390f), py(280f))
                        lineTo(px(365f), py(244f))
                        quadraticTo(px(280f), py(240f), px(195f), py(244f))
                        lineTo(px(170f), py(280f))
                        cubicTo(px(150f), py(322f), px(114f), py(332f), px(92f), py(308f))
                        cubicTo(px(65f), py(270f), px(78f), py(190f), px(95f), py(122f))
                        cubicTo(px(105f), py(85f), px(125f), py(63f), px(160f), py(58f))
                        close()
                    } else {
                        moveTo(px(142f), py(58f))
                        quadraticTo(px(178f), py(46f), px(216f), py(66f))
                        lineTo(px(344f), py(66f))
                        quadraticTo(px(382f), py(46f), px(418f), py(58f))
                        cubicTo(px(450f), py(72f), px(468f), py(110f), px(476f), py(162f))
                        cubicTo(px(488f), py(236f), px(492f), py(300f), px(456f), py(324f))
                        cubicTo(px(430f), py(336f), px(398f), py(312f), px(372f), py(262f))
                        quadraticTo(px(354f), py(244f), px(328f), py(244f))
                        lineTo(px(232f), py(244f))
                        quadraticTo(px(206f), py(244f), px(188f), py(262f))
                        cubicTo(px(162f), py(312f), px(130f), py(336f), px(104f), py(324f))
                        cubicTo(px(68f), py(300f), px(72f), py(236f), px(84f), py(162f))
                        cubicTo(px(92f), py(110f), px(110f), py(72f), px(142f), py(58f))
                        close()
                    }
                }
                drawPath(shell, color = Color(0xFF090D14), style = Fill)
                drawPath(shell, color = wireColor, style = Stroke(width = sc(3f), cap = StrokeCap.Round, join = StrokeJoin.Round))

                if (resolvedSwitch) {
                    drawLine(mutedWire, Offset(px(95f), py(128f)), Offset(px(178f), py(246f)), strokeWidth = sc(1.6f))
                    drawLine(mutedWire, Offset(px(465f), py(128f)), Offset(px(382f), py(246f)), strokeWidth = sc(1.6f))
                    drawMiniBtn(px(220f), py(88f), sc(10f), "—", false, activeGreen, idleFill, wireColor, labelPaint, sc(11f), sc(1.6f))
                    drawMiniBtn(px(340f), py(88f), sc(10f), "+", isMenu, activeGreen, idleFill, wireColor, labelPaint, sc(12f), sc(1.6f))
                    drawMiniBtn(px(238f), py(124f), sc(9f), "◎", false, activeGreen, idleFill, wireColor, labelPaint, sc(10f), sc(1.6f))
                    drawMiniBtn(px(322f), py(124f), sc(10f), "⌂", false, activeGreen, idleFill, wireColor, labelPaint, sc(11f), sc(1.6f))
                    labelPaint.color = android.graphics.Color.rgb(203, 213, 225)
                    labelPaint.textSize = sc(10f)
                    drawContext.canvas.nativeCanvas.drawText("SWITCH", px(280f), py(96f), labelPaint)
                } else {
                    val trim = Path().apply {
                        moveTo(px(206f), py(66f))
                        quadraticTo(px(226f), py(104f), px(280f), py(104f))
                        quadraticTo(px(334f), py(104f), px(354f), py(66f))
                    }
                    drawPath(trim, color = mutedWire, style = Stroke(width = sc(1.6f)))
                    drawMiniBtn(px(280f), py(82f), sc(17f), "X", false, activeGreen, idleFill, wireColor, labelPaint, sc(16f), sc(2f))
                    drawMiniBtn(px(238f), py(125f), sc(10f), "❐", false, activeGreen, idleFill, wireColor, labelPaint, sc(10f), sc(1.6f))
                    drawMiniBtn(px(322f), py(125f), sc(10f), "☰", isMenu, activeGreen, idleFill, wireColor, labelPaint, sc(11f), sc(1.6f))
                    drawCircle(color = mutedWire, radius = sc(31f), center = Offset(px(196f), py(184f)), style = Stroke(width = sc(1.6f)))
                }

                // Sticks & D-Pad
                drawStick(
                    cx = px(150f), cy = py(126f), wellR = sc(32f),
                    stickX = leftX, stickY = leftY, clicked = isL3,
                    wellFill = wellFill, activeColor = NexusBlue, dotColor = activeCyan, wire = wireColor, strokePx = sc(2f)
                )
                drawStick(
                    cx = px(330f), cy = py(192f), wellR = sc(32f),
                    stickX = rightX, stickY = rightY, clicked = isR3,
                    wellFill = wellFill, activeColor = NexusBlue, dotColor = activeCyan, wire = wireColor, strokePx = sc(2f)
                )

                drawDpadArm(px(188f), py(155f), rawPx(16f), py(20f), (buttonMask and NexusProtocol.BTN_DPAD_UP) != 0, activeGreen, idleFill, wireColor, sc(1.8f))
                drawDpadArm(px(188f), py(193f), rawPx(16f), py(20f), (buttonMask and NexusProtocol.BTN_DPAD_DOWN) != 0, activeGreen, idleFill, wireColor, sc(1.8f))
                drawDpadArm(px(168f), py(176f), rawPx(20f), py(16f), (buttonMask and NexusProtocol.BTN_DPAD_LEFT) != 0, activeGreen, idleFill, wireColor, sc(1.8f))
                drawDpadArm(px(204f), py(176f), rawPx(20f), py(16f), (buttonMask and NexusProtocol.BTN_DPAD_RIGHT) != 0, activeGreen, idleFill, wireColor, sc(1.8f))

                // Face Buttons Diamond (Switch: X/Y/A/B vs XInput: Y/X/B/A)
                val topLbl = if (resolvedSwitch) "X" else "Y"
                val leftLbl = if (resolvedSwitch) "Y" else "X"
                val rightLbl = if (resolvedSwitch) "A" else "B"
                val botLbl = if (resolvedSwitch) "B" else "A"

                val topKey = if (resolvedSwitch) GamepadInputKey.BTN_X else GamepadInputKey.BTN_Y
                val leftKey = if (resolvedSwitch) GamepadInputKey.BTN_Y else GamepadInputKey.BTN_X
                val rightKey = if (resolvedSwitch) GamepadInputKey.BTN_A else GamepadInputKey.BTN_B
                val botKey = if (resolvedSwitch) GamepadInputKey.BTN_B else GamepadInputKey.BTN_A

                drawMiniBtn(px(410f), py(98f), sc(14f), topLbl, if (resolvedSwitch) isX else isY, activeGreen, idleFill, wireColor, labelPaint, sc(13f), sc(2.1f))
                drawMiniBtn(px(378f), py(126f), sc(14f), leftLbl, if (resolvedSwitch) isY else isX, activeGreen, idleFill, wireColor, labelPaint, sc(13f), sc(2.1f))
                drawMiniBtn(px(442f), py(126f), sc(14f), rightLbl, if (resolvedSwitch) isA else isB, activeGreen, idleFill, wireColor, labelPaint, sc(13f), sc(2.1f))
                drawMiniBtn(px(410f), py(154f), sc(14f), botLbl, if (resolvedSwitch) isB else isA, activeGreen, idleFill, wireColor, labelPaint, sc(13f), sc(2.1f))

                // Callout Badges Showing Live Bindings Directly Beside Buttons
                val topAct = resolvedAction(topKey)
                val leftAct = resolvedAction(leftKey)
                val rightAct = resolvedAction(rightKey)
                val botAct = resolvedAction(botKey)
                val ltAct = resolvedAction(GamepadInputKey.BTN_LT)
                val rtAct = resolvedAction(GamepadInputKey.BTN_RT)
                val l3Act = resolvedAction(GamepadInputKey.BTN_L3)
                val r3Act = resolvedAction(GamepadInputKey.BTN_R3)
                val menuAct = resolvedAction(GamepadInputKey.BTN_MENU)

                drawBindingBadge(rawPx(56f), py(32f), rawPx(94f), py(20f), "${if (resolvedSwitch) "L" else "LB"}->${ltAct.shortTag}", selectedKey == GamepadInputKey.BTN_LT, ltAct != defaultMap[GamepadInputKey.BTN_LT], labelPaint, sc(9.5f))
                drawBindingBadge(rawPx(564f), py(32f), rawPx(94f), py(20f), "${if (resolvedSwitch) "R" else "RB"}->${rtAct.shortTag}", selectedKey == GamepadInputKey.BTN_RT, rtAct != defaultMap[GamepadInputKey.BTN_RT], labelPaint, sc(9.5f))
                drawBindingBadge(rawPx(52f), py(126f), rawPx(82f), py(20f), "L3->${l3Act.shortTag}", selectedKey == GamepadInputKey.BTN_L3, l3Act != defaultMap[GamepadInputKey.BTN_L3], labelPaint, sc(9.5f))
                drawBindingBadge(rawPx(310f), py(152f), rawPx(88f), py(19f), "M->${menuAct.shortTag}", selectedKey == GamepadInputKey.BTN_MENU, menuAct != defaultMap[GamepadInputKey.BTN_MENU], labelPaint, sc(9.5f))
                drawBindingBadge(rawPx(360f), py(240f), rawPx(82f), py(20f), "R3->${r3Act.shortTag}", selectedKey == GamepadInputKey.BTN_R3, r3Act != defaultMap[GamepadInputKey.BTN_R3], labelPaint, sc(9.5f))
                drawBindingBadge(rawPx(566f), py(90f), rawPx(94f), py(19f), "$topLbl->${topAct.shortTag}", selectedKey == topKey, topAct != defaultMap[topKey], labelPaint, sc(9.5f))
                drawBindingBadge(rawPx(566f), py(114f), rawPx(94f), py(19f), "$leftLbl->${leftAct.shortTag}", selectedKey == leftKey, leftAct != defaultMap[leftKey], labelPaint, sc(9.5f))
                drawBindingBadge(rawPx(566f), py(138f), rawPx(94f), py(19f), "$rightLbl->${rightAct.shortTag}", selectedKey == rightKey, rightAct != defaultMap[rightKey], labelPaint, sc(9.5f))
                drawBindingBadge(rawPx(566f), py(162f), rawPx(94f), py(19f), "$botLbl->${botAct.shortTag}", selectedKey == botKey, botAct != defaultMap[botKey], labelPaint, sc(9.5f))

                // Selection Dashed Ring on Currently Picked Diagram Button
                val selTarget = targets.firstOrNull { it.key == selectedKey }
                if (selTarget != null) {
                    val haloR = when (selectedKey) {
                        GamepadInputKey.BTN_L3, GamepadInputKey.BTN_R3 -> sc(37f)
                        GamepadInputKey.BTN_LT, GamepadInputKey.BTN_RT -> sc(28f)
                        else -> sc(20f)
                    }
                    drawCircle(
                        color = activeCyan,
                        radius = haloR,
                        center = Offset(rawPx(selTarget.cx), py(selTarget.cy)),
                        style = Stroke(
                            width = sc(2.4f),
                            pathEffect = PathEffect.dashPathEffect(floatArrayOf(sc(6f), sc(4f)))
                        )
                    )
                }
            }
        }

        // Inline In-Diagram Key Binding Editor
        val boundAction = keyMapping[selectedKey] ?: GamepadKeyMappings.defaultMap()[selectedKey] ?: GamepadVrAction.NONE
        NeumorphicWell {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Bind ${selectedKey.fullLabel} -> ${boundAction.label}",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = NexusCyan
                )
                NeumorphicChip(
                    selected = false,
                    onClick = onResetMapping,
                    label = "Reset"
                )
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                GamepadVrAction.entries.forEach { action ->
                    NeumorphicChip(
                        selected = boundAction == action,
                        onClick = { onRemapKey(selectedKey, action) },
                        label = action.label
                    )
                }
            }
        }
    }
}

private fun DrawScope.drawBindingBadge(
    cx: Float,
    cy: Float,
    w: Float,
    h: Float,
    text: String,
    selected: Boolean,
    customized: Boolean,
    paint: Paint,
    textPx: Float
) {
    val bg = Color(0xFF0F172A)
    val borderColor = when {
        selected -> NexusCyan
        customized -> Color(0xFFFBBF24)
        else -> Color(0xFF334155)
    }
    drawRoundRect(
        color = bg,
        topLeft = Offset(cx - w / 2f, cy - h / 2f),
        size = Size(w, h),
        cornerRadius = CornerRadius(h * 0.28f, h * 0.28f)
    )
    drawRoundRect(
        color = borderColor,
        topLeft = Offset(cx - w / 2f, cy - h / 2f),
        size = Size(w, h),
        cornerRadius = CornerRadius(h * 0.28f, h * 0.28f),
        style = Stroke(width = if (selected) 2.5f else 1.5f)
    )
    paint.color = when {
        selected -> android.graphics.Color.rgb(56, 189, 248)
        customized -> android.graphics.Color.rgb(251, 191, 36)
        else -> android.graphics.Color.rgb(148, 163, 184)
    }
    paint.textSize = textPx
    drawContext.canvas.nativeCanvas.drawText(text, cx, cy + textPx * 0.35f, paint)
}

private fun DrawScope.drawShoulder(
    cx: Float,
    cy: Float,
    w: Float,
    h: Float,
    label: String,
    active: Boolean,
    activeColor: Color,
    idleFill: Color,
    wire: Color,
    paint: Paint,
    textPx: Float,
    strokePx: Float
) {
    drawRoundRect(
        color = if (active) activeColor else idleFill,
        topLeft = Offset(cx - w / 2f, cy - h / 2f),
        size = Size(w, h),
        cornerRadius = CornerRadius(h * 0.4f, h * 0.4f)
    )
    drawRoundRect(
        color = if (active) NexusCyan else wire,
        topLeft = Offset(cx - w / 2f, cy - h / 2f),
        size = Size(w, h),
        cornerRadius = CornerRadius(h * 0.4f, h * 0.4f),
        style = Stroke(width = strokePx)
    )
    paint.color = android.graphics.Color.WHITE
    paint.textSize = textPx
    drawContext.canvas.nativeCanvas.drawText(label, cx, cy + textPx * 0.35f, paint)
}

private fun DrawScope.drawMiniBtn(
    cx: Float,
    cy: Float,
    r: Float,
    label: String,
    active: Boolean,
    activeColor: Color,
    idleFill: Color,
    wire: Color,
    paint: Paint,
    textPx: Float,
    strokePx: Float
) {
    drawCircle(color = if (active) activeColor else idleFill, radius = r, center = Offset(cx, cy))
    drawCircle(color = if (active) NexusCyan else wire, radius = r, center = Offset(cx, cy), style = Stroke(width = strokePx))
    paint.color = android.graphics.Color.WHITE
    paint.textSize = textPx
    drawContext.canvas.nativeCanvas.drawText(label, cx, cy + textPx * 0.35f, paint)
}

private fun DrawScope.drawStick(
    cx: Float,
    cy: Float,
    wellR: Float,
    stickX: Float,
    stickY: Float,
    clicked: Boolean,
    wellFill: Color,
    activeColor: Color,
    dotColor: Color,
    wire: Color,
    strokePx: Float
) {
    drawCircle(color = if (clicked) activeColor else wellFill, radius = wellR, center = Offset(cx, cy))
    drawCircle(color = Color(0xFF94A3B8), radius = wellR, center = Offset(cx, cy), style = Stroke(width = strokePx * 0.9f))
    drawCircle(color = if (clicked) NexusCyan else wire, radius = wellR * 0.68f, center = Offset(cx, cy), style = Stroke(width = strokePx))

    val dx = stickX.coerceIn(-1f, 1f) * (wellR * 0.42f)
    val dy = -stickY.coerceIn(-1f, 1f) * (wellR * 0.42f)
    drawCircle(color = dotColor, radius = wellR * 0.30f, center = Offset(cx + dx, cy + dy))
}

private fun DrawScope.drawDpadArm(
    left: Float,
    top: Float,
    w: Float,
    h: Float,
    active: Boolean,
    activeColor: Color,
    idleFill: Color,
    wire: Color,
    strokePx: Float
) {
    val cr = minOf(w, h) * 0.2f
    drawRoundRect(
        color = if (active) activeColor else idleFill,
        topLeft = Offset(left, top),
        size = Size(w, h),
        cornerRadius = CornerRadius(cr, cr)
    )
    drawRoundRect(
        color = if (active) NexusCyan else wire,
        topLeft = Offset(left, top),
        size = Size(w, h),
        cornerRadius = CornerRadius(cr, cr),
        style = Stroke(width = strokePx)
    )
}

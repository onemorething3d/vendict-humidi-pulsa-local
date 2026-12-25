package io.github.onemorething3d.pulsa.ui

import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.composed
import kotlin.math.abs
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

val R4 = RoundedCornerShape(4.dp)

/** White card: radius 4, 1 dp #F2F2F5 border, faint shadow (the Vendict "Box"). */
@Composable
fun Card(
    modifier: Modifier = Modifier,
    padding: Dp = 16.dp,
    gap: Dp = 12.dp,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier
            .fillMaxWidth()
            .shadow(2.dp, R4, ambientColor = Color(0x26AAAAAA), spotColor = Color(0x26AAAAAA))
            .clip(R4)
            .background(C.card)
            .border(1.dp, C.line, R4)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(padding),
        verticalArrangement = Arrangement.spacedBy(gap),
        content = content,
    )
}

@Composable
fun SectionTitle(title: String, icon: ImageVector? = null, right: (@Composable () -> Unit)? = null) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        if (icon != null) {
            Icon(icon, null, tint = C.text, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(6.dp))
        }
        Text(title, style = T.section, modifier = Modifier.weight(1f))
        right?.invoke()
    }
}

@Composable
fun SubLabel(title: String, right: (@Composable () -> Unit)? = null) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Text(title, style = T.sub, modifier = Modifier.weight(1f))
        right?.invoke()
    }
}

@Composable
fun Hint(text: String, modifier: Modifier = Modifier, color: Color = C.sub, align: TextAlign? = null, maxLines: Int = Int.MAX_VALUE) =
    Text(text, style = T.hint.copy(lineBreak = androidx.compose.ui.text.style.LineBreak.Paragraph), color = color, modifier = modifier, textAlign = align, maxLines = maxLines, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)

/** Disabled look: 40 % opacity and no touches. */
@Composable
fun Dim(dimmed: Boolean, content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.alpha(if (dimmed) 0.4f else 1f).then(
            if (dimmed) Modifier.pointerInput(Unit) { awaitEachGesture { awaitFirstDown(pass = androidx.compose.ui.input.pointer.PointerEventPass.Initial).consume() } }
            else Modifier,
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        content = content,
    )
}

/** Fixed-width label at the left of a control row ("분사", "밝기" …), so rows line up. */
@Composable
fun RowLabel(text: String) = Text(text, style = T.sub, color = C.sub, maxLines = 1, modifier = Modifier.width(44.dp))

@Composable
fun Divider() = Box(Modifier.fillMaxWidth().height(1.dp).background(C.line))

/** Segmented control: 40 dp track, white selected chip with 1 dp border. */
@Composable
fun <T> Segmented(options: List<Pair<T, String>>, selected: T?, enabled: Boolean = true, modifier: Modifier = Modifier, onSelect: (T) -> Unit) {
    val haptic = LocalHapticFeedback.current
    BoxWithConstraints(modifier.fillMaxWidth().height(40.dp).clip(R4).background(C.track).padding(2.dp)) {
        val w = maxWidth / options.size
        val idx = options.indexOfFirst { it.first == selected }
        val x by animateDpAsState(w * idx.coerceAtLeast(0), tween(220), label = "seg")
        if (idx >= 0) Box(
            Modifier.offset(x = x).width(w).height(36.dp).clip(R4).background(C.card).border(1.dp, C.line, R4),
        )
        Row(Modifier.fillMaxSize()) {
            options.forEach { (v, label) ->
                val sel = v == selected
                Box(
                    Modifier.weight(1f).height(36.dp).clip(R4)
                        .clickable(enabled = enabled && !sel, role = Role.RadioButton) {
                            haptic.performHapticFeedback(HapticFeedbackType.SegmentTick); onSelect(v)
                        },
                    contentAlignment = Alignment.Center,
                ) { Text(label, style = if (sel) T.bodyM else T.body, color = if (sel) C.text else C.sub, maxLines = 1) }
            }
        }
    }
}

/** Hold for [ms] (1 s) without moving: vibrate and call [onHold]; the rest of that touch is swallowed so the
 *  tap underneath doesn't also fire. Moving (scrolling) or lifting earlier does nothing. */
fun Modifier.holdToAsk(enabled: Boolean = true, ms: Long = 1_000, onHold: () -> Unit): Modifier = if (!enabled) this else composed {
    // The vibrator directly: view haptics follow the phone's "touch vibration" setting and may be silent.
    val ctx = LocalContext.current
    val buzz = remember(ctx) {
        {
            ctx.getSystemService(android.os.VibratorManager::class.java)?.defaultVibrator
                ?.vibrate(android.os.VibrationEffect.createPredefined(android.os.VibrationEffect.EFFECT_HEAVY_CLICK))
            Unit
        }
    }
    val cb by rememberUpdatedState(onHold)
    pointerInput(ms) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val slop = viewConfiguration.touchSlop
            val ended = withTimeoutOrNull(ms) {
                while (true) {
                    val ev = awaitPointerEvent(PointerEventPass.Initial)
                    val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                    if (!ch.pressed || ch.isConsumed || (ch.position - down.position).getDistance() > slop) break
                }
                true
            }
            if (ended == null) {
                buzz()
                cb()
                while (true) {
                    val ev = awaitPointerEvent(PointerEventPass.Initial)
                    ev.changes.forEach { it.consume() }
                    if (ev.changes.none { it.pressed }) break
                }
            }
        }
    }
}

/**
 * Title + description on the left, switch on the right: the description wraps before the switch
 * (its own column), so the text never runs under it. [hint] goes under the title.
 */
@Composable
fun SwitchRow(
    title: String, on: Boolean, enabled: Boolean = true, modifier: Modifier = Modifier,
    onChange: (Boolean) -> Unit, hint: @Composable ColumnScope.() -> Unit = {},
) = Row(modifier, verticalAlignment = Alignment.CenterVertically) {
    Column(Modifier.weight(1f).padding(end = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, style = T.body)
        hint()
    }
    Toggle(on, small = true, enabled = enabled, tight = true, onChange = onChange)
}

/**
 * Animated toggle. Large 60x32 (knob 28), small 42x24 (knob 20).
 * [tight]: no extra height for the touch target — for a row inside a card that is itself tappable,
 * so the row is as tall as its text and the card's padding looks even.
 */
@Composable
fun Toggle(on: Boolean, small: Boolean = false, enabled: Boolean = true, tight: Boolean = false, onChange: (Boolean) -> Unit) {
    val haptic = LocalHapticFeedback.current
    val w = if (small) 42.dp else 60.dp
    val h = if (small) 24.dp else 32.dp
    val knob = if (small) 20.dp else 28.dp
    val travel = w - knob - 4.dp
    val x by animateDpAsState(if (on) travel else 0.dp, tween(200), label = "knob")
    val bg by animateColorAsState(if (on) C.toggleOn else C.toggleOff, tween(200), label = "track")
    val kc by animateColorAsState(if (on) C.toggleKnobOn else C.toggleKnobOff, tween(200), label = "knobc")
    // Visual track stays Vendict-sized; the touch target is padded out to at least 48 dp.
    Box(
        Modifier
            .toggleable(on, enabled = enabled, role = Role.Switch, interactionSource = remember { MutableInteractionSource() }, indication = null) {
                haptic.performHapticFeedback(if (on) HapticFeedbackType.ToggleOff else HapticFeedbackType.ToggleOn); onChange(it)
            }
            .padding(vertical = if (tight) 0.dp else (48.dp - h) / 2, horizontal = if (tight) 0.dp else 4.dp),
    ) {
        Box(Modifier.size(w, h).alpha(if (enabled) 1f else 0.4f).clip(CircleShape).background(bg).padding(2.dp)) {
            Box(Modifier.offset(x = x).size(knob).shadow(1.dp, CircleShape).clip(CircleShape).background(kc))
        }
    }
}

/**
 * Value slider: thin track, black fill, white thumb, value at the right (48 dp, right-aligned).
 * Moves locally while dragging and calls [onCommit] once on release.
 */
@Composable
fun ValueSlider(value: Int, min: Int, max: Int, suffix: String = "%", enabled: Boolean = true, label: String? = null, onCommit: (Int) -> Unit) {
    val haptic = LocalHapticFeedback.current
    var dragging by remember { mutableStateOf(false) }
    var local by remember { mutableIntStateOf(value) }
    if (!dragging) local = value
    val commit by rememberUpdatedState(onCommit)
    val density = LocalDensity.current
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        if (label != null) RowLabel(label)
        BoxWithConstraints(
            Modifier.weight(1f).height(36.dp).pointerInput(enabled, min, max) {
                if (!enabled) return@pointerInput
                val thumb = with(density) { 22.dp.toPx() }
                fun at(xp: Float): Int {
                    val f = ((xp - thumb / 2) / (size.width - thumb)).coerceIn(0f, 1f)
                    return (min + f * (max - min)).roundToInt()
                }
                // A touch only becomes a slide once it moves sideways more than the touch slop. If it moves up or
                // down first, it is left to the page scroll and the value doesn't change. A short tap still sets it.
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val slop = viewConfiguration.touchSlop
                    var sliding = false
                    var tap = true
                    var moved = Offset.Zero
                    var last = local
                    while (true) {
                        val ev = awaitPointerEvent()
                        val ch = ev.changes.firstOrNull { it.id == down.id } ?: run { tap = false; null } ?: break
                        if (!ch.pressed) break
                        if (!sliding) {
                            if (ch.isConsumed) { tap = false; break }   // the page is scrolling
                            moved += ch.positionChange()
                            if (abs(moved.y) > slop) { tap = false; break }
                            if (abs(moved.x) > slop && abs(moved.x) > abs(moved.y)) {
                                sliding = true; dragging = true
                                last = at(ch.position.x); local = last
                            } else if (ch.uptimeMillis - down.uptimeMillis > 500) tap = false
                        }
                        if (sliding) {
                            val v = at(ch.position.x)
                            if (v != last) {
                                if (v / 10 != last / 10 || v == min || v == max) haptic.performHapticFeedback(HapticFeedbackType.SegmentFrequentTick)
                                last = v; local = v
                            }
                            ch.consume()
                        }
                    }
                    if (sliding) { dragging = false; commit(last) }
                    else if (tap) {
                        val v = at(down.position.x)
                        if (v != value) { local = v; commit(v) }
                    }
                }
            },
            contentAlignment = Alignment.CenterStart,
        ) {
            val f = ((local - min).toFloat() / (max - min)).coerceIn(0f, 1f)
            val thumb = 22.dp
            val usable = maxWidth - thumb
            Box(Modifier.padding(horizontal = thumb / 2).fillMaxWidth().height(4.dp).clip(CircleShape).background(C.line))
            Box(Modifier.padding(start = thumb / 2).width(usable * f).height(4.dp).clip(CircleShape).background(if (enabled) C.text else C.muted))
            Box(
                Modifier.offset(x = usable * f).size(thumb).shadow(2.dp, CircleShape).clip(CircleShape).background(C.knob)
                    .border(1.dp, C.line, CircleShape),
            )
        }
        Text("$local$suffix", style = T.bodyM, textAlign = TextAlign.End, modifier = Modifier.width(44.dp))
    }
}

/** Colour dot with a soft rim; [selected] adds an outer ring. */
@Composable
fun Swatch(color: Color, size: Dp = 28.dp, selected: Boolean = false, onClick: (() -> Unit)? = null) {
    Box(
        Modifier.size(size + 8.dp).clip(CircleShape)
            .then(if (selected) Modifier.border(2.dp, C.text, CircleShape) else Modifier)
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(size).clip(CircleShape).background(color).border(1.5.dp, Color(0x26000000), CircleShape))
    }
}

/** Opens the full colour picker: shows the current colour inside a rainbow ring. */
@Composable
fun CustomSwatch(color: Color, size: Dp, selected: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.size(size + 8.dp).clip(CircleShape)
            .then(if (selected) Modifier.border(2.dp, C.text, CircleShape) else Modifier)
            .clickable(role = Role.Button, onClickLabel = "색상 직접 선택", onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(size).clip(CircleShape)
                .background(Brush.sweepGradient((0..6).map { Color.hsv(it * 60f % 360f, 0.85f, 1f) })),
            contentAlignment = Alignment.Center,
        ) {
            Box(Modifier.size(size - 10.dp).clip(CircleShape).background(C.card).padding(3.dp)) {
                Box(Modifier.fillMaxSize().clip(CircleShape).background(color))
            }
        }
    }
}

@Composable
fun SmallButton(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        Modifier.height(32.dp).clip(R4).border(1.dp, C.line, R4).background(C.card)
            .clickable(enabled = enabled, onClick = onClick).padding(horizontal = 10.dp).alpha(if (enabled) 1f else 0.4f),
        contentAlignment = Alignment.Center,
    ) { Text(text, style = T.small) }
}

@Composable
fun BigButton(text: String, modifier: Modifier = Modifier, kind: Kind = Kind.Primary, enabled: Boolean = true, onClick: () -> Unit) {
    val (bg, fg, border) = when (kind) {
        Kind.Primary -> Triple(if (enabled) C.text else C.muted, C.onText, null)
        Kind.Secondary -> Triple(C.track, C.text, null)
        Kind.Outlined -> Triple(C.card, C.text, C.line)
        Kind.Danger -> Triple(C.card, C.danger, C.line)
    }
    Box(
        modifier.height(48.dp).clip(R4).background(bg)
            .then(if (border != null) Modifier.border(1.dp, border, R4) else Modifier)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Text(text, style = T.bodyM, color = fg) }
}

enum class Kind { Primary, Secondary, Outlined, Danger }

/** Coloured notice row (red warning / blue info). */
@Composable
fun Banner(text: String, danger: Boolean = true, icon: ImageVector? = if (danger) Ic.warning else null, trailing: (@Composable () -> Unit)? = null, extra: String? = null) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(if (danger) C.dangerBg else C.infoBg).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (icon != null) Icon(icon, null, tint = if (danger) C.danger else C.info, modifier = Modifier.size(20.dp))
            Text(text, style = T.sub, color = if (danger) C.danger else C.info, modifier = Modifier.weight(1f))
            trailing?.invoke()
        }
        if (extra != null) Hint(extra)
    }
}

/** Bottom popup with a title, like the Vendict BottomPopup. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BottomPopup(title: String?, onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    ModalBottomSheet(
        onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = C.card, shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp),
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 20.dp).navigationBarsPadding()) {
            if (title != null) {
                Text(title, style = T.header, modifier = Modifier.padding(bottom = 16.dp))
            }
            content()
        }
    }
}

/** Two-button confirmation popup. */
@Composable
fun ConfirmPopup(title: String, content: String?, confirm: String = "확인", danger: Boolean = false, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    BottomPopup(title, onDismiss) {
        if (content != null) Text(content, style = T.body, color = C.sub, modifier = Modifier.padding(bottom = 20.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BigButton("취소", Modifier.weight(1f), Kind.Secondary, onClick = onDismiss)
            BigButton(confirm, Modifier.weight(1f), if (danger) Kind.Danger else Kind.Primary, onClick = onConfirm)
        }
    }
}

/**
 * Horizontal battery, 38x20 dp by default. Fill follows the level (green while charging, red at 20 % or
 * less); while charging a bolt sits inside the body, drawn with a halo so it reads on any fill.
 */
@Composable
fun BatteryIcon(level: Int, charging: Boolean, width: Dp = 38.dp) {
    Canvas(Modifier.size(width, width * 0.53f)) {
        val w = size.width; val hh = size.height
        val sw = 1.dp.toPx()
        val rim = C.text.copy(alpha = 0.45f)
        val capW = w * 0.07f
        val body = androidx.compose.ui.geometry.Rect(sw / 2, sw / 2, w - capW - 1.5.dp.toPx(), hh - sw / 2)
        drawRoundRect(rim, body.topLeft, body.size, CornerRadius(4.dp.toPx()), style = Stroke(sw))
        drawRoundRect(
            rim, Offset(body.right + 1.dp.toPx(), hh * 0.33f), androidx.compose.ui.geometry.Size(capW, hh * 0.34f),
            CornerRadius(1.5.dp.toPx()),
        )
        val inset = sw + 1.5.dp.toPx()
        val inner = androidx.compose.ui.geometry.Rect(body.left + inset, body.top + inset, body.right - inset, body.bottom - inset)
        val fill = when { charging -> C.charge; level <= 20 -> C.danger; else -> C.text }
        drawRoundRect(
            fill, inner.topLeft, androidx.compose.ui.geometry.Size(inner.width * (level.coerceIn(0, 100) / 100f), inner.height),
            CornerRadius(2.dp.toPx()),
        )
        if (charging) {
            val cx = body.center.x; val cy = body.center.y; val bh = body.height * 0.78f; val bw = bh * 0.62f
            val bolt = androidx.compose.ui.graphics.Path().apply {
                moveTo(cx + bw * 0.12f, cy - bh / 2)
                lineTo(cx - bw * 0.5f, cy + bh * 0.08f)
                lineTo(cx - bw * 0.02f, cy + bh * 0.08f)
                lineTo(cx - bw * 0.14f, cy + bh / 2)
                lineTo(cx + bw * 0.5f, cy - bh * 0.1f)
                lineTo(cx + bw * 0.02f, cy - bh * 0.1f)
                close()
            }
            drawPath(bolt, C.bgTop, style = Stroke(2.2.dp.toPx(), join = androidx.compose.ui.graphics.StrokeJoin.Round))
            drawPath(bolt, C.text)
        }
    }
}

/** Dashed "+" tile used to add a preset slot. */
@Composable
fun RowScope.AddTile(enabled: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.weight(1f).height(44.dp).clip(R4).background(C.card).clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize()) {
            drawRoundRect(
                C.sub, style = Stroke(1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f))),
                cornerRadius = CornerRadius(4.dp.toPx()),
            )
        }
        Text("+", style = T.header.copy(fontSize = androidx.compose.ui.unit.TextUnit(18f, androidx.compose.ui.unit.TextUnitType.Sp)), color = C.sub)
    }
}

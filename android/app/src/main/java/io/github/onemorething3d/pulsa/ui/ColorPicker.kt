package io.github.onemorething3d.pulsa.ui

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import org.json.JSONArray
import kotlin.math.roundToInt

/** A colour the user saved in the picker; [id] keeps it stable while it is dragged around. */
data class SavedColor(val id: Long, val hue: Int, val sat: Int)

/**
 * Picker colours kept on this phone/tablet (SharedPreferences "pulsa"): the last 3 applied colours and
 * the user's own colours (up to [MAX_SAVED], in the order the user dragged them into).
 */
class ColorStore(private val prefs: SharedPreferences) {
    val recent = mutableStateListOf<Pair<Int, Int>>()
    val saved = mutableStateListOf<SavedColor>()

    init {
        runCatching {
            val r = JSONArray(prefs.getString(KEY_RECENT, "[]"))
            for (i in 0 until r.length()) r.getJSONArray(i).let { recent += it.getInt(0) to it.getInt(1) }
        }
        val raw = prefs.getString(KEY_SAVED, null)
        if (raw == null) {
            // First run: start from the old fixed quick colours so the row isn't empty.
            DEFAULT_SAVED.forEachIndexed { i, (h, s) -> saved += SavedColor(i + 1L, h, s) }
        } else runCatching {
            val a = JSONArray(raw)
            for (i in 0 until a.length()) a.getJSONArray(i).let { saved += SavedColor(it.getLong(0), it.getInt(1), it.getInt(2)) }
        }
    }

    fun addRecent(h: Int, s: Int) {
        recent.removeAll { it == h to s }
        recent.add(0, h to s)
        while (recent.size > MAX_RECENT) recent.removeAt(recent.lastIndex)
        prefs.edit().putString(KEY_RECENT, JSONArray(recent.map { JSONArray(listOf(it.first, it.second)) }).toString()).apply()
    }

    fun add(h: Int, s: Int): Boolean {
        if (saved.size >= MAX_SAVED || saved.any { it.hue == h && it.sat == s }) return false
        saved += SavedColor((saved.maxOfOrNull { it.id } ?: 0L) + 1, h, s)
        persist(); return true
    }

    fun delete(id: Long) { saved.removeAll { it.id == id }; persist() }

    fun move(from: Int, to: Int) {
        if (from == to || from !in saved.indices || to !in saved.indices) return
        saved.add(to, saved.removeAt(from))
    }

    fun persist() {
        prefs.edit().putString(KEY_SAVED, JSONArray(saved.map { JSONArray(listOf(it.id, it.hue, it.sat)) }).toString()).apply()
        // Separate write after the list: the sync listener reacts to this key and then reads the list.
        prefs.edit().putLong(KEY_SAVED_AT, System.currentTimeMillis()).apply()
    }

    companion object {
        const val MAX_RECENT = 3
        const val MAX_SAVED = 7
        private const val KEY_RECENT = "color_recent"
        const val KEY_SAVED = "color_saved"
        const val KEY_SAVED_AT = "color_saved_at"
        val DEFAULT_SAVED = listOf(0 to 0, 32 to 22, 26 to 88, 0 to 85, 268 to 55, 205 to 85)
    }
}

@Composable
fun rememberColorStore(): ColorStore {
    val ctx = LocalContext.current
    return remember { ColorStore(ctx.getSharedPreferences("pulsa", Context.MODE_PRIVATE)) }
}

/**
 * Colour picker: hue and saturation as strips or typed numbers, the last 3 applied colours, and the
 * user's own colours (tap to use, + to save the current one, long-press and drag to reorder, 편집 to delete).
 * Returns (hue 0..359, sat 0..100).
 */
@Composable
fun ColorPicker(hue: Int, sat: Int, onDismiss: () -> Unit, onPick: (Int, Int) -> Unit) {
    val store = rememberColorStore()
    var h by remember { mutableFloatStateOf(hue.toFloat()) }
    var sa by remember { mutableFloatStateOf(sat.toFloat()) }
    var hText by remember { mutableStateOf(hue.toString()) }
    var sText by remember { mutableStateOf(sat.toString()) }
    fun setColor(nh: Int, ns: Int) { h = nh.toFloat(); sa = ns.toFloat(); hText = nh.toString(); sText = ns.toString() }
    var editing by remember { mutableStateOf(false) }

    BottomPopup("색상 선택", onDismiss) {
        Column(Modifier.imePadding(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Swatch(hueSat(h, sa), 48.dp)
                NumberField("색상", hText, "°", 359, Modifier.weight(1f)) { t, v -> hText = t; if (v != null) h = v.toFloat() }
                NumberField("채도", sText, "%", 100, Modifier.weight(1f)) { t, v -> sText = t; if (v != null) sa = v.toFloat() }
            }
            GradientStrip((0..6).map { Color.hsv(it * 60f % 360f, 1f, 1f) }, h / 359f) {
                h = it * 359f; hText = h.roundToInt().toString()
            }
            GradientStrip(listOf(Color.White, Color.hsv(h, 1f, 1f)), sa / 100f) {
                sa = it * 100f; sText = sa.roundToInt().toString()
            }
            val ch = h.roundToInt().coerceIn(0, 359); val cs = sa.roundToInt().coerceIn(0, 100)

            if (store.recent.isNotEmpty()) Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Hint("최근 적용")
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    store.recent.forEach { (rh, rs) -> Swatch(hueSat(rh, rs), 30.dp, selected = rh == ch && rs == cs) { setColor(rh, rs) } }
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Hint(if (editing) "지울 색을 누르세요" else "내 색상 · 길게 눌러 끌면 순서 변경", Modifier.weight(1f))
                    if (store.saved.isNotEmpty()) Text(
                        if (editing) "완료" else "편집", style = T.small, color = C.text,
                        modifier = Modifier.clip(R4).clickable { editing = !editing }.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
                SavedRow(
                    store, editing, current = ch to cs,
                    onPick = { setColor(it.hue, it.sat) },
                    onAdd = { store.add(ch, cs) },
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BigButton("취소", Modifier.weight(1f), Kind.Secondary, onClick = onDismiss)
                BigButton("적용", Modifier.weight(1f)) { store.addRecent(ch, cs); onPick(ch, cs) }
            }
        }
    }
}

/** Labelled number box ("색상 [ 210 ]°"); digits only, clamped to 0..[max]. Reports the text and its value. */
@Composable
private fun NumberField(label: String, text: String, unit: String, max: Int, modifier: Modifier, onChange: (String, Int?) -> Unit) {
    val focus = LocalFocusManager.current
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, style = T.sub, color = C.sub)
        BasicTextField(
            value = text,
            onValueChange = { raw ->
                val t = raw.filter(Char::isDigit).take(3)
                val v = t.toIntOrNull()?.coerceIn(0, max)
                onChange(v?.toString() ?: t, v) // "400" shows as 359, "07" as 7
            },
            singleLine = true,
            textStyle = T.bodyM.copy(color = C.text, textAlign = TextAlign.Center),
            cursorBrush = SolidColor(C.text),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
            modifier = Modifier.weight(1f).height(40.dp).clip(R4).background(C.track).border(1.dp, C.line, R4)
                .padding(horizontal = 8.dp, vertical = 10.dp),
        )
        Text(unit, style = T.sub, color = C.sub, modifier = Modifier.width(14.dp))
    }
}

/** The user's colours in one row of [ColorStore.MAX_SAVED] + 1 slots; long-press drags a colour to a new slot. */
@Composable
private fun SavedRow(store: ColorStore, editing: Boolean, current: Pair<Int, Int>, onPick: (SavedColor) -> Unit, onAdd: () -> Unit) {
    val haptic = LocalHapticFeedback.current
    var dragId by remember { mutableStateOf<Long?>(null) }
    var dragDx by remember { mutableFloatStateOf(0f) }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val slot = maxWidth / (ColorStore.MAX_SAVED + 1)
        val d = (slot - 10.dp).coerceIn(24.dp, 32.dp)
        Row(Modifier.fillMaxWidth()) {
            store.saved.forEach { c ->
                key(c.id) {
                    val dragging = dragId == c.id
                    val list by rememberUpdatedState(store.saved)
                    Box(
                        Modifier.width(slot).zIndex(if (dragging) 1f else 0f)
                            .graphicsLayer {
                                translationX = if (dragging) dragDx else 0f
                                val sc = if (dragging) 1.18f else 1f; scaleX = sc; scaleY = sc
                            }
                            .pointerInput(c.id, editing) {
                                if (editing) return@pointerInput
                                val w = slot.toPx()
                                detectDragGesturesAfterLongPress(
                                    onDragStart = { dragId = c.id; dragDx = 0f; haptic.performHapticFeedback(HapticFeedbackType.LongPress) },
                                    onDrag = { ch, delta ->
                                        ch.consume()
                                        dragDx += delta.x
                                        val i = list.indexOfFirst { it.id == c.id }
                                        if (dragDx > w / 2 && i < list.lastIndex) { store.move(i, i + 1); dragDx -= w; haptic.performHapticFeedback(HapticFeedbackType.SegmentFrequentTick) }
                                        else if (dragDx < -w / 2 && i > 0) { store.move(i, i - 1); dragDx += w; haptic.performHapticFeedback(HapticFeedbackType.SegmentFrequentTick) }
                                    },
                                    onDragEnd = { dragId = null; dragDx = 0f; store.persist() },
                                    onDragCancel = { dragId = null; dragDx = 0f; store.persist() },
                                )
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Swatch(hueSat(c.hue, c.sat), d, selected = !editing && current == c.hue to c.sat) {
                            if (editing) store.delete(c.id) else onPick(c)
                        }
                        if (editing) Box(
                            Modifier.align(Alignment.TopEnd).offset(x = (-2).dp).size(16.dp).clip(CircleShape).background(C.text),
                            contentAlignment = Alignment.Center,
                        ) { Text("×", style = T.small, color = C.onText) }
                    }
                }
            }
            if (store.saved.size < ColorStore.MAX_SAVED && !editing) Box(Modifier.width(slot), contentAlignment = Alignment.Center) {
                Box(
                    Modifier.size(d + 8.dp).clip(CircleShape).clickable(role = Role.Button, onClickLabel = "지금 색상 저장", onClick = onAdd),
                    contentAlignment = Alignment.Center,
                ) {
                    Canvas(Modifier.size(d)) {
                        drawCircle(C.sub, style = Stroke(1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(5f, 5f))))
                    }
                    Text("+", style = T.header, color = C.sub)
                }
            }
        }
    }
}

@Composable
private fun GradientStrip(colors: List<Color>, fraction: Float, onChange: (Float) -> Unit) {
    val cb by rememberUpdatedState(onChange)
    BoxWithConstraints(
        Modifier.fillMaxWidth().height(32.dp).pointerInput(Unit) {
            awaitEachGesture {
                val d = awaitFirstDown()
                cb((d.position.x / size.width).coerceIn(0f, 1f))
                do {
                    val ev = awaitPointerEvent()
                    val c = ev.changes.firstOrNull() ?: break
                    if (!c.pressed) break
                    cb((c.position.x / size.width).coerceIn(0f, 1f)); c.consume()
                } while (true)
            }
        },
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(Modifier.fillMaxWidth().height(20.dp).clip(CircleShape).background(Brush.horizontalGradient(colors)).border(1.dp, C.line, CircleShape))
        val knob = 28.dp
        Box(
            Modifier.offset { IntOffset(((maxWidth - knob).toPx() * fraction.coerceIn(0f, 1f)).roundToInt(), 0) }
                .size(knob).shadow(2.dp, CircleShape).clip(CircleShape).background(C.knob).padding(4.dp),
        ) { Box(Modifier.fillMaxSize().clip(CircleShape).border(BorderStroke(1.dp, C.line), CircleShape)) }
    }
}

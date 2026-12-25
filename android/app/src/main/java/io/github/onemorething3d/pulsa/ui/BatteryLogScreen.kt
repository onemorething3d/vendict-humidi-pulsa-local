package io.github.onemorething3d.pulsa.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.onemorething3d.pulsa.BatteryEstimate
import io.github.onemorething3d.pulsa.BatteryModel
import io.github.onemorething3d.pulsa.BatteryReport
import io.github.onemorething3d.pulsa.BatteryReports
import io.github.onemorething3d.pulsa.CfgRow
import io.github.onemorething3d.pulsa.DayRow
import io.github.onemorething3d.pulsa.Evidence
import io.github.onemorething3d.pulsa.FitRecord
import io.github.onemorething3d.pulsa.PowerModel
import io.github.onemorething3d.pulsa.Snap
import io.github.onemorething3d.pulsa.UiState
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Battery screen (v2.57): now (gauge, time left, where the watts go) → the battery over time (tap or drag
 * to read) → per day → per setting → how well the forecast holds; under "자세히" the learned values, the
 * learning list, the log switches (whole row toggles) and the raw lines are folded away.
 */
@Composable
fun BatteryLogScreen(s: UiState, a: Actions, close: () -> Unit) {
    LaunchedEffect(Unit) { a.loadBatteryReport() }
    var askClear by remember { mutableStateOf(false) }
    var askRelearn by remember { mutableStateOf(false) }
    var askReset by remember { mutableStateOf(false) }
    val r = s.batteryReport
    val m = s.power

    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        Header("배터리 예측·기록", onBack = close)
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).wrapContentWidth().widthIn(max = 640.dp)
                .padding(start = 16.dp, end = 16.dp, top = 24.dp, bottom = 40.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            NowCard(s, r)
            FlowCard(r)
            DaysCard(r)
            CfgCard(r)
            AccuracyCard(r, m)

            // Below: details and settings, folded away.
            Text("자세히", style = T.sub, color = C.sub, modifier = Modifier.padding(start = 4.dp, top = 8.dp))
            Fold("학습값 비교", "지금 값 vs 새로 학습") {
                CompareBody(r, m, onApply = { askRelearn = true }, onReset = { askReset = true })
            }
            r?.let { rep -> if (rep.hist.isNotEmpty()) Fold("학습 기록", "${rep.hist.size}번") { HistoryBody(rep.hist) } }
            Fold("기록 설정", if (s.bleKeep) "상시 블루투스 기록 켬" else if (s.bgLog) "앱 닫아도 기록" else null, padded = false) {
                // The whole row toggles, not only the switch.
                SwitchBlock("앱을 닫아도 기록", s.bgLog, enabled = s.cloudUser != null, onChange = { a.setBgLog(it) }) {
                    Hint(
                        if (s.cloudUser == null) "클라우드 계정이 필요해요."
                        else "15분마다 클라우드로 기록 (Wi‑Fi일 때)"
                    )
                }
                Divider()
                SwitchBlock("상시 블루투스 기록 (이 기기)", s.bleKeep, enabled = !s.demo, onChange = { a.setBleKeep(it) }) {
                    Hint("1분마다 기록 · 켜 두면 다른 기기는 클라우드로만 연결돼요.")
                }
                r?.let {
                    Divider()
                    Hint(
                        "기록 ${it.snaps}줄" + (it.since?.let { t -> " · " + date("M/d부터", t) } ?: "") + " · 30일 보관",
                        Modifier.padding(16.dp),
                    )
                }
            }
            r?.let { rep -> Fold("최근 기록 (원본)", rep.recent.lastOrNull()?.let { date("M/d HH:mm", it.t) }) { RecentLines(rep) } }
            r?.let { SyncLine(it) }

            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text("기록 지우기", style = T.sub, color = C.danger, modifier = Modifier.clip(R4).clickable { askClear = true }.padding(8.dp))
            }
        }
    }
    if (askClear) ConfirmPopup(
        "배터리 기록을 지울까요?", "모든 기기에서 기록과 학습값이 지워져요.", "지우기", danger = true,
        onDismiss = { askClear = false },
    ) { a.clearBatteryLog(); askClear = false }
    if (askRelearn) ConfirmPopup(
        "새 값으로 바꿀까요?", "최근 14일 기록으로 다시 학습해요.", "바꾸기",
        onDismiss = { askRelearn = false },
    ) { a.relearnBattery(); askRelearn = false }
    if (askReset) ConfirmPopup(
        "처음 값으로 되돌릴까요?", "기록은 그대로 남아요.", "되돌리기",
        onDismiss = { askReset = false },
    ) { a.resetBatteryModel(); askReset = false }
}

// --------------------------------------------------------------------------------------------- now --

/** Gauge, what the battery is doing, time left, and the watts of the current setting split by part. */
@Composable
private fun NowCard(s: UiState, r: BatteryReport?) = Card(padding = 16.dp, gap = 14.dp) {
    val pct = if (s.batteryStale) null else (s.params["Battery"] as? Number)?.toInt()
    val eta = s.batteryEta
    val (state, big, small) = when {
        pct == null || eta == null -> Triple("배터리 정보 없음", "—", null)
        eta.full && eta.charging -> Triple("완충", "100%", null)
        eta.charging -> Triple("충전 중", eta.minutes?.let { "완충까지 " + BatteryEstimate.text(it) } ?: "충전 중", null)
        else -> Triple(
            if (s.bool("Power")) "배터리로 사용 중" else "전원 꺼짐 (대기)",
            eta.minutes?.let { BatteryEstimate.text(it) + " 남음" } ?: "—",
            null,
        )
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Gauge(pct, charging = eta?.charging == true, Modifier.size(104.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(state, style = T.small, color = C.sub)
            Text(big, style = T.name.copy(fontSize = 22.sp, lineHeight = 30.sp))
            small?.let { Hint(it) }
            r?.scoreNow?.drainErr?.let { e -> Row(Modifier.padding(top = 4.dp)) { Grade(e, "예측 " + pm(e) + " · ") } }
        }
    }
    if (s.hasData) {
        Divider()
        val p = if (s.onWifi != null) s.params + (BatteryModel.WIFI to s.onWifi) else s.params
        PowerSplit(p, s.power)
    }
}

@Composable
private fun Gauge(pct: Int?, charging: Boolean, modifier: Modifier) = Box(modifier, contentAlignment = Alignment.Center) {
    val track = C.track
    val color = when {
        pct == null -> C.muted
        charging -> C.charge
        pct <= 20 -> C.danger
        else -> C.text
    }
    Canvas(Modifier.fillMaxSize()) {
        val sw = 10.dp.toPx()
        val d = size.minDimension - sw
        val tl = Offset((size.width - d) / 2, (size.height - d) / 2)
        drawArc(track, 135f, 270f, false, tl, Size(d, d), style = Stroke(sw, cap = StrokeCap.Round))
        if (pct != null && pct > 0) drawArc(color, 135f, 270f * pct / 100f, false, tl, Size(d, d), style = Stroke(sw, cap = StrokeCap.Round))
    }
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(pct?.let { "$it" } ?: "—", style = T.name.copy(fontSize = 28.sp, lineHeight = 32.sp))
        Text(if (charging) "% 충전 중" else "%", style = T.small, color = C.sub)
    }
}

private data class Part(val label: String, val w: Double, val color: Color)

/** The current setting's watts as one stacked bar, then one legend line per part. */
@Composable
private fun PowerSplit(p: Map<String, Any?>, m: PowerModel) {
    val on = p["Power"] == true
    val parts = listOf(
        Part(if (on) "기본 (회로)" else "대기", if (on) m.base else m.standby, C.sBase),
        Part("Wi‑Fi" + when (p[BatteryModel.WIFI]) { true -> ""; false -> " (끊김)"; else -> " (모름, 절반으로)" }, m.wifi * BatteryModel.wifiLoad(p), C.sWifi),
        Part("분무", m.nozzle * BatteryModel.mistLoad(p), C.sMist),
        Part("무드등", m.led * BatteryModel.ledLoad(p), C.sLed),
        Part("UV 살균", m.uv * BatteryModel.uvLoad(p), C.sUv),
    ).filter { it.w > 0.0005 }
    val total = parts.sumOf { it.w }
    Row(verticalAlignment = Alignment.Bottom) {
        Text("지금 설정의 전기 사용", style = T.section, modifier = Modifier.weight(1f))
        Text(String.format(Locale.KOREA, "%.2fW", total), style = T.bodyM)
    }
    if (total <= 0) return
    Canvas(Modifier.fillMaxWidth().height(14.dp)) {
        var x = 0f
        val gp = 2.dp.toPx()
        parts.forEachIndexed { i, part ->
            val w = (part.w / total * size.width).toFloat()
            val last = i == parts.lastIndex
            drawRoundRect(part.color, Offset(x, 0f), Size((w - if (last) 0f else gp).coerceAtLeast(1f), size.height), CornerRadius(4.dp.toPx()))
            x += w
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        for (part in parts) Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(10.dp).clip(RoundedCornerShape(2.dp)).background(part.color))
            Text(part.label, style = T.body, modifier = Modifier.padding(start = 8.dp).weight(1f))
            Text(String.format(Locale.KOREA, "%.2fW · %d%%", part.w, (part.w / total * 100).roundToInt()), style = T.body, color = C.sub)
        }
    }
    if (p["Charging"] != true) Hint(String.format(Locale.KOREA, "시간당 약 %.0f%%씩 닳아요.", BatteryModel.drainPctPerHour(p, m)))
}

// -------------------------------------------------------------------------------------------- flow --

/** The battery % over 24 h / 3 / 7 days, charging shaded, with what was running underneath. Tap or drag to read a point. */
@Composable
private fun FlowCard(r: BatteryReport?) = Card(padding = 16.dp, gap = 12.dp) {
    var days by remember { mutableStateOf(1) }
    var picked by remember { mutableStateOf<Snap?>(null) }
    Title("배터리 흐름")
    Segmented(listOf(1 to "24시간", 3 to "3일", 7 to "7일"), days) { days = it; picked = null }
    if (r == null) { Hint("불러오는 중…"); return@Card }
    val end = if (r.at > 0) r.at else (r.series.lastOrNull()?.t ?: 0L)
    val start = end - days * 86_400_000L
    val pts = r.series.filter { it.t in start..end }
    if (pts.size < 2) { Hint("이 기간엔 기록이 없어요."); return@Card }

    Readout(picked ?: pts.last(), days)
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        FlowChart(pts, start, end, days, picked) { picked = it }
        Strip("분무", pts, start, end, C.sMist, picked) { (BatteryModel.mistLoad(it.p) / 2).coerceIn(0.0, 1.0) }
        Strip("무드등", pts, start, end, C.sLed, picked) { BatteryModel.ledLoad(it.p) }
    }
    Row(Modifier.padding(start = AXIS), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
        LegendMark(C.text, "배터리 %", line = true)
        LegendMark(C.charge.copy(alpha = 0.35f), "충전 중")
        LegendMark(C.sBase.copy(alpha = 0.45f), "전원 끔")
    }

    // What happened in this range, as three numbers.
    var used = 0; var charged = 0; var watched = 0L
    for (i in 1 until pts.size) {
        val a = pts[i - 1]; val b = pts[i]
        if (b.t - a.t > BatteryReports.SERIES_GAP_MS) continue
        watched += b.t - a.t
        val d = (b.pct ?: 0) - (a.pct ?: 0)
        if (d < 0) used -= d else charged += d
    }
    Divider()
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Stat("닳음", "−$used%", Modifier.weight(1f))
        Stat("충전", "+$charged%", Modifier.weight(1f), C.charge)
        Stat("기록된 시간", BatteryEstimate.hoursText(watched / 3_600_000.0), Modifier.weight(1f))
    }
}

/** The point under the finger, in two lines of fixed height (so the chart doesn't jump): time + %, then the setting. */
@Composable
private fun Readout(s: Snap, days: Int) = Column(
    Modifier.fillMaxWidth().height(52.dp).clip(R4).background(C.track).padding(horizontal = 12.dp, vertical = 6.dp),
    verticalArrangement = Arrangement.Center,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(date(if (days <= 1) "HH:mm" else "M/d (E) HH:mm", s.t), style = T.bodyM, modifier = Modifier.weight(1f).testTag("readout-time"))
        Text(s.pct?.let { "$it%" } ?: "—", style = T.bodyM.copy(fontSize = 18.sp, lineHeight = 22.sp))
    }
    Text(
        (if (s.charging) "충전 중 · " else "") + BatteryReports.label(s.p) + (s.mv?.let { String.format(Locale.KOREA, " · %.2fV", it / 1000.0) } ?: ""),
        style = T.small, color = C.sub, maxLines = 1, overflow = TextOverflow.Ellipsis,
    )
}

/** A small label over a number, for a row of three. */
@Composable
private fun Stat(label: String, value: String, modifier: Modifier, color: Color = C.text) = Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
    Text(label, style = T.small, color = C.sub)
    Text(value, style = T.bodyM.copy(fontSize = 16.sp, lineHeight = 22.sp), color = color)
}

/** Width of the % labels at the chart's left; the strips under it start at the same x. */
private val AXIS = 40.dp

@Composable
private fun FlowChart(pts: List<Snap>, start: Long, end: Long, days: Int, picked: Snap?, onPick: (Snap?) -> Unit) {
    val tm = rememberTextMeasurer()
    val ink = C.text; val grid = C.line; val sub = C.sub; val card = C.card
    val chg = C.charge.copy(alpha = 0.18f); val off = C.sBase.copy(alpha = 0.22f); val fillTop = C.text.copy(alpha = 0.08f)
    val label = T.tiny.copy(color = sub, fontSize = 11.sp)
    val pick by rememberUpdatedState(onPick)
    // The nearest line to x, in the chart's own pixels.
    fun nearest(x: Float, width: Float, left: Float): Snap? {
        val f = ((x - left) / (width - left)).coerceIn(0f, 1f)
        val t = start + ((end - start) * f).toLong()
        return pts.minByOrNull { abs(it.t - t) }
    }
    Canvas(
        Modifier.fillMaxWidth().height(200.dp).testTag("flow-chart")
            // Tap: read that point. Drag sideways: the reading follows the finger; an up/down move is left
            // to the page scroll.
            .pointerInput(pts, start, end) {
                detectTapGestures { o -> pick(nearest(o.x, size.width.toFloat(), AXIS.toPx())) }
            }
            .pointerInput(pts, start, end) {
                detectHorizontalDragGestures(
                    onDragStart = { o -> pick(nearest(o.x, size.width.toFloat(), AXIS.toPx())) },
                ) { ch, _ ->
                    ch.consume()
                    pick(nearest(ch.position.x, size.width.toFloat(), AXIS.toPx()))
                }
            },
    ) {
        val left = AXIS.toPx(); val bottom = size.height - 20.dp.toPx(); val top = 8.dp.toPx()
        val w = size.width - left
        fun x(t: Long) = left + ((t - start).toFloat() / (end - start)) * w
        fun y(p: Int) = bottom - (bottom - top) * p / 100f
        // Background: charging / off stretches.
        for (i in 1 until pts.size) {
            val a = pts[i - 1]; val b = pts[i]
            if (b.t - a.t > BatteryReports.SERIES_GAP_MS) continue
            val fill = when { a.charging -> chg; !a.power -> off; else -> null } ?: continue
            drawRect(fill, Offset(x(a.t), top), Size((x(b.t) - x(a.t)).coerceAtLeast(1f), bottom - top))
        }
        // Grid every 25 %, labelled at 0 / 50 / 100.
        for (g in listOf(0, 25, 50, 75, 100)) {
            drawLine(grid, Offset(left, y(g)), Offset(size.width, y(g)), 1.dp.toPx())
            if (g % 50 == 0) {
                val lay = tm.measure("$g%", label)
                drawText(lay, topLeft = Offset(left - lay.size.width - 6.dp.toPx(), y(g) - lay.size.height / 2))
            }
        }
        // The % line (with a faint fill under it), broken where nobody was reading.
        val path = Path(); val area = Path()
        var runStart = -1
        fun closeRun(i: Int) {
            if (runStart < 0) return
            area.lineTo(x(pts[i].t), bottom); area.lineTo(x(pts[runStart].t), bottom); area.close()
        }
        for (i in pts.indices) {
            val s = pts[i]
            val gapBefore = i == 0 || s.t - pts[i - 1].t > BatteryReports.SERIES_GAP_MS
            val px = x(s.t); val py = y(s.pct ?: 0)
            if (gapBefore) {
                if (i > 0) closeRun(i - 1)
                path.moveTo(px, py); area.moveTo(px, py); runStart = i
            } else { path.lineTo(px, py); area.lineTo(px, py) }
        }
        closeRun(pts.lastIndex)
        drawPath(area, fillTop)
        drawPath(path, ink, style = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        // Time axis.
        timeTicks(start, end, days).forEach { (t, text) ->
            val lay = tm.measure(text, label)
            val cx = x(t)
            drawLine(grid, Offset(cx, bottom), Offset(cx, bottom + 4.dp.toPx()), 1.dp.toPx())
            drawText(lay, topLeft = Offset((cx - lay.size.width / 2).coerceIn(left, size.width - lay.size.width), bottom + 5.dp.toPx()))
        }
        // The newest point, and the picked one with a guide line.
        pts.last().let { s -> drawCircle(ink, 3.5.dp.toPx(), Offset(x(s.t), y(s.pct ?: 0))) }
        picked?.let { s ->
            drawLine(sub, Offset(x(s.t), top), Offset(x(s.t), bottom), 1.5.dp.toPx())
            drawCircle(card, 7.dp.toPx(), Offset(x(s.t), y(s.pct ?: 0)))
            drawCircle(ink, 5.dp.toPx(), Offset(x(s.t), y(s.pct ?: 0)))
        }
    }
}

/** Hour marks for a day (every 6 h), day marks for longer. */
private fun timeTicks(start: Long, end: Long, days: Int): List<Pair<Long, String>> {
    val zone = java.time.ZoneId.systemDefault()
    val out = ArrayList<Pair<Long, String>>()
    var t = java.time.Instant.ofEpochMilli(start).atZone(zone).withMinute(0).withSecond(0).withNano(0)
    val stepH = if (days <= 1) 6L else 24L
    if (days > 1) t = t.toLocalDate().atStartOfDay(zone)
    while (t.toInstant().toEpochMilli() <= end) {
        val ms = t.toInstant().toEpochMilli()
        if (ms >= start && (days > 1 || t.hour % 6 == 0)) out += ms to (if (days <= 1) "${t.hour}시" else "${t.monthValue}/${t.dayOfMonth}")
        t = t.plusHours(if (days <= 1) 1 else stepH)
    }
    return if (days == 7) out.filterIndexed { i, _ -> i % 2 == 0 } else out
}

/** One thin row under the chart: how strongly something was running (0..1), same time scale. */
@Composable
private fun Strip(label: String, pts: List<Snap>, start: Long, end: Long, color: Color, picked: Snap?, level: (Snap) -> Double) =
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = T.tiny.copy(color = C.sub), maxLines = 1, modifier = Modifier.width(AXIS).padding(end = 6.dp), textAlign = TextAlign.End)
        val track = C.track; val sub = C.sub
        Canvas(Modifier.weight(1f).height(12.dp)) {
            drawRoundRect(track, cornerRadius = CornerRadius(3.dp.toPx()))
            fun x(t: Long) = ((t - start).toFloat() / (end - start)) * size.width
            for (i in 1 until pts.size) {
                val a = pts[i - 1]; val b = pts[i]
                if (b.t - a.t > BatteryReports.SERIES_GAP_MS) continue
                val v = level(a)
                if (v <= 0.0) continue
                drawRect(color.copy(alpha = (0.25 + 0.75 * v).toFloat().coerceIn(0f, 1f)), Offset(x(a.t), 0f), Size((x(b.t) - x(a.t)).coerceAtLeast(1f), size.height))
            }
            picked?.let { drawLine(sub, Offset(x(it.t), 0f), Offset(x(it.t), size.height), 1.5.dp.toPx()) }
        }
    }

@Composable
private fun LegendMark(color: Color, text: String, line: Boolean = false) = Row(verticalAlignment = Alignment.CenterVertically) {
    Box(Modifier.width(12.dp).height(if (line) 2.dp else 10.dp).clip(RoundedCornerShape(2.dp)).background(color))
    Text(text, style = T.small, color = C.sub, modifier = Modifier.padding(start = 6.dp))
}

// ---------------------------------------------------------------------------------------- accuracy --

/** How far off the time-left numbers have really been lately, and the trend over the learnings. */
@Composable
private fun AccuracyCard(r: BatteryReport?, m: PowerModel) = Card(padding = 16.dp, gap = 10.dp) {
    Title("예측이 얼마나 맞나요")
    val sc = r?.scoreNow
    val e = sc?.drainErr
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Column(Modifier.weight(1f)) {
            Text("남은 시간", style = T.small, color = C.sub)
            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (e != null) pm(e) else "—", style = T.name.copy(fontSize = 30.sp, lineHeight = 36.sp))
                if (e != null) Grade(e)
            }
        }
        sc?.chargeErr?.let { c ->
            Column(horizontalAlignment = Alignment.End) {
                Text("충전 시간", style = T.small, color = C.sub)
                Text(pm(c), style = T.name.copy(fontSize = 22.sp, lineHeight = 36.sp))
            }
        }
    }
    if (e != null) ErrScale(e)
    Hint(
        when {
            r == null -> "계산 중…"
            e == null -> "기록이 더 쌓이면 나타나요."
            else -> "최근 ${r.scoreDays}일 기록 ${BatteryEstimate.hoursText(sc.drainH)}과 비교"
        }
    )
    Divider()
    KV("지금 쓰는 값", if (m.learnedAt > 0) date("M월 d일 HH:mm", m.learnedAt) + " 학습 · 기록 " + BatteryEstimate.hoursText(m.hours) else "처음 값 (아직 학습 전)")
}

/** 0–50 % scale with the three grade zones and a marker at [e]; the zone edges labelled under it. */
@Composable
private fun ErrScale(e: Double) {
    val good = C.charge; val ok = C.info; val bad = C.danger; val ink = C.text; val card = C.card
    val tm = rememberTextMeasurer(); val label = T.tiny.copy(color = C.sub)
    Canvas(Modifier.fillMaxWidth().height(32.dp)) {
        val max = 50f
        val h = 6.dp.toPx(); val cy = 7.dp.toPx(); val y0 = cy - h / 2
        fun x(v: Float) = (v / max).coerceIn(0f, 1f) * size.width
        val gp = 2.dp.toPx(); val rr = CornerRadius(3.dp.toPx())
        drawRoundRect(good.copy(alpha = 0.35f), Offset(0f, y0), Size(x(10f) - gp, h), rr)
        drawRoundRect(ok.copy(alpha = 0.35f), Offset(x(10f), y0), Size(x(20f) - x(10f) - gp, h), rr)
        drawRoundRect(bad.copy(alpha = 0.35f), Offset(x(20f), y0), Size(size.width - x(20f), h), rr)
        for ((v, t) in listOf(0f to "±0%", 10f to "±10", 20f to "±20", 50f to "±50%")) {
            val lay = tm.measure(t, label)
            drawText(lay, topLeft = Offset((x(v) - lay.size.width / 2).coerceIn(0f, size.width - lay.size.width), cy + 8.dp.toPx()))
        }
        val mx = x(e.toFloat()).coerceIn(5.dp.toPx(), size.width - 5.dp.toPx())
        drawCircle(card, 7.dp.toPx(), Offset(mx, cy))
        drawCircle(ink, 5.dp.toPx(), Offset(mx, cy))
    }
}

@Composable
private fun Grade(err: Double, prefix: String = "") {
    val (label, fg, bg) = when {
        err <= 10 -> Triple("잘 맞아요", C.charge, C.charge.copy(alpha = 0.12f))
        err <= 20 -> Triple("괜찮아요", C.info, C.infoBg)
        else -> Triple("아직 배우는 중", C.danger, C.dangerBg)
    }
    Text(prefix + label, style = T.small, color = fg, modifier = Modifier.padding(bottom = 4.dp).clip(R4).background(bg).padding(horizontal = 8.dp, vertical = 3.dp))
}

/** Single-series bars, oldest left; the first date and the newest value labelled. */
@Composable
private fun ErrBars(hist: List<FitRecord>) {
    val max = (hist.mapNotNull { it.err }.maxOrNull() ?: 0.0).coerceAtLeast(20.0)
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().height(64.dp), horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.Bottom) {
            for (h in hist) Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.BottomCenter) {
                val e = h.err
                if (e == null) Box(Modifier.fillMaxWidth().height(2.dp).background(C.line))
                else Box(
                    Modifier.fillMaxWidth().fillMaxHeight((e / max).toFloat().coerceIn(0.04f, 1f))
                        .clip(RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp)).background(C.info)
                )
            }
            repeat((7 - hist.size).coerceAtLeast(0)) { Spacer(Modifier.weight(1f)) }
        }
        Row(Modifier.fillMaxWidth().padding(top = 4.dp)) {
            Text(date("M/d", hist.first().at), style = T.tiny, modifier = Modifier.weight(1f))
            hist.lastOrNull { it.err != null }?.err?.let { Text("최근 " + pm(it), style = T.tiny) }
        }
    }
}

// ----------------------------------------------------------------------------------------- compare --

/** The values in use next to a fresh learning: paired bars on one watt scale, then the rest. */
@Composable
private fun CompareBody(r: BatteryReport?, m: PowerModel, onApply: () -> Unit, onReset: () -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        LegendMark(C.sub, "지금 쓰는 값")
        LegendMark(C.info, "지금까지 기록으로 학습하면")
    }
    val p = r?.preview
    val ev = r?.evidence
    val rows = listOf(
        Triple("기본 (회로)", ev?.let { hrs(it.onH) }, { x: PowerModel -> x.base }),
        Triple("분무 노즐 1개 (100%)", ev?.let { hrs(it.mistH, "100% 환산 ") }, { x: PowerModel -> x.nozzle }),
        Triple("무드등 (밝기 100%)", ev?.let { hrs(it.ledH, "100% 환산 ") }, { x: PowerModel -> x.led }),
        Triple("UV 살균", ev?.let { hrs(it.uvH) }, { x: PowerModel -> x.uv }),
        Triple("Wi‑Fi 연결", ev?.let { e ->
            if (e.wifiOnH + e.wifiOffH < 1.0 / 60) "기록 없음 · 처음 값" else "연결 ${BatteryEstimate.hoursText(e.wifiOnH)} · 끊김 ${BatteryEstimate.hoursText(e.wifiOffH)}"
        }, { x: PowerModel -> x.wifi }),
        Triple("전원 끔 (대기)", ev?.let { hrs(it.offH) }, { x: PowerModel -> x.standby }),
    )
    val scale = rows.flatMap { (_, _, f) -> listOfNotNull(f(m), p?.let(f)) }.maxOrNull()?.coerceAtLeast(0.1) ?: 1.0
    for ((label, evidence, f) in rows) PairBars(label, evidence, f(m), p?.let(f), scale)
    Divider()
    fun n(f: (PowerModel) -> Double) = f(m) to p?.let(f)
    CmpRow("충전 입력", ev?.let { hrs(it.chargeH) }, n { it.chargeIn }, { String.format(Locale.KOREA, "%.1fW", it) })
    CmpRow("90~99% 충전 느려짐", ev?.let { hrs(it.topChargeH, "90% 이상 ") }, n { it.chargeBands.last() }, { String.format(Locale.KOREA, "%.1f배", it) })
    CmpRow("99% → 완충 (80% 미만에서 시작)", null, n { it.finishMin }, { "%.0f분".format(it) })
    CmpRow("99% → 완충 (80% 이상에서 시작)", null, n { it.topUpMin }, { "%.0f분".format(it) })
    Divider()
    Text("구간별 닳는 속도", style = T.bodyM)
    Hint("1보다 크면 평균보다 빨리 닳아요.")
    BandChart(m, p, ev)
    Divider()
    val now = r?.scoreNow?.drainErr; val new = r?.scoreNew?.drainErr
    if (now != null && new != null) {
        KV("최근 ${r.scoreDays}일 기록과 오차", "${pm(now)} → ${pm(new)}")
        Hint(
            if (new < now - 1) "새로 학습하면 더 잘 맞아요." else if (new > now + 1) "지금 값이 더 잘 맞아요." else "둘이 비슷해요."
        )
    }
    Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        BigButton("새 값으로 바꾸기", Modifier.weight(1f), Kind.Secondary, enabled = p != null, onClick = onApply)
        BigButton("처음 값으로", Modifier.weight(1f), Kind.Outlined, enabled = m.learnedAt > 0, onClick = onReset)
    }
}

/** Label (+ how much log), then two thin bars on a shared scale: in use (grey), learning now (blue). */
@Composable
private fun PairBars(label: String, evidence: String?, now: Double, new: Double?, scale: Double) =
    Column(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(verticalAlignment = Alignment.Bottom) {
            Text(label, style = T.body, modifier = Modifier.weight(1f))
            val moved = new != null && abs(new - now) > maxOf(abs(now) * 0.05, 0.005)
            Text(w(now), style = T.small, color = C.sub)
            Text(" → " + (new?.let(::w) ?: "…") + if (moved) (if (new!! > now) " ↑" else " ↓") else "", style = T.small, color = if (moved) C.info else C.sub)
        }
        val gray = C.sub; val blue = C.info; val track = C.track
        Canvas(Modifier.fillMaxWidth().height(14.dp)) {
            val h = 5.dp.toPx(); val r = CornerRadius(2.5.dp.toPx())
            fun bw(v: Double) = ((v / scale).coerceIn(0.0, 1.0) * size.width).toFloat().coerceAtLeast(2f)
            drawRoundRect(track, Offset(0f, 0f), Size(size.width, h), r)
            drawRoundRect(gray, Offset(0f, 0f), Size(bw(now), h), r)
            drawRoundRect(track, Offset(0f, size.height - h), Size(size.width, h), r)
            if (new != null) drawRoundRect(blue, Offset(0f, size.height - h), Size(bw(new), h), r)
        }
        if (evidence != null) Text(evidence, style = T.tiny)
    }

/**
 * One row per 10 % range (top first): bar = learning now, short dark mark = in use, thin line = 1 (average).
 * The numbers stay in text on the right.
 */
@Composable
private fun BandChart(m: PowerModel, p: PowerModel?, ev: Evidence?) {
    val step = BatteryModel.BAND_PCT
    val max = 3.0
    val track = C.track; val seenC = C.info; val unseenC = C.muted; val avg = C.sub; val ink = C.text
    Column(Modifier.fillMaxWidth().padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        for (i in (0 until BatteryModel.BANDS).reversed()) {
            val now = m.bands.getOrElse(i) { 1.0 }
            val new = p?.bands?.getOrElse(i) { 1.0 }
            val seen = (ev?.bandH?.getOrElse(i) { 0.0 } ?: 0.0) >= 1.0 / 60
            Row(Modifier.fillMaxWidth().height(22.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${i * step}–${(i + 1) * step}%", style = T.small, color = C.sub, modifier = Modifier.width(64.dp))
                Canvas(Modifier.weight(1f).fillMaxHeight()) {
                    val w = size.width; val h = size.height
                    fun x(v: Double) = (v / max).coerceIn(0.0, 1.0).toFloat() * w
                    drawRect(track, size = Size(w, h))
                    if (new != null) drawRoundRect(
                        if (seen) seenC else unseenC, topLeft = Offset(0f, h * 0.2f),
                        size = Size(x(new), h * 0.6f), cornerRadius = CornerRadius(4.dp.toPx()),
                    )
                    drawLine(avg, Offset(x(1.0), 0f), Offset(x(1.0), h), 1.dp.toPx())
                    drawLine(ink, Offset(x(now), h * 0.05f), Offset(x(now), h * 0.95f), 2.5.dp.toPx())
                }
                Text(
                    String.format(Locale.KOREA, "%.2f → ", now) + (new?.let { String.format(Locale.KOREA, "%.2f", it) } ?: "…"),
                    style = T.small, color = C.sub, modifier = Modifier.width(92.dp), textAlign = TextAlign.End,
                )
            }
        }
        Hint("막대: 새로 학습 · 눈금: 지금 · 선: 평균")
    }
}

@Composable
private fun CmpRow(label: String, evidence: String?, v: Pair<Double, Double?>, fmt: (Double) -> String) =
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, style = T.body)
            if (evidence != null) Text(evidence, style = T.tiny)
        }
        Text(fmt(v.first), style = T.body, color = C.sub, modifier = Modifier.width(COL), textAlign = TextAlign.End)
        val nv = v.second
        val moved = nv != null && abs(nv - v.first) > maxOf(abs(v.first) * 0.05, 0.005)
        Text(
            nv?.let { fmt(it) + if (moved) (if (it > v.first) " ↑" else " ↓") else "" } ?: "…",
            style = if (moved) T.bodyM else T.body, color = if (moved) C.info else C.sub,
            modifier = Modifier.width(COL), textAlign = TextAlign.End,
        )
    }

private val COL = 76.dp

/** "기록 3시간 20분 · 보통" / "기록 없음 · 처음 값". */
private fun hrs(h: Double, prefix: String = ""): String = when {
    h < 1.0 / 60 -> "기록 없음 · 처음 값"
    h < 1 -> "${prefix}기록 ${BatteryEstimate.hoursText(h)} · 적음"
    h < 5 -> "${prefix}기록 ${BatteryEstimate.hoursText(h)} · 보통"
    else -> "${prefix}기록 ${BatteryEstimate.hoursText(h)} · 충분"
}

// --------------------------------------------------------------------------------------- per setting --

/** Each setting used on battery: real %/h (dark) against the forecast (blue) on one scale. */
@Composable
private fun CfgCard(r: BatteryReport?) = Card(padding = 16.dp, gap = 10.dp) {
    Title("설정별 사용 시간")
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        LegendMark(C.text, "실제")
        LegendMark(C.info, "예측 (지금 값)")
    }
    when {
        r == null -> Hint("불러오는 중…")
        r.cfgs.isEmpty() -> Hint("기록이 더 쌓이면 나타나요.")
        else -> {
            val rows = r.cfgs.take(10)
            val scale = rows.maxOf { maxOf(it.pctPerHour, it.modelPctPerHour) }.coerceAtLeast(1.0)
            rows.forEachIndexed { i, c -> if (i > 0) Divider(); CfgBars(c, scale) }
        }
    }
    r?.charge?.let { c ->
        Divider()
        KV("충전", String.format(Locale.KOREA, "시간당 +%.0f%% · %s 기록", c.pctPerHour, BatteryEstimate.hoursText(c.hours)))
    }
}

@Composable
private fun CfgBars(c: CfgRow, scale: Double) = Column(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
    Row(verticalAlignment = Alignment.Bottom) {
        Text(c.label, style = T.body, modifier = Modifier.weight(1f).padding(end = 8.dp))
        c.fullHours?.let { Text("100%로 약 " + BatteryEstimate.hoursText(it), style = T.bodyM) }
    }
    val ink = C.text; val blue = C.info; val track = C.track
    Canvas(Modifier.fillMaxWidth().height(14.dp)) {
        val h = 5.dp.toPx(); val rr = CornerRadius(2.5.dp.toPx())
        fun bw(v: Double) = ((v / scale).coerceIn(0.0, 1.0) * size.width).toFloat().coerceAtLeast(2f)
        drawRoundRect(track, Offset(0f, 0f), Size(size.width, h), rr)
        drawRoundRect(ink, Offset(0f, 0f), Size(bw(c.pctPerHour), h), rr)
        drawRoundRect(track, Offset(0f, size.height - h), Size(size.width, h), rr)
        drawRoundRect(blue, Offset(0f, size.height - h), Size(bw(c.modelPctPerHour), h), rr)
    }
    val diff = if (c.pctPerHour > 0.1) (c.modelPctPerHour - c.pctPerHour) / c.pctPerHour * 100 else null
    Hint(
        String.format(Locale.KOREA, "실제 시간당 %.1f%% · 예측 %.1f%%", c.pctPerHour, c.modelPctPerHour) +
            (diff?.let { String.format(Locale.KOREA, " (%+.0f%%)", it) } ?: "") + " · " +
            BatteryEstimate.hoursText(c.hours) + " 기록"
    )
}

// --------------------------------------------------------------------------------------------- days --

/** Per day: % used (dark) and % charged (green) side by side, newest right; the numbers below. */
@Composable
private fun DaysCard(r: BatteryReport?) = Card(padding = 16.dp, gap = 10.dp) {
    Title("일별 기록")
    if (r == null) { Hint("불러오는 중…"); return@Card }
    if (r.days.isEmpty()) { Hint("기록이 없어요."); return@Card }
    val days = r.days.take(14).reversed() // oldest left
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        LegendMark(C.text, "닳음 %")
        LegendMark(C.charge, "충전 %")
    }
    DayBars(days)
    Divider()
    val fmt = DateTimeFormatter.ofPattern("M월 d일 (E)", Locale.KOREA)
    for (d in r.days.take(7)) Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Text(d.day.format(fmt), style = T.body, modifier = Modifier.weight(1f))
        Text(
            buildList {
                if (d.onHours > 0) add("사용 " + BatteryEstimate.hoursText(d.onHours))
                if (d.usedPct > 0) add("−${d.usedPct}%")
                if (d.chargedPct > 0) add("+${d.chargedPct}%")
                d.avgW?.let { add(String.format(Locale.KOREA, "%.2fW", it)) }
            }.joinToString(" · ").ifEmpty { "사용 없음" },
            style = T.small, color = C.sub,
        )
    }
}

@Composable
private fun DayBars(days: List<DayRow>) {
    val max = days.maxOf { maxOf(it.usedPct, it.chargedPct) }.coerceAtLeast(20).toFloat()
    val ink = C.text; val green = C.charge; val tm = rememberTextMeasurer(); val label = T.tiny.copy(color = C.sub)
    Canvas(Modifier.fillMaxWidth().height(120.dp)) {
        val bottom = size.height - 16.dp.toPx()
        val slots = maxOf(days.size, 7)
        val slot = size.width / slots
        val bw = minOf(slot * 0.32f, 12.dp.toPx())
        val gp = 2.dp.toPx(); val rr = CornerRadius(3.dp.toPx())
        days.forEachIndexed { i, d ->
            val cx = slot * (i + 0.5f)
            fun bar(v: Int, x: Float, c: Color) {
                if (v <= 0) return
                val h = (bottom * v / max).coerceAtLeast(2f)
                drawRoundRect(c, Offset(x, bottom - h), Size(bw, h), rr)
            }
            bar(d.usedPct, cx - bw - gp / 2, ink)
            bar(d.chargedPct, cx + gp / 2, green)
            val lay = tm.measure("${d.day.dayOfMonth}", label)
            drawText(lay, topLeft = Offset(cx - lay.size.width / 2, bottom + 3.dp.toPx()))
        }
        drawLine(ink.copy(alpha = 0.15f), Offset(0f, bottom), Offset(size.width, bottom), 1.dp.toPx())
    }
}

// ------------------------------------------------------------------------------------------- folds --

/** A card that opens on tap; [note] shows on the right while closed. */
/** A card that opens on tap; [note] shows on the right while closed. [padded] false: the rows bring their own padding (edge-to-edge touch). */
@Composable
private fun Fold(title: String, note: String? = null, padded: Boolean = true, content: @Composable ColumnScope.() -> Unit) {
    var open by remember { mutableStateOf(false) }
    Card(padding = 0.dp, gap = 0.dp) {
        Row(Modifier.fillMaxWidth().clickable { open = !open }.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = T.section, modifier = Modifier.weight(1f))
            if (!open && note != null) Text(note, style = T.small, color = C.sub, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 8.dp, end = 8.dp))
            Text(if (open) "접기 ▴" else "펼치기 ▾", style = T.small, color = C.info)
        }
        if (open) {
            Divider()
            Column(
                Modifier.fillMaxWidth().then(if (padded) Modifier.padding(16.dp) else Modifier),
                verticalArrangement = Arrangement.spacedBy(if (padded) 8.dp else 0.dp), content = content,
            )
        }
    }
}

/** A switch row that toggles when tapped anywhere on it, padded to the card's edge. */
@Composable
private fun SwitchBlock(title: String, on: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit, hint: @Composable ColumnScope.() -> Unit = {}) =
    SwitchRow(
        title, on, enabled = enabled,
        modifier = Modifier.fillMaxWidth().clickable(enabled = enabled) { onChange(!on) }.padding(16.dp),
        onChange = onChange, hint = hint,
    )

/** A card title (a little larger than [T.section]) with an optional one-line explanation under it. */
@Composable
private fun Title(text: String, sub: String? = null) = Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
    Text(text, style = T.section.copy(fontSize = 16.sp, lineHeight = 22.sp))
    if (sub != null) Hint(sub)
}

@Composable
private fun HistoryBody(hist: List<FitRecord>) {
    if (hist.any { it.err != null }) {
        Text("학습할 때마다 그 전 값의 실제 오차", style = T.bodyM)
        ErrBars(hist.takeLast(14))
        Divider()
    }
    HistoryList(hist)
}

@Composable
private fun HistoryList(hist: List<FitRecord>) {
    for (h in hist.reversed().take(14)) Column(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(date("M월 d일 HH:mm", h.at), style = T.body, modifier = Modifier.weight(1f))
            Text(h.err?.let { "실제 오차 " + pm(it) } ?: "실제 오차 —", style = T.body, color = if (h.err != null) C.text else C.sub)
        }
        Hint(
            "기록 ${BatteryEstimate.hoursText(h.hours)}로 학습 · " +
                String.format(Locale.KOREA, "기본 %.2f · 노즐 %.2f · 등 %.2fW", h.base, h.nozzle, h.led) +
                ""
        )
    }
}

/** The newest log lines as recorded: every value that goes into learning. */
@Composable
private fun RecentLines(r: BatteryReport) {
    if (r.recent.isEmpty()) Hint("아직 없어요.")
    var day: String? = null
    for (s in r.recent.asReversed().take(30)) {
        val d = date("M월 d일 (E)", s.t)
        if (d != day) { day = d; Text(d, style = T.small, color = C.sub, modifier = Modifier.padding(top = 6.dp)) }
        Text(BatteryReports.line(s), style = T.small)
    }
}

// ------------------------------------------------------------------------------------------- misc --

@Composable
private fun SyncLine(r: BatteryReport) = Hint(
    buildString {
        append("이 기기 서버 동기화: ")
        append(if (r.syncAt > 0) date("M/d HH:mm", r.syncAt) else "아직 안 함")
        if (r.upTo > 0) append(" · " + date("M/d HH:mm", r.upTo) + " 기록까지 올림")
    },
    Modifier.fillMaxWidth(), align = TextAlign.Center,
)

private fun w(x: Double) = String.format(Locale.KOREA, "%.2fW", x)
private fun pm(e: Double) = "±" + e.roundToInt().coerceAtLeast(1) + "%"
private fun date(p: String, t: Long) = java.text.SimpleDateFormat(p, Locale.KOREA).format(java.util.Date(t))

@Composable
private fun KV(k: String, v: String) = Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
    Text(k, style = T.body, modifier = Modifier.weight(1f))
    Text(v, style = T.body, color = C.sub)
}

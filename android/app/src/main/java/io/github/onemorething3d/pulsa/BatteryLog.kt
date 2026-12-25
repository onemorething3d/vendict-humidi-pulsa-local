package io.github.onemorething3d.pulsa

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.pow

/*
 * Battery log + daily learning.
 *
 * Log: one JSON line per snapshot of the settings that matter for power ([KEYS]) and the battery reading.
 * Written from every read while the app is open (only when something changed, or every 5 min) and every
 * 15 min in the background over the cloud (BatteryWorker). Kept 30 days, on this phone only.
 *
 * Learning (once a day, [BatteryLog.dailyFitIfDue]): cut the log into stretches with one setting, then fit
 * the watts of each part (base, nozzles, LEDs, UV; standby; charger) to the energy those stretches really
 * used — weighted least squares, newer days count more, held near the built-in values when the log
 * doesn't say much (ridge). The result drives the time-left numbers.
 */

/** Device keys that set the power draw, plus the battery reading. "WiFi" is not the device's own: the app
 *  adds it from what it last saw ([DeviceNet]); "Battery Saver" and "WiFi" from v2.39. */
val BATTERY_KEYS = listOf(
    "Battery", "Charging", "Power", "Mist Channel", "Mist Level Left", "Mist Level Right",
    "Light Mode", "Brightness", "UV Sterilize", "Water Low", "Battery Saver", BatteryModel.WIFI,
)

/**
 * One line for the connection log when what the humidifier says about itself changes (v2.46): power,
 * water, and its own status line without the voltage. For "Water Low" that sticks after a refill
 * (2026-12-07) — to see what the firmware reports while it runs.
 */
object DeviceState {
    private val MV = Regex("\\s*B\\d{4}mV")
    fun line(p: Map<String, Any?>): String? {
        if (!p.containsKey("Power")) return null
        val st = (p["Status"] as? String)?.replace(MV, "")?.trim()?.take(160)
        return "가습기 상태: 전원 " + (if (p["Power"] == true) "켜짐" else "꺼짐") +
            (if (p["Water Low"] == true) " · 물 부족" else "") + (st?.let { " · $it" } ?: "")
    }
}

data class Snap(val t: Long, val p: Map<String, Any?>) {
    val pct get() = (p["Battery"] as? Number)?.toDouble()?.takeIf { it in 0.0..100.0 }?.toInt()
    val charging get() = p["Charging"] as? Boolean ?: false
    val power get() = p["Power"] as? Boolean ?: false
    /** Battery voltage in mV from the firmware status line (v2.39; older lines have none). */
    val mv get() = (p[MV] as? Number)?.toInt()
    /** How it was read: "ble", "relay", "cloud" (app), "keep" (상시 기록), "bg" (background cloud). v2.39. */
    val src get() = p[SRC] as? String
    /** Everything but the readings: same cfg = same draw. */
    val cfg get() = p - "Battery" - MV - SRC
    /** Same setting and same %, whatever the voltage did. */
    fun same(o: Snap) = pct == o.pct && cfg == o.cfg

    fun json(): String = JSONObject().put("t", t).also { o -> for ((k, v) in p) o.put(k, v) }.toString()

    companion object {
        fun parse(line: String): Snap? = runCatching {
            val o = JSONObject(line)
            Snap(o.getLong("t"), (BATTERY_KEYS + MV + SRC).filter { o.has(it) }.associateWith { o.get(it).takeUnless { v -> v == JSONObject.NULL } })
        }.getOrNull()

        const val MV = "mV"
        const val SRC = "src"
        private val MV_RE = Regex("B(\\d{4})mV")

        /** Battery voltage from the status line ("… B4182mV"). */
        fun millivolts(params: Map<String, Any?>): Int? = (params["Status"] as? String)?.let { MV_RE.find(it)?.groupValues?.get(1)?.toIntOrNull() }

        fun of(t: Long, params: Map<String, Any?>, src: String? = null): Snap {
            var p = BATTERY_KEYS.filter { params.containsKey(it) && params[it] != null }.associateWith { params[it] }
            millivolts(params)?.let { p = p + (MV to it) }
            if (src != null) p = p + (SRC to src)
            return Snap(t, p)
        }
    }
}

/**
 * A stretch with one setting: battery went from [p0] to [p1] in [hours].
 * [exact]: both ends are moments the reading changed, so exactly |p0−p1| % were used in between (no
 * rounding error); otherwise the ends are plain reads and the count is off by up to one either way.
 */
data class Segment(
    val start: Long, val end: Long, val p0: Int, val p1: Int, val cfg: Map<String, Any?>, val exact: Boolean = false,
    /** For the report: the plain first/last reads this piece stands for (the whole run adds up). */
    val raw0: Int = p0, val raw1: Int = p1,
    /** For a measured final 99→100 interval only, the first % seen in this charging session. */
    val finishFrom: Int? = null,
    /** Observed charging pace at the start of this piece, before its result is known. */
    val pace: ChargePace? = null,
) {
    val hours get() = (end - start) / 3_600_000.0
    val charging get() = cfg["Charging"] as? Boolean ?: false
    val power get() = cfg["Power"] as? Boolean ?: false
    /** Middle of the range it covered. */
    val midPct get() = (p0 + p1) / 2.0
}

/** Minutes per equivalent untapered percent. Compare sessions at different charge levels
 * using the fixed reference curve, independent of the model being trained. */
data class ChargePace(val minutesPerPct: Double, val weight: Double) {
    fun scale(netWatts: Double): Double {
        val ratio = minutesPerPct * netWatts / (60 * BatteryModel.WH_PER_PCT)
        return 1 + weight * (ratio.coerceIn(0.5, 4.0) - 1)
    }
}

data class ChargeProgress(val startPct: Int, val elapsedAt99: Int, val pace: ChargePace? = null)

/** Follow a charge across setting changes. Only learn a finish bracketed by frequent reads at both ends. */
class ChargeRun {
    private var last: Snap? = null
    private var startPct = 0
    private var paceStart: Snap? = null
    private var at99 = 0L
    private var measured = false

    fun read(s: Snap): Segment? {
        val pct = s.pct?.takeIf { it > 0 } ?: return null
        val prev = last
        val gap = if (prev == null) Long.MAX_VALUE else s.t - prev.t
        val close = gap in 1..10 * 60_000L
        last = s.takeIf { s.charging && pct < 100 }
        if (pct == 100 && prev?.pct == 99 && measured && close) {
            return Segment(at99, prev.t + gap / 2, 99, 100, prev.cfg, exact = true, finishFrom = startPct)
        }
        if (last == null) return null
        val fresh = prev == null || gap !in 0..Segments.MAX_GAP_SAME_MS || pct < prev.pct!!
        if (fresh) startPct = pct
        // A load change alters net input but does not turn a long charge into a top-up.
        if (fresh || prev == null || s.power != prev.power ||
            BatteryModel.mistLoad(s.p) != BatteryModel.mistLoad(prev.p) ||
            BatteryModel.ledLoad(s.p) != BatteryModel.ledLoad(prev.p) ||
            BatteryModel.uvLoad(s.p) != BatteryModel.uvLoad(prev.p)
        ) paceStart = s
        if (pct == 99) {
            if (fresh || prev?.pct != 99) {
                measured = !fresh && close && prev?.pct == 98
                at99 = if (measured) s.t - gap / 2 else s.t
            } else if (!close) measured = false
        }
        return null
    }

    // A few percent and several minutes are needed to see through rounding and the plug-in jump.
    private fun pace(s: Snap): ChargePace? {
        val pct = s.pct!!
        val first = paceStart ?: return null
        val from = first.pct!!
        val minutes = (s.t - first.t) / 60_000L
        if (pct >= 99 || pct - from < 3 || minutes < 15) return null
        val equivalent = (from until pct).sumOf { BatteryModel.CHARGE_BANDS[BatteryModel.bandOf(it + 0.5)] }
        // Blend with 20 minutes of the usual pace. Whole minutes avoid UI churn on each BLE poll.
        return ChargePace(minutes / equivalent, minutes / (minutes + 20.0))
    }

    fun progress(): ChargeProgress? = last?.let {
        ChargeProgress(startPct, if (it.pct == 99) ((it.t - at99) / 60_000L).toInt() else 0, pace(it))
    }
}

object Segments {
    const val MAX_GAP_MS = 20 * 60_000L      // background reads come every 15 min
    /** With the same setting on both sides, a longer unwatched gap still joins (v2.39: overnight reads
     *  came 30–40 min apart, the morning charge 57–65 min; the reading only falls, so the stretch is still measured right). */
    const val MAX_GAP_SAME_MS = 90 * 60_000L
    const val SETTLE_MS = 90_000L            // reading jumps a few % right after charger/power changes
    const val SETTLE_KEEP_MS = 10 * 60_000L
    const val JUMP_PCT = 2                   // a bigger step between two reads is a gap in watching, not one change  // ...but a settling read still counts if the next one is this far off
    const val MIN_MS = 5 * 60_000L
    const val MIN_COUNT_MS = 10 * 60_000L    // a stretch measured by plain reads needs this much

    /**
     * Cut the log into stretches of one setting, then measure each one as tightly as the reads allow:
     *  - the reading only moves one way (down on battery, up on the charger); a step the other way (the
     *    voltage-based reading bouncing back after a load change) starts a new stretch there;
     *  - on battery, reads still at 100 % are left out (the firmware sits at 100 for a long time after a full
     *    charge — that energy is learned separately, [BatteryFit.plateaus]);
     *  - with two or more changes, the stretch runs from the first change to the last ([Segment.exact]); a
     *    change happened between two reads, so its moment is taken halfway between them;
     *  - a long exact stretch is cut where it crosses into another [BatteryModel.BAND_PCT] % range (each
     *    piece at least [MIN_MS]), so each piece sits in one range and the speed of each range can be seen.
     */
    fun cut(snaps: List<Snap>): List<Segment> {
        val out = ArrayList<Segment>()
        val charge = ChargeRun()
        val paces = java.util.TreeMap<Long, ChargePace?>()
        var run = ArrayList<Snap>()
        var prev: Snap? = null
        var settleUntil = 0L
        var settling: Snap? = null // last read skipped while settling
        fun close() {
            for (s in measure(run)) {
                // A change is dated at the midpoint. Use only the reads already available then.
                val pace = paces.floorEntry(s.start)?.value
                out += if (pace == null) s else s.copy(pace = pace)
            }
            run = ArrayList()
            paces.clear()
        }
        for (s in snaps.sortedBy { it.t }) {
            if (s.pct == null) continue
            val pr = prev
            // Right after power-up the device reports Battery 0 for a moment (v2.18): not a real reading.
            if (s.pct == 0 && (pr == null || pr.pct!! > 5)) continue
            val finish = charge.read(s)
            if (pr == null || s.t - pr.t > MAX_GAP_SAME_MS || s.cfg != pr.cfg || finish != null) {
                settling = null
                // A change at s: the old stretch ends at the last read that still had the old setting.
                close()
                if (finish != null) out += finish
                val newMode = pr != null && (s.charging != pr.charging || s.power != pr.power)
                settleUntil = if (newMode) s.t + SETTLE_MS else 0L
            }
            prev = s
            if (s.t < settleUntil) { settling = s; continue }
            // The next read came long after (sparse reads): the settling read starts the stretch, else the
            // whole stretch would be lost (07:48 charger on, then reads at 08:12 and 09:09 on 2026-12-07).
            val st = settling
            settling = null
            if (st != null && run.isEmpty() && st.cfg == s.cfg && s.t - st.t > SETTLE_KEEP_MS && st.pct!! > 0 &&
                !(!st.charging && st.pct == 100)) run.add(st)
            if (s.pct == 100) { close(); continue }
            // Don't add the wait at 99% to an approximate segment ending at 99%.
            if (s.charging && s.pct == 99 && run.lastOrNull()?.pct == 99) continue
            val last = run.lastOrNull()
            if (last != null && (if (s.charging) s.pct!! < last.pct!! else s.pct!! > last.pct!!)) {
                close() // bounced the wrong way: start again from here
            }
            if (s.charging) paces[s.t] = charge.progress()?.pace
            run.add(s)
        }
        close()
        return out
    }

    /** Whether going from [a] to [b] % finishes a range: down past a multiple of 10 (90→80 uses 90..81),
     *  up onto one (80→90). */
    fun crossesBand(a: Int, b: Int, charging: Boolean): Boolean {
        val bp = BatteryModel.BAND_PCT
        val lo = minOf(a, b); val hi = maxOf(a, b)
        if (lo == hi) return false
        return if (charging) (lo / bp + 1) * bp <= hi else (hi - 1) / bp * bp >= lo
    }

    private fun measure(run: List<Snap>): List<Segment> {
        if (run.size < 2) return emptyList()
        val cfg = run.first().cfg
        val first = run.first().pct!!; val last = run.last().pct!!
        // Moments the reading changed (halfway between the two reads), with the new reading. A jump of several %
        // between sparse reads went through all the % in between at unknown moments: then the two reads
        // themselves are the marks (off by at most a % each, little next to the jump).
        val changes = ArrayList<Pair<Long, Int>>()
        fun mark(t: Long, p: Int) { if (changes.lastOrNull()?.let { it.first == t || it.second == p } != true) changes += t to p }
        for (i in 1 until run.size) {
            val a = run[i - 1]; val b = run[i]
            if (a.pct == b.pct) continue
            if (kotlin.math.abs(b.pct!! - a.pct!!) <= JUMP_PCT) mark((a.t + b.t) / 2, b.pct!!)
            else { mark(a.t, a.pct!!); mark(b.t, b.pct!!) }
        }
        if (changes.size >= 2 && changes.last().first - changes.first().first >= MIN_MS) {
            val out = ArrayList<Segment>()
            var from = changes.first()
            for (i in 1 until changes.size) {
                val c = changes[i]
                val lastOne = i == changes.lastIndex
                val bigEnough = crossesBand(from.second, c.second, cfg["Charging"] == true) && c.first - from.first >= MIN_MS
                // Don't leave a tail too short to stand alone: the last piece takes it.
                val tailOk = changes.last().first - c.first >= MIN_MS
                if (lastOne || (bigEnough && tailOk)) {
                    out += Segment(from.first, c.first, from.second, c.second, cfg, exact = true)
                    from = c
                }
            }
            // The report counts the whole run: the first piece starts at the first read, the last ends at the last.
            out[0] = out[0].copy(raw0 = first)
            out[out.lastIndex] = out[out.lastIndex].copy(raw1 = last)
            return out
        }
        val a = run.first(); val b = run.last()
        return if (b.t - a.t >= MIN_COUNT_MS) listOf(Segment(a.t, b.t, first, last, cfg)) else emptyList()
    }
}

/**
 * Daily learning (v2.37 makes it robust against what the real log showed):
 *  - weighted least squares where a stretch counts by its length (its noise grows with time), plus up to a
 *    % of rounding for stretches without exact ends;
 *  - outliers (a stuck reading, a bump from the hand on the button) are found and turned down by an
 *    iterated Huber fit, and impossible speeds are dropped first;
 *  - held near the built-in values when the log doesn't say much (ridge, in hours of full load);
 *  - the per-range speed factors, the charging slow-down and the 100 % plateau are learned too, each
 *    pulled toward "no effect" until the log shows one.
 */
object BatteryFit {
    private const val LAMBDA = 1.0          // pull toward the starting values: worth 1 h at full load each
    private const val DAYS = 14
    // Keep rare low bands and different nozzle settings informative throughout the two weeks.
    private const val DECAY = 0.97          // per day of age
    private const val ROUND_H = 0.25        // a ±1 % count error is worth this many hours of noise
    private const val HUBER = 2.0
    private const val REJECT = 6.0
    private const val MAX_PCT_H = 80.0      // faster than this on battery is not a real reading
    private const val BAND_SMOOTH = 0.3     // neighbouring ranges held together (Wh of evidence)
    private const val BAND_PULL = 0.05      // a range with no log drifts slowly back toward 1
    private const val BAND_MIN = 0.25
    private const val BAND_MAX = 4.0
    private const val REFINE_HOLD = 1.0     // [refine]: hours of error a value must save to move e^1 from its start

    private fun age(now: Long, t: Long) = DECAY.pow(((now - t) / 86_400_000.0).coerceAtLeast(0.0))

    // A charger can change overnight. Halve its evidence every 12 hours, independently
    // of discharge and the final 99→100 wait. All devices can derive this from the synced log.
    private fun chargeWeight(now: Long, s: Segment) =
        0.5.pow((now - s.end).coerceAtLeast(0L) / 43_200_000.0)

    /** Learn everything from the raw log (what the app runs once a day). */
    fun fitLog(snaps: List<Snap>, now: Long, prior: PowerModel = PowerModel()): PowerModel {
        val segs = Segments.cut(snaps.filter { it.t <= now })
        val ls = fit(segs, now, prior)
        // v2.61: tune on real time from two starts — the least-squares values and the values in hand — and keep
        // whichever then matches the log's real times better (on the shared log of 12/06–09 the least-squares
        // step moved a good start the wrong way: 5.0 % → 9.8 % off, and tuning from there stopped at 6.8 %).
        val recent = segs.filter { now - it.end <= DAYS * 86_400_000L }
        // Compare both starts with the same pull to the prior. Raw training error alone chose
        // 1.49 W/nozzle on the first evening (~1 h), then missed the next night by a third.
        fun off(m: PowerModel): Double {
            val score = score(recent, m) { chargeWeight(now, it) }
            val hours = ((score.drainErr ?: 0.0) * score.drainH + (score.chargeErr ?: 0.0) * score.chargeH) / 100
            fun values(x: PowerModel) = listOf(x.base, x.nozzle, x.led, x.uv, x.wifi, x.standby, x.chargeIn) +
                x.bands + x.chargeBands
            val penalty = values(m).zip(values(prior)).sumOf { (a, b) ->
                val d = kotlin.math.ln(a.coerceAtLeast(1e-6) / b.coerceAtLeast(1e-6))
                d * d
            }
            val slope = m.standbySlope - prior.standbySlope
            return hours + REFINE_HOLD * (penalty + slope * slope)
        }
        // The values in hand come first, so a tie keeps them; with too little drain log to judge (v2.63) they are
        // kept outright, or the least-squares start could win on the charging error alone.
        val initial = prior.copy(learnedAt = ls.learnedAt, hours = ls.hours)
        val held = refine(segs, initial, now)
        val m = if (score(recent, ls).drainErr == null) held else listOf(initial, held, refine(segs, ls, now)).minBy(::off)
        // No 100 % plateau (v2.61): the log shows the reading leaves 100 within minutes once the charger is out;
        // the long stays at 100 were still on the charger, which the firmware doesn't tell at 100 %.
        // A median with two prior observations keeps one interrupted or unusually long finish
        // from moving a whole class. A sparse jump straight to 100% tells us nothing here.
        fun finish(topUp: Boolean, initial: Double): Double {
            val times = recent.mapNotNull { s ->
                val start = s.finishFrom ?: return@mapNotNull null
                if ((start >= BatteryModel.TOP_UP_PCT) == topUp) s.hours * 60 else null
            }
            return median(times + listOf(initial, initial))
        }
        return m.copy(topWh = 0.0, finishMin = finish(false, prior.finishMin), topUpMin = finish(true, prior.topUpMin))
    }

    fun fit(segs: List<Segment>, now: Long, prior: PowerModel = PowerModel()): PowerModel {
        val recent = segs.filter { now - it.end <= DAYS * 86_400_000L && it.hours > 0 }
        var usedH = 0.0

        // ---- running on battery, power on: y (Wh) = band · (h·base + h·mist·nozzle + h·led·led + h·uv·uv + h·wifi·wifi)
        val on = recent.filter { !it.charging && it.power && it.p1 <= it.p0 && (it.p0 - it.p1) / it.hours <= MAX_PCT_H }
        val th0 = doubleArrayOf(prior.base, prior.nozzle, prior.led, prior.uv, prior.wifi)
        val np = th0.size
        val xs = on.map { s ->
            val h = s.hours
            doubleArrayOf(h, h * BatteryModel.mistLoad(s.cfg), h * BatteryModel.ledLoad(s.cfg), h * BatteryModel.uvLoad(s.cfg), h * BatteryModel.wifiLoad(s.cfg))
        }
        val ys = on.map { (it.p0 - it.p1) * BatteryModel.WH_PER_PCT }
        // Noise of a stretch ~ its length (+ rounding when the ends are plain reads).
        val base = on.map { s -> age(now, s.end) / (s.hours + if (s.exact) 0.0 else ROUND_H) }
        var robust = DoubleArray(on.size) { 1.0 }
        // The battery's curve as the weight of a % in each range (1 = WH_PER_PCT; bands = 1/c). A stretch over
        // several ranges counts in each by its number of % there.
        val counts = on.map { s -> BatteryModel.pctCounts(s.p1, s.p0) }
        var c = DoubleArray(BatteryModel.BANDS) { 1.0 / prior.bands.getOrElse(it) { 1.0 } }
        // Speed factor of a stretch: its % over the weight of those % (stuck reading: the range it sat in).
        fun f(k: Int): Double {
            val d = on[k].p0 - on[k].p1
            return if (d > 0) d / dot(counts[k], c) else 1.0 / c[band(on[k].p0 - 0.5)]
        }
        // Wi‑Fi can only be told from base once the log has stretches with Wi‑Fi known (on and off): until
        // then it stays at the start value (else the two just share whatever base is).
        val wifiKnownH = on.filter { it.cfg.containsKey(BatteryModel.WIFI) }.sumOf { it.hours }
        val wifiLambda = if (wifiKnownH < 0.5) 1e6 else LAMBDA
        var th = th0
        repeat(6) {
            // 1) watts, with the current curve and outlier weights
            val a = Array(np) { DoubleArray(np) }; val b = DoubleArray(np)
            for (k in on.indices) {
                val fk = f(k)
                val w = base[k] * robust[k]
                val x = xs[k].map { it * fk }
                for (i in 0 until np) { b[i] += w * x[i] * ys[k]; for (j in 0 until np) a[i][j] += w * x[i] * x[j] }
            }
            for (i in 0 until np) { val l = if (i == 4) wifiLambda else LAMBDA; a[i][i] += l; b[i] += l * th0[i] }
            th = (solve(a, b) ?: th0).let { r -> DoubleArray(np) { r[it].coerceIn(th0[it] * 0.3, th0[it] * 3.0) } }
            // 2) outliers: residuals in units of their own noise, scale from the median
            if (on.size >= 4) {
                val res = on.indices.map { k -> (ys[k] - f(k) * dot(xs[k], th)) * kotlin.math.sqrt(base[k] / age(now, on[k].end)) }
                val scale = (median(res.map { kotlin.math.abs(it) }) * 1.4826).coerceAtLeast(0.02)
                // Huber; far out (a stuck reading, a mis-set stretch) left out altogether.
                robust = DoubleArray(on.size) { k -> kotlin.math.abs(res[k]) / scale }
                    .map { r -> if (r <= HUBER) 1.0 else if (r > REJECT) 0.0 else HUBER / r }.toDoubleArray()
            }
            // 3) the curve: Wh the watts say was used = Σ (% in a range × its weight) × WH_PER_PCT
            c = fitCurve(on.indices.filter { on[it].p0 > on[it].p1 }.map { k -> Triple(counts[k], dot(xs[k], th), base[k] * robust[k]) }, prior.bands)
        }
        val bands = DoubleArray(BatteryModel.BANDS) { 1.0 / c[it] }
        usedH += on.sumOf { it.hours }
        val m1 = prior.copy(base = th[0], nozzle = th[1], led = th[2], uv = th[3], wifi = th[4], bands = bands.toList())

        // ---- standby (off, no charger): average of what's left after Wi‑Fi, with 2 h of the starting value mixed in
        var sy = 2.0 * prior.standby; var sh = 2.0
        for (s in recent) if (!s.charging && !s.power && s.p1 <= s.p0) {
            val w = age(now, s.end)
            val wh = drainHours(s, m1) * BatteryModel.watts(s.cfg, m1) - m1.wifi * BatteryModel.wifiLoad(s.cfg) * s.hours
            sy += w * wh; sh += w * s.hours; usedH += s.hours
        }
        val standby = (sy / sh).coerceIn(prior.standby * 0.3, prior.standby * 3)
        val m2 = m1.copy(standby = standby)

        // ---- charger: what went in ≈ battery gain (each % slowed as its range says) + what the unit used.
        // The charge curve itself is tuned in [refine], on the time the stretches really took.
        val chg = recent.filter { it.charging && it.p0 < 99 && it.p1 > it.p0 }
        usedH += chg.sumOf { it.hours } + recent.filter { it.finishFrom != null }.sumOf { it.hours }
        var cy = 1.0 * prior.chargeIn; var ch = 1.0
        for (s in chg) {
            val w = chargeWeight(now, s)
            var e = 0.0; var x = s.p0.toDouble()
            while (x < s.p1) { e += BatteryModel.WH_PER_PCT * m2.chargeBand(x + 0.5); x += 1.0 }
            cy += w * s.hours * (e / s.hours + BatteryModel.watts(s.cfg, m2)); ch += w * s.hours
        }
        val chargeIn = (cy / ch).coerceIn(prior.chargeIn * 0.3, prior.chargeIn * 3)
        return m2.copy(chargeIn = chargeIn, learnedAt = now, hours = usedH)
    }

    /**
     * v2.60: the least-squares values above fit watt-hours; the screen's error is about time. Starting from them,
     * nudge each value (on a log scale) while the total |predicted − real| time over the recent stretches goes
     * down — the same stretches [score] looks at, so one stuck or odd stretch can't pull much (absolute, not
     * squared). Each value is held near its start by [REFINE_HOLD] (in hours), so values the log says nothing
     * about stay where they were. On battery: watts, standby and the ten ranges; on the charger: input and
     * the ten charge ranges.
     */
    fun refine(segs: List<Segment>, m0: PowerModel, now: Long): PowerModel {
        val recent = segs.filter { now - it.end <= DAYS * 86_400_000L && it.hours > 0 }
        fun told(s: Segment) = kotlin.math.abs(s.p1 - s.p0).let { it > 0 && (s.exact || it >= SCORE_MIN_PCT) }
        val drain = recent.filter { !it.charging && it.p1 < it.p0 && (it.p0 - it.p1) / it.hours <= MAX_PCT_H && told(it) }
        val down = drain.filter { it.power }
        val up = recent.filter { it.charging && it.p0 < 99 && it.p1 > it.p0 && told(it) }
        var m = m0
        if (down.sumOf { it.hours } >= SCORE_MIN_H) {
            val w = down.map { age(now, it.end) }
            fun model(x: DoubleArray) = m.copy(
                base = kotlin.math.exp(x[0]), nozzle = kotlin.math.exp(x[1]), led = kotlin.math.exp(x[2]), uv = kotlin.math.exp(x[3]),
                wifi = kotlin.math.exp(x[4]), standby = kotlin.math.exp(x[5]), bands = List(BatteryModel.BANDS) { kotlin.math.exp(x[6 + it]) },
            )
            val x0 = (listOf(m.base, m.nozzle, m.led, m.uv, m.wifi.coerceAtLeast(1e-6), m.standby) + m.bands).map { kotlin.math.ln(it) }.toDoubleArray()
            val lo = DoubleArray(x0.size) { if (it < 6) x0[it] - kotlin.math.ln(3.0) else kotlin.math.ln(1 / BAND_MAX) }
            val hi = DoubleArray(x0.size) { if (it < 6) x0[it] + kotlin.math.ln(3.0) else kotlin.math.ln(1 / BAND_MIN) }
            // Wi‑Fi only moves once the log knows it on some stretches (as in [fit]); else it just trades with base.
            if (down.none { it.cfg.containsKey(BatteryModel.WIFI) }) { lo[4] = x0[4]; hi[4] = x0[4] }
            // With only part of one run, a fast band is easily mistaken for higher draw at every %.
            // Hold shared watts more tightly than individual bands for the first few hours.
            val hold = maxOf(1.0, 4.0 / down.sumOf { it.hours })
            val x = descend(x0, lo, hi, hold) { x ->
                val mm = model(x)
                down.indices.sumOf { k -> w[k] * kotlin.math.abs(drainHours(down[k], mm) - down[k].hours) }
            }
            m = model(x)
        }
        // Standby near full falls rapidly just after unplugging, then takes much longer
        // per percent. Keep these long, noisy intervals out of the active load and band fit.
        val off = drain.filterNot { it.power }
        if (off.sumOf { it.hours } >= SCORE_MIN_H) {
            val start = kotlin.math.ln(m.standby)
            fun model(x: DoubleArray) = m.copy(standby = kotlin.math.exp(x[0]), standbySlope = x[1])
            // Bound the change across either half of the top band to about a factor of four.
            val x = descend(
                doubleArrayOf(start, m.standbySlope),
                doubleArrayOf(start - 1, -0.3), doubleArrayOf(start + 1, 0.3),
            ) { x ->
                val mm = model(x)
                off.sumOf { age(now, it.end) * kotlin.math.abs(drainHours(it, mm) - it.hours) }
            }
            m = model(x)
        }
        if (up.sumOf { it.hours } >= SCORE_MIN_H) {
            val w = up.map { chargeWeight(now, it) }
            fun model(x: DoubleArray) = m.copy(chargeIn = kotlin.math.exp(x[0]), chargeBands = List(BatteryModel.BANDS) { kotlin.math.exp(x[1 + it]) })
            val x0 = (listOf(m.chargeIn) + m.chargeBands).map { kotlin.math.ln(it) }.toDoubleArray()
            val lo = DoubleArray(x0.size) { if (it == 0) x0[0] - kotlin.math.ln(3.0) else kotlin.math.ln(0.5) }
            val hi = DoubleArray(x0.size) { if (it == 0) x0[0] + kotlin.math.ln(3.0) else kotlin.math.ln(6.0) }
            val x = descend(x0, lo, hi) { x ->
                val mm = model(x)
                up.indices.sumOf { k -> w[k] * kotlin.math.abs(chargeHours(up[k], mm) - up[k].hours) }
            }
            m = model(x)
        }
        return m.copy(taper = m.chargeBands.last())
    }

    /** Hours the model gives for a fall from p0 to p1 on battery. */
    fun drainHours(s: Segment, m: PowerModel): Double {
        var h = 0.0; var x = s.p0.toDouble()
        while (x > s.p1) { h += 1.0 / BatteryModel.drainPctPerHour(s.cfg, m, x - 0.5); x -= 1.0 }
        return h
    }

    /** Hours the model gives for a rise from p0 to p1 on the charger. */
    fun chargeHours(s: Segment, m: PowerModel): Double {
        s.finishFrom?.let { return m.finishMinutes(it) / 60 }
        var h = 0.0; var x = s.p0.toDouble()
        while (x < s.p1) { h += 1.0 / BatteryModel.chargePctPerHour(s.cfg, x + 0.5, m); x += 1.0 }
        val net = BatteryModel.netChargeWatts(m, BatteryModel.watts(s.cfg, m))
        return h * (s.pace?.scale(net) ?: 1.0)
    }

    /** Coordinate descent in log space with a pull toward [x0] ([REFINE_HOLD] hours per unit² of log). */
    private fun descend(x0: DoubleArray, lo: DoubleArray, hi: DoubleArray, wattHold: Double = 1.0, cost: (DoubleArray) -> Double): DoubleArray {
        fun total(x: DoubleArray) = cost(x) + REFINE_HOLD * x.indices.sumOf { i ->
            val d = x[i] - x0[i]
            d * d * if (i < x.size - BatteryModel.BANDS) wattHold else 1.0
        }
        var x = DoubleArray(x0.size) { x0[it].coerceIn(lo[it], hi[it]) }
        var best = total(x)
        var step = 0.16
        var sweeps = 0
        while (step > 0.004 && sweeps < 300) {
            sweeps++
            var moved = false
            for (i in x.indices) for (d in doubleArrayOf(step, -step)) {
                val y = x.copyOf(); y[i] = (y[i] + d).coerceIn(lo[i], hi[i])
                if (y[i] == x[i]) continue
                val c = total(y)
                if (c < best - 1e-9) { x = y; best = c; moved = true; break }
            }
            if (!moved) step /= 2
        }
        return x
    }

    /**
     * Each time the battery came off the charger full and was then watched until the reading left 100 %:
     * (when, Wh used while it still said 100). A drop that skips a few % (100 → 96) means some of those %
     * went too, so they are taken off. Gaps in watching are fine while the setting stayed the same.
     */
    fun plateaus(snaps: List<Snap>, m: PowerModel): List<Pair<Long, Double>> {
        val out = ArrayList<Pair<Long, Double>>()
        var from: Snap? = null      // first read off the charger at 100
        var wh = 0.0
        var prev: Snap? = null
        for (s in snaps.sortedBy { it.t }) {
            val pct = s.pct ?: continue
            val pr = prev
            prev = s
            if (pct == 0) continue
            if (s.charging) { from = null; continue }
            if (pr == null) continue
            if (from == null) {
                // The charger came off between pr and s (that interval isn't counted: errs on the short side).
                if (pr.charging && pct == 100 && s.t - pr.t <= 60 * 60_000L) { from = s; wh = 0.0 }
                continue
            }
            val gap = s.t - pr.t
            if (gap > 60 * 60_000L || (gap > Segments.MAX_GAP_MS && s.cfg != pr.cfg)) { from = null; continue }
            if (pct == 100) { wh += BatteryModel.watts(pr.cfg, m) * gap / 3_600_000.0; continue }
            // Left 100 between pr and s: count half the last interval, then take off the skipped %.
            wh += BatteryModel.watts(pr.cfg, m) * gap / 2 / 3_600_000.0
            out += from.t to (wh - (99 - pct).coerceAtLeast(0) * BatteryModel.WH_PER_PCT).coerceAtLeast(0.0)
            from = null
        }
        return out
    }

    /**
     * How well [m] foretells what really happened in [segs] (v2.39): for each stretch that tells something
     * (exact ends, or at least [SCORE_MIN_PCT] %), the time the model says those % take vs the real time.
     * Error = Σ|predicted − real| / Σ real (so long stretches count more), separately on battery and on the
     * charger. Null where there is less than [SCORE_MIN_H] of such stretches.
     */
    fun score(segs: List<Segment>, m: PowerModel): FitScore = score(segs, m) { 1.0 }

    private fun score(segs: List<Segment>, m: PowerModel, chargeWeight: (Segment) -> Double): FitScore {
        var dErr = 0.0; var dH = 0.0; var dN = 0
        var cErr = 0.0; var cH = 0.0; var cN = 0
        for (s in segs) {
            if (s.hours <= 0) continue
            val d = kotlin.math.abs(s.p1 - s.p0)
            if (d == 0 || (!s.exact && d < SCORE_MIN_PCT)) continue
            if (!s.charging && s.p1 < s.p0) {
                if ((s.p0 - s.p1) / s.hours > MAX_PCT_H) continue
                dErr += kotlin.math.abs(drainHours(s, m) - s.hours); dH += s.hours; dN++
            } else if (s.charging && s.p1 > s.p0 && (s.p0 < 99 || s.finishFrom != null)) {
                val weight = if (s.finishFrom == null) chargeWeight(s) else 1.0
                cErr += weight * kotlin.math.abs(chargeHours(s, m) - s.hours)
                cH += weight * s.hours
                cN++
            }
        }
        return FitScore(
            if (dH >= SCORE_MIN_H) dErr / dH * 100 else null, dH, dN,
            if (cH >= SCORE_MIN_H) cErr / cH * 100 else null, cH, cN,
        )
    }

    /** What the log offers to learn each value from (the last [DAYS] days, as the fit sees them). */
    fun evidence(snaps: List<Snap>, now: Long): Evidence {
        val segs = Segments.cut(snaps).filter { now - it.end <= DAYS * 86_400_000L && it.hours > 0 }
        val on = segs.filter { !it.charging && it.power && it.p1 <= it.p0 }
        val chg = segs.filter { it.charging && it.p0 < 99 && it.p1 > it.p0 }
        val bandH = DoubleArray(BatteryModel.BANDS)
        for (s in on) {
            val n = BatteryModel.pctCounts(s.p1, s.p0); val tot = n.sum()
            if (tot > 0) for (i in n.indices) bandH[i] += s.hours * n[i] / tot else bandH[band(s.p0 - 0.5)] += s.hours
        }
        return Evidence(
            onH = on.sumOf { it.hours },
            mistH = on.sumOf { it.hours * BatteryModel.mistLoad(it.cfg) },
            ledH = on.sumOf { it.hours * BatteryModel.ledLoad(it.cfg) },
            uvH = on.sumOf { it.hours * BatteryModel.uvLoad(it.cfg) },
            wifiOnH = segs.filter { !it.charging && it.p1 <= it.p0 && it.cfg[BatteryModel.WIFI] == true }.sumOf { it.hours },
            wifiOffH = segs.filter { !it.charging && it.p1 <= it.p0 && it.cfg[BatteryModel.WIFI] == false }.sumOf { it.hours },
            offH = segs.filter { !it.charging && !it.power && it.p1 <= it.p0 }.sumOf { it.hours },
            chargeH = chg.sumOf { it.hours },
            topChargeH = chg.filter { it.p1 > 100 - BatteryModel.BAND_PCT }.sumOf { it.hours },
            plateaus = plateaus(snaps, PowerModel()).count { now - it.first <= DAYS * 86_400_000L },
            bandH = bandH.toList(),
        )
    }

    const val SCORE_MIN_PCT = 5
    const val SCORE_MIN_H = 0.5
    /** The report compares the models on this much of the newest log. */
    const val SCORE_DAYS = 3


    private fun band(pct: Double) = BatteryModel.bandOf(pct)

    /**
     * The curve from (% per range, Wh the watts say, weight) per stretch: weighted least squares on
     * Σ count·c·WH_PER_PCT = Wh. v2.61: learned as a ratio r to the start curve ([prior], c0 = 1/band), so the
     * known shape stays where the log is thin: neighbouring ratios held together, a ratio with no log drifting
     * to 1; then scaled so the average weight of a % stays that of the start curve.
     */
    fun fitCurve(obs: List<Triple<DoubleArray, Double, Double>>, prior: List<Double> = List(BatteryModel.BANDS) { 1.0 }): DoubleArray {
        val n = BatteryModel.BANDS
        val c0 = DoubleArray(n) { 1.0 / prior.getOrElse(it) { 1.0 } }
        val a = Array(n) { DoubleArray(n) }; val b = DoubleArray(n)
        for ((cnt, wh, w) in obs) {
            val z = DoubleArray(n) { cnt[it] * BatteryModel.WH_PER_PCT * c0[it] }
            for (i in 0 until n) { b[i] += w * z[i] * wh; for (j in 0 until n) a[i][j] += w * z[i] * z[j] }
        }
        for (i in 0 until n) { a[i][i] += BAND_PULL; b[i] += BAND_PULL }
        for (i in 0 until n - 1) { a[i][i] += BAND_SMOOTH; a[i + 1][i + 1] += BAND_SMOOTH; a[i][i + 1] -= BAND_SMOOTH; a[i + 1][i] -= BAND_SMOOTH }
        val r = solve(a, b) ?: DoubleArray(n) { 1.0 }
        val raw = DoubleArray(n) { (r[it] * c0[it]).coerceIn(1 / BAND_MAX, 1 / BAND_MIN) }
        val k = raw.average() / c0.average()
        return DoubleArray(n) { (raw[it] / k).coerceIn(1 / BAND_MAX, 1 / BAND_MIN) }
    }
    private fun dot(a: DoubleArray, b: DoubleArray) = a.indices.sumOf { a[it] * b[it] }
    private fun median(v: List<Double>): Double {
        if (v.isEmpty()) return 0.0
        val s = v.sorted(); val n = s.size
        return if (n % 2 == 1) s[n / 2] else (s[n / 2 - 1] + s[n / 2]) / 2
    }

    /** Gaussian elimination with partial pivoting; null if singular. */
    fun solve(a0: Array<DoubleArray>, b0: DoubleArray): DoubleArray? {
        val n = b0.size
        val a = Array(n) { a0[it].copyOf() }; val b = b0.copyOf()
        for (c in 0 until n) {
            val p = (c until n).maxBy { kotlin.math.abs(a[it][c]) }
            if (kotlin.math.abs(a[p][c]) < 1e-12) return null
            a[c] = a[p].also { a[p] = a[c] }; b[c] = b[p].also { b[p] = b[c] }
            for (r in c + 1 until n) {
                val f = a[r][c] / a[c][c]
                for (k in c until n) a[r][k] -= f * a[c][k]
                b[r] -= f * b[c]
            }
        }
        val x = DoubleArray(n)
        for (r in n - 1 downTo 0) x[r] = (b[r] - (r + 1 until n).sumOf { a[r][it] * x[it] }) / a[r][r]
        return x
    }
}

/** [BatteryFit.score]: time-prediction error in % (null = too little to say), hours and stretches it rests on. */
data class FitScore(val drainErr: Double?, val drainH: Double, val drainN: Int, val chargeErr: Double?, val chargeH: Double, val chargeN: Int)

/** [BatteryFit.evidence]: hours of log behind each learned value (nozzle/LED/UV in full-load hours). */
data class Evidence(
    val onH: Double, val mistH: Double, val ledH: Double, val uvH: Double, val offH: Double,
    /** On battery with Wi‑Fi seen on / off (lines from v2.39 on). */
    val wifiOnH: Double, val wifiOffH: Double,
    val chargeH: Double, val topChargeH: Double, val plateaus: Int, val bandH: List<Double>,
)

/**
 * One daily learning, kept to see it get better (v2.39). [err]: how far the model that was in use until
 * then really was off, on the log that came after it was learned (a true forecast test), in % of time;
 * [fitErr]: the new model on the last [BatteryFit.SCORE_DAYS] days (it has seen those, so it looks better).
 */
data class FitRecord(
    val at: Long, val hours: Double, val err: Double?, val errH: Double, val fitErr: Double?,
    val base: Double, val nozzle: Double, val led: Double,
) {
    fun json(): JSONObject = JSONObject().put("at", at).put("h", hours).put("e", err ?: JSONObject.NULL).put("eh", errH)
        .put("fe", fitErr ?: JSONObject.NULL).put("b", base).put("n", nozzle).put("l", led)

    companion object {
        const val KEEP = 30

        fun parse(o: JSONObject): FitRecord? = runCatching {
            fun d(k: String) = if (o.isNull(k)) null else o.getDouble(k)
            FitRecord(o.getLong("at"), o.getDouble("h"), d("e"), o.optDouble("eh", 0.0), d("fe"), o.getDouble("b"), o.getDouble("n"), o.getDouble("l"))
        }.getOrNull()

        fun decodeList(s: String?): List<FitRecord> = runCatching {
            val a = org.json.JSONArray(s!!)
            List(a.length()) { a.getJSONObject(it) }.mapNotNull(::parse)
        }.getOrDefault(emptyList())

        fun encodeList(l: List<FitRecord>): String = org.json.JSONArray().also { a -> l.forEach { a.put(it.json()) } }.toString()

        /** Both lists together: one per learning time, oldest first, the newest [KEEP]. */
        fun union(a: List<FitRecord>, b: List<FitRecord>, after: Long = 0): List<FitRecord> =
            (a + b).filter { it.at >= after && it.hours >= BatteryLog.MIN_FIT_H }.associateBy { it.at }.values.sortedBy { it.at }.takeLast(KEEP)
    }
}

// ------------------------------------------------------------------------------------------- report --

data class DayRow(val day: LocalDate, val onHours: Double, val usedPct: Int, val chargedPct: Int, val avgW: Double?)
data class CfgRow(val label: String, val hours: Double, val pctPerHour: Double, val modelPctPerHour: Double) {
    /** Full battery at this setting. */
    val fullHours get() = if (pctPerHour > 0.1) 100 / pctPerHour else null
}
data class BatteryReport(
    val days: List<DayRow>, val cfgs: List<CfgRow>, val charge: CfgRow?, val snaps: Int, val since: Long?,
    /** What learning right now would give, and both models scored on the newest log (v2.39). */
    val preview: PowerModel? = null,
    val scoreNow: FitScore? = null,
    val scoreNew: FitScore? = null,
    /** How many days [scoreNow]/[scoreNew] look back. */
    val scoreDays: Int = BatteryFit.SCORE_DAYS,
    val evidence: Evidence? = null,
    val hist: List<FitRecord> = emptyList(),
    /** This device's last battery-log exchange with the server, and the newest line it has sent. */
    val syncAt: Long = 0, val upTo: Long = 0,
    /** The newest lines as they are (newest last), to see what was recorded. */
    val recent: List<Snap> = emptyList(),
    /** The last [BatteryReports.SERIES_DAYS] days of lines with a %, oldest first: the battery chart (v2.41). */
    val series: List<Snap> = emptyList(),
    /** When it was built (the chart's right edge). */
    val at: Long = 0,
)

object BatteryReports {
    private val zone: ZoneId get() = ZoneId.systemDefault()

    fun label(p: Map<String, Any?>): String {
        val wifi = when (p[BatteryModel.WIFI]) { true -> " · Wi‑Fi"; false -> " · Wi‑Fi 끊김"; else -> "" }
        if (p["Power"] != true) return "전원 끔$wifi"
        val ch = when (p["Mist Channel"] as? String) { "Left" -> "왼쪽"; "Right" -> "오른쪽"; "Alternate" -> "교대"; else -> "양쪽" }
        fun lv(k: String) = (((p[k] as? Number)?.toInt() ?: 0) + 5) / 10 * 10
        val l = lv("Mist Level Left"); val r = lv("Mist Level Right")
        val mist = when {
            p["Mist Channel"] == "Left" -> "$ch $l%"
            p["Mist Channel"] == "Right" -> "$ch $r%"
            l == r -> "$ch $l%"
            else -> "$ch 왼$l·오$r%"
        }
        val br = (((p["Brightness"] as? Number)?.toInt() ?: 0) + 10) / 20 * 20
        val light = when (p["Light Mode"] as? String) {
            "Off" -> "무드등 끔"; "Pulse" -> "펄스 $br%"; "Rainbow" -> "레인보우 $br%"; else -> "단색 $br%"
        }
        return "$mist · $light" + (if (p["UV Sterilize"] == true) " · UV" else "") + (if (p["Battery Saver"] == true) " · 절전" else "") + wifi
    }

    fun build(snaps: List<Snap>, model: PowerModel): BatteryReport {
        val segs = Segments.cut(snaps)
        val byDay = segs.groupBy { Instant.ofEpochMilli(it.start).atZone(zone).toLocalDate() }
        val days = byDay.entries.sortedByDescending { it.key }.map { (d, ss) ->
            val on = ss.filter { !it.charging && it.power }
            val onH = on.sumOf { it.hours }
            val used = ss.filter { !it.charging }.sumOf { (it.raw0 - it.raw1).coerceAtLeast(0) }
            val charged = ss.filter { it.charging }.sumOf { (it.raw1 - it.raw0).coerceAtLeast(0) }
            val avgW = if (onH >= 0.25) on.sumOf { (it.p0 - it.p1) * BatteryModel.WH_PER_PCT } / onH else null
            DayRow(d, onH, used, charged, avgW)
        }
        val cfgs = segs.filter { !it.charging && it.power }.groupBy { label(it.cfg) }.mapNotNull { (lab, ss) ->
            val h = ss.sumOf { it.hours }
            if (h < 0.25) return@mapNotNull null
            val pct = ss.sumOf { it.p0 - it.p1 }.toDouble()
            val modelRate = ss.sumOf { BatteryModel.drainPctPerHour(it.cfg, model) * BatteryModel.rangeFactor(model, it.p1, it.p0) * it.hours } / h
            CfgRow(lab, h, (pct / h).coerceAtLeast(0.0), modelRate)
        }.sortedByDescending { it.hours }
        val chg = segs.filter { it.charging && (it.p0 < 99 || it.finishFrom != null) }
        val chgH = chg.sumOf { it.hours }
        val charge = if (chgH >= 0.1) CfgRow("충전", chgH, chg.sumOf { it.p1 - it.p0 } / chgH, 0.0) else null
        return BatteryReport(days, cfgs, charge, snaps.size, snaps.minOfOrNull { it.t })
    }

    const val RECENT = 40
    const val SERIES_DAYS = 7
    /** Gap between two lines that the chart does not bridge (nobody was reading; background reads come every 15 min). */
    const val SERIES_GAP_MS = 40 * 60_000L

    /** One log line in words: "12:37 · 99% · 꺼짐 · 교대 100% · 무드등 끔 · Wi‑Fi · 4.12V · 블루투스". */
    fun line(s: Snap, zone: ZoneId = this.zone): String {
        val t = Instant.ofEpochMilli(s.t).atZone(zone)
        val parts = ArrayList<String>()
        parts += "%02d:%02d".format(t.hour, t.minute)
        parts += s.pct?.let { "$it%" } ?: "—"
        if (s.charging) parts += "충전 중"
        parts += label(s.p).replace("전원 끔", "꺼짐")
        if (s.p["Water Low"] == true && !s.power) parts += "물 부족" // (on: a flag left from before a refill, ignored)
        s.mv?.let { parts += "%.2fV".format(it / 1000.0) }
        when (s.src) { "ble" -> "블루투스"; "relay" -> "중계"; "cloud" -> "클라우드"; "keep" -> "상시 기록"; "bg" -> "백그라운드"; else -> null }?.let { parts += it }
        return parts.joinToString(" · ")
    }

    /** [build] plus the comparison: the model in use vs learning now, both scored on the newest log. */
    fun full(snaps: List<Snap>, model: PowerModel, now: Long, cleared: Long = 0): BatteryReport {
        val base = build(snaps, model)
        val learn = snaps.filter { it.t in cleared..now }
        val preview = BatteryFit.fitLog(learn, now)
        val segs = Segments.cut(learn)
        // The newest few days; if that's too little to score, as far back as learning looks.
        var days = BatteryFit.SCORE_DAYS
        var recent = segs.filter { now - it.end <= days * 86_400_000L }
        if (BatteryFit.score(recent, model).let { it.drainErr == null && it.chargeErr == null }) {
            days = 14; recent = segs.filter { now - it.end <= days * 86_400_000L }
        }
        return base.copy(
            preview = preview, scoreNow = BatteryFit.score(recent, model), scoreNew = BatteryFit.score(recent, preview),
            scoreDays = days, evidence = BatteryFit.evidence(learn, now), recent = snaps.sortedBy { it.t }.takeLast(RECENT),
            series = snaps.filter { (it.pct ?: 0) > 0 && it.t <= now && now - it.t <= SERIES_DAYS * 86_400_000L }.sortedBy { it.t },
            at = now,
        )
    }
}

// --------------------------------------------------------------------------------------------- store --

/** The log file and the daily fit. One per process; safe to use from the UI and the background worker. */
class BatteryLog private constructor(ctx: Context) {
    private val file = File(ctx.filesDir, "battery-log.jsonl")
    private val lock = Any()
    private var last: Snap? = null       // last written
    private var lastSeen: Snap? = null   // last read (maybe not written)

    /** Note a read. Written when the setting or reading changed, or every [HEARTBEAT_MS] (so gaps mean
     *  "not watched"). Before a change, the previous read is written too, so the old stretch ends there. */
    fun record(t: Long, params: Map<String, Any?>, force: Boolean = false, src: String? = null) = synchronized(lock) {
        val s = Snap.of(t, params, src)
        if (s.pct == null) return@synchronized
        val l = last
        val changed = l == null || !l.same(s)
        if (changed && l != null) lastSeen?.takeIf { it.t > l.t && it.same(l) }?.let(::append)
        if (force || changed || t - (last?.t ?: 0) >= HEARTBEAT_MS) append(s)
        lastSeen = s
    }

    private fun append(s: Snap) {
        file.appendText(s.json() + "\n")
        last = s
    }

    fun read(): List<Snap> = synchronized(lock) {
        if (!file.isFile) return@synchronized emptyList()
        file.readLines().mapNotNull(Snap::parse)
    }

    /** Just the end of the log (about the last day or two): for checks that only look back a few hours. */
    fun readTail(maxBytes: Int = 256 * 1024): List<Snap> = synchronized(lock) {
        if (!file.isFile) return@synchronized emptyList()
        java.io.RandomAccessFile(file, "r").use { f ->
            val len = f.length()
            if (len <= maxBytes) return@synchronized file.readLines().mapNotNull(Snap::parse)
            f.seek(len - maxBytes)
            val buf = ByteArray(maxBytes); f.readFully(buf)
            // The first line is cut off: drop it.
            String(buf).substringAfter('\n').lineSequence().filter { it.isNotBlank() }.mapNotNull(Snap::parse).toList()
        }
    }

    /** When this process last wrote a line (0 = not yet). */
    val lastWriteAt: Long get() = last?.t ?: 0L

    /** Drop lines older than [KEEP_DAYS]. */
    fun prune(now: Long) = synchronized(lock) {
        val keep = read().filter { now - it.t <= KEEP_DAYS * 86_400_000L }
        file.writeText(keep.joinToString("") { it.json() + "\n" })
    }

    fun clear() = synchronized(lock) { file.delete(); last = null; lastSeen = null }

    /** Add snapshots from other devices (by time; ones already here are skipped). */
    fun merge(more: List<Snap>) = synchronized(lock) {
        val have = read()
        val times = have.mapTo(HashSet()) { it.t }
        val add = more.filter { it.t !in times && it.pct != null }
        if (add.isEmpty()) return@synchronized
        file.writeText((have + add).sortedBy { it.t }.joinToString("") { it.json() + "\n" })
        last = null; lastSeen = null
    }

    /** "기록 지우기" on another device. */
    fun dropBefore(t: Long) = synchronized(lock) {
        if (!file.isFile) return@synchronized
        file.writeText(read().filter { it.t >= t }.joinToString("") { it.json() + "\n" })
        last = null; lastSeen = null
    }

    /** Fit once a day (or now, [force]); returns the new model when it ran. */
    fun dailyFitIfDue(prefs: SharedPreferences, now: Long = System.currentTimeMillis(), force: Boolean = false): PowerModel? {
        val today = Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).toLocalDate().toString()
        // Once a day on whichever device comes first (the result is shared, PowerSync).
        // A new learning method (v2.37) refits once at once instead of waiting for tomorrow.
        val method = prefs.getInt(KEY_FIT_METHOD, 1)
        if (method > FIT_METHOD) return null // another device already shared a newer algorithm
        val newMethod = method < FIT_METHOD
        if (!force && !newMethod && (prefs.getString(KEY_FIT_DAY, null) == today || PowerSync.changedToday(prefs, now))) return null
        prune(now)
        // "처음 값으로" no longer cuts the log (v2.39): every line since "기록 지우기" keeps teaching.
        val cleared = prefs.getLong(PowerSync.KEY_CLEARED, 0L)
        val snaps = read().filter { it.t in cleared..now }
        val m = BatteryFit.fitLog(snaps, now)
        // Too little to learn from (a fresh install before the log has come down from the server, 2026-12-07
        // emulator): keep what is in use and try again on the next call instead of sharing start values.
        if (m.hours < MIN_FIT_H) return null
        // A sync or reset may have completed while we were fitting the log.
        if (prefs.getLong(PowerSync.KEY_AT, 0L) > now || prefs.getInt(KEY_FIT_METHOD, 1) > FIT_METHOD) return null
        val old = PowerModel.decode(prefs.getString(KEY_POWER_MODEL, null))
        val rec = record(snaps, old, m, now, prefs.getLong(KEY_LEARN_FROM, 0L))
        val hist = FitRecord.union(FitRecord.decodeList(prefs.getString(KEY_FIT_HIST, null)), listOf(rec), cleared)
        prefs.edit().putString(KEY_POWER_MODEL, m.encode()).putString(KEY_FIT_DAY, today).putLong(PowerSync.KEY_AT, now)
            .putString(KEY_FIT_HIST, FitRecord.encodeList(hist)).putInt(KEY_FIT_METHOD, FIT_METHOD).apply()
        return m
    }

    /**
     * The history line for a learning: how the model that was in use did on what came after it was set
     * (learned, or put back to the start values at [resetAt]), and how the new one fits the newest days.
     */
    private fun record(snaps: List<Snap>, old: PowerModel, new: PowerModel, now: Long, resetAt: Long): FitRecord {
        val segs = Segments.cut(snaps)
        val since = maxOf(old.learnedAt, resetAt).takeIf { it > 0 } ?: (now - BatteryFit.SCORE_DAYS * 86_400_000L)
        val after = BatteryFit.score(segs.filter { it.start >= since }, old)
        val fit = BatteryFit.score(segs.filter { now - it.end <= BatteryFit.SCORE_DAYS * 86_400_000L }, new)
        return FitRecord(now, new.hours, after.drainErr, after.drainH, fit.drainErr, new.base, new.nozzle, new.led)
    }

    companion object {
        const val HEARTBEAT_MS = 5 * 60_000L
        const val KEEP_DAYS = 30
        const val KEY_POWER_MODEL = "power_model"
        const val KEY_FIT_DAY = "power_fit_day"
        const val KEY_FIT_METHOD = "power_fit_method"
        /** 2 = v2.37: exact ends, outliers, ranges, charging slow-down, 100 % plateau.
         *  3 = v2.39: "처음 값으로" no longer limits the log it learns from (refits once with all of it).
         *  4 = v2.41: refit once at install (a 0-hour learning from a fresh install had replaced the shared values).
         *  5 = v2.60: charge curve of its own, values tuned on real time ([BatteryFit.refine]).
         *  6 = v2.61: start values from the log, curve learned as a ratio to them, tuning from two starts, no 100 % plateau. */
        // 7: separate the measured final 99→100 wait from the charging rate.
        // 8: isolate standby relaxation and adapt to the current charging pace.
        // 9: favour recent chargers while retaining two weeks of discharge evidence.
        const val FIT_METHOD = 9
        /** A learning needs at least this many hours of usable stretches to be kept and shared. */
        const val MIN_FIT_H = 1.0
        /** Set by "처음 값으로 되돌리기": the start values are in use from here (the log before still teaches). */
        const val KEY_LEARN_FROM = "power_learn_from"
        /** The daily learnings so far ([FitRecord], JSON array), shared with the other devices. */
        const val KEY_FIT_HIST = "power_fit_hist"

        @Volatile private var inst: BatteryLog? = null
        fun get(ctx: Context): BatteryLog = inst ?: synchronized(this) { inst ?: BatteryLog(ctx.applicationContext).also { inst = it } }
    }
}

/** Learned watts as text, e.g. "기본 0.25W · 분무 1.00W · 무드등 0.30W". */
fun PowerModel.summary(): String =
    "기본 %.2fW · 분무(노즐 100%%) %.2fW · 무드등(100%%) %.2fW · UV %.2fW · Wi‑Fi %.2fW · 꺼짐 %.2fW · 충전 %.1fW(90~99%% %.1f배 느림) · 100%% 유지 %.1fWh · 구간별 %s"
        .format(base, nozzle, led, uv, wifi, standby, chargeIn, chargeBands.last(), topWh, bands.joinToString("/") { "%.2f".format(it) })

/**
 * Whether the humidifier is on Wi‑Fi, as last seen in this process (v2.39), for the battery log: Wi‑Fi costs
 * power and the humidifier rides in the car off Wi‑Fi for hours. A cloud read means it is on; over Bluetooth
 * the app asks it now and then ([checkBle]: one small request every [CHECK_MS]).
 */
object DeviceNet {
    const val FRESH_MS = 15 * 60_000L
    const val CHECK_MS = 10 * 60_000L
    @Volatile private var wifi: Boolean? = null
    @Volatile private var at = 0L
    @Volatile private var triedAt = 0L

    fun set(on: Boolean, now: Long = System.currentTimeMillis()) { wifi = on; at = now }

    /** null = not known lately. */
    fun current(now: Long = System.currentTimeMillis()): Boolean? = wifi.takeIf { now - at <= FRESH_MS }

    /** Call inside the session's lock, after a read. */
    suspend fun checkBle(s: PulsaSession, now: Long = System.currentTimeMillis()) {
        if (now - triedAt < CHECK_MS) return
        triedAt = now
        runCatching { WifiProv.status(s) }.onSuccess { set(it is WifiStatus.Connected, now) }
    }

    /** The reading plus what's known about Wi‑Fi, for [BatteryLog.record]. */
    fun withWifi(params: Map<String, Any?>, now: Long = System.currentTimeMillis()): Map<String, Any?> =
        current(now)?.let { params + (BatteryModel.WIFI to it) } ?: params
}

package io.github.onemorething3d.pulsa

import org.json.JSONObject
import kotlin.math.roundToInt

/*
 * Time left on battery / to full, from the humidifier's settings.
 *
 * Battery: 21700 Li-ion 4,000 mAh 3.7 V (14.8 Wh); usable ≈ 3,400 mAh ≈ 12.5 Wh (cut-off 3.0–3.2 V,
 * 10–15 % conversion loss) → 1 % ≈ 0.125 Wh, taking the firmware's percentage as roughly linear in energy.
 *
 * Starting power model ([PowerModel] defaults), fitted to the HA history of the real unit (fw 2.0.4):
 *   2026-12-05 23:28→00:13  on, mist 99/100 %  99→85 % in 45.7 min  → 1.75 Wh / 0.76 h ≈ 2.3 W
 *   2026-12-06 14:31→15:19  on                 97→86 % in 47.5 min  ≈ 1.7 W
 *   2026-12-06 00:16→00:52  on, charging       85→100 % in 35.6 min (slows above ~85 %: 0.55 → 0.34 %/min)
 * Every day the app refits it to its own log ([BatteryFit], BatteryLog.kt).
 *
 * The firmware's percentage is not linear in energy (v2.37, from the shared log 2026-12-06):
 *  - after the charger comes off it stays at 100 % for a long while (17:02→~19:58 and 22:01→23:03), then
 *    falls (100→96 in one step) → [PowerModel.topWh], the energy used while it still says 100;
 *  - the speed per % differs a lot by range (the reading follows the voltage: overnight 2026-12-06/07 at one
 *    setting it fell ~5 %/h around 80 %, ~19 %/h around 35 % and ~27 %/h below 28 %) → [PowerModel.bands],
 *    one factor per 10 % (v2.39; 20 % before);
 *  - charging slows near the top → [PowerModel.chargeBands] (v2.60; before: one linear slow-down from 85 %
 *    times the drain curve, which made 50–90 % look 1.5× slower than it is). The log (2026-12-07…09) shows
 *    charging steady at ~1.1 min/% up to ~60 %, then 1.2–1.5× slower to 90 % and ~2.5× in the last 10 %.
 */

/**
 * Watts per part. nozzle/led are at 100 % level/brightness; chargeIn = what the charger puts in.
 * Start values (v2.61): what the shared log of 2026-12-06…09 (46 h) gave, read by hand and tuned on real time
 * (see [BatteryFit.refine]); the daily learning starts from them and drifts back to them where the log is thin.
 */
data class PowerModel(
    /** The unit on, without Wi‑Fi (v2.39: Wi‑Fi apart, [wifi]; before, base held it). */
    val base: Double = 0.25,
    val nozzle: Double = 1.12,
    val led: Double = 0.32,
    val uv: Double = 0.5,
    /** Power off (without Wi‑Fi). */
    val standby: Double = 0.18,
    val chargeIn: Double = 4.6,
    /** Charging slow-down at 100 % (1 = none), linear from [BatteryModel.TAPER_FROM]. */
    val taper: Double = BatteryModel.TAPER_MAX,
    /** Drain speed factor per [BatteryModel.BAND_PCT] % range (0–9, 10–19, …, 90–100); 1 = as the watts say. */
    val bands: List<Double> = BatteryModel.DRAIN_BANDS,
    /** Wh used after a full charge before the reading leaves 100 % (learned; 0 = not counted). */
    val topWh: Double = 0.0,
    /** When it was fitted (0 = the built-in starting values) and from how many hours of log. */
    val learnedAt: Long = 0,
    val hours: Double = 0.0,
    /** Extra while the humidifier is on Wi‑Fi (on or off; it stays on Wi‑Fi when switched off). v2.39. */
    val wifi: Double = 0.02,
    /** Charging slow-down per [BatteryModel.BAND_PCT] % range (1 = full speed). v2.60. */
    val chargeBands: List<Double> = BatteryModel.CHARGE_BANDS,
    /** Minutes sitting at 99% after a long charge / a top-up. Independent of the rate up to 99%. */
    val finishMin: Double = BatteryModel.FINISH_MIN,
    val topUpMin: Double = BatteryModel.TOP_UP_MIN,
    /** Log change in standby gauge speed per percentage point around 95%. */
    val standbySlope: Double = 0.0,
) {
    fun encode(): String = JSONObject().put("base", base).put("nozzle", nozzle).put("led", led).put("uv", uv)
        .put("standby", standby).put("chargeIn", chargeIn).put("taper", taper).put("bands", org.json.JSONArray(bands))
        .put("topWh", topWh).put("at", learnedAt).put("hours", hours).put("wifi", wifi)
        .put("cbands", org.json.JSONArray(chargeBands))
        .put("finishMin", finishMin).put("topUpMin", topUpMin).put("standbySlope", standbySlope).toString()

    fun finishMinutes(startPct: Int) = if (startPct >= BatteryModel.TOP_UP_PCT) topUpMin else finishMin

    /** Drain factor at [pct] %. */
    fun band(pct: Double): Double = bands.getOrElse(BatteryModel.bandOf(pct)) { 1.0 }

    /** Charging slow-down at [pct] %. */
    fun chargeBand(pct: Double): Double = chargeBands.getOrElse(BatteryModel.bandOf(pct)) { 1.0 }

    companion object {
        /** Older models (before v2.37) have no taper/bands/topWh: those start at the defaults.
         *  v2.37/v2.38 had 5 bands of 20 %: each counts for its two 10 % bands. */
        fun decode(s: String?): PowerModel = runCatching {
            val o = JSONObject(s!!)
            val b = o.optJSONArray("bands")?.let { a -> List(a.length()) { a.getDouble(it) } }?.let { l -> if (l.size * 2 == BatteryModel.BANDS) l.flatMap { listOf(it, it) } else l }?.takeIf { it.size == BatteryModel.BANDS }
            PowerModel(o.getDouble("base"), o.getDouble("nozzle"), o.getDouble("led"), o.getDouble("uv"),
                o.getDouble("standby"), o.getDouble("chargeIn"), o.optDouble("taper", BatteryModel.TAPER_MAX),
                b ?: List(BatteryModel.BANDS) { 1.0 }, o.optDouble("topWh", 0.0), o.optLong("at"), o.optDouble("hours", 0.0),
                // Before v2.39 Wi‑Fi was part of base/standby: none on top, so the numbers stay the same.
                o.optDouble("wifi", 0.0),
                // Before v2.60 there was no charge curve: the start values (the old one also used the drain curve).
                o.optJSONArray("cbands")?.let { a -> List(a.length()) { a.getDouble(it) } }?.takeIf { it.size == BatteryModel.BANDS }
                    ?: BatteryModel.CHARGE_BANDS,
                o.optDouble("finishMin", BatteryModel.FINISH_MIN), o.optDouble("topUpMin", BatteryModel.TOP_UP_MIN),
                o.optDouble("standbySlope", 0.0))
        }.getOrDefault(PowerModel())
    }
}

object BatteryModel {
    const val WH_PER_PCT = 0.125
    /** Charging slows (constant-voltage phase) from here to 100 %. */
    const val TAPER_FROM = 85
    const val TAPER_MAX = 1.65
    const val BANDS = 10
    const val BAND_PCT = 10
    // 2026-12-06…24: median 99→100 waits for six long charges and twelve top-ups.
    const val TOP_UP_PCT = 80
    const val FINISH_MIN = 38.5
    const val TOP_UP_MIN = 16.9
    /** Start values of [PowerModel.bands] (updated through 2026-12-10), from this unit's log: one nozzle, light off, 100→9 % in 8.7 h
     *  on two nights; 40→30 in ~30 min and 70→60 in ~64 min at 1.37 W; slowest at 70–89 % (~11 min per %), fastest below 30 % (2–3 min per %). */
    val DRAIN_BANDS = listOf(1.93, 2.48, 2.29, 1.80, 1.14, 0.86, 0.85, 0.52, 0.45, 1.19)
    /** Start values of [PowerModel.chargeBands], relative to the net power below 60% (through 2026-12-24). */
    val CHARGE_BANDS = listOf(1.0, 1.0, 1.0, 1.0, 1.0, 1.0, 1.15, 1.30, 1.65, 2.60)

    /** How many of the % from [lo] (excl.) up to [hi] (incl.) lie in each band: 90→80 uses 90..81. */
    fun pctCounts(lo: Int, hi: Int): DoubleArray {
        val n = DoubleArray(BANDS)
        for (x in lo + 1..hi) n[bandOf(x - 0.5)] += 1.0
        return n
    }

    /** Average speed factor over a fall from [hi] to [lo] % (time-weighted); the range of [hi] if equal. */
    fun rangeFactor(m: PowerModel, lo: Int, hi: Int): Double {
        if (hi <= lo) return m.band(hi - 0.5)
        var t = 0.0
        for (x in lo + 1..hi) t += 1.0 / m.band(x - 0.5)
        return (hi - lo) / t
    }

    /** Band index of a percentage (100 counts with 90–99). */
    fun bandOf(pct: Double) = (pct / BAND_PCT).toInt().coerceIn(0, BANDS - 1)

    private fun num(p: Map<String, Any?>, k: String, def: Double) = (p[k] as? Number)?.toDouble() ?: def
    private fun bool(p: Map<String, Any?>, k: String) = p[k] as? Boolean ?: false

    /** Nozzles at work, 0..2 (a nozzle at 100 % = 1). Alternate = one at a time. */
    fun mistLoad(p: Map<String, Any?>): Double {
        // (not "Water Low": it stays true after a refill while the humidifier mists again)
        if (!bool(p, "Power")) return 0.0
        val l = num(p, "Mist Level Left", 100.0).coerceIn(0.0, 100.0) / 100
        val r = num(p, "Mist Level Right", 100.0).coerceIn(0.0, 100.0) / 100
        return when (p["Mist Channel"] as? String) {
            "Left" -> l
            "Right" -> r
            "Alternate" -> (l + r) / 2
            else -> l + r
        }
    }

    /** LED load 0..1: brightness × how much of the time the LEDs are lit for the mode. */
    fun ledLoad(p: Map<String, Any?>): Double {
        if (!bool(p, "Power")) return 0.0
        val bright = num(p, "Brightness", 50.0).coerceIn(0.0, 100.0) / 100
        return bright * when (p["Light Mode"] as? String) {
            "Off" -> 0.0
            "Pulse" -> 0.7
            "Rainbow" -> 0.8
            else -> 1.0
        }
    }

    fun uvLoad(p: Map<String, Any?>) = if (bool(p, "Power") && bool(p, "UV Sterilize")) 1.0 else 0.0

    /** On Wi‑Fi: 1, off it: 0, not known (older log lines, or not checked lately): half. */
    fun wifiLoad(p: Map<String, Any?>) = when (p[WIFI]) { true -> 1.0; false -> 0.0; else -> 0.5 }

    const val WIFI = "WiFi"

    /** UV sterilising runs this long, then turns itself off. */
    const val UV_RUN_MIN = 5

    /** Watts the humidifier draws with these settings. */
    fun watts(p: Map<String, Any?>, m: PowerModel = PowerModel()): Double =
        m.wifi * wifiLoad(p) + if (!bool(p, "Power")) m.standby
        else m.base + m.nozzle * mistLoad(p) + m.led * ledLoad(p) + m.uv * uvLoad(p)

    /** % per hour going down (no charger), on average over the range; [pct] adds that range's factor. */
    fun drainPctPerHour(p: Map<String, Any?>, m: PowerModel = PowerModel(), pct: Double? = null): Double {
        val factor = when {
            pct == null -> 1.0
            bool(p, "Power") -> m.band(pct)
            pct >= 90 -> kotlin.math.exp(m.standbySlope * (pct - 95))
            else -> 1.0
        }
        return watts(p, m) / WH_PER_PCT * factor
    }

    /** Slow-down of charging at [pct] % (1 = full speed). */
    fun taper(pct: Double, max: Double = TAPER_MAX) = if (pct < TAPER_FROM) 1.0 else 1.0 + (pct - TAPER_FROM) / (100 - TAPER_FROM) * (max - 1.0)

    /** Average [taper] between two percentages. */
    fun taperAvg(from: Double, to: Double, max: Double = TAPER_MAX): Double {
        if (to <= from) return taper(from, max)
        var sum = 0.0; var x = from; var n = 0
        while (x < to) { sum += taper(x, max); x += 0.5; n++ }
        return sum / n
    }

    // The taper applies to net input after the humidifier has taken its share.
    fun netChargeWatts(m: PowerModel, load: Double) = (m.chargeIn - load).coerceAtLeast(0.5)

    /** % per hour going up on the charger at [pct] %: what's left of the charger's input after the unit's own draw,
     *  slowed by that range's [PowerModel.chargeBands]. Never below a trickle. */
    fun chargePctPerHour(p: Map<String, Any?>, pct: Double, m: PowerModel = PowerModel()) =
        netChargeWatts(m, watts(p, m)) / m.chargeBand(pct) / WH_PER_PCT
}

/** Result for the screen. [minutes] null = nothing sensible to show. */
data class BatteryEta(val charging: Boolean, val minutes: Int?, val watts: Double, val full: Boolean = false)

object BatteryEstimate {
    /** [topLeftWh]: at 100 % off the charger, energy still to go before the reading starts to fall. */
    fun of(p: Map<String, Any?>, m: PowerModel = PowerModel(), topLeftWh: Double = 0.0, charge: ChargeProgress? = null): BatteryEta? {
        val pct = (p["Battery"] as? Number)?.toDouble() ?: return null
        if (pct !in 0.0..100.0) return null
        val charging = p["Charging"] as? Boolean ?: false
        val w = BatteryModel.watts(p, m)
        // UV sterilising stops by itself after UV_RUN_MIN (v2.51): count its draw for those minutes only
        // (the whole run, as we don't know when it started), then go on as if it were off.
        val q = if (BatteryModel.uvLoad(p) > 0) p + ("UV Sterilize" to false) else p
        val qw = BatteryModel.watts(q, m)
        if (charging) {
            if (pct >= 100) return BatteryEta(true, 0, w, full = true)
            // Firmware finishes at 99% for many minutes before reporting 100% and clearing Charging.
            val finish = m.finishMinutes(charge?.startPct ?: pct.toInt())
            val left = (finish - (charge?.elapsedAt99 ?: 0)).coerceAtLeast(1.0)
            var x = pct
            var wh = 0.0
            while (x < 99) {
                val step = kotlin.math.floor(x) + 1 - x
                wh += BatteryModel.WH_PER_PCT * step * m.chargeBand(x + step / 2)
                x += step
            }
            val net = BatteryModel.netChargeWatts(m, qw)
            val withUv = BatteryModel.netChargeWatts(m, w)
            // Scale only the energy needed before 99%. UV still runs for at most five minutes.
            val adjustedWh = wh * (charge?.pace?.scale(net) ?: 1.0)
            val uvHours = minOf(BatteryModel.UV_RUN_MIN / 60.0, adjustedWh / withUv)
            val h = uvHours + (adjustedWh - uvHours * withUv) / net
            return BatteryEta(true, (h * 60 + left).roundToInt(), w)
        }
        if (p["Power"] != true) return BatteryEta(false, null, w)
        // Integrate the actual bands first. UV can end mid-band or outlast the battery.
        var wh = if (pct >= 100) topLeftWh.coerceAtLeast(0.0) else 0.0
        var x = pct
        while (x > 0) {
            val step = x - (kotlin.math.ceil(x) - 1)
            wh += BatteryModel.WH_PER_PCT * step / m.band(x - step / 2)
            x -= step
        }
        val uvHours = minOf(BatteryModel.UV_RUN_MIN / 60.0, wh / w)
        val h = uvHours + (wh - uvHours * w) / qw
        return BatteryEta(false, (h * 60).roundToInt(), w)
    }

    /** "3시간 20분" / "45분" / "1분 미만", rounded to 5 min above an hour. */
    fun text(minutes: Int): String = when {
        minutes < 1 -> "1분 미만"
        minutes < 60 -> "${minutes}분"
        minutes >= 48 * 60 -> "${minutes / (24 * 60)}일 이상"
        else -> {
            val m = ((minutes + 2) / 5) * 5
            if (m % 60 == 0) "${m / 60}시간" else "${m / 60}시간 ${m % 60}분"
        }
    }

    /**
     * When it ends, as a clock time: "16:05", "내일 07:10", "12월 9일 07:10" (null past 2 days, like [text]).
     * Rounded the same way as [text] (to 5 min above an hour) so the two agree.
     */
    fun endsAt(minutes: Int, now: Long = System.currentTimeMillis(), zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): String? {
        if (minutes >= 48 * 60) return null
        val m = if (minutes < 60) minutes else ((minutes + 2) / 5) * 5
        val start = java.time.Instant.ofEpochMilli(now).atZone(zone)
        val end = start.plusMinutes(m.toLong())
        val days = java.time.temporal.ChronoUnit.DAYS.between(start.toLocalDate(), end.toLocalDate())
        val hm = "%02d:%02d".format(end.hour, end.minute)
        return when (days) {
            0L -> hm
            1L -> "내일 $hm"
            else -> "${end.monthValue}월 ${end.dayOfMonth}일 $hm"
        }
    }

    /** Hours as "11시간" / "45분" for the report. */
    fun hoursText(h: Double): String = text((h * 60).roundToInt())
}

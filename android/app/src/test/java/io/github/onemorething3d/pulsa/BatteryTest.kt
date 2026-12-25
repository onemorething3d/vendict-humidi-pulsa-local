package io.github.onemorething3d.pulsa

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BatteryTest {
    /** Settings on 2026-12-05 evening (HA: mist 99/100, Rainbow). */
    private val evening = mapOf<String, Any?>(
        "Power" to true, "Charging" to false, "Mist Channel" to "Both", "Mist Level Left" to 99, "Mist Level Right" to 100,
        "Light Mode" to "Rainbow", "Brightness" to 60, "UV Sterilize" to false, "Water Low" to false,
    )

    @Test fun aWaterLowFlagLeftAfterARefillDoesNotStopTheEstimate() {
        // 2026-12-07: refilled, turned on with the button, misting — the humidifier still says Water Low.
        assertEquals(BatteryModel.mistLoad(evening), BatteryModel.mistLoad(evening + ("Water Low" to true)), 1e-9)
        assertEquals(0.0, BatteryModel.mistLoad(evening + ("Power" to false) + ("Water Low" to true)), 1e-9)
    }

    @Test fun deviceStateLineDropsTheVoltage() {
        val p = evening + ("Water Low" to true) + ("Power" to false) + ("Status" to "P0 #1[1110] 99,100%/Both L:Rainbow/60% S:H0S0 UV0 B3987mV")
        assertEquals("가습기 상태: 전원 꺼짐 · 물 부족 · P0 #1[1110] 99,100%/Both L:Rainbow/60% S:H0S0 UV0", DeviceState.line(p))
        assertEquals(DeviceState.line(p), DeviceState.line(p + ("Status" to "P0 #1[1110] 99,100%/Both L:Rainbow/60% S:H0S0 UV0 B3950mV")))
        assertNull(DeviceState.line(mapOf("Battery" to 50)))
    }

    @Test fun matchesRealDischarge() {
        // HA history: 99 → 85 % in 45.7 min. Model time for those 14 %:
        val atStart = BatteryEstimate.of(evening + ("Battery" to 99))!!.minutes!!
        val atEnd = BatteryEstimate.of(evening + ("Battery" to 85))!!.minutes!!
        val model = atStart - atEnd
        assertTrue("model $model min vs real 45.7", model in 38..54)
        // Full battery at these settings: about 5 h.
        assertTrue(atStart in 270..330)
    }

    @Test fun matchesRealCharge() {
        // Shared log 2026-12-08: on the charger with one nozzle at 100 %, light off: 80 → 99 % in 42 min,
        // 20 → 60 % in 44 min.
        val alt = evening + ("Mist Channel" to "Alternate") + ("Light Mode" to "Off") + (BatteryModel.WIFI to false) + ("Charging" to true)
        val fast = PowerModel(chargeIn = 7.6)
        val at80 = BatteryEstimate.of(alt + ("Battery" to 80), fast)!!.minutes!!
        val at99 = BatteryEstimate.of(alt + ("Battery" to 99), fast)!!.minutes!!
        assertTrue("model ${at80 - at99} min vs real 42", at80 - at99 in 36..48)
        val at20 = BatteryEstimate.of(alt + ("Battery" to 20), fast)!!.minutes!!
        val at60 = BatteryEstimate.of(alt + ("Battery" to 60), fast)!!
        assertTrue("model ${at20 - at60.minutes!!} min vs real 44", at20 - at60.minutes!! in 38..50)
        assertTrue(at60.charging)
    }

    @Test fun bothNozzlesAndLightDrawPowerBeforeChargeTaper() {
        val m = PowerModel()
        val cfg = evening + mapOf("Charging" to true, "Battery" to 90)
        val net = 4.6 - BatteryModel.watts(cfg, m)
        val hours = 9 * BatteryModel.WH_PER_PCT * 2.60 / net
        val segment = Segment(0, 60 * min, 90, 99, cfg)
        assertEquals(hours, BatteryFit.chargeHours(segment, m), 1e-9)
        assertEquals(hours * 60 + 16.9, BatteryEstimate.of(cfg, m)!!.minutes!!.toDouble(), 0.51)
        assertTrue(BatteryModel.chargePctPerHour(cfg, 95.0, m.copy(chargeIn = 1.0)) > 0)
    }

    @Test fun recentChargerOutweighsOlderSessionsWhileDrainHistoryRemains() {
        val day = 1440 * min
        val cfg = evening + ("Charging" to true)
        val now = 14 * day
        fun rise(end: Long, watts: Double): Segment {
            val hours = 30 * BatteryModel.WH_PER_PCT / (watts - BatteryModel.watts(cfg))
            return Segment(end - (hours * 3_600_000).toLong(), end, 20, 50, cfg, exact = true)
        }
        val older = (1..11).map { rise(it * day, 7.0) }
        val drain = Segment(day, day + 60 * min, 80, 70, evening, exact = true)
        val data = older + drain + rise(now, 4.6)
        val fit = BatteryFit.fit(data, now)
        assertEquals(4.6, fit.chargeIn, 0.1)
        assertEquals(4.6, BatteryFit.refine(data, fit, now).chargeIn, 0.1)
        assertEquals(1.0, fit.hours - BatteryFit.fit(data - drain, now).hours, 1e-6)
        assertTrue(BatteryFit.fit(older + rise(now, 7.0), now).chargeIn > 5.0)
    }

    @Test fun lessMistLastsLonger() {
        val both = BatteryEstimate.of(evening + ("Battery" to 80))!!.minutes!!
        val alt = BatteryEstimate.of(evening + ("Battery" to 80) + ("Mist Channel" to "Alternate"))!!.minutes!!
        val low = BatteryEstimate.of(evening + ("Battery" to 80) + ("Mist Level Left" to 30) + ("Mist Level Right" to 30))!!.minutes!!
        assertTrue(alt > both * 1.5); assertTrue(low > both * 2)
    }

    @Test fun offAndFull() {
        assertNull(BatteryEstimate.of(evening + ("Battery" to 80) + ("Power" to false))!!.minutes)
        assertTrue(BatteryEstimate.of(evening + ("Battery" to 100) + ("Charging" to true))!!.full)
        assertNull(BatteryEstimate.of(mapOf("Power" to true)))
    }

    @Test fun endsAtClock() {
        val z = java.time.ZoneId.of("Asia/Seoul")
        val at15 = java.time.ZonedDateTime.of(2026, 12, 7, 15, 0, 0, 0, z).toInstant().toEpochMilli()
        assertEquals("16:00", BatteryEstimate.endsAt(60, at15, z))
        assertEquals("15:31", BatteryEstimate.endsAt(31, at15, z))
        assertEquals("22:05", BatteryEstimate.endsAt(424, at15, z))      // 7 h 4 min → shown as 7시간 5분
        assertEquals("내일 03:00", BatteryEstimate.endsAt(12 * 60, at15, z))
        assertEquals("12월 9일 09:00", BatteryEstimate.endsAt(42 * 60, at15, z))
        assertNull(BatteryEstimate.endsAt(3000, at15, z))
    }

    @Test fun text() {
        assertEquals("1분 미만", BatteryEstimate.text(0))
        assertEquals("45분", BatteryEstimate.text(45))
        assertEquals("3시간 20분", BatteryEstimate.text(199))
        assertEquals("2시간", BatteryEstimate.text(119))
        assertEquals("2일 이상", BatteryEstimate.text(3000))
    }

    /**
     * A humidifier whose real watts differ from the starting model, used for a few days in several settings
     * (reads every 3 s while "open", every 15 min otherwise, readings rounded to whole % like the device).
     * The daily fit must find those watts again.
     */
    @Test fun dailyFitFindsRealWatts() {
        val truth = PowerModel(base = 0.35, nozzle = 1.3, led = 0.5, uv = 0.5, standby = 0.2, chargeIn = 5.0)
        val settings = listOf(
            evening + ("Mist Channel" to "Both") + ("Mist Level Left" to 100) + ("Mist Level Right" to 100) + ("Light Mode" to "Off"),
            evening + ("Mist Channel" to "Alternate") + ("Mist Level Left" to 70) + ("Mist Level Right" to 70) + ("Light Mode" to "Solid") + ("Brightness" to 100),
            evening + ("Mist Channel" to "Left") + ("Mist Level Left" to 40) + ("Light Mode" to "Off"),
            evening + ("Mist Channel" to "Both") + ("Mist Level Left" to 50) + ("Mist Level Right" to 50) + ("Light Mode" to "Solid") + ("Brightness" to 100),
        )
        val snaps = ArrayList<Snap>()
        var t = 1_800_000_000_000L
        var exact = 100.0
        for (day in 0 until 4) for ((i, cfg) in settings.withIndex()) {
            val step = if ((day + i) % 2 == 0) 3_000L else 15 * 60_000L
            var left = 2 * 3600_000L
            while (left > 0 && exact > 8) {
                snaps += Snap.of(t, cfg + ("Battery" to exact.toInt()))
                exact -= BatteryModel.drainPctPerHour(cfg, truth) * step / 3_600_000.0
                t += step; left -= step
            }
            if (exact < 30) { // recharge (power on), then a gap
                val c = cfg + ("Charging" to true)
                while (exact < 99) {
                    snaps += Snap.of(t, c + ("Battery" to exact.toInt()))
                    exact += BatteryModel.chargePctPerHour(c, exact, truth) * 60_000 / 3_600_000.0
                    t += 60_000
                }
                t += 3 * 3600_000L
            }
        }
        val m = BatteryFit.fit(Segments.cut(snaps), t)
        assertEquals(truth.nozzle, m.nozzle, 0.15)
        assertEquals(truth.led, m.led, 0.12)
        assertEquals(truth.base, m.base, 0.12)
        assertEquals(truth.chargeIn, m.chargeIn, 0.8)
        assertTrue(m.hours > 20)
        // And the time left now follows the real unit, not the starting model.
        val p = settings[0] + ("Battery" to 80)
        val real = 80 / BatteryModel.drainPctPerHour(p, truth) * 60
        assertEquals(real, BatteryEstimate.of(p, m)!!.minutes!!.toDouble(), real * 0.1)
    }

    @Test fun noLogKeepsStartingValues() {
        val m = BatteryFit.fit(emptyList(), 0L)
        assertEquals(PowerModel().nozzle, m.nozzle, 1e-9); assertEquals(PowerModel().chargeIn, m.chargeIn, 1e-9)
    }

    @Test fun segmentsSplitOnSettingGapAndSettle() {
        val a = evening; val b = evening + ("Mist Channel" to "Alternate")
        val min = 60_000L
        val snaps = listOf(
            Snap.of(0, a + ("Battery" to 90)), Snap.of(10 * min, a + ("Battery" to 87)),          // A 10 min
            Snap.of(11 * min, b + ("Battery" to 87)), Snap.of(30 * min, b + ("Battery" to 84)),   // B 19 min
            Snap.of(130 * min, b + ("Battery" to 80)), Snap.of(140 * min, b + ("Battery" to 79)), // gap 100 min -> new, 10 min
            Snap.of(141 * min, b + ("Battery" to 76) + ("Charging" to true)),                     // charger: settle
            Snap.of(142 * min, b + ("Battery" to 77) + ("Charging" to true)),                     // still settling (90 s)
            Snap.of(143 * min, b + ("Battery" to 77) + ("Charging" to true)),
            Snap.of(153 * min, b + ("Battery" to 83) + ("Charging" to true)),                     // 10 min from 143
        )
        val segs = Segments.cut(snaps)
        assertEquals(listOf(90 to 87, 87 to 84, 80 to 79, 77 to 83), segs.map { it.p0 to it.p1 })
        assertTrue(segs.last().charging)
    }

    @Test fun bootZeroReadingIsIgnored() {
        val min = 60_000L
        val snaps = listOf(
            Snap.of(0, evening + ("Battery" to 85)), Snap.of(10 * min, evening + ("Battery" to 0)), // power-up glitch
            Snap.of(11 * min, evening + ("Battery" to 83)), Snap.of(20 * min, evening + ("Battery" to 81)),
        )
        // Two changes (85→83 at 5.5 min, 83→81 at 15.5 min): exact 2 % in 10 min; the 0 is skipped.
        val seg = Segments.cut(snaps).single()
        assertEquals(83 to 81, seg.p0 to seg.p1); assertTrue(seg.exact); assertEquals(85 to 81, seg.raw0 to seg.raw1)
    }

    @Test fun reportGroupsBySetting() {
        val min = 60_000L
        val alt = evening + ("Mist Channel" to "Alternate") + ("Mist Level Left" to 70) + ("Mist Level Right" to 70) + ("Light Mode" to "Solid") + ("Brightness" to 60)
        val snaps = (0..12).map { Snap.of(it * 5 * min, alt + ("Battery" to 90 - it)) } // 12 %/h for 1 h
        val r = BatteryReports.build(snaps, PowerModel())
        assertEquals("교대 70% · 단색 60%", r.cfgs.single().label)
        assertEquals(12.0, r.cfgs.single().pctPerHour, 0.01)
        assertEquals(1, r.days.size)
        assertEquals(12, r.days.single().usedPct)
    }

    @Test fun powerModelRoundTrip() {
        val m = PowerModel(0.3, 1.1, 0.4, 0.6, 0.2, 5.5, taper = 2.1, bands = List(10) { 1.5 - it * 0.1 }, topWh = 1.4, learnedAt = 123L, hours = 4.5)
        assertEquals(m, PowerModel.decode(m.encode()))
        // v2.37/v2.38 kept 5 ranges of 20 %: each stands for its two 10 % ranges.
        val five = m.copy(bands = listOf(1.2, 1.1, 1.0, 0.9, 0.8))
        assertEquals(listOf(1.2, 1.2, 1.1, 1.1, 1.0, 1.0, 0.9, 0.9, 0.8, 0.8), PowerModel.decode(five.encode()).bands)
        assertEquals(PowerModel(), PowerModel.decode("junk"))
        // A model saved before v2.37 (no taper/bands/topWh) still reads, with those at their defaults.
        val old = PowerModel.decode("""{"base":0.3,"nozzle":1.1,"led":0.4,"uv":0.6,"standby":0.2,"chargeIn":5.5,"at":123,"hours":4.5}""")
        // (its watts were fitted without a curve, so it reads with a flat one)
        assertEquals(PowerModel(0.3, 1.1, 0.4, 0.6, 0.2, 5.5, bands = List(10) { 1.0 }, learnedAt = 123L, hours = 4.5, wifi = 0.0), old)
    }

    // ------------------------------------------------------------------ v2.37: what the real log showed --

    private val min = 60_000L
    private fun drain(cfg: Map<String, Any?>, truth: PowerModel, from: Double, t0: Long, stepMs: Long, untilPct: Double): Pair<List<Snap>, Pair<Long, Double>> {
        val out = ArrayList<Snap>(); var t = t0; var x = from
        while (x > untilPct) {
            out += Snap.of(t, cfg + ("Battery" to kotlin.math.ceil(x - 1e-9).toInt()))
            x -= BatteryModel.drainPctPerHour(cfg, truth, x) * stepMs / 3_600_000.0
            t += stepMs
        }
        return out to (t to x)
    }

    @Test fun plateauAt100IsNotLearnedAsNoUse() {
        // Off the charger at 100, the reading stays 100 for 2 h, then falls at the real speed.
        val truth = PowerModel(nozzle = 1.2)
        val cfg = evening
        val snaps = ArrayList<Snap>()
        snaps += Snap.of(0, cfg + ("Battery" to 100) + ("Charging" to true))
        for (i in 1..24) snaps += Snap.of(i * 5 * min, cfg + ("Battery" to 100))
        snaps += drain(cfg, truth, 99.99, 125 * min, 60_000L, 60.0).first
        val segs = Segments.cut(snaps)
        assertTrue(segs.none { !it.charging && it.p0 == 100 })
        val m = BatteryFit.fit(segs, snaps.last().t)
        val real = BatteryModel.watts(cfg, truth); val got = BatteryModel.watts(cfg, m)
        assertEquals(real, got, real * 0.08)
        // The plateau itself: about 2 h at the real draw (counted with the learned watts).
        val tops = BatteryFit.plateaus(snaps, m)
        assertEquals(1, tops.size)
        assertEquals(2.0 * got, tops.single().second, 0.35)
    }

    @Test fun readingBounceStartsANewStretch() {
        val a = evening
        val snaps = listOf(
            Snap.of(0, a + ("Battery" to 80)), Snap.of(5 * min, a + ("Battery" to 79)), Snap.of(10 * min, a + ("Battery" to 78)),
            Snap.of(11 * min, a + ("Battery" to 80)), // voltage bounced back
            Snap.of(16 * min, a + ("Battery" to 79)), Snap.of(21 * min, a + ("Battery" to 78)), Snap.of(26 * min, a + ("Battery" to 77)),
        )
        val segs = Segments.cut(snaps)
        assertTrue(segs.all { it.p1 <= it.p0 })
        assertTrue(segs.none { it.p0 == 78 && it.p1 == 80 })
    }

    @Test fun exactEndsFromReadingChanges() {
        // Reads every 3 s; 1 % every 4 min. The stretch runs from the first change to the last: 5 % in 20 min.
        val cfg = evening
        val snaps = (0..400).map { i -> val t = i * 3_000L; Snap.of(t, cfg + ("Battery" to 90 - ((t + 60_000) / (4 * min)).toInt())) }
        val seg = Segments.cut(snaps).single()
        assertTrue(seg.exact)
        assertEquals(15.0, (seg.p0 - seg.p1) / seg.hours, 0.2)
    }

    @Test fun outlierStretchIsTurnedDown() {
        // Many clean stretches plus one where the reading stuck for 90 min (no change at all).
        val truth = PowerModel(base = 0.3, nozzle = 1.1, led = 0.35)
        val cfgs = listOf(
            evening + ("Light Mode" to "Off"),
            evening + ("Mist Channel" to "Alternate") + ("Light Mode" to "Solid") + ("Brightness" to 100),
            evening + ("Mist Channel" to "Left") + ("Mist Level Left" to 50) + ("Light Mode" to "Off"),
        )
        val snaps = ArrayList<Snap>(); var t = 0L
        for (rep in 0 until 3) for (c in cfgs) {
            val (s, end) = drain(c, truth, 90.0, t, 30_000L, 70.0); snaps += s; t = end.first + 30 * min
        }
        for (i in 0..90) snaps += Snap.of(t + i * min, cfgs[0] + ("Battery" to 50)) // stuck
        val m = BatteryFit.fit(Segments.cut(snaps), t + 91 * min)
        for (c in cfgs) {
            val real = BatteryModel.watts(c, truth)
            assertEquals("$c", real, BatteryModel.watts(c, m), real * 0.12)
        }
    }

    @Test fun rangeFactorsAreLearned() {
        // The low range drains 40 % faster than the top; the fit should see it, and time left follows.
        val truth = PowerModel(bands = List(10) { if (it < 2) 1.4 else 1.0 })
        val cfgs = listOf(evening, evening + ("Mist Channel" to "Alternate"))
        val snaps = ArrayList<Snap>(); var t = 0L
        for (rep in 0 until 3) for (c in cfgs) {
            val (s, end) = drain(c, truth, 99.0, t, 60_000L, 3.0); snaps += s; t = end.first + 3 * 3600_000L
        }
        val m = BatteryFit.fit(Segments.cut(snaps), t)
        assertTrue("bands ${m.bands}", m.bands[0] > m.bands[5] * 1.25)
        val p = evening + ("Battery" to 60)
        var real = 0.0; var x = 60.0
        while (x > 0) { real += 1.0 / BatteryModel.drainPctPerHour(p, truth, x - 0.5); x -= 1 }
        assertEquals(real * 60, BatteryEstimate.of(p, m)!!.minutes!!.toDouble(), real * 60 * 0.06)
    }

    @Test fun chargingSlowDownIsLearned() {
        val truth = PowerModel(chargeIn = 6.0, chargeBands = listOf(1.0, 1.0, 1.0, 1.0, 1.0, 1.0, 1.2, 1.5, 1.8, 2.6))
        val c = evening + ("Charging" to true) + ("Power" to false)
        val snaps = ArrayList<Snap>(); var t = 0L
        for (rep in 0 until 3) {
            var x = 40.0
            while (x < 99.5) {
                snaps += Snap.of(t, c + ("Battery" to x.toInt()))
                x += BatteryModel.chargePctPerHour(c, x, truth) * 30_000 / 3_600_000.0; t += 30_000
            }
            t += 4 * 3600_000L
        }
        val segs = Segments.cut(snaps)
        val m = BatteryFit.refine(segs, BatteryFit.fit(segs, t), t)
        assertEquals(2.6, m.chargeBands[9], 0.45)
        assertEquals(1.5, m.chargeBands[7], 0.25)
        assertEquals(6.0, m.chargeIn, 0.5)
    }

    /** The shared log of 2026-12-06 (two full charges, both followed by a long stay at 100 %). */
    @Test fun realLogOf20261206() {
        val snaps = javaClass.classLoader!!.getResourceAsStream("battery-log-2026-12-06.jsonl")!!.bufferedReader().readLines().mapNotNull(Snap::parse)
        val now = snaps.maxOf { it.t }
        val m = BatteryFit.fitLog(snaps, now)
        // 20:03 → 20:50 on battery, both nozzles 100 %, solid 40 %: 96 → 82 % ≈ 18 %/h. The model must say about that.
        val cfg = snaps.first { it.p["Mist Channel"] == "Both" && it.p["Brightness"] == 40 && it.p["Charging"] == false && it.p["Power"] == true }.cfg
        val rate = BatteryModel.drainPctPerHour(cfg, m, 89.0)
        assertTrue("rate $rate", rate in 15.0..22.0)
        // Both stays at 100 are still seen in the log, but no longer learned (v2.61).
        assertEquals(2, BatteryFit.plateaus(snaps, m).size)
        assertEquals(0.0, m.topWh, 0.0)
    }

    /** The shared log through 2026-12-07 12:17 (adds a night and a morning of charging with the unit off). */
    private fun log1207() = javaClass.classLoader!!.getResourceAsStream("battery-log-2026-12-07.jsonl")!!.bufferedReader().readLines().mapNotNull(Snap::parse)

    @Test fun learningBeatsStartValuesOnRealLog() {
        val snaps = log1207()
        val now = snaps.maxOf { it.t }
        val segs = Segments.cut(snaps)
        val m = BatteryFit.fitLog(snaps, now)
        val start = BatteryFit.score(segs, PowerModel())
        val learned = BatteryFit.score(segs, m)
        println("score start ${start} · learned ${learned} · ${m.summary()}")
        assertTrue(start.drainErr != null && learned.drainErr != null)
        assertTrue("learned ${learned.drainErr} vs start ${start.drainErr}", learned.drainErr!! < start.drainErr!!)
        assertTrue("learned ${learned.drainErr}", learned.drainErr!! < 25)
        val ev = BatteryFit.evidence(snaps, now)
        println("evidence $ev")
        assertTrue(ev.onH > 1 && ev.chargeH > 0.3 && ev.plateaus >= 2)
        assertEquals(0.0, ev.uvH, 1e-9) // never used UV
    }

    /** A true forecast: learn on the first part, score on what came after. */
    @Test fun forecastOnLaterLog() {
        val snaps = log1207()
        val cut = snaps.minOf { it.t } + 7 * 3_600_000L
        // From generic start values (the built-in ones were tuned on this very log, v2.61).
        val generic = PowerModel(base = 0.19, nozzle = 1.0, led = 0.3, standby = 0.06, chargeIn = 6.5, bands = List(10) { 1.0 }, chargeBands = List(10) { 1.0 }, wifi = 0.12)
        val m = BatteryFit.fitLog(snaps.filter { it.t < cut }, cut, generic)
        val later = Segments.cut(snaps.filter { it.t >= cut })
        val sStart = BatteryFit.score(later, generic)
        val sLearned = BatteryFit.score(later, m)
        println("forecast: start $sStart · learned $sLearned")
        if (sStart.drainErr != null && sLearned.drainErr != null) assertTrue(sLearned.drainErr!! <= sStart.drainErr!! + 2)
    }

    @Test fun reportComparesModels() {
        val snaps = log1207()
        val now = snaps.maxOf { it.t }
        val r = BatteryReports.full(snaps, PowerModel(), now)
        assertTrue(r.preview != null && r.preview!!.learnedAt == now)
        assertTrue(r.scoreNow != null && r.scoreNew != null && r.evidence != null)
        println("report: days ${r.scoreDays} now ${r.scoreNow} new ${r.scoreNew}")
    }

    @Test fun fitHistoryRoundTripAndUnion() {
        val a = FitRecord(100, 3.0, 12.5, 2.0, 6.0, 0.3, 1.0, 0.3)
        val b = FitRecord(200, 5.0, null, 0.0, null, 0.2, 0.9, 0.25)
        assertEquals(listOf(a, b), FitRecord.decodeList(FitRecord.encodeList(listOf(a, b))))
        assertEquals(listOf(a, b), FitRecord.union(listOf(b), listOf(a, b)))
        assertEquals(listOf(b), FitRecord.union(listOf(a), listOf(b), after = 150))
        val many = (1..40).map { a.copy(at = it.toLong()) }
        assertEquals(FitRecord.KEEP, FitRecord.union(many, emptyList()).size)
        assertEquals(40L, FitRecord.union(many, emptyList()).last().at)
    }

    /** Overnight 2026-12-06 23:03 → 12-07 07:46, one setting (alternate 100 %, light off): 99 → 7 %. */
    @Test fun overnightRunMatchesAfterLearning() {
        val snaps = log1207()
        val now = snaps.maxOf { it.t }
        val m = BatteryFit.fitLog(snaps, now)
        val night = snaps.first { it.pct == 99 && it.p["Mist Channel"] == "Alternate" && it.p["Light Mode"] == "Off" }
        val end = snaps.last { it.pct == 7 && it.charging.not() }
        val realH = (end.t - night.t) / 3_600_000.0
        var h = 0.0; var x = 99.0
        while (x > 7) { h += 1.0 / BatteryModel.drainPctPerHour(night.cfg, m, x - 0.5); x -= 1 }
        println("overnight: real %.2f h, model %.2f h, start values %.2f h".format(realH, h,
            (7 until 99).sumOf { 1.0 / BatteryModel.drainPctPerHour(night.cfg, PowerModel(), it + 0.5) }))
        assertEquals(realH, h, realH * 0.1)
        // From 28 % (07:00) it really took 46 min to 7 %: the low range must be fast.
        var low = 0.0; x = 28.0
        while (x > 7) { low += 1.0 / BatteryModel.drainPctPerHour(night.cfg, m, x - 0.5); x -= 1 }
        assertTrue("28→7: ${low * 60} min", low * 60 in 35.0..75.0)
    }

    @Test fun voltageIsLoggedButIsNotASettingChange() {
        val s = Snap.of(1, evening + ("Battery" to 80) + ("Status" to "P1 #1[1110] 99,100%/Both L:Rainbow/60% S:H0S0 UV0 B3987mV"))
        assertEquals(3987, s.mv)
        assertEquals(s, Snap.parse(s.json()))
        assertEquals(Snap.of(1, evening + ("Battery" to 80)).cfg, s.cfg)
        assertTrue(s.same(Snap.of(2, evening + ("Battery" to 80) + ("Status" to "B3950mV"))))
    }

    /** Wi‑Fi on vs off at the same setting: the fit tells its watts apart from base. */
    @Test fun wifiWattsAreLearned() {
        val truth = PowerModel(base = 0.2, wifi = 0.25)
        val on = evening + (BatteryModel.WIFI to true); val off = evening + (BatteryModel.WIFI to false)
        val snaps = ArrayList<Snap>(); var t = 0L
        for (rep in 0 until 3) for (c in listOf(on, off)) {
            val (s, end) = drain(c, truth, 95.0, t, 60_000L, 60.0); snaps += s; t = end.first + 2 * 3600_000L
        }
        val m = BatteryFit.fit(Segments.cut(snaps), t, PowerModel(wifi = 0.13))
        println("wifi fit: ${m.summary()}")
        assertEquals(0.25, m.wifi, 0.08)
        assertEquals(BatteryModel.watts(on, truth) - BatteryModel.watts(off, truth), BatteryModel.watts(on, m) - BatteryModel.watts(off, m), 0.08)
        // Without any Wi‑Fi in the log it stays at the start value.
        val plain = BatteryFit.fitLog(log1207(), log1207().maxOf { it.t })
        assertEquals(PowerModel().wifi, plain.wifi, 1e-6)
    }

    @Test fun logLineInWords() {
        val s = Snap.of(0, evening + ("Battery" to 99) + (BatteryModel.WIFI to true) + ("Status" to "x B4012mV"), src = "keep")
        val l = BatteryReports.line(s, java.time.ZoneOffset.UTC)
        assertEquals("00:00 · 99% · 양쪽 100% · 레인보우 60% · Wi‑Fi · 4.01V · 상시 기록", l)
        assertTrue(s.same(Snap.of(5, evening + ("Battery" to 99) + (BatteryModel.WIFI to true), src = "bg")))
        assertEquals(s, Snap.parse(s.json()))
    }

    @Test fun uvCountsOnlyItsFiveMinutes() {
        // v2.51: UV turns itself off after 5 min, so it costs ~5 min of its draw, not the whole run.
        val p = evening + ("Mist Channel" to "Alternate") + ("Light Mode" to "Off") + ("Battery" to 60)
        val off = BatteryEstimate.of(p)!!.minutes!!
        val on = BatteryEstimate.of(p + ("UV Sterilize" to true))!!.minutes!!
        val m = PowerModel()
        val pct = m.uv * BatteryModel.UV_RUN_MIN / 60.0 / BatteryModel.WH_PER_PCT * m.band(60.0)
        val expect = pct / BatteryModel.drainPctPerHour(p, m, 59.5) * 60
        assertTrue("UV costs a little: off=$off on=$on", on < off)
        assertEquals(expect, (off - on).toDouble(), 1.5)
        // On the charger it also only adds a little.
        val c = p + ("Charging" to true)
        val d = BatteryEstimate.of(c + ("UV Sterilize" to true))!!.minutes!! - BatteryEstimate.of(c)!!.minutes!!
        assertTrue("charge +$d min", d in 0..3)
    }

    @Test fun onTheChargerShowsTimeIfUnplugged() {
        // v2.53: charging while running → also how long it would last off the charger now.
        val p = evening + ("Battery" to 70)
        val off = BatteryEstimate.of(p)!!.minutes!!
        assertEquals(off, UiState(params = p + ("Charging" to true)).unpluggedEta!!.minutes)
        assertNull(UiState(params = p).unpluggedEta)                                   // not on the charger
        assertNull(UiState(params = p + ("Charging" to true) + ("Power" to false)).unpluggedEta)  // switched off
        // 100 % without "Charging": read as off the charger (v2.61), no guess.
        assertNull(UiState(params = p + ("Battery" to 100)).unpluggedEta)
    }

    @Test fun standbyRelaxationDoesNotChangeActiveWattsOrBands() {
        val cfg = evening + mapOf("Power" to false, "WiFi" to false)
        val prior = PowerModel()
        val off = listOf(
            Segment(0, 30 * min, 98, 96, cfg, exact = true),
            Segment(30 * min, 165 * min, 92, 90, cfg, exact = true),
        )
        val m = BatteryFit.refine(off, prior, off.last().end)
        assertTrue(m.standbySlope > 0)
        assertEquals(prior.bands, m.bands)
        assertEquals(prior.wifi, m.wifi, 0.0)
        assertEquals(BatteryModel.watts(evening, prior), BatteryModel.watts(evening, m), 0.0)
        assertEquals(m, PowerModel.decode(m.encode()))
        assertTrue(BatteryFit.drainHours(off.first(), m) < BatteryFit.drainHours(off.last(), m))
        assertEquals(BatteryFit.drainHours(off.first(), m),
            BatteryFit.drainHours(off.first(), m.copy(bands = List(10) { 2.0 })), 1e-9)
    }

    @Test fun chargePaceUsesOnlyEarlierReadsAndResetsWithLoad() {
        fun sample(at: Int, pct: Int, power: Boolean = true) =
            Snap.of(at * min, evening + mapOf("Battery" to pct, "Power" to power, "Charging" to true))
        val snaps = (80..98).map { sample((it - 80) * 8, it) }
        val pieces = Segments.cut(snaps)
        assertNull(pieces.first().pace)
        val last = pieces.last()
        val run = ChargeRun()
        snaps.filter { it.t <= last.start }.forEach { run.read(it) }
        val progress = run.progress()!!
        assertTrue(progress.pace != null)
        assertEquals(progress.pace, last.pace)
        val m = PowerModel(chargeIn = 7.6)
        assertTrue(BatteryFit.chargeHours(last, m) > BatteryFit.chargeHours(last.copy(pace = null), m))
        val p = sample(80, 90).p
        val eta = BatteryEstimate.of(p, m, charge = progress)!!.minutes!!
        val predicted = BatteryFit.chargeHours(last.copy(p1 = 99), m) * 60 + m.topUpMin
        assertEquals(predicted, eta.toDouble(), 0.51)
        run.read(sample(80, 90, power = false))
        assertNull(run.progress()!!.pace)
        assertEquals(80, run.progress()!!.startPct)
        run.read(sample(100, 94, power = false))
        assertTrue(run.progress()!!.pace != null)
        run.read(sample(200, 96, power = false))
        assertEquals(ChargeProgress(96, 0), run.progress())
    }

    @Test fun chargeFinishCrossesPowerChangesAndCountsDown() {
        // As on 12/10: powered off at 99%, Charging cleared on the first 100% reading.
        fun sample(at: Int, pct: Int, on: Boolean = true) = Snap.of(at * min, evening +
            mapOf("Power" to on, "Charging" to (pct < 100), "Battery" to pct))
        val readings = listOf(sample(0, 29), sample(70, 80), sample(110, 98), sample(112, 99),
            sample(120, 99), sample(128, 99, false), sample(137, 99, false), sample(144, 99, false), sample(146, 100, false))
        val run = ChargeRun()
        readings.take(6).forEach { run.read(it) }
        assertEquals(ChargeProgress(29, 17), run.progress())
        assertEquals(22, UiState(params = readings[5].p, chargeProgress = run.progress()).batteryEta!!.minutes)
        val finish = Segments.cut(readings).single { it.finishFrom != null }
        assertEquals(29, finish.finishFrom)
        assertEquals(34.0, finish.hours * 60, 1e-6)
        assertEquals(0.0, BatteryFit.score(listOf(finish), PowerModel(finishMin = 34.0)).chargeErr!!, 1e-6)
        assertTrue(Segments.cut(readings.dropLast(1)).none { it.finishFrom != null })
        assertTrue(Segments.cut(readings.dropLast(2) + sample(185, 100)).none { it.finishFrom != null })
        assertTrue(Segments.cut(readings.drop(3)).none { it.finishFrom != null })
    }

    @Test fun shortTopUpsLearnSeparatelyAndRoundTrip() {
        val snaps = (0..2).flatMap { i ->
            listOf(98, 99, 99, 99, 99, 100).mapIndexed { j, pct ->
                Snap.of((i * 150 + j * 5) * min, evening + mapOf("Battery" to pct, "Charging" to (pct < 100)))
            }
        }
        val m = BatteryFit.fitLog(snaps, snaps.last().t)
        assertEquals(20.0, m.topUpMin, 1e-6)
        assertEquals(38.5, m.finishMin, 1e-6)
        assertEquals(m, PowerModel.decode(m.encode()))
        assertEquals(20, BatteryEstimate.of(snaps[1].p, m)!!.minutes)
        assertEquals(1, BatteryEstimate.of(snaps[1].p, m, charge = ChargeProgress(98, 30))!!.minutes)
    }

    @Test fun oneEveningDoesNotOverfitTheFollowingNight() {
        val snaps = log1207()
        val midnight = java.time.Instant.parse("2026-12-06T15:00:00Z").toEpochMilli()
        val m = BatteryFit.fitLog(snaps.filter { it.t < midnight }, midnight)
        val night = Segments.cut(snaps).filter { it.start >= midnight && it.power && !it.charging }
        val score = BatteryFit.score(night, m)
        assertTrue("night $score", score.drainErr!! < 20)
    }

    @Test fun rejectsInvalidPercentAndLimitsUvToRemainingEnergy() {
        for (bad in listOf(-1, 101, Double.NaN, Double.POSITIVE_INFINITY)) {
            val p = evening + ("Battery" to bad)
            assertNull(BatteryEstimate.of(p))
            assertNull(Snap.of(0, p).pct)
        }
        val p = evening + mapOf("Battery" to 1, "UV Sterilize" to true)
        assertEquals(1, BatteryEstimate.of(p)!!.minutes)
    }
}

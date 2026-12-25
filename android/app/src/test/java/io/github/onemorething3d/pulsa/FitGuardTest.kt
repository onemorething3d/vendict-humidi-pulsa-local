package io.github.onemorething3d.pulsa

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** v2.41: a fresh install must not learn (and share) from a log it doesn't have yet; ConnLog keeps lines. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FitGuardTest {
    private val ctx: Context get() = RuntimeEnvironment.getApplication()

    @Test fun freshInstallLearnsNothingThenLearnsOnceTheLogIsThere() {
        val prefs = ctx.getSharedPreferences("pulsa", Context.MODE_PRIVATE)
        val log = BatteryLog.get(ctx)
        log.clear()
        assertNull(log.dailyFitIfDue(prefs))
        assertNull(prefs.getString(BatteryLog.KEY_POWER_MODEL, null))
        assertEquals(1, prefs.getInt(BatteryLog.KEY_FIT_METHOD, 1)) // not marked done: tries again next time

        val snaps = javaClass.classLoader!!.getResourceAsStream("battery-log-2026-12-07.jsonl")!!.bufferedReader().readLines().mapNotNull(Snap::parse)
        log.merge(snaps)
        val m = log.dailyFitIfDue(prefs, now = snaps.maxOf { it.t })
        assertNotNull(m)
        assertTrue("hours ${m!!.hours}", m.hours >= BatteryLog.MIN_FIT_H)
        assertEquals(BatteryLog.FIT_METHOD, prefs.getInt(BatteryLog.KEY_FIT_METHOD, 1))
    }

    @Test fun evenForcedFitCannotDowngradeANewerSharedMethod() {
        val prefs = ctx.getSharedPreferences("newer_method", Context.MODE_PRIVATE)
        val log = BatteryLog.get(ctx)
        log.clear()
        val snaps = javaClass.classLoader!!.getResourceAsStream("battery-log-2026-12-07.jsonl")!!.bufferedReader().readLines().mapNotNull(Snap::parse)
        log.merge(snaps)
        prefs.edit().putInt(BatteryLog.KEY_FIT_METHOD, BatteryLog.FIT_METHOD + 1).commit()
        assertNull(log.dailyFitIfDue(prefs, now = snaps.last().t, force = true))
        assertEquals(BatteryLog.FIT_METHOD + 1, prefs.getInt(BatteryLog.KEY_FIT_METHOD, 0))
    }

    @Test fun connLogKeepsTheNewestLines() {
        val prefs = ctx.getSharedPreferences("pulsa", Context.MODE_PRIVATE)
        prefs.edit().remove(ConnLog.KEY_PENDING).commit()
        repeat(ConnLog.PENDING_MAX + 5) { ConnLog.append(ctx, "줄 $it", at = it.toLong()) }
        val a = org.json.JSONArray(prefs.getString(ConnLog.KEY_PENDING, "[]"))
        assertEquals(ConnLog.PENDING_MAX, a.length())
        assertEquals("줄 5", a.getJSONObject(0).getString("line"))
        assertEquals("줄 ${ConnLog.PENDING_MAX + 4}", a.getJSONObject(a.length() - 1).getString("line"))
    }
}

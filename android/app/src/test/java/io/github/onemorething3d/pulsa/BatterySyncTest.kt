package io.github.onemorething3d.pulsa

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BatterySyncTest {
    private val learned = PowerModel(base = 0.6, nozzle = 2.5, learnedAt = 100)

    @Test fun newerModelWinsAndStartOverPointsOnlyMoveForward() {
        val phone = PowerSync(learned, from = 0, cleared = 0, at = 100)
        val tab = PowerSync(PowerModel(base = 0.3, learnedAt = 90), from = 0, cleared = 0, at = 90)
        assertEquals(learned, PowerSync.merge(phone, tab).model)
        assertEquals(learned, PowerSync.merge(tab, phone).model)
        // "처음 값으로" on the tablet later: defaults everywhere, and the phone's older fit can't come back.
        val reset = PowerSync(PowerModel(), from = 200, cleared = 0, at = 200)
        val m = PowerSync.merge(phone, reset)
        assertEquals(PowerModel(), m.model); assertEquals(200L, m.from)
        assertEquals(PowerModel(), PowerSync.merge(phone.copy(at = 300), reset).model)
        // A fit after the reset stands.
        val after = PowerSync(learned.copy(learnedAt = 400), from = 200, cleared = 0, at = 400)
        assertEquals(400L, PowerSync.merge(reset, after).model.learnedAt)
    }

    @Test fun newerMethodWinsWhateverTheTime() {
        // v2.62: an app not yet updated (method 0) learns later; the values learned the newer way stay.
        val fresh = PowerSync(learned, from = 0, cleared = 0, at = 100, method = 6)
        val old = PowerSync(PowerModel(base = 0.3, learnedAt = 500), from = 0, cleared = 0, at = 500)
        for (m in listOf(PowerSync.merge(fresh, old), PowerSync.merge(old, fresh))) {
            assertEquals(learned, m.model); assertEquals(6, m.method); assertEquals(500L, m.at)
        }
        // "기록 지우기" on the old app still counts.
        val wiped = PowerSync.merge(fresh, old.copy(cleared = 300))
        assertEquals(PowerModel(), wiped.model); assertEquals(300L, wiped.cleared)
        assertEquals(6, PowerSync.parse(fresh.json())!!.method)
    }

    @Test fun syncDocCarriesPower() {
        val base = SyncDoc(emptyList(), emptyMap(), emptyList(), 0)
        val p = PowerSync(learned, 5, 6, 100)
        val up = SyncMerge.merge(base.copy(power = p), base.copy(power = p.copy(at = 50, model = PowerModel())))
        assertEquals(p, up.doc.power); assertTrue(up.pushNeeded); assertFalse(up.localChanged)
        val down = SyncMerge.merge(base.copy(power = p.copy(at = 50, model = PowerModel())), base.copy(power = p))
        assertEquals(p, down.doc.power); assertTrue(down.localChanged); assertFalse(down.pushNeeded)
        assertEquals(p, SyncMerge.fromJson(SyncMerge.toJson(down.doc)).power)
        // An old app (no power in its doc) leaves the server's alone.
        val keep = SyncMerge.merge(base, base.copy(power = p))
        assertEquals(p, keep.doc.power); assertFalse(keep.pushNeeded)
    }

    @Test fun historyTravelsAndMerges() {
        val r1 = FitRecord(100, 3.0, 12.0, 2.0, 6.0, 0.3, 1.0, 0.3)
        val r2 = FitRecord(300, 6.0, 9.0, 4.0, 5.0, 0.3, 1.0, 0.3)
        val phone = PowerSync(learned, 0, 0, 100, listOf(r1))
        val tab = PowerSync(learned.copy(learnedAt = 300), 0, 0, 300, listOf(r2))
        val m = PowerSync.merge(phone, tab)
        assertEquals(listOf(r1, r2), m.hist)
        assertEquals(m, PowerSync.parse(m.json()))
        // An old app's document (no history) keeps ours.
        assertEquals(listOf(r1), PowerSync.parse(org.json.JSONObject(phone.json().toString()).apply { remove("hist") })!!.let { PowerSync.merge(phone, it) }.hist)
        // "기록 지우기" drops the history before it.
        assertEquals(listOf(r2), PowerSync.merge(phone, tab.copy(cleared = 200)).hist)
    }

    @Test fun aLearningFromNothingDoesNotReplaceARealOne() {
        // 2026-12-07 16:52: a fresh install learned from 0 h before the log came down, and being newer it
        // replaced the tablet's 15.5 h learning on the server.
        val real = PowerSync(PowerModel(base = 0.29, learnedAt = 100, hours = 15.5), from = 0, cleared = 0, at = 100)
        val empty = PowerSync(PowerModel(learnedAt = 200, hours = 0.0), from = 0, cleared = 0, at = 200)
        assertEquals(0.29, PowerSync.merge(real, empty).model.base, 1e-9)
        assertEquals(0.29, PowerSync.merge(empty, real).model.base, 1e-9)
        // A real newer learning still wins, and so does "처음 값으로" (start values, not a learning).
        val newer = PowerSync(PowerModel(base = 0.25, learnedAt = 300, hours = 20.0), from = 0, cleared = 0, at = 300)
        assertEquals(0.25, PowerSync.merge(real, newer).model.base, 1e-9)
        val reset = PowerSync(PowerModel(), from = 400, cleared = 0, at = 400)
        assertEquals(PowerModel(), PowerSync.merge(real, reset).model)
        // Learnings from nothing leave no line in the history either.
        val thin = FitRecord(200, 0.0, null, 0.0, null, 0.19, 1.0, 0.3)
        val ok = FitRecord(100, 15.5, 30.0, 4.0, 14.0, 0.29, 1.12, 0.3)
        assertEquals(listOf(ok), FitRecord.union(listOf(ok), listOf(thin)))
    }
}

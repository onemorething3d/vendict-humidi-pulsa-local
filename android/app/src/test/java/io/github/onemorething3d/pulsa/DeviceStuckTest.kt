package io.github.onemorething3d.pulsa

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceStuckTest {
    // 2026-12-07: from 08:11 the humidifier kept sending this while it misted.
    private val frozen = mapOf("Power" to false, "Water Low" to true, "Mist Level Left" to 100,
        "Status" to "P0 #1[1110] 99,100%/Both L:Rainbow/60% S:H0S0 UV0 B3987mV")

    @Test fun detectedOnlyRightAfterTurningOnFromHere() {
        val on = 1_000_000L
        assertTrue(DeviceStuck.detected(frozen, on + 3_000, on))
        assertFalse(DeviceStuck.detected(frozen, on + DeviceStuck.WINDOW_MS + 1, on))
        assertFalse(DeviceStuck.detected(frozen, on + 3_000, 0)) // never turned on from here
        assertFalse(DeviceStuck.detected(frozen + ("Power" to true), on + 3_000, on))
        assertFalse(DeviceStuck.detected(frozen + ("Water Low" to false), on + 3_000, on))
    }

    @Test fun clearedOnlyByALiveReading() {
        assertFalse(DeviceStuck.cleared(frozen))
        // v2.49 took a changed status line for success; that alone doesn't mean it's live again.
        assertFalse(DeviceStuck.cleared(frozen + ("Status" to "P0 #2[1110] 80,100%/Both L:Solid/60% S:H0S0 UV0")))
        assertTrue(DeviceStuck.cleared(frozen + ("Power" to true)))
        assertTrue(DeviceStuck.cleared(frozen + ("Water Low" to false))) // really off, water fine
    }

    @Test fun showsWhatTheAppSentOverTheFrozenRead() {
        val sent = mapOf<String, Any>("Power" to true, "Mist Level Left" to 40)
        val shown = DeviceStuck.show(frozen, sent)
        assertEquals(true, shown["Power"])
        assertEquals(40, shown["Mist Level Left"])
        assertEquals(true, shown["Water Low"]) // untouched: the banner explains it
        assertEquals(frozen, DeviceStuck.show(frozen, emptyMap()))
    }

    @Test fun keptAcrossRestarts() {
        val sent = mapOf<String, Any>("Power" to true, "Mist Level Left" to 40, "Mist Channel" to "Left")
        assertEquals(sent, DeviceStuck.decode(DeviceStuck.encode(sent)))
        assertEquals(emptyMap<String, Any>(), DeviceStuck.decode(null))
        assertEquals(emptyMap<String, Any>(), DeviceStuck.decode("not json"))
    }
}

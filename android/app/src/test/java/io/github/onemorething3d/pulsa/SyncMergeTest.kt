package io.github.onemorething3d.pulsa

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncMergeTest {
    private val now = 1_000_000_000L
    private fun m(id: Long, uid: String, name: String, at: Long) = CustomMode(id, name, mapOf("Brightness" to 50), uid, at)
    private fun doc(vararg modes: CustomMode, deleted: Map<String, Long> = emptyMap(), colors: List<Pair<Int, Int>> = listOf(0 to 0), colorsAt: Long = 0) =
        SyncDoc(modes.toList(), deleted, colors, colorsAt)

    @Test fun emptyServerTakesEverything() {
        val r = SyncMerge.merge(doc(m(1, "a", "A", 5)), null, now)
        assertTrue(r.pushNeeded); assertFalse(r.localChanged)
    }

    @Test fun unionKeepsLocalOrderAndGivesNewIds() {
        val r = SyncMerge.merge(doc(m(1, "a", "A", 5), m(2, "b", "B", 5)), doc(m(9, "c", "C", 7), m(1, "a", "A", 5)), now)
        assertEquals(listOf("a", "b", "c"), r.doc.modes.map { it.uid })
        assertEquals(3L, r.doc.modes.last().id)
        assertTrue(r.localChanged); assertTrue(r.pushNeeded)
    }

    @Test fun newerEditWinsButKeepsLocalId() {
        val r = SyncMerge.merge(doc(m(4, "a", "old", 5)), doc(m(1, "a", "new", 9)), now)
        assertEquals("new", r.doc.modes.single().name)
        assertEquals(4L, r.doc.modes.single().id)
        assertTrue(r.localChanged); assertFalse(r.pushNeeded)
    }

    @Test fun deletionOnOtherDeviceRemovesAndStaysDeleted() {
        val r = SyncMerge.merge(doc(m(1, "a", "A", 5)), doc(deleted = mapOf("a" to 6L)), now)
        assertTrue(r.doc.modes.isEmpty())
        assertEquals(mapOf("a" to 6L), r.doc.deleted)
        assertTrue(r.localChanged); assertFalse(r.pushNeeded)
    }

    @Test fun editAfterDeletionSurvives() {
        val r = SyncMerge.merge(doc(m(1, "a", "A", 8)), doc(deleted = mapOf("a" to 6L)), now)
        assertEquals(1, r.doc.modes.size)
        assertTrue(r.pushNeeded)
    }

    @Test fun newerColourListWins() {
        val r = SyncMerge.merge(doc(colors = listOf(1 to 1), colorsAt = 0), doc(colors = listOf(2 to 2, 3 to 3), colorsAt = 10), now)
        assertEquals(listOf(2 to 2, 3 to 3), r.doc.colors)
        assertTrue(r.localChanged); assertFalse(r.pushNeeded)
    }

    @Test fun inSyncDoesNothing() {
        val d = doc(m(1, "a", "A", 5), colorsAt = 3)
        val r = SyncMerge.merge(d, d.copy(modes = listOf(m(7, "a", "A", 5))), now)
        assertFalse(r.localChanged); assertFalse(r.pushNeeded)
    }
}

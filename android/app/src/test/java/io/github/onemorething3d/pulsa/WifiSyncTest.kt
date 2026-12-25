package io.github.onemorething3d.pulsa

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WifiSyncTest {
    private val pass = "correct horse battery"
    private fun w(s: String, p: String, at: Long, hidden: Boolean = false) = SavedWifi(s, p, hidden, 0, at)

    @Test fun lockedBlobOpensOnlyWithSamePassphrase() {
        val book = WifiBook(listOf(w("Home_Hidden", "s3cret!", 10, hidden = true)))
        val blob = WifiCrypt.seal(book.json().toString(), pass)
        val text = blob.toString()
        assertFalse("password must not be readable on the server", "s3cret!" in text || "Home_Hidden" in text)
        assertTrue(WifiBook.parse(WifiCrypt.open(blob, pass)).sameAs(book))
        try { WifiCrypt.open(blob, "wrong passphrase"); error("opened") } catch (_: WrongPassphrase) {}
        // Same salt reused (no slow derivation), still a fresh IV each time.
        val again = WifiCrypt.seal(book.json().toString(), pass, WifiCrypt.salt(blob))
        assertEquals(blob.getString("salt"), again.getString("salt"))
        assertTrue(blob.getString("iv") != again.getString("iv"))
    }

    @Test fun mergeNewerEditWinsAndBothSidesKept() {
        val phone = WifiBook(listOf(w("Home", "old", 10), w("Cafe", "c", 20)))
        val tab = WifiBook(listOf(w("Home", "new", 30), w("Office", "o", 25)))
        val m = WifiMerge.merge(phone, tab, now = 100)
        assertEquals(listOf("Home", "Cafe", "Office"), m.list.map { it.ssid })
        assertEquals("new", m.list.first().password)
    }

    @Test fun removalSticksButResaveWins() {
        val phone = WifiBook(listOf(w("Cafe", "c", 20)))
        val tab = WifiBook(emptyList(), mapOf("Cafe" to 50L))
        val gone = WifiMerge.merge(phone, tab, now = 100)
        assertTrue(gone.list.isEmpty()); assertEquals(50L, gone.deleted["Cafe"])
        // Saved again later on the phone: back, and the tombstone goes.
        val again = WifiMerge.merge(WifiBook(listOf(w("Cafe", "c2", 60)), gone.deleted), tab, now = 100)
        assertEquals("c2", again.list.single().password); assertNull(again.deleted["Cafe"])
    }

    @Test fun readsOldArrayFormat() {
        val b = WifiBook.parse("""[{"s":"Home_WiFi","p":"x","h":false,"t":5}]""")
        assertEquals(SavedWifi("Home_WiFi", "x", false, 5, 0), b.list.single())
    }

    @Test fun syncDocCarriesNewerWifiAndKeepsItFromOldClients() {
        val blob = JSONObject().put("v", 1).put("ct", "x")
        val base = SyncDoc(emptyList(), emptyMap(), emptyList(), 0)
        // This device has a newer locked list: it goes up.
        val up = SyncMerge.merge(base.copy(wifi = blob, wifiAt = 20), base.copy(wifi = JSONObject().put("ct", "old"), wifiAt = 10))
        assertEquals("x", up.doc.wifi!!.getString("ct")); assertTrue(up.pushNeeded)
        // A device without the passphrase (wifi null) leaves the server's copy alone.
        val keep = SyncMerge.merge(base, base.copy(wifi = blob, wifiAt = 20))
        assertEquals("x", keep.doc.wifi!!.getString("ct")); assertFalse(keep.pushNeeded)
        // And the round trip through JSON keeps it.
        val back = SyncMerge.fromJson(SyncMerge.toJson(keep.doc))
        assertEquals(20L, back.wifiAt); assertEquals("x", back.wifi!!.getString("ct"))
    }
}

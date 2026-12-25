package io.github.onemorething3d.pulsa

import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/*
 * Saved Wi-Fi shared between the owner's devices through the pulsa-sync Worker (Sync.kt), end-to-end
 * encrypted: the Worker's token ships inside the APK, so the list is locked on the phone with a passphrase
 * the owner types once per device (PBKDF2-SHA256 → AES-256-GCM). The server and Cloudflare only ever see
 * {v, it, salt, iv, ct}. A wrong passphrase fails the GCM tag ([WrongPassphrase]) and nothing is overwritten.
 *
 * Merging is per network: the newer edit ([SavedWifi.at]) wins; a removed network leaves a tombstone
 * (ssid -> removedAt, kept 180 days) so another device can't bring it back.
 */

/** The saved list plus removals. */
data class WifiBook(val list: List<SavedWifi>, val deleted: Map<String, Long> = emptyMap()) {
    fun json(): JSONObject = JSONObject()
        .put("l", JSONArray(list.map { JSONObject().put("s", it.ssid).put("p", it.password).put("h", it.hidden).put("t", it.joinedAt).put("a", it.at) }))
        .put("d", JSONObject(deleted as Map<*, *>))

    /** Same networks, passwords, flags and removals (joinedAt/order are per device and don't count). */
    fun sameAs(o: WifiBook) = list.map { listOf(it.ssid, it.password, it.hidden, it.at) }.toSet() ==
        o.list.map { listOf(it.ssid, it.password, it.hidden, it.at) }.toSet() && deleted == o.deleted

    companion object {
        /** Also reads the v2.13–2.16 format (a bare array). */
        fun parse(raw: String): WifiBook {
            val t = raw.trim()
            val (arr, del) = if (t.startsWith("[")) JSONArray(t) to JSONObject() else JSONObject(t).let {
                (it.optJSONArray("l") ?: JSONArray()) to (it.optJSONObject("d") ?: JSONObject())
            }
            return WifiBook(
                (0 until arr.length()).map {
                    arr.getJSONObject(it).let { o -> SavedWifi(o.getString("s"), o.getString("p"), o.optBoolean("h", false), o.optLong("t", 0), o.optLong("a", 0)) }
                },
                del.keys().asSequence().associateWith { del.getLong(it) },
            )
        }
    }
}

object WifiMerge {
    private const val TOMBSTONE_KEEP_MS = 180L * 24 * 3600 * 1000

    /** This device's order first, networks only the other side has after it. */
    fun merge(local: WifiBook, remote: WifiBook, now: Long = System.currentTimeMillis()): WifiBook {
        val deleted = HashMap(local.deleted)
        for ((s, t) in remote.deleted) if ((deleted[s] ?: Long.MIN_VALUE) < t) deleted[s] = t
        deleted.entries.removeAll { now - it.value > TOMBSTONE_KEEP_MS }
        val rBy = remote.list.associateBy { it.ssid }
        val lNames = local.list.map { it.ssid }.toSet()
        val out = ArrayList<SavedWifi>()
        for (l in local.list) {
            val r = rBy[l.ssid]
            out += if (r != null && r.at > l.at) r.copy(joinedAt = maxOf(l.joinedAt, r.joinedAt)) else l
        }
        for (r in remote.list) if (r.ssid !in lNames) out += r
        out.removeAll { (deleted[it.ssid] ?: Long.MIN_VALUE) >= it.at }
        // A network saved again after its removal: the tombstone is history.
        for (w in out) deleted.remove(w.ssid)
        return WifiBook(out, deleted)
    }
}

class WrongPassphrase : Exception("Wi‑Fi 동기화 암호가 다른 기기와 달라요")

object WifiCrypt {
    const val ITER = 200_000
    private val rnd = SecureRandom()
    private val keys = HashMap<String, ByteArray>() // (pass, salt) -> key; PBKDF2 is slow on purpose
    private fun b64(b: ByteArray) = Base64.getEncoder().encodeToString(b)
    private fun unb64(s: String) = Base64.getDecoder().decode(s)

    private fun key(pass: String, salt: ByteArray, iter: Int): ByteArray = synchronized(keys) {
        keys.getOrPut("$iter:" + b64(salt) + ":" + pass) {
            val spec = PBEKeySpec(pass.toCharArray(), salt, iter, 256)
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        }
    }

    /** [salt] reused from the server's copy keeps the slow derivation to once per passphrase. */
    fun seal(plain: String, pass: String, salt: ByteArray? = null): JSONObject {
        val s = salt ?: ByteArray(16).also(rnd::nextBytes)
        val iv = ByteArray(12).also(rnd::nextBytes)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key(pass, s, ITER), "AES"), GCMParameterSpec(128, iv))
        return JSONObject().put("v", 1).put("it", ITER).put("salt", b64(s)).put("iv", b64(iv)).put("ct", b64(c.doFinal(plain.toByteArray())))
    }

    fun open(blob: JSONObject, pass: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        val k = key(pass, unb64(blob.getString("salt")), blob.optInt("it", ITER))
        c.init(Cipher.DECRYPT_MODE, SecretKeySpec(k, "AES"), GCMParameterSpec(128, unb64(blob.getString("iv"))))
        return try { String(c.doFinal(unb64(blob.getString("ct")))) } catch (e: AEADBadTagException) { throw WrongPassphrase() }
    }

    fun salt(blob: JSONObject?): ByteArray? = blob?.optString("salt")?.takeIf { it.isNotEmpty() }?.let(::unb64)
}

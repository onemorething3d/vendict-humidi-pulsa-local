package io.github.onemorething3d.pulsa

import android.content.SharedPreferences
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId

/*
 * Battery log and learned watts on the pulsa-sync Worker (Cloudflare D1), so the phone and the tablet learn
 * from the same record and show the same numbers.
 *  - Log: every device uploads its new snapshots (POST /v1/battery) and pulls the others' by server id
 *    (GET /v1/battery?since=), merged into the local file by time. Server keeps 30 days.
 *  - Learned watts: [PowerSync] in the synced document ("power"); a newer learning method wins, then the
 *    newest change (v2.62: an app not yet updated can't replace values learned the newer way). [PowerSync.from]
 *    ("처음 값으로") and [PowerSync.cleared] ("기록 지우기") only move forward, on every device.
 */

/** The learned model and the two "start over" points, as shared between devices. [at] = last change. */
data class PowerSync(
    val model: PowerModel, val from: Long, val cleared: Long, val at: Long,
    /** The daily learnings so far (v2.39), merged from every device. */
    val hist: List<FitRecord> = emptyList(),
    /** The learning method ([BatteryLog.FIT_METHOD]) of [model] (v2.62); 0 = sent by an app before v2.62. */
    val method: Int = 0,
) {
    fun json(): JSONObject = JSONObject().put("m", JSONObject(model.encode())).put("from", from).put("cleared", cleared).put("at", at)
        .put("method", method).put("hist", org.json.JSONArray().also { a -> hist.forEach { a.put(it.json()) } })

    companion object {
        const val KEY_AT = "power_at"
        const val KEY_CLEARED = "power_cleared"

        fun parse(o: JSONObject?): PowerSync? = o?.let {
            runCatching {
                PowerSync(PowerModel.decode(it.getJSONObject("m").toString()), it.optLong("from"), it.optLong("cleared"), it.optLong("at"),
                    it.optJSONArray("hist")?.let { a -> List(a.length()) { i -> a.optJSONObject(i) }.mapNotNull { o -> o?.let(FitRecord::parse) } } ?: emptyList(),
                    it.optInt("method", 0))
            }.getOrNull()
        }

        fun local(prefs: SharedPreferences): PowerSync {
            val m = PowerModel.decode(prefs.getString(BatteryLog.KEY_POWER_MODEL, null))
            val from = prefs.getLong(BatteryLog.KEY_LEARN_FROM, 0)
            // Before v2.25 there was no change time: the later of the fit and the reset stands for it.
            val at = prefs.getLong(KEY_AT, maxOf(m.learnedAt, from))
            return PowerSync(m, from, prefs.getLong(KEY_CLEARED, 0), at, FitRecord.decodeList(prefs.getString(BatteryLog.KEY_FIT_HIST, null)),
                prefs.getInt(BatteryLog.KEY_FIT_METHOD, 0))
        }

        fun store(prefs: SharedPreferences, p: PowerSync) {
            prefs.edit().putString(BatteryLog.KEY_POWER_MODEL, p.model.encode()).putLong(BatteryLog.KEY_LEARN_FROM, p.from)
                .putLong(KEY_CLEARED, p.cleared).putLong(KEY_AT, p.at).putString(BatteryLog.KEY_FIT_HIST, FitRecord.encodeList(p.hist))
                .putInt(BatteryLog.KEY_FIT_METHOD, p.method).apply()
        }

        /** Newest model wins; the start-over points only move forward; a model fitted before them is dropped. */
        fun merge(a: PowerSync, b: PowerSync?): PowerSync {
            if (b == null) return a
            // The newer one wins, except a learning from (almost) nothing over a real one: a fresh install
            // that learned before the log came down must not replace the shared values (2026-12-07).
            fun thin(x: PowerSync) = x.model.learnedAt > 0 && x.model.hours < BatteryLog.MIN_FIT_H
            if (a.method != b.method) {
                // v2.62: values learned the newer way win, whenever they were made.
                val win = if (b.method > a.method) b else a
                return pick(a, b, win)
            }
            val newer = if (b.at > a.at) b else a
            val older = if (newer === b) a else b
            return pick(a, b, if (thin(newer) && !thin(older) && older.model.learnedAt > 0) older else newer)
        }

        private fun pick(a: PowerSync, b: PowerSync, win: PowerSync): PowerSync {
            val from = maxOf(a.from, b.from)
            val cleared = maxOf(a.cleared, b.cleared)
            val m = if (win.model.learnedAt in 1 until maxOf(from, cleared)) PowerModel() else win.model
            return PowerSync(m, from, cleared, maxOf(a.at, b.at), FitRecord.union(a.hist, b.hist, cleared), maxOf(a.method, b.method))
        }

        fun changedToday(prefs: SharedPreferences, now: Long = System.currentTimeMillis()): Boolean =
            prefs.getLong(KEY_AT, 0).let { it > 0 && Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).toLocalDate() ==
                Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).toLocalDate() }
    }
}

object BatterySync {
    private const val KEY_UP = "batt_up"     // newest local snapshot time already uploaded
    private const val KEY_DOWN = "batt_down" // newest server id already pulled
    private const val CHUNK = 400
    const val KEY_EX_AT = "batt_ex_at" // when this device last finished an exchange

    /** (last finished exchange, newest line sent) on this device: for the battery screen. */
    fun status(prefs: SharedPreferences) = prefs.getLong(KEY_EX_AT, 0) to prefs.getLong(KEY_UP, 0)

    /** Upload new local snapshots, pull the other devices'. Blocking: call off the main thread. */
    fun exchange(client: SyncClient, log: BatteryLog, prefs: SharedPreferences) {
        if (!client.configured) return
        val up = prefs.getLong(KEY_UP, 0)
        for (part in log.read().filter { it.t > up }.sortedBy { it.t }.chunked(CHUNK)) {
            client.postBattery(part)
            prefs.edit().putLong(KEY_UP, part.last().t).apply()
        }
        var since = prefs.getLong(KEY_DOWN, 0)
        for (page in 0 until 20) {
            val (snaps, last, more) = client.getBattery(since)
            if (snaps.isNotEmpty()) log.merge(snaps)
            since = last
            // KEY_UP stays: pulled lines go up once more next time (the server ignores repeats), but a line
            // written here meanwhile is never skipped.
            prefs.edit().putLong(KEY_DOWN, since).apply()
            if (!more) break
        }
        prefs.edit().putLong(KEY_EX_AT, System.currentTimeMillis()).apply()
    }

    /** The shared document's "power" part, for the background worker (the app does it inside its own sync). */
    fun syncPower(client: SyncClient, log: BatteryLog, prefs: SharedPreferences) {
        if (!client.configured) return
        var (rev, data) = client.get()
        repeat(4) {
            val local = PowerSync.local(prefs)
            val remote = PowerSync.parse(data?.optJSONObject("power"))
            val m = PowerSync.merge(local, remote)
            if (m != local) apply(prefs, log, local, m)
            if (m == remote || data == null) return // nothing on the server yet: the app's first sync writes the whole document
            try {
                client.put(rev, data!!.put("power", m.json())); return
            } catch (c: SyncConflict) {
                rev = c.rev; data = c.data
            }
        }
    }

    /** Take a merged state from another device into this one. */
    fun apply(prefs: SharedPreferences, log: BatteryLog, old: PowerSync, new: PowerSync) {
        PowerSync.store(prefs, new)
        if (new.cleared > old.cleared) log.dropBefore(new.cleared)
    }

    fun clearServer(client: SyncClient) { if (client.configured) client.deleteBattery() }
}

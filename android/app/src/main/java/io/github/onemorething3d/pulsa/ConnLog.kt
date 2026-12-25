package io.github.onemorething3d.pulsa

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * The connection log while the app's screen model is gone (v2.41): BleKeepService writes its own lines
 * into the same waiting list the app keeps in prefs ("log_pending"), and sends them to the sync server
 * with the battery log. While the app lives it owns that list (PulsaViewModel.log / flushLogs) — so
 * these are only used when [BleKeepService.vmAlive] is 0; the app picks the list up when it starts.
 */
object ConnLog {
    const val KEY_PENDING = "log_pending"
    const val KEY_INSTALL = "install_id"
    /** Lines kept waiting for the server (the tablet can be offline for days in the car). */
    const val PENDING_MAX = 3000
    private val lock = Any()

    fun label(ctx: Context) = if (ctx.resources.configuration.smallestScreenWidthDp >= 600) "태블릿" else "폰"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("pulsa", Context.MODE_PRIVATE)

    fun append(ctx: Context, line: String, at: Long = System.currentTimeMillis()) = synchronized(lock) {
        val p = prefs(ctx)
        val a = runCatching { JSONArray(p.getString(KEY_PENDING, "[]")) }.getOrDefault(JSONArray())
        a.put(JSONObject().put("at", at).put("line", line))
        val keep = if (a.length() > PENDING_MAX) JSONArray().also { n -> for (i in a.length() - PENDING_MAX until a.length()) n.put(a.get(i)) } else a
        p.edit().putString(KEY_PENDING, keep.toString()).apply()
    }

    /** Send what waits (300 a request); returns how many went up. Blocking: call off the main thread. */
    fun flush(ctx: Context, client: SyncClient): Int {
        if (!client.configured) return 0
        val p = prefs(ctx)
        val id = p.getString(KEY_INSTALL, null) ?: return 0 // the app hasn't run yet: nothing of ours to send
        val dev = label(ctx)
        var sent = 0
        while (true) {
            val batch = synchronized(lock) {
                val a = runCatching { JSONArray(p.getString(KEY_PENDING, "[]")) }.getOrDefault(JSONArray())
                (0 until minOf(a.length(), 300)).map { a.getJSONObject(it) }
            }
            if (batch.isEmpty()) return sent
            client.postLogs(batch.map { LogEntry(it.getLong("at"), id, dev, it.getString("line")) })
            synchronized(lock) {
                val a = runCatching { JSONArray(p.getString(KEY_PENDING, "[]")) }.getOrDefault(JSONArray())
                val gone = batch.map { it.getLong("at") to it.getString("line") }.toHashSet()
                val rest = JSONArray()
                for (i in 0 until a.length()) a.getJSONObject(i).let { if ((it.getLong("at") to it.getString("line")) !in gone) rest.put(it) }
                p.edit().putString(KEY_PENDING, rest.toString()).apply()
            }
            sent += batch.size
        }
    }
}

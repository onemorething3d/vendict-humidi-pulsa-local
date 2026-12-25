package io.github.onemorething3d.pulsa

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/*
 * Sync of custom modes and the user's own colours between the owner's phone and tablet, through a tiny
 * Cloudflare Worker + D1 that stores one JSON document (sync-worker).
 * The server only does compare-and-set on a revision; all merging happens here:
 *  - a mode is identified by [CustomMode.uid]; the newer [CustomMode.at] wins;
 *  - a deleted mode leaves a tombstone (uid -> deletedAt) so another device can't bring it back;
 *  - the colour list (order matters) is one unit: the newer list wins.
 */

/** What is synced. [colorsAt] 0 = never edited on this device (the built-in starter colours). */
data class SyncDoc(
    val modes: List<CustomMode>,
    val deleted: Map<String, Long>,
    val colors: List<Pair<Int, Int>>,
    val colorsAt: Long,
    /** Saved Wi-Fi, encrypted on the phone ([WifiCrypt]); opaque here. Newer [wifiAt] wins. */
    val wifi: JSONObject? = null,
    val wifiAt: Long = 0,
    /** Learned battery watts and the start-over points (BatterySync.kt). */
    val power: PowerSync? = null,
)

data class MergeResult(val doc: SyncDoc, val localChanged: Boolean, val pushNeeded: Boolean)

object SyncMerge {
    private const val TOMBSTONE_KEEP_MS = 180L * 24 * 3600 * 1000

    fun merge(local: SyncDoc, remote: SyncDoc?, now: Long = System.currentTimeMillis()): MergeResult {
        if (remote == null) return MergeResult(local, localChanged = false, pushNeeded = true)

        val deleted = HashMap(local.deleted)
        for ((u, t) in remote.deleted) if ((deleted[u] ?: Long.MIN_VALUE) < t) deleted[u] = t
        deleted.entries.removeAll { now - it.value > TOMBSTONE_KEEP_MS }

        val remoteBy = remote.modes.associateBy { it.uid }
        val localUids = local.modes.map { it.uid }.toSet()
        var nextId = (local.modes.maxOfOrNull { it.id } ?: 0L) + 1
        val modes = ArrayList<CustomMode>()
        // Keep this device's order; modes only the other device has go at the end.
        for (l in local.modes) {
            val r = remoteBy[l.uid]
            modes += if (r != null && r.at > l.at) l.copy(name = r.name, params = r.params, at = r.at) else l
        }
        for (r in remote.modes) if (r.uid !in localUids) modes += r.copy(id = nextId++)
        modes.removeAll { (deleted[it.uid] ?: Long.MIN_VALUE) >= it.at }

        val colorsLocal = local.colorsAt >= remote.colorsAt
        val wifiLocal = local.wifi != null && local.wifiAt > remote.wifiAt
        val doc = SyncDoc(
            modes, deleted,
            if (colorsLocal) local.colors else remote.colors,
            maxOf(local.colorsAt, remote.colorsAt),
            if (wifiLocal) local.wifi else remote.wifi,
            if (wifiLocal) local.wifiAt else remote.wifiAt,
            if (local.power != null) PowerSync.merge(local.power, remote.power) else remote.power,
        )
        fun List<CustomMode>.keys() = map { it.uid to it.at }
        val localChanged = doc.modes.keys() != local.modes.keys() || doc.deleted != local.deleted ||
            doc.colorsAt != local.colorsAt || (local.power != null && doc.power != local.power)
        val pushNeeded = doc.modes.keys().toSet() != remote.modes.keys().toSet() || doc.deleted != remote.deleted ||
            doc.colorsAt != remote.colorsAt || doc.wifiAt != remote.wifiAt ||
            doc.power != remote.power
        return MergeResult(doc, localChanged, pushNeeded)
    }

    fun toJson(d: SyncDoc): JSONObject = JSONObject()
        .put("modes", JSONArray(d.modes.map { modeJson(it) }))
        .put("deleted", JSONObject(d.deleted as Map<*, *>))
        .put("colors", JSONArray(d.colors.map { JSONArray(listOf(it.first, it.second)) }))
        .put("colorsAt", d.colorsAt)
        .apply { if (d.wifi != null) put("wifi", d.wifi).put("wifiAt", d.wifiAt) }
        .apply { if (d.power != null) put("power", d.power.json()) }

    fun fromJson(o: JSONObject): SyncDoc {
        val ms = o.optJSONArray("modes") ?: JSONArray()
        val del = o.optJSONObject("deleted") ?: JSONObject()
        val cs = o.optJSONArray("colors") ?: JSONArray()
        return SyncDoc(
            (0 until ms.length()).map { modeFrom(ms.getJSONObject(it), id = 0) },
            del.keys().asSequence().associateWith { del.getLong(it) },
            (0 until cs.length()).map { cs.getJSONArray(it).let { a -> a.getInt(0) to a.getInt(1) } },
            o.optLong("colorsAt", 0),
            o.optJSONObject("wifi"),
            o.optLong("wifiAt", 0),
            PowerSync.parse(o.optJSONObject("power")),
        )
    }

    fun modeJson(m: CustomMode): JSONObject = JSONObject()
        .put("uid", m.uid).put("at", m.at).put("name", m.name).put("params", JSONObject(m.params))

    fun modeFrom(o: JSONObject, id: Long): CustomMode {
        val p = o.getJSONObject("params")
        return CustomMode(id, o.getString("name"), p.keys().asSequence().associateWith { p.get(it) }, o.getString("uid"), o.optLong("at", 0))
    }
}

/** One connection-log line; [src] = the install that wrote it, [dev] = "폰" / "태블릿" for display. */
data class LogEntry(val at: Long, val src: String, val dev: String, val line: String)

class SyncConflict(val rev: Int, val data: JSONObject?) : Exception("conflict")

/** GET / PUT of the one document. Blocking: call from Dispatchers.IO. */
class SyncClient(private val baseUrl: String, private val token: String) {
    val configured get() = baseUrl.isNotBlank() && token.isNotBlank()

    /** (rev, data or null when the server has nothing yet) */
    fun get(): Pair<Int, JSONObject?> = call("GET", null).let { it.getInt("rev") to it.optJSONObject("data") }

    /** Returns the new rev; throws [SyncConflict] when someone else saved first. */
    fun put(rev: Int, data: JSONObject): Int =
        call("PUT", JSONObject().put("rev", rev).put("data", data).toString()).getInt("rev")

    fun postLogs(entries: List<LogEntry>) {
        val arr = JSONArray(entries.map { JSONObject().put("at", it.at).put("src", it.src).put("dev", it.dev).put("line", it.line) })
        call("POST", JSONObject().put("entries", arr).toString(), "/v1/logs")
    }

    /** Lines after [since] (0 = the newest 300) and the id to ask from next time. */
    fun getLogs(since: Long): Pair<List<LogEntry>, Long> {
        val o = call("GET", null, "/v1/logs?since=$since")
        val a = o.getJSONArray("entries")
        return (0 until a.length()).map { a.getJSONObject(it).let { e -> LogEntry(e.getLong("at"), e.getString("src"), e.getString("dev"), e.getString("line")) } } to
            o.getLong("last")
    }

    fun postBattery(snaps: List<Snap>) {
        val arr = JSONArray(snaps.map { JSONObject(it.json()) })
        call("POST", JSONObject().put("snaps", arr).toString(), "/v1/battery")
    }

    /** Snapshots stored after server id [since]: (snaps, last id, more waiting). */
    fun getBattery(since: Long): Triple<List<Snap>, Long, Boolean> {
        val o = call("GET", null, "/v1/battery?since=$since")
        val a = o.getJSONArray("snaps")
        return Triple((0 until a.length()).mapNotNull { Snap.parse(a.getJSONObject(it).toString()) }, o.getLong("last"), o.optBoolean("more"))
    }

    fun deleteBattery() { call("DELETE", null, "/v1/battery") }

    private fun call(method: String, body: String?, path: String = "/v1/state"): JSONObject {
        val c = URL(baseUrl.trimEnd('/') + path).openConnection() as HttpURLConnection
        try {
            c.requestMethod = method
            c.connectTimeout = 8000; c.readTimeout = 8000
            c.setRequestProperty("Authorization", "Bearer $token")
            c.setRequestProperty("Content-Type", "application/json")
            if (body != null) { c.doOutput = true; c.outputStream.use { it.write(body.toByteArray()) } }
            val code = c.responseCode
            val text = (if (code < 400) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
            return when (code) {
                200 -> JSONObject(text)
                409 -> JSONObject(text).let { throw SyncConflict(it.getInt("rev"), it.optJSONObject("data")) }
                401 -> throw IllegalStateException("동기화 인증 실패")
                else -> throw IllegalStateException("동기화 서버 오류 $code")
            }
        } finally { c.disconnect() }
    }
}

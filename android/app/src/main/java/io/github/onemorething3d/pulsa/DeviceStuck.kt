package io.github.onemorething3d.pulsa

import org.json.JSONObject

/**
 * The humidifier's reported state can freeze (2026-12-07: "off, water low" and its own status line "P0 …" from
 * 08:11 while it misted; app writes still reached the body, but every read gave the frozen values back, until it
 * joined Wi‑Fi at 19:38). The app can't fix what the humidifier reports, so while it is stuck the screen shows
 * the values the app sent ([overlay]) on top of the read. Kept across app restarts (v2.50).
 */
object DeviceStuck {
    const val WINDOW_MS = 20_000L

    /** Turned on from here within [WINDOW_MS] and it answers "off, water low". */
    fun detected(raw: Map<String, Any?>, now: Long, powerOnAt: Long): Boolean =
        raw["Power"] == false && raw["Water Low"] == true && powerOnAt > 0 && now - powerOnAt < WINDOW_MS

    /** It says it runs, or that the water is fine: what it reports is live again. */
    fun cleared(raw: Map<String, Any?>): Boolean = raw["Power"] == true || raw["Water Low"] == false

    /** What to show: the read, with the values sent while stuck on top. */
    fun show(read: Map<String, Any?>, overlay: Map<String, Any>): Map<String, Any?> =
        if (overlay.isEmpty()) read else read + overlay

    fun encode(m: Map<String, Any>): String = JSONObject().also { o -> for ((k, v) in m) o.put(k, v) }.toString()

    fun decode(s: String?): Map<String, Any> = runCatching {
        val o = JSONObject(s ?: return emptyMap())
        o.keys().asSequence().associateWith { o.get(it) }
    }.getOrDefault(emptyMap())
}

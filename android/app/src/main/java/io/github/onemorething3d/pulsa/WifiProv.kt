package io.github.onemorething3d.pulsa

import kotlinx.coroutines.delay

/*
 * Wi-Fi provisioning over the same BLE sec1 session (ESP-IDF wifi_provisioning, proto in
 * esp-idf components/wifi_provisioning/proto/wifi_scan.proto · wifi_config.proto). The humidifier keeps
 * "prov-scan" and "prov-config" next to get_params/set_params while it has no Wi-Fi, so
 * when it is carried somewhere its saved network isn't, the app can hand it another one.
 *
 * WiFiScanPayload   { msg=1, status=2, cmd_scan_start=10, resp_scan_start=11, cmd_scan_status=12,
 *                     resp_scan_status=13, cmd_scan_result=14, resp_scan_result=15 }
 *   msg: CmdScanStart 0 · RespScanStart 1 · CmdScanStatus 2 · RespScanStatus 3 · CmdScanResult 4 · RespScanResult 5
 *   CmdScanStart { blocking=1, passive=2, group_channels=3, period_ms=4 }
 *   RespScanStatus { scan_finished=1, result_count=2 }   CmdScanResult { start_index=1, count=2 }
 *   RespScanResult { repeated WiFiScanResult entries=1 } WiFiScanResult { ssid=1, channel=2, rssi=3, bssid=4, auth=5 }
 * WiFiConfigPayload { msg=1, cmd_get_status=10, resp_get_status=11, cmd_set_config=12, resp_set_config=13,
 *                     cmd_apply_config=14, resp_apply_config=15 }
 *   msg: CmdGetStatus 0 · RespGetStatus 1 · CmdSetConfig 2 · RespSetConfig 3 · CmdApplyConfig 4 · RespApplyConfig 5
 *   CmdSetConfig { ssid=1, passphrase=2, bssid=3, channel=4 }  Resp* { status=1 } (0 = Success)
 *   RespGetStatus { status=1, sta_state=2, fail_reason=10, connected=11 }
 *     sta_state: Connected 0 · Connecting 1 · Disconnected 2 · ConnectionFailed 3
 *     fail_reason: AuthError 0 · NetworkNotFound 1      connected { ip4_addr=1, auth_mode=2, ssid=3 }
 */

/** One network the humidifier can see. [ssid] is empty for a hidden network. */
data class WifiAp(val ssid: String, val rssi: Int, val secured: Boolean)

/** A network saved on the phone. [hidden] = doesn't broadcast its name, so it is tried without being seen.
 *  [joinedAt] = last time the humidifier got on it (ms, 0 = never), to try the likeliest hidden one first. */
/** [at] = when it was last added or edited (for syncing between devices). */
data class SavedWifi(val ssid: String, val password: String, val hidden: Boolean, val joinedAt: Long = 0, val at: Long = 0)

/** Candidates for auto Wi-Fi, in order: saved networks seen by the humidifier (strongest first), then saved
 *  hidden networks (most recently joined first). Saved, not hidden and not seen = out of range: skipped. */
fun wifiCandidates(saved: List<SavedWifi>, seen: List<WifiAp>): List<SavedWifi> {
    val byName = saved.associateBy { it.ssid }
    val visible = seen.filter { it.ssid.isNotEmpty() }.sortedByDescending { it.rssi }.mapNotNull { byName[it.ssid] }
    val seenNames = visible.map { it.ssid }.toSet()
    val hidden = saved.filter { it.hidden && it.ssid !in seenNames }.sortedByDescending { it.joinedAt }
    return visible + hidden
}

/**
 * Status 5 (InternalError) from the provisioning endpoints. The humidifier takes Wi-Fi settings once per
 * start: after that it refuses new ones, and while it keeps retrying a network that is gone it can't scan
 * either (user 2026-12-06: was on hotspot 3911, turned it off, "Wi‑Fi 적용을 기기가 거절했어요 (5)").
 * A restart clears it.
 */
class WifiBusyException : Exception("가습기가 이전 Wi‑Fi에 연결하려는 중이라 새 설정을 받지 않아요")

/** Still refusing after prov-ctrl and ~10 s of retries: only the Wi-Fi reset on the device helps. */
class WifiStuckException : Exception("가습기가 이전 Wi‑Fi(지금 없음)에 계속 붙으려고 해서 새 Wi‑Fi를 받지 않아요. 가습기 양쪽 버튼을 2초 눌러 Wi‑Fi를 초기화한 뒤 넣어 주세요.")

sealed interface WifiStatus {
    data class Connected(val ssid: String, val ip: String) : WifiStatus
    data object Connecting : WifiStatus
    data object Disconnected : WifiStatus
    /** [wrongPassword] false = network not found. */
    data class Failed(val wrongPassword: Boolean) : WifiStatus
}

object WifiProv {
    private const val SCAN = "prov-scan"
    private const val CONFIG = "prov-config"
    private const val BUSY = 5L
    private const val CTRL = "prov-ctrl"

    /**
     * ESP-IDF wifi_ctrl.proto on "prov-ctrl": WiFiCtrlPayload {msg = 1; status = 2; cmd_ctrl_reset = 11;
     * cmd_ctrl_reprov = 13}. Reprov (3) = wifi_prov_mgr_reset_sm_state_for_reprovision (stops the station,
     * takes settings again); Reset (1) = reset_sm_state_on_failure (only after a failed attempt).
     * Returns the status (0 = done); a firmware without these answers with an error status.
     */
    enum class Ctrl(val msg: Int, val field: Int) { Reprov(3, 13), Reset(1, 11) }

    suspend fun ctrl(s: ProvCall, c: Ctrl): Long = with(Pb) {
        decode(s.call(CTRL, encode(1 to c.msg, c.field to ByteArray(0)))).num(2)
    }

    suspend fun scan(s: ProvCall): List<WifiAp> = with(Pb) {
        val start = decode(s.call(SCAN, encode(1 to 0, 10 to encode(1 to 1, 4 to 120))))
        if (start.num(2) == BUSY) throw WifiBusyException()
        if (start.num(2) != 0L) throw ProtocolException("Wi‑Fi 검색 시작 오류 ${start.num(2)}")
        var count = 0
        for (i in 0 until 30) { // blocking scan usually answers at once; otherwise poll up to ~6 s
            val st = decode(decode(s.call(SCAN, encode(1 to 2, 12 to ByteArray(0)))).bytes(13))
            count = st.num(2).toInt()
            if (st.num(1) != 0L) break
            delay(200)
        }
        val out = ArrayList<WifiAp>()
        var at = 0
        while (at < count) {
            val n = minOf(4, count - at)
            val r = decode(s.call(SCAN, encode(1 to 4, 14 to encode(1 to at, 2 to n))))
            for (e in decodeRepeated(r.bytes(15), 1)) {
                val f = decode(e)
                // A hidden network comes back with an empty name (only if the firmware reports hidden ones).
                out += WifiAp(String(f.bytes(1)).trim(), f.num(3).toInt(), f.num(5) != 0L)
            }
            at += n
        }
        // Same network from several APs: keep the strongest. Nameless (hidden) ones stay one per AP.
        val (named, hidden) = out.partition { it.ssid.isNotEmpty() }
        (named.groupBy { it.ssid }.map { (_, v) -> v.maxBy { it.rssi } } + hidden).sortedByDescending { it.rssi }
    }

    suspend fun status(s: ProvCall): WifiStatus = with(Pb) {
        val r = decode(decode(s.call(CONFIG, encode(1 to 0, 10 to ByteArray(0)))).bytes(11))
        when (r.num(2).toInt()) {
            0 -> decode(r.bytes(11)).let { WifiStatus.Connected(String(it.bytes(3)), String(it.bytes(1))) }
            1 -> WifiStatus.Connecting
            3 -> WifiStatus.Failed(wrongPassword = r[10] == null || r.num(10) == 0L)
            else -> WifiStatus.Disconnected
        }
    }

    /** Send the network and tell the device to use it. Follow with [status] to see how it went. */
    suspend fun join(s: ProvCall, ssid: String, password: String) = with(Pb) {
        val set = decode(decode(s.call(CONFIG, encode(1 to 2, 12 to encode(1 to ssid.toByteArray(), 2 to password.toByteArray())))).bytes(13))
        if (set.num(1) == BUSY) throw WifiBusyException()
        if (set.num(1) != 0L) throw ProtocolException("Wi‑Fi 설정을 기기가 거절했어요 (${set.num(1)})")
        val apply = decode(decode(s.call(CONFIG, encode(1 to 4, 14 to ByteArray(0)))).bytes(15))
        if (apply.num(1) == BUSY) throw WifiBusyException()
        if (apply.num(1) != 0L) throw ProtocolException("Wi‑Fi 적용을 기기가 거절했어요 (${apply.num(1)})")
    }

    /** Every value of a length-delimited field [no] (Pb.decode keeps only the last one). */
    fun decodeRepeated(b: ByteArray, no: Int): List<ByteArray> {
        val out = ArrayList<ByteArray>()
        var i = 0
        fun rv(): Long {
            var r = 0L; var sh = 0
            while (true) {
                val x = b[i++].toInt() and 0xff
                r = r or ((x and 0x7f).toLong() shl sh); sh += 7
                if (x and 0x80 == 0) return r
            }
        }
        while (i < b.size) {
            val key = rv()
            when ((key and 7).toInt()) {
                0 -> rv()
                2 -> { val n = rv().toInt(); if ((key ushr 3).toInt() == no) out += b.copyOfRange(i, i + n); i += n }
                1 -> i += 8
                5 -> i += 4
                else -> error("protobuf: bad wire type")
            }
        }
        return out
    }
}

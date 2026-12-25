package io.github.onemorething3d.pulsa

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/*
 * Remote control through ESP RainMaker (Vendict's private deployment), the same path the HA integration
 * uses (custom_components/vendict_pulsa/protocomm/cloud.py). The humidifier has no open
 * local port, so on Wi-Fi this is the only way in; it works from anywhere the phone has internet while
 * the humidifier is on Wi-Fi.
 *   POST /v1/login2 {"user_name","password"} | {"user_name","refreshtoken"} -> accesstoken (~1 h)
 *   GET  /v1/user/nodes?node_details=true          -> node list (config, status)
 *   GET  /v1/user/nodes/params?node_id=<id>         -> {"Humidifier":{...}}
 *   PUT  /v1/user/nodes/params?node_id=<id>         body {"Humidifier":{...}}
 *   GET  /v1/user/nodes/status?node_id=<id>         -> {"connectivity":{"connected":bool}}
 *   POST /v1/user/nodes/mapping/initiate {}         -> {"challenge","request_id"}   (AccountLink.kt)
 *   POST /v1/user/nodes/mapping/verify {"request_id","challenge_response","node_id"} -> {"status":"success"}
 * The access token goes in "Authorization" with no prefix.
 */

class CloudAuthException(msg: String) : Exception(msg)
class CloudOfflineException(msg: String) : Exception(msg)
class NoCloudException : Exception("클라우드 계정이 없어요. 설정에서 넣어 주세요")

/** What the controller needs from a link, whatever carries it (BLE session or cloud). */
interface PulsaChannel {
    suspend fun getParams(): JSONObject
    /** Values of another device/service of the node, e.g. "System" {"Reboot": true}. */
    suspend fun setService(name: String, values: Map<String, Any>)
    suspend fun setParams(values: Map<String, Any>) = setService(Endpoints.DEVICE, values)
}

data class CloudLogin(val user: String, val password: String)

/** The login saved by the settings screen (encrypted with [SecretBox]); null if none or unreadable. */
fun loadCloudLogin(prefs: android.content.SharedPreferences): CloudLogin? =
    SecretBox.open(prefs.getString(PulsaViewModel.KEY_CLOUD, null))?.let {
        runCatching { JSONObject(it).let { o -> CloudLogin(o.getString("u"), o.getString("p")) } }.getOrNull()
    }

data class CloudNode(val id: String, val name: String, val online: Boolean?, val firmware: String?)

private fun JSONObject.optionalText(key: String) =
    if (isNull(key)) null else optString(key).trim().takeIf { it.isNotEmpty() }

data class OtaUpdate(
    val available: Boolean, val version: String?, val jobId: String?, val fileSize: Long?, val streamId: String?,
) {
    companion object {
        fun parse(o: JSONObject) = OtaUpdate(
            o.getBoolean("ota_available"), o.optionalText("fw_version"), o.optionalText("ota_job_id"),
            o.optLong("file_size", -1).takeIf { it >= 0 }, o.optionalText("stream_id"),
        )
    }
}

data class OtaStatus(val status: String, val additionalInfo: String?, val timestamp: Long?) {
    companion object {
        fun parse(o: JSONObject) = OtaStatus(
            requireNotNull(o.optionalText("status")).lowercase(), o.optionalText("additional_info"),
            o.optLong("timestamp", -1).takeIf { it >= 0 },
        )
    }
}

class RainMakerClient(
    private val login: CloudLogin,
    private val base: String = DEFAULT_BASE,
    private val timeoutMs: Int = 10_000,
) {
    @Volatile private var access: String? = null
    @Volatile private var refresh: String? = null
    private val lock = Mutex()

    private class Resp(val code: Int, val body: String)

    private fun http(method: String, path: String, body: String?, token: String?): Resp {
        val c = URL(base.trimEnd('/') + "/v1" + path).openConnection() as HttpURLConnection
        try {
            c.requestMethod = method
            c.connectTimeout = timeoutMs; c.readTimeout = timeoutMs
            c.setRequestProperty("Content-Type", "application/json")
            if (token != null) c.setRequestProperty("Authorization", token)
            if (body != null) { c.doOutput = true; c.outputStream.use { it.write(body.toByteArray()) } }
            val code = c.responseCode
            val text = (if (code >= 400) c.errorStream else c.inputStream)?.bufferedReader()?.use { it.readText() } ?: ""
            return Resp(code, text)
        } finally {
            c.disconnect()
        }
    }

    private fun postLogin(body: JSONObject): JSONObject {
        val r = http("POST", "/login2", body.toString(), null)
        if (r.code in listOf(400, 401, 403, 404)) throw CloudAuthException("클라우드 로그인이 거부됐어요 (HTTP ${r.code})")
        if (r.code >= 400) throw java.io.IOException("클라우드 로그인 HTTP ${r.code}")
        val o = runCatching { JSONObject(r.body) }.getOrNull()
        if (o?.optString("accesstoken").isNullOrEmpty()) throw CloudAuthException("클라우드가 토큰을 주지 않았어요")
        return o!!
    }

    /** Refresh token first (cheap), then the password. [stale]: the token that failed (another call may
     *  have signed in meanwhile: then that one is used, no second login). */
    private suspend fun signIn(stale: String? = null) = lock.withLock {
        if (access != null && access != stale) return@withLock
        refresh?.let { rt ->
            try {
                access = postLogin(JSONObject().put("user_name", login.user).put("refreshtoken", rt)).getString("accesstoken")
                return@withLock
            } catch (e: CloudAuthException) {
                refresh = null
            }
        }
        val o = postLogin(JSONObject().put("user_name", login.user).put("password", login.password))
        access = o.getString("accesstoken")
        refresh = o.optString("refreshtoken").ifEmpty { null }
    }

    /** One API call; signs in when needed and once more if the token has expired. */
    private suspend fun call(method: String, path: String, body: String? = null): String = withContext(Dispatchers.IO) {
        if (access == null) signIn()
        val used = access
        var r = http(method, path, body, used)
        if (r.code == 401 || r.code == 403) {
            access = access.takeIf { it != used }
            signIn(used)
            r = http(method, path, body, access)
            if (r.code == 401 || r.code == 403) throw CloudAuthException("클라우드 인증 실패 (HTTP ${r.code})")
        }
        if (r.code >= 400) throw java.io.IOException("클라우드 $method ${path.substringBefore('?')} HTTP ${r.code}: ${r.body.take(120)}")
        r.body
    }

    private fun q(v: String) = URLEncoder.encode(v, "UTF-8")

    /** Nodes in the account that have a "Humidifier" device. */
    suspend fun humidifiers(): List<CloudNode> {
        val o = JSONObject(call("GET", "/user/nodes?node_details=true"))
        val arr = o.optJSONArray("node_details") ?: JSONArray()
        return (0 until arr.length()).mapNotNull { i ->
            val n = arr.getJSONObject(i)
            val devices = n.optJSONObject("config")?.optJSONArray("devices") ?: JSONArray()
            val has = (0 until devices.length()).any { devices.getJSONObject(it).optString("name") == Endpoints.DEVICE }
            if (!has && devices.length() > 0) return@mapNotNull null
            val name = n.optJSONObject("params")?.optJSONObject(Endpoints.DEVICE)?.optString("Name")?.takeIf { it.isNotBlank() } ?: "Humidifier"
            val online = n.optJSONObject("status")?.optJSONObject("connectivity")?.let { if (it.has("connected")) it.getBoolean("connected") else null }
            CloudNode(n.getString("id"), name, online, n.optJSONObject("config")?.optJSONObject("info")?.optionalText("fw_version"))
        }
    }

    suspend fun checkOta(node: String) =
        OtaUpdate.parse(JSONObject(call("GET", "/user/nodes/ota_update?node_id=${q(node)}")))

    suspend fun startOta(node: String, jobId: String) {
        val body = JSONObject().put("node_id", node).put("ota_job_id", jobId)
        val response = call("POST", "/user/nodes/ota_update", body.toString())
        if (response.isNotBlank()) {
            val status = JSONObject(response).optionalText("status")?.lowercase()
            if (status in setOf("failure", "failed", "error", "rejected")) throw java.io.IOException("OTA rejected")
        }
    }

    suspend fun otaStatus(node: String, jobId: String) = OtaStatus.parse(
        JSONObject(call("GET", "/user/nodes/ota_status?node_id=${q(node)}&ota_job_id=${q(jobId)}"))
    )

    suspend fun params(node: String): JSONObject = JSONObject(call("GET", "/user/nodes/params?node_id=${q(node)}").ifEmpty { "{}" })

    suspend fun setParams(node: String, values: Map<String, Any>, device: String = Endpoints.DEVICE) {
        call("PUT", "/user/nodes/params?node_id=${q(node)}", JSONObject().put(device, JSONObject(values)).toString())
    }

    /** Start linking a node to this account: (challenge, request id). Vendict's app sends an empty body. */
    suspend fun mappingInitiate(): Pair<String, String> {
        val o = JSONObject(call("POST", "/user/nodes/mapping/initiate", "{}").ifEmpty { "{}" })
        val ch = o.optString("challenge"); val id = o.optString("request_id")
        if (ch.isEmpty() || id.isEmpty()) throw java.io.IOException("계정 연결 시작 응답에 challenge/request_id가 없어요: ${o.toString().take(120)}")
        return ch to id
    }

    /** Finish linking with the humidifier's signature (lowercase hex). Throws unless the cloud says "success". */
    suspend fun mappingVerify(requestId: String, nodeId: String, signatureHex: String) {
        val body = JSONObject().put("request_id", requestId).put("challenge_response", signatureHex).put("node_id", nodeId)
        val o = JSONObject(call("POST", "/user/nodes/mapping/verify", body.toString()).ifEmpty { "{}" })
        if (!o.optString("status").equals("success", ignoreCase = true)) throw java.io.IOException("계정 연결 확인 실패: ${o.toString().take(120)}")
    }

    /** When the humidifier last came online (ms), or null if it is offline / the server doesn't say. */
    suspend fun onlineSince(node: String): Long? = runCatching {
        JSONObject(call("GET", "/user/nodes/status?node_id=${q(node)}")).optJSONObject("connectivity")
            ?.takeIf { it.optBoolean("connected", false) }?.optLong("timestamp", 0L)?.takeIf { it > 0 }
    }.getOrElse { if (it is CloudAuthException) throw it else null }

    /** null when the server doesn't say. */
    suspend fun online(node: String): Boolean? = runCatching {
        JSONObject(call("GET", "/user/nodes/status?node_id=${q(node)}")).optJSONObject("connectivity")
            ?.let { if (it.has("connected")) it.getBoolean("connected") else null }
    }.getOrElse { if (it is CloudAuthException) throw it else null }

    companion object {
        const val DEFAULT_BASE = "https://f51xcgb0l4.execute-api.ap-northeast-2.amazonaws.com/prod"
    }
}

/** The humidifier through the cloud. Reads also check that the humidifier itself is online. */
class CloudChannel(private val api: RainMakerClient, val node: String) : PulsaChannel {
    @Volatile private var onlineAt = 0L

    /** The online check is a second request: done at most every [ONLINE_CHECK_MS] while reads keep working
     *  (a poll every 3 s then costs one request, not two). A failed read checks again at once. */
    override suspend fun getParams(): JSONObject {
        val now = System.currentTimeMillis()
        if (now - onlineAt > ONLINE_CHECK_MS) {
            if (api.online(node) == false) { onlineAt = 0; DeviceNet.set(false); throw CloudOfflineException("가습기가 Wi‑Fi(인터넷)에 연결돼 있지 않아요") }
            onlineAt = now
        }
        return try { api.params(node) } catch (e: Exception) { onlineAt = 0; throw e }
    }

    companion object { const val ONLINE_CHECK_MS = 30_000L }
    override suspend fun setService(name: String, values: Map<String, Any>) = api.setParams(node, values, name)
}

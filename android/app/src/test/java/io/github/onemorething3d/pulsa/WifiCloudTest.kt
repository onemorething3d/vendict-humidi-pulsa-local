package io.github.onemorething3d.pulsa

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress

class WifiCloudTest {
    // ------------------------------------------------------------- Wi-Fi provisioning (demo device) --
    private suspend fun demoSession(): PulsaSession = PulsaSession(DemoDevice("pop"), "pop").also { it.handshake() }

    @Test fun wifiScanListsNetworksStrongestFirst() = runTest {
        val aps = WifiProv.scan(demoSession())
        assertEquals(listOf("Home_WiFi", "", "Cafe_Guest", "Office_2G"), aps.map { it.ssid }) // "" = hidden
        assertEquals(-48, aps[0].rssi)
        assertTrue(aps[0].secured); assertTrue(!aps[2].secured)
    }

    @Test fun wifiJoinHiddenByName() = runTest {
        val s = demoSession()
        WifiProv.join(s, "Home_Hidden", "demo1234")
        Thread.sleep(2600)
        assertEquals(WifiStatus.Connected("Home_Hidden", "10.0.0.44"), WifiProv.status(s))
    }

    @Test fun autoWifiOrder() {
        val saved = listOf(
            SavedWifi("Cafe_Guest", "", hidden = false),
            SavedWifi("Away_Visible", "x", hidden = false),           // not seen, not hidden -> skipped
            SavedWifi("Old_Hidden", "x", hidden = true, joinedAt = 10),
            SavedWifi("Home_WiFi", "x", hidden = false),
            SavedWifi("Home_Hidden", "x", hidden = true, joinedAt = 99),
            SavedWifi("Office_2G", "x", hidden = true),               // marked hidden but seen -> with the visible ones
        )
        val seen = listOf(WifiAp("Home_WiFi", -48, true), WifiAp("", -55, true), WifiAp("Cafe_Guest", -63, false), WifiAp("Office_2G", -71, true))
        assertEquals(
            listOf("Home_WiFi", "Cafe_Guest", "Office_2G", "Home_Hidden", "Old_Hidden"),
            wifiCandidates(saved, seen).map { it.ssid },
        )
        // Nothing seen at all (e.g. the firmware hides hidden networks entirely): only the hidden ones.
        assertEquals(listOf("Home_Hidden", "Old_Hidden", "Office_2G"), wifiCandidates(saved, emptyList()).map { it.ssid })
    }

    @Test fun wifiJoinRightPasswordConnects() = runTest {
        val s = demoSession()
        assertEquals(WifiStatus.Disconnected, WifiProv.status(s))
        WifiProv.join(s, "Home_WiFi", "demo1234")
        assertEquals(WifiStatus.Connecting, WifiProv.status(s))
        Thread.sleep(2600)
        assertEquals(WifiStatus.Connected("Home_WiFi", "10.0.0.44"), WifiProv.status(s))
    }

    @Test fun wifiJoinWrongPasswordOrMissingNetworkFails() = runTest {
        val s = demoSession()
        WifiProv.join(s, "Home_WiFi", "nope")
        Thread.sleep(2600)
        assertEquals(WifiStatus.Failed(wrongPassword = true), WifiProv.status(s))
        WifiProv.join(s, "Nowhere", "x")
        Thread.sleep(2600)
        assertEquals(WifiStatus.Failed(wrongPassword = false), WifiProv.status(s))
    }

    @Test fun repeatedFieldDecode() {
        val b = Pb.encode(1 to byteArrayOf(1)) + Pb.encode(2 to 5) + Pb.encode(1 to byteArrayOf(2, 3))
        val got = WifiProv.decodeRepeated(b, 1)
        assertEquals(2, got.size); assertTrue(got[1].contentEquals(byteArrayOf(2, 3)))
    }

    // ------------------------------------------------------------- RainMaker cloud (local fake server) --
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    private val calls = ArrayList<String>()
    private var tokenN = 0
    private var valid = ""
    private var online = true
    private val params = JSONObject("""{"Humidifier":{"Power":true,"Mist Level Left":70},"System":{"Reboot":false}}""")

    init {
        server.createContext("/prod/v1/") { ex ->
            val path = ex.requestURI.path.removePrefix("/prod/v1")
            val body = ex.requestBody.readBytes().decodeToString()
            calls += "${ex.requestMethod} $path"
            val auth = ex.requestHeaders.getFirst("Authorization")
            val (code, out) = when {
                path == "/login2" -> {
                    val o = JSONObject(body)
                    if (o.optString("password") == "pw" || o.optString("refreshtoken") == "rt") {
                        valid = "tok${++tokenN}"; 200 to JSONObject().put("accesstoken", valid).put("refreshtoken", "rt").toString()
                    } else 401 to "{}"
                }
                auth != valid -> 401 to """{"status":"failure"}"""
                path == "/user/nodes" -> 200 to """{"node_details":[{"id":"N1","config":{"info":{"fw_version":"1.0"},"devices":[{"name":"Humidifier"}]},
                    "params":{"Humidifier":{"Name":"거실"}},"status":{"connectivity":{"connected":true}}}]}"""
                path == "/user/nodes/mapping/initiate" -> 200 to """{"challenge":"c-123 é","request_id":"R1"}"""
                path == "/user/nodes/mapping/verify" -> {
                    val o = JSONObject(body)
                    // The signature the demo device gives: SHA-256 of the challenge's UTF-8 bytes, lowercase hex.
                    val want = java.security.MessageDigest.getInstance("SHA-256").digest("c-123 é".toByteArray())
                        .joinToString("") { "%02x".format(it.toInt() and 0xff) }
                    if (o.optString("request_id") == "R1" && o.optString("node_id") == DemoDevice.DEMO_NODE && o.optString("challenge_response") == want)
                        200 to """{"status":"success"}""" else 400 to """{"status":"failure","description":"bad response"}"""
                }
                path == "/user/nodes/ota_update" && ex.requestMethod == "GET" && ex.requestURI.rawQuery == "node_id=N1" ->
                    200 to """{"ota_available":true,"fw_version":"2.0","ota_job_id":"j+1","file_size":12345,"stream_id":"s1"}"""
                path == "/user/nodes/ota_update" && ex.requestMethod == "POST" -> {
                    val o = JSONObject(body)
                    if (o.optString("node_id") == "N1" && o.optString("ota_job_id") == "j+1")
                        200 to """{"status":"success"}""" else 400 to "{}"
                }
                path == "/user/nodes/ota_status" && ex.requestURI.rawQuery == "node_id=N1&ota_job_id=j%2B1" ->
                    200 to """{"status":"Downloading","additional_info":"25%","timestamp":1765000000000}"""
                path == "/user/nodes/status" -> 200 to """{"connectivity":{"connected":$online,"timestamp":1765000000000}}"""
                path == "/user/nodes/params" && ex.requestMethod == "GET" -> 200 to params.toString()
                path == "/user/nodes/params" -> {
                    val o = JSONObject(body)
                    for (dev in o.keys()) { val h = o.getJSONObject(dev); for (k in h.keys()) params.getJSONObject(dev).put(k, h.get(k)) }
                    200 to """{"status":"success"}"""
                }
                else -> 404 to "{}"
            }
            val bytes = out.toByteArray()
            ex.sendResponseHeaders(code, bytes.size.toLong()); ex.responseBody.use { it.write(bytes) }
        }
        server.start()
    }

    @After fun stop() = server.stop(0)

    private fun client(pw: String = "pw") = RainMakerClient(CloudLogin("me@x", pw), "http://127.0.0.1:${server.address.port}/prod")

    @Test fun otaCloudRequestsAndParsing() = runTest {
        val api = client()
        val update = api.checkOta("N1")
        assertEquals(OtaUpdate(true, "2.0", "j+1", 12345, "s1"), update)
        assertTrue("POST /user/nodes/ota_update" !in calls)
        api.startOta("N1", requireNotNull(update.jobId))
        assertEquals(OtaStatus("downloading", "25%", 1765000000000), api.otaStatus("N1", "j+1"))
    }

    @Test fun onlyOnlineNodeWithAvailableJobCanStart() {
        val state = OtaState(CloudNode("N1", "거실", true, "1.0"), OtaPhase.Checking)
        assertEquals(OtaPhase.Current, state.checked(OtaUpdate.parse(JSONObject("""{"ota_available":false}"""))).phase)
        val incomplete = OtaUpdate.parse(JSONObject("""{"ota_available":true,"ota_job_id":null}"""))
        assertTrue(!state.checked(incomplete).canStart)
        val ready = state.checked(incomplete.copy(jobId = "j"))
        assertTrue(ready.canStart)
        assertTrue(!ready.copy(node = ready.node?.copy(online = false)).canStart)
        assertTrue(!ready.copy(phase = OtaPhase.Interrupted).canStart)
    }

    @Test fun otaPollsUntilTerminalStatus() {
        val state = OtaState(CloudNode("N1", "거실", true, "1.0"), OtaPhase.Polling, OtaUpdate(true, "2.0", "j", null, null))
        fun report(value: String) = state.reported(OtaStatus.parse(JSONObject().put("status", value)))
        for (value in listOf("triggered", "in_progress", "downloading", "installing")) {
            assertTrue(report(value).busy && !report(value).canStart)
        }
        assertEquals(OtaPhase.Completed, report("success").phase)
        assertEquals("2.0", report("success").node?.firmware)
        assertEquals(OtaPhase.Failed, report("failed").phase)
        assertEquals("1.0", report("rejected").node?.firmware)
    }

    @Test fun cloudFindsHumidifierReadsAndWrites() = runTest {
        val api = client()
        assertEquals(listOf(CloudNode("N1", "거실", true, "1.0")), api.humidifiers())
        val ch = CloudChannel(api, "N1")
        ch.setParams(mapOf("Power" to false))
        assertEquals(false, ch.getParams().getJSONObject("Humidifier").getBoolean("Power"))
        assertEquals(1, calls.count { it == "POST /login2" }) // one login for all calls
    }

    @Test fun cloudSignsInAgainWhenTokenExpires() = runTest {
        val api = client()
        api.humidifiers()
        valid = "expired-on-server"
        api.params("N1")
        assertEquals(2, calls.count { it == "POST /login2" })
    }

    /** Reboot lives in the node's System service, not in the Humidifier device (node config, 2026-12-06). */
    @Test fun rebootGoesToSystemService() = runTest {
        val api = client()
        CloudChannel(api, "N1").setService("System", mapOf("Reboot" to true))
        assertEquals(true, params.getJSONObject("System").getBoolean("Reboot"))
        assertEquals(false, params.getJSONObject("Humidifier").has("Reboot"))
        assertEquals(1765000000000L, api.onlineSince("N1"))
        online = false
        assertEquals(null, api.onlineSince("N1"))
    }

    /** Account linking (AccountLink.kt): cloud challenge -> signed over BLE ("ch_resp") -> cloud verify. */
    @Test fun accountLinkInitiateSignVerify() = runTest {
        val api = client()
        val (challenge, req) = api.mappingInitiate()
        assertEquals("R1", req)
        val signed = ChResp.sign(demoSession(), challenge)
        assertEquals(DemoDevice.DEMO_NODE, signed.nodeId)
        assertEquals(64, signed.hex.length)
        api.mappingVerify(req, signed.nodeId, signed.hex)
        assertTrue(calls.contains("POST /user/nodes/mapping/initiate") && calls.contains("POST /user/nodes/mapping/verify"))
    }

    @Test(expected = java.io.IOException::class) fun accountLinkVerifyRejected() = runTest {
        val api = client()
        val (_, req) = api.mappingInitiate()
        api.mappingVerify(req, "OTHER", "00"); Unit
    }

    /** Byte layout of the request matches protobuf (msg/status 0 left out) and the reply's status is checked. */
    @Test fun chRespWireFormat() {
        val req = ChResp.request("ab")
        assertTrue(req.contentEquals(byteArrayOf(0x52, 4, 0x0a, 2, 'a'.code.toByte(), 'b'.code.toByte())))
        val ok = Pb.encode(1 to 1, 11 to Pb.encode(1 to byteArrayOf(1, 0xab.toByte()), 2 to "N9".toByteArray()))
        assertEquals("01ab", ChResp.parse(ok).hex)
        assertEquals("N9", ChResp.parse(ok).nodeId)
        val disabled = Pb.encode(1 to 1, 2 to 3)
        assertTrue(runCatching { ChResp.parse(disabled) }.exceptionOrNull() is DeviceRefusedException)
    }

    @Test(expected = CloudAuthException::class) fun cloudWrongPassword() = runTest { client("bad").humidifiers(); Unit }

    @Test(expected = CloudOfflineException::class) fun cloudOfflineHumidifier() = runTest {
        online = false
        CloudChannel(client(), "N1").getParams(); Unit
    }
}

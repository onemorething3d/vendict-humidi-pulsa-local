package io.github.onemorething3d.pulsa

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RelayTest {
    @Test fun framesRoundTripAtAnyMtu() {
        val msg = ("{\"ok\":true,\"data\":{\"Humidifier\":{" + (1..200).joinToString(",") { "\"K$it\":$it" } + "}}}").toByteArray()
        for (mtu in listOf(23, 185, 256, 515, 517)) {
            val fs = RelayProto.frames(msg, mtu)
            assertTrue(fs.size > 1)
            // Never over MTU - 3, and never over 512: Android refuses a longer notification (v2.43 bug).
            assertTrue(fs.all { it.size <= mtu - 3 && it.size <= 512 })
            val a = RelayProto.Assembler()
            fs.dropLast(1).forEach { assertNull(a.add(it)) }
            assertArrayEquals(msg, a.add(fs.last()))
        }
        // An empty message is one (last) frame.
        assertArrayEquals(ByteArray(0), RelayProto.Assembler().add(RelayProto.frames(ByteArray(0), 23).single()))
    }

    @Test fun macDependsOnNonce() {
        assertEquals(64, RelayProto.mac("a").length)
        assertTrue(RelayProto.mac("a") != RelayProto.mac("b"))
        assertEquals(RelayProto.mac("a"), RelayProto.mac("a"))
    }
}

class RelayHostTest {
    private class FakeDevice : PulsaChannel {
        val params = org.json.JSONObject().put("Power", true).put("Mist Level Left", 50)
        val sets = ArrayList<Pair<String, Map<String, Any>>>()
        override suspend fun getParams() = org.json.JSONObject().put(Endpoints.DEVICE, params)
        override suspend fun setService(name: String, values: Map<String, Any>) { sets += name to values; values.forEach { (k, v) -> params.put(k, v) } }
    }

    private fun ask(a: RelayHost.Auth, dev: FakeDevice, req: org.json.JSONObject) = kotlinx.coroutines.runBlocking {
        RelayHost.respond(a, req.toString().toByteArray(), HumidifierAccess { block -> block(dev) })
    }

    @Test fun loginThenReadAndWrite() {
        val dev = FakeDevice(); val a = RelayHost.Auth()
        // Nothing before login.
        assertEquals(false, ask(a, dev, org.json.JSONObject().put("op", "get")).getBoolean("ok"))
        // Wrong proof: refused.
        val n0 = ask(a, dev, org.json.JSONObject().put("op", "hello")).getString("nonce")
        assertEquals(false, ask(a, dev, org.json.JSONObject().put("op", "auth").put("mac", RelayProto.mac(n0 + "x"))).getBoolean("ok"))
        assertEquals(false, ask(a, dev, org.json.JSONObject().put("op", "get")).getBoolean("ok"))
        // Right proof.
        val n = ask(a, dev, org.json.JSONObject().put("op", "hello")).getString("nonce")
        assertEquals(true, ask(a, dev, org.json.JSONObject().put("op", "auth").put("mac", RelayProto.mac(n))).getBoolean("ok"))
        // The same nonce can't be used twice.
        assertEquals(false, ask(RelayHost.Auth().also { it.nonce = null }, dev, org.json.JSONObject().put("op", "auth").put("mac", RelayProto.mac(n))).getBoolean("ok"))
        val got = ask(a, dev, org.json.JSONObject().put("op", "get"))
        assertEquals(50, got.getJSONObject("data").getJSONObject(Endpoints.DEVICE).getInt("Mist Level Left"))
        val set = ask(a, dev, org.json.JSONObject().put("op", "set").put("svc", Endpoints.DEVICE).put("values", org.json.JSONObject().put("Mist Level Left", 70).put("Power", false)))
        assertEquals(true, set.getBoolean("ok"))
        assertEquals(Endpoints.DEVICE to mapOf<String, Any>("Mist Level Left" to 70, "Power" to false), dev.sets.single())
        // System service (reboot) passes through too.
        ask(a, dev, org.json.JSONObject().put("op", "set").put("svc", "System").put("values", org.json.JSONObject().put("Reboot", true)))
        assertEquals("System", dev.sets.last().first)
    }

    private class FakeProv : PulsaChannel, ProvCall {
        val calls = ArrayList<Pair<String, ByteArray>>()
        override suspend fun getParams() = org.json.JSONObject()
        override suspend fun setService(name: String, values: Map<String, Any>) {}
        override suspend fun call(name: String, plain: ByteArray): ByteArray { calls += name to plain; return plain.reversedArray() }
    }

    @Test fun wifiSetupPassesThroughOnlyItsEndpoints() = kotlinx.coroutines.runBlocking {
        val dev = FakeProv(); val a = RelayHost.Auth()
        val acc = HumidifierAccess { block -> block(dev) }
        fun req(ep: String) = org.json.JSONObject().put("op", "prov").put("ep", ep)
            .put("data", java.util.Base64.getEncoder().encodeToString(byteArrayOf(1, 2, 3))).toString().toByteArray()
        // Not logged in: nothing reaches the humidifier.
        assertEquals(false, RelayHost.respond(a, req("prov-scan"), acc).getBoolean("ok"))
        val n = RelayHost.respond(a, org.json.JSONObject().put("op", "hello").toString().toByteArray(), acc).getString("nonce")
        RelayHost.respond(a, org.json.JSONObject().put("op", "auth").put("mac", RelayProto.mac(n)).toString().toByteArray(), acc)
        for (ep in listOf("prov-scan", "prov-config", "prov-ctrl")) {
            val r = RelayHost.respond(a, req(ep), acc)
            assertEquals(true, r.getBoolean("ok"))
            assertArrayEquals(byteArrayOf(3, 2, 1), java.util.Base64.getDecoder().decode(r.getString("data")))
        }
        // Other endpoints (account link, session setup, params) are not for relayed phones.
        for (ep in listOf("ch_resp", "prov-session", "get_params", "")) assertEquals(false, RelayHost.respond(a, req(ep), acc).getBoolean("ok"))
        assertEquals(listOf("prov-scan", "prov-config", "prov-ctrl"), dev.calls.map { it.first })
    }
}

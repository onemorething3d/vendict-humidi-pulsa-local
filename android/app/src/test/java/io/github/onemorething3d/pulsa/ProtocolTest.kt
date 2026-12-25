package io.github.onemorething3d.pulsa

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader

class ProtocolTest {
    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }

    @Test fun x25519_rfc7748() {
        val out = X25519.scalarMult(
            hex("a546e36bf0527c9d3b16154b82465edd62144c0ac1fc5a18506a2244ba449ac4"),
            hex("e6db6867583030db3594c1a424b15f7c726624ec26b3353b10a903a6d0ab1c4c"),
        )
        assertEquals("c3da55379de9c6908e94ea4df28d084f32eccf03491c71f754b4075577a28552", out.hex())
    }

    @Test fun protobuf_matches_reference_encoding() {
        val pub = ByteArray(32) { 0xab.toByte() }
        val cmd0 = Pb.encode(2 to 1, 11 to Pb.encode(1 to 0, 20 to Pb.encode(1 to pub)))
        // same bytes as the generated python session_pb2 (checked 2026-12-06)
        assertEquals("10015a25a201220a20" + "ab".repeat(32), cmd0.hex())
        val d = Pb.decode(Pb.encode(1 to 300, 2 to byteArrayOf(1, 2)))
        assertEquals(300L, d[1]); assertTrue((d[2] as ByteArray).contentEquals(byteArrayOf(1, 2)))
    }

    /** Talks to web/test/fake_ble_device.py (independent device-side implementation). */
    private class FakeDevice(pop: String, dropOnBadPop: Boolean = false) : Transport, AutoCloseable {
        private val root = File(System.getProperty("user.dir")).parentFile.parentFile // android/app -> vendict-pulsa
        private val proc = ProcessBuilder(File(root, ".venv/bin/python").path, "-I", File(root, "web/test/fake_ble_device.py").path)
            .also { pb ->
                pb.environment()["FAKE_POP"] = pop
                if (dropOnBadPop) pb.environment()["FAKE_DROP_ON_BAD_POP"] = "1"
            }.redirectError(ProcessBuilder.Redirect.INHERIT).start()
        private val reader = BufferedReader(InputStreamReader(proc.inputStream))
        override suspend fun xfer(name: String, data: ByteArray): ByteArray {
            proc.outputStream.write((JSONObject().put("ep", name).put("hex", data.joinToString("") { "%02x".format(it) }).toString() + "\n").toByteArray())
            proc.outputStream.flush()
            val r = JSONObject(reader.readLine())
            if (r.has("err")) throw IllegalStateException("device: " + r.getString("err"))
            val h = r.getString("hex")
            return ByteArray(h.length / 2) { h.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
        }
        override fun close() { proc.destroy() }
    }

    @Test fun session_against_fake_device() = runBlocking {
        FakeDevice("abcd1234").use { dev ->
            val s = PulsaSession(dev, "abcd1234")
            s.handshake()
            val a = s.getParams().getJSONObject("Humidifier")
            assertEquals(450, a.getString("Status").length) // 3 fragments
            assertEquals(false, a.getBoolean("Power"))
            s.setParams(mapOf("Power" to true, "Mist Level Left" to 70))
            val b = s.getParams().getJSONObject("Humidifier")
            assertEquals(true, b.getBoolean("Power")); assertEquals(70, b.getInt("Mist Level Left"))
            repeat(5) { s.setParams(mapOf("Light Mode" to if (it % 2 == 1) "Pulse" else "Off")) }
            assertEquals("Off", s.getParams().getJSONObject("Humidifier").getString("Light Mode"))
        }
    }

    @Test fun wrong_pop_when_device_drops_without_reply() = runBlocking {
        FakeDevice("abcd1234", dropOnBadPop = true).use { dev ->
            try { PulsaSession(dev, "wrongpop").handshake(); fail("should reject") } catch (e: AuthException) { /* ok */ }
        }
    }

    @Test fun wrong_pop_with_status_reply() = runBlocking {
        FakeDevice("abcd1234").use { dev ->
            try { PulsaSession(dev, "wrongpop").handshake(); fail("should reject") } catch (e: AuthException) { /* ok */ }
        }
    }
}

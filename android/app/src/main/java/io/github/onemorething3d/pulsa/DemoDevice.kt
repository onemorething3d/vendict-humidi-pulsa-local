package io.github.onemorething3d.pulsa

import kotlinx.coroutines.delay
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Device-side implementation of the same protocol, used for the in-app demo
 * (start with `adb shell am start -n io.github.onemorething3d.pulsa/.MainActivity --ez demo true`)
 * so the UI can be checked without a humidifier.
 */
class DemoDevice(private val pop: String) : Transport {
    private val rnd = SecureRandom()
    private var cipher: Cipher? = null
    private var devPub = ByteArray(0)
    private var cliPub = ByteArray(0)
    private val params = JSONObject(
        """{"Humidifier":{"Name":"Humidifier","Power":true,"Mist Preset":"Preset 1","Mist Channel":"Both",
        "Mist Level Left":70,"Mist Level Right":70,"Light Mode":"Solid","Brightness":60,"Solid Hue":205,
        "Solid Saturation":85,"UV Sterilize":false,"Battery Saver":false,"Battery":82,"Charging":true,
        "Water Low":false,"Preset 1 Use":true,"Preset 2 Use":true,"Preset 3 Use":true,"Preset 4 Use":false,
        "Pulse Color 1":0,"Pulse Color 1 Saturation":100,"Pulse Color 1 Use":true,
        "Pulse Color 2":120,"Pulse Color 2 Saturation":100,"Pulse Color 2 Use":true,
        "Pulse Color 3":240,"Pulse Color 3 Saturation":100,"Pulse Color 3 Use":false,
        "Status":"P1 #1[1110] 70,70%/Both L:Solid/60% S:H205S85 UV0 B4182mV"}}"""
    )

    override suspend fun xfer(name: String, data: ByteArray): ByteArray {
        delay(40)
        if (name == "prov-session") return session(data)
        val c = cipher ?: throw IllegalStateException("no session")
        val plain = c.update(data) ?: ByteArray(0)
        val out = when (name) {
            "get_params" -> with(Pb) {
                val off = decode(decode(plain).bytes(10)).num(2).toInt()
                val all = params.toString().toByteArray()
                val part = all.copyOfRange(off, minOf(all.size, off + 200))
                encode(1 to 1, 11 to encode(2 to encode(1 to off, 2 to part, 3 to all.size)))
            }
            "set_params" -> {
                val req = JSONObject(String(plain)).getJSONObject(Endpoints.DEVICE)
                val dev = params.getJSONObject(Endpoints.DEVICE)
                for (k in req.keys()) dev.put(k, req.get(k))
                """{"status":"success"}""".toByteArray()
            }
            "prov-scan" -> scan(plain)
            "prov-config" -> config(plain)
            "ch_resp" -> chResp(plain)
            else -> ByteArray(0)
        }
        return c.update(out) ?: ByteArray(0)
    }

    /** Account linking (AccountLink.kt): "signs" the challenge with SHA-256 (the real device uses its key). */
    private fun chResp(plain: ByteArray): ByteArray = with(Pb) {
        val m = decode(plain)
        val challenge = decode(m.bytes(10)).bytes(1)
        if (m.num(1) != 0L || challenge.isEmpty()) encode(1 to 1, 2 to 2) // InvalidParam
        else encode(1 to 1, 11 to encode(1 to MessageDigest.getInstance("SHA-256").digest(challenge), 2 to DEMO_NODE.toByteArray()))
    }

    // Wi-Fi provisioning: a few fake networks; the demo password is "demo1234" (open networks need none).
    // "Home_Hidden" doesn't broadcast its name: the scan shows it nameless, joining it by name works.
    private val aps = listOf(Triple("Home_WiFi", -48, true), Triple("", -55, true), Triple("Cafe_Guest", -63, false), Triple("Office_2G", -71, true))
    private val hiddenName = "Home_Hidden"
    private var wifiSsid: String? = null
    private var wifiPass = ""
    private var appliedAt = 0L

    private fun scan(plain: ByteArray): ByteArray = with(Pb) {
        val req = decode(plain)
        when (req.num(1).toInt()) {
            0 -> encode(1 to 1, 11 to ByteArray(0))
            2 -> encode(1 to 3, 13 to encode(1 to 1, 2 to aps.size))
            4 -> {
                val r = decode(req.bytes(14))
                val from = r.num(1).toInt(); val n = r.num(2).toInt()
                val out = java.io.ByteArrayOutputStream()
                for ((ssid, rssi, sec) in aps.drop(from).take(n)) {
                    val e = encode(1 to ssid.toByteArray(), 2 to 6, 3 to rssi, 5 to (if (sec) 3 else 0))
                    out.write(encode(1 to e))
                }
                encode(1 to 5, 15 to out.toByteArray())
            }
            else -> encode(1 to 1, 2 to 1)
        }
    }

    private fun config(plain: ByteArray): ByteArray = with(Pb) {
        val req = decode(plain)
        when (req.num(1).toInt()) {
            2 -> {
                val r = decode(req.bytes(12))
                wifiSsid = String(r.bytes(1)); wifiPass = String(r.bytes(2))
                encode(1 to 3, 13 to ByteArray(0))
            }
            4 -> { appliedAt = System.currentTimeMillis(); encode(1 to 5, 15 to ByteArray(0)) }
            else -> {
                val ssid = wifiSsid
                val ap = if (ssid == hiddenName) Triple(hiddenName, -55, true) else aps.firstOrNull { it.first == ssid && ssid.isNotEmpty() }
                val body = when {
                    ssid == null || appliedAt == 0L -> encode(2 to 2)
                    System.currentTimeMillis() - appliedAt < 2500 -> encode(2 to 1)
                    ap == null -> encode(2 to 3, 10 to 1)
                    ap.third && wifiPass != "demo1234" -> encode(2 to 3) // fail_reason AuthError = 0 (omitted)
                    else -> encode(2 to 0, 11 to encode(1 to "10.0.0.44".toByteArray(), 3 to ssid.toByteArray()))
                }
                encode(1 to 1, 11 to body)
            }
        }
    }

    private fun session(req: ByteArray): ByteArray = with(Pb) {
        val sec1 = decode(decode(req).bytes(11))
        if (sec1.num(1) == 0L) {
            cliPub = decode(sec1.bytes(20)).bytes(1)
            val priv = ByteArray(32).also(rnd::nextBytes)
            devPub = X25519.scalarMult(priv, X25519.BASE)
            var shared = X25519.scalarMult(priv, cliPub)
            val h = MessageDigest.getInstance("SHA-256").digest(pop.toByteArray())
            shared = ByteArray(32) { (shared[it].toInt() xor h[it].toInt()).toByte() }
            val iv = ByteArray(16).also(rnd::nextBytes)
            cipher = Cipher.getInstance("AES/CTR/NoPadding").apply {
                init(Cipher.ENCRYPT_MODE, SecretKeySpec(shared, "AES"), IvParameterSpec(iv))
            }
            encode(2 to 1, 11 to encode(1 to 1, 21 to encode(2 to devPub, 3 to iv)))
        } else {
            val c = cipher!!
            val got = c.update(decode(sec1.bytes(22)).bytes(2))
            if (!got.contentEquals(devPub)) throw IllegalStateException("Key mismatch")
            encode(2 to 1, 11 to encode(1 to 3, 23 to encode(3 to c.update(cliPub))))
        }
    }

    companion object { const val DEMO_NODE = "DEMO-NODE" }
}

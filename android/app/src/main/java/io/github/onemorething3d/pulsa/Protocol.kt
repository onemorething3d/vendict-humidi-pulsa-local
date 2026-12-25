package io.github.onemorething3d.pulsa

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/*
 * Vendict Pulsa (VDT-SH05) BLE protocol: ESP network-provisioning service with
 * RainMaker "prov local control" endpoints. Same logic as web/core.js.
 *   prov-session : protocomm security 1 (X25519 + SHA-256(PoP) XOR + AES-256-CTR)
 *   get_params   : protobuf CmdGetData, 200-byte fragments
 *   set_params   : raw JSON {"Humidifier":{...}} -> {"status":"success"}
 * Reference: esp-rainmaker esp_rmaker_prov_local_ctrl.c, esp-idf protocomm security1.c
 */

object Endpoints {
    const val SERVICE = "021a9004-0382-4aea-bff4-6b3f1c5adfb4"
    // Seen on the device (fw 2.0.4). Names are re-read from 0x2901 at connect; this is the fallback.
    val FALLBACK = mapOf(
        "prov-scan" to "021aff50-0382-4aea-bff4-6b3f1c5adfb4",
        "prov-session" to "021aff51-0382-4aea-bff4-6b3f1c5adfb4",
        "prov-config" to "021aff52-0382-4aea-bff4-6b3f1c5adfb4",
        "proto-ver" to "021aff53-0382-4aea-bff4-6b3f1c5adfb4",
        "get_params" to "021aff55-0382-4aea-bff4-6b3f1c5adfb4",
        "set_params" to "021aff56-0382-4aea-bff4-6b3f1c5adfb4",
        "get_config" to "021aff57-0382-4aea-bff4-6b3f1c5adfb4",
        "prov-ctrl" to "021aff4f-0382-4aea-bff4-6b3f1c5adfb4",
        "ch_resp" to "021aff54-0382-4aea-bff4-6b3f1c5adfb4",
    )
    const val NAME_PREFIX = "VDT-SH05"
    const val DEVICE = "Humidifier"
}

/** Minimal protobuf: varint and length-delimited fields only. */
object Pb {
    fun varint(value: Long): ByteArray {
        val out = ByteArrayOutputStream()
        var v = value
        while (true) {
            val b = (v and 0x7f).toInt()
            v = v ushr 7
            if (v == 0L) { out.write(b); return out.toByteArray() }
            out.write(b or 0x80)
        }
    }

    /** Fields as (number, value): Int/Long -> varint (0 omitted, proto3), ByteArray -> bytes. */
    fun encode(vararg fields: Pair<Int, Any?>): ByteArray {
        val out = ByteArrayOutputStream()
        for ((no, v) in fields) {
            when (v) {
                null -> Unit
                is ByteArray -> { out.write(varint((no.toLong() shl 3) or 2)); out.write(varint(v.size.toLong())); out.write(v) }
                is Number -> if (v.toLong() != 0L) { out.write(varint(no.toLong() shl 3)); out.write(varint(v.toLong())) }
                else -> error("unsupported field type")
            }
        }
        return out.toByteArray()
    }

    /** Decode into number -> Long or ByteArray (last value wins). */
    fun decode(b: ByteArray): Map<Int, Any> {
        val out = HashMap<Int, Any>()
        var i = 0
        fun rv(): Long {
            var r = 0L; var s = 0
            while (true) {
                require(i < b.size) { "protobuf: truncated varint" }
                val x = b[i++].toInt() and 0xff
                r = r or ((x and 0x7f).toLong() shl s); s += 7
                if (x and 0x80 == 0) return r
            }
        }
        while (i < b.size) {
            val key = rv()
            val no = (key ushr 3).toInt()
            when ((key and 7).toInt()) {
                0 -> out[no] = rv()
                2 -> { val n = rv().toInt(); require(i + n <= b.size) { "protobuf: truncated field" }; out[no] = b.copyOfRange(i, i + n); i += n }
                1 -> i += 8
                5 -> i += 4
                else -> error("protobuf: bad wire type")
            }
        }
        return out
    }

    fun Map<Int, Any>.bytes(no: Int): ByteArray = (this[no] as? ByteArray) ?: ByteArray(0)
    fun Map<Int, Any>.num(no: Int): Long = (this[no] as? Long) ?: 0L
}

/** RFC 7748 X25519 (Montgomery ladder, BigInteger; one exchange per connection). */
object X25519 {
    private val P: BigInteger = BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19))
    private val A24 = BigInteger.valueOf(121665)
    val BASE = ByteArray(32).also { it[0] = 9 }

    private fun le(b: ByteArray) = BigInteger(1, b.reversedArray())
    private fun toLe(n: BigInteger): ByteArray {
        val be = n.toByteArray().let { if (it.size > 32) it.copyOfRange(it.size - 32, it.size) else it }
        val out = ByteArray(32)
        for (i in be.indices) out[i] = be[be.size - 1 - i]
        return out
    }

    fun scalarMult(scalar: ByteArray, u: ByteArray): ByteArray {
        val k = scalar.copyOf()
        k[0] = (k[0].toInt() and 248).toByte()
        k[31] = ((k[31].toInt() and 127) or 64).toByte()
        val kk = le(k)
        val x1 = le(u).and(BigInteger.ONE.shiftLeft(255).subtract(BigInteger.ONE))
        var x2 = BigInteger.ONE; var z2 = BigInteger.ZERO; var x3 = x1; var z3 = BigInteger.ONE
        var swap = 0
        for (t in 254 downTo 0) {
            val kt = if (kk.testBit(t)) 1 else 0
            swap = swap xor kt
            if (swap == 1) { var tmp = x2; x2 = x3; x3 = tmp; tmp = z2; z2 = z3; z3 = tmp }
            swap = kt
            val a = x2.add(z2).mod(P); val aa = a.multiply(a).mod(P)
            val b = x2.subtract(z2).mod(P); val bb = b.multiply(b).mod(P)
            val e = aa.subtract(bb).mod(P)
            val c = x3.add(z3).mod(P); val d = x3.subtract(z3).mod(P)
            val da = d.multiply(a).mod(P); val cb = c.multiply(b).mod(P)
            x3 = da.add(cb).pow(2).mod(P)
            z3 = x1.multiply(da.subtract(cb).pow(2)).mod(P)
            x2 = aa.multiply(bb).mod(P)
            z2 = e.multiply(aa.add(A24.multiply(e))).mod(P)
        }
        if (swap == 1) { x2 = x3; z2 = z3 }
        return toLe(x2.multiply(z2.modPow(P.subtract(BigInteger.valueOf(2)), P)).mod(P))
    }
}

class AuthException(msg: String) : Exception(msg)
class ProtocolException(msg: String) : Exception(msg)
/** The humidifier answered and said no (e.g. "only device params are writable over BLE"): the link is fine. */
class DeviceRefusedException(msg: String) : Exception(msg)

/** Write `data` to endpoint `name`, return what the device answers there. */
fun interface Transport { suspend fun xfer(name: String, data: ByteArray): ByteArray }

/** An encrypted request/response on one endpoint of the humidifier: a direct session, or a relay carrying it. */
interface ProvCall { suspend fun call(name: String, plain: ByteArray): ByteArray }

class PulsaSession(
    private val transport: Transport,
    private val pop: String,
    private val random: SecureRandom = SecureRandom(),
    private val log: (String) -> Unit = {},
) : PulsaChannel, ProvCall {
    // security1.c uses ONE CTR stream for the whole session and both directions.
    private var stream: Cipher? = null

    suspend fun handshake() {
        val priv = ByteArray(32).also(random::nextBytes)
        val pub = X25519.scalarMult(priv, X25519.BASE)
        with(Pb) {
            val cmd0 = encode(2 to 1, 11 to encode(1 to 0, 20 to encode(1 to pub)))
            val r0 = decode(transport.xfer("prov-session", cmd0))
            if (r0.num(2) != 1L) throw ProtocolException("기기가 sec1이 아닌 응답을 보냈어요")
            val s0 = decode(decode(r0.bytes(11)).bytes(21))
            if (s0.num(1) != 0L) throw ProtocolException("세션 응답0 오류 ${s0.num(1)}")
            val devPub = s0.bytes(2); val devRand = s0.bytes(3)
            if (devPub.size != 32 || devRand.size != 16) throw ProtocolException("세션 응답0 형식이 이상해요")
            var shared = X25519.scalarMult(priv, devPub)
            if (pop.isNotEmpty()) {
                val h = MessageDigest.getInstance("SHA-256").digest(pop.toByteArray())
                shared = ByteArray(32) { (shared[it].toInt() xor h[it].toInt()).toByte() }
            }
            val c = Cipher.getInstance("AES/CTR/NoPadding")
            c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(shared, "AES"), IvParameterSpec(devRand))
            val verify = c.update(devPub)
            val cmd1 = encode(2 to 1, 11 to encode(1 to 2, 22 to encode(2 to verify)))
            val raw1 = try {
                transport.xfer("prov-session", cmd1)
            } catch (e: Exception) {
                // fw 2.0.4 closes without a reply when the proof (from the PoP) does not match
                throw AuthException("기기가 PoP 확인 단계에서 거절했어요")
            }
            val s1 = decode(decode(decode(raw1).bytes(11)).bytes(23))
            if (s1.num(1) == 6L) throw AuthException("기기가 PoP를 거부했어요")
            if (s1.num(1) != 0L) throw ProtocolException("세션 응답1 오류 ${s1.num(1)}")
            val check = c.update(s1.bytes(3)) ?: ByteArray(0)
            if (!check.contentEquals(pub)) throw AuthException("기기 확인값이 맞지 않아요")
            stream = c
        }
        log("세션 연결됨 (sec1)")
    }

    private fun crypt(b: ByteArray): ByteArray =
        if (b.isEmpty()) b else (stream ?: throw ProtocolException("세션이 없어요")).update(b) ?: ByteArray(0)

    /** Encrypted request/response on any endpoint of this session (also Wi-Fi provisioning, [WifiProv]). */
    override suspend fun call(name: String, plain: ByteArray): ByteArray =
        crypt(transport.xfer(name, crypt(plain)))

    /** Read all params (fragmented). Returns the JSON object of the whole node. */
    override suspend fun getParams(): JSONObject {
        val all = ByteArrayOutputStream()
        var offset = 0L
        repeat(200) {
            val req = Pb.encode(1 to 0, 10 to Pb.encode(1 to 0, 2 to offset))
            val plain = call("get_params", req)
            if (plain.isNotEmpty() && plain[0] == '{'.code.toByte()) return JSONObject(String(plain)) // older fw
            with(Pb) {
                val resp = decode(decode(plain).bytes(11))
                if (resp.num(1) != 0L) throw ProtocolException("get_params 오류 ${resp.num(1)}")
                val buf = decode(resp.bytes(2))
                if (buf.num(1) != offset) throw ProtocolException("get_params 조각 위치가 어긋났어요")
                val part = buf.bytes(2)
                all.write(part)
                offset += part.size
                if (offset >= buf.num(3) || part.isEmpty()) return JSONObject(all.toString(Charsets.UTF_8.name()))
            }
        }
        throw ProtocolException("get_params 조각이 너무 많아요")
    }

    override suspend fun setService(name: String, values: Map<String, Any>) {
        val body = JSONObject().put(name, JSONObject(values)).toString().toByteArray()
        val text = String(call("set_params", body))
        if (text.contains("\"fail\"")) throw DeviceRefusedException("가습기가 거부: " + (runCatching { JSONObject(text).optString("description") }.getOrNull()?.ifEmpty { null } ?: text))
        if (!text.contains("success")) throw ProtocolException("set_params 응답: ${text.ifEmpty { "(빈 응답)" }}")
    }
}

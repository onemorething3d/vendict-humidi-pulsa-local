package io.github.onemorething3d.pulsa

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.ParcelUuid
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.coroutines.resume

/*
 * Bluetooth relay (v2.32). The humidifier takes one Bluetooth connection, and the tablet in the car keeps
 * it ("상시 블루투스 기록"). So the tablet also offers a small Bluetooth service of its own, and a phone
 * that can't see the humidifier connects to the tablet instead:
 *
 *     humidifier ──BLE── tablet (RelayHost, in BleKeepService) ──BLE── phone (RelayClient)
 *
 * No internet needed. One characteristic carries JSON messages both ways: the phone writes a request,
 * the tablet answers with notifications. Messages are cut into frames: byte 0 = 1 on the last frame.
 *   {"op":"hello"}                          -> {"ok":true,"nonce":"<hex>"}
 *   {"op":"auth","mac":"<hex>"}             -> {"ok":true}   HMAC-SHA256(key, nonce)
 *   {"op":"get"}                            -> {"ok":true,"data":{"Humidifier":{...}}}
 *   {"op":"set","svc":"Humidifier","values":{...}} -> {"ok":true}
 * The key comes from the build's sync secret, so only the owner's own app builds get in.
 *   {"op":"prov","ep":"prov-scan","data":"<base64>"} -> {"ok":true,"data":"<base64>"}  (v2.56: Wi-Fi setup;
 *     only prov-scan / prov-config / prov-ctrl, run on the tablet's own session with the humidifier)
 * Account linking (ch_resp) and "상태 다시 맞추기" are still Bluetooth straight to the humidifier only.
 */
object RelayProto {
    val SERVICE: UUID = UUID.fromString("6b9a1f30-5e2c-4c1d-9a51-70756c736101")
    val CHAR: UUID = UUID.fromString("6b9a1f30-5e2c-4c1d-9a51-70756c736102")
    val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    const val MAX_VALUE = 512

    val key: ByteArray by lazy {
        MessageDigest.getInstance("SHA-256").digest(("pulsa-relay|" + BuildConfig.SYNC_TOKEN.ifEmpty { BuildConfig.BLE_POP }).toByteArray())
    }

    fun mac(nonce: String): String {
        val m = Mac.getInstance("HmacSHA256"); m.init(SecretKeySpec(key, "HmacSHA256"))
        return m.doFinal(nonce.toByteArray()).joinToString("") { "%02x".format(it) }
    }

    fun frames(msg: ByteArray, mtu: Int): List<ByteArray> {
        // One frame = one ATT value: at most MTU - 3 bytes and never over 512 (Android refuses a longer
        // notification/write outright). MTU 517 gave 514-byte frames: short answers (hello, auth) went
        // through, the humidifier state did not, and the phone timed out ("중계 응답 시간 초과").
        val size = (minOf(mtu - 3, MAX_VALUE) - 1).coerceAtLeast(19)
        val parts = if (msg.isEmpty()) listOf(msg) else msg.toList().chunked(size).map { it.toByteArray() }
        return parts.mapIndexed { i, p -> byteArrayOf(if (i == parts.lastIndex) 1 else 0) + p }
    }

    /** Collects frames; returns the whole message when the last frame arrives. */
    class Assembler {
        private val buf = ByteArrayOutputStream()
        fun add(frame: ByteArray): ByteArray? {
            if (frame.isEmpty()) return null
            buf.write(frame, 1, frame.size - 1)
            if (frame[0].toInt() and 1 == 0) return null
            return buf.toByteArray().also { buf.reset() }
        }
    }

    /** The endpoints a relayed phone may reach: Wi-Fi provisioning only. */
    val PROV_ENDPOINTS = setOf("prov-scan", "prov-config", "prov-ctrl")

    fun toMap(o: JSONObject): Map<String, Any> = o.keys().asSequence().associateWith { o.get(it) }
}

/**
 * The one relay this app offers (any device, phone or tablet, while it holds the humidifier over
 * Bluetooth and "중계기 모드" is on). Started/stopped by whoever holds the link: the app, or
 * BleKeepService when the app is gone.
 *
 * v2.40: the GATT server is opened once, before connecting to the humidifier ([prepare]), and stays
 * open; on/off only starts/stops advertising. Opening it while the humidifier link was up broke that
 * link every time (the stack announces a changed service list to every connected device: the next
 * request failed with GATT 6, then 4, and the app had to reconnect — log of 2026-12-07 16:30/16:31).
 */
object RelayHosting {
    private var host: RelayHost? = null
    const val KEY_ON = "relay_host"

    fun enabled(ctx: Context) = ctx.getSharedPreferences("pulsa", Context.MODE_PRIVATE).getBoolean(KEY_ON, true)

    private var triedAt = 0L

    /** The server, opened now if it isn't (null: Bluetooth off / no permission). */
    private fun opened(ctx: Context, log: (String) -> Unit): RelayHost? {
        host?.let { if (it.isOpen) return it.also { h -> h.log = log }; it.close(); host = null }
        return runCatching { RelayHost(ctx.applicationContext, BleKeepService.anyAccess, log).takeIf { it.open() } }
            .onFailure { log("중계 못 켬: ${it.message}") }.getOrNull()
            ?.also { host = it }
    }

    /** Called right before connecting to the humidifier: have the server ready (not advertised yet). */
    @Synchronized fun prepare(ctx: Context) {
        if (enabled(ctx)) opened(ctx) {}
    }

    /**
     * Relay on/off (advertising). One that didn't come up (Bluetooth permission granted later,
     * advertiser busy) is tried again, at most every 30 s, by the next call — callers call this on every
     * reading. Off keeps the server open, so turning it on again never touches a live link.
     */
    @Synchronized fun update(ctx: Context, want: Boolean, @Suppress("UNUSED_PARAMETER") access: HumidifierAccess, log: (String) -> Unit = {}) {
        val h = host
        if (!want) { if (h != null && h.pause()) log("중계 꺼짐"); return }
        if (h != null && h.ok) return
        val now = System.currentTimeMillis()
        // Asked to advertise and not up yet: give it 30 s, then ask again.
        if (h != null && h.isOpen && h.wanted) { if (now - triedAt < 30_000) return; h.pause() }
        triedAt = now
        opened(ctx, log)?.advertise()
    }
}

/** Something that can reach the humidifier (the app's link, or the service's own). */
fun interface HumidifierAccess {
    suspend fun use(block: suspend (PulsaChannel) -> Any?): Any?
}

// ------------------------------------------------------------------------------------------ host --

/** The tablet's side: a GATT server + advertising; requests run on the humidifier through [access]. */
@SuppressLint("MissingPermission")
class RelayHost(private val ctx: Context, private val access: HumidifierAccess, @Volatile var log: (String) -> Unit = {}) {
    private val bm = ctx.getSystemService(BluetoothManager::class.java)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var server: BluetoothGattServer? = null
    private var ch: BluetoothGattCharacteristic? = null
    private val sendLock = Mutex()
    private var sent: CompletableDeferred<Int>? = null
    private val rnd = SecureRandom()

    private class Peer(val device: BluetoothDevice) {
        var mtu = 23
        val asm = RelayProto.Assembler()
        val auth = Auth()
        val queue = Channel<ByteArray>(Channel.UNLIMITED)
    }
    private val peers = HashMap<String, Peer>()
    /** MTU per link, seen before the phone's first request. */
    private val mtus = java.util.concurrent.ConcurrentHashMap<String, Int>()

    /** Up and advertising (others can find it). */
    @Volatile var ok = false; private set
    /** Advertising asked for (and not paused since). */
    @Volatile var wanted = false; private set
    val isOpen get() = server != null

    private val adCb = object : AdvertiseCallback() {
        override fun onStartSuccess(settingsInEffect: AdvertiseSettings?) { if (wanted) { ok = server != null; log("중계 켜짐") } }
        override fun onStartFailure(errorCode: Int) {
            if (errorCode == ADVERTISE_FAILED_ALREADY_STARTED) { ok = wanted && server != null; return }
            log("중계 알림 시작 실패 ($errorCode)")
        }
    }

    /** Open the GATT server (no advertising). False: Bluetooth off. */
    fun open(): Boolean {
        if (server != null) return true
        val adapter = bm.adapter ?: return false
        if (!adapter.isEnabled) return false
        val c = BluetoothGattCharacteristic(
            RelayProto.CHAR,
            BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_NOTIFY,
            BluetoothGattCharacteristic.PERMISSION_WRITE,
        )
        c.addDescriptor(BluetoothGattDescriptor(RelayProto.CCCD, BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE))
        val svc = BluetoothGattService(RelayProto.SERVICE, BluetoothGattService.SERVICE_TYPE_PRIMARY).apply { addCharacteristic(c) }
        val s = bm.openGattServer(ctx, cb) ?: return false
        s.addService(svc)
        server = s; ch = c
        return true
    }

    /** Start advertising (others can find this relay). */
    fun advertise() {
        if (server == null || wanted) return
        wanted = true
        val adv = bm.adapter?.bluetoothLeAdvertiser ?: return
        runCatching { adv.startAdvertising(
            AdvertiseSettings.Builder().setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_BALANCED)
                .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM).setConnectable(true).setTimeout(0).build(),
            AdvertiseData.Builder().addServiceUuid(ParcelUuid(RelayProto.SERVICE)).setIncludeDeviceName(false).build(),
            adCb,
        ) }.onFailure { log("중계 알림 못 켬: ${it.message}") } // e.g. no BLUETOOTH_ADVERTISE yet: tried again later
    }

    /** Stop advertising and let connected phones go; the server stays open. True: it was on. */
    fun pause(): Boolean {
        val was = wanted
        wanted = false; ok = false
        runCatching { bm.adapter?.bluetoothLeAdvertiser?.stopAdvertising(adCb) }
        val gone = synchronized(peers) { peers.values.toList().also { peers.clear() } }
        for (p in gone) { p.queue.close(); runCatching { server?.cancelConnection(p.device) } }
        return was
    }

    /** Close everything (server gone stale, e.g. Bluetooth was turned off). */
    fun close() {
        pause()
        runCatching { server?.close() }
        server = null; ch = null
        scope.cancel()
    }

    private val cb = object : BluetoothGattServerCallback() {
        // Every LE link of this device shows up here, our own link to the humidifier included: a phone
        // counts as connected only once it sends something (see onCharacteristicWriteRequest).
        override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
            if (newState != BluetoothProfile.STATE_CONNECTED) {
                mtus.remove(device.address)
                synchronized(peers) { peers.remove(device.address)?.queue?.close() }
            }
        }

        override fun onMtuChanged(device: BluetoothDevice, mtu: Int) { mtus[device.address] = mtu; synchronized(peers) { peers[device.address]?.mtu = mtu } }

        override fun onDescriptorWriteRequest(device: BluetoothDevice, requestId: Int, d: BluetoothGattDescriptor, prepared: Boolean, needed: Boolean, offset: Int, value: ByteArray?) {
            if (needed) server?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, null)
        }

        override fun onDescriptorReadRequest(device: BluetoothDevice, requestId: Int, offset: Int, d: BluetoothGattDescriptor) {
            server?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
        }

        override fun onCharacteristicWriteRequest(device: BluetoothDevice, requestId: Int, c: BluetoothGattCharacteristic, prepared: Boolean, needed: Boolean, offset: Int, value: ByteArray?) {
            if (needed) server?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, null)
            if (!wanted) return // paused: not taking requests
            val p = synchronized(peers) {
                peers[device.address] ?: Peer(device).also { n ->
                    n.mtu = mtus[device.address] ?: 23
                    peers[device.address] = n
                    scope.launch { for (msg in n.queue) handle(device, n, msg) }
                    log("중계: 기기 연결 ${device.address.takeLast(5)}")
                }
            }
            p.asm.add(value ?: return)?.let { p.queue.trySend(it) }
        }

        override fun onNotificationSent(device: BluetoothDevice, status: Int) { sent?.complete(status) }
    }

    private suspend fun handle(device: BluetoothDevice, p: Peer, raw: ByteArray) {
        val out = respond(p.auth, raw, access, rnd, log)
        send(device, p, out.toString().toByteArray())
    }

    /** One connected phone's login state. */
    class Auth { var nonce: String? = null; var authed = false }

    companion object {
        /** The answer to one request (pure apart from [access]; tested in RelayTest). */
        suspend fun respond(a: Auth, raw: ByteArray, access: HumidifierAccess, rnd: SecureRandom = SecureRandom(), log: (String) -> Unit = {}): JSONObject = try {
            val req = JSONObject(String(raw))
            when (req.optString("op")) {
                "hello" -> {
                    val n = ByteArray(16).also(rnd::nextBytes).joinToString("") { "%02x".format(it) }
                    a.nonce = n; a.authed = false
                    JSONObject().put("ok", true).put("nonce", n)
                }
                "auth" -> {
                    val n = a.nonce
                    a.authed = n != null && MessageDigest.isEqual(RelayProto.mac(n).toByteArray(), req.optString("mac").toByteArray())
                    a.nonce = null
                    if (a.authed) log("중계: 기기 인증됨")
                    JSONObject().put("ok", a.authed).apply { if (!a.authed) put("err", "인증 실패") }
                }
                "get" -> {
                    if (!a.authed) throw SecurityException("인증 필요")
                    val data = access.use { it.getParams() } as JSONObject
                    JSONObject().put("ok", true).put("data", data)
                }
                "set" -> {
                    if (!a.authed) throw SecurityException("인증 필요")
                    val values = RelayProto.toMap(req.getJSONObject("values"))
                    val svc = req.optString("svc", Endpoints.DEVICE)
                    access.use { it.setService(svc, values) }
                    log("중계: 변경 " + values.entries.joinToString { "${it.key} = ${it.value}" })
                    JSONObject().put("ok", true)
                }
                "prov" -> {
                    if (!a.authed) throw SecurityException("인증 필요")
                    val ep = req.optString("ep")
                    if (ep !in RelayProto.PROV_ENDPOINTS) throw SecurityException("허용되지 않은 요청")
                    val plain = java.util.Base64.getDecoder().decode(req.optString("data"))
                    val out = access.use { (it as? ProvCall ?: throw BleException("이 기기는 가습기와 직접 연결돼 있지 않아요")).call(ep, plain) } as ByteArray
                    JSONObject().put("ok", true).put("data", java.util.Base64.getEncoder().encodeToString(out))
                }
                else -> throw IllegalArgumentException("모르는 요청")
            }
        } catch (e: Exception) {
            log("중계: 요청 처리 실패 (" + (e.message ?: e.javaClass.simpleName) + ")")
            JSONObject().put("ok", false).put("err", e.message ?: e.javaClass.simpleName)
        }
    }

    private suspend fun send(device: BluetoothDevice, p: Peer, msg: ByteArray) = sendLock.withLock {
        val s = server ?: return@withLock
        val c = ch ?: return@withLock
        for (f in RelayProto.frames(msg, p.mtu)) {
            val d = CompletableDeferred<Int>(); sent = d
            val r = runCatching { s.notifyCharacteristicChanged(device, c, false, f) }
            if (r.getOrNull() != BluetoothStatusCodes.SUCCESS) {
                log("중계: 응답 보내기 실패 (" + (r.exceptionOrNull()?.message ?: "코드 ${r.getOrNull()}") + ", ${f.size}바이트)")
                return@withLock
            }
            runCatching { withTimeout(3_000) { d.await() } }.onFailure { log("중계: 응답 전송 확인 없음"); return@withLock }
        }
    }
}

// ---------------------------------------------------------------------------------------- client --

/** The phone's side: the humidifier through the tablet. Same interface as a direct or cloud link. */
@SuppressLint("MissingPermission")
class RelayClient(private val ctx: Context, private val log: (String) -> Unit, private val onDisconnected: () -> Unit) : PulsaChannel, ProvCall {
    private val adapter = ctx.getSystemService(BluetoothManager::class.java).adapter
    private var gatt: BluetoothGatt? = null
    private var ch: BluetoothGattCharacteristic? = null
    private var mtu = 23
    private val gattLock = Mutex()
    private val reqLock = Mutex()
    private var pending: CompletableDeferred<Any?>? = null
    private var connected: CompletableDeferred<Boolean>? = null
    private var asm = RelayProto.Assembler()
    private var inbox = Channel<ByteArray>(Channel.UNLIMITED)
    @Volatile var isConnected = false; private set

    /** Find a relay (a tablet keeping the humidifier) nearby. */
    suspend fun find(timeoutMs: Long): BluetoothDevice {
        val scanner = adapter?.bluetoothLeScanner ?: throw BleException("블루투스가 꺼져 있어요")
        return try {
            withTimeout(timeoutMs) {
                suspendCancellableCoroutine { cont ->
                    val cb = object : ScanCallback() {
                        override fun onScanResult(type: Int, r: ScanResult) {
                            if (cont.isActive) { scanner.stopScan(this); cont.resume(r.device) }
                        }
                        override fun onScanFailed(errorCode: Int) { if (cont.isActive) cont.cancel(BleException("스캔 실패 ($errorCode)")) }
                    }
                    val filter = ScanFilter.Builder().setServiceUuid(ParcelUuid(RelayProto.SERVICE)).build()
                    val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
                    try { scanner.startScan(listOf(filter), settings, cb) } catch (e: Exception) { cont.cancel(e) }
                    cont.invokeOnCancellation { runCatching { scanner.stopScan(cb) } }
                }
            }
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            throw BleException("중계 기기를 찾지 못했어요")
        }
    }

    suspend fun connect(device: BluetoothDevice) {
        close()
        inbox = Channel(Channel.UNLIMITED); asm = RelayProto.Assembler()
        val c = CompletableDeferred<Boolean>(); connected = c
        gatt = device.connectGatt(ctx, false, cb, BluetoothDevice.TRANSPORT_LE)
        try { withTimeout(15_000) { c.await() } } catch (e: kotlinx.coroutines.TimeoutCancellationException) { close(); throw BleException("중계 연결 시간 초과") }
        runCatching { op<Int>(5_000) { it.requestMtu(517) } }.onSuccess { mtu = it }
        op<Unit>(15_000) { it.discoverServices() }
        val chr = gatt?.getService(RelayProto.SERVICE)?.getCharacteristic(RelayProto.CHAR) ?: throw BleException("중계 서비스가 없어요")
        ch = chr
        gatt?.setCharacteristicNotification(chr, true)
        val d = chr.getDescriptor(RelayProto.CCCD) ?: throw BleException("중계 알림 설정이 없어요")
        op<Unit>(5_000) { it.writeDescriptor(d, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) == BluetoothStatusCodes.SUCCESS }
        val hello = request(JSONObject().put("op", "hello"))
        val ok = request(JSONObject().put("op", "auth").put("mac", RelayProto.mac(hello.getString("nonce"))))
        if (!ok.optBoolean("ok")) { close(); throw AuthException("중계 기기가 인증을 거부했어요") }
        log("중계 기기를 거쳐 연결됨")
    }

    override suspend fun getParams(): JSONObject = request(JSONObject().put("op", "get")).getJSONObject("data")

    override suspend fun setService(name: String, values: Map<String, Any>) {
        request(JSONObject().put("op", "set").put("svc", name).put("values", JSONObject(values)))
    }

    override suspend fun call(name: String, plain: ByteArray): ByteArray {
        val r = request(JSONObject().put("op", "prov").put("ep", name).put("data", java.util.Base64.getEncoder().encodeToString(plain)))
        return java.util.Base64.getDecoder().decode(r.getString("data"))
    }

    private suspend fun request(req: JSONObject): JSONObject = reqLock.withLock {
        val c = ch ?: throw BleException("중계에 연결돼 있지 않아요")
        while (inbox.tryReceive().isSuccess) { /* drop stale answers */ }
        for (f in RelayProto.frames(req.toString().toByteArray(), mtu)) {
            op<Unit>(5_000) { it.writeCharacteristic(c, f, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) == BluetoothStatusCodes.SUCCESS }
        }
        val raw = try { withTimeout(15_000) { inbox.receive() } } catch (e: kotlinx.coroutines.TimeoutCancellationException) { throw BleException("중계 응답 시간 초과") }
        val o = JSONObject(String(raw))
        if (!o.optBoolean("ok") && req.optString("op") != "auth") throw BleException("중계 기기: " + o.optString("err", "오류"))
        o
    }

    private suspend fun <T> op(timeoutMs: Long, start: (BluetoothGatt) -> Boolean): T = gattLock.withLock {
        val g = gatt ?: throw BleException("중계에 연결돼 있지 않아요")
        val d = CompletableDeferred<Any?>(); pending = d
        try {
            if (!start(g)) throw BleException("중계 요청 실패")
            @Suppress("UNCHECKED_CAST")
            withTimeout(timeoutMs) { d.await() } as T
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            throw BleException("중계 시간 초과")
        } finally { pending = null }
    }

    private val cb = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                isConnected = true; connected?.complete(true)
            } else {
                if (gatt != null && g !== gatt) { g.close(); return } // an old link closing late: not ours any more
                val was = isConnected
                isConnected = false
                connected?.completeExceptionally(BleException("중계 연결 실패 (status $status)"))
                pending?.completeExceptionally(BleException("중계 연결이 끊겼어요"))
                inbox.close()
                g.close()
                if (gatt === g) gatt = null
                if (was) onDisconnected()
            }
        }
        override fun onMtuChanged(g: BluetoothGatt, newMtu: Int, status: Int) { pending?.complete(newMtu) }
        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) { done(status) }
        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) { done(status) }
        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) { done(status) }
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            asm.add(value)?.let { inbox.trySend(it) }
        }
        private fun done(status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) pending?.complete(Unit) else pending?.completeExceptionally(BleException("중계 GATT 오류 $status"))
        }
    }

    fun close() {
        gatt?.let { runCatching { it.disconnect() }; runCatching { it.close() } }
        gatt = null; ch = null; isConnected = false
    }
}

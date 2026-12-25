package io.github.onemorething3d.pulsa

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import java.util.UUID
import kotlin.coroutines.resume

class BleException(msg: String) : Exception(msg)

/**
 * One GATT link to the humidifier. Android allows one GATT operation in flight,
 * so every operation goes through [op] (mutex + one pending result).
 * Permissions (BLUETOOTH_SCAN / CONNECT) are checked by the caller.
 */
@SuppressLint("MissingPermission")
class PulsaLink(private val ctx: Context, var log: (String) -> Unit, var onDisconnected: () -> Unit) : Transport {
    private val adapter = (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
    private var gatt: BluetoothGatt? = null
    private val chars = HashMap<String, BluetoothGattCharacteristic>()
    private val mutex = Mutex()
    private var pending: CompletableDeferred<Any?>? = null
    private var connected: CompletableDeferred<Boolean>? = null
    @Volatile var isConnected = false; private set
    var mtu = 23; private set

    val bluetoothOn: Boolean get() = adapter?.isEnabled == true

    /** Scan for the first VDT-SH05 advertiser. */
    suspend fun scan(timeoutMs: Long = 12_000): BluetoothDevice {
        val scanner = adapter?.bluetoothLeScanner ?: throw BleException("블루투스가 꺼져 있어요")
        return try {
            withTimeout(timeoutMs) {
                suspendCancellableCoroutine { cont ->
                    val cb = object : ScanCallback() {
                        override fun onScanResult(type: Int, r: ScanResult) {
                            val name = r.scanRecord?.deviceName ?: r.device.name ?: return
                            if (name.startsWith(Endpoints.NAME_PREFIX) && cont.isActive) {
                                scanner.stopScan(this)
                                log("찾음: $name (${r.rssi} dBm)")
                                cont.resume(r.device)
                            }
                        }
                        override fun onScanFailed(errorCode: Int) {
                            if (cont.isActive) cont.cancel(BleException("스캔 실패 ($errorCode)"))
                        }
                    }
                    // No filter: the advertisement may carry only the name (scan response), not the service UUID.
                    val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
                    try { scanner.startScan(null, settings, cb) } catch (e: Exception) { cont.cancel(e) }
                    cont.invokeOnCancellation { runCatching { scanner.stopScan(cb) } }
                }
            }
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            throw BleException("가습기를 찾지 못했어요. 가까이 있는지, 벤딕트 앱이 꺼져 있는지 확인해 주세요")
        }
    }

    /**
     * One scan for the humidifier itself or, if [relay], another device relaying it (Relay.kt).
     * Returns (device, isRelay). The humidifier wins: after seeing only a relay, keep looking 1.5 s more.
     */
    suspend fun scanEither(timeoutMs: Long, relay: Boolean): Pair<BluetoothDevice, Boolean> {
        val scanner = adapter?.bluetoothLeScanner ?: throw BleException("블루투스가 꺼져 있어요")
        val relayUuid = android.os.ParcelUuid(RelayProto.SERVICE)
        var relaySeen: BluetoothDevice? = null
        val found = kotlinx.coroutines.CompletableDeferred<Pair<BluetoothDevice, Boolean>>()
        val cb = object : ScanCallback() {
            override fun onScanResult(type: Int, r: ScanResult) {
                val name = r.scanRecord?.deviceName ?: r.device.name
                if (name != null && name.startsWith(Endpoints.NAME_PREFIX)) {
                    log("찾음: $name (${r.rssi} dBm)"); found.complete(r.device to false)
                } else if (relay && relaySeen == null && r.scanRecord?.serviceUuids?.contains(relayUuid) == true) {
                    log("중계 기기 찾음 (${r.rssi} dBm)"); relaySeen = r.device
                }
            }
            override fun onScanFailed(errorCode: Int) { found.completeExceptionally(BleException("스캔 실패 ($errorCode)")) }
        }
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        scanner.startScan(null, settings, cb)
        try {
            val end = System.currentTimeMillis() + timeoutMs
            var relayDeadline = Long.MAX_VALUE
            while (true) {
                if (found.isCompleted) return found.await()
                val now = System.currentTimeMillis()
                relaySeen?.let { r ->
                    if (relayDeadline == Long.MAX_VALUE) relayDeadline = now + 1_500
                    if (now >= relayDeadline) return r to true
                }
                if (now >= end) {
                    relaySeen?.let { return it to true }
                    throw BleException("가습기를 찾지 못했어요. 가까이 있는지, 벤딕트 앱이 꺼져 있는지 확인해 주세요")
                }
                kotlinx.coroutines.delay(100)
            }
        } finally {
            runCatching { scanner.stopScan(cb) }
        }
    }

    fun deviceFor(address: String): BluetoothDevice? = runCatching { adapter?.getRemoteDevice(address) }.getOrNull()

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                isConnected = true
                connected?.complete(true)
            } else {
                val was = isConnected
                isConnected = false
                connected?.completeExceptionally(BleException("연결 실패 (status $status)"))
                pending?.completeExceptionally(BleException("연결이 끊겼어요"))
                g.close()
                if (gatt === g) gatt = null
                if (was) onDisconnected()
            }
        }
        override fun onMtuChanged(g: BluetoothGatt, newMtu: Int, status: Int) { mtu = newMtu; pending?.complete(newMtu) }
        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) { done(status, Unit) }
        override fun onDescriptorRead(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int, value: ByteArray) { done(status, value) }
        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) { done(status, Unit) }
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray, status: Int) { done(status, value) }
        private fun done(status: Int, v: Any?) {
            if (status == BluetoothGatt.GATT_SUCCESS) pending?.complete(v)
            else pending?.completeExceptionally(BleException("GATT 오류 $status"))
        }
    }

    /** Run one GATT operation and wait for its callback. */
    private suspend fun <T> op(what: String, timeoutMs: Long = 10_000, start: (BluetoothGatt) -> Boolean): T = mutex.withLock {
        val g = gatt ?: throw BleException("연결돼 있지 않아요")
        val d = CompletableDeferred<Any?>()
        pending = d
        try {
            if (!start(g)) throw BleException("$what 요청 실패")
            @Suppress("UNCHECKED_CAST")
            withTimeout(timeoutMs) { d.await() } as T
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            throw BleException("$what 시간 초과")
        } finally {
            pending = null
        }
    }

    suspend fun connect(device: BluetoothDevice) {
        // The relay's GATT server must exist before this link does: opening it later breaks the link.
        runCatching { RelayHosting.prepare(ctx) }
        // The first connect of a fresh process (server just registered) often fails at once with
        // status 133; a second try a moment later goes through. One retry, for that fast failure only.
        for (attempt in 1..2) {
            close()
            val c = CompletableDeferred<Boolean>()
            connected = c
            val started = System.currentTimeMillis()
            gatt = device.connectGatt(ctx, false, callback, BluetoothDevice.TRANSPORT_LE)
            try {
                withTimeout(15_000) { c.await() }
                break
            } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
                close(); throw BleException("블루투스 연결 시간 초과")
            } catch (e: BleException) {
                close()
                if (attempt == 2 || System.currentTimeMillis() - started > 5_000) throw e
                log("다시 연결 시도 (${e.message})")
                kotlinx.coroutines.delay(800)
            }
        }
        log("블루투스 연결됨")
        runCatching { op<Int>("MTU 요청", 5_000) { it.requestMtu(517) } }
            .onSuccess { log("MTU $it") }.onFailure { log("MTU 요청 실패 (기본값으로 진행)") }
        op<Unit>("서비스 찾기", 15_000) { it.discoverServices() }
        val svc = gatt?.getService(UUID.fromString(Endpoints.SERVICE)) ?: throw BleException("가습기 서비스가 없어요")
        chars.clear()
        for (ch in svc.characteristics) {
            val desc = ch.getDescriptor(UUID.fromString("00002901-0000-1000-8000-00805f9b34fb")) ?: continue
            runCatching { op<ByteArray>("이름 읽기") { it.readDescriptor(desc) } }
                .onSuccess { chars[String(it)] = ch }
        }
        for ((name, uuid) in Endpoints.FALLBACK) if (name !in chars) svc.getCharacteristic(UUID.fromString(uuid))?.let { chars[name] = it }
        log("특성: ${chars.keys.sorted().joinToString()}")
        for (need in listOf("prov-session", "get_params", "set_params")) if (need !in chars) throw BleException("$need 특성이 없어요")
    }

    override suspend fun xfer(name: String, data: ByteArray): ByteArray {
        val ch = chars[name] ?: throw BleException("$name 특성이 없어요")
        op<Unit>("$name 쓰기") {
            it.writeCharacteristic(ch, data, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) == BluetoothGatt.GATT_SUCCESS
        }
        return op("$name 읽기") { it.readCharacteristic(ch) }
    }

    fun close() {
        gatt?.let { runCatching { it.disconnect() }; runCatching { it.close() } }
        gatt = null
        isConnected = false
        chars.clear()
    }
}

package io.github.onemorething3d.pulsa

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.os.IBinder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

/*
 * "상시 블루투스 기록" (v2.26): for the tablet that rides in the car with the humidifier, mostly offline.
 * A foreground service keeps the app's process alive and the humidifier on Bluetooth:
 *  - while the app's screen model is alive, it does the reading itself (PulsaViewModel polls every minute
 *    in the background, same link as on screen, so opening the app needs no reconnect);
 *  - when it is gone (app swiped away), this service opens its own link and reads once a minute;
 *  - whenever the device gets internet (hotspot), the battery log goes up / comes down at once
 *    (BatterySync) — readings are kept on the tablet until then (the humidifier itself keeps no history).
 * The humidifier takes one Bluetooth connection at a time, so other devices use the cloud meanwhile.
 */
class BleKeepService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var loop: Job? = null
    private var netCb: ConnectivityManager.NetworkCallback? = null
    private var syncedAt = 0L
    private var lastErr: String? = null

    /** A connection-log line from this service (only while the app is gone: it owns the log otherwise). */
    private var lastState: String? = null
    private fun logLine(line: String) { if (vmAlive == 0) runCatching { ConnLog.append(this, line) } }

    /** This service's own link to the humidifier (opened if needed). */
    private val access = HumidifierAccess { block ->
        lock.withLock {
            val s = session ?: open(getSharedPreferences("pulsa", Context.MODE_PRIVATE))
            try { block(s) } catch (e: Exception) { if (e !is kotlinx.coroutines.CancellationException) closeLocked(); throw e }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!enabled(this)) { stopSelf(); return START_NOT_STICKY }
        try {
            startForeground(NOTE_ID, note("가습기 배터리 기록 중"), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        } catch (e: Exception) {
            stopSelf(); return START_NOT_STICKY // e.g. Bluetooth permission gone
        }
        serviceAccess = access
        if (loop?.isActive != true) { loop = scope.launch { run() }; logLine("상시 기록 시작") }

        if (netCb == null) {
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) { scope.launch { delay(3_000); upload(force = true) } }
            }
            runCatching { getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(cb) }.onSuccess { netCb = cb }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        netCb?.let { cb -> runCatching { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(cb) } }
        serviceAccess = null
        if (vmAlive == 0) RelayHosting.update(this, false, anyAccess)
        scope.launch { release() }
        scope.cancel()
        super.onDestroy()
    }

    private suspend fun run() {
        val log = BatteryLog.get(this)
        val prefs = getSharedPreferences("pulsa", Context.MODE_PRIVATE)
        while (scope.isActive) {
            if (vmAlive > 0) {
                // The app reads; it takes over our link when it opens Bluetooth (handOver), so keep it until then.
            } else {
                lock.withLock {
                    runCatching {
                        val fresh = session == null
                        val s = session ?: open(prefs)
                        if (fresh) logLine("상시 기록: 블루투스 연결됨")
                        val dev = s.getParams().optJSONObject(Endpoints.DEVICE)
                        DeviceNet.checkBle(s)
                        val now = System.currentTimeMillis()
                        if (dev != null) DeviceState.line(dev.keys().asSequence().associateWith { k -> dev.get(k).takeUnless { it == JSONObject.NULL } })
                            ?.let { if (it != lastState) { lastState = it; logLine(it) } }
                        if (dev != null) log.record(now, DeviceNet.withWifi(dev.keys().asSequence().associateWith { k -> dev.get(k).takeUnless { it == JSONObject.NULL } }, now), src = "keep")
                        lastErr = null
                    }.onFailure { e ->
                        closeLocked()
                        // One line per kind of trouble, not one a minute while the humidifier is away.
                        val msg = e.message ?: e.javaClass.simpleName
                        if (msg != lastErr) { lastErr = msg; logLine("상시 기록: 연결 실패 ($msg)") }
                    }
                    // Holding it ourselves: offer the relay (the app does this while it lives).
                    RelayHosting.update(this, session != null && RelayHosting.enabled(this), anyAccess)
                }
            }
            upload(force = false)
            delay(READ_MS)
        }
    }

    private suspend fun open(prefs: android.content.SharedPreferences): PulsaSession {
        val pop = prefs.getString(PulsaViewModel.KEY_POP, null)?.takeIf { it.isNotEmpty() } ?: BuildConfig.BLE_POP
        val l = PulsaLink(this, {}) { scope.launch { lock.withLock { closeLocked() } } }
        if (!l.bluetoothOn) throw BleException("블루투스 꺼짐")
        val dev = prefs.getString(PulsaViewModel.KEY_DEVICE, null)?.let(l::deviceFor) ?: l.scan(12_000).also {
            prefs.edit().putString(PulsaViewModel.KEY_DEVICE, it.address).apply()
        }
        link = l
        l.connect(dev)
        return PulsaSession(l, pop).also { it.handshake(); session = it }
    }

    /** Every 10 min, or as soon as a network appears. */
    private suspend fun upload(force: Boolean) {
        val now = System.currentTimeMillis()
        if (!force && now - syncedAt < 10 * 60_000L) return
        val prefs = getSharedPreferences("pulsa", Context.MODE_PRIVATE)
        if (!prefs.getBoolean(PulsaViewModel.KEY_SYNC, true)) return
        syncedAt = now
        runCatching {
            val client = SyncClient(BuildConfig.SYNC_URL, BuildConfig.SYNC_TOKEN)
            val log = BatteryLog.get(this)
            BatterySync.exchange(client, log, prefs)
            log.dailyFitIfDue(prefs)
            BatterySync.syncPower(client, log, prefs)
            if (vmAlive == 0) ConnLog.flush(this@BleKeepService, client)
        }
    }

    private fun note(text: String): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "상시 블루투스 기록", NotificationManager.IMPORTANCE_MIN))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL).setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle(text).setContentIntent(open).setOngoing(true).build()
    }

    companion object {
        private const val CHANNEL = "ble_keep"
        private const val NOTE_ID = 7
        private const val READ_MS = 60_000L
        const val KEY_ON = "ble_keep"

        /** Screen models alive in this process (they own Bluetooth while they exist). */
        @Volatile var vmAlive = 0
        /** The live screen model's way to the humidifier (set while it exists). */
        @Volatile var vmAccess: HumidifierAccess? = null
        private val lock = Mutex()
        private var link: PulsaLink? = null
        private var session: PulsaSession? = null

        private fun closeLocked() { link?.close(); link = null; session = null }

        /** Set while the service runs. */
        @Volatile private var serviceAccess: HumidifierAccess? = null
        private val bg = CoroutineScope(SupervisorJob() + Dispatchers.Default)

        /**
         * The relay's way to the humidifier, whoever holds it right now: the service while it has its own
         * link, else the app's (switches over as the link is handed back and forth).
         */
        val anyAccess = HumidifierAccess { block ->
            val vm = vmAccess
            val svc = serviceAccess
            if (vm != null && (session == null || svc == null)) vm.use(block)
            else (svc ?: throw BleException("가습기 연결이 없어요")).use(block)
        }

        /** Let go of the humidifier so the app can connect. */
        suspend fun release() = lock.withLock { closeLocked() }

        /** The app opening Bluetooth: take our live link as it is (null: none, connect anew). */
        suspend fun handOver(): Pair<PulsaLink, PulsaSession>? = lock.withLock {
            val l = link; val s = session
            link = null; session = null
            if (l != null && s != null && l.isConnected) l to s else { l?.close(); null }
        }

        /** The app going away: keep its live link here (false: busy or already have one — the app closes it). */
        fun adopt(l: PulsaLink, s: PulsaSession): Boolean {
            if (!l.isConnected || !lock.tryLock()) return false
            try {
                if (session != null) return false
                l.log = {}
                l.onDisconnected = { bg.launch { lock.withLock { if (link === l) closeLocked() } } }
                link = l; session = s
                return true
            } finally { lock.unlock() }
        }

        fun enabled(ctx: Context) = ctx.getSharedPreferences("pulsa", Context.MODE_PRIVATE).getBoolean(KEY_ON, false)

        fun start(ctx: Context) {
            if (enabled(ctx)) runCatching { ctx.startForegroundService(Intent(ctx, BleKeepService::class.java)) }
        }

        fun stop(ctx: Context) { ctx.stopService(Intent(ctx, BleKeepService::class.java)) }
    }
}

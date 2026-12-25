package io.github.onemorething3d.pulsa

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import io.github.onemorething3d.pulsa.ui.PRESET_FIELDS
import org.json.JSONArray
import org.json.JSONObject
import io.github.onemorething3d.pulsa.ui.ColorStore
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class OtaPhase { Idle, Checking, Current, Available, Starting, Polling, Interrupted, Completed, Failed, Offline }

data class OtaState(
    val node: CloudNode? = null,
    val phase: OtaPhase = OtaPhase.Idle,
    val update: OtaUpdate? = null,
    val status: OtaStatus? = null,
    val error: String? = null,
) {
    val busy get() = phase == OtaPhase.Checking || phase == OtaPhase.Starting || phase == OtaPhase.Polling
    val canStart get() = phase == OtaPhase.Available && node?.online == true &&
        update?.available == true && !update.jobId.isNullOrBlank()

    fun checked(result: OtaUpdate) = when {
        !result.available -> copy(phase = OtaPhase.Current)
        result.jobId.isNullOrBlank() -> copy(phase = OtaPhase.Failed, update = result, error = "업데이트 정보가 불완전해요.")
        else -> copy(phase = OtaPhase.Available, update = result)
    }

    fun reported(result: OtaStatus): OtaState {
        val next = when (result.status) {
            "success", "successful", "completed", "succeeded" -> OtaPhase.Completed
            "failed", "failure", "error", "rejected", "cancelled", "canceled", "aborted", "timed_out",
            "rolled_back", "rollback", "expired" -> OtaPhase.Failed
            else -> OtaPhase.Polling // Also allow vendor-specific intermediate steps.
        }
        val current = if (next == OtaPhase.Completed) node?.copy(firmware = update?.version) else node
        return copy(node = current, phase = next, status = result)
    }
}

enum class Phase { Idle, Scanning, Connecting, Connected, Failed }

/** Why we are not connected, so the UI can offer the one action that fixes it. */
/** A named mist + light combination kept on the phone and sent as "App Preset". */
data class CustomMode(
    val id: Long, val name: String, val params: Map<String, Any>,
    /** Same on every device (sync key); [id] is only this device's handle for the UI. */
    val uid: String = java.util.UUID.randomUUID().toString(),
    /** Last edit time (ms), for sync: the newer edit wins. */
    val at: Long = 0,
)

enum class Problem { None, NoPermission, BluetoothOff, NotFound, Auth, CloudAuth, NoCloud, Offline, Other }

/** A saved network as the screen sees it (no password). */
data class WifiEntry(val ssid: String, val hidden: Boolean)

/** How the app is talking to the humidifier right now. */
enum class Via { Ble, Cloud }

/** Connection preference: "auto" = Bluetooth when it is near, else the cloud; "ble"; "cloud". */
object ConnMode {
    /** Bluetooth first, cloud when the humidifier isn't close. */
    const val AUTO = "auto"
    /** Cloud first, Bluetooth when the cloud can't reach it. */
    const val CLOUD_FIRST = "cloud_first"
    const val BLE = "ble"
    const val CLOUD = "cloud"
    fun first(mode: String) = if (mode == CLOUD || mode == CLOUD_FIRST) Via.Cloud else Via.Ble
    fun fallback(mode: String) = mode == AUTO || mode == CLOUD_FIRST
    fun of(first: Via, fallback: Boolean) = when (first) {
        Via.Ble -> if (fallback) AUTO else BLE
        Via.Cloud -> if (fallback) CLOUD_FIRST else CLOUD
    }
}

/** The "connect the humidifier to Wi-Fi" sheet. */
data class WifiUi(
    val scanning: Boolean = false,
    /** Named networks from the last scan (strongest first). */
    val aps: List<WifiAp> = emptyList(),
    /** Nameless (hidden) networks in the last scan, if the firmware reports them. */
    val hiddenNearby: Int = 0,
    val scanned: Boolean = false,
    /** Auto Wi-Fi is going through the saved networks. */
    val auto: Boolean = false,
    val joining: String? = null,
    val result: String? = null,
    val ok: Boolean = false,
    /** Asking first: the humidifier is on this network and its password isn't saved, so a failed
     *  switch couldn't be undone (it keeps only one network). */
    val needBack: String? = null,
)

data class UiState(
    val phase: Phase = Phase.Idle,
    val message: String? = null,
    val params: Map<String, Any?> = emptyMap(),
    val autoConnect: Boolean = true,
    val savedDevice: String? = null,
    val customPop: Boolean = false,
    val log: List<String> = emptyList(),
    val demo: Boolean = false,
    val problem: Problem = Problem.None,
    val permsOk: Boolean = false,
    val permBlocked: Boolean = false,
    val refreshing: Boolean = false,
    val toast: String? = null,
    val toastId: Long = 0,
    val linkMist: Boolean = true,
    val customModes: List<CustomMode> = emptyList(),
    val appliedModeId: Long? = null,
    /** "앱 모드": the 5th tile next to the 4 device presets, kept in the app (synced as a special mode). */
    val appMode: CustomMode? = null,
    /** The app mode is what the device runs now (with "Mist Preset" = "App Preset"). */
    val appModeOn: Boolean = false,
    /** Connected through another device's relay (shown as "중계"; no Wi-Fi setup that way). */
    val relay: Boolean = false,
    /** Use a tablet's relay when the humidifier can't be reached directly (설정 › 연결 방식). */
    val relayOk: Boolean = true,
    /** "중계기 모드": while connected over Bluetooth, let other devices reach the humidifier through this one. */
    val relayHost: Boolean = true,
    val switching: Boolean = false,
    val theme: String = "System",
    /** Sync with the owner's other devices (custom modes + own colours). */
    val syncAvailable: Boolean = false,
    val syncOn: Boolean = false,
    val syncAt: Long? = null,
    val syncError: String? = null,
    val syncing: Boolean = false,
    val via: Via? = null,
    val connMode: String = ConnMode.AUTO,
    /** Cloud login (RainMaker account) saved on this phone; only the user name is shown. */
    val cloudUser: String? = null,
    val ota: OtaState = OtaState(),
    val cloudChecking: Boolean = false,
    /** SSIDs saved on this phone (passwords stay in the view model, encrypted at rest). */
    val savedWifi: List<WifiEntry> = emptyList(),
    /** What the current connection attempt is trying (for the "connect over the cloud now" button). */
    val trying: Via? = null,
    /** The search under way is for a relay only ("중계 기기로 연결"). */
    val tryingRelay: Boolean = false,
    /** Turned on from here, and the humidifier still says "off, water low": its state is stuck (2026-12-07:
     *  misting while it reported P0 + Water Low from 08:11 until it was given Wi‑Fi at 19:38). Kept across
     *  restarts; while set, [params] shows the values the app sent on top of the frozen read ([DeviceStuck]). */
    val deviceStuck: Boolean = false,
    /** "상태 다시 맞추기" under way. */
    val resyncing: Boolean = false,
    /** "계정 연결 시험" under way. */
    val linking: Boolean = false,
    val autoWifi: Boolean = false,
    /** The humidifier said 0 % (not measured yet after a restart): [params] holds the last real reading. */
    val batteryStale: Boolean = false,
    val chargeProgress: ChargeProgress? = null,
    /** Saved Wi-Fi goes to the other devices, locked with a passphrase set on this device. */
    val wifiSyncOn: Boolean = false,
    val wifiSyncError: String? = null,
    /** What the humidifier says about its own Wi-Fi (read over Bluetooth), e.g. "Home_WiFi". */
    val deviceWifi: String? = null,
    val wifi: WifiUi = WifiUi(),
    /** Watts per part, refitted daily from the battery log. */
    val power: PowerModel = PowerModel(),
    /** Battery log screen contents (built when that screen opens). */
    val batteryReport: BatteryReport? = null,
    /** Log over the cloud every 15 min while the app is closed. */
    val bgLog: Boolean = true,
    /** This device keeps Bluetooth to the humidifier and logs every minute (BleKeepService). */
    val bleKeep: Boolean = false,
    /** The humidifier on Wi‑Fi, as last seen (null = not known lately). For the battery numbers. */
    val onWifi: Boolean? = null,
) {
    /** Time left / to full for the current settings (null without a battery reading). */
    val batteryEta get() = if (batteryStale) null
        else (if (onWifi != null) params + (BatteryModel.WIFI to onWifi) else params).let { p ->
            BatteryEstimate.of(p, power, charge = chargeProgress)
        }
    /**
     * On the charger and running: how long it would last if the charger came off now (user 2026-12-08).
     * null when not charging. (At 100 % the firmware stops saying "Charging" and whether the charger is still in
     * can't be told reliably, so from v2.61 the app doesn't guess: 100 % without "Charging" reads as off it.)
     */
    val unpluggedEta get() = if (batteryStale || params["Power"] != true || !bool("Charging")) null
        else (if (onWifi != null) params + (BatteryModel.WIFI to onWifi) else params).let { p ->
            BatteryEstimate.of(p + ("Charging" to false), power)
        }?.takeIf { it.minutes != null }
    /** Bluetooth permission is only needed when Bluetooth may be used. */
    /** The "중계 기기로 연결" buttons: not on a device that keeps the humidifier itself ("상시 블루투스 기록"). */
    val relayUsable get() = !bleKeep
    val canStart get() = permsOk || demo || connMode == ConnMode.CLOUD || (connMode != ConnMode.BLE && cloudUser != null)
    val connected get() = phase == Phase.Connected
    val busy get() = phase == Phase.Scanning || phase == Phase.Connecting
    val hasData get() = params.isNotEmpty()
    val name get() = str("Name")?.takeIf { it.isNotBlank() && it != "Humidifier" } ?: "펄사 가습기"
    /** Battery voltage from the firmware status line ("... B4182mV"), if present. */
    val batteryVolts get() = str("Status")?.let { Regex("B(\\d{4})mV").find(it)?.groupValues?.get(1)?.toIntOrNull() }?.div(1000f)
    fun bool(k: String) = params[k] as? Boolean ?: false
    fun int(k: String, def: Int = 0) = (params[k] as? Number)?.toInt() ?: def
    fun str(k: String) = params[k] as? String
}

class PulsaViewModel(app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("pulsa", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(
        UiState(
            autoConnect = prefs.getBoolean(KEY_AUTO, true),
            savedDevice = prefs.getString(KEY_DEVICE, null),
            customPop = !prefs.getString(KEY_POP, null).isNullOrEmpty(),
            linkMist = prefs.getBoolean(KEY_LINK, true),
            customModes = loadModes(prefs.getString(KEY_MODES, null)).filterNot { it.uid == APP_MODE_UID },
            appMode = loadModes(prefs.getString(KEY_MODES, null)).firstOrNull { it.uid == APP_MODE_UID },
            appModeOn = prefs.getBoolean(KEY_APP_MODE_ON, false),
            appliedModeId = prefs.getLong(KEY_APPLIED, -1).takeIf { it >= 0 },
            theme = prefs.getString(KEY_THEME, "System") ?: "System",
            syncAvailable = BuildConfig.SYNC_URL.isNotBlank() && BuildConfig.SYNC_TOKEN.isNotBlank(),
            syncOn = prefs.getBoolean(KEY_SYNC, true),
            wifiSyncOn = prefs.contains(KEY_WIFI_PASS),
            syncAt = prefs.getLong(KEY_SYNC_AT, 0).takeIf { it > 0 },
            connMode = prefs.getString(KEY_CONN, ConnMode.AUTO) ?: ConnMode.AUTO,
            autoWifi = prefs.getBoolean(KEY_AUTO_WIFI, false),
            power = PowerModel.decode(prefs.getString(BatteryLog.KEY_POWER_MODEL, null)),
            bgLog = prefs.getBoolean(KEY_BG_LOG, true),
            bleKeep = prefs.getBoolean(BleKeepService.KEY_ON, false),
            relayOk = prefs.getBoolean(KEY_RELAY_OK, true),
            relayHost = prefs.getBoolean(RelayHosting.KEY_ON, true),
            deviceStuck = prefs.getBoolean(KEY_STUCK, false),
        )
    )
    val state: StateFlow<UiState> = _state.asStateFlow()

    // Connection log: shown newest first; lines not yet on the sync server wait in logPending (kept in prefs
    // only until uploaded). The server keeps the history and both devices' lines.
    private val logLock = Any()
    private val logShown = ArrayList<LogEntry>()
    private val logPending = ArrayList<LogEntry>()
    private var logSince = 0L
    private var logFlushJob: Job? = null
    private val installId: String = prefs.getString(KEY_INSTALL, null) ?: java.util.UUID.randomUUID().toString().also {
        prefs.edit().putString(KEY_INSTALL, it).apply()
    }
    private val deviceLabel = if (app.resources.configuration.smallestScreenWidthDp >= 600) "태블릿" else "폰"

    /** The Bluetooth link; replaced by the background service's own when the app takes that one over. */
    private var link = PulsaLink(app, ::log) { onLinkLost(relayLost = false) }
    /** The humidifier through a tablet that keeps it (Relay.kt), when it can't be reached directly. */
    private val relayClient = RelayClient(app, ::log) { onLinkLost(relayLost = true) }
    private var transport: Transport = link
    /** The open link (BLE [PulsaSession] or [CloudChannel]); null = not connected. */
    private var session: PulsaChannel? = null
    private var cloudApi: RainMakerClient? = null
    private var cloudApiFor: CloudLogin? = null
    private var wifiChecked = false
    private var autoWifiAt = 0L
    /** One-shot override of the link to open next ([connectVia]). */
    private var forceVia: Via? = null
    /** Next open: a relay only (the "중계 기기로 연결" button), once. */
    private var forceRelay = false
    /** The coroutine that is opening a link now, so [connectVia] can stop it. */
    private var openingJob: Job? = null
    private val batteryLog = BatteryLog.get(app)
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val logIo = kotlinx.coroutines.Dispatchers.IO.limitedParallelism(1)
    private val ops = Mutex()
    private var pollJob: Job? = null
    private var reconnectJob: Job? = null
    private var foreground = false
    private var permissionsOk = false

    private var demoNoSync = false
    private val syncClient get() = if (demoNoSync) SyncClient("", "") else realSync
    private val realSync = SyncClient(BuildConfig.SYNC_URL, BuildConfig.SYNC_TOKEN)
    private val syncLock = Mutex()
    private var syncJob: Job? = null
    private var syncAgain = false
    // The colour picker writes its list straight to prefs; push those edits too.
    private val prefsListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == ColorStore.KEY_SAVED_AT) scheduleSync()
    }

    init {
        BleKeepService.vmAlive++
        BleKeepService.vmAccess = HumidifierAccess { block -> relayAccess.use(block) } // (declared further down)
        runCatching {
            val a = JSONArray(prefs.getString(KEY_LOG_PENDING, "[]"))
            for (i in 0 until a.length()) a.getJSONObject(i).let { logPending += LogEntry(it.getLong("at"), installId, deviceLabel, it.getString("line")) }
            logShown += logPending.reversed()
        }
        // Modes saved before sync existed have no stored uid yet: give them one now, once.
        if (prefs.getString(KEY_MODES, null)?.contains("\"uid\"") == false && _state.value.customModes.isNotEmpty()) {
            storeModes(_state.value.customModes)
        }
        prefs.registerOnSharedPreferenceChangeListener(prefsListener)
        _state.update { it.copy(cloudUser = cloudLogin()?.user, savedWifi = loadWifi().map { w -> WifiEntry(w.ssid, w.hidden) }) }
    }

    private val pop get() = prefs.getString(KEY_POP, null)?.takeIf { it.isNotEmpty() } ?: BuildConfig.BLE_POP

    /** Demo (emulator / screenshots): a fake humidifier. It doesn't sync unless [sync], so test data stays off the server. */
    fun enableDemo(sync: Boolean = false) {
        if (_state.value.demo) return
        transport = DemoDevice(pop)
        demoNoSync = !sync
        _state.update { it.copy(demo = true, permsOk = true) }
        log("데모 모드")
    }

    // ------------------------------------------------------------ lifecycle --
    fun onForeground(permsOk: Boolean) {
        foreground = true
        permissionsOk = permsOk
        _state.update { it.copy(permsOk = permsOk || it.demo, permBlocked = if (permsOk) false else it.permBlocked) }
        syncNow()
        batteryDaily()
        if (_state.value.bleKeep && !_state.value.demo) BleKeepService.start(getApplication())
        if (session == null && (permsOk || canGoWithoutBle()) && _state.value.autoConnect) connect(auto = true)
        else if (session != null) refresh()
        startPoll()
    }

    /** Demo, cloud-only, or auto with a cloud login: no Bluetooth permission needed to connect. */
    fun canGoWithoutBle(): Boolean = _state.value.let {
        it.demo || it.connMode == ConnMode.CLOUD || (it.connMode != ConnMode.BLE && it.cloudUser != null)
    }

    fun onBackground() {
        foreground = false
        logFlushJob?.cancel()
        if (logPending.isNotEmpty() && _state.value.syncOn && syncClient.configured) viewModelScope.launch {
            runCatching { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { flushLogs() } }
        }
        if (_state.value.bleKeep && !_state.value.demo) return // keep reading in the background (startPoll)
        pollJob?.cancel()
        reconnectJob?.cancel()
    }

    fun onPermissions(ok: Boolean, blocked: Boolean) {
        permissionsOk = ok
        _state.update { it.copy(permsOk = ok, permBlocked = !ok && blocked) }
        if (ok && session == null && _state.value.autoConnect && foreground) connect(auto = true)
    }

    // -------------------------------------------------------------- actions --
    fun connect(auto: Boolean = false) {
        if (_state.value.busy) return
        viewModelScope.launch {
            try {
                withSession { readParams(it) }.let(::applyParams)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                fail(e, if (auto) "자동 연결에 실패했습니다" else null)
            }
        }
    }

    fun refresh(pulled: Boolean = false) {
        if (_state.value.busy) return
        if (pulled) _state.update { it.copy(refreshing = true) }
        viewModelScope.launch {
            runCatching { withSession { readParams(it) } }
                .onSuccess(::applyParams)
                .onFailure { if (it !is CancellationException) fail(it) }
            _state.update { it.copy(refreshing = false) }
        }
    }

    fun disconnect() {
        reconnectJob?.cancel()
        session = null
        link.close()
        relayClient.close()
        _state.update { it.copy(phase = Phase.Idle, message = null, problem = Problem.None, via = null, relay = false) }
        updateRelayHost()
        toast("연결을 끊었습니다.")
    }

    /** Optimistic write: show the new value now, roll back if the device refuses. */
    fun set(name: String, value: Any) = setMany(mapOf(name to value))

    // Rapid changes (slider drags, quick taps) are merged: one writer sends only the latest value of each
    // key, and reads that arrive meanwhile don't put an older value back on screen.
    private val pendingWrites = LinkedHashMap<String, Any>()
    private val touchedAt = HashMap<String, Long>()
    private var writer: Job? = null

    fun setMany(values: Map<String, Any>) {
        val now = System.currentTimeMillis()
        if (values["Power"] == true) powerOnAt = now
        if (_state.value.deviceStuck) setStuckSent(stuckSent + values)
        synchronized(pendingWrites) {
            pendingWrites.putAll(values)
            for (k in values.keys) touchedAt[k] = now
        }
        _state.update { it.copy(params = it.params + values) }
        if (writer?.isActive == true) return
        writer = viewModelScope.launch {
            while (true) {
                val batch = synchronized(pendingWrites) {
                    if (pendingWrites.isEmpty()) null else LinkedHashMap(pendingWrites).also { pendingWrites.clear() }
                } ?: break
                try {
                    withSession { it.setParams(batch) }
                    log("변경: " + batch.entries.joinToString { "${it.key} = ${it.value}" })
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Show what the device really has, unless the user has already changed it again.
                    synchronized(pendingWrites) { for (k in batch.keys) if (k !in pendingWrites) touchedAt.remove(k) }
                    if (stuckSent.keys.any { it in batch }) setStuckSent(stuckSent - batch.keys)
                    fail(e, "변경하지 못했습니다. 다시 시도해 주세요.")
                    runCatching { withSession { readParams(it) } }.onSuccess { applyParams(it) }
                }
            }
        }
    }

    /** Write values, then read everything back (switching a preset loads that slot's settings). */
    fun setAndReload(values: Map<String, Any>) {
        if (_state.value.deviceStuck) setStuckSent(stuckSent + values)
        _state.update { it.copy(params = it.params + values, switching = true) }
        viewModelScope.launch {
            try {
                withSession { it.setParams(values) }
                log("변경: " + values.entries.joinToString { "${it.key} = ${it.value}" })
                delay(400)
                writer?.join()
                synchronized(pendingWrites) { touchedAt.clear() }
                withSession { readParams(it) }.let { applyParams(it) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                fail(e, "변경하지 못했습니다. 다시 시도해 주세요.")
                runCatching { withSession { readParams(it) } }.onSuccess(::applyParams)
            } finally {
                _state.update { it.copy(switching = false) }
            }
        }
    }

    // ---------------------------------------------------------- custom modes --
    fun saveMode(id: Long?, name: String, params: Map<String, Any>): Long {
        val list = _state.value.customModes
        val newId = id ?: ((list.maxOfOrNull { it.id } ?: 0L) + 1)
        val now = System.currentTimeMillis()
        val next = if (id == null) list + CustomMode(newId, name, params, at = now)
        else list.map { if (it.id == id) it.copy(name = name, params = params, at = now) else it }
        storeModes(next)
        scheduleSync()
        return newId
    }

    fun deleteMode(id: Long) {
        _state.value.customModes.firstOrNull { it.id == id }?.let { m ->
            storeDeleted(loadDeleted() + (m.uid to System.currentTimeMillis()))
        }
        storeModes(_state.value.customModes.filterNot { it.id == id })
        scheduleSync()
        if (_state.value.appliedModeId == id) markApplied(null)
    }

    fun applyMode(id: Long) {
        val m = _state.value.customModes.firstOrNull { it.id == id } ?: return
        markApplied(id)
        setAppModeOn(false)
        setMany(mapOf("Mist Preset" to "App Preset") + m.params)
    }

    /** Live preview while editing a mode that is currently on the device. */
    fun sendLive(values: Map<String, Any>) = setMany(values)

    private fun markApplied(id: Long?) {
        prefs.edit().apply { if (id == null) remove(KEY_APPLIED) else putLong(KEY_APPLIED, id) }.apply()
        _state.update { it.copy(appliedModeId = id) }
    }

    /** [list] = custom modes; the app mode is stored and synced alongside them under [APP_MODE_UID]. */
    private fun storeModes(list: List<CustomMode>, app: CustomMode? = list.firstOrNull { it.uid == APP_MODE_UID } ?: _state.value.appMode) {
        val modes = list.filterNot { it.uid == APP_MODE_UID }
        val arr = JSONArray()
        for (m in modes + listOfNotNull(app)) arr.put(SyncMerge.modeJson(m).put("id", m.id))
        prefs.edit().putString(KEY_MODES, arr.toString()).apply()
        _state.update { it.copy(customModes = modes, appMode = app) }
    }

    // ------------------------------------------------------------- app mode --
    /** Switch the device to the app mode (first time: start from what it runs now). */
    fun applyAppMode() {
        val cur = _state.value
        val params = cur.appMode?.params ?: cur.params.filterKeys { it in PRESET_FIELDS }.filterValues { it != null }.mapValues { it.value!! }
        if (cur.appMode == null) storeModes(cur.customModes, CustomMode(APP_MODE_ID, "앱 모드", params, APP_MODE_UID, System.currentTimeMillis())).also { scheduleSync() }
        markApplied(null)
        setAppModeOn(true)
        setMany(mapOf("Mist Preset" to "App Preset") + params)
    }

    /** An edit made on screen while the app mode runs: keep it in the app mode too. */
    fun editAppMode(values: Map<String, Any>) {
        setMany(values)
        val m = _state.value.appMode ?: return
        val add = values.filterKeys { it in PRESET_FIELDS }
        if (add.isEmpty()) return
        storeModes(_state.value.customModes, m.copy(params = m.params + add, at = System.currentTimeMillis()))
        scheduleSync()
    }

    private fun setAppModeOn(on: Boolean) {
        prefs.edit().putBoolean(KEY_APP_MODE_ON, on).apply()
        _state.update { it.copy(appModeOn = on) }
    }

    fun toastMsg(msg: String) = toast(msg)

    // ------------------------------------------------------------------ sync --
    fun setSync(on: Boolean) {
        prefs.edit().putBoolean(KEY_SYNC, on).apply()
        _state.update { it.copy(syncOn = on, syncError = null) }
        if (on) syncNow()
    }

    /** Edits come in bursts (typing a name, dragging colours): wait a moment, then sync once. */
    private fun scheduleSync() {
        if (!_state.value.syncOn || !syncClient.configured) return
        syncJob?.cancel()
        syncJob = viewModelScope.launch { delay(1200); syncNow() }
    }

    fun syncNow() {
        if (!_state.value.syncOn || !syncClient.configured) return
        viewModelScope.launch {
            if (syncLock.isLocked) { syncAgain = true; return@launch }
            syncLock.withLock {
                do {
                    syncAgain = false
                    _state.update { it.copy(syncing = true) }
                    val r = runCatching {
                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { syncOnce(); batteryExchange(); flushLogs(); pullLogs() }
                    }
                    val now = System.currentTimeMillis()
                    r.onSuccess { prefs.edit().putLong(KEY_SYNC_AT, now).apply() }
                        .onFailure { if (it is CancellationException) throw it; log("동기화 실패: ${it.message}") }
                    _state.update {
                        it.copy(
                            syncing = false,
                            syncAt = if (r.isSuccess) now else it.syncAt,
                            syncError = r.exceptionOrNull()?.let { e -> if (e is java.io.IOException) "인터넷에 연결되지 않았습니다." else e.message },
                        )
                    }
                } while (syncAgain)
            }
        }
    }

    private var battExAt = 0L
    private var battExForce = false

    /** Battery log to/from the server: every 5 min at most (each read writes a line), or now when asked. */
    private fun batteryExchange() {
        val now = System.currentTimeMillis()
        if (_state.value.demo || (!battExForce && now - battExAt < 5 * 60_000L)) return
        battExForce = false; battExAt = now
        runCatching { BatterySync.exchange(syncClient, batteryLog, prefs) }
            .onFailure { log("배터리 기록 동기화 실패: ${it.message}") }
    }

    private fun syncBatteryNow() { battExForce = true; syncNow() }

    /** Pull, merge, apply locally, push if the server is behind; retried when another device saved first. */
    private fun syncOnce() {
        var (rev, data) = syncClient.get()
        repeat(4) {
            val remote = data?.let(SyncMerge::fromJson)
            val (wBlob, wAt) = wifiPart(remote)
            val local = localDoc().copy(wifi = wBlob, wifiAt = wAt, power = PowerSync.local(prefs))
            val m = SyncMerge.merge(local, remote)
            if (m.localChanged) applyDoc(m.doc)
            val p = m.doc.power
            if (p != null && p != local.power) {
                BatterySync.apply(prefs, batteryLog, local.power!!, p)
                _state.update { it.copy(power = p.model) }
                log("배터리 학습값: 다른 기기 것으로 맞춤 (${p.model.summary()})")
                battExForce = true
            }
            if (!m.pushNeeded) return
            try {
                syncClient.put(rev, SyncMerge.toJson(m.doc))
                if (wBlob != null && m.doc.wifiAt == wAt) prefs.edit().remove(KEY_WIFI_FORCE).apply()
                if (m.localChanged || m.pushNeeded) log("동기화: 커스텀 모드 ${m.doc.modes.size}개, 내 색상 ${m.doc.colors.size}개")
                return
            } catch (c: SyncConflict) {
                rev = c.rev; data = c.data
            }
        }
        throw IllegalStateException("동기화 충돌이 계속됩니다")
    }

    /**
     * This device's side of the Wi-Fi list for the sync: open the server's copy with our passphrase, merge
     * per network, keep the result here, and hand back a freshly locked copy when the server's is behind
     * (null = leave the server's as it is: no passphrase, wrong passphrase, or nothing new).
     */
    private fun wifiPart(remote: SyncDoc?): Pair<JSONObject?, Long> {
        val pass = wifiPass() ?: return null to 0L
        val force = prefs.getBoolean(KEY_WIFI_FORCE, false)
        val local = loadWifiBook()
        val remoteBook = if (force) null else try {
            remote?.wifi?.let { WifiBook.parse(WifiCrypt.open(it, pass)) }
        } catch (e: WrongPassphrase) {
            _state.update { it.copy(wifiSyncError = e.message) }
            return null to 0L
        }
        _state.update { it.copy(wifiSyncError = null) }
        val merged = if (remoteBook != null) WifiMerge.merge(local, remoteBook) else local
        if (!merged.sameAs(local)) {
            storeWifiBook(merged)
            log("Wi‑Fi 동기화: 다른 기기에서 ${merged.list.size}개로 맞춤")
        }
        if (remoteBook != null && merged.sameAs(remoteBook)) return null to 0L
        val salt = if (force) null else WifiCrypt.salt(remote?.wifi)
        return WifiCrypt.seal(merged.json().toString(), pass, salt) to maxOf(System.currentTimeMillis(), (remote?.wifiAt ?: 0) + 1)
    }

    private fun wifiPass(): String? = SecretBox.open(prefs.getString(KEY_WIFI_PASS, null))

    /** [pass] null = stop sharing Wi-Fi from this device (the server's copy stays for the others). */
    fun setWifiPass(pass: String?) {
        if (pass == null) prefs.edit().remove(KEY_WIFI_PASS).remove(KEY_WIFI_FORCE).apply()
        else prefs.edit().putString(KEY_WIFI_PASS, SecretBox.seal(pass)).apply()
        _state.update { it.copy(wifiSyncOn = pass != null, wifiSyncError = null) }
        log(if (pass == null) "Wi‑Fi 동기화 끔" else "Wi‑Fi 동기화 암호 설정")
        if (pass != null) syncNow()
    }

    /** Passphrase forgotten on the other devices: replace the server's list with this device's, under the current one. */
    fun resetWifiSync() {
        prefs.edit().putBoolean(KEY_WIFI_FORCE, true).apply()
        _state.update { it.copy(wifiSyncError = null) }
        log("Wi‑Fi 동기화: 이 기기 목록으로 새로 시작")
        syncNow()
    }

    private fun localDoc(): SyncDoc {
        val raw = prefs.getString(ColorStore.KEY_SAVED, null)
        val colors = if (raw == null) ColorStore.DEFAULT_SAVED else runCatching {
            val a = JSONArray(raw); (0 until a.length()).map { a.getJSONArray(it).let { c -> c.getInt(1) to c.getInt(2) } }
        }.getOrDefault(emptyList())
        return SyncDoc(_state.value.customModes + listOfNotNull(_state.value.appMode), loadDeleted(), colors, prefs.getLong(ColorStore.KEY_SAVED_AT, 0))
    }

    private fun applyDoc(d: SyncDoc) {
        storeDeleted(d.deleted)
        val before = _state.value.appMode
        storeModes(d.modes, d.modes.firstOrNull { it.uid == APP_MODE_UID } ?: before)
        // Changed on another device while it runs here: follow.
        val after = _state.value.appMode
        if (after != null && after.at != before?.at && _state.value.appModeOn && _state.value.connected &&
            _state.value.params["Mist Preset"] == "App Preset") setMany(after.params)
        if (_state.value.appliedModeId != null && d.modes.none { it.id == _state.value.appliedModeId }) markApplied(null)
        val local = localDoc()
        if (d.colorsAt != local.colorsAt) {
            prefs.edit()
                .putString(ColorStore.KEY_SAVED, JSONArray(d.colors.mapIndexed { i, (h, s) -> JSONArray(listOf(i + 1, h, s)) }).toString())
                .apply()
            // Separate write so our own listener doesn't see a "local edit" before the list is in place.
            prefs.unregisterOnSharedPreferenceChangeListener(prefsListener)
            prefs.edit().putLong(ColorStore.KEY_SAVED_AT, d.colorsAt).commit()
            prefs.registerOnSharedPreferenceChangeListener(prefsListener)
        }
    }

    private fun flushLogs() {
        val batch = synchronized(logLock) { logPending.take(300) }
        if (batch.isEmpty()) return
        syncClient.postLogs(batch)
        synchronized(logLock) { val sent = batch.toSet(); logPending.removeAll { it in sent }; savePending() }
    }

    private fun pullLogs() {
        val (got, last) = syncClient.getLogs(logSince)
        logSince = last
        if (got.isEmpty()) return
        synchronized(logLock) {
            val have = logShown.toHashSet()
            logShown += got.filter { it !in have }
            logShown.sortByDescending { it.at }
            while (logShown.size > LOG_SHOWN_MAX) logShown.removeAt(logShown.lastIndex)
        }
        publishLog()
    }

    /** Lines are batched: one upload a minute at most while the app is open (and one when it goes away). */
    private fun scheduleLogFlush() {
        if (logFlushJob?.isActive == true || !_state.value.syncOn || !syncClient.configured) return
        logFlushJob = viewModelScope.launch {
            delay(60_000)
            runCatching { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { flushLogs() } }
        }
    }

    private fun savePending() {
        prefs.edit().putString(KEY_LOG_PENDING, JSONArray(logPending.map { JSONObject().put("at", it.at).put("line", it.line) }).toString()).apply()
    }

    private fun publishLog() {
        val fmt = SimpleDateFormat("MM-dd HH:mm:ss", Locale.KOREA)
        val lines = synchronized(logLock) {
            logShown.map { e -> fmt.format(Date(e.at)) + (if (e.src == installId) "  " else " [${e.dev}]  ") + e.line }
        }
        _state.update { it.copy(log = lines) }
    }

    private fun loadDeleted(): Map<String, Long> = runCatching {
        val o = JSONObject(prefs.getString(KEY_DELETED, "{}") ?: "{}")
        o.keys().asSequence().associateWith { o.getLong(it) }
    }.getOrDefault(emptyMap())

    private fun storeDeleted(m: Map<String, Long>) {
        prefs.edit().putString(KEY_DELETED, JSONObject(m as Map<*, *>).toString()).apply()
    }

    fun setTheme(mode: String) {
        prefs.edit().putString(KEY_THEME, mode).apply()
        _state.update { it.copy(theme = mode) }
    }

    fun rename(name: String) {
        val n = name.trim().take(20)
        if (n.isNotEmpty()) set("Name", n)
    }

    /**
     * "상태 다시 맞추기" (v2.49, untried on a stuck humidifier): giving it Wi‑Fi cleared a stuck state at once
     * (2026-12-07 19:38), so try the step without a network: prov-ctrl Reprov (stops the station, waits for
     * new settings). Then read for 15 s: it worked only if the humidifier reports "on" or "water fine" again
     * (v2.50; v2.49 took any change of its status line for success). Side effect: it doesn't rejoin its saved
     * Wi‑Fi until it is given one ("자동 Wi‑Fi" does that when one is near).
     */
    fun resyncDevice() {
        if (_state.value.resyncing) return
        val s = session as? PulsaSession
        if (s == null) { toast("가습기에 블루투스로 직접 연결됐을 때만 할 수 있어요"); return }
        _state.update { it.copy(resyncing = true) }
        viewModelScope.launch {
            try {
                log("상태 다시 맞추기 전: " + (DeviceState.line(lastRaw) ?: "—"))
                val st = withBle { WifiProv.ctrl(it, WifiProv.Ctrl.Reprov) }
                log("상태 다시 맞추기: Wi‑Fi 다시 설정 명령 → 상태 $st")
                for (i in 0 until 10) {
                    delay(1_500)
                    val p = runCatching { withSession { readParams(it) } }.getOrNull() ?: continue
                    applyParams(p) // clears deviceStuck when the humidifier reports on / water fine
                    if (!_state.value.deviceStuck) break
                }
                log("상태 다시 맞추기 후: " + (DeviceState.line(lastRaw) ?: "—"))
                if (!_state.value.deviceStuck) {
                    log("상태 다시 맞추기: 풀림")
                    toast("가습기 상태가 다시 맞춰졌어요")
                } else {
                    log("상태 다시 맞추기: 그대로 — Wi‑Fi 연결 필요")
                    toast("안 풀렸어요. 가습기를 Wi‑Fi나 폰 핫스팟에 연결해 주세요")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("상태 다시 맞추기 실패: ${e.message}")
                toast("하지 못했어요: ${e.message}")
            } finally {
                _state.update { it.copy(resyncing = false) }
            }
        }
    }

    /**
     * "계정 연결 시험" (v2.55): link the humidifier to the cloud account the way the Vendict app does
     * (AccountLink.kt): cloud initiate -> challenge signed by the humidifier over Bluetooth ("ch_resp") ->
     * cloud verify. Needs a direct Bluetooth link and the cloud login. Sends no Wi-Fi and changes no setting;
     * every step goes to the connection log. Then checks that the node is listed in the account.
     */
    fun linkAccount() {
        if (_state.value.linking) return
        val s = session as? PulsaSession
        if (s == null) { toast("가습기에 블루투스로 직접 연결됐을 때만 할 수 있어요"); return }
        val login = cloudLogin()
        if (login == null) { toast("설정 › 연결 방식에서 클라우드 계정을 먼저 넣어 주세요"); return }
        _state.update { it.copy(linking = true) }
        viewModelScope.launch {
            try {
                val api = cloudClient(login)
                log("계정 연결 시험: 시작")
                val (challenge, requestId) = api.mappingInitiate()
                log("계정 연결 시험: 클라우드 챌린지 받음 (${challenge.length}자)")
                val signed = withBle { ChResp.sign(it, challenge) }
                log("계정 연결 시험: 가습기 서명 받음 (${signed.signature.size}바이트, 노드 ${signed.nodeId})")
                api.mappingVerify(requestId, signed.nodeId, signed.hex)
                log("계정 연결 시험: 클라우드 확인 성공")
                val listed = runCatching { api.humidifiers().any { it.id == signed.nodeId } }.getOrNull()
                log("계정 연결 시험: 계정 가습기 목록에 " + when (listed) { true -> "있음"; false -> "없음"; null -> "확인 못 함" })
                toast(if (listed == false) "확인은 성공했지만 계정 목록에는 아직 안 보여요" else "가습기를 계정에 연결했어요")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("계정 연결 시험 실패: ${e.javaClass.simpleName}: ${e.message}")
                toast("계정 연결 실패: ${e.message}")
            } finally {
                _state.update { it.copy(linking = false) }
            }
        }
    }

    /** "실제로 꺼져 있어요": it really is off (water low after all), so show what it reports again. */
    fun dismissStuck() {
        log("멈춤 표시 해제: 사용자가 실제로 꺼져 있다고 함")
        setStuck(false)
        refresh()
    }

    fun reboot() {
        // The firmware takes only device params over Bluetooth ("only device params are writable over
        // BLE", 2026-12-07): restart works through the cloud only.
        if (_state.value.via != Via.Cloud) { toast("가습기 다시 시작은 클라우드로 연결됐을 때만 돼요"); return }
        viewModelScope.launch {
            // "Reboot" belongs to the node's System service (node config), not to the Humidifier device:
            // until 2.20 this went to {"Humidifier":{"Reboot":true}} and did nothing.
            val r = runCatching { withSession { it.setService("System", mapOf("Reboot" to true)) } }
            r.onSuccess {
                log("가습기 다시 시작 요청")
                toast("가습기를 다시 시작합니다. 잠시 뒤 다시 연결합니다.")
            }.onFailure {
                if (it is CancellationException) throw it
                log("다시 시작 실패: ${it.message}")
                toast("다시 시작하지 못했어요: ${it.message}")
            }
        }
    }

    fun setLinkMist(on: Boolean) {
        prefs.edit().putBoolean(KEY_LINK, on).apply()
        _state.update { it.copy(linkMist = on) }
    }

    fun setAutoConnect(on: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO, on).apply()
        _state.update { it.copy(autoConnect = on) }
    }

    fun forgetDevice() {
        prefs.edit().remove(KEY_DEVICE).apply()
        _state.update { it.copy(savedDevice = null) }
        log("저장된 기기를 지웠어요")
    }

    fun setCustomPop(v: String?) {
        prefs.edit().apply { if (v.isNullOrBlank()) remove(KEY_POP) else putString(KEY_POP, v.trim()) }.apply()
        _state.update { it.copy(customPop = !v.isNullOrBlank()) }
        log(if (v.isNullOrBlank()) "기본 PoP 사용" else "PoP 직접 입력값 저장")
        disconnect()
    }

    // ----------------------------------------------------- remote (cloud) --
    private fun cloudLogin(): CloudLogin? = loadCloudLogin(prefs)

    // -------------------------------------------------------------- battery log --
    /** Daily refit (first open of the day) and the background logger on/off. */
    private fun batteryDaily() {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            runCatching { batteryLog.dailyFitIfDue(prefs) }.getOrNull()?.let { m ->
                _state.update { it.copy(power = m) }
                log("배터리 학습(하루): ${m.summary()} · 기록 ${"%.1f".format(m.hours)}시간")
                syncBatteryNow()
            }
        }
        BatteryWorker.schedule(getApplication(), _state.value.bgLog && _state.value.cloudUser != null && !_state.value.demo)
    }

    fun loadBatteryReport() {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val now = System.currentTimeMillis()
            val (exAt, upTo) = BatterySync.status(prefs)
            val r = BatteryReports.full(batteryLog.read(), _state.value.power, now, prefs.getLong(PowerSync.KEY_CLEARED, 0))
                .copy(hist = FitRecord.decodeList(prefs.getString(BatteryLog.KEY_FIT_HIST, null)), syncAt = exAt, upTo = upTo)
            _state.update { it.copy(batteryReport = r) }
        }
    }

    fun relearnBattery() {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val m = batteryLog.dailyFitIfDue(prefs, force = true) ?: return@launch
            _state.update { it.copy(power = m) }
            log("배터리 다시 학습: ${m.summary()}")
            toast("기록 ${"%.1f".format(m.hours)}시간으로 다시 학습했어요.")
            loadBatteryReport()
            syncBatteryNow()
        }
    }

    /** Back to the built-in starting values until the next learning, which again uses the whole log (v2.39). */
    fun resetBatteryModel() {
        val now = System.currentTimeMillis()
        prefs.edit().remove(BatteryLog.KEY_POWER_MODEL)
            .putLong(BatteryLog.KEY_LEARN_FROM, now).putLong(PowerSync.KEY_AT, now)
            .putString(BatteryLog.KEY_FIT_DAY, java.time.LocalDate.now().toString())
            .putInt(BatteryLog.KEY_FIT_METHOD, BatteryLog.FIT_METHOD).apply() // (else the v2.37 one-off refit undoes it)
        _state.update { it.copy(power = PowerModel()) }
        log("배터리 학습값을 처음 값으로 되돌림")
        toast("처음 값으로 되돌렸어요. 기록은 그대로 쌓이고, 다음 학습 때 전부 다시 써요.")
        loadBatteryReport()
        syncBatteryNow()
    }

    fun clearBatteryLog() {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val now = System.currentTimeMillis()
            batteryLog.clear()
            prefs.edit().remove(BatteryLog.KEY_POWER_MODEL).remove(BatteryLog.KEY_FIT_DAY).remove(BatteryLog.KEY_FIT_HIST)
                .putLong(PowerSync.KEY_CLEARED, now).putLong(PowerSync.KEY_AT, now).apply()
            _state.update { it.copy(power = PowerModel()) }
            // The server's copy too (the other devices drop theirs when they see "cleared").
            if (_state.value.syncOn) runCatching { BatterySync.clearServer(syncClient) }
                .onFailure { log("서버 배터리 기록 지우기 실패: ${it.message}") }
            log("배터리 기록을 지웠어요")
            loadBatteryReport()
            syncBatteryNow()
        }
    }

    fun setBgLog(on: Boolean) {
        prefs.edit().putBoolean(KEY_BG_LOG, on).apply()
        _state.update { it.copy(bgLog = on) }
        BatteryWorker.schedule(getApplication(), on && _state.value.cloudUser != null && !_state.value.demo)
    }

    fun setConnMode(mode: String) {
        prefs.edit().putString(KEY_CONN, mode).apply()
        _state.update { it.copy(connMode = mode) }
        log("연결 방식: " + when (mode) {
            ConnMode.BLE -> "블루투스만"; ConnMode.CLOUD -> "클라우드만"; ConnMode.CLOUD_FIRST -> "클라우드 먼저"; else -> "블루투스 먼저"
        })
        // Reconnect only if the current link is one the new setting doesn't allow.
        val via = _state.value.via
        val fits = via == null || via == ConnMode.first(mode) || ConnMode.fallback(mode)
        if (!fits && !_state.value.demo) connectVia(ConnMode.first(mode))
    }

    /**
     * Use [via] right now, once (the setting stays): stops a Bluetooth search that is under way, or swaps the
     * current link for the other kind.
     */
    fun connectVia(via: Via) {
        if (_state.value.demo) return
        if (_state.value.via == via && !_state.value.relay && session != null) return
        openingJob?.cancel()
        reconnectJob?.cancel()
        session = null
        link.close()
        relayClient.close() // (was left open when switching away from a relayed link)
        updateRelayHost()
        forceVia = via
        _state.update { it.copy(phase = Phase.Idle, via = null, trying = null) }
        log(if (via == Via.Cloud) "클라우드로 바로 연결" else "블루투스로 바로 연결")
        connect()
    }

    /** Go through a relay (another device holding the humidifier) right now, once; the setting stays. */
    fun connectRelay() {
        if (_state.value.demo) return
        if (_state.value.relay && session != null) return
        openingJob?.cancel()
        reconnectJob?.cancel()
        session = null
        link.close()
        relayClient.close()
        updateRelayHost()
        forceVia = null
        forceRelay = true
        _state.update { it.copy(phase = Phase.Idle, via = null, trying = null) }
        log("중계 기기로 바로 연결")
        connect()
    }

    private var otaJob: Job? = null

    fun checkOta() = runOta(start = false)
    fun startOta() = runOta(start = true)

    private fun runOta(start: Boolean) {
        val s = _state.value
        val previous = s.ota
        if (s.demo || s.cloudChecking || previous.busy || (start && !previous.canStart)) return
        val api = cloudClient(cloudLogin() ?: return)
        val saved = prefs.getString(KEY_CLOUD_NODE, null)
        val resume = previous.phase == OtaPhase.Interrupted
        fun show(value: OtaState) = _state.update { it.copy(ota = value) }
        otaJob = viewModelScope.launch {
            try {
                if (!start && !resume) {
                    show(OtaState(previous.node, OtaPhase.Checking))
                    val nodes = api.humidifiers()
                    val node = (if (saved == null) nodes.singleOrNull() else nodes.find { it.id == saved })
                        ?: throw CloudOfflineException("클라우드 계정에서 가습기를 확인해 주세요.")
                    val online = node.online ?: api.online(node.id)
                    val checking = OtaState(node.copy(online = online), OtaPhase.Checking)
                    show(checking)
                    if (online != true) throw CloudOfflineException("가습기의 Wi‑Fi 연결을 확인해 주세요.")
                    show(checking.checked(api.checkOta(node.id)))
                    return@launch
                }

                val node = requireNotNull(previous.node)
                val job = requireNotNull(previous.update?.jobId)
                if (start) {
                    show(previous.copy(phase = OtaPhase.Starting))
                    if (api.online(node.id) != true) throw CloudOfflineException("가습기의 Wi‑Fi 연결을 확인해 주세요.")
                    api.startOta(node.id, job)
                }
                var polling = previous.copy(phase = OtaPhase.Polling, error = null)
                show(polling)
                // A reboot can temporarily disconnect the device. Ask the cloud about the job throughout.
                repeat(180) {
                    delay(5_000)
                    polling = polling.reported(api.otaStatus(node.id, job))
                    show(polling)
                    if (!polling.busy) return@launch
                }
                show(polling.copy(phase = OtaPhase.Interrupted, error = "업데이트가 오래 걸리고 있어요. 상태를 다시 확인해 주세요."))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val ota = _state.value.ota
                val phase = when {
                    ota.phase == OtaPhase.Polling -> OtaPhase.Interrupted
                    e is CloudOfflineException -> OtaPhase.Offline
                    else -> OtaPhase.Failed
                }
                val message = when (e) {
                    is CloudAuthException -> "클라우드 계정을 다시 확인해 주세요."
                    is CloudOfflineException -> e.message
                    else -> "클라우드 요청에 실패했어요. 연결을 확인한 뒤 다시 시도해 주세요."
                }
                show(ota.copy(phase = phase, error = message))
            }
        }
    }

    /** Save the login only after the cloud accepts it and lists a humidifier; null/blank clears it. */
    fun setCloudLogin(user: String?, password: String?) {
        if (user.isNullOrBlank() || password.isNullOrEmpty()) {
            prefs.edit().remove(KEY_CLOUD).remove(KEY_CLOUD_NODE).apply()
            cloudApi = null; cloudApiFor = null
            if (session is CloudChannel) { session = null; _state.update { it.copy(phase = Phase.Idle, via = null) } }
            otaJob?.cancel()
            _state.update { it.copy(cloudUser = null, ota = OtaState()) }
            log("클라우드 계정을 지웠어요")
            BatteryWorker.schedule(getApplication(), false)
            return
        }
        val login = CloudLogin(user.trim(), password)
        _state.update { it.copy(cloudChecking = true) }
        viewModelScope.launch {
            try {
                val api = RainMakerClient(login)
                val list = api.humidifiers()
                val n = list.firstOrNull() ?: throw CloudOfflineException("이 계정에 가습기가 없어요")
                prefs.edit()
                    .putString(KEY_CLOUD, SecretBox.seal(JSONObject().put("u", login.user).put("p", login.password).toString()))
                    .putString(KEY_CLOUD_NODE, n.id)
                    .apply()
                cloudApi = api; cloudApiFor = login
                otaJob?.cancel()
                _state.update { it.copy(cloudUser = login.user, ota = OtaState(n)) }
                BatteryWorker.schedule(getApplication(), _state.value.bgLog)
                log("클라우드 계정 저장: 가습기 ${n.name}" + (if (n.online == false) " (지금 오프라인)" else ""))
                toast(if (n.online == false) "계정을 저장했어요. 가습기는 지금 Wi‑Fi에 연결돼 있지 않아요." else "클라우드 계정을 저장했어요.")
                if (session == null && _state.value.connMode != ConnMode.BLE) connect()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("클라우드 계정 확인 실패: ${e.message}")
                toast(when (e) {
                    is CloudAuthException -> "아이디나 비밀번호가 맞지 않아요."
                    is java.io.IOException -> "인터넷에 연결되지 않았어요."
                    else -> e.message ?: "확인하지 못했어요."
                })
            } finally {
                _state.update { it.copy(cloudChecking = false) }
            }
        }
    }

    // ---------------------------------------------------------------- Wi-Fi --
    /** Saved networks, newest first. */
    private fun loadWifiBook(): WifiBook =
        SecretBox.open(prefs.getString(KEY_WIFI, null))?.let { runCatching { WifiBook.parse(it) }.getOrNull() } ?: WifiBook(emptyList())

    private fun loadWifi(): List<SavedWifi> = loadWifiBook().list

    private fun storeWifiBook(b: WifiBook) {
        prefs.edit().putString(KEY_WIFI, SecretBox.seal(b.json().toString())).commit()
        _state.update { it.copy(savedWifi = b.list.map { w -> WifiEntry(w.ssid, w.hidden) }) }
    }

    /** [edited] = the owner changed the list (not just "joined at"), so the other devices should get it. */
    private fun storeWifi(list: List<SavedWifi>, removed: String? = null, edited: Boolean = false) {
        val old = loadWifiBook()
        val del = old.deleted.toMutableMap()
        if (removed != null) del[removed] = System.currentTimeMillis()
        for (w in list) if (w.ssid != removed) del.remove(w.ssid)
        storeWifiBook(WifiBook(list, del))
        if (edited && _state.value.wifiSyncOn) scheduleSync()
    }

    /** Add or replace ([password] null = keep the stored one). */
    fun saveWifi(ssid: String, password: String?, hidden: Boolean) {
        val s = ssid.trim()
        if (s.isEmpty()) return
        val old = loadWifi()
        val prev = old.firstOrNull { it.ssid == s }
        val pw = password ?: prev?.password ?: ""
        val next = SavedWifi(s, pw, hidden, prev?.joinedAt ?: 0, System.currentTimeMillis())
        storeWifi(if (prev != null) old.map { if (it.ssid == s) next else it } else listOf(next) + old, edited = true)
        log("Wi‑Fi 저장: $s" + if (hidden) " (숨김)" else "")
    }

    fun removeWifi(ssid: String) {
        storeWifi(loadWifi().filterNot { it.ssid == ssid }, removed = ssid, edited = true)
        log("Wi‑Fi 삭제: $ssid")
    }

    /** After the humidifier got on [ssid]: remember when, and whether its name was visible in the last scan. */
    private fun learnWifi(ssid: String, seen: List<WifiAp>?) {
        val list = loadWifi()
        if (list.none { it.ssid == ssid }) return
        storeWifi(list.map {
            if (it.ssid != ssid) it
            else it.copy(joinedAt = System.currentTimeMillis(), hidden = if (seen.isNullOrEmpty()) it.hidden else seen.none { ap -> ap.ssid == ssid })
        })
    }

    fun setAutoWifi(on: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_WIFI, on).apply()
        _state.update { it.copy(autoWifi = on) }
    }

    private suspend fun <T> withBle(block: suspend (PulsaSession) -> T): T {
        val bleOnly = IllegalStateException("블루투스로 연결돼 있을 때만 할 수 있어요")
        if (session is CloudChannel) throw bleOnly
        return withSession { block(it as? PulsaSession ?: throw bleOnly) }
    }

    /** Wi-Fi setup runs over a direct Bluetooth link or through a relay (not the cloud). */
    private suspend fun <T> withProv(block: suspend (ProvCall) -> T): T {
        val bleOnly = IllegalStateException("블루투스(또는 중계 기기)로 연결돼 있을 때만 할 수 있어요")
        if (session is CloudChannel) throw bleOnly
        return withSession { block(it as? ProvCall ?: throw bleOnly) }
    }

    private fun showScan(all: List<WifiAp>) = _state.update {
        it.copy(wifi = it.wifi.copy(aps = all.filter { ap -> ap.ssid.isNotEmpty() }, hiddenNearby = all.count { ap -> ap.ssid.isEmpty() }, scanned = true))
    }

    /** Ask the humidifier to list the networks it can see (2.4 GHz only: that's all it has). */
    fun wifiScan() {
        if (_state.value.wifi.scanning || _state.value.wifi.joining != null) return
        _state.update { it.copy(wifi = it.wifi.copy(scanning = true, result = null)) }
        viewModelScope.launch {
            val r = runCatching { withProv { WifiProv.scan(it) } }
            r.onSuccess { log("Wi‑Fi 검색: ${it.count { a -> a.ssid.isNotEmpty() }}개" + it.count { a -> a.ssid.isEmpty() }.let { n -> if (n > 0) " + 숨김 $n" else "" }); showScan(it) }
                .onFailure { if (it is CancellationException) throw it; log("Wi‑Fi 검색 실패: ${it.message}") }
            _state.update {
                it.copy(wifi = it.wifi.copy(
                    scanning = false,
                    result = r.exceptionOrNull()?.let { e ->
                        if (e is WifiBusyException) "가습기가 이전 Wi‑Fi(지금 없음)에 다시 붙으려는 중이라 검색하지 못해요. 저장된 Wi‑Fi를 누르거나 ‘직접 입력’으로 넣으면 붙으려는 시도를 멈추게 한 뒤 넣어요."
                        else "주변 Wi‑Fi를 찾지 못했어요. ${e.message ?: ""}".trim()
                    }, ok = false,
                ))
            }
        }
    }

    /**
     * Hand the humidifier a network and wait to hear how it went. [password] null = the saved one.
     * [save]: keep it on the phone, marked [hidden] (doesn't broadcast its name).
     */
    private class PendingJoin(val ssid: String, val pw: String)
    private var pendingJoin: PendingJoin? = null

    fun wifiJoin(ssid: String, password: String?, save: Boolean, hidden: Boolean = false) {
        if (_state.value.wifi.joining != null) return
        val pw = password ?: loadWifi().firstOrNull { it.ssid == ssid }?.password ?: ""
        if (save && password != null) saveWifi(ssid, password, hidden)
        _state.update { it.copy(wifi = it.wifi.copy(joining = ssid, result = null, needBack = null)) }
        viewModelScope.launch {
            // Where it is now: the way back if the new network doesn't work.
            val now = runCatching { withProv { WifiProv.status(it) } }.getOrNull()
            val back = (now as? WifiStatus.Connected)?.ssid?.takeIf { it.isNotEmpty() && it != ssid }
            if (back != null && loadWifi().none { it.ssid == back }) {
                pendingJoin = PendingJoin(ssid, pw)
                _state.update { it.copy(wifi = it.wifi.copy(joining = null, needBack = back)) }
                return@launch
            }
            runJoin(ssid, pw, back)
        }
    }

    /** Answer to [WifiUi.needBack]: [backPassword] saves the current network first; null = go on without a way back. */
    fun wifiJoinContinue(backPassword: String?) {
        val p = pendingJoin ?: return
        val back = _state.value.wifi.needBack
        pendingJoin = null
        if (back != null && backPassword != null) saveWifi(back, backPassword, hidden = false)
        _state.update { it.copy(wifi = it.wifi.copy(joining = p.ssid, needBack = null)) }
        viewModelScope.launch { runJoin(p.ssid, p.pw, back) }
    }

    fun wifiJoinCancel() {
        pendingJoin = null
        _state.update { it.copy(wifi = it.wifi.copy(needBack = null, joining = null)) }
    }

    private suspend fun runJoin(ssid: String, pw: String, back: String?) {
        val (ok, msg) = try {
            joinAndWait(ssid, pw, back)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false to "보내지 못했어요: ${e.message}"
        }
        _state.update { it.copy(wifi = it.wifi.copy(joining = null, result = msg, ok = ok)) }
        if (ok) toast(msg)
    }

    /**
     * Hand over a network. While the humidifier keeps retrying a network that is gone it refuses new
     * settings ([WifiBusyException]; a restart doesn't help, it goes straight back to retrying). So: ask it to
     * stop and take settings again (prov-ctrl Reprov, then Reset) and send at once; failing that, keep
     * sending for ~10 s to land between two retries. Last resort is the Wi-Fi reset on the device.
     */
    private suspend fun sendWifi(ssid: String, pw: String) {
        suspend fun tryJoin(pre: WifiProv.Ctrl? = null): Boolean = try {
            withProv { s ->
                pre?.let { c -> log("Wi‑Fi 제어 $c: 상태 " + runCatching { WifiProv.ctrl(s, c) }.getOrElse { e -> if (e is CancellationException) throw e; e.message }) }
                WifiProv.join(s, ssid, pw)
            }
            true
        } catch (e: WifiBusyException) {
            false
        }
        if (tryJoin()) return
        log("Wi‑Fi: 가습기가 이전 Wi‑Fi에 붙으려는 중 — 멈추고 다시 넣기")
        for (c in WifiProv.Ctrl.entries) if (tryJoin(c)) { log("Wi‑Fi: $c 뒤 받아들임"); return }
        repeat(40) {
            delay(250)
            if (tryJoin()) { log("Wi‑Fi: ${it + 1}번째 다시 보내기에 받아들임"); return }
        }
        throw WifiStuckException()
    }

    /** Wi-Fi state for up to ~25 s while it tries; Bluetooth may drop meanwhile, so reconnect a few times.
     *  null = never heard back. */
    private suspend fun waitWifi(): WifiStatus? {
        var last: WifiStatus? = null
        var misses = 0
        val until = System.currentTimeMillis() + 25_000
        while (System.currentTimeMillis() < until) {
            delay(300)
            val st = runCatching { withProv { WifiProv.status(it) } }.getOrElse { e ->
                if (e is CancellationException) throw e
                log("Wi‑Fi 상태 읽기 실패: ${e.message}")
                if (++misses >= 4) return last
                delay(1_500); null
            } ?: continue
            misses = 0
            last = st
            if (st !is WifiStatus.Connecting) return st
        }
        return last
    }

    /**
     * Hand the humidifier [ssid] and wait. If it doesn't get on and [back] (the network it was on) is saved,
     * put it back there: it keeps only one network, so a failed switch would leave it with no Wi-Fi at all.
     */
    private suspend fun joinAndWait(ssid: String, pw: String, back: String? = null): Pair<Boolean, String> {
        sendWifi(ssid, pw)
        log("Wi‑Fi 보냄: $ssid" + (back?.let { " (실패하면 ‘$it’로 되돌림)" } ?: ""))
        val st = waitWifi()
        log("Wi‑Fi 상태: $st")
        if (st is WifiStatus.Connected) {
            val name = st.ssid.ifEmpty { ssid }
            _state.update { it.copy(deviceWifi = name) }
            learnWifi(ssid, _state.value.wifi.aps.takeIf { _state.value.wifi.scanned })
            // No restart here: a restart right after this app hands over Wi-Fi dropped the humidifier from the
            // cloud account (2026-12-06 17:01, "Node does not belong to user"): this app does Wi-Fi only, not
            // the account step (ch_resp) the Vendict app does. Bluetooth stays off until the next restart.
            return true to "가습기가 ‘$name’에 연결됐어요. 펌웨어가 블루투스를 끄므로 다음에 가습기를 다시 켤 때까지 클라우드로 연결돼요."
        }
        val why = when (st) {
            is WifiStatus.Failed -> if (st.wrongPassword) "‘$ssid’ 비밀번호가 맞지 않아요." else "가습기가 ‘$ssid’를 찾지 못했어요(2.4GHz·이름의 대소문자를 확인해 주세요)."
            WifiStatus.Connecting -> "‘$ssid’에 25초 안에 연결하지 못했어요."
            WifiStatus.Disconnected -> "가습기가 ‘$ssid’에 연결하지 못했어요."
            null -> "블루투스가 끊겨 ‘$ssid’ 연결 결과를 확인하지 못했어요."
            is WifiStatus.Connected -> ""
        }
        val backPw = back?.let { b -> loadWifi().firstOrNull { it.ssid == b }?.password }
        if (back == null || backPw == null) {
            return false to why + if (st == null) " 블루투스가 다시 안 잡히면 가습기 양쪽 버튼을 2초 눌러 Wi‑Fi를 초기화한 뒤 다시 넣어 주세요." else ""
        }
        log("Wi‑Fi 되돌림: $back")
        val restored = runCatching {
            sendWifi(back, backPw)
            waitWifi()
        }.getOrElse { if (it is CancellationException) throw it; log("되돌리기 실패: ${it.message}"); null }
        return if (restored is WifiStatus.Connected) {
            _state.update { it.copy(deviceWifi = restored.ssid.ifEmpty { back }) }
            false to "$why 원래 쓰던 ‘$back’로 되돌렸어요."
        } else {
            false to "$why ‘$back’로 되돌리려 했지만 확인하지 못했어요. 블루투스가 안 잡히면 가습기 양쪽 버튼을 2초 눌러 Wi‑Fi를 초기화해 주세요."
        }
    }

    /**
     * Right after a Bluetooth connect: read the humidifier's Wi-Fi state, and (auto Wi-Fi on) if it is
     * offline, try the saved networks: the ones it can see (strongest first), then the hidden ones (they
     * never show up by name, so they are simply tried, most recently used first). Once per connection.
     */
    private suspend fun checkDeviceWifi() {
        if (wifiChecked || session !is PulsaSession) return
        wifiChecked = true
        suspend fun read() = runCatching { withProv { WifiProv.status(it) } }.getOrElse {
            if (it is CancellationException) throw it
            log("Wi‑Fi 상태를 읽지 못함: ${it.message}"); null
        }
        fun show(st: WifiStatus) {
            DeviceNet.set(st is WifiStatus.Connected)
            _state.update { it.copy(deviceWifi = (st as? WifiStatus.Connected)?.ssid?.ifEmpty { null } ?: if (st is WifiStatus.Connecting) "연결 중" else "연결 안 됨") }
        }
        var st = read() ?: return
        show(st)
        if (st is WifiStatus.Connected) return
        // "Connecting" for long = it keeps retrying a network that isn't here (moved, hotspot off).
        if (st is WifiStatus.Connecting) {
            delay(20_000)
            if (session !is PulsaSession) return
            st = read() ?: return
            show(st)
            if (st !is WifiStatus.Connecting) { if (st is WifiStatus.Connected) return }
            else log("자동 Wi‑Fi: 20초 넘게 ‘연결 중’ — 이전 Wi‑Fi가 근처에 없는 것으로 봄")
        }
        val saved = loadWifi()
        if (!_state.value.autoWifi || saved.isEmpty()) return
        // Once per 5 min: a reconnect after a failure must not start it all over again (2026-12-06 log).
        val t = System.currentTimeMillis()
        if (t - autoWifiAt < 5 * 60_000L) return
        autoWifiAt = t
        var busy = false
        val aps = runCatching { withProv { WifiProv.scan(it) } }.getOrElse {
            if (it is CancellationException) throw it
            busy = it is WifiBusyException; emptyList()
        }
        showScan(aps)
        // Can't scan while it retries the old network: try every saved one, most recently used first.
        val order = if (busy) saved.sortedByDescending { it.joinedAt } else wifiCandidates(saved, aps)
        if (order.isEmpty()) { log("자동 Wi‑Fi: 근처에 저장된 Wi‑Fi 없음"); return }
        _state.update { it.copy(wifi = it.wifi.copy(auto = true)) }
        try {
            for ((i, w) in order.withIndex()) {
                if (session !is PulsaSession) return
                log("자동 Wi‑Fi ${i + 1}/${order.size}: ${w.ssid}" + if (w.hidden) " (숨김)" else "")
                _state.update { it.copy(wifi = it.wifi.copy(joining = w.ssid, result = null)) }
                toast("가습기를 ‘${w.ssid}’에 연결하는 중…")
                var stuck = false
                val (ok, msg) = runCatching { joinAndWait(w.ssid, w.password) }
                    .getOrElse { if (it is CancellationException) throw it; stuck = it is WifiStuckException; false to "자동 Wi‑Fi 연결 실패: ${it.message}" }
                _state.update { it.copy(wifi = it.wifi.copy(joining = null, result = msg, ok = ok)) }
                if (ok) { toast(msg); return }
                log("자동 Wi‑Fi: $msg")
                // It takes no network at all right now: the next one won't fare better.
                if (stuck) { toast(WifiStuckException().message!!); return }
            }
            toast("저장된 Wi‑Fi에 연결하지 못했어요. 설정 › Wi‑Fi에서 확인해 주세요.")
        } finally {
            _state.update { it.copy(wifi = it.wifi.copy(auto = false, joining = null)) }
        }
    }

    fun clearWifiResult() = _state.update { it.copy(wifi = it.wifi.copy(result = null)) }

    // ------------------------------------------------------------- internals --
    private suspend fun <T> withSession(block: suspend (PulsaChannel) -> T): T = ops.withLock {
        val existing = session
        try {
            block(existing ?: openTracked())
        } catch (e: AuthException) {
            throw e
        } catch (e: CloudAuthException) {
            throw e
        } catch (e: CloudOfflineException) {
            throw e
        } catch (e: WifiBusyException) {
            throw e
        } catch (e: DeviceRefusedException) {
            throw e // it answered: no reason to drop a working link and connect again
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // A fresh connection that failed won't do better right away (e.g. nothing found by the scan);
            // only a stale session gets one silent retry.
            if (existing == null) throw e
            log("다시 시도: ${e.message}")
            session = null
            if (existing is PulsaSession) link.close()
            if (existing is RelayClient) relayClient.close()
            block(openTracked())
        }
    }

    private suspend fun openTracked(): PulsaChannel {
        openingJob = currentCoroutineContext()[Job]
        try {
            return open()
        } finally {
            openingJob = null
            _state.update { it.copy(trying = null, tryingRelay = false) }
        }
    }

    /**
     * Pick the link: [forceVia] once if set, else [UiState.connMode] — the preferred way first and, when
     * fallback is on, the other way if that fails.
     */
    private suspend fun open(): PulsaChannel {
        if (_state.value.demo) return openBle(quick = false)
        // "상시 블루투스 기록" holds the humidifier already: use that, whatever the preferred way.
        if (permissionsOk) BleKeepService.handOver()?.let { (l, s) -> return adopt(l, s) }
        if (forceRelay) { forceRelay = false; return openRelayOnly() }
        val mode = _state.value.connMode
        val forced = forceVia.also { forceVia = null }
        val first = forced ?: ConnMode.first(mode)
        val fallback = forced == null && ConnMode.fallback(mode)
        val login = cloudLogin()
        val bleUsable = permissionsOk && link.bluetoothOn

        if (first == Via.Cloud) {
            if (login == null) {
                if (fallback) return openBle(quick = false)
                throw NoCloudException()
            }
            if (!fallback || !bleUsable) return openCloud(login)
            return try {
                openCloud(login)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("클라우드 연결 안 됨 (${e.message}) → 블루투스로")
                openBle(quick = false)
            }
        }
        if (fallback && login != null) {
            if (!bleUsable) {
                log("블루투스를 쓸 수 없어 클라우드로 연결")
                return openCloud(login)
            }
            return try {
                openBle(quick = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("블루투스 연결 안 됨 (${e.message}) → 클라우드로")
                link.close()
                openCloud(login)
            }
        }
        // "블루투스로 연결" asked for explicitly: the humidifier itself, not a relay (that has its own button).
        return openBle(quick = false, relay = forced != Via.Ble)
    }

    /** [quick]: (auto mode) a short scan only, so a humidifier that is far away falls through to the cloud fast. */
    private suspend fun openBle(quick: Boolean, relay: Boolean = true): PulsaChannel {
        _state.update { it.copy(trying = Via.Ble) }
        if (pop.isEmpty()) throw AuthException("PoP가 없어요. 설정에서 넣어 주세요")
        if (!_state.value.demo) {
            if (!permissionsOk) throw BleException("블루투스 권한이 필요해요")
            if (!link.bluetoothOn) throw BleException("블루투스를 켜 주세요")
            // "상시 블루투스 기록" already holds the humidifier: take that link as it is — no scan, no wait.
            BleKeepService.handOver()?.let { (l, s) -> return adopt(l, s) }
            // A device that keeps the humidifier itself never goes through another.
            val relayOk = relay && !_state.value.bleKeep && _state.value.relayOk
            _state.update { it.copy(phase = Phase.Scanning, message = null) }
            // One scan: the humidifier itself, or (if it is held elsewhere) a device relaying it.
            val found = try {
                link.scanEither(if (quick) QUICK_SCAN_MS else 12_000, relayOk)
            } catch (e: BleException) {
                // Some phones miss the advert: last, the saved address straight.
                val saved = (if (quick) null else prefs.getString(KEY_DEVICE, null)?.let(link::deviceFor)) ?: throw e
                _state.update { it.copy(phase = Phase.Connecting) }
                runCatching { link.connect(saved) }.onFailure { log("저장된 기기 연결 실패: ${it.message}"); throw e }
                null
            }
            if (found != null) {
                val (dev, viaRelay) = found
                if (viaRelay) return openRelay(dev)
                _state.update { it.copy(phase = Phase.Connecting) }
                link.connect(dev)
                prefs.edit().putString(KEY_DEVICE, dev.address).apply()
                _state.update { it.copy(savedDevice = dev.address) }
            }
        } else {
            _state.update { it.copy(phase = Phase.Connecting, message = null) }
        }
        val s = PulsaSession(transport, pop, log = ::log)
        s.handshake()
        session = s
        wifiChecked = false
        _state.update { it.copy(phase = Phase.Connected, message = null, problem = Problem.None, via = Via.Ble, relay = false) }
        updateRelayHost()
        viewModelScope.launch { delay(300); checkDeviceWifi() }
        return s
    }

    /** Continue on a link the background service opened (already connected and logged in). */
    private fun adopt(l: PulsaLink, s: PulsaSession): PulsaSession {
        link.close()
        l.log = ::log
        l.onDisconnected = { onLinkLost(relayLost = false) }
        link = l
        transport = l
        session = s
        log("상시 기록 중인 연결을 이어받음")
        _state.update { it.copy(phase = Phase.Connected, message = null, problem = Problem.None, via = Via.Ble, relay = false) }
        updateRelayHost()
        viewModelScope.launch { delay(300); checkDeviceWifi() }
        return s
    }

    /** A relay only: find one (another device holding the humidifier, "중계기 모드" on) and go through it. */
    private suspend fun openRelayOnly(): RelayClient {
        _state.update { it.copy(trying = Via.Ble, tryingRelay = true) }
        if (!permissionsOk) throw BleException("블루투스 권한이 필요해요")
        if (!link.bluetoothOn) throw BleException("블루투스를 켜 주세요")
        _state.update { it.copy(phase = Phase.Scanning, message = null) }
        val dev = try {
            relayClient.find(12_000)
        } catch (e: BleException) {
            throw BleException("중계 기기를 찾지 못했어요. 가습기와 연결된 기기에서 중계기 모드가 켜져 있는지 확인해 주세요")
        }
        log("중계 기기 찾음")
        return openRelay(dev)
    }

    private suspend fun openRelay(dev: android.bluetooth.BluetoothDevice): RelayClient {
        _state.update { it.copy(phase = Phase.Connecting) }
        try { relayClient.connect(dev) } catch (e: Exception) { relayClient.close(); throw e }
        session = relayClient
        updateRelayHost()
        _state.update { it.copy(phase = Phase.Connected, message = null, problem = Problem.None, via = Via.Ble, relay = true, deviceWifi = null) }
        return relayClient
    }

    private suspend fun openCloud(login: CloudLogin): CloudChannel {
        _state.update { it.copy(phase = Phase.Connecting, message = null, trying = Via.Cloud) }
        val api = cloudClient(login)
        val node = prefs.getString(KEY_CLOUD_NODE, null) ?: run {
            val list = api.humidifiers()
            val n = list.firstOrNull() ?: throw CloudOfflineException("클라우드 계정에 가습기가 없어요")
            prefs.edit().putString(KEY_CLOUD_NODE, n.id).apply()
            log("클라우드 가습기: ${n.name} (${n.id.take(6)}…)")
            n.id
        }
        // Don't call it connected if the humidifier itself is off the internet (lets "cloud first" fall back).
        if (api.online(node) == false) throw CloudOfflineException("가습기가 Wi‑Fi(인터넷)에 연결돼 있지 않아요")
        val ch = CloudChannel(api, node)
        session = ch
        log("클라우드로 연결됨")
        _state.update { it.copy(phase = Phase.Connected, message = null, problem = Problem.None, via = Via.Cloud, deviceWifi = null, relay = false) }
        updateRelayHost()
        return ch
    }

    private fun cloudClient(login: CloudLogin): RainMakerClient =
        cloudApi?.takeIf { cloudApiFor == login } ?: RainMakerClient(login).also { cloudApi = it; cloudApiFor = login }

    /** A read replaces the screen values, except keys the user changed within [HOLD_MS] or that are still
     *  waiting to be written: the read may have started before that change reached the device. */
    /** A read, plus now and then whether the humidifier is on Wi‑Fi (for the battery log). Inside the session lock. */
    private suspend fun readParams(c: PulsaChannel): JSONObject {
        val p = c.getParams()
        when (c) {
            is PulsaSession -> if (!_state.value.demo) DeviceNet.checkBle(c)
            is CloudChannel -> DeviceNet.set(true) // the cloud answered after checking it's online
            else -> {}
        }
        return p
    }

    private val chargeRun = ChargeRun()

    private fun applyParams(all: JSONObject) {
        val dev = all.optJSONObject(Endpoints.DEVICE) ?: return
        val raw = dev.keys().asSequence().associateWith { k -> dev.get(k).takeUnless { it == JSONObject.NULL } }
        lastRaw = raw
        val now = System.currentTimeMillis()
        val read = fixBattery(raw, now)
        chargeRun.read(Snap(now, raw))
        val held = synchronized(pendingWrites) {
            // The cloud answers reads with the old value for a few seconds after a write.
            val hold = if (session is CloudChannel) HOLD_CLOUD_MS else HOLD_MS
            touchedAt.entries.removeAll { now - it.value > hold && it.key !in pendingWrites }
            touchedAt.keys.toSet()
        }
        _state.update {
            val shown = DeviceStuck.show(read, stuckSent)
            val map = if (held.isEmpty()) shown else shown + it.params.filterKeys { k -> k in held }
            it.copy(
                // (no time stamp here: an unchanged read then leaves the state equal, so nothing redraws)
                params = map, phase = if (session != null) Phase.Connected else it.phase, onWifi = DeviceNet.current(now),
                chargeProgress = chargeRun.progress(),
                batteryStale = (raw["Battery"] as? Number)?.toInt() == 0,
            )
        }
        // Battery log (real readings only, not the demo's fixed numbers).
        if (!_state.value.demo) {
            // While stuck, log what it really does (it mists) rather than the frozen "off".
            val real = DeviceStuck.show(read, stuckSent)
            val line = DeviceNet.withWifi(if (_state.value.batteryStale) real - "Battery" else real, now)
            val src = when (session) { is CloudChannel -> "cloud"; is RelayClient -> "relay"; else -> "ble" }
            // File I/O off the main thread; one at a time so the lines keep their order.
            viewModelScope.launch(logIo) { runCatching { batteryLog.record(now, line, src = src) } }
        }
        DeviceState.line(raw)?.let { if (it != lastStateLine) { lastStateLine = it; log(it) } }
        // Turned on from here and the humidifier says "off, water low" again right away.
        if (DeviceStuck.detected(raw, now, powerOnAt)) {
            powerOnAt = 0
            if (!_state.value.deviceStuck) log("켰지만 가습기가 곧바로 '꺼짐·물 부족'을 보냄 — 상태가 멈춘 것으로 봄, 앱에서 보낸 값으로 표시")
            setStuck(true)
            // Show what this app asked for (on), from now on, until the humidifier reports live values again.
            setStuckSent(stuckSent + ("Power" to true))
            _state.update { it.copy(params = DeviceStuck.show(it.params, stuckSent)) }
        } else if (_state.value.deviceStuck && DeviceStuck.cleared(raw)) {
            log("가습기 상태가 다시 맞춰짐 (멈춤 해제)")
            setStuck(false)
        }
    }

    /** Values sent while the humidifier's state is stuck (shown on top of its frozen reads). */
    private var stuckSent: Map<String, Any> = DeviceStuck.decode(prefs.getString(KEY_STUCK_SENT, null))

    private fun setStuckSent(m: Map<String, Any>) {
        stuckSent = m
        prefs.edit().putString(KEY_STUCK_SENT, DeviceStuck.encode(m)).apply()
    }

    private fun setStuck(on: Boolean) {
        if (!on) setStuckSent(emptyMap())
        if (_state.value.deviceStuck == on) return
        prefs.edit().putBoolean(KEY_STUCK, on).apply()
        _state.update { it.copy(deviceStuck = on) }
    }

    private var lastStateLine: String? = null
    /** The last read as the humidifier sent it (for the resync log). */
    private var lastRaw: Map<String, Any?> = emptyMap()
    /** When this app last asked for Power = true (for the message above). */
    private var powerOnAt = 0L


    /**
     * Right after it starts (power cycle, Wi-Fi reset) the humidifier reports Battery 0 over Bluetooth until
     * it has measured (user 2026-12-06; the cloud/HA history never shows 0). A running humidifier can't be
     * at 0 %, so show the last real reading (up to 6 h old) instead, or nothing.
     */
    private fun fixBattery(p: Map<String, Any?>, now: Long): Map<String, Any?> {
        val b = (p["Battery"] as? Number)?.toInt() ?: return p
        if (b > 0) {
            // Written on a change or every 10 min, not on every read (each write rewrites the whole prefs file).
            if (!_state.value.demo && (b != lastBattSaved || now - lastBattSavedAt > 10 * 60_000L)) {
                prefs.edit().putInt(KEY_LAST_BATT, b).putLong(KEY_LAST_BATT_AT, now).apply()
                lastBattSaved = b; lastBattSavedAt = now
            }
            return p
        }
        val last = prefs.getInt(KEY_LAST_BATT, -1)
        val fresh = now - prefs.getLong(KEY_LAST_BATT_AT, 0) < 6 * 3600_000L
        return if (last > 0 && fresh) p + ("Battery" to last) else p - "Battery"
    }

    private var lastBattSaved = -1
    private var lastBattSavedAt = 0L

    private fun fail(e: Throwable, prefix: String? = null) {
        val raw = e.message ?: e.javaClass.simpleName
        log("오류: " + (prefix?.let { "$it: " } ?: "") + raw)
        val problem = when {
            e is AuthException -> Problem.Auth
            e is NoCloudException -> Problem.NoCloud
            e is CloudAuthException -> Problem.CloudAuth
            e is CloudOfflineException -> Problem.Offline
            raw.contains("찾지 못") -> Problem.NotFound
            raw.contains("권한") -> Problem.NoPermission
            raw.contains("블루투스를 켜") || raw.contains("블루투스가 꺼져") -> Problem.BluetoothOff
            else -> Problem.Other
        }
        // The cloud link itself is fine but the humidifier is gone, or the login stopped working: show it.
        if (session is CloudChannel && (e is CloudOfflineException || e is CloudAuthException)) session = null
        if (session == null) { _state.update { it.copy(phase = Phase.Failed, message = raw, problem = problem, via = null, relay = false) }; updateRelayHost() }
        else toast(prefix ?: raw)
    }

    private fun toast(msg: String) = _state.update { it.copy(toast = msg, toastId = it.toastId + 1) }

    private fun onLinkLost(relayLost: Boolean) {
        if (if (relayLost) session !is RelayClient else session !is PulsaSession) return
        session = null
        log("기기 쪽 연결 끊김")
        _state.update { it.copy(phase = Phase.Idle, message = null, via = null, relay = false) }
        updateRelayHost()
        if (foreground && _state.value.autoConnect) {
            reconnectJob?.cancel()
            reconnectJob = viewModelScope.launch {
                for (i in 1..3) {
                    delay(2_000L * i)
                    if (session != null || !foreground) return@launch
                    log("다시 연결 시도 $i/3")
                    val ok = runCatching { withSession { readParams(it) } }.onSuccess(::applyParams).isSuccess
                    if (ok) return@launch
                }
                _state.update { it.copy(phase = Phase.Failed, message = "다시 연결하지 못했습니다.", problem = Problem.Other) }
            }
        }
    }

    private fun startPoll() {
        pollJob?.cancel()
        pollJob = viewModelScope.launch {
            var bgTry = 0L
            while (isActive) {
                val keep = !foreground && _state.value.bleKeep
                delay(if (keep) BG_POLL_MS else if (session is CloudChannel || session is RelayClient) CLOUD_POLL_MS else BLE_POLL_MS)
                if (ops.isLocked) continue
                if (session is PulsaSession) updateRelayHost() // brings up a relay that failed to start
                if (foreground && session != null) {
                    runCatching { withSession { readParams(it) } }.onSuccess(::applyParams)
                        .onFailure { if (it is CloudOfflineException || it is CloudAuthException) fail(it) }
                } else if (!foreground && _state.value.bleKeep) {
                    // Background, "상시 블루투스 기록": read once a minute; when the link is gone, try Bluetooth
                    // again (the humidifier may have been off), quietly.
                    if (session == null) {
                        if (System.currentTimeMillis() - bgTry < BG_POLL_MS) continue
                        bgTry = System.currentTimeMillis()
                        forceVia = Via.Ble
                    }
                    runCatching { withSession { readParams(it) } }.onSuccess(::applyParams)
                }
            }
        }
    }

    fun setRelayOk(on: Boolean) {
        prefs.edit().putBoolean(KEY_RELAY_OK, on).apply()
        _state.update { it.copy(relayOk = on) }
        // Turned off while going through another device: connect again the direct way.
        if (!on && session is RelayClient) {
            session = null
            relayClient.close()
            _state.update { it.copy(phase = Phase.Idle, via = null, relay = false) }
            connect()
        }
    }

    fun setRelayHost(on: Boolean) {
        prefs.edit().putBoolean(RelayHosting.KEY_ON, on).apply()
        _state.update { it.copy(relayHost = on) }
        updateRelayHost()
        log(if (on) "중계기 모드 켬" else "중계기 모드 끔")
    }

    /**
     * What a relayed request runs on: this device's own Bluetooth link to the humidifier, never a new
     * connection (no scan, no cloud, no other relay from inside someone else's request).
     */
    private val relayAccess = HumidifierAccess { block ->
        ops.withLock {
            val s = session as? PulsaSession ?: throw BleException("중계 기기도 가습기와 끊겼어요")
            block(s)
        }
    }

    /** Offer the relay while this device holds the humidifier over Bluetooth itself. */
    private fun updateRelayHost() {
        if (_state.value.demo) return
        RelayHosting.update(getApplication(), _state.value.relayHost && session is PulsaSession, BleKeepService.anyAccess, ::log)
    }

    fun setBleKeep(on: Boolean) {
        prefs.edit().putBoolean(BleKeepService.KEY_ON, on).apply()
        _state.update { it.copy(bleKeep = on) }
        if (on) BleKeepService.start(getApplication()) else BleKeepService.stop(getApplication())
        log(if (on) "상시 블루투스 기록 켬" else "상시 블루투스 기록 끔")
    }

    private fun log(line: String) {
        val e = LogEntry(System.currentTimeMillis(), installId, deviceLabel, line)
        synchronized(logLock) {
            logShown.add(0, e)
            while (logShown.size > LOG_SHOWN_MAX) logShown.removeAt(logShown.lastIndex)
            logPending += e
            while (logPending.size > ConnLog.PENDING_MAX) logPending.removeAt(0)
            savePending()
        }
        publishLog()
        scheduleLogFlush()
    }

    override fun onCleared() {
        prefs.unregisterOnSharedPreferenceChangeListener(prefsListener)
        // "상시 블루투스 기록": hand the live link back to the service instead of dropping it, so the next
        // app start (and the relay, which keeps running) needs no reconnect.
        val s = session
        // Not while one of our requests may be half done (the session's cipher stream would be out of step).
        val kept = _state.value.bleKeep && !_state.value.demo && s is PulsaSession && !ops.isLocked && BleKeepService.adopt(link, s)
        if (!kept) link.close()
        session = null
        BleKeepService.vmAlive-- // the service reads on its own from now on
        BleKeepService.vmAccess = null
        if (!kept) RelayHosting.update(getApplication(), false, BleKeepService.anyAccess)
        relayClient.close()
    }

    companion object {
        private const val KEY_AUTO = "auto_connect"
        const val KEY_DEVICE = "device_address"
        const val KEY_POP = "pop_override"
        private const val KEY_LINK = "link_mist"
        private const val KEY_MODES = "custom_modes"
        private const val KEY_APPLIED = "custom_applied"
        private const val KEY_THEME = "theme"
        const val KEY_SYNC = "sync_on"
        private const val KEY_SYNC_AT = "sync_at"
        private const val KEY_DELETED = "mode_deleted"
        private const val KEY_INSTALL = ConnLog.KEY_INSTALL
        private const val KEY_LOG_PENDING = ConnLog.KEY_PENDING
        private const val KEY_CONN = "conn_mode"
        private const val KEY_BG_LOG = "bg_log"
        internal const val KEY_CLOUD = "cloud_login_enc"
        internal const val KEY_CLOUD_NODE = "cloud_node"
        private const val KEY_WIFI = "wifi_saved_enc"
        private const val KEY_LAST_BATT = "last_battery"
        private const val KEY_LAST_BATT_AT = "last_battery_at"
        private const val KEY_WIFI_PASS = "wifi_sync_pass_enc"
        private const val KEY_WIFI_FORCE = "wifi_sync_force"
        // New key (2.23): auto Wi-Fi starts off again for everyone, see WifiSheet warning.
        private const val KEY_AUTO_WIFI = "auto_wifi_v2"
        private const val KEY_STUCK = "device_stuck"
        private const val KEY_STUCK_SENT = "device_stuck_sent"
        private const val HOLD_MS = 2_500L
        private const val HOLD_CLOUD_MS = 8_000L
        private const val CLOUD_POLL_MS = 3_000L
        private const val BLE_POLL_MS = 2_000L
        private const val BG_POLL_MS = 60_000L
        private const val QUICK_SCAN_MS = 5_000L
        private const val LOG_SHOWN_MAX = 300

        const val APP_MODE_UID = "app-mode"
        private const val KEY_RELAY_OK = "relay_ok"
        private const val APP_MODE_ID = 0L
        private const val KEY_APP_MODE_ON = "app_mode_on"

        private fun loadModes(raw: String?): List<CustomMode> = runCatching {
            val arr = JSONArray(raw ?: return emptyList())
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                if (o.has("uid")) SyncMerge.modeFrom(o, o.getLong("id"))
                else { // before sync: no uid / edit time yet
                    val p = o.getJSONObject("params")
                    CustomMode(o.getLong("id"), o.getString("name"), p.keys().asSequence().associateWith { p.get(it) })
                }
            }
        }.getOrDefault(emptyList())
    }
}

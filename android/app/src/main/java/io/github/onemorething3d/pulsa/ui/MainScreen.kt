package io.github.onemorething3d.pulsa.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.onemorething3d.pulsa.CustomMode
import io.github.onemorething3d.pulsa.Phase
import io.github.onemorething3d.pulsa.Problem
import io.github.onemorething3d.pulsa.ConnMode
import io.github.onemorething3d.pulsa.Via
import io.github.onemorething3d.pulsa.BatteryEstimate
import io.github.onemorething3d.pulsa.R
import io.github.onemorething3d.pulsa.UiState

interface Actions {
    fun connect()
    fun refresh(pulled: Boolean)
    fun disconnect()
    fun set(name: String, value: Any)
    fun setMany(values: Map<String, Any>)
    fun setAndReload(values: Map<String, Any>)
    fun setAutoConnect(on: Boolean)
    fun forgetDevice()
    fun setCustomPop(v: String?)
    fun enableBluetooth()
    fun requestPermissions()
    fun openAppSettings()
    fun rename(name: String)
    fun reboot()
    /** Try to clear a stuck humidifier state without Wi‑Fi (PulsaViewModel.resyncDevice). */
    fun resyncDevice()
    /** "실제로 꺼져 있어요": stop showing the app's values over a stuck state (PulsaViewModel.dismissStuck). */
    fun dismissStuck()
    /** Link the humidifier to the cloud account over Bluetooth + cloud (PulsaViewModel.linkAccount). */
    fun linkAccount()
    fun saveMode(id: Long?, name: String, params: Map<String, Any>): Long
    fun deleteMode(id: Long)
    fun applyMode(id: Long)
    fun applyAppMode()
    fun editAppMode(values: Map<String, Any>)
    fun sendLive(values: Map<String, Any>)
    fun toast(msg: String)
    fun setTheme(mode: String)
    fun setSync(on: Boolean)
    fun syncNow()
    fun setConnMode(mode: String)
    fun checkOta()
    fun startOta()
    fun setCloudLogin(user: String?, password: String?)
    /** [password] null = keep the saved one. */
    fun saveWifi(ssid: String, password: String?, hidden: Boolean)
    fun removeWifi(ssid: String)
    fun setAutoWifi(on: Boolean)
    fun setWifiPass(pass: String?)
    fun resetWifiSync()
    fun wifiJoinContinue(backPassword: String?)
    fun wifiJoinCancel()
    fun wifiScan()
    fun wifiJoin(ssid: String, password: String?, save: Boolean, hidden: Boolean)
    /** Connect this way now, once (stops a Bluetooth search that is under way). */
    fun connectVia(via: Via)
    /** Through another device that holds the humidifier ("중계기 모드"), once. */
    fun connectRelay()
    fun clearWifiResult()
    fun loadBatteryReport()
    fun relearnBattery()
    fun clearBatteryLog()
    fun resetBatteryModel()
    fun setBgLog(on: Boolean)
    fun setBleKeep(on: Boolean)
    fun setRelayOk(on: Boolean)
    fun setRelayHost(on: Boolean)
}

// ------------------------------------------------------------------ constants --

val CHANNELS = listOf("Both" to "양쪽", "Left" to "왼쪽", "Right" to "오른쪽", "Alternate" to "교대")
val LIGHT_MODES = listOf("Solid" to "단색", "Pulse" to "펄스", "Rainbow" to "레인보우")
const val CUSTOM_MODE_MAX = 100
const val CUSTOM_MODE_NAME_MAX = 10

/** One-tap solid colours (hue, saturation): white, warm white, amber, red, violet, blue. */
val SOLID_QUICK = listOf(0 to 0, 32 to 30, 28 to 90, 0 to 85, 270 to 60, 210 to 85)

/** Settings that make up one mode (a button preset slot or a custom mode). */
val PRESET_FIELDS = listOf("Mist Channel", "Mist Level Left", "Mist Level Right", "Light Mode", "Brightness", "Solid Hue", "Solid Saturation") +
    (1..3).flatMap { listOf("Pulse Color $it", "Pulse Color $it Saturation", "Pulse Color $it Use") }

val DEFAULT_PRESET_PARAMS: Map<String, Any> = mapOf(
    "Mist Channel" to "Both", "Mist Level Left" to 100, "Mist Level Right" to 100,
    "Light Mode" to "Solid", "Brightness" to 100, "Solid Hue" to 0, "Solid Saturation" to 0,
)

val PageBg get() = Brush.verticalGradient(listOf(C.bgTop, C.bgBottom))

// ======================================================================= root ==

private sealed interface Screen {
    data object Main : Screen
    data object Settings : Screen
    data object BatteryLog : Screen
    data class EditMode(val id: Long?) : Screen
}

@Composable
fun MainScreen(s: UiState, a: Actions) {
    val snack = remember { SnackbarHostState() }
    LaunchedEffect(s.toastId) { s.toast?.let { if (s.toastId > 0) { snack.currentSnackbarData?.dismiss(); snack.showSnackbar(it) } } }
    var screen by remember { mutableStateOf<Screen>(Screen.Main) }
    BackHandler(screen != Screen.Main) { screen = if (screen == Screen.BatteryLog) Screen.Settings else Screen.Main }

    Box(Modifier.fillMaxSize().background(PageBg)) {
        if (!s.canStart) PermissionScreen(s.permBlocked, a)
        else AnimatedContent(
            screen,
            transitionSpec = {
                if (targetState == Screen.Main) (fadeIn() togetherWith slideOutHorizontally { it / 3 } + fadeOut())
                else (slideInHorizontally { it / 3 } + fadeIn() togetherWith fadeOut())
            },
            label = "nav",
        ) { sc ->
            when (sc) {
                Screen.Main -> Home(s, a, openSettings = { screen = Screen.Settings }, editMode = { screen = Screen.EditMode(it) })
                Screen.Settings -> SettingsScreen(s, a, openBatteryLog = { screen = Screen.BatteryLog }) { screen = Screen.Main }
                Screen.BatteryLog -> BatteryLogScreen(s, a) { screen = Screen.Settings }
                is Screen.EditMode -> CustomModeScreen(s, a, sc.id) { screen = Screen.Main }
            }
        }
        SnackbarHost(snack, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(16.dp)) {
            Snackbar(it, containerColor = C.text, contentColor = C.onText, shape = RoundedCornerShape(8.dp))
        }
    }
}

/** Top bar: optional back arrow, title (centred, or at the left with [start]), optional right slot. */
@Composable
fun Header(
    title: String, onBack: (() -> Unit)? = null, start: Boolean = false,
    /** Shown right after the title (tablet: battery). */
    afterTitle: (@Composable () -> Unit)? = null,
    /** Title starts this far from the left edge (tablet: lined up with the control column) instead of centred. */
    titleStart: Dp? = null,
    right: (@Composable () -> Unit)? = null,
) {
    Box(Modifier.fillMaxWidth().height(HEADER_H).padding(horizontal = 8.dp)) {
        if (onBack != null) Box(
            Modifier.size(44.dp).clip(CircleShape).clickable(onClick = onBack).align(Alignment.CenterStart),
            contentAlignment = Alignment.Center,
        ) { Icon(Ic.back, "뒤로", tint = C.text, modifier = Modifier.size(24.dp)) }
        if (start && onBack == null) {
            Text(title, style = T.name, modifier = Modifier.align(Alignment.CenterStart).padding(start = 12.dp))
            // Tablet: the name sits at the left edge and [afterTitle] (battery) takes the spot at [titleStart].
            if (afterTitle != null && titleStart != null)
                Box(Modifier.align(Alignment.CenterStart).padding(start = (titleStart - 8.dp).coerceAtLeast(0.dp))) { afterTitle() }
        }
        else Row(
            if (titleStart != null) Modifier.align(Alignment.CenterStart).padding(start = (titleStart - 8.dp).coerceAtLeast(0.dp))
            else Modifier.align(Alignment.Center),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(title, style = T.header)
            afterTitle?.invoke()
        }
        if (right != null) Box(Modifier.align(Alignment.CenterEnd)) { right() }
    }
}

// ======================================================================= home ==

private val HEADER_H = 52.dp
/** Tablet: share of the width for the product; the controls take the rest, starting [CONTROLS_START] in. */
private const val HERO_SHARE = 0.46f
private val CONTROLS_START = 12.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Home(s: UiState, a: Actions, openSettings: () -> Unit, editMode: (Long?) -> Unit) {
    val ready = s.connected && s.hasData
    BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
        // Landscape tablets (and wide phones in landscape): product on the left, controls on the right.
        val wide = maxWidth >= 600.dp && maxWidth > maxHeight
        val pull = rememberPullToRefreshState()
        // The product stays put and the controls scroll, but a drag anywhere (on the product too) scrolls
        // the controls and, at the top, pulls to refresh.
        val scroll = rememberScrollState()
        val dragScrolls = Modifier.scrollable(scroll, Orientation.Vertical, reverseDirection = true)
        @Composable
        fun Scrolling(modifier: Modifier, content: @Composable () -> Unit) = Box(modifier) { content() }

        // Content first, header last: the mist may rise behind the title instead of being cut off.
        PullToRefreshBox(
            isRefreshing = s.refreshing,
            onRefresh = { if (s.connected) a.refresh(true) else a.connect() },
            state = pull, modifier = Modifier.fillMaxSize(),
            indicator = {},   // drawn at the top of the screen instead (below)
        ) {
        if (wide) Row(Modifier.fillMaxSize().padding(top = HEADER_H)) {
            BoxWithConstraints(
                Modifier.weight(HERO_SHARE).fillMaxHeight().then(dragScrolls).padding(start = 24.dp, end = 12.dp, bottom = 12.dp),
                contentAlignment = Alignment.BottomCenter,
            ) {
                // Whole product, base near the bottom; bleed = room above it to grow 1.35x when on.
                // The plume may continue up behind the header (overflow). (Capped at 560 dp: the photo is 840 px.)
                val h = (maxHeight / 1.3f).coerceIn(160.dp, 560.dp)
                DeviceHero(s, active = ready, height = h, bleed = h * 0.3f, closeUp = false, overflow = h * 0.3f)
            }
            Scrolling(Modifier.weight(1f - HERO_SHARE).fillMaxHeight()) {
                Column(
                    Modifier.fillMaxSize().verticalScroll(scroll)
                        .padding(start = CONTROLS_START, end = 24.dp, top = 8.dp, bottom = 32.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Controls(s, a, ready, openSettings, editMode)
                }
            }
        } else Column(Modifier.fillMaxSize().padding(top = HEADER_H), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.fillMaxWidth().then(dragScrolls), contentAlignment = Alignment.Center) {
                Box(Modifier.widthIn(max = 600.dp).padding(horizontal = 16.dp)) { HeroBlock(s, a, ready) }
            }
            Scrolling(Modifier.weight(1f).fillMaxWidth()) {
                Column(Modifier.fillMaxSize().verticalScroll(scroll), horizontalAlignment = Alignment.CenterHorizontally) {
                    Column(Modifier.widthIn(max = 600.dp).padding(horizontal = 16.dp).padding(top = 4.dp, bottom = 32.dp)) {
                        Controls(s, a, ready, openSettings, editMode)
                    }
                }
            }
        }
        }
        // Tablet (user 2026-12-08): name at the left edge, battery where the control cards start; power switch
        // just left of the gear (phone keeps them over the photo).
        Header(
            s.name, start = true, afterTitle = if (wide && ready) ({ BatteryBadge(s, side = true) }) else null,
            // Tablet: the battery starts where the control cards start (3 dp in).
            titleStart = if (wide) maxWidth * HERO_SHARE + CONTROLS_START + 3.dp else null,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                // Tap to switch to the other way right away.
                if (ready && s.via != null && !s.demo) ViaChip(s.via, s.relay) {
                    if (s.via == Via.Cloud) a.connectVia(Via.Ble)
                    else if (s.cloudUser != null) a.connectVia(Via.Cloud)
                    else a.toast("클라우드 계정이 없습니다. 설정 › 연결 방식에서 넣어 주세요.")
                }
                if (wide && ready) Toggle(s.bool("Power")) { a.set("Power", it) }
                Box(
                    Modifier.size(44.dp).clip(CircleShape).clickable(onClick = openSettings),
                    contentAlignment = Alignment.Center,
                ) { Icon(Ic.settings, "설정", tint = C.text, modifier = Modifier.size(22.dp)) }
            }
        }
        // Pull-to-refresh spinner comes down from the top of the screen, over the header.
        PullToRefreshDefaults.Indicator(pull, s.refreshing, Modifier.align(Alignment.TopCenter), containerColor = C.card, color = C.text)
    }
}

/** Phone: battery on the left, power switch on the right, product underneath (the mist rises behind the row). */
@Composable
private fun HeroBlock(s: UiState, a: Actions, ready: Boolean) {
    Box(Modifier.fillMaxWidth()) {
        DeviceHero(s, active = ready, height = 236.dp, bleed = 36.dp, overflow = 120.dp)
        Row(Modifier.fillMaxWidth().heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { if (ready) BatteryBadge(s) }
            if (ready) Toggle(s.bool("Power")) { a.set("Power", it) }
        }
    }
}

@Composable
private fun Controls(s: UiState, a: Actions, ready: Boolean, openSettings: () -> Unit, editMode: (Long?) -> Unit) {
    if (!ready) { NotReadyInfo(s, a, openSettings); return }
    val disabled = !s.connected || !s.bool("Power")
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (s.deviceStuck) {
            // v2.50: not an alarm any more: the screen shows what the app sent, and the controls stay usable.
            Banner(
                "가습기가 보내는 상태가 멈춰 있어서(꺼짐·물 부족), 앱에서 보낸 값으로 보여 드려요.",
                danger = false, icon = Ic.warning,
                extra = "본체가 분무하지 않는다면 정말 물이 부족한 거예요. 물을 채우고 ‘실제로 꺼져 있어요’를 눌러 주세요. " +
                    "가습기가 Wi‑Fi나 폰 핫스팟에 연결되면 상태가 다시 맞춰져요(‘상태 다시 맞추기’는 가습기가 저장된 Wi‑Fi에 다시 붙지 않게 해요).",
                trailing = { Text("설정", style = T.small, color = C.info, modifier = Modifier.clickable(onClick = openSettings).padding(4.dp)) },
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BigButton("실제로 꺼져 있어요", Modifier.weight(1f), Kind.Outlined) { a.dismissStuck() }
                if (s.via == Via.Ble && !s.relay) BigButton(
                    if (s.resyncing) "맞추는 중…" else "상태 다시 맞추기", Modifier.weight(1f), Kind.Secondary, enabled = !s.resyncing,
                ) { a.resyncDevice() }
            }
        } else WaterLowBanner(s)
        if (!s.bool("Power") && !s.bool("Water Low")) Banner("전원이 꺼져 있습니다. 전원 스위치를 켜면 설정을 바꿀 수 있습니다.", danger = false, icon = null)
        PresetCard(s, a, disabled)
        UvCard(s, a, disabled)
        CustomModeCard(s, a, disabled, editMode)
    }
}

/** "3시간 20분 남음 · 18:20" / "완충까지 1시간 5분 · 16:05" / "완충" (null: power off and not charging). */
fun etaText(s: UiState, now: Long = System.currentTimeMillis()): String? {
    val e = s.batteryEta ?: return null
    val at = e.minutes?.let { BatteryEstimate.endsAt(it, now) }
    return when {
        e.full -> "완충"
        e.minutes == null -> null
        e.charging -> "완충까지 ${BatteryEstimate.text(e.minutes)}" + (at?.let { " · $it" } ?: "")
        else -> "${BatteryEstimate.text(e.minutes)} 남음" + (at?.let { " · $it" } ?: "")
    }
}

/** On the charger: if unplugged now, "지금 사용 시 6시간 40분 · 19:50" (user 2026-12-08). */
fun unpluggedText(s: UiState, now: Long = System.currentTimeMillis()): String? =
    s.unpluggedEta?.minutes?.let { m -> "지금 사용 시 ${BatteryEstimate.text(m)}" + (BatteryEstimate.endsAt(m, now)?.let { " · $it" } ?: "") }

/** Small label: which way the app is reaching the humidifier. */
@Composable
private fun ViaChip(via: Via, relay: Boolean, onClick: () -> Unit) {
    Text(
        if (via == Via.Cloud) "클라우드" else if (relay) "중계" else "블루투스", style = T.hint, color = C.sub,
        modifier = Modifier.clip(RoundedCornerShape(50)).clickable(onClick = onClick)
            .border(1.dp, C.line, RoundedCornerShape(50)).padding(horizontal = 10.dp, vertical = 4.dp),
    )
}

/** Battery, then the times: under it (phone), or beside it in two lines ([side], the tablet header: 52 dp high). */
@Composable
private fun BatteryBadge(s: UiState, side: Boolean = false) {
    val battery = s.params["Battery"] as? Number
    val charging = s.bool("Charging")
    if (battery == null && !charging) return
    val lines = listOfNotNull(if (s.batteryStale) "배터리 확인 중" else etaText(s), unpluggedText(s))
    @Composable
    fun Level() = Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        BatteryIcon(battery?.toInt() ?: 0, charging)
        if (battery != null) Text("${battery.toInt()}%", style = T.badge, color = if (s.batteryStale) C.sub else C.text)
    }
    @Composable
    fun Times() = lines.forEach { Text(it, style = T.hint, color = C.sub, maxLines = 1) }
    if (side) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Level()
        Column(verticalArrangement = Arrangement.spacedBy(1.dp)) { Times() }
    }
    // Time left goes under the battery (user 2026-12-06), not beside it.
    else Column(verticalArrangement = Arrangement.spacedBy(2.dp)) { Level(); Times() }
}

/** Shown in place of the cards until the humidifier is connected (Vendict: NotReadyInfo). */
@Composable
private fun NotReadyInfo(s: UiState, a: Actions, openSettings: () -> Unit) {
    Card(gap = 10.dp) {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            when {
                s.busy -> {
                    CircularProgressIndicator(color = C.text, strokeWidth = 2.dp, modifier = Modifier.size(24.dp))
                    Text(
                        when {
                            s.phase != Phase.Scanning -> "연결하는 중..."
                            s.tryingRelay -> "중계 기기를 찾는 중..."
                            else -> "가습기를 찾는 중..."
                        },
                        style = T.body, textAlign = TextAlign.Center,
                    )
                    Hint(
                        when {
                            s.trying == Via.Cloud -> "클라우드(인터넷)로 연결합니다."
                            s.tryingRelay -> "가습기와 연결된 다른 기기(중계기 모드)를 거쳐 연결합니다."
                            s.connMode == ConnMode.AUTO && s.cloudUser != null -> "가까이 있으면 블루투스로, 아니면 클라우드로 연결합니다."
                            else -> "가습기 전원을 켜고 휴대폰을 가까이 두세요."
                        },
                        align = TextAlign.Center,
                    )
                    // Don't wait for the Bluetooth search: go over the cloud now.
                    if (s.trying == Via.Ble && !s.tryingRelay && s.relayUsable && !s.demo)
                        BigButton("중계 기기로 바로 연결", Modifier.fillMaxWidth(), Kind.Secondary) { a.connectRelay() }
                    if (s.trying == Via.Ble && s.cloudUser != null && !s.demo)
                        BigButton("클라우드로 바로 연결", Modifier.fillMaxWidth(), Kind.Secondary) { a.connectVia(Via.Cloud) }
                }
                s.phase == Phase.Failed -> {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Icon(Ic.warning, null, tint = C.danger, modifier = Modifier.size(20.dp))
                        Text(failText(s), style = T.body, textAlign = TextAlign.Center)
                    }
                    failHint(s)?.let { Hint(it, align = TextAlign.Center) }
                    val relayFailed = s.message?.contains("중계") == true
                    val (label, act) = when (s.problem) {
                        Problem.BluetoothOff -> "블루투스 켜기" to a::enableBluetooth
                        Problem.NoPermission -> "권한 허용" to a::requestPermissions
                        Problem.Auth -> "PoP 확인" to openSettings
                        Problem.NoCloud, Problem.CloudAuth -> "클라우드 계정 확인" to openSettings
                        else -> "다시 시도" to (if (relayFailed && s.relayUsable) a::connectRelay else a::connect)
                    }
                    BigButton(label, Modifier.fillMaxWidth(), onClick = act)
                    // The other way, if there is one.
                    val cloudFailed = s.problem in listOf(Problem.CloudAuth, Problem.Offline, Problem.NoCloud) || s.connMode == ConnMode.CLOUD
                    if (!s.demo && cloudFailed && s.permsOk) BigButton("블루투스로 연결", Modifier.fillMaxWidth(), Kind.Secondary) { a.connectVia(Via.Ble) }
                    if (!s.demo && s.relayUsable && s.permsOk && !relayFailed) BigButton("중계 기기로 연결", Modifier.fillMaxWidth(), Kind.Secondary) { a.connectRelay() }
                    if (!s.demo && !cloudFailed && s.cloudUser != null) BigButton("클라우드로 연결", Modifier.fillMaxWidth(), Kind.Secondary) { a.connectVia(Via.Cloud) }
                }
                else -> {
                    when {
                        ConnMode.first(s.connMode) == Via.Cloud -> {
                            Text("클라우드로 가습기에 연결합니다.", style = T.body, textAlign = TextAlign.Center)
                            Hint("가습기가 Wi‑Fi에 연결돼 있으면 어디서든 조작할 수 있습니다.", align = TextAlign.Center)
                        }
                        s.connMode == ConnMode.AUTO && s.cloudUser != null -> {
                            Text("가습기에 연결합니다.", style = T.body, textAlign = TextAlign.Center)
                            Hint("가까이 있으면 블루투스, 멀리 있으면 클라우드로 연결됩니다.", align = TextAlign.Center)
                        }
                        else -> {
                            Text("블루투스로 가습기에 연결합니다.", style = T.body, textAlign = TextAlign.Center)
                            Hint("인터넷 없이 휴대폰과 가습기가 직접 연결됩니다.", align = TextAlign.Center)
                        }
                    }
                    BigButton("연결하기", Modifier.fillMaxWidth(), onClick = a::connect)
                }
            }
        }
    }
}

private fun failText(s: UiState) = when (s.problem) {
    Problem.BluetoothOff -> "블루투스가 꺼져 있습니다."
    Problem.NoPermission -> "근처 기기 권한이 필요합니다."
    Problem.NotFound -> if (s.message?.contains("중계") == true) "중계 기기를 찾지 못했습니다." else "가습기를 찾지 못했습니다."
    Problem.Auth -> "보안 확인(PoP)에 실패했습니다."
    Problem.NoCloud -> "클라우드 계정이 없습니다."
    Problem.CloudAuth -> "클라우드 로그인에 실패했습니다."
    Problem.Offline -> s.message ?: "가습기가 인터넷에 연결돼 있지 않습니다."
    else -> if (s.connMode == ConnMode.CLOUD) "클라우드로 연결하지 못했습니다." else "블루투스로 연결하지 못했습니다."
}

private fun failHint(s: UiState): String? = when (s.problem) {
    Problem.NotFound, Problem.Other -> if (s.message?.contains("중계") == true) "가습기와 블루투스로 연결된 기기에서 앱을 열고 설정 › 연결 방식의 ‘중계기 모드’를 켜 주세요. 두 기기를 가까이 두세요." else "다른 기기가 가습기에 블루투스로 연결 중이면 그 기기에서 중계기 모드를 켜고 ‘중계 기기로 연결’을 눌러 주세요. 기기와 거리가 멀 수도 있습니다. 기기가 꺼져 있으면 전원 버튼을 1.5초 눌러 켜 주세요. Wi‑Fi를 바꾼 뒤부터 안 잡히면 양쪽 버튼을 2초 눌러 Wi‑Fi를 초기화해 주세요."
    Problem.Auth -> "설정 › 고급에서 PoP 값을 확인해 주세요."
    Problem.NoCloud -> "설정 › 연결 방식에서 클라우드 계정을 넣으면 Wi‑Fi로 연결된 가습기를 어디서든 조작할 수 있습니다."
    Problem.CloudAuth -> "설정 › 연결 방식에서 아이디와 비밀번호를 다시 넣어 주세요."
    Problem.Offline -> "가습기가 전원·Wi‑Fi에 연결돼 있는지 확인해 주세요. 근처라면 블루투스로 연결한 뒤 설정 › Wi‑Fi에서 연결할 수 있습니다."
    else -> null
}

@Composable
private fun WaterLowBanner(s: UiState) {
    // The humidifier keeps reporting "Water Low" after a refill until something resets it, even while it
    // runs again (2026-12-07: refilled, turned on with the button, misting, still true). When the water
    // really is low it switches itself off within seconds (seen 18:42), so only "off + low" means it.
    if (!s.bool("Water Low") || s.bool("Power")) return
    Banner(
        "물이 부족해 가습기가 꺼졌습니다. 물을 채운 뒤 본체 전원 버튼으로 다시 켜 주세요.",
        extra = "채우고 켰는데도 계속 뜨면 가습기를 Wi‑Fi에 연결해 주세요. 상태가 다시 맞춰져요.",
    )
}

// ================================================================ preset card ==

@Composable
private fun PresetCard(s: UiState, a: Actions, disabled: Boolean) {
    // Which preset number (1..4) a 1-second hold asked to delete.
    var confirmDelete by remember { mutableStateOf<Int?>(null) }
    val current = s.str("Mist Preset")
    val isAppPreset = current == "App Preset"
    val appOn = isAppPreset && s.appModeOn
    val used = (1..4).filter { s.params["Preset $it Use"] != false }
    val selected = current?.removePrefix("Preset ")?.toIntOrNull()?.takeIf { it in used && !isAppPreset }
    val busy = s.switching

    Card {
        SectionTitle("기본 모드", Ic.tune)
        Dim(disabled || busy) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    used.forEachIndexed { i, n ->
                        val sel = n == selected
                        Box(
                            Modifier.weight(1f).height(40.dp).clip(R4)
                                .background(if (sel) C.text else C.card)
                                .border(1.dp, if (sel) C.text else C.line, R4)
                                .holdToAsk(!disabled && !busy) {
                                    if (used.size <= 1) a.toast("기본 모드는 하나 이상 있어야 합니다.") else confirmDelete = n
                                }
                                .clickable(enabled = !sel) { a.setAndReload(mapOf("Mist Preset" to "Preset $n")) },
                            contentAlignment = Alignment.Center,
                        ) { Text("${i + 1}", style = if (sel) T.bodyM else T.body, color = if (sel) C.onText else C.text) }
                    }
                    if (used.size < 4) AddTile(true) {
                        val next = (1..4).first { it !in used }
                        a.setAndReload(mapOf("Preset $next Use" to true, "Mist Preset" to "Preset $next") + DEFAULT_PRESET_PARAMS)
                    }
                    // 앱 모드: kept in the app and shared between devices, not in the humidifier's slots.
                    Box(
                        Modifier.weight(1f).height(40.dp).clip(R4)
                            .background(if (appOn) C.text else C.card)
                            .border(1.dp, if (appOn) C.text else C.line, R4)
                            .clickable(enabled = !appOn) { a.applyAppMode() },
                        contentAlignment = Alignment.Center,
                    ) { Text("앱", style = if (appOn) T.bodyM else T.body, color = if (appOn) C.onText else C.text) }
                }
                if (isAppPreset && !appOn) Hint("커스텀 모드 적용 중 · 번호를 누르면 기본 모드로 돌아갑니다.", maxLines = 1)
            }
        }
        if (!isAppPreset || appOn) {
            Divider()
            Box {
                Dim(disabled || busy) {
                    // In the app mode every change is also saved into it.
                    val set: (String, Any) -> Unit = if (appOn) { k, v -> a.editAppMode(mapOf(k to v)) } else a::set
                    val setMany: (Map<String, Any>) -> Unit = if (appOn) a::editAppMode else a::setMany
                    MistFields(get = { s.params[it] }, set = set)
                    Divider()
                    LightFields(get = { s.params[it] }, set = set, setMany = setMany)
                }
                if (busy) CircularProgressIndicator(color = C.text, strokeWidth = 2.dp, modifier = Modifier.size(28.dp).align(Alignment.Center))
            }
        }
    }
    confirmDelete?.let { n -> ConfirmPopup(
        "모드 삭제", "${used.indexOf(n) + 1}번 모드를 삭제할까요?", "삭제", danger = true,
        onDismiss = { confirmDelete = null },
    ) {
        confirmDelete = null
        if (used.size <= 1) a.toast("기본 모드는 하나 이상 있어야 합니다.")
        else if (n == selected) a.setAndReload(mapOf("Preset $n Use" to false, "Mist Preset" to "Preset ${used.first { it != n }}"))
        else a.setAndReload(mapOf("Preset $n Use" to false))
    } }
}

// ===================================================================== fields ==

private fun Any?.num(def: Int) = (this as? Number)?.toInt() ?: def

/** Mist channel + level sliders (Vendict fields.js: MistFields), one compact row each. */
@Composable
fun MistFields(get: (String) -> Any?, set: (String, Any) -> Unit) {
    val channel = get("Mist Channel") as? String ?: "Both"
    val both = channel == "Both" || channel == "Alternate"
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            RowLabel("분사")
            Segmented(CHANNELS, channel, modifier = Modifier.weight(1f)) { set("Mist Channel", it) }
        }
        if (channel != "Right") ValueSlider(get("Mist Level Left").num(100), 10, 100, label = if (both) "왼쪽" else "분사량") { set("Mist Level Left", it) }
        if (channel != "Left") ValueSlider(get("Mist Level Right").num(100), 10, 100, label = if (both) "오른쪽" else "분사량") { set("Mist Level Right", it) }
    }
}

/** Mood light on/off, mode, brightness and colours (Vendict fields.js: LightFields). */
@Composable
fun LightFields(get: (String) -> Any?, set: (String, Any) -> Unit, setMany: (Map<String, Any>) -> Unit) {
    val mode = get("Light Mode") as? String ?: "Off"
    var picker by remember { mutableIntStateOf(-1) } // 0 = solid, 1..3 = pulse colour

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            RowLabel("무드등")
            Segmented(listOf("Off" to "끔") + LIGHT_MODES, mode, modifier = Modifier.weight(1f)) { set("Light Mode", it) }
        }
        if (mode != "Off") {
            ValueSlider(get("Brightness").num(100), 1, 100, label = "밝기") { set("Brightness", it) }
            if (mode == "Solid") {
                val hue = get("Solid Hue").num(0); val sat = get("Solid Saturation").num(0)
                val quick = SOLID_QUICK.indexOfFirst { (qh, qs) -> (qs == 0 && sat == 0) || (qh == hue && qs == sat) }
                // One-tap colours, then a rainbow button for any other colour.
                BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 2.dp)) {
                    val d = (maxWidth / (SOLID_QUICK.size + 1) - 8.dp).coerceIn(28.dp, 36.dp)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        SOLID_QUICK.forEachIndexed { i, (qh, qs) ->
                            Swatch(hueSat(qh, qs), d, selected = i == quick) { setMany(mapOf("Solid Hue" to qh, "Solid Saturation" to qs)) }
                        }
                        CustomSwatch(hueSat(hue, sat), d, selected = quick < 0) { picker = 0 }
                    }
                }
            }
            if (mode == "Pulse") Row(Modifier.fillMaxWidth().padding(top = 2.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                // Three colour chips: tap the colour to change it, the switch to use it in the cycle.
                for (i in 1..3) {
                    val use = get("Pulse Color $i Use") != false
                    Row(
                        Modifier.weight(1f).height(44.dp).clip(R4).border(1.dp, C.line, R4).padding(start = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.clip(CircleShape).clickable(onClickLabel = "색상 $i 변경") { picker = i }.alpha(if (use) 1f else 0.4f)) {
                            Swatch(hueSat(get("Pulse Color $i") as? Number, get("Pulse Color $i Saturation") as? Number), 26.dp)
                        }
                        Spacer(Modifier.weight(1f))
                        Toggle(use, small = true) { set("Pulse Color $i Use", it) }
                    }
                }
            }
        }
    }
    if (picker >= 0) {
        val p = picker
        val hk = if (p == 0) "Solid Hue" else "Pulse Color $p"
        val sk = if (p == 0) "Solid Saturation" else "Pulse Color $p Saturation"
        ColorPicker(get(hk).num(0), get(sk).num(if (p == 0) 0 else 100), onDismiss = { picker = -1 }) { h, sa ->
            setMany(mapOf(hk to h, sk to sa)); picker = -1
        }
    }
}

// ===================================================================== UV card ==

@Composable
private fun UvCard(s: UiState, a: Actions, disabled: Boolean) {
    // Title and one-line hint stay at the top-left like the other cards; the switch sits beside both.
    // The whole card switches UV on/off, not only the little switch.
    val on = s.bool("UV Sterilize")
    Card(onClick = if (disabled) null else ({ a.set("UV Sterilize", !on) })) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                SectionTitle("UV 라이트", Ic.uv)
                Hint("켜면 듀얼 UV LED가 5분간 살균한 뒤 꺼집니다.", maxLines = 1)
            }
            Toggle(s.bool("UV Sterilize"), small = true, enabled = !disabled) { a.set("UV Sterilize", it) }
        }
    }
}

// ============================================================ custom mode card ==

private fun channelLabel(v: Any?) = CHANNELS.toMap()[v] ?: "양쪽"

fun modeSummary(p: Map<String, Any?>): String {
    val level = ((p["Mist Level Left"] ?: p["Mist Level Right"]) as? Number)?.toInt()?.toString() ?: "-"
    val mode = p["Light Mode"] as? String
    val light = if (mode == null || mode == "Off") "무드등 꺼짐"
    else "무드등 " + (LIGHT_MODES.toMap()[mode] ?: mode) + " " + ((p["Brightness"] as? Number)?.toInt() ?: "-") + "%"
    return "${channelLabel(p["Mist Channel"])} $level% · $light"
}

@Composable
fun ModeSwatch(p: Map<String, Any?>) {
    val ring = Color(0x26000000)
    val m = Modifier.size(28.dp).clip(CircleShape)
    when (val mode = p["Light Mode"] as? String) {
        null, "Off" -> Box(m.background(C.track).border(2.dp, ring, CircleShape), contentAlignment = Alignment.Center) {
            Box(Modifier.size(10.dp, 2.dp).background(C.muted))
        }
        "Rainbow" -> Box(
            m.background(Brush.linearGradient(listOf(0xFFFF3B30, 0xFFFF9500, 0xFFFFCC00, 0xFF34C759, 0xFF30B0FF, 0xFF5856D6, 0xFFAF52DE).map { Color(it) }))
                .border(2.dp, ring, CircleShape),
        )
        "Pulse" -> {
            val cols = (1..3).filter { p["Pulse Color $it Use"] != false }
                .map { hueSat(p["Pulse Color $it"] as? Number, p["Pulse Color $it Saturation"] as? Number) }.ifEmpty { listOf(Color.White) }
            Box(m.background(Brush.linearGradient(if (cols.size > 1) cols else cols + cols)).border(2.dp, ring, CircleShape))
        }
        else -> { mode; Box(m.background(hueSat(p["Solid Hue"] as? Number, p["Solid Saturation"] as? Number)).border(2.dp, ring, CircleShape)) }
    }
}

@Composable
private fun ModeRow(m: CustomMode, applied: Boolean, first: Boolean, onApply: () -> Unit, onHold: () -> Unit, onEdit: () -> Unit) {
    Column {
        if (!first) Divider()
        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                Modifier.weight(1f).clip(R4).holdToAsk(onHold = onHold).clickable(onClick = onApply),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ModeSwatch(m.params)
                Column(Modifier.weight(1f)) {
                    Text(m.name, style = if (applied) T.section else T.bodyM, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(modeSummary(m.params), style = T.hint, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (applied) Text("적용 중", style = T.small, color = C.sub)
            }
            SmallButton("편집", onClick = onEdit)
        }
    }
}

@Composable
private fun CustomModeCard(s: UiState, a: Actions, disabled: Boolean, editMode: (Long?) -> Unit) {
    var showAll by remember { mutableStateOf(false) }
    val modes = s.customModes
    val appliedId = if (s.str("Mist Preset") == "App Preset") s.appliedModeId else null
    fun apply(m: CustomMode) { a.applyMode(m.id); showAll = false }
    var confirmDelete by remember { mutableStateOf<CustomMode?>(null) }

    Card(gap = 4.dp) {
        SectionTitle("커스텀 모드", Ic.sparkle) {
            Text(
                "+ 추가", style = T.sub, color = C.sub,
                modifier = Modifier.clip(R4).clickable {
                    if (modes.size >= CUSTOM_MODE_MAX) a.toast("커스텀 모드는 최대 ${CUSTOM_MODE_MAX}개까지 저장할 수 있습니다.") else editMode(null)
                }.padding(4.dp),
            )
        }
        if (modes.isEmpty()) Hint("분사·무드등 조합을 저장해 두고 한 번에 적용합니다.", maxLines = 1)
        else {
            Dim(disabled) {
                Column {
                    modes.take(10).forEachIndexed { i, m -> ModeRow(m, m.id == appliedId, i == 0, { apply(m) }, { confirmDelete = m }) { editMode(m.id) } }
                }
            }
            if (modes.size > 10) Box(
                Modifier.fillMaxWidth().height(40.dp).clip(R4).border(1.dp, C.line, R4).clickable { showAll = true },
                contentAlignment = Alignment.Center,
            ) { Text("전체 보기 (${modes.size})", style = T.sub) }
            Hint("누르면 적용 · 길게 누르면 삭제 · 본체 버튼은 1번 모드로", maxLines = 1)
        }
    }
    if (showAll) BottomPopup("커스텀 모드", { showAll = false }) {
        Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState())) {
            modes.forEachIndexed { i, m ->
                ModeRow(m, m.id == appliedId, i == 0, { if (!disabled) apply(m) }, { confirmDelete = m }) { showAll = false; editMode(m.id) }
            }
        }
    }
    confirmDelete?.let { m -> ConfirmPopup(
        "커스텀 모드 삭제", "\"${m.name}\" 모드를 삭제할까요?", "삭제", danger = true,
        onDismiss = { confirmDelete = null },
    ) { confirmDelete = null; a.deleteMode(m.id) } }
}

// ================================================================= permission ==

@Composable
private fun PermissionScreen(blocked: Boolean, a: Actions) {
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.weight(1f))
        Image(painterResource(R.drawable.pulsa_device), null, contentScale = ContentScale.Fit, modifier = Modifier.size(240.dp))
        Spacer(Modifier.height(16.dp))
        Text("휴미디 펄사", style = T.name)
        Spacer(Modifier.height(8.dp))
        Text(
            "인터넷 없이 휴대폰 블루투스로 가습기를 직접 제어합니다.\n근처의 가습기를 찾으려면 '근처 기기' 권한이 필요합니다.",
            style = T.body, color = C.sub, textAlign = TextAlign.Center,
        )
        Spacer(Modifier.weight(1f))
        BigButton(if (blocked) "설정에서 권한 허용" else "권한 허용하고 시작", Modifier.fillMaxWidth()) {
            if (blocked) a.openAppSettings() else a.requestPermissions()
        }
        Spacer(Modifier.height(10.dp))
        Hint(if (blocked) "설정 › 권한 › 근처 기기에서 허용해 주세요." else "위치 정보는 사용하지 않습니다.")
        Text(
            "블루투스 없이 원격(클라우드)으로만 사용", style = T.sub, color = C.sub,
            modifier = Modifier.padding(top = 12.dp).clip(RoundedCornerShape(4.dp)).clickable { a.setConnMode(ConnMode.CLOUD) }.padding(8.dp),
        )
        Spacer(Modifier.height(16.dp))
    }
}

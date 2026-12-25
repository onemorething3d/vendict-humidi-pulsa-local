package io.github.onemorething3d.pulsa.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import io.github.onemorething3d.pulsa.BuildConfig
import io.github.onemorething3d.pulsa.UiState
import io.github.onemorething3d.pulsa.OtaPhase
import io.github.onemorething3d.pulsa.ConnMode
import io.github.onemorething3d.pulsa.Via
import io.github.onemorething3d.pulsa.WifiEntry
import java.util.Locale

/** Settings (Vendict: humidyPulsa/[deviceId]/setting), plus the Bluetooth-only extras. */
@Composable
fun SettingsScreen(s: UiState, a: Actions, openBatteryLog: () -> Unit = {}, close: () -> Unit) {
    var rename by remember { mutableStateOf(false) }
    var reboot by remember { mutableStateOf(false) }
    var link by remember { mutableStateOf(false) }
    var forget by remember { mutableStateOf(false) }
    var pop by remember { mutableStateOf(false) }
    var logOpen by remember { mutableStateOf(false) }
    var cloud by remember { mutableStateOf(false) }
    var wifiSheet by remember { mutableStateOf(false) }
    var wifiAdd by remember { mutableStateOf(false) }
    var wifiSync by remember { mutableStateOf(false) }
    var wifiListOpen by remember { mutableStateOf(false) }
    var wifiOpen by remember { mutableStateOf(false) }
    var wifiEdit by remember { mutableStateOf<WifiEntry?>(null) }
    val ctx = LocalContext.current

    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        Header("설정", onBack = close)
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).wrapContentWidth().widthIn(max = 640.dp).padding(start = 16.dp, end = 16.dp, top = 24.dp, bottom = 40.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // 디바이스 별칭
            Card(padding = 0.dp, gap = 0.dp) {
                MenuRow("디바이스 별칭", s.name, enabled = s.connected) { rename = true }
                Divider()
                if (s.connected) MenuRow("연결 끊기") { a.disconnect() } else MenuRow("지금 연결", enabled = !s.busy) { a.connect(); close() }
            }

            // Each switch card toggles when tapped anywhere on it (like the UV card).
            if (s.params.containsKey("Battery Saver")) Card(padding = 16.dp, gap = 8.dp, onClick = if (s.connected) ({ a.set("Battery Saver", !s.bool("Battery Saver")) }) else null) {
                SwitchRow("배터리 절약모드", s.bool("Battery Saver"), enabled = s.connected, onChange = { a.set("Battery Saver", it) }) {
                    Hint("Wi‑Fi 없이 안 쓰면 절전해요.\n전원 버튼을 길게 눌러 다시 켜요.")
                }
            }

            Card(padding = 0.dp, gap = 0.dp) {
                MenuRow(
                    "배터리 예측·기록",
                    if (s.power.learnedAt > 0) "학습 " + java.text.SimpleDateFormat("M/d", Locale.KOREA).format(java.util.Date(s.power.learnedAt)) else "학습 전",
                    onClick = openBatteryLog,
                )
            }

            // 연결 방식: Bluetooth (straight, or through a tablet that keeps the humidifier) and the cloud
            Card(padding = 0.dp, gap = 0.dp) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("연결 방식", style = T.section, modifier = Modifier.weight(1f))
                        // What this screen is on right now: direct Bluetooth, through a relay, or the cloud.
                        Text(
                            when {
                                !s.connected -> "연결 안 됨"
                                s.via == Via.Cloud -> "지금: 클라우드"
                                s.relay -> "지금: 중계 기기 거쳐"
                                else -> "지금: 블루투스 직접"
                            },
                            style = T.sub, color = C.sub,
                        )
                    }
                    val first = ConnMode.first(s.connMode)
                    val fallback = ConnMode.fallback(s.connMode)
                    SubLabel("먼저 연결")
                    Segmented(listOf(Via.Ble to "블루투스", Via.Cloud to "클라우드"), first) { a.setConnMode(ConnMode.of(it, fallback)) }
                    SwitchRow(
                        if (first == Via.Ble) "안 되면 클라우드로 연결" else "안 되면 블루투스로 연결", fallback,
                        modifier = Modifier.fillMaxWidth().clip(R4).clickable { a.setConnMode(ConnMode.of(first, !fallback)) }.padding(vertical = 4.dp),
                        onChange = { a.setConnMode(ConnMode.of(first, it)) },
                    ) {
                        Hint(when (s.connMode) {
                            ConnMode.BLE -> "블루투스로만 연결해요(가습기 직접,\n안 보이면 중계 기기 거쳐). 인터넷이 필요 없어요."
                            ConnMode.CLOUD -> "클라우드로만 연결해요.\n가습기가 Wi‑Fi에 있어야 해요."
                            ConnMode.CLOUD_FIRST -> "클라우드로 먼저 연결하고\n안 되면 블루투스로 찾아요."
                            else -> "블루투스로 먼저 찾아보고(가습기 직접,\n안 보이면 중계 기기) 없으면 클라우드로 연결해요."
                        } + if (s.cloudUser == null && s.connMode != ConnMode.BLE) "\n클라우드 계정을 먼저 넣어 주세요." else "")
                    }
                }
                Divider()
                // Relay (Relay.kt): use one when the humidifier is held by another device; offer one while holding it.
                Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 16.dp)) { SubLabel("중계 (다른 기기 거쳐 연결)") }
                Column(Modifier.fillMaxWidth().clickable(enabled = !s.bleKeep) { a.setRelayOk(!s.relayOk) }.padding(16.dp)) {
                    SwitchRow("자동으로 중계 기기 거쳐 연결", s.relayOk && !s.bleKeep, enabled = !s.bleKeep, onChange = { a.setRelayOk(it) }) {
                        Hint(
                            if (s.bleKeep) "상시 기록 중인 기기는\n가습기에 직접만 연결해요."
                            else "블루투스로 가습기가 안 보이고\n중계 기기가 보이면 그 기기를 거쳐요."
                        )
                    }
                }
                Divider()
                Column(Modifier.fillMaxWidth().clickable { a.setRelayHost(!s.relayHost) }.padding(16.dp)) {
                    SwitchRow("중계기 모드 (이 기기가 중계)", s.relayHost, onChange = { a.setRelayHost(it) }) {
                        Hint(
                            if (s.relayHost && s.connected && s.via == Via.Ble && !s.relay) "지금 중계 중이에요. 다른 기기가\n이 기기를 거쳐 가습기에 연결할 수 있어요."
                            else if (s.relayHost) "가습기와 블루투스로 직접 연결되면\n중계를 시작해요."
                            else "가습기와 블루투스로 연결돼 있는 동안\n다른 기기가 이 기기를 거쳐 연결해요."
                        )
                    }
                }
                Divider()
                MenuRow("클라우드 계정", if (s.cloudChecking) "확인 중…" else s.cloudUser?.let(::maskUser) ?: "없음") { cloud = true }
                if (!s.demo) {
                    Divider()
                    // One-off switches (the setting above stays): every way but the one in use.
                    val onDirect = s.connected && s.via == Via.Ble && !s.relay
                    val onRelay = s.connected && s.relay
                    val onCloud = s.connected && s.via == Via.Cloud
                    val rows = buildList<@Composable () -> Unit> {
                        if (!onDirect) add { MenuRow("지금 블루투스로 직접 연결", enabled = !s.busy) { a.connectVia(Via.Ble) } }
                        if (!onRelay && s.relayUsable) add { MenuRow("지금 중계 기기로 연결", enabled = !s.busy) { a.connectRelay() } }
                        if (!onCloud) add { MenuRow("지금 클라우드로 연결", if (s.cloudUser == null) "계정 필요" else null, enabled = s.cloudUser != null && !s.busy) { a.connectVia(Via.Cloud) } }
                    }
                    rows.forEachIndexed { i, row -> if (i > 0) Divider(); row() }
                }
            }

            Card(padding = 16.dp, gap = 8.dp, onClick = { a.setAutoConnect(!s.autoConnect) }) {
                SwitchRow("앱을 열면 자동 연결", s.autoConnect, onChange = { a.setAutoConnect(it) }) {
                    Hint(if (s.connMode == ConnMode.CLOUD) "클라우드로 바로 연결해요." else "저장된 가습기에 바로 연결해요.")
                }
            }

            // Wi-Fi: hand the humidifier a network over Bluetooth, and keep networks on the phone.
            Card(padding = 0.dp, gap = 0.dp) {
                // Folded by default: the summary on the header row is what most visits need.
                Row(
                    Modifier.fillMaxWidth().clickable { wifiOpen = !wifiOpen }.padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Wi‑Fi", style = T.section, modifier = Modifier.weight(1f))
                    Text(
                        if (s.via == Via.Ble && !s.relay && s.deviceWifi != null) s.deviceWifi!! else "저장 ${s.savedWifi.size}개",
                        style = T.sub, color = C.sub, maxLines = 1, modifier = Modifier.padding(end = 8.dp).widthIn(max = 200.dp),
                    )
                    Icon(Ic.chevron, null, tint = C.sub, modifier = Modifier.size(16.dp).rotate(if (wifiOpen) 90f else 0f))
                }
                AnimatedVisibility(wifiOpen) {
                    Column {
                        Divider()
                    MenuRow("가습기 Wi‑Fi 연결", if (s.via == Via.Ble && !s.relay) s.deviceWifi ?: "" else if (s.relay) "중계 기기 거쳐" else "블루투스 연결 필요", enabled = s.via == Via.Ble && s.connected) {
                        wifiSheet = true
                    }
                    Divider()
                    MenuRow("저장된 Wi‑Fi", "${s.savedWifi.size}개") { wifiListOpen = !wifiListOpen }
                    AnimatedVisibility(wifiListOpen) {
                        Column(Modifier.padding(start = 16.dp, end = 8.dp, bottom = 8.dp)) {
                            for (w in s.savedWifi) Row(
                                Modifier.fillMaxWidth().heightIn(min = 44.dp).clip(R4).clickable { wifiEdit = w }.padding(end = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(w.ssid, style = T.body, modifier = Modifier.weight(1f), maxLines = 1)
                                if (w.hidden) Text("숨김", style = T.hint, color = C.sub, modifier = Modifier.padding(end = 8.dp))
                                Icon(Ic.chevron, null, tint = C.sub, modifier = Modifier.size(16.dp))
                            }
                            Text("+ Wi‑Fi 추가", style = T.sub, modifier = Modifier.clip(R4).clickable { wifiAdd = true }.padding(vertical = 10.dp, horizontal = 0.dp))
                        }
                    }
                    Divider()
                    Column(Modifier.fillMaxWidth().clickable { a.setAutoWifi(!s.autoWifi) }.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        SwitchRow("저장된 Wi‑Fi에 자동 연결", s.autoWifi, onChange = { a.setAutoWifi(it) }) {
                            Hint("가습기가 Wi‑Fi에 없으면\n저장된 Wi‑Fi를 넣어 줘요.\n센 신호부터, 숨김은 나중에 시도해요.")
                        }
                    }
                    if (s.syncAvailable) {
                        Divider()
                        MenuRow(
                            "다른 기기와 Wi‑Fi 공유",
                            when { !s.syncOn -> "동기화 꺼짐"; s.wifiSyncError != null -> "암호 확인 필요"; s.wifiSyncOn -> "켜짐"; else -> "꺼짐" },
                            enabled = s.syncOn,
                        ) { wifiSync = true }
                    }
                    }
                }
            }

            if (s.syncAvailable) Card(padding = 16.dp, gap = 8.dp, onClick = { a.setSync(!s.syncOn) }) {
                SwitchRow("다른 기기와 동기화", s.syncOn, onChange = { a.setSync(it) }) {
                    Hint("커스텀 모드·색상·배터리 기록을\n폰과 태블릿이 함께 써요.\nWi‑Fi는 ‘Wi‑Fi 공유’를 켜야 해요.")
                }
                if (s.syncOn) Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    val at = s.syncAt?.let { java.text.SimpleDateFormat("M월 d일 HH:mm:ss", java.util.Locale.KOREA).format(java.util.Date(it)) }
                    Hint(
                        when { s.syncing -> "동기화 중…"; s.syncError != null -> s.syncError; at != null -> "마지막 동기화 $at"; else -> "아직 동기화하지 않았습니다." },
                        Modifier.weight(1f), color = if (s.syncError != null && !s.syncing) C.danger else C.sub,
                    )
                    SmallButton("지금 동기화", enabled = !s.syncing) { a.syncNow() }
                }
            }

            Card(padding = 16.dp, gap = 12.dp) {
                Text("화면 모드", style = T.body)
                Segmented(listOf("System" to "시스템", "Light" to "라이트", "Dark" to "다크"), s.theme) { a.setTheme(it) }
            }

            FirmwareCard(s, a)

            // 기기 정보
            Card(padding = 0.dp, gap = 0.dp) {
                Column(Modifier.padding(horizontal = 16.dp)) {
                    Text("기기 정보", style = T.section, modifier = Modifier.padding(top = 16.dp, bottom = 4.dp))
                    InfoRow("모델", "휴미디 펄사")
                    InfoRow("연결 상태", when {
                        s.connected && s.demo -> "데모"
                        s.connected && s.via == Via.Cloud -> "클라우드 연결됨"
                        s.connected && s.relay -> "다른 기기 거쳐 연결됨"
                        s.connected -> "블루투스 연결됨"
                        s.busy -> "연결 중"
                        else -> "연결 안 됨"
                    })
                    s.batteryVolts?.let { InfoRow("배터리 전압", String.format(Locale.KOREA, "%.2fV", it)) }
                    s.batteryEta?.let { e ->
                        if (e.minutes != null && !e.full) InfoRow(
                            if (e.charging) "완충까지" else "예상 사용 시간",
                            "약 " + io.github.onemorething3d.pulsa.BatteryEstimate.text(e.minutes) +
                                (io.github.onemorething3d.pulsa.BatteryEstimate.endsAt(e.minutes)?.let { if (e.charging) " ($it 완충)" else " ($it)" } ?: ""),
                        )
                        InfoRow("예상 소비전력", String.format(Locale.KOREA, "약 %.1fW", e.watts))
                    }
                    InfoRow("블루투스 주소", s.savedDevice ?: "-", last = true)
                }
            }

            Card(padding = 0.dp, gap = 0.dp) {
                // Over Bluetooth the firmware refuses it ("only device params are writable over BLE").
                MenuRow("가습기 다시 시작", if (s.connected && s.via != Via.Cloud) "클라우드 연결 때만" else null, enabled = s.connected && s.via == Via.Cloud) { reboot = true }
                Divider()
                // Needs a direct Bluetooth link (the humidifier signs the challenge) and the cloud login.
                val linkReady = s.connected && s.via == Via.Ble && !s.relay && s.cloudUser != null
                MenuRow(
                    "계정 연결 시험",
                    when {
                        s.linking -> "연결 중…"
                        s.cloudUser == null -> "클라우드 계정 필요"
                        !(s.connected && s.via == Via.Ble && !s.relay) -> "블루투스 직접 연결 때만"
                        else -> null
                    },
                    enabled = linkReady && !s.linking,
                ) { link = true }
                Divider()
                MenuRow("PoP", if (s.customPop) "직접 입력" else "기본값") { pop = true }
                Divider()
                MenuRow("연결 기록", "${s.log.size}줄") { logOpen = !logOpen }
                AnimatedVisibility(logOpen) {
                    Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp)) {
                        Column(
                            Modifier.fillMaxWidth().heightIn(max = 260.dp).clip(R4).background(C.track)
                                .verticalScroll(rememberScrollState()).padding(12.dp),
                        ) {
                            if (s.log.isEmpty()) Hint("(비어 있음)")
                            for (line in s.log.take(120)) Text(line, style = T.hint.copy(fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 15.sp))
                        }
                        Text(
                            "기록 복사", style = T.sub,
                            modifier = Modifier.padding(top = 8.dp).clip(R4).clickable(enabled = s.log.isNotEmpty()) {
                                val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                cm.setPrimaryClip(ClipData.newPlainText("펄사 기록", s.log.reversed().joinToString("\n")))
                                a.toast("연결 기록을 복사했습니다.")
                            }.padding(4.dp),
                        )
                    }
                }
            }

            if (s.savedDevice != null) Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text("저장된 기기 지우기", style = T.sub, color = C.danger, modifier = Modifier.clip(R4).clickable { forget = true }.padding(8.dp))
            }
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("펄사 ${BuildConfig.VERSION_NAME}", style = T.hint)
            }
        }
    }

    if (rename) EditNamePopup(s, a) { rename = false }
    if (reboot) ConfirmPopup(
        "가습기를 다시 시작할까요?", "잠깐 연결이 끊겼다가 자동으로 다시 연결합니다. 설정은 그대로 유지됩니다.", "다시 시작",
        onDismiss = { reboot = false },
    ) { a.reboot(); reboot = false }
    if (link) ConfirmPopup(
        "가습기를 클라우드 계정에 연결해 볼까요?",
        "벤딕트 앱이 등록할 때 하는 계정 연결만 시험합니다. Wi‑Fi는 보내지 않고 설정도 바꾸지 않습니다. 결과는 연결 기록에 남습니다.",
        "연결 시험",
        onDismiss = { link = false },
    ) { a.linkAccount(); link = false }
    if (forget) ConfirmPopup(
        "저장된 기기를 지우시겠습니까?", "다음 연결 때 근처의 가습기를 새로 찾습니다.", "지우기", danger = true,
        onDismiss = { forget = false },
    ) { a.forgetDevice(); forget = false }
    if (pop) PopPopup(s, a) { pop = false }
    if (cloud) CloudPopup(s, a) { cloud = false }
    if (wifiSheet) WifiSheet(s, a) { wifiSheet = false; a.clearWifiResult() }
    if (wifiAdd) WifiEditPopup(null, a) { wifiAdd = false }
    if (wifiSync) WifiSyncPopup(s, a) { wifiSync = false }
    s.wifi.needBack?.let { back -> NeedBackPopup(back, a) }
    wifiEdit?.let { w -> WifiEditPopup(w, a) { wifiEdit = null } }
}

/** Share saved Wi-Fi through the sync server, locked with a passphrase only the owner's devices know. */
@Composable
private fun WifiSyncPopup(s: UiState, a: Actions, close: () -> Unit) {
    var p1 by remember { mutableStateOf("") }
    var p2 by remember { mutableStateOf("") }
    var askReset by remember { mutableStateOf(false) }
    val okPass = p1.length >= 8 && p1 == p2
    fun ok() { if (okPass) { a.setWifiPass(p1); close() } }
    BottomPopup("다른 기기와 Wi‑Fi 공유", close) {
        Text(
            "저장된 Wi‑Fi(비밀번호 포함)를 폰·태블릿이 함께 씁니다. 이 기기에서 아래 암호로 잠근 뒤 동기화 서버(Cloudflare)에 올리므로, " +
                "서버에는 풀 수 없는 암호문만 남습니다. 다른 기기에서도 같은 암호를 한 번 넣어 주세요. 암호는 다시 볼 수 없으니 기억해 두세요.",
            style = T.body, color = C.sub, modifier = Modifier.padding(bottom = 12.dp),
        )
        when {
            s.wifiSyncError != null -> Hint(s.wifiSyncError + ". 다른 기기에서 쓴 암호를 넣어 주세요.", color = C.danger)
            s.wifiSyncOn -> Hint("켜져 있어요. 암호를 바꾸려면 ‘이 기기 목록으로 새로 시작’을 쓰세요.")
        }
        Box(Modifier.height(8.dp))
        TextInput(p1, { p1 = it }, "암호(8자 이상)", password = true, onDone = {})
        Box(Modifier.height(8.dp))
        TextInput(p2, { p2 = it }, "암호 한 번 더", password = true, onDone = ::ok)
        if (p2.isNotEmpty() && p1 != p2) Hint("두 암호가 달라요.", color = C.danger)
        Row(Modifier.padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (s.wifiSyncOn) BigButton("끄기", Modifier.weight(1f), Kind.Secondary) { a.setWifiPass(null); close() }
            else BigButton("취소", Modifier.weight(1f), Kind.Secondary, onClick = close)
            BigButton(if (s.wifiSyncOn) "암호 저장" else "켜기", Modifier.weight(1f), enabled = okPass, onClick = ::ok)
        }
        if (s.wifiSyncOn) Box(Modifier.fillMaxWidth().padding(top = 8.dp), contentAlignment = Alignment.Center) {
            Text(
                "이 기기 목록으로 새로 시작", style = T.sub, color = C.danger,
                modifier = Modifier.clip(R4).clickable(enabled = okPass) { askReset = true }.padding(8.dp),
            )
        }
    }
    if (askReset) ConfirmPopup(
        "이 기기 목록으로 새로 시작할까요?",
        "서버의 Wi‑Fi 목록을 이 기기 목록으로 바꾸고 새 암호로 잠급니다. 다른 기기에는 새 암호를 넣어야 합니다.", "새로 시작", danger = true,
        onDismiss = { askReset = false },
    ) { a.setWifiPass(p1); a.resetWifiSync(); askReset = false; close() }
}

/** Before switching networks: the humidifier keeps only one, so save the current one to be able to come back. */
@Composable
private fun NeedBackPopup(back: String, a: Actions) {
    var pw by remember { mutableStateOf("") }
    BottomPopup("‘$back’ 비밀번호를 먼저 저장할까요?", { a.wifiJoinCancel() }) {
        Text(
            "가습기는 지금 ‘$back’에 연결돼 있고, Wi‑Fi를 하나만 기억합니다. 새 Wi‑Fi에 연결하지 못하면 원격 제어가 끊기므로, " +
                "‘$back’ 비밀번호를 저장해 두면 실패했을 때 자동으로 되돌립니다.",
            style = T.body, color = C.sub, modifier = Modifier.padding(bottom = 16.dp),
        )
        TextInput(pw, { pw = it }, "‘$back’ 비밀번호", password = true, onDone = { if (pw.isNotEmpty()) a.wifiJoinContinue(pw) })
        Row(Modifier.padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BigButton("그냥 진행", Modifier.weight(1f), Kind.Secondary) { a.wifiJoinContinue(null) }
            BigButton("저장하고 진행", Modifier.weight(1f), enabled = pw.isNotEmpty()) { a.wifiJoinContinue(pw) }
        }
    }
}

private fun maskUser(u: String): String = if (u.length <= 6) u else u.take(3) + "…" + u.takeLast(3)

@Composable
private fun CloudPopup(s: UiState, a: Actions, close: () -> Unit) {
    var user by remember { mutableStateOf(s.cloudUser ?: "") }
    var pw by remember { mutableStateOf("") }
    fun ok() { if (user.isNotBlank() && pw.isNotEmpty()) { a.setCloudLogin(user, pw); close() } }
    BottomPopup("클라우드 계정", close) {
        Text(
            "벤딕트 앱이 쓰는 RainMaker 계정입니다. 이 폰에만 암호화해 저장하고, 가습기 조작에만 씁니다.",
            style = T.body, color = C.sub, modifier = Modifier.padding(bottom = 16.dp),
        )
        TextInput(user, { user = it.trim() }, "아이디(이메일)", onDone = {})
        Box(Modifier.height(8.dp))
        TextInput(pw, { pw = it }, "비밀번호", password = true, onDone = ::ok)
        Row(Modifier.padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BigButton("지우기", Modifier.weight(1f), Kind.Secondary, enabled = s.cloudUser != null) { a.setCloudLogin(null, null); close() }
            BigButton("확인 후 저장", Modifier.weight(1f), enabled = user.isNotBlank() && pw.isNotEmpty(), onClick = ::ok)
        }
    }
}

/** Add ([w] null) or edit a saved network: password (blank = keep), hidden or not, delete. */
@Composable
private fun WifiEditPopup(w: WifiEntry?, a: Actions, close: () -> Unit) {
    var ssid by remember { mutableStateOf(w?.ssid ?: "") }
    var pw by remember { mutableStateOf("") }
    var hidden by remember { mutableStateOf(w?.hidden ?: true) }
    var askDelete by remember { mutableStateOf(false) }
    fun ok() {
        if (ssid.isBlank()) return
        a.saveWifi(ssid.trim(), if (w != null && pw.isEmpty()) null else pw, hidden); close()
    }
    BottomPopup(if (w == null) "Wi‑Fi 추가" else w.ssid, close) {
        Text(
            if (w == null) "이 폰에 저장해 두고, 가습기를 옮길 때 넣습니다. 가습기는 2.4GHz만 연결됩니다."
            else "비밀번호를 비워 두면 저장된 비밀번호를 그대로 씁니다.",
            style = T.body, color = C.sub, modifier = Modifier.padding(bottom = 16.dp),
        )
        if (w == null) { TextInput(ssid, { ssid = it }, "Wi‑Fi 이름(SSID, 대소문자 그대로)", onDone = {}); Box(Modifier.height(8.dp)) }
        TextInput(pw, { pw = it }, if (w == null) "비밀번호(없으면 비워 두기)" else "새 비밀번호", password = true, onDone = ::ok)
        HiddenToggle(hidden) { hidden = it }
        Row(Modifier.padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (w != null) BigButton("삭제", Modifier.weight(1f), Kind.Secondary) { askDelete = true }
            else BigButton("취소", Modifier.weight(1f), Kind.Secondary, onClick = close)
            BigButton("저장", Modifier.weight(1f), enabled = ssid.isNotBlank(), onClick = ::ok)
        }
    }
    if (askDelete && w != null) ConfirmPopup(
        "‘${w.ssid}’를 지울까요?", "이 폰에 저장된 비밀번호도 함께 지웁니다. 가습기 설정은 바뀌지 않습니다.", "지우기", danger = true,
        onDismiss = { askDelete = false },
    ) { a.removeWifi(w.ssid); askDelete = false; close() }
}

@Composable
private fun HiddenToggle(on: Boolean, onChange: (Boolean) -> Unit) {
    Column(Modifier.padding(top = 12.dp).fillMaxWidth().clip(R4).clickable { onChange(!on) }.padding(vertical = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("숨김 Wi‑Fi", style = T.body, modifier = Modifier.weight(1f))
            Toggle(on, small = true, onChange = onChange)
        }
        Hint("이름을 숨긴 Wi‑Fi는 목록에 보이지 않아도 자동 연결 때 시도합니다.")
    }
}

/** Networks the humidifier can see, plus saved ones it can't (hidden, or maybe out of range). */
@Composable
private fun WifiSheet(s: UiState, a: Actions, close: () -> Unit) {
    LaunchedEffect(Unit) { if (s.wifi.joining == null) a.wifiScan() }
    val w = s.wifi
    var pick by remember { mutableStateOf<String?>(null) }
    var manual by remember { mutableStateOf(false) }
    var ssid by remember { mutableStateOf("") }
    var pw by remember { mutableStateOf("") }
    var save by remember { mutableStateOf(true) }
    var hidden by remember { mutableStateOf(true) }
    val busy = w.scanning || w.joining != null
    val savedBy = s.savedWifi.associateBy { it.ssid }
    val seen = w.aps.map { it.ssid }.toSet()
    // Saved but not in the list: hidden ones first (they never show), then the rest.
    val notSeen = s.savedWifi.filter { it.ssid !in seen }.sortedBy { !it.hidden }
    fun join(name: String, password: String?, asHidden: Boolean = false) {
        a.wifiJoin(name, password, save && password != null, asHidden); pick = null; manual = false; pw = ""
    }

    BottomPopup("가습기 Wi‑Fi 연결", close) {
        Hint("가습기가 찾은 Wi‑Fi예요(2.4GHz만).\n저장된 Wi‑Fi는 누르면 바로 연결해요." + (s.deviceWifi?.let { "\n지금: $it" } ?: ""))
        Hint(
            "주의: 이 앱은 계정 연결을 하지 않아요.\n바꾼 뒤 다시 켜지면 계정에서 빠질 수 있어요.\nWi‑Fi 변경은 벤딕트 앱을 권장해요.",
            Modifier.padding(top = 6.dp), color = C.danger,
        )
        Box(Modifier.height(12.dp))
        when {
            w.joining != null -> StatusLine((if (w.auto) "자동 연결: " else "") + "‘${w.joining}’에 연결하는 중…")
            w.scanning -> StatusLine("주변 Wi‑Fi를 찾는 중…")
            w.result != null -> Text(w.result, style = T.body, color = if (w.ok) C.text else C.danger, modifier = Modifier.padding(bottom = 8.dp))
        }
        Column(Modifier.fillMaxWidth().heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
            for (ap in w.aps) {
                val saved = savedBy[ap.ssid] != null
                WifiRow(ap.ssid, if (saved) "저장됨" else if (!ap.secured) "공개" else null, bars(ap.rssi), busy) {
                    when {
                        saved -> join(ap.ssid, null)
                        !ap.secured -> join(ap.ssid, "")
                        else -> { pick = ap.ssid; manual = false; pw = "" }
                    }
                }
                if (pick == ap.ssid) PasswordRow(pw, { pw = it }, save, { save = it }) { join(ap.ssid, pw) }
            }
            if (w.scanned && !w.scanning && w.aps.isEmpty()) Hint("이름이 보이는 Wi‑Fi가 없습니다.", Modifier.padding(vertical = 8.dp))
            if (w.hiddenNearby > 0) Hint("이름을 숨긴 Wi‑Fi ${w.hiddenNearby}개가 근처에 있습니다.", Modifier.padding(vertical = 4.dp))
            if (notSeen.isNotEmpty()) {
                Box(Modifier.padding(top = 12.dp)) { SubLabel("저장된 Wi‑Fi (목록에 없음)") }
                for (e in notSeen) WifiRow(e.ssid, if (e.hidden) "숨김" else "안 보임", null, busy) { join(e.ssid, null) }
            }
            if (manual) {
                Box(Modifier.height(8.dp))
                TextInput(ssid, { ssid = it }, "Wi‑Fi 이름(SSID, 대소문자 그대로)", onDone = {})
                HiddenToggle(hidden) { hidden = it }
                PasswordRow(pw, { pw = it }, save, { save = it }) { if (ssid.isNotBlank()) join(ssid.trim(), pw, hidden) }
            }
        }
        Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BigButton("직접 입력", Modifier.weight(1f), Kind.Secondary, enabled = !busy) { manual = true; pick = null; pw = ""; hidden = true }
            BigButton("다시 찾기", Modifier.weight(1f), Kind.Secondary, enabled = !busy) { a.wifiScan() }
        }
    }
}

@Composable
private fun WifiRow(name: String, tag: String?, signal: String?, busy: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(R4).clickable(enabled = !busy, onClick = onClick)
            .padding(vertical = 12.dp, horizontal = 4.dp).alpha(if (busy) 0.5f else 1f),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(name, style = T.body, modifier = Modifier.weight(1f), maxLines = 1)
        if (tag != null) Text(tag, style = T.hint, color = C.sub, modifier = Modifier.padding(end = 8.dp))
        if (signal != null) Text(signal, style = T.hint, color = C.sub)
    }
}

@Composable
private fun StatusLine(text: String) = Row(Modifier.padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    androidx.compose.material3.CircularProgressIndicator(color = C.text, strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
    Text(text, style = T.body)
}

@Composable
private fun PasswordRow(pw: String, onPw: (String) -> Unit, save: Boolean, onSave: (Boolean) -> Unit, go: () -> Unit) {
    Column(Modifier.padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        TextInput(pw, onPw, "비밀번호", password = true, onDone = go)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).clip(R4).clickable { onSave(!save) }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Toggle(save, small = true) { onSave(it) }
                Text("이 폰에 저장", style = T.sub, modifier = Modifier.padding(start = 8.dp))
            }
            SmallButton("연결", onClick = go)
        }
    }
}

/** Signal strength as 1–4 bars. */
private fun bars(rssi: Int) = when { rssi >= -55 -> "▂▄▆█"; rssi >= -67 -> "▂▄▆"; rssi >= -78 -> "▂▄"; else -> "▂" }

@Composable
private fun MenuRow(title: String, value: String? = null, enabled: Boolean = true, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = onClick).padding(horizontal = 16.dp, vertical = 16.dp)
            .alpha(if (enabled) 1f else 0.4f),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = T.body, modifier = Modifier.weight(1f))
        if (value != null) Text(value, style = T.body, color = C.sub, maxLines = 1)
        Icon(Ic.chevron, null, tint = C.sub, modifier = Modifier.size(16.dp))
    }
}

@Composable
private fun InfoRow(title: String, value: String, last: Boolean = false) {
    Column {
        Row(Modifier.fillMaxWidth().padding(vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = T.body, modifier = Modifier.weight(1f))
            Text(value, style = T.body, color = C.sub, maxLines = 1)
        }
        if (!last) Divider()
    }
}

@Composable
private fun TextInput(value: String, onChange: (String) -> Unit, placeholder: String, focus: FocusRequester? = null, password: Boolean = false, onDone: () -> Unit) {
    BasicTextField(
        value, onChange, singleLine = true, textStyle = T.body, cursorBrush = SolidColor(C.text),
        visualTransformation = if (password) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done, keyboardType = if (password) KeyboardType.Password else KeyboardType.Text),
        keyboardActions = KeyboardActions(onDone = { onDone() }),
        modifier = if (focus != null) Modifier.focusRequester(focus) else Modifier,
        decorationBox = { inner ->
            Box(
                Modifier.fillMaxWidth().height(48.dp).border(1.dp, C.line, R4).padding(horizontal = 14.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (value.isEmpty()) Text(placeholder, style = T.body, color = C.muted)
                inner()
            }
        },
    )
}

@Composable
private fun EditNamePopup(s: UiState, a: Actions, close: () -> Unit) {
    var v by remember { mutableStateOf(s.str("Name")?.takeIf { it != "Humidifier" } ?: "") }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { delay(200); runCatching { focus.requestFocus() } }
    fun ok() { a.rename(v.trim().ifEmpty { "휴미디 펄사" }); close() }
    BottomPopup("기기 이름 변경", close) {
        Text("기기 이름(최대 20자)", style = T.body, color = C.sub, modifier = Modifier.padding(bottom = 16.dp))
        TextInput(v, { v = it.take(20) }, "휴미디 펄사", focus, onDone = ::ok)
        Row(Modifier.padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BigButton("취소", Modifier.weight(1f), Kind.Secondary, onClick = close)
            BigButton("수정", Modifier.weight(1f), onClick = ::ok)
        }
    }
}

@Composable
private fun PopPopup(s: UiState, a: Actions, close: () -> Unit) {
    var v by remember { mutableStateOf("") }
    BottomPopup("PoP", close) {
        Text("가습기 보안 확인 값입니다. 보통은 바꿀 필요가 없습니다.", style = T.body, color = C.sub, modifier = Modifier.padding(bottom = 16.dp))
        TextInput(v, { v = it }, "새 PoP", password = true) { if (v.isNotBlank()) { a.setCustomPop(v); close() } }
        Row(Modifier.padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BigButton("기본값으로", Modifier.weight(1f), Kind.Secondary, enabled = s.customPop) { a.setCustomPop(null); close() }
            BigButton("저장", Modifier.weight(1f), enabled = v.isNotBlank()) { a.setCustomPop(v); close() }
        }
    }
}

@Composable
private fun FirmwareCard(s: UiState, a: Actions) {
    val ota = s.ota
    val enabled = !s.demo && s.cloudUser != null && !s.cloudChecking && !ota.busy
    var confirm by remember(ota.update, ota.node) { mutableStateOf(false) }
    val context = LocalContext.current
    Card(padding = 16.dp, gap = 12.dp) {
        Text("펌웨어 업데이트 (OTA)", style = T.section)
        ota.node?.let { node ->
            Hint("클라우드 기기 · ${node.name}")
            node.firmware?.let { InfoRow("현재 버전", it, last = true) }
        }
        when {
            s.demo -> Hint("데모에서는 업데이트할 수 없어요.")
            s.cloudUser == null -> Hint("클라우드 계정을 먼저 설정해 주세요.")
            ota.phase == OtaPhase.Offline || (ota.phase == OtaPhase.Idle && (ota.node?.online == false || s.onWifi == false)) ->
                Hint("가습기가 오프라인이거나 연결을 확인할 수 없어요.")
        }
        ota.update?.takeIf { it.available && ota.phase != OtaPhase.Completed }?.let { update ->
            val size = update.fileSize?.let { " · " + android.text.format.Formatter.formatFileSize(context, it) }.orEmpty()
            Text("새 버전 ${update.version ?: "미표시"}$size", style = T.body)
        }
        val message = when (ota.phase) {
            OtaPhase.Checking -> "업데이트 확인 중…"
            OtaPhase.Current -> "최신 버전이에요."
            OtaPhase.Starting -> "업데이트 요청 중…"
            OtaPhase.Polling -> "업데이트 진행 중 · ${ota.status?.status ?: "triggered"}"
            OtaPhase.Completed -> "업데이트가 완료됐어요."
            OtaPhase.Failed -> ota.status?.let { "업데이트 실패 · ${it.status}" }
            else -> null
        }
        message?.let { Hint(it) }
        ota.status?.additionalInfo?.let { Hint(it) }
        ota.error?.let { Hint(it) }
        SmallButton(if (ota.phase == OtaPhase.Interrupted) "상태 다시 확인" else "업데이트 확인", enabled) { a.checkOta() }
        if (ota.canStart) {
            BigButton("업데이트", Modifier.fillMaxWidth(), enabled = enabled) { confirm = true }
        }
    }
    if (confirm && enabled && ota.canStart) ConfirmPopup(
        "${ota.node?.name} 펌웨어를 업데이트할까요?",
        "업데이트 중에는 가습기의 전원과 Wi‑Fi 연결을 유지해 주세요. 설치 후 가습기가 다시 시작될 수 있어요.",
        "업데이트", onDismiss = { confirm = false },
    ) { confirm = false; a.startOta() }
}

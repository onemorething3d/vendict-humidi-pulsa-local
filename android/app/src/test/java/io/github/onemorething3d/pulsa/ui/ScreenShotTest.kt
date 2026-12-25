package io.github.onemorething3d.pulsa.ui

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.centerLeft
import androidx.compose.ui.test.center
import io.github.onemorething3d.pulsa.ConnMode
import io.github.onemorething3d.pulsa.Phase
import io.github.onemorething3d.pulsa.Problem
import io.github.onemorething3d.pulsa.UiState
import io.github.onemorething3d.pulsa.Via
import io.github.onemorething3d.pulsa.WifiAp
import io.github.onemorething3d.pulsa.WifiUi
import io.github.onemorething3d.pulsa.WifiEntry
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Renders the new screens to PNGs in build/shots so they can be looked at without a phone. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w400dp-h1500dp-hdpi")
class ScreenShotTest {
    @get:Rule val rule = createComposeRule()

    private val params: Map<String, Any?> = mapOf(
        "Name" to "Humidifier", "Power" to true, "Mist Preset" to "Preset 1", "Mist Channel" to "Alternate",
        "Mist Level Left" to 70, "Mist Level Right" to 70, "Light Mode" to "Solid", "Brightness" to 60,
        "Solid Hue" to 205, "Solid Saturation" to 85, "UV Sterilize" to false, "Battery Saver" to false,
        "Battery" to 82, "Charging" to true, "Water Low" to false,
    )

    /** Whole screen including dialogs (Roborazzi draws every window). */
    @OptIn(com.github.takahirom.roborazzi.ExperimentalRoborazziApi::class)
    private fun shot(name: String) {
        File("build/shots").mkdirs()
        com.github.takahirom.roborazzi.captureScreenRoboImage("build/shots/$name.png")
    }

    private fun show(s: UiState, content: @androidx.compose.runtime.Composable () -> Unit) = rule.setContent {
        PulsaTheme(dark = true) { Box(Modifier.fillMaxSize().background(PageBg)) { content() } }
    }

    @Test fun settingsCloudAndWifi() {
        val s = UiState(
            phase = Phase.Connected, params = params, permsOk = true, via = Via.Ble, connMode = ConnMode.AUTO,
            cloudUser = "abcdef123456@example", savedWifi = listOf(WifiEntry("Home_Hidden", true), WifiEntry("Home_WiFi", false), WifiEntry("Cafe_Guest", false)), deviceWifi = "연결 안 됨",
        )
        show(s) { SettingsScreen(s, NoActions) {} }
        rule.waitForIdle()
        shot("settings-top")
        rule.onNodeWithText("Wi‑Fi").performScrollTo()
        rule.waitForIdle()
        shot("settings-folded")
        rule.onNodeWithText("Wi‑Fi").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("저장된 Wi‑Fi").performScrollTo().performClick()
        rule.waitForIdle()
        shot("settings")
    }

    @Test fun wifiSheet() {
        val s = UiState(
            phase = Phase.Connected, params = params, permsOk = true, via = Via.Ble,
            savedWifi = listOf(WifiEntry("Home_Hidden", true), WifiEntry("Home_WiFi", false), WifiEntry("Parents_Hidden", true)),
            wifi = WifiUi(aps = listOf(WifiAp("Home_WiFi", -48, true), WifiAp("Cafe_Guest", -63, false), WifiAp("Office_2G", -80, true)),
                hiddenNearby = 1, scanned = true, result = "가습기가 ‘Home_Hidden’에 연결됐어요.", ok = true),
        )
        show(s) { SettingsScreen(s, NoActions) {} }
        rule.onNodeWithText("Wi‑Fi").performScrollTo().performClick()
        rule.waitForIdle()
        rule.onNodeWithText("가습기 Wi‑Fi 연결").performScrollTo().performClick()
        rule.onNodeWithText("직접 입력").performClick()
        rule.waitForIdle()
        shot("wifi-sheet")
    }

    @Test fun homeViaCloud() {
        val s = UiState(phase = Phase.Connected, params = params, permsOk = true, via = Via.Cloud, connMode = ConnMode.AUTO, cloudUser = "u")
        rule.mainClock.autoAdvance = false // the hero animates forever
        show(s) { MainScreen(s, NoActions) }
        rule.mainClock.advanceTimeBy(2_000)
        shot("home-cloud")
    }

    @Config(sdk = [35], qualifiers = "w400dp-h3400dp-hdpi")
    @Test fun batteryLog() {
        // The real shared log through 2026-12-07 12:17, the model now on the server (learned at 00:00 from
        // 0.57 h after a reset), and a made-up history of a week of learnings.
        val snaps = javaClass.classLoader!!.getResourceAsStream("battery-log-2026-12-07.jsonl")!!.bufferedReader().readLines().mapNotNull(io.github.onemorething3d.pulsa.Snap::parse)
        val now = snaps.maxOf { it.t }
        val inUse = io.github.onemorething3d.pulsa.PowerModel(base = 0.3855, nozzle = 1.1355, bands = listOf(0.95, 0.95, 0.95, 0.95, 0.95, 0.95, 0.95, 0.95, 1.0, 1.0), learnedAt = now - 12 * 3_600_000L - 17 * 60_000L, hours = 0.57)
        val day = 86_400_000L
        val hist = listOf(31.0, 24.0, null, 18.0, 14.0, 11.0, 9.0).mapIndexed { i, e ->
            io.github.onemorething3d.pulsa.FitRecord(now - (7 - i) * day, 2.0 + i * 1.5, e, 2.0, e?.let { it * 0.7 }, 0.25 - i * 0.004, 1.0 - i * 0.01, 0.3)
        }
        val r = io.github.onemorething3d.pulsa.BatteryReports.full(snaps, inUse, now).copy(hist = hist, syncAt = now + 60_000L, upTo = now)
        val s = UiState(
            phase = Phase.Connected, params = params, permsOk = true, via = Via.Ble, cloudUser = "a@b", bgLog = true,
            batteryReport = r, power = inUse,
        )
        show(s) { BatteryLogScreen(s, NoActions) {} }
        shot("battery-log")
    }

    /** Dragging across the battery chart reads the point under the finger; a whole switch row toggles. */
    @Config(sdk = [35], qualifiers = "w400dp-h3400dp-hdpi")
    @Test fun batteryLogDragAndSwitchRow() {
        val snaps = javaClass.classLoader!!.getResourceAsStream("battery-log-2026-12-07.jsonl")!!.bufferedReader().readLines().mapNotNull(io.github.onemorething3d.pulsa.Snap::parse)
        val now = snaps.maxOf { it.t }
        val r = io.github.onemorething3d.pulsa.BatteryReports.full(snaps, io.github.onemorething3d.pulsa.PowerModel(), now)
        val s = UiState(phase = Phase.Connected, params = params, permsOk = true, via = Via.Ble, cloudUser = "a@b", bgLog = false, batteryReport = r)
        var bg: Boolean? = null
        val acts = object : Actions by NoActions { override fun setBgLog(on: Boolean) { bg = on } }
        show(s) { BatteryLogScreen(s, acts) {} }
        fun time() = rule.onNodeWithTag("readout-time").fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.Text].joinToString()
        val before = time()
        rule.onNodeWithTag("flow-chart").performTouchInput { swipe(centerLeft + androidx.compose.ui.geometry.Offset(150f, 0f), center, 300) }
        org.junit.Assert.assertNotEquals(before, time())
        rule.onNodeWithText("기록 설정").performClick()
        // The row's hint text, well away from the switch itself.
        rule.onNodeWithText("15분마다 클라우드로", substring = true).performClick()
        org.junit.Assert.assertEquals(true, bg)
        shot("battery-log-drag")
    }

    @Test fun homeAppMode() {
        val s = UiState(phase = Phase.Connected, params = params + ("Mist Preset" to "App Preset"), permsOk = true, via = Via.Ble,
            appMode = io.github.onemorething3d.pulsa.CustomMode(0, "앱 모드", emptyMap(), "app-mode"), appModeOn = true)
        rule.mainClock.autoAdvance = false
        show(s) { MainScreen(s, NoActions) }
        rule.mainClock.advanceTimeBy(1_000)
        shot("home-app-mode")
    }

    @Test fun homeRed() {
        val s = UiState(phase = Phase.Connected, params = params + ("Solid Hue" to 0) + ("Solid Saturation" to 85) + ("Brightness" to 100), permsOk = true, via = Via.Ble)
        rule.mainClock.autoAdvance = false
        show(s) { MainScreen(s, NoActions) }
        rule.mainClock.advanceTimeBy(1_000)
        shot("home-red")
    }

    @Test fun needBackPopup() {
        val s = UiState(
            phase = Phase.Connected, params = params, permsOk = true, via = Via.Ble, syncAvailable = true, syncOn = true, wifiSyncOn = true,
            savedWifi = listOf(WifiEntry("Home_Hidden", true)), deviceWifi = "Home_WiFi", wifi = WifiUi(needBack = "Home_WiFi"),
        )
        show(s) { SettingsScreen(s, NoActions) {} }
        shot("need-back")
    }

    @Test fun homeBatteryStale() {
        val s = UiState(phase = Phase.Connected, params = params + ("Charging" to false) + ("Battery" to 88), permsOk = true, via = Via.Ble, batteryStale = true)
        rule.mainClock.autoAdvance = false
        show(s) { MainScreen(s, NoActions) }
        rule.mainClock.advanceTimeBy(1_000)
        shot("home-battery-stale")
    }

    @Test fun homeDischarging() {
        val s = UiState(phase = Phase.Connected, params = params + ("Charging" to false) + ("Battery" to 64), permsOk = true, via = Via.Ble)
        rule.mainClock.autoAdvance = false
        show(s) { MainScreen(s, NoActions) }
        rule.mainClock.advanceTimeBy(1_000)
        shot("home-discharging")
    }

    /** Tablet (user 2026-12-08): name at the left edge, battery where the control cards start; on the charger, also the time if unplugged. */
    @Config(sdk = [35], qualifiers = "w1280dp-h800dp-mdpi")
    @Test fun homeTablet() {
        val s = UiState(phase = Phase.Connected, params = params + ("Battery" to 64), permsOk = true, via = Via.Ble)
        rule.mainClock.autoAdvance = false
        show(s) { MainScreen(s, NoActions) }
        rule.mainClock.advanceTimeBy(1_000)
        shot("home-tablet")
    }

    @Test fun searchingWithCloudButton() {
        val s = UiState(phase = Phase.Scanning, trying = Via.Ble, permsOk = true, connMode = ConnMode.AUTO, cloudUser = "u")
        rule.mainClock.autoAdvance = false
        show(s) { MainScreen(s, NoActions) }
        rule.mainClock.advanceTimeBy(1_000)
        shot("searching")
    }

    @Test fun settingsThroughRelay() {
        val s = UiState(phase = Phase.Connected, params = params, permsOk = true, via = Via.Ble, relay = true, connMode = ConnMode.AUTO, cloudUser = "u")
        show(s) { SettingsScreen(s, NoActions) {} }
        rule.waitForIdle()
        rule.onNodeWithText("지금 클라우드로 연결").performScrollTo()
        rule.waitForIdle()
        shot("settings-relay")
    }

    @Test fun relayNotFound() {
        val s = UiState(phase = Phase.Failed, problem = Problem.NotFound, permsOk = true, connMode = ConnMode.AUTO, cloudUser = "u",
            message = "중계 기기를 찾지 못했어요. 가습기와 연결된 기기에서 중계기 모드가 켜져 있는지 확인해 주세요")
        rule.mainClock.autoAdvance = false
        show(s) { MainScreen(s, NoActions) }
        rule.mainClock.advanceTimeBy(1_000)
        shot("relay-not-found")
    }

    @Test fun humidifierNotFound() {
        val s = UiState(phase = Phase.Failed, problem = Problem.NotFound, permsOk = true, connMode = ConnMode.BLE, message = "가습기를 찾지 못했어요")
        rule.mainClock.autoAdvance = false
        show(s) { MainScreen(s, NoActions) }
        rule.mainClock.advanceTimeBy(1_000)
        shot("not-found")
    }

    @Test fun waterLowFlagWhileRunning() {
        // On + "Water Low" (left over after a refill): no banner. Off + "Water Low": the banner.
        val on = UiState(phase = Phase.Connected, params = params + ("Power" to true) + ("Water Low" to true), permsOk = true, via = Via.Ble)
        rule.mainClock.autoAdvance = false
        show(on) { MainScreen(on, NoActions) }
        rule.mainClock.advanceTimeBy(1_000)
        rule.onAllNodesWithText("물이 부족", substring = true).assertCountEquals(0)
        shot("water-low-running")
    }

    @Test fun waterLowAndOff() {
        val off = UiState(phase = Phase.Connected, params = params + ("Power" to false) + ("Water Low" to true), permsOk = true, via = Via.Ble)
        rule.mainClock.autoAdvance = false
        show(off) { MainScreen(off, NoActions) }
        rule.mainClock.advanceTimeBy(1_000)
        rule.onAllNodesWithText("물이 부족", substring = true).assertCountEquals(1)
    }

    @Test fun stuckDeviceState() {
        // v2.50: shown with what the app sent (on) over the frozen "off, water low" read.
        val st = UiState(phase = Phase.Connected, params = params + ("Power" to true) + ("Water Low" to true), permsOk = true, via = Via.Ble, deviceStuck = true)
        rule.mainClock.autoAdvance = false
        show(st) { MainScreen(st, NoActions) }
        rule.mainClock.advanceTimeBy(1_000)
        rule.onAllNodesWithText("상태가 멈춰 있어서", substring = true).assertCountEquals(1)
        rule.onAllNodesWithText("실제로 꺼져 있어요").assertCountEquals(1)
        rule.onAllNodesWithText("상태 다시 맞추기").assertCountEquals(1)
        rule.onAllNodesWithText("물이 부족해", substring = true).assertCountEquals(0)
        shot("stuck")
    }

    @Test fun offline() {
        val s = UiState(phase = Phase.Failed, problem = Problem.Offline, message = "가습기가 Wi‑Fi(인터넷)에 연결돼 있지 않아요",
            permsOk = true, connMode = ConnMode.CLOUD, cloudUser = "u")
        rule.mainClock.autoAdvance = false
        show(s) { MainScreen(s, NoActions) }
        rule.mainClock.advanceTimeBy(1_000)
        shot("offline")
    }
}

private object NoActions : Actions {
    override fun connect() {}
    override fun refresh(pulled: Boolean) {}
    override fun disconnect() {}
    override fun set(name: String, value: Any) {}
    override fun setMany(values: Map<String, Any>) {}
    override fun setAndReload(values: Map<String, Any>) {}
    override fun setAutoConnect(on: Boolean) {}
    override fun forgetDevice() {}
    override fun setCustomPop(v: String?) {}
    override fun enableBluetooth() {}
    override fun requestPermissions() {}
    override fun openAppSettings() {}
    override fun rename(name: String) {}
    override fun reboot() {}
    override fun resyncDevice() {}
    override fun dismissStuck() {}
    override fun linkAccount() {}
    override fun saveMode(id: Long?, name: String, params: Map<String, Any>) = 0L
    override fun deleteMode(id: Long) {}
    override fun applyMode(id: Long) {}
    override fun applyAppMode() {}
    override fun editAppMode(values: Map<String, Any>) {}
    override fun sendLive(values: Map<String, Any>) {}
    override fun toast(msg: String) {}
    override fun setTheme(mode: String) {}
    override fun setSync(on: Boolean) {}
    override fun syncNow() {}
    override fun setConnMode(mode: String) {}
    override fun checkOta() {}
    override fun startOta() {}
    override fun setCloudLogin(user: String?, password: String?) {}
    override fun saveWifi(ssid: String, password: String?, hidden: Boolean) {}
    override fun removeWifi(ssid: String) {}
    override fun setAutoWifi(on: Boolean) {}
    override fun setWifiPass(pass: String?) {}
    override fun resetWifiSync() {}
    override fun wifiJoinContinue(backPassword: String?) {}
    override fun wifiJoinCancel() {}
    override fun wifiScan() {}
    override fun wifiJoin(ssid: String, password: String?, save: Boolean, hidden: Boolean) {}
    override fun connectVia(via: Via) {}
    override fun connectRelay() {}
    override fun clearWifiResult() {}
    override fun loadBatteryReport() {}
    override fun relearnBattery() {}
    override fun clearBatteryLog() {}
    override fun resetBatteryModel() {}
    override fun setBgLog(on: Boolean) {}
    override fun setBleKeep(on: Boolean) {}
    override fun setRelayOk(on: Boolean) {}
    override fun setRelayHost(on: Boolean) {}
}

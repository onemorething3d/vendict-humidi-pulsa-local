package io.github.onemorething3d.pulsa

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.onemorething3d.pulsa.ui.Actions
import io.github.onemorething3d.pulsa.ui.MainScreen
import io.github.onemorething3d.pulsa.ui.PulsaTheme

class MainActivity : ComponentActivity() {
    private val vm: PulsaViewModel by viewModels()
    // ADVERTISE: "중계기 모드" (same "근처 기기" group, so one question).
    private val perms = arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_ADVERTISE)

    private val askPerms = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        val ok = r.values.isNotEmpty() && r.values.all { it }
        // Denied without a rationale = "don't ask again": only the system settings page can help now.
        val blocked = !ok && perms.none { shouldShowRequestPermissionRationale(it) }
        vm.onPermissions(ok, blocked)
    }
    private val askNote = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}
    // No restart needed after a yes: the relay retries by itself (RelayHosting, every 30 s). Restarting the
    // service here used to drop its Bluetooth link to the humidifier.
    private val askAdv = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}
    private val askEnable = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        vm.connect()
    }

    private fun hasPerms() = perms.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
            SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
        )
        if (intent.getBooleanExtra("demo", false)) vm.enableDemo(sync = intent.getBooleanExtra("demoSync", false))
        val actions = object : Actions {
            override fun connect() = if (hasPerms() || vm.canGoWithoutBle()) vm.connect() else askPerms.launch(perms)
            override fun refresh(pulled: Boolean) = vm.refresh(pulled)
            override fun disconnect() = vm.disconnect()
            override fun set(name: String, value: Any) = vm.set(name, value)
            override fun setMany(values: Map<String, Any>) = vm.setMany(values)
            override fun setAndReload(values: Map<String, Any>) = vm.setAndReload(values)
            override fun saveMode(id: Long?, name: String, params: Map<String, Any>) = vm.saveMode(id, name, params)
            override fun deleteMode(id: Long) = vm.deleteMode(id)
            override fun applyMode(id: Long) = vm.applyMode(id)
            override fun applyAppMode() = vm.applyAppMode()
            override fun editAppMode(values: Map<String, Any>) = vm.editAppMode(values)
            override fun sendLive(values: Map<String, Any>) = vm.sendLive(values)
            override fun toast(msg: String) = vm.toastMsg(msg)
            override fun setTheme(mode: String) = vm.setTheme(mode)
            override fun setSync(on: Boolean) = vm.setSync(on)
            override fun syncNow() = vm.syncNow()
            override fun setAutoConnect(on: Boolean) = vm.setAutoConnect(on)
            override fun forgetDevice() = vm.forgetDevice()
            override fun setCustomPop(v: String?) = vm.setCustomPop(v)
            override fun rename(name: String) = vm.rename(name)
            override fun reboot() = vm.reboot()
            override fun resyncDevice() = vm.resyncDevice()
            override fun dismissStuck() = vm.dismissStuck()
            override fun linkAccount() = vm.linkAccount()
            override fun requestPermissions() = askPerms.launch(perms)
            override fun openAppSettings() {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
            }
            override fun setConnMode(mode: String) = vm.setConnMode(mode)
            override fun checkOta() = vm.checkOta()
            override fun startOta() = vm.startOta()
            override fun setCloudLogin(user: String?, password: String?) = vm.setCloudLogin(user, password)
            override fun saveWifi(ssid: String, password: String?, hidden: Boolean) = vm.saveWifi(ssid, password, hidden)
            override fun removeWifi(ssid: String) = vm.removeWifi(ssid)
            override fun setAutoWifi(on: Boolean) = vm.setAutoWifi(on)
            override fun setWifiPass(pass: String?) = vm.setWifiPass(pass)
            override fun resetWifiSync() = vm.resetWifiSync()
            override fun wifiJoinContinue(backPassword: String?) = vm.wifiJoinContinue(backPassword)
            override fun wifiJoinCancel() = vm.wifiJoinCancel()
            override fun wifiScan() = vm.wifiScan()
            override fun wifiJoin(ssid: String, password: String?, save: Boolean, hidden: Boolean) = vm.wifiJoin(ssid, password, save, hidden)
            override fun connectVia(via: Via) = if (via == Via.Ble && !hasPerms()) askPerms.launch(perms) else vm.connectVia(via)
            override fun connectRelay() = if (!hasPerms()) askPerms.launch(perms) else vm.connectRelay()
            override fun clearWifiResult() = vm.clearWifiResult()
            override fun loadBatteryReport() = vm.loadBatteryReport()
            override fun relearnBattery() = vm.relearnBattery()
            override fun clearBatteryLog() = vm.clearBatteryLog()
            override fun resetBatteryModel() = vm.resetBatteryModel()
            override fun setBgLog(on: Boolean) = vm.setBgLog(on)
            override fun setRelayOk(on: Boolean) = vm.setRelayOk(on)
            override fun setRelayHost(on: Boolean) = vm.setRelayHost(on)
            override fun setBleKeep(on: Boolean) {
                if (on && !hasPerms()) { askPerms.launch(perms); return }
                vm.setBleKeep(on)
                // The relay for the phone advertises from here.
                if (on && checkSelfPermission(Manifest.permission.BLUETOOTH_ADVERTISE) != PackageManager.PERMISSION_GRANTED)
                    askAdv.launch(Manifest.permission.BLUETOOTH_ADVERTISE)
                if (!on) return
                // The ongoing notification (Android 13+), and no battery limits so Samsung doesn't stop it.
                if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
                    askNote.launch(Manifest.permission.POST_NOTIFICATIONS)
                val pm = getSystemService(android.os.PowerManager::class.java)
                if (!pm.isIgnoringBatteryOptimizations(packageName)) runCatching {
                    @android.annotation.SuppressLint("BatteryLife")
                    val i = android.content.Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, android.net.Uri.parse("package:$packageName"))
                    startActivity(i)
                }
            }
            override fun enableBluetooth() {
                if (hasPerms()) askEnable.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) else askPerms.launch(perms)
            }
        }
        setContent {
            val s by vm.state.collectAsStateWithLifecycle()
            val dark = when (s.theme) { "Dark" -> true; "Light" -> false; else -> isSystemInDarkTheme() }
            LaunchedEffect(dark) {
                val bar = if (dark) SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                else SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
                enableEdgeToEdge(bar, bar)
            }
            PulsaTheme(dark) { MainScreen(s, actions) }
        }
    }

    override fun onStart() {
        super.onStart()
        vm.onForeground(hasPerms())
        // "상시 블루투스 기록" turned on before v2.32: the relay's permission was never asked.
        if (vm.state.value.bleKeep && hasPerms() && !askedAdv &&
            checkSelfPermission(Manifest.permission.BLUETOOTH_ADVERTISE) != PackageManager.PERMISSION_GRANTED
        ) { askedAdv = true; askAdv.launch(Manifest.permission.BLUETOOTH_ADVERTISE) }
    }
    private var askedAdv = false

    override fun onStop() {
        vm.onBackground()
        super.onStop()
    }
}

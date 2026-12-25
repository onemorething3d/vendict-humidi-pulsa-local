package io.github.onemorething3d.pulsa

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/**
 * Every 15 min (Android's minimum) while the app is closed: read the humidifier over the cloud and add a
 * line to the battery log, then run the daily fit if it is due. Needs the cloud login; does nothing when
 * the humidifier is offline. One small HTTPS read, so the phone's battery hardly notices.
 */
class BatteryWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val prefs = applicationContext.getSharedPreferences("pulsa", Context.MODE_PRIVATE)
        val login = loadCloudLogin(prefs) ?: return Result.success()
        val node = prefs.getString(PulsaViewModel.KEY_CLOUD_NODE, null) ?: return Result.success()
        val log = BatteryLog.get(applicationContext)
        try {
            val api = RainMakerClient(login)
            // The app or the Bluetooth service is logging right now (fresher, over Bluetooth): a cloud read
            // would only add an older copy of the same moment.
            val busy = System.currentTimeMillis() - log.lastWriteAt < 5 * 60_000L
            val online = if (busy) null else api.online(node)
            if (online != null) DeviceNet.set(online)
            if (!busy && online != false) {
                val dev = api.params(node).optJSONObject(Endpoints.DEVICE)
                if (dev != null) {
                    val map = dev.keys().asSequence().associateWith { k -> dev.get(k).takeUnless { it == org.json.JSONObject.NULL } }
                    // Answered through the cloud: on Wi‑Fi (unless the server couldn't say).
                    val withNet = if (online == true) map + (BatteryModel.WIFI to true) else map
                    log.record(System.currentTimeMillis(), withNet, force = true, src = "bg")
                }
            }
        } catch (e: CloudAuthException) {
            return Result.success() // the app will ask for the login again
        } catch (e: Exception) {
            // network hiccup: try next time
        }
        // Include the other device's readings and any reset before today's shared learning.
        val client = if (prefs.getBoolean(PulsaViewModel.KEY_SYNC, true))
            SyncClient(BuildConfig.SYNC_URL, BuildConfig.SYNC_TOKEN) else null
        if (client != null) runCatching {
            BatterySync.exchange(client, log, prefs)
            BatterySync.syncPower(client, log, prefs)
        }
        val learned = log.dailyFitIfDue(prefs)
        if (learned != null && client != null) runCatching { BatterySync.syncPower(client, log, prefs) }
        return Result.success()
    }

    companion object {
        private const val NAME = "pulsa-battery-log"

        fun schedule(ctx: Context, on: Boolean) {
            val wm = WorkManager.getInstance(ctx)
            if (!on) { wm.cancelUniqueWork(NAME); return }
            val req = PeriodicWorkRequestBuilder<BatteryWorker>(15, TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            wm.enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.KEEP, req)
        }
    }
}

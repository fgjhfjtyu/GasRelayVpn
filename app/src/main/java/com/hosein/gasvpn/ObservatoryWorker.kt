package com.hosein.gasvpn

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import org.json.JSONObject
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.TimeUnit

/** Periodic TCP endpoint sampling used by GasRelay's least-latency server choice. */
class ObservatoryWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        val prefs = applicationContext.getSharedPreferences("cfg", Context.MODE_PRIVATE)
        if (!prefs.getBoolean("xray_observatory_enabled", false)) return Result.success()
        val profiles = Profiles.load(prefs)
        if (profiles.isEmpty()) return Result.success()

        // Bound each run so large subscription lists do not monopolize WorkManager's worker thread.
        val batchSize = minOf(100, profiles.size)
        val start = prefs.getInt("xray_observatory_cursor", 0).coerceAtLeast(0) % profiles.size
        val indexes = (0 until batchSize).map { (start + it) % profiles.size }
        val now = System.currentTimeMillis()
        for (index in indexes) {
            val profile = profiles[index]
            val ob = profile.data.optJSONObject("ob") ?: JSONObject()
            val host = ob.optString("server")
            val port = ob.optInt("server_port", 0)
            val started = System.nanoTime()
            val latency = try {
                require(host.isNotBlank() && port in 1..65535)
                Socket().use { socket -> socket.connect(InetSocketAddress(host, port), 1800) }
                TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
            } catch (_: Exception) { -1L }
            profile.data.put("last_ping_ms", latency).put("last_ping_at", now)
        }
        Profiles.save(prefs, profiles)
        prefs.edit().putInt("xray_observatory_cursor", (start + batchSize) % profiles.size).apply()
        return Result.success()
    }
}

object ObservatoryScheduler {
    private const val UNIQUE_WORK = "gasrelay-xray-observatory"

    fun refresh(context: Context) {
        val prefs = context.getSharedPreferences("cfg", Context.MODE_PRIVATE)
        val manager = WorkManager.getInstance(context)
        if (!prefs.getBoolean("xray_observatory_enabled", false)) {
            manager.cancelUniqueWork(UNIQUE_WORK)
            return
        }
        val interval = prefs.getString("xray_observatory_interval", "15")?.toLongOrNull()?.coerceIn(15L, 24L * 60L) ?: 15L
        val constraints = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
        val request = PeriodicWorkRequestBuilder<ObservatoryWorker>(interval, TimeUnit.MINUTES)
            .setConstraints(constraints)
            .build()
        manager.enqueueUniquePeriodicWork(UNIQUE_WORK, ExistingPeriodicWorkPolicy.UPDATE, request)
    }
}

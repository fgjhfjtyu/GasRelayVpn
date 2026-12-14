package com.hosein.gasvpn

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

class SubscriptionUpdateWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        val prefs = applicationContext.getSharedPreferences("cfg", Context.MODE_PRIVATE)
        val subscriptions = SubscriptionManager.readSubscriptions(prefs)
        val now = System.currentTimeMillis()
        val dueIds = (0 until subscriptions.length()).mapNotNull { index ->
            val item = subscriptions.optJSONObject(index) ?: return@mapNotNull null
            if (!item.optBoolean("auto_update", false)) return@mapNotNull null
            val intervalMinutes = item.optLong("interval_minutes", 60L).coerceIn(15L, 30L * 24L * 60L)
            val last = item.optLong("last_updated_at", 0L)
            item.optString("id").takeIf { it.isNotBlank() && (last == 0L || now - last >= TimeUnit.MINUTES.toMillis(intervalMinutes)) }
        }
        if (dueIds.isEmpty()) return Result.success()

        val outcomes = dueIds.map { id ->
            try { SubscriptionManager.update(applicationContext, prefs, id) }
            catch (e: Exception) { "به‌روزرسانی اشتراک $id ناموفق بود: ${e.message}" }
        }
        if (prefs.getBoolean("xray_notify_sub_updates", true)) notifyResult(outcomes)
        return Result.success()
    }

    private fun notifyResult(lines: List<String>) {
        val manager = applicationContext.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, "به‌روزرسانی اشتراک‌ها", NotificationManager.IMPORTANCE_DEFAULT))
        }
        val summary = lines.take(3).joinToString("\n")
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("GasRelay · نتیجهٔ به‌روزرسانی اشتراک")
            .setContentText(summary.take(120))
            .setStyle(NotificationCompat.BigTextStyle().bigText(lines.joinToString("\n")))
            .setAutoCancel(true)
            .build()
        try { manager.notify(4102, notification) } catch (_: SecurityException) { }
    }

    companion object {
        private const val CHANNEL_ID = "gasrelay-subscriptions"
    }
}

object SubscriptionScheduler {
    private const val UNIQUE_WORK = "gasrelay-subscription-updates"

    fun refresh(context: Context) {
        val prefs = context.getSharedPreferences("cfg", Context.MODE_PRIVATE)
        val subscriptions = SubscriptionManager.readSubscriptions(prefs)
        val enabled = (0 until subscriptions.length()).any { subscriptions.optJSONObject(it)?.optBoolean("auto_update", false) == true }
        val manager = WorkManager.getInstance(context)
        if (!enabled) {
            manager.cancelUniqueWork(UNIQUE_WORK)
            return
        }
        val constraints = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
        // WorkManager periodic work has a 15-minute minimum; each item enforces its own interval in doWork().
        val request = PeriodicWorkRequestBuilder<SubscriptionUpdateWorker>(15, TimeUnit.MINUTES)
            .setConstraints(constraints)
            .build()
        manager.enqueueUniquePeriodicWork(UNIQUE_WORK, ExistingPeriodicWorkPolicy.UPDATE, request)
    }
}

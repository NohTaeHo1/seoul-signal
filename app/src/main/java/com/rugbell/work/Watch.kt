package com.rugbell.work

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.rugbell.BuildConfig
import com.rugbell.MainActivity
import com.rugbell.R
import com.rugbell.data.Alarm
import com.rugbell.data.Api
import com.rugbell.data.Checker
import com.rugbell.data.Store
import com.rugbell.widget.RugbellWidget
import java.util.concurrent.TimeUnit

/** Background check every 15 minutes (Android's minimum for periodic work), even when the app is closed. */
class WatchWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val store = Store(applicationContext)
        if (store.watchlist.isEmpty()) return Result.success()
        val r = Checker(Api(BuildConfig.PROXY_URL), store).run()
        r.newAlarms.forEach { Alarms.post(applicationContext, it) }
        RugbellWidget.refresh(applicationContext)
        return if (r.error != null) Result.retry() else Result.success()
    }

    companion object {
        private const val NAME = "rugbell-watch"
        fun schedule(ctx: Context) {
            val req = PeriodicWorkRequestBuilder<WatchWorker>(15, TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(ctx).enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.KEEP, req)
        }
    }
}

object Alarms {
    const val CHANNEL = "alarms"
    const val EXTRA_MINT = "mint"

    fun ensureChannel(ctx: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CHANNEL) == null) {
                nm.createNotificationChannel(NotificationChannel(CHANNEL, "Rug alarms", NotificationManager.IMPORTANCE_HIGH).apply {
                    description = "Liquidity pulls, sell pressure, large sells, sharp drops and holder shifts on tokens you watch"
                    // a short ding-ding-dong, so an alarm in your pocket feels different from a chat message
                    enableVibration(true)
                    vibrationPattern = longArrayOf(0, 120, 90, 120, 90, 450)
                })
            }
        }
    }

    fun canPost(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    fun post(ctx: Context, a: Alarm) {
        ensureChannel(ctx)
        if (!canPost(ctx)) return
        val open = PendingIntent.getActivity(
            ctx, a.mint.hashCode(),
            Intent(ctx, MainActivity::class.java).putExtra(EXTRA_MINT, a.mint).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_bell)
            .setContentTitle(a.title)
            .setContentText(a.detail)
            .setStyle(NotificationCompat.BigTextStyle().bigText(a.detail + "\nData by Coingecko API"))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        try {
            NotificationManagerCompat.from(ctx).notify((a.mint + a.kind.name).hashCode(), n)
        } catch (_: SecurityException) {
        }
    }
}

// SPDX-License-Identifier: LGPL-2.1-or-later
package io.github.mrp1xel.epistola

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.webkit.CookieManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.work.*
import java.io.File
import java.util.concurrent.TimeUnit

class App : Application() {
    val db by lazy { Db(this) }
    val prefs by lazy { Prefs(this) }
    val deviceAccounts by lazy { DeviceAccounts(this) }
    val engine by lazy { Engine(db, filesDir, deviceAccounts) { prefs.accepted } }
    val logos by lazy { SenderLogos(File(cacheDir, "sender-logos"), engine.scope) }
    @Volatile var visible = false

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel("mail", "Nouveaux messages", NotificationManager.IMPORTANCE_DEFAULT))
        engine.onNewMail = { a, ids -> if (!visible) notifyMail(a, ids) }
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) { visible = true; engine.watch() }
            override fun onStop(owner: LifecycleOwner) {
                visible = false; engine.unwatch()
                // Ce qui reste en file part même si l'application est fermée
                WorkManager.getInstance(this@App).enqueueUniqueWork("flush", ExistingWorkPolicy.REPLACE,
                    OneTimeWorkRequestBuilder<SyncWorker>().setInitialDelay(8, TimeUnit.SECONDS).setConstraints(online).build())
            }
        })
        WorkManager.getInstance(this).enqueueUniquePeriodicWork("sync", ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<SyncWorker>(15, TimeUnit.MINUTES).setConstraints(online).build())
    }

    private val online get() = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    private fun notifyMail(a: Account, ids: List<Long>) {
        if (!prefs.notifications) return
        val nm = NotificationManagerCompat.from(this)
        if (!nm.areNotificationsEnabled()) return
        for (m in ids.takeLast(6).mapNotNull { db.message(it) }) {
            val open = Intent(this, MainActivity::class.java).setAction("open").putExtra("message", m.id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                nm.notify(m.id.toInt(), NotificationCompat.Builder(this, "mail").setSmallIcon(R.drawable.ic_notification)
                    .setContentTitle(m.sender).setContentText(m.subject).setSubText(a.name)
                    .setStyle(NotificationCompat.BigTextStyle().bigText(m.subject + "\n" + m.preview)).setAutoCancel(true).setWhen(m.date).setShowWhen(true)
                    .setContentIntent(PendingIntent.getActivity(this, m.id.toInt(), open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)).build())
            } catch (_: SecurityException) {}
        }
    }
}

val Context.app get() = applicationContext as App

class SyncWorker(ctx: Context, p: WorkerParameters) : CoroutineWorker(ctx, p) {
    override suspend fun doWork(): Result {
        val app = applicationContext.app
        if (app.visible) return Result.success()
        // engine.forget évite de réutiliser une connexion coupée pendant la veille
        for (a in app.db.accounts()) { app.engine.forget(a.id); app.engine.syncAccount(a, everything = false) }
        return Result.success()
    }
}

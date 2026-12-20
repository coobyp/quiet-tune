package com.coobyp.quiettune

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Self-updater. 9101 builds every push to github.com/coobyp/quiet-tune and publishes
 * the signed APK + update.json to coobyp.com/quiet-tune/. The app checks on open and every 6 hours.
 * Android only accepts an update signed with the same key, so a bad download can't replace the app.
 */
object Updater {
    const val FEED = "https://coobyp.com/quiet-tune/update.json"
    private const val JOB_ID = 4242

    fun installedCode(ctx: Context): Long = ctx.packageManager.getPackageInfo(ctx.packageName, 0).longVersionCode
    fun installedName(ctx: Context): String = ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "?"

    fun schedule(ctx: Context) {
        val js = ctx.getSystemService(JobScheduler::class.java)
        if (js.getPendingJob(JOB_ID) != null) return
        js.schedule(JobInfo.Builder(JOB_ID, ComponentName(ctx, UpdateJob::class.java))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setPeriodic(6 * 60 * 60 * 1000L)
            .setPersisted(true).build())
    }

    /** Returns a short status line. Runs network work; call off the main thread. */
    fun checkAndInstall(ctx: Context): String {
        val c = URL("$FEED?t=${System.currentTimeMillis() / 60000}").openConnection() as HttpURLConnection
        c.connectTimeout = 15000; c.readTimeout = 15000; c.useCaches = false
        val j = JSONObject(c.inputStream.bufferedReader().readText())
        val code = j.getLong("versionCode")
        if (code <= installedCode(ctx)) return "Up to date (${installedName(ctx)})"
        if (!ctx.packageManager.canRequestPackageInstalls()) {
            notify(ctx, "Update ready", "Open Quiet Tune and tap \"Allow updates\" once.", Intent(ctx, MainActivity::class.java))
            return "Update ${j.optString("versionName")} ready, but updates aren't allowed yet."
        }
        val apk = File(ctx.cacheDir, "update.apk")
        val d = URL(j.getString("url")).openConnection() as HttpURLConnection
        d.connectTimeout = 15000; d.readTimeout = 60000
        val md = MessageDigest.getInstance("SHA-256")
        d.inputStream.use { inp -> apk.outputStream().use { out ->
            val buf = ByteArray(64 * 1024)
            while (true) { val n = inp.read(buf); if (n < 0) break; md.update(buf, 0, n); out.write(buf, 0, n) }
        } }
        val sha = md.digest().joinToString("") { "%02x".format(it) }
        if (!sha.equals(j.getString("sha256"), true)) { apk.delete(); return "Download was damaged, will retry later." }

        val pi = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(ctx.packageName)
            if (android.os.Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = pi.createSession(params)
        pi.openSession(id).use { s ->
            s.openWrite("base.apk", 0, apk.length()).use { out -> apk.inputStream().use { it.copyTo(out) }; s.fsync(out) }
            val cb = PendingIntent.getBroadcast(ctx, id, Intent(ctx, UpdateReceiver::class.java).setPackage(ctx.packageName),
                PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            s.commit(cb.intentSender)
        }
        return "Installing ${j.optString("versionName")}…"
    }

    fun notify(ctx: Context, title: String, text: String, tap: Intent) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("upd", "Updates", NotificationManager.IMPORTANCE_DEFAULT))
        val pi = PendingIntent.getActivity(ctx, 7, tap.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        nm.notify(2, Notification.Builder(ctx, "upd").setContentTitle(title).setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_download_done).setContentIntent(pi).setAutoCancel(true).build())
    }
}

/** Gets the install result. If Android wants a tap to confirm, ask with a notification (and try to show it now). */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) {
        when (i.getIntExtra(PackageInstaller.EXTRA_STATUS, -999)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = i.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                Updater.notify(ctx, "Quiet Tune update ready", "Tap to install the new version.", confirm)
                try { ctx.startActivity(Intent(confirm).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {}
            }
            PackageInstaller.STATUS_SUCCESS -> {}
            else -> {}
        }
    }
}

class UpdateJob : JobService() {
    override fun onStartJob(p: JobParameters): Boolean {
        Thread {
            try { Updater.checkAndInstall(this) } catch (_: Exception) {}
            jobFinished(p, false)
        }.start()
        return true
    }
    override fun onStopJob(p: JobParameters) = true
}

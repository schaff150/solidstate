package io.github.schaff150.solidstate

import android.app.Activity
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import java.io.File
import java.io.IOException
import java.lang.ref.WeakReference
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The updater's dealings with Android: who installed this copy, the "Install unknown apps" permission,
 * reading the downloaded file, and the framework's own PackageInstaller (no extra libraries). The
 * screen in front is held weakly, and let go when it goes, so nothing here keeps it alive.
 */
class UpdaterAndroid(private val context: Context) : UpdaterPlatform {
    lateinit var updater: Updater
    @Volatile private var front: WeakReference<Activity>? = null
    /** Android's install prompt, waiting for SolidState to be in front again. */
    @Volatile private var waiting: Intent? = null
    private val ui = Handler(Looper.getMainLooper())

    override fun installedByPlay(): Boolean {
        val pm = context.packageManager
        val who = if (Build.VERSION.SDK_INT >= 30) pm.getInstallSourceInfo(context.packageName).installingPackageName
            else @Suppress("DEPRECATION") pm.getInstallerPackageName(context.packageName)
        return who == PLAY_STORE
    }

    override fun mayInstall(): Boolean = context.packageManager.canRequestPackageInstalls()

    override fun askToInstall(): Boolean {
        val i = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + context.packageName))
        // Started on the main thread from the screen in front; whether the TV has the screen is known only by trying.
        val done = CountDownLatch(1)
        var opened = false
        ui.post {
            val a = front?.get()
            opened = try {
                if (a != null && !a.isFinishing) a.startActivity(i) else context.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                true
            } catch (e: ActivityNotFoundException) { false } catch (e: SecurityException) { false }
            done.countDown()
        }
        done.await(3, TimeUnit.SECONDS)
        return opened
    }

    override fun refuse(apk: File, installedCode: Int, where: String): String? {
        val pm = context.packageManager
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else @Suppress("DEPRECATION") PackageManager.GET_SIGNATURES
        val info = pm.getPackageArchiveInfo(apk.path, flags) ?: return "The download is not an app Android can read, so it was thrown away."
        if (info.packageName != context.packageName) return "The download is a different app, not SolidState, so it was thrown away."
        val v = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else @Suppress("DEPRECATION") info.versionCode.toLong()
        if (v <= installedCode) return "The download is not newer than the SolidState on this TV, so it was thrown away."
        // The signing certificates, where Android lets them be read. When either cannot be read, Android decides.
        val theirs = signers(info)
        val ours = try { signers(pm.getPackageInfo(context.packageName, flags)) } catch (e: PackageManager.NameNotFoundException) { emptySet() }
        if (theirs.isNotEmpty() && ours.isNotEmpty() && theirs.intersect(ours).isEmpty()) {
            Log.w(TAG, "update signed by $theirs, installed app by $ours")
            return "This download is signed differently from the SolidState on this TV, so Android would refuse to put it over it. " +
                "Install it by hand from $where."
        }
        return null
    }

    private fun signers(p: PackageInfo?): Set<String> {
        val sigs: Array<Signature>? = if (Build.VERSION.SDK_INT >= 28) p?.signingInfo?.let { s ->
            if (s.hasMultipleSigners()) s.apkContentsSigners else s.signingCertificateHistory
        } else @Suppress("DEPRECATION") p?.signatures
        return sigs?.map { s -> MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) } }?.toSet() ?: emptySet()
    }

    override fun install(apk: File) {
        val pi = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            setSize(apk.length())
            setInstallReason(PackageManager.INSTALL_REASON_USER)
        }
        val id = pi.createSession(params)
        var committed = false
        try {
            pi.openSession(id).use { s ->
                s.openWrite("solidstate.apk", 0, apk.length()).use { out ->
                    apk.inputStream().use { it.copyTo(out, 65536) }
                    s.fsync(out)
                }
                // Android's answer comes back to UpdaterReceiver (a mutable PendingIntent: Android fills in the status).
                val answer = Intent(context, UpdaterReceiver::class.java).setAction(ACTION)
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                s.commit(PendingIntent.getBroadcast(context, id, answer, flags).intentSender)
                committed = true
            }
        } catch (e: Exception) {
            Log.w(TAG, "install session failed", e)
            if (!committed) try { pi.abandonSession(id) } catch (x: Exception) {}
            throw IOException("Android's installer did not take the file", e)
        }
    }

    /** Android wants the user to confirm: show its prompt now if SolidState is in front, else when it next is. */
    fun confirm(prompt: Intent?) {
        if (prompt == null) { updater.finished(PackageInstaller.STATUS_FAILURE, null); return }
        updater.prompting()
        val a = front?.get()
        if (a != null && !a.isFinishing) start(a, prompt) else waiting = prompt
    }

    private fun start(a: Activity, prompt: Intent) {
        try { a.startActivity(prompt) } catch (e: Exception) {
            Log.w(TAG, "install prompt did not open", e)
            updater.finished(PackageInstaller.STATUS_FAILURE, null)
        }
    }

    override fun shown(activity: Activity) {
        front = WeakReference(activity)
        waiting?.let { waiting = null; start(activity, it) }
    }

    override fun gone(activity: Activity) { if (front?.get() === activity) front = null }

    companion object {
        private const val TAG = "SolidState"
        const val PLAY_STORE = "com.android.vending"
        const val ACTION = "io.github.schaff150.solidstate.UPDATE_STATUS"

        /** The one in use, for UpdaterReceiver (Android makes a fresh receiver for every answer). */
        @Volatile var current: UpdaterAndroid? = null
    }
}

/** Android's answers about the install: a prompt to show, success, or why not. */
class UpdaterReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val p = UpdaterAndroid.current ?: return
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            val prompt = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                else @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_INTENT)
            p.confirm(prompt)
        } else {
            Log.i("SolidState", "install status $status: ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}")
            p.updater.finished(status, intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE))
        }
    }
}

/** The GitHub build's way of getting new versions (the Play build has its own Channel, which has none). */
object Channel {
    fun updates(context: Context, settings: SettingsStore): UpdateChannel {
        val platform = UpdaterAndroid(context.applicationContext)
        val u = Updater(settings, platform, File(context.cacheDir, "updates"), BuildConfig.VERSION_CODE, BuildConfig.VERSION_NAME,
            BuildConfig.UPDATE_BASE, BuildConfig.UPDATE_ANY_HOST)
        platform.updater = u
        UpdaterAndroid.current = platform
        return u
    }
}

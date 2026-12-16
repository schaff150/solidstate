package io.github.schaff150.solidstate

import android.app.Activity
import android.content.pm.PackageInstaller
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/** What the updater needs from Android. The tests stand in a pretend one (see UpdaterAndroid for the real one). */
interface UpdaterPlatform {
    /** True when the Play Store installed this copy: then Play updates it, and the updater offers nothing. */
    fun installedByPlay(): Boolean

    /** Whether Android lets SolidState install apps ("Install unknown apps" is on for it). */
    fun mayInstall(): Boolean

    /** Open Android's "Install unknown apps" setting for SolidState. False when the TV has no such screen. */
    fun askToInstall(): Boolean

    /** Null when the downloaded file may be installed, else a sentence saying why not. */
    fun refuse(apk: File, installedCode: Int, where: String): String?

    /** Hand the file to Android's installer. What happens next comes back through Updater.prompting and finished. */
    fun install(apk: File)

    fun shown(activity: Activity) {}
    fun gone(activity: Activity) {}
}

/**
 * New versions for the APK from GitHub Releases: "it just notifies you when you open the app".
 *
 * Each time the app is started, and when it comes back to the front if it last asked an hour or more ago,
 * version.json is fetched from the newest release (test builds, whose name says "dev", only check when asked). A higher version code is kept
 * and shown by the page; "Later" keeps quiet about that version for a day, and a newer one speaks up at once. "Update now" downloads the APK
 * into the app's own storage, checks it against version.json and against the installed app, and hands
 * it to Android, which asks the user to confirm. Every step that fails says so in a sentence that also
 * names the releases page, where the file can be had by hand.
 */
class Updater(
    private val settings: SettingsStore,
    private val platform: UpdaterPlatform,
    private val dir: File,
    private val code: Int,
    private val version: String,
    private val base: String,
    anyHost: Boolean,
    private val now: () -> Long = System::currentTimeMillis,
    private val fetch: UpdaterFetch = UpdaterFetch(anyHost, "SolidState/$version"),
) : UpdateChannel {
    override val name = "github"

    /** The short address of the releases page, for the sentences: github.com/<owner>/<repo>/releases. */
    val where = base.replaceFirst(Regex("^https?://"), "") + "/releases"
    private val versionUrl = "$base/releases/latest/download/version.json"
    private val auto = !version.contains("dev")
    private val byPlay by lazy { try { platform.installedByPlay() } catch (e: Exception) { false } }

    /** idle, checking, allow, allowing, manual, downloading, installing, confirm, failed or done. */
    @Volatile var stage = "idle"
        private set
    @Volatile private var percent = 0
    @Volatile private var say: String? = null
    /** The line under Settings > About's button after a check. */
    @Volatile private var told: String? = null
    @Volatile private var cancel = false
    private val busy = AtomicBoolean(false)

    init {
        // A downloaded file is never wanted at start: it was installed (this is the new version) or it failed.
        clearFiles()
        val kept = settings.get(K_RELEASE)
        if (kept != null && known() == null) forget()
    }

    /** The newer release last heard of, or null. */
    private fun known(): UpdaterRelease? =
        settings.get(K_RELEASE)?.let { try { UpdaterRelease.read(it, base) } catch (e: IOException) { null } }?.takeIf { it.code > code }

    /** One line in the TV's log for each step, so a report of an update gone wrong can be followed afterwards. */
    private fun note(what: String) { Log.i("SolidState", "update: $what (stage $stage)") }

    private fun forget() { settings.put(K_RELEASE, null); settings.put(K_LATER, null) }
    private fun clearFiles() { dir.listFiles()?.forEach { it.delete() } }

    override fun state(): JSONObject {
        val r = if (byPlay) null else known()
        return JSONObject().put("channel", name).put("byPlay", byPlay)
            .put("installed", JSONObject().put("code", code).put("name", version))
            .put("available", r?.let { JSONObject().put("code", it.code).put("name", it.name).put("notes", it.notes) } ?: JSONObject.NULL)
            .put("quiet", r != null && quiet(r))
            .put("stage", stage).put("percent", percent)
            .put("say", say ?: JSONObject.NULL).put("told", told ?: JSONObject.NULL)
            .put("where", where).put("checked", settings.get(K_CHECKED)?.toLongOrNull() ?: 0L)
    }

    /** True when the last check was an hour or more ago (or the clock has gone back since). The hour only
     *  spares the coming and going from Android's own screens: a fresh start always asks (see checkAtOpen). */
    fun due(): Boolean {
        val t = settings.get(K_CHECKED)?.toLongOrNull() ?: return true
        val n = now()
        return n - t >= CHECK_MS || n < t
    }

    /** "Later" was chosen for this version within the day ("<code>@<time>"; anything else is not quiet). */
    private fun quiet(r: UpdaterRelease): Boolean {
        val (code, at) = settings.get(K_LATER)?.split('@')?.takeIf { it.size == 2 } ?: return false
        val t = at.toLongOrNull() ?: return false
        val n = now()
        return code.toIntOrNull() == r.code && n - t < DAY_MS && n >= t
    }

    /** Not yet asked since this start of the app (a new screen makes a new Updater). */
    @Volatile private var fresh = true

    /** The check made when the app comes to the front: always at a fresh start, else once an hour (a check by
     *  hand earlier must not hide a version put up since: seen on the onn, 2026-12-13). Never in a test build
     *  or a Play install. */
    fun checkAtOpen() {
        if (!auto || byPlay || stage != "idle") return
        if (fresh || due()) { fresh = false; ask(manual = false) }
    }

    override fun check() = ask(manual = true)

    private fun ask(manual: Boolean) {
        if (byPlay) { told = "Updates for this copy of SolidState come from Google Play."; return }
        if (!busy.compareAndSet(false, true)) return
        note(if (manual) "check asked for" else "check at open")
        stage = "checking"
        if (manual) told = null
        thread(isDaemon = true, name = "solidstate-update") {
            var reached = true
            try {
                val r = UpdaterRelease.read(fetch.text(versionUrl), base)
                if (r.code > code) {
                    settings.put(K_RELEASE, r.json().toString())
                    told = "Version ${r.name} is available."
                } else {
                    forget()
                    told = "This is the newest version."
                }
            } catch (e: UpdaterFetch.Refused) {
                told = "The update information on GitHub could not be read. Try again later."
            } catch (e: UpdaterFetch.Status) {
                told = "GitHub did not have the update information just now. Try again later."
            } catch (e: IOException) {
                reached = false
                told = "SolidState could not reach GitHub to check for updates. Check that the TV is online, or try again later."
            } catch (e: RuntimeException) {
                told = "SolidState could not check for updates just now. Try again later."
            } finally {
                // A TV that was offline when it was opened asks again at the next open, however soon.
                if (reached) settings.put(K_CHECKED, now().toString())
                busy.set(false)
                stage = "idle"
            }
        }
    }

    override fun install() {
        if (byPlay || stage in setOf("checking", "downloading", "installing", "confirm")) return
        val r = known()
        note("install asked for")
        if (r == null) return fail("No new version is known just now. Check again from Settings, under About.")
        if (!platform.mayInstall()) {
            // First a sentence saying what Android is about to ask; the next press opens the setting.
            if (stage == "allow" || stage == "manual" || stage == "allowing") {
                if (platform.askToInstall()) { stage = "allowing"; say = ALLOWING }
                else { stage = "manual"; say = "$MANUAL Then choose Try again. The update can also be installed by hand from $where." }
            } else { stage = "allow"; say = ALLOW }
            return
        }
        if (!busy.compareAndSet(false, true)) return
        stage = "downloading"; percent = 0; say = null; cancel = false
        thread(isDaemon = true, name = "solidstate-update") {
            val why = try { fetchAndInstall(r) } catch (e: RuntimeException) { "Android could not take the update." }
            busy.set(false)          // before the stage changes, so whatever the page does next is free to start
            if (why != null) fail(why)
        }
    }

    /** Null when Android has the file (or Later stopped the download), else why not. */
    private fun fetchAndInstall(r: UpdaterRelease): String? {
        val apk = File(dir, "solidstate-${r.code}.apk")
        return try {
            dir.mkdirs()
            val sha = fetch.download(r.url, apk, r.size, { cancel }) { got -> percent = (got * 100 / r.size).toInt().coerceIn(0, 100) }
            if (cancel) { apk.delete(); return null }
            if (sha != r.sha256) return "The download did not match the fingerprint the release gives for it, so it was thrown away."
            platform.refuse(apk, code, where)?.let { return it }
            stage = "installing"; say = null
            try { platform.install(apk) } catch (e: IOException) { return "Android's installer did not take the update." }
            null
        } catch (e: UpdaterFetch.TooLarge) {
            "The download was larger than the release said, so it was stopped and thrown away."
        } catch (e: IOException) {
            if (cancel) { clearFiles(); null } else "The download did not finish. Check that the TV is online, then try again."
        }
    }

    /** Android is showing its install prompt. */
    fun prompting() { note("Android's install prompt"); stage = "confirm"; say = null }

    /** Android's answer to the install (a PackageInstaller status). Success usually ends this process first. */
    fun finished(status: Int, message: String?) {
        note("Android answered $status ${message.orEmpty()}")
        if (status == PackageInstaller.STATUS_SUCCESS) { stage = "done"; say = "SolidState is up to date. Open it again to use the new version."; return }
        fail(installFailure(status))
    }

    /** Back from Android's screens: after "Install unknown apps", carry on if it was turned on. */
    fun resumed() {
        if (stage != "allowing") return
        note("back from Android's setting, allowed: ${platform.mayInstall()}")
        if (platform.mayInstall()) { stage = "idle"; install() }
        else { stage = "allow"; say = "The setting is still off, so SolidState cannot install the update. $ALLOW" }
    }

    override fun later() {
        note("later")
        settings.put(K_LATER, known()?.let { "${it.code}@${now()}" })
        if (stage == "downloading") cancel = true
        stage = "idle"; say = null; percent = 0
        if (!busy.get()) clearFiles()
    }

    override fun opened(activity: Activity) {
        platform.shown(activity)
        resumed()
        checkAtOpen()
    }

    override fun closed(activity: Activity) = platform.gone(activity)

    private fun fail(sentence: String) {
        note("failed: $sentence")
        clearFiles()
        stage = "failed"
        say = if (sentence.contains(where)) sentence else "$sentence It can also be installed by hand from $where."
    }

    companion object {
        const val DAY_MS = 24L * 3600 * 1000
        const val CHECK_MS = 3600 * 1000L
        const val K_CHECKED = "update.checkedAt"
        const val K_RELEASE = "update.release"
        const val K_LATER = "update.later"

        const val ALLOW = "Android will now ask whether SolidState may install apps. Turn on SolidState there " +
            "(\"Allow from this source\" or \"Unknown sources\"), then press Back to come back here."
        const val ALLOWING = "Turn on SolidState in the setting that just opened, then press Back to come back here."
        const val MANUAL = "This TV has no direct way to that setting. Open the TV's Settings, find \"Install unknown apps\" " +
            "(on some TVs \"Unknown sources\", under Apps or under Security and restrictions), and turn it on for SolidState."

        /** Android's reasons for not installing, in plain words. */
        fun installFailure(status: Int): String = when (status) {
            PackageInstaller.STATUS_FAILURE_ABORTED -> "The update was cancelled on the TV, so nothing was changed."
            PackageInstaller.STATUS_FAILURE_BLOCKED -> "The TV blocked the update."
            PackageInstaller.STATUS_FAILURE_CONFLICT -> "Android would not put this version over the one on the TV. It may be signed differently."
            PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> "This version does not work on this TV."
            PackageInstaller.STATUS_FAILURE_INVALID -> "The download was not a complete app."
            PackageInstaller.STATUS_FAILURE_STORAGE -> "The TV is short of room for the update. Clear some space and try again."
            else -> "Android could not install the update."
        }
    }
}

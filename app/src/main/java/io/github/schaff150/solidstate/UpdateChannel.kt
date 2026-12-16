package io.github.schaff150.solidstate

import android.app.Activity
import org.json.JSONObject

/**
 * How this copy of SolidState gets new versions. The APK from GitHub Releases checks for them itself
 * (src/github); the Play Store build has none of that, because Play updates the app and forbids it from
 * updating itself. The in-app service answers /api/update from here, so the page learns which it is.
 */
interface UpdateChannel {
    /** "github" or "play". The page shows nothing about updates unless it is "github". */
    val name: String

    /** For the page: the installed version, what is available, and how an update is going. */
    fun state(): JSONObject

    /** Settings > About's button: ask now, whatever the time of the last check. Returns at once. */
    fun check()

    /** "Update now": fetch the new version and hand it to Android. Returns at once. */
    fun install()

    /** "Later" (or Back): keep quiet about this version for a day; a newer one speaks up at once. */
    fun later()

    /** The app came to the front (started, or back from Android's own screens). */
    fun opened(activity: Activity) {}

    /** The app's screen is going for good. */
    fun closed(activity: Activity) {}
}

/** No updates from inside the app: the Play Store build, the unit tests and the dev service. */
class NoUpdates(private val version: String = "", override val name: String = "play") : UpdateChannel {
    override fun state(): JSONObject = JSONObject().put("channel", name).put("installed", JSONObject().put("name", version))
        .put("available", JSONObject.NULL).put("stage", "idle")
    override fun check() {}
    override fun install() {}
    override fun later() {}
}

package io.github.schaff150.solidstate

import android.content.Context

/** The Play Store build: Play updates the app, so it has no updater of its own (see src/github for the other build). */
object Channel {
    @Suppress("UNUSED_PARAMETER")
    fun updates(context: Context, settings: SettingsStore): UpdateChannel = NoUpdates(BuildConfig.VERSION_NAME)
}

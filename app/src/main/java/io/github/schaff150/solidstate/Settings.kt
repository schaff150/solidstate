package io.github.schaff150.solidstate

/**
 * What the app remembers between launches. Secrets (the sign-in key the music server hands out) go
 * through putSecret/getSecret: on the TV they are encrypted with a key held by Android's keystore.
 */
interface SettingsStore {
    fun get(key: String): String?
    fun put(key: String, value: String?)
    fun getSecret(key: String): String?
    fun putSecret(key: String, value: String?)
}

/** For tests and the desktop dev service: nothing is written anywhere. */
class MemorySettings : SettingsStore {
    private val map = HashMap<String, String>()
    @Synchronized override fun get(key: String) = map[key]
    @Synchronized override fun put(key: String, value: String?) { if (value == null) map.remove(key) else map[key] = value }
    override fun getSecret(key: String) = get("secret.$key")
    override fun putSecret(key: String, value: String?) = put("secret.$key", value)
}

/** The music server SolidState is signed in to. The password is never kept: only the server's token. */
data class Account(
    val kind: String,
    val address: String,
    val serverName: String,
    val userId: String,
    val userName: String,
    /** The sign-in key: the server's token (Jellyfin, Plex), or "salt:token" made from the password (Subsonic). */
    val token: String,
    /** Which of the server's libraries, when it has several (Plex's music library). Empty otherwise. */
    val library: String = "",
) {
    /** Tells one server-and-user from another, so a cached album list is never shown for the wrong one. */
    val identity: String get() = "$kind|$address|$userId" + (if (library.isEmpty()) "" else "|$library")

    fun save(s: SettingsStore) {
        s.put("source.kind", kind); s.put("source.address", address); s.put("source.name", serverName)
        s.put("source.userId", userId); s.put("source.userName", userName); s.putSecret("source.token", token)
        s.put("source.library", library.ifEmpty { null })
    }

    companion object {
        fun load(s: SettingsStore): Account? {
            val address = s.get("source.address") ?: return null
            val token = s.getSecret("source.token") ?: return null
            return Account(
                s.get("source.kind") ?: "jellyfin", address, s.get("source.name") ?: "Music server",
                s.get("source.userId") ?: "", s.get("source.userName") ?: "", token, s.get("source.library") ?: ""
            )
        }

        fun forget(s: SettingsStore) {
            for (k in listOf("source.kind", "source.address", "source.name", "source.userId", "source.userName", "source.library")) s.put(k, null)
            s.putSecret("source.token", null)
        }
    }
}

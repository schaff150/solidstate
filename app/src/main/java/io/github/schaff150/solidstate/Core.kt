package io.github.schaff150.solidstate

import java.io.File
import java.io.InputStream
import java.util.UUID

/**
 * Everything behind the in-app service that outlives one request: the saved sign-in, the library
 * built from it, and the setup flow. The TV shell makes one; so do the tests and the dev service.
 */
class Core(
    val settings: SettingsStore,
    private val store: CatalogueStore,
    private val cacheDir: File,
    /** Kept for good (the system may empty cacheDir when the TV runs short of room). */
    dataDir: File,
    /** Opens one of the page's own files by its path under web/. */
    val openAsset: (String) -> InputStream,
    deviceName: String,
    version: String,
    /** The outside world, for the vinyl smarts. The tests pass a pretend one. */
    web: Web = HostBackoff(RealWeb(version)),
    /** A picture boiled down to a few hundred 0xRRGGBB pixels (the TV and a desktop read pictures differently). */
    pixels: (ByteArray) -> IntArray? = { null },
    /** New versions of the app: checked for by the GitHub build only (see UpdateChannel). */
    val updates: UpdateChannel = NoUpdates(version),
) {
    val device = Device(deviceName, deviceId(), version)
    val smarts = Smarts(web, File(dataDir, "smarts"), cacheDir, pixels)

    /** How much the cache may hold (Settings > Storage). Before the library, which asks it. */
    val storage = Storage(settings, smarts.images, File(cacheDir, "converted"), version)

    @Volatile var library: Library? = null
        private set

    val setup = Setup(this)

    init {
        // Signed in already: the shelf opens from the list kept on the TV while a fresh one is fetched.
        account()?.let { a -> library = open(a).also { it.refresh(force = true) } }
    }

    fun account(): Account? = Account.load(settings)

    /** A fresh sign-in: remember it, and start filling the shelf. */
    fun connect(account: Account) {
        account.save(settings)
        library = open(account).also { it.refresh(force = true) }
    }

    fun signOut() {
        val a = account() ?: return
        library = null
        Account.forget(settings)
        store.clear()
        smarts.clear()
        File(cacheDir, "converted").deleteRecursively()
        // Only Jellyfin and Emby keep a list of signed-in devices to be taken off. Subsonic has none; a
        // Plex link stays listed under the account's devices on plex.tv, where it can be removed.
        if (a.kind == "jellyfin" || a.kind == "emby") JellyfinSignIn.signOut(a.address, device, a.token, Flavour.of(a.kind))
    }

    private fun open(a: Account): Library {
        val source: MusicSource = when (a.kind) {
            "subsonic" -> SubsonicSource(SubsonicApi(a.address, a.userId, a.token))
            "plex" -> PlexSource(PlexApi(a.address, device, a.token), a.library)
            "emby" -> JellyfinSource(JellyfinApi(a.address, device, a.token, Flavour.EMBY), a.userId)
            else -> JellyfinSource(JellyfinApi(a.address, device, a.token), a.userId)
        }
        return Library(source, store, cacheDir, a.identity, smarts, storage::convertedCap, Trouble.serverName(a.kind, a.serverName))
    }

    /** One id per install, so the music server lists this TV once however often it signs in. */
    private fun deviceId(): String =
        settings.get("device.id") ?: ("solidstate-" + UUID.randomUUID()).also { settings.put("device.id", it) }
}

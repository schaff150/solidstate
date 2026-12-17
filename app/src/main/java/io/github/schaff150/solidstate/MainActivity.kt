package io.github.schaff150.solidstate

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognizerIntent
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject

/**
 * SolidState for Android TV. A full-screen WebView shows the deck page that is bundled in the app;
 * the page talks to the in-app service (LocalServer), which talks to the music server.
 * This shell adds the remote: Back, the search/mic key (Android's speech recogniser), playing
 * without a click, and lifting the needle on Home. Ported from the Vinyl Player TV shell.
 * With no music server yet, the service sends the page to the setup screen (setup.html).
 */
class MainActivity : Activity() {
    /** A cover boiled down to 24 x 24 pixels, for finding its main colour (the record's label takes it). */
    private fun pixels(bytes: ByteArray): IntArray? {
        val full = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
        val small = Bitmap.createScaledBitmap(full, 24, 24, true)
        val px = IntArray(24 * 24)
        small.getPixels(px, 0, 24, 0, 0, 24, 24)
        if (small !== full) small.recycle()
        full.recycle()
        return px
    }

    private lateinit var web: WebView
    private var server: LocalServer? = null
    private var core: Core? = null
    private var voiceOpen = false
    private var lastBack = 0L
    /** A Back whose press began on this screen (see dispatchKeyEvent). */
    private var backHere = false
    private val ui = Handler(Looper.getMainLooper())

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        // Which WebView this TV has, asked before one is made (see WebViewFloor). Unknown: carry on.
        val webVersion = try { WebView.getCurrentWebViewPackage()?.versionName } catch (e: Exception) { null }
        val test = BuildConfig.VERSION_NAME.contains("dev")
        try {
            WebView.setWebContentsDebuggingEnabled(test)    // DevTools over adb, test builds only
            web = WebView(this)
        } catch (e: Exception) {
            // No WebView on this TV at all (or a broken one): say so with Android's own text, not a crash.
            Log.e(TAG, "no WebView", e)
            setContentView(plainMessage("SolidState needs Android System WebView",
                "Install or update \"Android System WebView\" in the Play Store on this TV, then open SolidState again."))
            hideSystemUi()
            return
        }
        web.setBackgroundColor(Color.BLACK)
        // A new app version starts from a clean HTTP cache, so the page's files are never stale.
        val prefs = getSharedPreferences("solidstate", MODE_PRIVATE)
        if (prefs.getInt("cacheFor", 0) != BuildConfig.VERSION_CODE) {
            web.clearCache(true)
            prefs.edit().putInt("cacheFor", BuildConfig.VERSION_CODE).apply()
        }
        web.isFocusable = true
        web.isFocusableInTouchMode = true
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false    // Start from the remote or a voice command plays at once
            // Lay the page out at the view's own size and never zoom (wide-viewport mode showed a quarter of it).
            loadWithOverviewMode = false
            useWideViewPort = false
            setSupportZoom(false)
            builtInZoomControls = false
            textZoom = 100
            userAgentString = "$userAgentString SolidStateTV/${BuildConfig.VERSION_NAME}"
        }
        web.setInitialScale(0)
        web.addJavascriptInterface(Bridge(), "VinylTV")   // the page still calls its bridge by the old name
        web.webChromeClient = WebChromeClient()
        web.webViewClient = object : WebViewClient() {
            // The page never leaves the in-app service.
            override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean = r.url.host != "127.0.0.1"
            // Setup replaces the deck's page without a word from it: nothing is playing on a new page.
            override fun onPageStarted(v: WebView, url: String?, icon: Bitmap?) = keepAwake(false)
        }
        setContentView(web)
        hideSystemUi()

        // Too old for the page: a plain card says what to update, instead of a deck that comes apart.
        if (WebViewFloor.tooOld(webVersion)) {
            card("This TV's web component is too old for SolidState",
                "Update \"Android System WebView\" in the Play Store on this TV, then open SolidState again. " +
                    "This TV has version ${WebViewFloor.major(webVersion)}; SolidState needs ${WebViewFloor.CHROME} or newer.")
            return
        }

        try {
            val files = applicationContext.assets
            val settings = AndroidSettings(applicationContext)
            val c = Core(
                settings = settings,
                store = SqliteCatalogue(applicationContext),
                cacheDir = cacheDir,
                dataDir = filesDir,
                openAsset = { files.open("web/$it") },
                deviceName = Build.MODEL ?: "Android TV",
                version = BuildConfig.VERSION_NAME,
                pixels = ::pixels,
                // The GitHub build checks for new versions; the Play build's Channel has none (src/github, src/play).
                updates = Channel.updates(applicationContext, settings),
            )
            core = c
            server = LocalServer.start(c)
        } catch (e: Exception) {
            Log.e(TAG, "in-app service did not start", e)
            card("SolidState could not start", e.message ?: "")
            return
        }
        if (state != null) web.restoreState(state) else web.loadUrl("http://127.0.0.1:${server!!.listeningPort}/?tv=1")
    }

    /** A plain message in place of the deck, for when the app itself cannot start. */
    private fun card(head: String, line: String) {
        val html = "<html><body style='margin:0;background:#070707;color:#e8dcc4;font-family:sans-serif;display:flex;" +
            "align-items:center;justify-content:center;height:100vh;text-align:center'><div>" +
            "<div style='font-size:5vw;font-family:serif'>SolidState</div>" +
            "<p style='font-size:2vw;color:#a99f8c'>" + head.replace("<", "") + "</p>" +
            "<p style='font-size:1.4vw;color:#6f685c'>" + line.replace("<", "") + "</p></div></body></html>"
        web.loadDataWithBaseURL(null, html, "text/html", "utf-8", null)
    }

    /** The same kind of message with no WebView to show it in: Android's own text on the screen. */
    private fun plainMessage(head: String, line: String): View = TextView(this).apply {
        text = "SolidState\n\n$head\n\n$line"
        setTextColor(Color.rgb(0xe8, 0xdc, 0xc4))
        setBackgroundColor(Color.rgb(7, 7, 7))
        gravity = Gravity.CENTER
        textSize = 24f
        setPadding(160, 80, 160, 80)
    }

    private val hasWeb: Boolean get() = ::web.isInitialized

    @Suppress("DEPRECATION")
    private fun hideSystemUi() {
        window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_FULLSCREEN
            or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION)
    }

    /** The screen stays on only while a record plays. Otherwise the TV's own screensaver may come on when it likes. */
    private fun keepAwake(on: Boolean) {
        if (on) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun js(code: String, then: ((String?) -> Unit)? = null) {
        if (hasWeb) web.evaluateJavascript(code, then?.let { f -> ValueCallback<String> { f(it) } })
    }

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        val up = e.action == KeyEvent.ACTION_UP
        when (e.keyCode) {
            KeyEvent.KEYCODE_BACK -> {
                // Only a Back pressed on this screen counts. The tail of a Back that closed another screen
                // (Android's settings, its install prompt) can arrive here as well, and is not a second Back.
                if (e.action == KeyEvent.ACTION_DOWN) { if (e.repeatCount == 0) backHere = true }
                else if (up) { val ours = backHere && !e.isCanceled; backHere = false; if (ours) onRemoteBack() }
                return true
            }
            KeyEvent.KEYCODE_SEARCH, KeyEvent.KEYCODE_VOICE_ASSIST -> { if (up) startVoice(); return true }
        }
        // Media keys go straight to the page's deck. Left to the WebView they would reach Chromium's
        // media session, which pauses the <audio> behind the deck's back.
        val media = when (e.keyCode) {
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK -> "playpause"
            KeyEvent.KEYCODE_MEDIA_PLAY -> "play"
            KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_STOP -> "stop"
            KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> "next"
            KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_MEDIA_REWIND -> "flip"
            else -> null
        }
        if (media != null) {
            if (up && e.repeatCount == 0) js("window.vinylTV && vinylTV.media('$media')")
            return true
        }
        return super.dispatchKeyEvent(e)
    }

    private fun onRemoteBack() {
        if (server == null) { finish(); return }
        js("window.vinylTV ? vinylTV.back() : false") { handled ->
            if (handled == "true") return@js
            val now = System.currentTimeMillis()
            if (now - lastBack < 2500) { finish(); return@js }
            lastBack = now
            js("window.vinylTV && vinylTV.toast('Press Back again to leave SolidState')")
        }
    }

    @Suppress("DEPRECATION")
    private fun startVoice() {
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PROMPT, "Say an album or artist, or flip, stop, next")
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        try {
            voiceOpen = true
            startActivityForResult(i, VOICE)
        } catch (ex: ActivityNotFoundException) {
            voiceOpen = false
            Toast.makeText(this, "No voice search on this TV", Toast.LENGTH_LONG).show()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(req, res, data)
        if (req == VOICE) voiceOpen = false
        if (req != VOICE || res != RESULT_OK || data == null) return
        val said = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull() ?: return
        js("window.vinylTV && vinylTV.voiceResult(${JSONObject.quote(said)})")
    }

    /** Called from the page as window.VinylTV.* */
    private inner class Bridge {
        @JavascriptInterface fun voice() { ui.post { startVoice() } }
        @JavascriptInterface fun exit() { ui.post { finish() } }
        @JavascriptInterface fun playing(on: Boolean) { ui.post { keepAwake(on) } }
        @JavascriptInterface fun version(): String = BuildConfig.VERSION_NAME

        /**
         * OK on a text box (setup screen, the shelf's search) brings up the TV's keyboard.
         * Two things learned on the onn 4K Plus (2026-12-12):
         * the WebView is only asked for focus when it has none, because with no touch screen asking
         * again moves the page's focus to its first button, which shuts the keyboard;
         * and the keyboard refuses to show while Android still holds the "nothing to type in" connection
         * it made before the page's box became typeable, so that connection is made afresh first. The
         * page's change takes a moment to reach the WebView, hence the second and third tries.
         */
        @JavascriptInterface fun keyboard() {
            for (wait in longArrayOf(0, 200, 600)) ui.postDelayed({
                if (!web.hasFocus()) web.requestFocus()
                val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
                if (!imm.isAcceptingText) imm.restartInput(web)
                imm.showSoftInput(web, 0)
            }, wait)
        }
    }

    override fun onResume() {
        super.onResume(); if (hasWeb) web.onResume(); hideSystemUi()
        backHere = false
        // The daily update check, and the way back from Android's own screens an update opens.
        core?.updates?.opened(this)
    }

    override fun onStop() {
        // Home or another app: lift the needle so the record doesn't play to an empty screen.
        // The voice prompt covers us too, and the record must keep playing under it.
        if (!voiceOpen) {
            js("window.vinylTV && vinylTV.leave()")
            if (hasWeb) web.onPause()
            // The door for setting up from a phone is only open while the setup screen is in front.
            core?.setup?.let { s -> Thread { s.closePhone() }.start() }
        }
        super.onStop()
    }

    override fun onSaveInstanceState(out: Bundle) { super.onSaveInstanceState(out); if (hasWeb) web.saveState(out) }

    override fun onDestroy() {
        ui.removeCallbacksAndMessages(null)
        core?.updates?.closed(this)
        server?.stop()
        if (hasWeb) {
            (web.parent as? android.view.ViewGroup)?.removeView(web)   // WebView wants to be off screen before it goes
            web.destroy()
        }
        super.onDestroy()
    }

    companion object {
        private const val TAG = "SolidState"
        private const val VOICE = 41
    }
}

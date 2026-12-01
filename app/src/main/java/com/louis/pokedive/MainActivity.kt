package com.louis.pokedive

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.Toast
import android.window.OnBackInvokedDispatcher
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature

class MainActivity : Activity() {

    companion object {
        private const val START_URL = "https://pokedive.com/?app=1"
        private const val TAG = "PokeDive"
        private val GAME_ORIGINS = setOf("https://pokedive.com", "https://www.pokedive.com")
        // Mêmes hôtes autorisés que l'appli Windows officielle (Google retiré : bloqué par Google dans les WebView).
        private val ALLOWED_HOSTS = setOf("pokedive.com", "www.pokedive.com", "discord.com", "challenges.cloudflare.com")
    }

    private lateinit var webView: WebView
    private lateinit var pad: GamepadBridge
    private lateinit var bridgeJs: String
    private lateinit var prefs: SharedPreferences
    private var lastBackAt = 0L
    private var fullscreenView: View? = null
    private var fullscreenCallback: WebChromeClient.CustomViewCallback? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)

        bridgeJs = assets.open("gamepad-bridge.js").bufferedReader().use { it.readText() }

        prefs = getSharedPreferences("pokedive", MODE_PRIVATE)
        pad = GamepadBridge(this) { connected ->
            if (::webView.isInitialized) webView.evaluateJavascript("window.__pdPad&&window.__pdPad.event($connected)", null)
        }
        pad.style = prefs.getString("style", "auto") ?: "auto"
        pad.padUiEnabled = prefs.getBoolean("padUi", true)

        webView = WebView(this).apply {
            setBackgroundColor(Color.parseColor("#0d1316"))
            isFocusable = true
            isFocusableInTouchMode = true
            overScrollMode = View.OVER_SCROLL_NEVER
            isVerticalScrollBarEnabled = false
            isHorizontalScrollBarEnabled = false
        }
        val root = FrameLayout(this)
        root.addView(webView, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        setContentView(root)

        with(webView.settings) {
            javaScriptEnabled = true
            domStorageEnabled = true
            @Suppress("DEPRECATION")
            databaseEnabled = true
            mediaPlaybackRequiresUserGesture = false
            useWideViewPort = true
            loadWithOverviewMode = true
            setSupportZoom(false)
            builtInZoomControls = false
            displayZoomControls = false
            textZoom = 100
            cacheMode = WebSettings.LOAD_DEFAULT
            javaScriptCanOpenWindowsAutomatically = true
            setSupportMultipleWindows(false)
            allowFileAccess = false
            allowContentAccess = false
            userAgentString = "$userAgentString PokeDiveAndroid/1.0"
        }
        if (Build.VERSION.SDK_INT >= 26) webView.settings.safeBrowsingEnabled = true
        webView.setLayerType(View.LAYER_TYPE_HARDWARE, null)

        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(webView, true) // Cloudflare Turnstile, connexion Discord
        }

        webView.addJavascriptInterface(pad, "AndroidPad")
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            WebViewCompat.addDocumentStartJavaScript(webView, bridgeJs, GAME_ORIGINS)
        }

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val url = request.url
                if (url.scheme == "file" && url.path?.startsWith("/android_asset/") == true) return false
                val host = url.host?.lowercase() ?: return true
                if (url.scheme == "https" && (host in ALLOWED_HOSTS || host.endsWith(".pokedive.com"))) return false
                if (host == "accounts.google.com") {
                    Toast.makeText(this@MainActivity,
                        "La connexion Google ne marche pas dans l'appli : utilise ton e-mail / mot de passe ou Discord.",
                        Toast.LENGTH_LONG).show()
                    return true
                }
                openExternal(url)
                return true
            }

            override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
                // Repli si DOCUMENT_START_SCRIPT n'existe pas, et pour la page hors ligne.
                view.evaluateJavascript(bridgeJs, null)
            }

            override fun onPageFinished(view: WebView, url: String?) {
                view.evaluateJavascript(bridgeJs, null)
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame && request.url.scheme == "https") {
                    Log.w(TAG, "Erreur de chargement ${error.errorCode}: ${error.description}")
                    view.loadUrl("file:///android_asset/offline.html")
                }
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(m: ConsoleMessage): Boolean {
                Log.d(TAG, "[web] ${m.message()} (${m.sourceId()}:${m.lineNumber()})")
                return true
            }

            override fun onPermissionRequest(request: PermissionRequest) {
                request.deny()
            }

            // Plein écran demandé par le jeu (requestFullscreen).
            override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                if (fullscreenView != null) { callback.onCustomViewHidden(); return }
                fullscreenView = view
                fullscreenCallback = callback
                root.addView(view, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
                hideSystemBars()
            }

            override fun onHideCustomView() {
                fullscreenView?.let { root.removeView(it) }
                fullscreenView = null
                fullscreenCallback = null
                webView.requestFocus()
                hideSystemBars()
            }
        }

        if (Build.VERSION.SDK_INT >= 33) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT) { handleBack() }
        }

        pad.start()
        hideSystemBars()

        if (savedInstanceState != null) webView.restoreState(savedInstanceState)
        if (webView.url == null) webView.loadUrl(START_URL)
        webView.requestFocus()
    }

    // ---------- Manette ----------

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (pad.handleKey(event)) return true
        return super.dispatchKeyEvent(event)
    }

    override fun dispatchGenericMotionEvent(ev: MotionEvent): Boolean {
        if (pad.handleMotion(ev)) return true
        return super.dispatchGenericMotionEvent(ev)
    }

    // ---------- Retour : Échap dans le jeu, double appui pour quitter ----------

    @Deprecated("Remplacé par OnBackInvokedCallback sur Android 13+")
    override fun onBackPressed() {
        handleBack()
    }

    private fun handleBack() {
        if (fullscreenView != null) {
            fullscreenCallback?.onCustomViewHidden(); return
        }
        val now = SystemClock.uptimeMillis()
        if (now - lastBackAt < 1800) {
            lastBackAt = 0
            showOptions(); return
        }
        lastBackAt = now
        if (pad.isConnected) {
            // Bouton Start virtuel : ouvre/ferme le menu du jeu sans quitter le mode manette.
            pad.pulse(9)
        } else {
            webView.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ESCAPE))
            webView.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ESCAPE))
        }
    }

    // ---------- Options (double appui sur Retour) ----------

    private val styleKeys = arrayOf("auto", "xbox", "ps", "nintendo")
    private val styleNames = arrayOf("Auto (nom de la manette)", "Xbox (A B X Y)", "PlayStation (✕ ○ □ △)", "Nintendo (B A Y X)")

    private fun showOptions() {
        val styleLabel = styleNames[styleKeys.indexOf(pad.style).coerceAtLeast(0)]
        val uiLabel = if (pad.padUiEnabled) "Interface : manette" else "Interface : tactile"
        val items = arrayOf("Reprendre", "Style des boutons : $styleLabel", "$uiLabel (recharge le jeu)", "Quitter PokéDive")
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("PokéDive")
            .setItems(items) { d, which ->
                when (which) {
                    1 -> { d.dismiss(); chooseStyle() }
                    2 -> {
                        pad.padUiEnabled = !pad.padUiEnabled
                        prefs.edit().putBoolean("padUi", pad.padUiEnabled).apply()
                        webView.reload()
                    }
                    3 -> finish()
                }
            }
            .show()
    }

    private fun chooseStyle() {
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Style des boutons")
            .setSingleChoiceItems(styleNames, styleKeys.indexOf(pad.style).coerceAtLeast(0)) { d, which ->
                pad.style = styleKeys[which]
                prefs.edit().putString("style", pad.style).apply()
                d.dismiss()
            }
            .show()
    }

    // ---------- Divers ----------

    private fun openExternal(uri: Uri) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: ActivityNotFoundException) {
        }
    }

    private fun hideSystemBars() {
        val c = WindowInsetsControllerCompat(window, window.decorView)
        c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        c.hide(WindowInsetsCompat.Type.systemBars())
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            hideSystemBars()
            webView.requestFocus()
        }
    }

    override fun onResume() {
        super.onResume()
        webView.onResume()
    }

    override fun onPause() {
        webView.onPause()
        CookieManager.getInstance().flush()
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        webView.saveState(outState)
    }

    override fun onDestroy() {
        pad.stop()
        webView.destroy()
        super.onDestroy()
    }
}

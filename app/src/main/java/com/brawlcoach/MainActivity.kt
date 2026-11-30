package com.brawlcoach

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import org.json.JSONObject
import java.io.File

/**
 * Pantalla principal: una interfaz web (assets/ui/index.html) con el meta, los mapas, las fichas de brawlers
 * y los ajustes del coach. La web habla con la app a través de [Bridge].
 */
class MainActivity : Activity() {
    private val prefs by lazy { getSharedPreferences("coach", MODE_PRIVATE) }
    private lateinit var web: WebView
    private val reqCapture = 7

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.parseColor("#0d1022")
        window.navigationBarColor = Color.parseColor("#151a35")
        web = WebView(this).apply {
            setBackgroundColor(Color.parseColor("#0d1022"))
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            addJavascriptInterface(Bridge(), "Android")
            webViewClient = object : WebViewClient() {
                // Los enlaces externos se abren en el navegador
                override fun shouldOverrideUrlLoading(view: WebView, req: WebResourceRequest): Boolean {
                    if (req.url.scheme == "file") return false
                    startActivity(Intent(Intent.ACTION_VIEW, req.url)); return true
                }
            }
            loadUrl("file:///android_asset/ui/index.html")
        }
        setContentView(web)
    }

    override fun onResume() { super.onResume(); if (::web.isInitialized) web.evaluateJavascript("window.render && render()", null) }

    @Deprecated("Activity API")
    override fun onBackPressed() {
        web.evaluateJavascript("window.goBack && goBack()") { handled ->
            if (handled != "true") @Suppress("DEPRECATION") super.onBackPressed()
        }
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
    private fun notifyWeb(msg: String) = runOnUiThread { web.evaluateJavascript("window.onNative && onNative(${JSONObject.quote(msg)})", null) }

    /** Lo que la web puede pedirle a la app. */
    inner class Bridge {
        @JavascriptInterface fun getMeta(): String {
            val cache = File(filesDir, "meta.json")
            return if (cache.exists()) cache.readText() else assets.open("meta.json").bufferedReader().readText()
        }

        @JavascriptInterface fun getState(): String {
            val p = JSONObject()
            for (k in listOf("favorites", "notOwned")) p.put(k, prefs.getString(k, ""))
            p.put("offsetX", prefs.getFloat("offsetX", 0f).toDouble()); p.put("offsetY", prefs.getFloat("offsetY", 0f).toDouble())
            p.put("scale", prefs.getFloat("scale", 1f).toDouble())
            return JSONObject()
                .put("running", CoachService.running)
                .put("overlay", Settings.canDrawOverlays(this@MainActivity))
                .put("version", packageManager.getPackageInfo(packageName, 0).versionName)
                .put("prefs", p).toString()
        }

        @JavascriptInterface fun setPref(key: String, value: String) { if (key in setOf("favorites", "notOwned")) prefs.edit().putString(key, value).apply() }
        @JavascriptInterface fun setFloatPref(key: String, value: String) {
            if (key in setOf("offsetX", "offsetY", "scale")) value.toFloatOrNull()?.let { prefs.edit().putFloat(key, it).apply() }
        }

        @JavascriptInterface fun requestOverlay() = runOnUiThread {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        }

        @JavascriptInterface fun startCoach() = runOnUiThread { start() }

        @JavascriptInterface fun stopCoach() = runOnUiThread {
            startService(Intent(this@MainActivity, CoachService::class.java).setAction(CoachService.ACTION_STOP))
        }

        @JavascriptInterface fun updateMeta() {
            Thread {
                val url = prefs.getString("metaUrl", CoachService.DEFAULT_META_URL)!!
                val msg = MetaRepo(this@MainActivity).update(url)
                if (!msg.startsWith("No")) prefs.edit().putLong("lastUpdate", System.currentTimeMillis()).apply()
                if (CoachService.running) startService(Intent(this@MainActivity, CoachService::class.java).setAction(CoachService.ACTION_RELOAD))
                notifyWeb(msg)
            }.start()
        }

        @JavascriptInterface fun downloadApp() = runOnUiThread {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/Samuel1111111111/brawl-draft-coach/releases/download/latest/DraftCoach.apk")))
        }

        @JavascriptInterface fun clearLearned() {
            if (CoachService.running) startService(Intent(this@MainActivity, CoachService::class.java).setAction(CoachService.ACTION_CLEAR))
            else PortraitBank(File(filesDir, "portraits"), File(filesDir, "learned_v3.json")).clearLearned()
        }
    }

    private fun start() {
        if (!Settings.canDrawOverlays(this)) { toast("Primero permite mostrar encima de otras apps"); return }
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        if (CoachService.running) { toast("El coach ya está activo"); return }
        val mpm = getSystemService(MediaProjectionManager::class.java)
        @Suppress("DEPRECATION") startActivityForResult(mpm.createScreenCaptureIntent(), reqCapture)
    }

    @Deprecated("Activity API")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION") super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != reqCapture) return
        if (resultCode != RESULT_OK || data == null) { toast("Sin permiso de captura no puedo leer el draft"); return }
        startForegroundService(Intent(this, CoachService::class.java)
            .putExtra(CoachService.EXTRA_CODE, resultCode).putExtra(CoachService.EXTRA_DATA, data))
        toast("Coach activo. Abre Brawl Stars.")
        web.postDelayed({ web.evaluateJavascript("render()", null) }, 800)
    }
}

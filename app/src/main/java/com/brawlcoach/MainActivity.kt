package com.brawlcoach

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import java.io.File

class MainActivity : Activity() {
    private val prefs by lazy { getSharedPreferences("coach", MODE_PRIVATE) }
    private lateinit var col: LinearLayout
    private lateinit var metaInfo: TextView
    private lateinit var learnedInfo: TextView
    private val reqCapture = 7

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun h(s: String) = TextView(this).apply { text = s; textSize = 18f; typeface = Typeface.DEFAULT_BOLD; setPadding(0, dp(18), 0, dp(4)) }
    private fun p(s: String) = TextView(this).apply { text = s; textSize = 14f; setPadding(0, dp(2), 0, dp(6)) }
    private fun btn(s: String, f: () -> Unit) = Button(this).apply { text = s; isAllCaps = false; setOnClickListener { f() } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(24), dp(20), dp(40)) }
        setContentView(ScrollView(this).apply { addView(col) })

        col.addView(TextView(this).apply { text = "Draft Coach"; textSize = 28f; typeface = Typeface.DEFAULT_BOLD })
        col.addView(p("Una burbuja encima de Brawl Stars que lee tu draft de competitivo y te dice qué brawler elegir."))

        col.addView(h("Empezar"))
        col.addView(btn("1. Permitir mostrar encima de otras apps") {
            if (Settings.canDrawOverlays(this)) toast("Ya está permitido")
            else startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        })
        col.addView(btn("2. Iniciar coach") { start() })
        col.addView(btn("Detener coach") { startService(Intent(this, CoachService::class.java).setAction(CoachService.ACTION_STOP)) })
        col.addView(p("Al iniciar, Android te pedirá permiso para capturar la pantalla: elige \"Pantalla completa\" (o la app Brawl Stars). " +
                "Luego abre el juego. Reconoce a los brawlers solo; si alguno sale mal, tócalo en el panel de la burbuja para corregirlo."))

        col.addView(h("Versión de la app"))
        col.addView(p("Tienes la versión ${packageManager.getPackageInfo(packageName, 0).versionName}."))
        col.addView(btn("Descargar la última versión") {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/Samuel1111111111/brawl-draft-coach/releases/download/latest/DraftCoach.apk")))
        })
        col.addView(p("Se instala encima de la que tienes, sin desinstalar ni perder tus correcciones."))

        col.addView(h("Meta"))
        metaInfo = p(""); col.addView(metaInfo)
        val url = EditText(this).apply { setText(prefs.getString("metaUrl", CoachService.DEFAULT_META_URL)); textSize = 12f }
        col.addView(url)
        col.addView(btn("Actualizar meta ahora") {
            prefs.edit().putString("metaUrl", url.text.toString().trim()).apply()
            Thread {
                val msg = MetaRepo(this).update(url.text.toString().trim())
                if (!msg.startsWith("No")) prefs.edit().putLong("lastUpdate", System.currentTimeMillis()).apply()
                runOnUiThread {
                    toast(msg); refresh()
                    if (CoachService.running) startService(Intent(this, CoachService::class.java).setAction(CoachService.ACTION_RELOAD))
                }
            }.start()
        })
        col.addView(p("Se actualiza solo cada pocas horas cuando el coach está activo. Tras un parche de balance, actualizamos el archivo meta.json del repositorio."))

        col.addView(h("Mis brawlers"))
        col.addView(p("Favoritos (reciben un plus), separados por comas:"))
        col.addView(prefField("favorites", "Ej.: Piper, Bull"))
        col.addView(p("Los que NO tienes (no se recomiendan):"))
        col.addView(prefField("notOwned", "Ej.: Kenji, Draco"))

        col.addView(h("Calibración"))
        col.addView(p("Si la app no lee bien los huecos de los picks, pulsa \"Diagnóstico\" en la burbuja durante un draft. " +
                "Se guardan dos imágenes en Imágenes/DraftCoach: la de \"zonas\" muestra en azul y rojo dónde mira. Ajusta aquí hasta que encajen (o mándame la imagen)."))
        col.addView(android.widget.CheckBox(this).apply {
            text = "Colocar las zonas automáticamente (experimental)"; isChecked = prefs.getBoolean("autoAnchor", false)
            setOnCheckedChangeListener { _, c -> prefs.edit().putBoolean("autoAnchor", c).apply() }
        })
        col.addView(p("Ajuste fino (normalmente no hace falta tocarlo):"))
        col.addView(slider("Desplazamiento horizontal", "offsetX", -0.25f, 0.25f, 0f))
        col.addView(slider("Desplazamiento vertical", "offsetY", -0.10f, 0.10f, 0f))
        col.addView(slider("Escala", "scale", 0.80f, 1.20f, 1f))

        col.addView(h("Aprendizaje"))
        learnedInfo = p(""); col.addView(learnedInfo)
        var armed = false
        col.addView(btn("Borrar todo lo aprendido") {
            if (!armed) { armed = true; toast("Pulsa otra vez para confirmar"); return@btn }
            armed = false
            if (CoachService.running) startService(Intent(this, CoachService::class.java).setAction(CoachService.ACTION_CLEAR))
            else PortraitBank(File(filesDir, "portraits"), File(filesDir, "learned_v3.json")).clearLearned()
            refresh()
        })
        refresh()
    }

    override fun onResume() { super.onResume(); if (::metaInfo.isInitialized) refresh() }

    private fun refresh() {
        val m = MetaRepo(this).meta
        metaInfo.text = "Versión del meta: ${m.version} · ${m.brawlers.size} brawlers · ${m.maps.size} mapas"
        val b = PortraitBank(File(filesDir, "portraits"), File(filesDir, "learned_v3.json"))
        learnedInfo.text = "Correcciones guardadas: ${b.learnedCount}. Los retratos oficiales de todos los brawlers se descargan solos al iniciar el coach."
    }

    private fun prefField(key: String, hint: String) = EditText(this).apply {
        setText(prefs.getString(key, "")); this.hint = hint
        addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) { prefs.edit().putString(key, s.toString()).apply() }
        })
    }

    private fun slider(label: String, key: String, min: Float, max: Float, def: Float): View {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val t = TextView(this)
        val sb = SeekBar(this).apply { this.max = 100 }
        fun value(pr: Int) = min + (max - min) * pr / 100f
        val cur = prefs.getFloat(key, def)
        sb.progress = ((cur - min) / (max - min) * 100).toInt()
        fun show() { t.text = "$label: ${"%.3f".format(value(sb.progress))}" }
        show()
        sb.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, pr: Int, user: Boolean) { show(); prefs.edit().putFloat(key, value(pr)).apply() }
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {}
        })
        box.addView(t); box.addView(sb)
        return box
    }

    private fun start() {
        if (!Settings.canDrawOverlays(this)) { toast("Primero permite mostrar encima de otras apps (paso 1)"); return }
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
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
}

package com.brawlcoach

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.abs

/** Un brawler detectado en pantalla (o corregido por ti). */
class Det(val key: String, val kind: String, val name: String, val score: Float,
          val alternatives: List<String>, val feat: FloatArray, val crop: Bitmap, val corrected: Boolean) {
    val unsure get() = !corrected && score < 0.55f
}

data class UiState(
    val inDraft: Boolean, val title: String, val status: String,
    val bans: List<Det>, val enemies: List<Det>, val allies: List<Det>,
    val recs: List<Rec>, val yourTurn: Boolean,
    /** Para cada rival: sus mejores counters disponibles (nombre, % de victorias o ""). */
    val counters: List<Pair<String, List<Pair<String, String>>>> = emptyList(),
    /** Baneos de cada equipo por separado (los 3 tuyos y los 3 rivales, sin juntar repetidos). */
    val bansOurs: List<Det> = emptyList(), val bansTheirs: List<Det> = emptyList(),
    /** Mapa leído pero no reconocido: texto leído y mapas posibles de ese modo (etiqueta, nombre inglés). */
    val unknownMap: String? = null, val mapOptions: List<Pair<String, String>> = emptyList()
)

/**
 * Burbuja flotante + panel. Las ventanas usan FLAG_SECURE para que la propia burbuja
 * no salga en la captura (si no, el OCR leería nuestro propio texto).
 */
class Overlay(private val ctx: Context, private val cb: Callbacks, private val metaRepo: MetaRepo) {
    interface Callbacks {
        fun onCorrect(d: Det, name: String?)   // name null = "no hay brawler aquí"
        fun onDiag()
        fun onStop()
        fun onResetDraft()
        fun onMapChosen(raw: String, en: String)
    }

    private val wm = ctx.getSystemService(WindowManager::class.java)
    private val density = ctx.resources.displayMetrics.density
    private fun dp(v: Int) = (v * density).toInt()

    private val cBg = 0xF0181C38.toInt(); private val cFg = 0xFFEEF0FF.toInt(); private val cMuted = 0xFFA2A8CF.toInt()
    private val cAccent = 0xFFFFC72C.toInt(); private val cInk = 0xFF1B1600.toInt()
    private val cGood = 0xFF3FD18C.toInt(); private val cBad = 0xFFFF6B7F.toInt(); private val cBlue = 0xFF5B8CFF.toInt()
    private val cChip = 0xFF2F355C.toInt()

    private val baseFlags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_SECURE

    private val bubble = TextView(ctx)
    private val bubbleLp = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, baseFlags, PixelFormat.TRANSLUCENT
    ).apply { gravity = Gravity.TOP or Gravity.END; x = dp(12); y = dp(12) }

    private val content = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(14), dp(12), dp(14), dp(14))
    }
    private val panel = object : ScrollView(ctx) {
        override fun onMeasure(w: Int, h: Int) {
            val maxH = (ctx.resources.displayMetrics.heightPixels * 0.85).toInt()
            super.onMeasure(w, MeasureSpec.makeMeasureSpec(maxH, MeasureSpec.AT_MOST))
        }
    }.apply { addView(content); background = round(cBg, 16) }
    private val panelLp = WindowManager.LayoutParams(
        dp(330), WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, baseFlags, PixelFormat.TRANSLUCENT
    ).apply { gravity = Gravity.TOP or Gravity.END; x = dp(12); y = dp(64) }

    private var panelShown = false
    private var picking = false
    private var last: UiState? = null

    private fun round(color: Int, r: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(r).toFloat() }

    @SuppressLint("ClickableViewAccessibility")
    fun show() {
        bubble.apply {
            text = "Coach"; textSize = 15f; typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(14), dp(9), dp(14), dp(9))
            setTextColor(cAccent); background = round(cBg, 22)
        }
        var downX = 0f; var downY = 0f; var startX = 0; var startY = 0; var moved = false
        bubble.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> { downX = e.rawX; downY = e.rawY; startX = bubbleLp.x; startY = bubbleLp.y; moved = false; true }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX; val dy = e.rawY - downY
                    if (abs(dx) > dp(6) || abs(dy) > dp(6)) moved = true
                    if (moved) { bubbleLp.x = (startX - dx).toInt(); bubbleLp.y = (startY + dy).toInt(); wm.updateViewLayout(bubble, bubbleLp) }
                    true
                }
                MotionEvent.ACTION_UP -> { if (!moved) togglePanel(); true }
                else -> false
            }
        }
        wm.addView(bubble, bubbleLp)
    }

    fun hide() {
        runCatching { wm.removeView(bubble) }
        if (panelShown) runCatching { wm.removeView(panel) }
        panelShown = false
    }

    private fun togglePanel() {
        if (panelShown) { closePanel(); return }
        panelLp.y = bubbleLp.y + bubble.height + dp(6); panelLp.x = bubbleLp.x
        wm.addView(panel, panelLp); panelShown = true
        rebuild()
    }

    private fun closePanel() {
        if (picking) setFocusable(false)
        picking = false
        runCatching { wm.removeView(panel) }; panelShown = false
    }

    fun render(ui: UiState) {
        last = ui
        bubble.text = when {
            ui.inDraft && ui.recs.isNotEmpty() -> "★ ${ui.recs[0].name}"
            ui.inDraft -> "Draft…"
            else -> "Coach"
        }
        if (ui.yourTurn) { bubble.background = round(cAccent, 22); bubble.setTextColor(cInk) }
        else { bubble.background = round(cBg, 22); bubble.setTextColor(cAccent) }
        if (panelShown && !picking) rebuild()
    }

    // ---------- construcción del panel ----------
    private fun text(s: String, size: Float = 13f, color: Int = cFg, bold: Boolean = false) = TextView(ctx).apply {
        text = s; textSize = size; setTextColor(color); if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun smallBtn(label: String, color: Int = cFg, onClick: () -> Unit) = Button(ctx).apply {
        text = label; textSize = 11f; isAllCaps = false; minHeight = 0; minimumHeight = 0; minWidth = 0; minimumWidth = 0
        setPadding(dp(10), dp(4), dp(10), dp(4)); setTextColor(color); background = round(cChip, 8)
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(30)).apply { marginEnd = dp(6) }
    }

    private fun row(vararg v: View) = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; v.forEach { addView(it) }
    }

    private fun gap(h: Int) = View(ctx).apply { layoutParams = LinearLayout.LayoutParams(1, dp(h)) }

    private val picCache = HashMap<String, Bitmap?>()
    /** Retrato oficial (ya descargado por la app) de un brawler por su nombre. */
    private fun portrait(name: String, size: Int): View {
        val bmp = picCache.getOrPut(name) {
            metaRepo.meta.byName[name]?.id?.let { id -> File(ctx.filesDir, "portraits/$id.png").takeIf { it.exists() }?.let { BitmapFactory.decodeFile(it.path) } }
        }
        return ImageView(ctx).apply {
            if (bmp != null) setImageBitmap(bmp)
            background = round(0xFF232A55.toInt(), 10); clipToOutline = true
            scaleType = ImageView.ScaleType.CENTER_CROP
            layoutParams = LinearLayout.LayoutParams(dp(size), dp(size)).apply { marginEnd = dp(8) }
        }
    }

    /** Fila "Rivales: [Surge] [Mr. P]" con cada brawler pulsable para corregirlo. */
    private fun detRow(label: String, color: Int, list: List<Det>): View {
        val inner = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        inner.addView(text(label, 12f, color, true).apply { setPadding(0, 0, dp(6), 0) })
        if (list.isEmpty()) inner.addView(text("—", 12f, cMuted))
        list.forEach { d -> inner.addView(smallBtn(d.name + if (d.unsure) " ?" else "", if (d.unsure) cAccent else cFg) { showPicker(d) }) }
        return HorizontalScrollView(ctx).apply { isHorizontalScrollBarEnabled = false; addView(inner)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) } }
    }

    private fun rebuild() {
        val ui = last
        content.removeAllViews()
        if (ui == null) { content.addView(text("Esperando la primera captura…", color = cMuted)); return }
        content.addView(text(ui.title, 15f, cAccent, true))
        content.addView(text(ui.status, 11f, cMuted))
        content.addView(gap(6))
        content.addView(row(smallBtn("Diagnóstico") { cb.onDiag() }, smallBtn("Nuevo draft") { cb.onResetDraft() },
            smallBtn("Cerrar") { closePanel() }, smallBtn("Detener") { cb.onStop() }))
        content.addView(gap(6))
        if (ui.unknownMap != null && ui.mapOptions.isNotEmpty()) {
            content.addView(smallBtn("¿Qué mapa es «${ui.unknownMap}»? Toca para decírmelo", cAccent) { showMapPicker(ui.unknownMap, ui.mapOptions) }
                .apply { layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(34)) })
            content.addView(gap(4))
        }
        content.addView(detRow("Baneos tuyos (${ui.bansOurs.size}/3)", cMuted, ui.bansOurs))
        content.addView(detRow("Baneos rivales (${ui.bansTheirs.size}/3)", cMuted, ui.bansTheirs))
        content.addView(detRow("Rivales", cBad, ui.enemies))
        content.addView(detRow("Tu equipo", cBlue, ui.allies))
        if ((ui.bans + ui.enemies + ui.allies).isNotEmpty())
            content.addView(text("Toca un brawler si lo ha leído mal.", 11f, cMuted))
        content.addView(gap(10))

        if (ui.recs.isEmpty()) content.addView(text("Abre un draft de competitivo y aquí verás los mejores picks.", color = cMuted))
        ui.recs.forEachIndexed { i, r ->
            val col = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                addView(text("${i + 1}. ${r.name}", if (i == 0) 19f else 16f, if (i == 0) cAccent else cFg, true))
                addView(text("${Engine.CLASSES[r.cls]} · tier ${r.tier}", 11f, cMuted))
                r.reasons.take(3).forEach { rs -> addView(text((if (rs.v > 0) "▲ " else "▼ ") + rs.text, 12f, if (rs.v > 0) cGood else cBad)) }
            }
            content.addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.TOP
                if (i == 0) { background = round(0x33FFC72C, 12); setPadding(dp(8), dp(8), dp(8), dp(8)) }
                addView(portrait(r.name, if (i == 0) 56 else 44)); addView(col)
            })
            content.addView(gap(8))
        }

        if (ui.counters.isNotEmpty()) {
            content.addView(text("Counters de cada rival", 14f, cAccent, true))
            ui.counters.forEach { (enemy, list) ->
                content.addView(text("Contra $enemy", 12f, cBad, true).apply { setPadding(0, dp(6), 0, dp(2)) })
                val r = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                if (list.isEmpty()) r.addView(text("—", 12f, cMuted))
                list.forEach { (n, p) ->
                    r.addView(portrait(n, 30).apply { (layoutParams as LinearLayout.LayoutParams).marginEnd = dp(4) })
                    r.addView(text(if (p.isNotEmpty()) "$n $p" else n, 12f).apply { setPadding(0, 0, dp(10), 0) })
                }
                content.addView(HorizontalScrollView(ctx).apply { isHorizontalScrollBarEnabled = false; addView(r) })
            }
            content.addView(text("% = victorias reales en ese enfrentamiento", 10f, cMuted))
        }
    }

    private fun showMapPicker(raw: String, options: List<Pair<String, String>>) {
        picking = true
        content.removeAllViews()
        content.addView(text("¿Qué mapa es «$raw»?", 15f, cAccent, true))
        content.addView(text("Solo hace falta una vez: después lo reconocerá siempre.", 11f, cMuted))
        content.addView(gap(6))
        options.forEach { (label, en) ->
            content.addView(text(label, 15f).apply { setPadding(0, dp(9), 0, dp(9)); setOnClickListener { cb.onMapChosen(raw, en); picking = false; rebuild() } })
        }
        content.addView(gap(6))
        content.addView(row(smallBtn("Cancelar") { picking = false; rebuild() }))
    }

    private fun setFocusable(f: Boolean) {
        panelLp.flags = if (f) baseFlags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv() else baseFlags
        if (panelShown) wm.updateViewLayout(panel, panelLp)
    }

    private fun showPicker(d: Det) {
        picking = true; setFocusable(true)
        content.removeAllViews()
        content.addView(text("¿Quién es? (${d.kind})", 15f, cAccent, true))
        content.addView(row(
            ImageView(ctx).apply { setImageBitmap(d.crop); layoutParams = LinearLayout.LayoutParams(dp(80), dp(80)).apply { marginEnd = dp(10) } },
            text("He leído: ${d.name}\n(${(d.score * 100).toInt()}% de parecido)", 12f, cMuted)))
        content.addView(gap(6))

        fun choose(name: String?) {
            (ctx.getSystemService(InputMethodManager::class.java)).hideSoftInputFromWindow(content.windowToken, 0)
            cb.onCorrect(d, name)
            picking = false; setFocusable(false); rebuild()
        }

        content.addView(text("¿Quizá alguno de estos?", 12f, cMuted))
        val sug = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        (listOf(d.name) + d.alternatives).distinct().take(5).forEach { n -> sug.addView(smallBtn(n) { choose(n) }) }
        content.addView(HorizontalScrollView(ctx).apply { addView(sug) })
        content.addView(gap(6))
        content.addView(row(smallBtn("No hay brawler aquí", cMuted) { choose(null) }, smallBtn("Cancelar") { picking = false; setFocusable(false); rebuild() }))

        val listView = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val names = metaRepo.meta.brawlers.map { it.name }.sorted()
        fun fill(q: String) {
            listView.removeAllViews()
            if (q.isBlank()) return
            names.filter { it.contains(q.trim(), ignoreCase = true) }.take(30).forEach { n ->
                listView.addView(text(n, 15f).apply { setPadding(0, dp(8), 0, dp(8)); setOnClickListener { choose(n) } })
            }
        }
        val search = EditText(ctx).apply {
            hint = "O búscalo por nombre…"; setTextColor(cFg); setHintTextColor(cMuted); isSingleLine = true
        }
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) { fill(s?.toString() ?: "") }
        })
        content.addView(search)
        content.addView(listView)
    }
}

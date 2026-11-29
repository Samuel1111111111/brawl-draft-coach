package com.brawlcoach

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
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
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.abs

class Unknown(val id: Long, val kind: String, val feat: FloatArray, val crop: Bitmap)

data class UiState(
    val inDraft: Boolean, val title: String, val status: String,
    val bans: List<String>, val enemies: List<String>, val allies: List<String>,
    val recs: List<Rec>, val unknowns: List<Unknown>, val yourTurn: Boolean
)

/**
 * Burbuja flotante + panel. Las ventanas usan FLAG_SECURE para que la propia burbuja
 * no salga en la captura (si no, el OCR leería nuestro propio texto).
 */
class Overlay(private val ctx: Context, private val cb: Callbacks, private val metaRepo: MetaRepo) {
    interface Callbacks {
        fun onLabel(u: Unknown, label: String)
        fun onDismiss(u: Unknown)
        fun onDiag()
        fun onStop()
        fun onResetDraft()
    }

    private val wm = ctx.getSystemService(WindowManager::class.java)
    private val density = ctx.resources.displayMetrics.density
    private fun dp(v: Int) = (v * density).toInt()

    private val cBg = 0xF0181C38.toInt(); private val cFg = 0xFFEEF0FF.toInt(); private val cMuted = 0xFFA2A8CF.toInt()
    private val cAccent = 0xFFFFC72C.toInt(); private val cInk = 0xFF1B1600.toInt()
    private val cGood = 0xFF3FD18C.toInt(); private val cBad = 0xFFFF6B7F.toInt()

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
    }.apply {
        addView(content)
        background = round(cBg, 16)
    }
    private val panelLp = WindowManager.LayoutParams(
        dp(320), WindowManager.LayoutParams.WRAP_CONTENT,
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
        val unk = if (ui.unknowns.isNotEmpty()) "  ?${ui.unknowns.size}" else ""
        bubble.text = when {
            ui.inDraft && ui.recs.isNotEmpty() -> "★ ${ui.recs[0].name}$unk"
            ui.inDraft -> "Draft…$unk"
            else -> "Coach$unk"
        }
        if (ui.yourTurn) { bubble.background = round(cAccent, 22); bubble.setTextColor(cInk) }
        else { bubble.background = round(cBg, 22); bubble.setTextColor(cAccent) }
        if (panelShown && !picking) rebuild()
    }

    // ---------- construcción del panel ----------
    private fun text(s: String, size: Float = 13f, color: Int = cFg, bold: Boolean = false) = TextView(ctx).apply {
        text = s; textSize = size; setTextColor(color); if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun smallBtn(label: String, onClick: () -> Unit) = Button(ctx).apply {
        text = label; textSize = 11f; isAllCaps = false; minHeight = 0; minimumHeight = 0; minWidth = 0; minimumWidth = 0
        setPadding(dp(10), dp(4), dp(10), dp(4)); setTextColor(cFg); background = round(0xFF2F355C.toInt(), 8)
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(30)).apply { marginEnd = dp(6) }
    }

    private fun row(vararg v: View) = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; v.forEach { addView(it) }
    }

    private fun gap(h: Int) = View(ctx).apply { layoutParams = LinearLayout.LayoutParams(1, dp(h)) }

    private fun rebuild() {
        val ui = last
        content.removeAllViews()
        if (ui == null) { content.addView(text("Esperando la primera captura…", color = cMuted)); return }
        content.addView(text(ui.title, 15f, cAccent, true))
        content.addView(text(ui.status, 11f, cMuted))
        content.addView(gap(6))
        content.addView(row(smallBtn("Diagnóstico") { cb.onDiag() }, smallBtn("Nuevo draft") { cb.onResetDraft() },
            smallBtn("Cerrar") { closePanel() }, smallBtn("Detener") { cb.onStop() }))
        content.addView(gap(8))
        fun list(l: List<String>) = if (l.isEmpty()) "—" else l.joinToString(", ")
        content.addView(text("Baneos: ${list(ui.bans)}", 12f, cMuted))
        content.addView(text("Rivales: ${list(ui.enemies)}", 12f, cBad))
        content.addView(text("Tu equipo: ${list(ui.allies)}", 12f, 0xFF5B8CFF.toInt()))
        content.addView(gap(10))

        if (ui.recs.isEmpty()) content.addView(text("Abre un draft de competitivo y aquí verás los mejores picks.", color = cMuted))
        ui.recs.forEachIndexed { i, r ->
            content.addView(text("${i + 1}. ${r.name}", if (i == 0) 19f else 16f, if (i == 0) cAccent else cFg, true))
            content.addView(text("${Engine.CLASSES[r.cls]} · tier ${r.tier}", 11f, cMuted))
            r.reasons.take(3).forEach { rs -> content.addView(text((if (rs.v > 0) "▲ " else "▼ ") + rs.text, 12f, if (rs.v > 0) cGood else cBad)) }
            content.addView(gap(8))
        }

        if (ui.unknowns.isNotEmpty()) {
            content.addView(text("Enséñame quién es (${ui.unknowns.size})", 14f, cAccent, true))
            content.addView(text("Solo hace falta una vez por brawler y por sitio de la pantalla.", 11f, cMuted))
            ui.unknowns.forEach { u ->
                val img = ImageView(ctx).apply { setImageBitmap(u.crop); layoutParams = LinearLayout.LayoutParams(dp(56), dp(56)).apply { marginEnd = dp(8) } }
                val col = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(text(u.kind, 12f, cMuted))
                    addView(row(smallBtn("¿Quién es?") { showPicker(u) }, smallBtn("Descartar") { cb.onDismiss(u); dropUnknown(u) }))
                }
                content.addView(gap(6)); content.addView(row(img, col))
            }
        }
    }

    private fun dropUnknown(u: Unknown) {
        last = last?.let { it.copy(unknowns = it.unknowns.filter { x -> x.id != u.id }) }
        rebuild()
    }

    private fun setFocusable(f: Boolean) {
        panelLp.flags = if (f) baseFlags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv() else baseFlags
        if (panelShown) wm.updateViewLayout(panel, panelLp)
    }

    private fun showPicker(u: Unknown) {
        picking = true; setFocusable(true)
        content.removeAllViews()
        content.addView(text("¿Quién es? (${u.kind})", 15f, cAccent, true))
        content.addView(ImageView(ctx).apply { setImageBitmap(u.crop); layoutParams = LinearLayout.LayoutParams(dp(88), dp(88)) })
        val search = EditText(ctx).apply { hint = "Buscar brawler…"; setTextColor(cFg); setHintTextColor(cMuted); isSingleLine = true }
        val listView = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val names = metaRepo.meta.brawlers.map { it.name }.sorted()

        fun choose(label: String) {
            (ctx.getSystemService(InputMethodManager::class.java)).hideSoftInputFromWindow(search.windowToken, 0)
            cb.onLabel(u, label)
            picking = false; setFocusable(false); dropUnknown(u)
        }
        fun fill(q: String) {
            listView.removeAllViews()
            val opt = text("· Vacío / no es un brawler", 14f, cMuted).apply { setPadding(0, dp(8), 0, dp(8)); setOnClickListener { choose(Recognizer.EMPTY) } }
            listView.addView(opt)
            names.filter { q.isBlank() || it.contains(q.trim(), ignoreCase = true) }.take(40).forEach { n ->
                listView.addView(text(n, 15f).apply { setPadding(0, dp(8), 0, dp(8)); setOnClickListener { choose(n) } })
            }
        }
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) { fill(s?.toString() ?: "") }
        })
        content.addView(row(smallBtn("Cancelar") { picking = false; setFocusable(false); rebuild() }))
        content.addView(search)
        content.addView(listView)
        fill("")
    }
}

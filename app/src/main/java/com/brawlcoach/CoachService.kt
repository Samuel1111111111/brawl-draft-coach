package com.brawlcoach

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import android.view.WindowManager
import android.widget.Toast
import java.io.File
import kotlin.math.max
import kotlin.math.min

class CoachService : Service(), Overlay.Callbacks {
    companion object {
        const val EXTRA_CODE = "code"
        const val EXTRA_DATA = "data"
        const val ACTION_STOP = "stop"
        const val ACTION_CLEAR = "clear"
        const val ACTION_RELOAD = "reload"
        const val DEFAULT_META_URL = "https://raw.githubusercontent.com/Samuel1111111111/brawl-draft-coach/main/data/meta.json"
        @Volatile var running = false
        private const val TAG = "DraftCoach"
        private const val CHANNEL = "coach"
    }

    private val prefs by lazy { getSharedPreferences("coach", MODE_PRIVATE) }
    private val metaRepo by lazy { MetaRepo(this) }
    private val bank by lazy { PortraitBank(File(filesDir, "portraits"), File(filesDir, "learned_v3.json"), assets) }
    private val analyzer by lazy { DraftAnalyzer(prefs, metaRepo, bank) }
    private var overlay: Overlay? = null

    private var projection: MediaProjection? = null
    private var vd: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private val thread = HandlerThread("coach-capture").apply { start() }
    private val bg = Handler(thread.looper)
    private val main = Handler(Looper.getMainLooper())

    // Estado del draft actual
    private var mode: String? = null
    private var map: MapInfo? = null
    private var mapRaw: String? = null
    private val bans = arrayOfNulls<Det>(6)
    private val allies = arrayOfNulls<Det>(3)
    private val enemies = arrayOfNulls<Det>(3)
    /** Correcciones hechas en este draft: clave del hueco → nombre (o "" si está vacío). */
    private val overrides = HashMap<String, String>()
    /** Votos acumulados por hueco (varias capturas seguidas) para no "saltar" entre brawlers. */
    private val votes = HashMap<String, HashMap<String, Float>>()
    private var framesRead = 0
    private var lastReadAt = 0L
    private var yourTurn = false
    private var inDraft = false
    private var lastDraftAt = 0L
    private var lastBitmap: Bitmap? = null
    private var lastFrame: DraftAnalyzer.Frame? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> { stopSelf(); return START_NOT_STICKY }
            ACTION_CLEAR -> { bg.post { bank.clearLearned() }; return START_NOT_STICKY }
            ACTION_RELOAD -> { bg.post { metaRepo.reload(); bank.load(metaRepo.meta); publish() }; return START_NOT_STICKY }
        }
        if (projection != null) return START_NOT_STICKY
        startForegroundNow()

        val code = intent?.getIntExtra(EXTRA_CODE, 0) ?: 0
        val data: Intent? = if (Build.VERSION.SDK_INT >= 33) intent?.getParcelableExtra(EXTRA_DATA, Intent::class.java)
                            else @Suppress("DEPRECATION") intent?.getParcelableExtra(EXTRA_DATA)
        if (data == null) { stopSelf(); return START_NOT_STICKY }

        val mpm = getSystemService(MediaProjectionManager::class.java)
        val p = mpm.getMediaProjection(code, data)
        if (p == null) { stopSelf(); return START_NOT_STICKY }
        projection = p
        p.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { main.post { stopSelf() } }
        }, main)
        setupCapture(p)

        overlay = Overlay(this, this, metaRepo).also { it.show() }
        running = true
        bg.post { maybeAutoUpdate(); bank.load(metaRepo.meta); publish() }
        bg.postDelayed(tick, 800)
        return START_NOT_STICKY
    }

    private fun startForegroundNow() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Coach activo", NotificationManager.IMPORTANCE_LOW))
        val stopPi = PendingIntent.getService(this, 1, Intent(this, CoachService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE)
        val openPi = PendingIntent.getActivity(this, 2, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, CHANNEL)
            .setContentTitle("Draft Coach activo")
            .setContentText("Mirando la pantalla de draft")
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentIntent(openPi)
            .addAction(Notification.Action.Builder(null, "Detener", stopPi).build())
            .setOngoing(true).build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        else startForeground(1, n)
    }

    private fun setupCapture(p: MediaProjection) {
        val (w, h) = if (Build.VERSION.SDK_INT >= 30) {
            val b = getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds; b.width() to b.height()
        } else {
            val dm = android.util.DisplayMetrics()
            @Suppress("DEPRECATION") getSystemService(DisplayManager::class.java).getDisplay(0).getRealMetrics(dm)
            dm.widthPixels to dm.heightPixels
        }
        // Brawl Stars va en horizontal: capturamos en horizontal a 720 px de alto (suficiente para el OCR)
        val big = max(w, h); val small = min(w, h)
        val capH = min(720, small)
        val capW = ((big.toFloat() * capH / small).toInt()) and 1.inv()
        reader = ImageReader.newInstance(capW, capH, PixelFormat.RGBA_8888, 2)
        vd = p.createVirtualDisplay("draft-coach", capW, capH, resources.displayMetrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader!!.surface, null, null)
    }

    private val tick = object : Runnable {
        override fun run() {
            if (!running) return
            try { grab()?.let { process(it) } } catch (e: Exception) { Log.w(TAG, "fallo analizando", e) }
            bg.postDelayed(this, if (inDraft) 1000 else 1800)
        }
    }

    private fun grab(): Bitmap? {
        val img = reader?.acquireLatestImage() ?: return null
        try {
            val plane = img.planes[0]
            val pxStride = plane.pixelStride; val rowPad = plane.rowStride - pxStride * img.width
            val tmp = Bitmap.createBitmap(img.width + rowPad / pxStride, img.height, Bitmap.Config.ARGB_8888)
            tmp.copyPixelsFromBuffer(plane.buffer)
            return if (rowPad == 0) tmp else Bitmap.createBitmap(tmp, 0, 0, img.width, img.height)
        } finally { img.close() }
    }

    private fun process(bmp: Bitmap) {
        if (!bank.ready) { publish(); return }
        val f = analyzer.analyze(bmp)
        lastBitmap = bmp; lastFrame = f
        framesRead++; lastReadAt = SystemClock.elapsedRealtime()
        val now = SystemClock.elapsedRealtime()
        if (!f.inDraft) {
            if (inDraft && now - lastDraftAt > 3000) { inDraft = false; yourTurn = false; publish() }
            return
        }
        val newDraft = now - lastDraftAt > 20000 || (mode != null && f.mode != mode)
        if (newDraft) resetDraft()
        inDraft = true; lastDraftAt = now
        mode = f.mode; if (f.map != null) map = f.map; if (f.mapRaw != null) mapRaw = f.mapRaw
        yourTurn = f.yourTurn
        f.allies.forEach { applySlot(it, allies) }
        f.enemies.forEach { applySlot(it, enemies) }
        f.bans.forEach { applySlot(it, bans) }
        publish()
    }

    private fun det(key: String, kind: String, m: Match): Det {
        val o = overrides[key]
        return if (o != null) Det(key, kind, o, 1f, m.alternatives, m.feat, m.crop, true)
               else Det(key, kind, m.name, m.score, m.alternatives, m.feat, m.crop, false)
    }

    private fun applySlot(s: DraftAnalyzer.Slot, arr: Array<Det?>) {
        val key = "${s.kind}:${s.index}"
        val o = overrides[key]
        if (o != null) {   // corregido por ti: manda lo que dijiste
            arr[s.index] = if (o == "") null else s.match?.let { Det(key, s.kind, o, 1f, it.alternatives, it.feat, it.crop, true) } ?: arr[s.index]
            return
        }
        // Votación: cada captura suma, lo anterior se va olvidando poco a poco
        val v = votes.getOrPut(key) { HashMap() }
        for (k in v.keys.toList()) v[k] = v[k]!! * 0.55f
        val m = s.match
        if (m == null) v[""] = (v[""] ?: 0f) + 1f
        else m.ranked.forEachIndexed { i, (n, sc) -> v[n] = (v[n] ?: 0f) + sc * (if (i == 0) 1f else 0.5f) }
        val best = v.maxByOrNull { it.value }?.key
        arr[s.index] = when {
            best == null || best == "" -> null
            m == null -> arr[s.index]
            else -> {
                val sc = m.ranked.firstOrNull { it.first == best }?.second ?: m.score
                Det(key, s.kind, best, sc, (m.ranked.map { it.first } - best).take(4), m.feat, m.crop, false)
            }
        }
    }

    private fun resetDraft() {
        mode = null; map = null; mapRaw = null; bans.fill(null); allies.fill(null); enemies.fill(null); overrides.clear(); votes.clear()
        metaRepo.reload() // por si se actualizó el meta desde la app
    }

    private fun publish() {
        val m = mode
        val en = enemies.filterNotNull(); val al = allies.filterNotNull(); val bn = bans.filterNotNull().distinctBy { it.name }
        val slot = when (en.size + al.size) { 0 -> 0; 1, 2 -> 1; 3, 4 -> 2; else -> 3 }
        val fav = csv("favorites"); val off = csv("notOwned")
        val recs = if (m != null && inDraft) Engine.recommend(metaRepo.meta, m, map?.open ?: 1, map?.bush ?: 1,
            bn.map { it.name }, en.map { it.name }, al.map { it.name }, slot, fav, off, map?.en).take(3) else emptyList()
        val title = if (m == null || !inDraft) "Esperando un draft" else
            "${Modes.NAMES[m]} · " + (map?.name ?: mapRaw?.let { "$it (mapa no reconocido)" } ?: "mapa ?")
        val st = metaRepo.meta.stats
        val ago = if (lastReadAt == 0L) "—" else "${(SystemClock.elapsedRealtime() - lastReadAt) / 1000}s"
        val status = (if (!bank.ready) bank.progress else "Meta ${metaRepo.meta.version}" +
                (if (st != null) " · ${st.battles} partidas" else "")) +
                "\nÚltima lectura hace $ago · ${if (inDraft) "draft detectado" else "sin draft en pantalla"}" +
                (if (yourTurn) " · ¡TE TOCA!" else "")
        val taken = (bn + en + al).map { it.name }.toSet()
        val counters = if (inDraft) en.map { e -> e.name to Engine.countersFor(metaRepo.meta, e.name, taken, off) } else emptyList()
        val unknownMap = if (inDraft && map == null) mapRaw else null
        val options = if (unknownMap != null && m != null) metaRepo.meta.maps.filter { it.mode == m }
            .map { (if (it.name != it.en) "${it.name} (${it.en})" else it.en) to it.en } else emptyList()
        val ui = UiState(inDraft, title, status, bn, en, al, recs, yourTurn, counters,
            bans.take(3).filterNotNull(), bans.drop(3).filterNotNull(), unknownMap, options)
        main.post { overlay?.render(ui) }
    }

    private fun csv(key: String) = (prefs.getString(key, "") ?: "").split(",").map { it.trim() }.filter { it.isNotEmpty() }.toSet()

    private fun maybeAutoUpdate() {
        val last = prefs.getLong("lastUpdate", 0)
        if (System.currentTimeMillis() - last < 6 * 3600_000L) return
        val msg = metaRepo.update(prefs.getString("metaUrl", DEFAULT_META_URL)!!)
        if (!msg.startsWith("No")) prefs.edit().putLong("lastUpdate", System.currentTimeMillis()).apply()
        Log.i(TAG, msg)
    }

    // ---------- Callbacks de la burbuja (hilo principal) ----------
    override fun onCorrect(d: Det, name: String?) {
        bg.post {
            overrides[d.key] = name ?: ""
            if (name != null) bank.learn(name, d.feat)
            val arr = when (d.kind) { "aliado" -> allies; "rival" -> enemies; else -> bans }
            val idx = d.key.substringAfter(":").toIntOrNull() ?: return@post
            arr[idx] = if (name == null) null else Det(d.key, d.kind, name, 1f, d.alternatives, d.feat, d.crop, true)
            publish()
        }
    }

    override fun onMapChosen(raw: String, en: String) {
        bg.post {
            val o = runCatching { org.json.JSONObject(prefs.getString("mapAliases", "{}")!!) }.getOrDefault(org.json.JSONObject())
            o.put(DraftAnalyzer.norm(raw), en)
            prefs.edit().putString("mapAliases", o.toString()).apply()
            map = metaRepo.meta.maps.firstOrNull { it.en == en && it.mode == mode } ?: metaRepo.meta.maps.firstOrNull { it.en == en }
            publish()
        }
    }

    override fun onResetDraft() { bg.post { resetDraft(); publish() } }

    override fun onStop() { stopSelf() }

    override fun onDiag() {
        bg.post {
            val msg = saveDiagnostics()
            main.post { Toast.makeText(this, msg, Toast.LENGTH_LONG).show() }
        }
    }

    /** Guarda la captura y una copia con las zonas que mira la app dibujadas, en Imágenes/DraftCoach. */
    private fun saveDiagnostics(): String {
        val src = lastBitmap ?: return "Aún no hay ninguna captura"
        val out = src.copy(Bitmap.Config.ARGB_8888, true)
        val c = Canvas(out)
        fun paint(col: Int, w: Float) = Paint().apply { color = col; style = Paint.Style.STROKE; strokeWidth = w }
        val (aR, eR) = analyzer.regions(out.height)
        aR.forEach { c.drawRect(it, paint(Color.CYAN, 3f)) }
        eR.forEach { c.drawRect(it, paint(Color.RED, 3f)) }
        analyzer.banRegions(out.height).forEach { c.drawRect(it, paint(Color.MAGENTA, 2f)) }
        lastFrame?.let { fr -> (fr.allies + fr.enemies + fr.bans).forEach { sl ->
            c.drawText(sl.match?.let { "${it.name} ${(it.score * 100).toInt()}%" } ?: "vacío", sl.rect.left.toFloat(), sl.rect.bottom + 14f,
                Paint().apply { color = Color.WHITE; textSize = 14f; setShadowLayer(2f, 1f, 1f, Color.BLACK) }) } }
        lastFrame?.lines?.forEach { c.drawRect(it.box, paint(Color.GREEN, 1f)) }
        val ts = System.currentTimeMillis()
        return try {
            save(src, "coach_${ts}_captura.png"); save(out, "coach_${ts}_zonas.png")
            "Guardado en Imágenes/DraftCoach"
        } catch (e: Exception) { "No se pudo guardar: ${e.message}" }
    }

    private fun save(b: Bitmap, name: String) {
        val v = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/DraftCoach")
        }
        val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v) ?: error("sin acceso a la galería")
        contentResolver.openOutputStream(uri)?.use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    override fun onDestroy() {
        running = false
        overlay?.hide(); overlay = null
        vd?.release(); reader?.close()
        runCatching { projection?.stop() }; projection = null
        thread.quitSafely()
        super.onDestroy()
    }
}

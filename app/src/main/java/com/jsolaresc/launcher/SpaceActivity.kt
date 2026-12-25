package com.jsolaresc.launcher

import android.app.Activity
import android.app.AlertDialog
import android.app.usage.StorageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.storage.StorageManager
import android.view.Gravity
import android.view.View
import android.widget.CheckBox
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.util.concurrent.Executors

/**
 * Administrar espacio: apps, datos del launcher (mapas, calles), portadas, letras y
 * Descargas, ordenados por tamaño o nombre. Se despliega cada grupo, se marcan varios
 * y se borran juntos.
 */
class SpaceActivity : Activity() {

    private class Item(
        val group: String,
        val name: String,
        val detail: String?,
        val size: Long,
        val file: File? = null,
        val pkg: String? = null,
        val thumb: File? = null,
        /** Al borrarlo, avisar a quien lo usa (calles, mapa, portadas…). */
        val onDelete: (() -> Unit)? = null
    )

    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private lateinit var list: LinearLayout
    private lateinit var summary: TextView
    private lateinit var deleteButton: TextView
    private lateinit var sortButton: TextView
    private var items: List<Item> = emptyList()
    private val selected = LinkedHashSet<Item>()
    private val open = HashSet<String>()
    private var byName = false
    private var d = 1f

    private val groups = listOf("apps", "launcher", "covers", "lyrics", "downloads")

    override fun attachBaseContext(base: Context) = super.attachBaseContext(Theme.wrap(base))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        d = resources.displayMetrics.density
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setBackgroundColor(getColor(R.color.ground))
        root.setPadding(px(12), px(8), px(12), px(8))

        val bar = LinearLayout(this)
        bar.gravity = Gravity.CENTER_VERTICAL
        val back = android.widget.ImageButton(this)
        back.setImageResource(R.drawable.ic_back)
        back.setBackgroundResource(R.drawable.bg_round_button)
        back.contentDescription = getString(R.string.back)
        back.setPadding(px(9), px(9), px(9), px(9))
        back.scaleType = ImageView.ScaleType.FIT_CENTER
        back.setOnClickListener { finish() }
        bar.addView(back, LinearLayout.LayoutParams(px(36), px(36)))
        bar.addView(TextView(this).apply {
            setText(R.string.space_title)
            setTextColor(getColor(R.color.text))
            textSize = 16f
            setPadding(px(10), 0, 0, 0)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        sortButton = chip(getString(R.string.space_sort_size)) {
            byName = !byName
            sortButton.text = getString(if (byName) R.string.space_sort_name else R.string.space_sort_size)
            render()
        }
        bar.addView(sortButton, LinearLayout.LayoutParams(-2, px(32)))
        deleteButton = chip("") { confirmDelete() }
        deleteButton.setBackgroundResource(R.drawable.bg_button_accent_round)
        deleteButton.setTextColor(getColor(R.color.on_accent))
        deleteButton.visibility = View.GONE
        bar.addView(deleteButton, LinearLayout.LayoutParams(-2, px(32)).apply { marginStart = px(8) })
        root.addView(bar)

        summary = TextView(this).apply {
            setTextColor(getColor(R.color.muted))
            textSize = 10f
            setPadding(px(2), px(6), 0, px(4))
            setText(R.string.space_loading)
        }
        root.addView(summary)

        val scroll = ScrollView(this)
        list = LinearLayout(this)
        list.orientation = LinearLayout.VERTICAL
        scroll.addView(list)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        load() // al volver de desinstalar una app, se actualiza
    }

    private fun px(v: Int) = (v * d).toInt()

    private fun chip(text: String, onClick: () -> Unit) = TextView(this).apply {
        this.text = text
        setTextColor(getColor(R.color.text))
        textSize = 11f
        gravity = Gravity.CENTER
        setPadding(px(12), 0, px(12), 0)
        setBackgroundResource(R.drawable.bg_option)
        isClickable = true
        setOnClickListener { onClick() }
    }

    // ---------- Datos ----------

    private val demo by lazy { BuildConfig.DEBUG && intent?.getBooleanExtra("demo", false) == true }

    /** Datos de ejemplo para capturas (solo en la versión de prueba). */
    private fun demoItems(): List<Item> {
        val mb = 1L shl 20
        open.addAll(listOf("apps", "covers"))
        return listOf(
            Item("apps", "OsmAnd", getString(R.string.space_app_full, "118 MB", "412 MB"), 530 * mb),
            Item("apps", "Open Headunit", getString(R.string.space_app_full, "24 MB", "3 MB"), 27 * mb),
            Item("apps", "YouTube Music", getString(R.string.space_app_full, "96 MB", "61 MB"), 157 * mb),
            Item("apps", "Headunit Reloaded", getString(R.string.space_app_full, "9 MB", "1 MB"), 10 * mb),
            Item("launcher", getString(R.string.space_tiles), "osmdroid", 228 * mb),
            Item("launcher", getString(R.string.space_roads), Roads.FILE, 21 * mb),
            Item("launcher", getString(R.string.space_cache), null, 3 * mb),
            Item("covers", "Intoxicados — Otra Noche en la Luna", null, 41 * 1024),
            Item("covers", "Andres Calamaro — Alta Suciedad", null, 44 * 1024),
            Item("covers", "Soda Stereo — Nada Personal", null, 39 * 1024),
            Item("covers", "Virus — Locura", null, 43 * 1024),
            Item("lyrics", "Gustavo Cerati — Puente", null, 2 * 1024),
            Item("lyrics", "Fito Páez — 11 y 6", null, 1800),
            Item("downloads", "launcher-b180.apk", null, 2 * mb)
        )
    }

    private fun load() {
        if (demo) {
            items = demoItems()
            selected.addAll(items.filter { it.group == "covers" }.take(1))
            render()
            return
        }
        worker.execute {
            val all = ArrayList<Item>()
            try { all.addAll(apps()) } catch (e: Exception) {}
            try { all.addAll(launcherData()) } catch (e: Exception) {}
            try { all.addAll(covers()) } catch (e: Exception) {}
            try { all.addAll(lyrics()) } catch (e: Exception) {}
            try { all.addAll(downloads()) } catch (e: Exception) {}
            main.post {
                items = all
                selected.retainAll(all.toSet())
                render()
            }
        }
    }

    private fun sizeOf(f: File): Long = try {
        if (f.isFile) f.length() else f.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    } catch (e: Exception) {
        0L
    }

    private fun usageAllowed(): Boolean = try {
        val ops = getSystemService(Context.APP_OPS_SERVICE) as android.app.AppOpsManager
        @Suppress("DEPRECATION")
        ops.checkOpNoThrow(android.app.AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), packageName) ==
            android.app.AppOpsManager.MODE_ALLOWED
    } catch (e: Exception) {
        false
    }

    private fun apps(): List<Item> {
        val pm = packageManager
        val stats = if (usageAllowed()) getSystemService(Context.STORAGE_STATS_SERVICE) as StorageStatsManager else null
        val out = ArrayList<Item>()
        for (info in pm.getInstalledApplications(0)) {
            val system = info.flags and ApplicationInfo.FLAG_SYSTEM != 0 && info.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP == 0
            if (system || info.packageName == packageName) continue
            var size = File(info.sourceDir).length()
            var detail = getString(R.string.space_app_apk)
            if (stats != null) {
                try {
                    val s = stats.queryStatsForPackage(StorageManager.UUID_DEFAULT, info.packageName, Process.myUserHandle())
                    size = s.appBytes + s.dataBytes + s.cacheBytes
                    detail = getString(R.string.space_app_full, fmt(s.appBytes), fmt(s.dataBytes + s.cacheBytes))
                } catch (e: Exception) {
                }
            }
            out.add(Item("apps", pm.getApplicationLabel(info).toString(), detail, size, pkg = info.packageName))
        }
        return out
    }

    private fun launcherData(): List<Item> {
        val out = ArrayList<Item>()
        val known = mapOf(
            "osmdroid" to getString(R.string.space_tiles),
            Roads.FILE to getString(R.string.space_roads),
            "import.sqlite" to getString(R.string.space_import_temp),
            "cameras.json" to getString(R.string.space_cameras)
        )
        val skip = setOf("covers", "lyrics")
        for (f in filesDir.listFiles() ?: emptyArray()) {
            if (f.name in skip) continue
            val size = sizeOf(f)
            if (size < 64 * 1024) continue // lo chico no vale la pena listarlo
            out.add(Item("launcher", known[f.name] ?: f.name, f.name, size, file = f, onDelete = {
                if (f.name == Roads.FILE) Roads.reset()
            }))
        }
        val cache = sizeOf(cacheDir)
        if (cache > 64 * 1024) out.add(Item("launcher", getString(R.string.space_cache), null, cache, file = cacheDir))
        // Mapa sin conexión importado (osmdroid guarda las teselas en su carpeta).
        getExternalFilesDirs(null).filterNotNull().forEach { dir ->
            val s = sizeOf(dir)
            if (s > 64 * 1024) out.add(Item("launcher", getString(R.string.space_external), dir.path, s, file = dir))
        }
        return out
    }

    private fun covers(): List<Item> {
        val names = Covers.names(this)
        return (Covers.folder(this).listFiles() ?: emptyArray()).filter { it.isFile && it.name.endsWith(".jpg") }.map { f ->
            Item("covers", names.getString(f.name, null) ?: getString(R.string.space_cover_unnamed), null, f.length(),
                file = f, thumb = f, onDelete = { Covers.forgetAll() })
        }
    }

    private fun lyrics(): List<Item> {
        val names = Lyrics.names(this)
        return (Lyrics.dir(this).listFiles() ?: emptyArray()).filter { it.isFile }.map { f ->
            Item("lyrics", names.getString(f.name, null) ?: getString(R.string.space_lyrics_unnamed), null, f.length(),
                file = f, onDelete = { Lyrics.forget(f.name) })
        }
    }

    private fun downloads(): List<Item> {
        @Suppress("DEPRECATION")
        val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        return (dir.listFiles() ?: emptyArray()).map { f -> Item("downloads", f.name, null, sizeOf(f), file = f) }
    }

    // ---------- Pantalla ----------

    private fun groupTitle(g: String) = getString(
        when (g) {
            "apps" -> R.string.space_apps
            "launcher" -> R.string.space_launcher
            "covers" -> R.string.space_covers
            "lyrics" -> R.string.space_lyrics
            else -> R.string.space_downloads
        }
    )

    private fun render() {
        list.removeAllViews()
        val total = items.sumOf { it.size }
        summary.text = getString(R.string.space_summary, fmt(total), items.size) +
            if (!usageAllowed()) " · " + getString(R.string.space_usage_hint) else ""
        summary.setOnClickListener {
            if (!usageAllowed()) try {
                startActivity(Intent(android.provider.Settings.ACTION_USAGE_ACCESS_SETTINGS))
            } catch (e: Exception) {
            }
        }
        val ordered = groups.sortedByDescending { g -> if (byName) 0L else items.filter { it.group == g }.sumOf { it.size } }
        for (g in (if (byName) groups else ordered)) {
            val its = items.filter { it.group == g }
            if (its.isEmpty() && g != "covers" && g != "lyrics") continue
            list.addView(groupRow(g, its))
            if (g in open) {
                val sorted = if (byName) its.sortedBy { it.name.lowercase() } else its.sortedByDescending { it.size }
                sorted.forEach { list.addView(itemRow(it)) }
            }
        }
        val sel = selected.toList()
        deleteButton.visibility = if (sel.isEmpty()) View.GONE else View.VISIBLE
        deleteButton.text = getString(R.string.space_delete, sel.size, fmt(sel.sumOf { it.size }))
    }

    private fun groupRow(g: String, its: List<Item>): View {
        val row = LinearLayout(this)
        row.gravity = Gravity.CENTER_VERTICAL
        row.setPadding(px(4), px(8), px(4), px(8))
        row.setBackgroundResource(R.drawable.bg_header)
        row.isClickable = true
        row.setOnClickListener {
            if (!open.remove(g)) open.add(g)
            render()
        }
        val chevron = ImageView(this)
        chevron.setImageResource(R.drawable.ic_chevron_down)
        chevron.rotation = if (g in open) 0f else -90f
        row.addView(chevron, LinearLayout.LayoutParams(px(16), px(16)))
        row.addView(TextView(this).apply {
            text = groupTitle(g) + "  ·  " + its.size
            setTextColor(getColor(R.color.text))
            textSize = 13f
            setPadding(px(8), 0, 0, 0)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(TextView(this).apply {
            text = fmt(its.sumOf { it.size })
            setTextColor(getColor(R.color.muted))
            textSize = 11f
        })
        // Marcar todo el grupo (menos apps: Android pide confirmar cada una).
        if (its.isNotEmpty()) {
            val all = CheckBox(this)
            all.isChecked = its.all { it in selected }
            all.contentDescription = getString(R.string.space_select_all)
            all.setOnClickListener {
                if (all.isChecked) selected.addAll(its) else selected.removeAll(its.toSet())
                if (all.isChecked) open.add(g)
                render()
            }
            row.addView(all)
        }
        return row
    }

    private fun itemRow(it: Item): View {
        val row = LinearLayout(this)
        row.gravity = Gravity.CENTER_VERTICAL
        row.setPadding(px(24), px(3), px(4), px(3))
        row.isClickable = true
        val check = CheckBox(this)
        check.isChecked = it in selected
        val toggle = {
            if (!selected.remove(it)) selected.add(it)
            render()
        }
        check.setOnClickListener { toggle() }
        row.setOnClickListener { toggle() }
        it.thumb?.let { f ->
            val iv = ImageView(this)
            iv.scaleType = ImageView.ScaleType.CENTER_CROP
            worker.execute {
                val opts = BitmapFactory.Options().apply { inSampleSize = 4 }
                val bmp = try { BitmapFactory.decodeFile(f.path, opts) } catch (e: Exception) { null }
                main.post { iv.setImageBitmap(bmp) }
            }
            row.addView(iv, LinearLayout.LayoutParams(px(30), px(30)).apply { marginEnd = px(8) })
        }
        it.pkg?.let { p ->
            val iv = ImageView(this)
            try { iv.setImageDrawable(packageManager.getApplicationIcon(p)) } catch (e: Exception) {}
            row.addView(iv, LinearLayout.LayoutParams(px(26), px(26)).apply { marginEnd = px(8) })
        }
        val texts = LinearLayout(this)
        texts.orientation = LinearLayout.VERTICAL
        texts.addView(TextView(this).apply {
            text = it.name
            setTextColor(getColor(R.color.text))
            textSize = 11f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        it.detail?.let { det ->
            texts.addView(TextView(this).apply {
                text = det
                setTextColor(getColor(R.color.muted))
                textSize = 8f
                maxLines = 1
            })
        }
        row.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(TextView(this).apply {
            text = fmt(it.size)
            setTextColor(getColor(R.color.muted))
            textSize = 10f
            setPadding(px(8), 0, px(4), 0)
        })
        row.addView(check)
        return row
    }

    // ---------- Borrar ----------

    private fun confirmDelete() {
        val sel = selected.toList()
        if (sel.isEmpty()) return
        val apps = sel.count { it.pkg != null }
        val msg = getString(R.string.space_confirm, sel.size, fmt(sel.sumOf { it.size })) +
            if (apps > 0) "\n" + getString(R.string.space_confirm_apps, apps) else ""
        AlertDialog.Builder(this, Theme.dialogTheme(this))
            .setTitle(R.string.space_delete_title)
            .setMessage(msg)
            .setPositiveButton(R.string.space_delete_ok) { _, _ -> delete(sel) }
            .setNegativeButton(R.string.offline_cancel, null)
            .show()
    }

    private fun delete(sel: List<Item>) {
        val files = sel.filter { it.file != null }
        val apps = sel.mapNotNull { it.pkg }
        worker.execute {
            var freed = 0L
            for (it in files) {
                val f = it.file ?: continue
                val ok = try {
                    if (f == cacheDir || f.path.contains("/Android/data/")) {
                        f.listFiles()?.forEach { c -> c.deleteRecursively() }
                        true
                    } else f.deleteRecursively()
                } catch (e: Exception) {
                    false
                }
                if (ok) {
                    freed += it.size
                    it.onDelete?.invoke()
                    if (it.group == "covers") Covers.names(this).edit().remove(f.name).apply()
                    if (it.group == "lyrics") Lyrics.names(this).edit().remove(f.name).apply()
                }
            }
            Diag.log("espacio", "borrados ${files.size} archivos (${fmt(freed)})")
            main.post {
                selected.removeAll(sel.toSet())
                if (files.isNotEmpty()) Toast.makeText(this, getString(R.string.space_freed, fmt(freed)), Toast.LENGTH_LONG).show()
                // Apps: Android muestra su propia confirmación para cada una.
                pendingUninstall.addAll(apps)
                nextUninstall()
                load()
            }
        }
    }

    private val pendingUninstall = ArrayDeque<String>()

    private fun nextUninstall() {
        val pkg = pendingUninstall.removeFirstOrNull() ?: return
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(Intent(Intent.ACTION_DELETE, Uri.parse("package:$pkg")), 71)
        } catch (e: Exception) {
            nextUninstall()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 71) nextUninstall()
    }

    private fun fmt(bytes: Long): String = when {
        bytes >= 1L shl 30 -> String.format("%.1f GB", bytes / (1L shl 30).toDouble())
        bytes >= 1L shl 20 -> String.format("%.1f MB", bytes / (1L shl 20).toDouble())
        bytes >= 1L shl 10 -> "${bytes / 1024} KB"
        else -> "$bytes B"
    }
}

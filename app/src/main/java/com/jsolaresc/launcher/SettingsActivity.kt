package com.jsolaresc.launcher

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import android.text.format.Formatter
import android.widget.Switch
import android.widget.Toast
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import android.location.LocationManager
import android.media.AudioManager
import android.media.SoundPool
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.TextView
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.cachemanager.CacheManager
import org.osmdroid.tileprovider.modules.SqlTileWriter
import org.osmdroid.util.BoundingBox

class SettingsActivity : Activity() {

    private lateinit var audio: AudioManager
    private var soundPool: SoundPool? = null
    private var alertSound = 0
    private val downloads = mutableListOf<CacheManager>()
    private var writer: SqlTileWriter? = null
    private val store by lazy { TileCache(this) }
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    override fun attachBaseContext(base: Context) = super.attachBaseContext(Theme.wrap(base))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Diag.installCrashLog(this)
        NavMap.configure(this)
        RealTime.installTlsFix()
        setContentView(R.layout.activity_settings)
        audio = getSystemService(Context.AUDIO_SERVICE) as AudioManager

        findViewById<View>(R.id.settings_back).setOnClickListener { finish() }
        val version = try {
            packageManager.getPackageInfo(packageName, 0).versionName
        } catch (e: Exception) {
            ""
        }
        findViewById<TextView>(R.id.settings_version).text = getString(R.string.version, version)
        findViewById<TextView>(R.id.version_big).text = version
        findViewById<View>(R.id.stereo_settings).setOnClickListener { openStereoSettings() }
        setupOsmandHome()
        setupDockCard()
        setupTools()
        setupPlacesCard()

        // Arranque en frío del GPS: borra los datos viejos (por ejemplo, de cuando la fecha estaba en 2007).
        findViewById<View>(R.id.gps_reset).setOnClickListener {
            val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
            for (cmd in listOf("delete_aiding_data", "force_time_injection", "force_xtra_injection")) {
                try {
                    lm.sendExtraCommand(LocationManager.GPS_PROVIDER, cmd, null)
                } catch (e: Exception) {
                }
            }
            Toast.makeText(this, R.string.gps_reset_done, Toast.LENGTH_LONG).show()
        }
        findViewById<View>(R.id.gmaps_notifications).setOnClickListener {
            openFirst(
                Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, GMAPS)
            )
        }
        findViewById<View>(R.id.gmaps_pip).setOnClickListener {
            openFirst(
                Intent("android.settings.PICTURE_IN_PICTURE_SETTINGS", android.net.Uri.parse("package:$GMAPS")),
                Intent("android.settings.PICTURE_IN_PICTURE_SETTINGS")
            )
        }

        setupTheme()
        setupStyle()
        setupMenu()
        setupDestMode()
        setupTrip()
        setupPhoneAndBackup()
        setupBottomCard()
        setupVolumes()
        setupOfflineMap()
    }

    private val GMAPS = "com.google.android.apps.maps"

    /** Voz de OsmAnd sobre la música. */
    private fun setupOsmandHome() {
        val voice = findViewById<Switch>(R.id.pause_voice)
        voice.isChecked = Prefs.pauseForVoice(this)
        voice.setOnCheckedChangeListener { _, on -> Prefs.setPauseForVoice(this, on) }
        findViewById<View>(R.id.pause_voice_row).setOnClickListener { voice.toggle() }
    }

    /** Abre la primera pantalla de ajustes que exista; si ninguna, la ficha de la app. */
    private fun openFirst(vararg intents: Intent) {
        for (i in intents) {
            try {
                startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return
            } catch (e: Exception) {
            }
        }
        try {
            startActivity(
                Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:$GMAPS"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (e: Exception) {
        }
    }

    /** Ajustes del fabricante (desde ahí se entra a los de fábrica con el código). */
    private fun openStereoSettings() {
        try {
            startActivity(
                Intent(Intent.ACTION_MAIN)
                    .setComponent(ComponentName("com.ts.MainUI", "com.ts.set.SetMainActivity"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (e: Exception) {
            Toast.makeText(this, R.string.stereo_settings_missing, Toast.LENGTH_SHORT).show()
        }
    }

    // ---------- Tema ----------

    // ---------- Barra inferior ----------

    private val reqDockApp = 43
    private lateinit var dockList: LinearLayout
    private var dockItems: MutableList<DockConfig.Item> = mutableListOf()
    /** Acceso al que se le cambia la app (null: agregar uno nuevo). */
    private var dockTarget: String? = null

    private fun setupDockCard() {
        dockList = findViewById(R.id.dock_list)
        dockItems = DockConfig.load(this)
        renderDockList()
        findViewById<View>(R.id.dock_add).setOnClickListener {
            dockTarget = null
            pickDockApp()
        }
        findViewById<View>(R.id.dock_reset).setOnClickListener {
            AlertDialog.Builder(this, Theme.dialogTheme(this))
                .setMessage(R.string.dock_reset_confirm)
                .setPositiveButton(R.string.dock_reset) { _, _ ->
                    DockConfig.reset(this)
                    dockItems = DockConfig.load(this)
                    renderDockList()
                }
                .setNegativeButton(R.string.offline_cancel, null)
                .show()
        }
    }

    private fun saveDock() {
        DockConfig.save(this, dockItems)
        renderDockList()
    }

    private fun pickDockApp() {
        @Suppress("DEPRECATION")
        startActivityForResult(
            Intent(this, AppsActivity::class.java)
                .putExtra(AppsActivity.EXTRA_PICK_KEY, AppsActivity.PICK_RETURN)
                .putExtra(AppsActivity.EXTRA_PICK_LABEL, getString(R.string.dock_pick)),
            reqDockApp
        )
    }

    private fun onDockAppPicked(resultCode: Int, data: Intent?) {
        val flat = data?.getStringExtra(AppsActivity.EXTRA_COMPONENT)
        val component = flat?.let { ComponentName.unflattenFromString(it) }
        if (resultCode != RESULT_OK || component == null) return
        val label = data.getStringExtra(AppsActivity.EXTRA_APP_LABEL) ?: component.packageName
        val target = dockTarget?.let { id -> dockItems.firstOrNull { it.id == id } }
        if (target != null) {
            if (target.component != null) {
                target.component = component.flattenToString()
                if (DockConfig.ICONS.containsKey(target.icon).not()) target.icon = DockConfig.guessIcon(component.packageName)
            } else {
                // Fijo (Android Auto, Mapa, Radio, Teléfono): se guarda en Dock como antes.
                Dock.save(this, target.id, component)
            }
            saveDock()
            return
        }
        val item = DockConfig.newApp(component, label)
        dockItems.removeAll { it.id == item.id }
        // Antes de Ajustes, si está; si no, al final.
        val at = dockItems.indexOfFirst { it.id == DockConfig.SETTINGS && it.visible }
        if (at >= 0) dockItems.add(at, item) else dockItems.add(item)
        saveDock()
        chooseDockIcon(item)
    }

    private fun renderDockList() {
        val d = resources.displayMetrics.density
        dockList.removeAllViews()
        dockItems.forEachIndexed { index, item ->
            val row = LinearLayout(this)
            row.orientation = LinearLayout.HORIZONTAL
            row.gravity = Gravity.CENTER_VERTICAL
            row.setPadding(0, (4 * d).toInt(), 0, (4 * d).toInt())
            row.isClickable = true
            row.setOnClickListener { editDockItem(item) }

            val icon = android.widget.ImageView(this)
            icon.setImageDrawable(DockConfig.drawable(this, item))
            icon.alpha = if (item.visible) 1f else 0.4f
            row.addView(icon, LinearLayout.LayoutParams((20 * d).toInt(), (20 * d).toInt()))

            val texts = LinearLayout(this)
            texts.orientation = LinearLayout.VERTICAL
            texts.setPadding((10 * d).toInt(), 0, 0, 0)
            val name = TextView(this)
            name.text = item.label
            name.setTextColor(getColor(if (item.visible) R.color.text else R.color.muted))
            name.textSize = 11f
            texts.addView(name)
            dockDetail(item)?.let {
                val sub = TextView(this)
                sub.text = it
                sub.setTextColor(getColor(R.color.muted))
                sub.textSize = 8f
                sub.maxLines = 1
                texts.addView(sub)
            }
            row.addView(texts, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

            fun arrow(res: Int, delta: Int) {
                val b = android.widget.ImageButton(this)
                b.setImageResource(res)
                b.setBackgroundResource(R.drawable.bg_option)
                b.scaleType = android.widget.ImageView.ScaleType.CENTER_INSIDE
                b.setPadding((7 * d).toInt(), (7 * d).toInt(), (7 * d).toInt(), (7 * d).toInt())
                val target = index + delta
                b.isEnabled = target in dockItems.indices
                b.alpha = if (b.isEnabled) 1f else 0.3f
                b.setOnClickListener {
                    java.util.Collections.swap(dockItems, index, target)
                    saveDock()
                }
                val lp = LinearLayout.LayoutParams((32 * d).toInt(), (30 * d).toInt())
                lp.marginStart = (5 * d).toInt()
                row.addView(b, lp)
            }
            arrow(R.drawable.ic_prev, -1)
            arrow(R.drawable.ic_next, 1)

            val sw = Switch(this)
            sw.isChecked = item.visible
            sw.thumbTintList = android.content.res.ColorStateList.valueOf(getColor(R.color.text))
            sw.trackTintList = android.content.res.ColorStateList.valueOf(getColor(R.color.accent))
            sw.setOnCheckedChangeListener { _, on ->
                item.visible = on
                saveDock()
            }
            val slp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, (30 * d).toInt())
            slp.marginStart = (8 * d).toInt()
            row.addView(sw, slp)
            dockList.addView(row)
        }
    }

    private fun appName(component: ComponentName): String = try {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(component.packageName, 0)).toString()
    } catch (e: Exception) {
        component.packageName
    }

    /** Qué abre cada acceso (renglón chico). */
    private fun dockDetail(item: DockConfig.Item): String? {
        item.component?.let { return getString(R.string.dock_app_detail, appName(ComponentName.unflattenFromString(it)!!)) }
        Dock.saved(this, item.id)?.let { if (item.id != DockConfig.SETTINGS) return getString(R.string.dock_app_detail, appName(it)) }
        return when (item.id) {
            DockConfig.AUTO -> getString(R.string.dock_auto_detail)
            DockConfig.MAPS -> getString(R.string.dock_app_detail, Dock.navigatorName(this))
            else -> null
        }
    }

    private fun editDockItem(item: DockConfig.Item) {
        val canChangeApp = item.component != null ||
            item.id in listOf(DockConfig.AUTO, DockConfig.MAPS, DockConfig.RADIO, DockConfig.PHONE)
        val options = ArrayList<Pair<Int, () -> Unit>>()
        options.add(R.string.dock_icon to { chooseDockIcon(item) })
        options.add(R.string.dock_rename to { renameDockItem(item) })
        if (canChangeApp) options.add(R.string.dock_change_app to {
            dockTarget = item.id
            pickDockApp()
        })
        if (item.component != null) options.add(R.string.dock_remove to {
            dockItems.remove(item)
            saveDock()
        })
        AlertDialog.Builder(this, Theme.dialogTheme(this))
            .setTitle(item.label)
            .setItems(options.map { getString(it.first) }.toTypedArray()) { _, which -> options[which].second() }
            .setNegativeButton(R.string.offline_cancel, null)
            .show()
    }

    private fun renameDockItem(item: DockConfig.Item) {
        val input = android.widget.EditText(this)
        input.setText(item.label)
        input.setSelection(item.label.length)
        input.setSingleLine()
        input.setTextColor(getColor(R.color.text))
        val d = resources.displayMetrics.density
        val box = android.widget.FrameLayout(this)
        box.setPadding((20 * d).toInt(), (8 * d).toInt(), (20 * d).toInt(), 0)
        box.addView(input)
        AlertDialog.Builder(this, Theme.dialogTheme(this))
            .setTitle(R.string.dock_rename)
            .setView(box)
            .setPositiveButton(R.string.dock_ok) { _, _ ->
                val text = input.text.toString().trim()
                if (text.isNotEmpty()) {
                    item.label = text
                    saveDock()
                }
            }
            .setNegativeButton(R.string.offline_cancel, null)
            .show()
    }

    /** Grilla de íconos de línea (y el de la app, si es una agregada). */
    private fun chooseDockIcon(item: DockConfig.Item) {
        val d = resources.displayMetrics.density
        val keys = ArrayList<String>()
        if (item.component != null) keys.add(DockConfig.ICON_ORIGINAL)
        keys.addAll(DockConfig.ICONS.keys)
        var dialog: AlertDialog? = null
        val grid = android.widget.GridLayout(this)
        grid.columnCount = 8
        grid.setPadding((12 * d).toInt(), (8 * d).toInt(), (12 * d).toInt(), 0)
        for (key in keys) {
            val b = android.widget.ImageButton(this)
            val drawable = if (key == DockConfig.ICON_ORIGINAL) {
                DockConfig.drawable(this, DockConfig.Item("x", "", key, true, item.component))
            } else getDrawable(DockConfig.ICONS[key]!!)
            b.setImageDrawable(drawable)
            b.scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
            b.setBackgroundResource(if (key == item.icon) R.drawable.bg_dock_item_active else R.drawable.bg_option)
            b.setPadding((9 * d).toInt(), (9 * d).toInt(), (9 * d).toInt(), (9 * d).toInt())
            b.contentDescription = if (key == DockConfig.ICON_ORIGINAL) getString(R.string.dock_icon_original) else key
            b.setOnClickListener {
                item.icon = key
                saveDock()
                dialog?.dismiss()
            }
            val lp = android.widget.GridLayout.LayoutParams()
            lp.width = (40 * d).toInt()
            lp.height = (40 * d).toInt()
            lp.setMargins((3 * d).toInt(), (3 * d).toInt(), (3 * d).toInt(), (3 * d).toInt())
            grid.addView(b, lp)
        }
        dialog = AlertDialog.Builder(this, Theme.dialogTheme(this))
            .setTitle(getString(R.string.dock_icon) + " · " + item.label)
            .setView(android.widget.ScrollView(this).apply { addView(grid) })
            .setNegativeButton(R.string.offline_cancel, null)
            .show()
    }

    // ---------- Equipo: Android Auto por USB, actualización y reporte ----------

    private lateinit var equipoStatus: TextView

    private fun equipoMessage(text: String) {
        equipoStatus.visibility = View.VISIBLE
        equipoStatus.text = text
        // También en Portadas (los zips y la precarga se ven ahí).
        findViewById<TextView>(R.id.covers_status)?.apply { visibility = View.VISIBLE; this.text = text }
        if (section == "musica") renderCoverCounts()
    }

    private fun setupTools() {
        equipoStatus = findViewById(R.id.equipo_status)
        val auto = findViewById<Switch>(R.id.auto_usb)
        auto.isChecked = Prefs.autoOnUsb(this)
        auto.setOnCheckedChangeListener { _, on -> Prefs.setAutoOnUsb(this, on) }
        findViewById<View>(R.id.auto_usb_row).setOnClickListener { auto.toggle() }

        findViewById<View>(R.id.check_update).setOnClickListener {
            // Android pide una vez permiso para que el launcher instale su propia versión nueva.
            if (!packageManager.canRequestPackageInstalls()) {
                openFirst(
                    Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, android.net.Uri.parse("package:$packageName"))
                )
                return@setOnClickListener
            }
            // Cartel con lo que va pasando: buscar, bajar, instalar (y que el launcher se reinicia).
            val dialog = android.app.AlertDialog.Builder(this, Theme.dialogTheme(this))
                .setTitle(R.string.update_title)
                .setMessage(R.string.update_checking)
                .setCancelable(false)
                .setPositiveButton(R.string.ok, null)
                .create()
            dialog.show()
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).isEnabled = false
            Updater.run(this) { msg ->
                equipoMessage(msg)
                if (!dialog.isShowing) return@run
                dialog.setMessage(msg)
                // Terminó (al día, error o esperando que confirmes en Android): se puede cerrar.
                dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).isEnabled = !Updater.running || msg.contains("Instalando")
                if (!Updater.running) dialog.setCancelable(true)
            }
        }

        Rollback.available(this)?.let { findViewById<TextView>(R.id.rollback_title).text = getString(R.string.rollback_to, it) }
        findViewById<View>(R.id.rollback).setOnClickListener { askRollback() }

        findViewById<View>(R.id.preload_covers).setOnClickListener { askCovers() }
        findViewById<View>(R.id.manage_space).setOnClickListener {
            // Borrar de Descargas necesita permiso de almacenamiento.
            if (checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(android.Manifest.permission.WRITE_EXTERNAL_STORAGE, android.Manifest.permission.READ_EXTERNAL_STORAGE), 72)
            }
            startActivity(Intent(this, SpaceActivity::class.java))
        }

        findViewById<View>(R.id.make_report).setOnClickListener {
            equipoMessage(getString(R.string.report_making))
            findOnUsb { false } // completa lastRoots (dónde hay pendrives)
            val roots = lastRoots
            worker.execute {
                val text = try {
                    Report.build(this, roots)
                } catch (e: Exception) {
                    "Error armando el reporte: $e"
                }
                @Suppress("DEPRECATION")
                val internal = android.os.Environment.getExternalStorageDirectory().path
                val usb = roots.filter {
                    it.path.startsWith("/storage/") && !it.path.startsWith(internal) &&
                        !it.path.startsWith("/storage/emulated") && !it.path.startsWith("/storage/self") && it.canWrite()
                }
                val saved = Report.save(this, text, usb)
                main.post {
                    equipoMessage(
                        if (saved.isEmpty()) getString(R.string.report_failed, "sin lugar donde escribir")
                        else getString(R.string.report_done, saved.joinToString("\n"))
                    )
                }
            }
        }
    }

    private fun askRollback() {
        if (!packageManager.canRequestPackageInstalls()) {
            openFirst(Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, android.net.Uri.parse("package:$packageName")))
            return
        }
        AlertDialog.Builder(this, Theme.dialogTheme(this))
            .setTitle(R.string.rollback)
            .setMessage(getString(R.string.rollback_text, Rollback.available(this) ?: getString(R.string.rollback_download)))
            .setPositiveButton(R.string.rollback_do) { _, _ ->
                equipoMessage(getString(R.string.update_checking))
                Rollback.run(this) { equipoMessage(it) }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    // ---------- Destinos rápidos: editar desde Ajustes ----------

    private lateinit var placesList: LinearLayout
    private var placesEdit: MutableList<Place> = mutableListOf()

    private fun setupPlacesCard() {
        placesList = findViewById(R.id.places_list)
        findViewById<View>(R.id.places_add).setOnClickListener { askPlace(null) }
        PhoneLink.placesListeners.add(placesListener)
    }

    /** Se editaron desde el celular con esta pantalla abierta. */
    private val placesListener: () -> Unit = { renderPlacesList() }

    private fun renderPlacesList() {
        if (!::placesList.isInitialized) return
        placesEdit = Places.load(this)
        val d = resources.displayMetrics.density
        placesList.removeAllViews()
        if (placesEdit.isEmpty()) {
            placesList.addView(TextView(this).apply {
                setText(R.string.places_empty)
                setTextColor(getColor(R.color.muted))
                textSize = 10f
                setPadding(0, (4 * d).toInt(), 0, (4 * d).toInt())
            })
            return
        }
        placesEdit.forEachIndexed { index, place ->
            val row = LinearLayout(this)
            row.orientation = LinearLayout.HORIZONTAL
            row.gravity = Gravity.CENTER_VERTICAL
            row.setPadding(0, (3 * d).toInt(), 0, (3 * d).toInt())
            row.isClickable = true
            row.setOnClickListener { editPlace(index) }
            val icon = android.widget.ImageView(this)
            icon.setImageResource(place.iconRes)
            icon.alpha = if (index < Places.VISIBLE) 1f else 0.55f
            row.addView(icon, LinearLayout.LayoutParams((18 * d).toInt(), (18 * d).toInt()))
            val name = TextView(this)
            name.text = if (index < Places.VISIBLE) place.name else place.name + "  ·  " + getString(R.string.places_more_tag)
            name.setTextColor(getColor(R.color.text))
            name.textSize = 11f
            name.setPadding((10 * d).toInt(), 0, 0, 0)
            row.addView(name, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            fun arrow(res: Int, delta: Int) {
                val b = android.widget.ImageButton(this)
                b.setImageResource(res)
                b.rotation = 90f
                b.setBackgroundResource(R.drawable.bg_option)
                b.scaleType = android.widget.ImageView.ScaleType.CENTER_INSIDE
                b.setPadding((7 * d).toInt(), (7 * d).toInt(), (7 * d).toInt(), (7 * d).toInt())
                val target = index + delta
                b.isEnabled = target in placesEdit.indices
                b.alpha = if (b.isEnabled) 1f else 0.3f
                b.contentDescription = if (delta < 0) "Subir" else "Bajar"
                b.setOnClickListener {
                    java.util.Collections.swap(placesEdit, index, target)
                    commitPlaces()
                }
                val lp = LinearLayout.LayoutParams((32 * d).toInt(), (30 * d).toInt())
                lp.marginStart = (5 * d).toInt()
                row.addView(b, lp)
            }
            arrow(R.drawable.ic_prev, -1)
            arrow(R.drawable.ic_next, 1)
            placesList.addView(row)
        }
    }

    private fun commitPlaces() {
        val old = Places.load(this)
        Places.save(this, placesEdit)
        OsmAnd.syncFavorites(this, old, placesEdit)
        renderPlacesList()
    }

    private fun editPlace(index: Int) {
        val place = placesEdit.getOrNull(index) ?: return
        val options = arrayOf(getString(R.string.places_rename), getString(R.string.places_readdress), getString(R.string.places_delete))
        AlertDialog.Builder(this, Theme.dialogTheme(this))
            .setTitle(place.name)
            .setItems(options) { _, which ->
                when (which) {
                    0 -> askText(getString(R.string.places_rename), place.name) { text ->
                        placesEdit[index] = place.copy(name = text)
                        commitPlaces()
                    }
                    1 -> askPlace(index)
                    2 -> {
                        placesEdit.removeAt(index)
                        commitPlaces()
                    }
                }
            }
            .setNegativeButton(R.string.offline_cancel, null)
            .show()
    }

    private fun askText(title: String, value: String, onOk: (String) -> Unit) {
        val input = android.widget.EditText(this)
        input.setText(value)
        input.setSelection(value.length)
        input.setSingleLine()
        input.setTextColor(getColor(R.color.text))
        val d = resources.displayMetrics.density
        val box = android.widget.FrameLayout(this)
        box.setPadding((20 * d).toInt(), (8 * d).toInt(), (20 * d).toInt(), 0)
        box.addView(input)
        AlertDialog.Builder(this, Theme.dialogTheme(this))
            .setTitle(title)
            .setView(box)
            .setPositiveButton(R.string.dock_ok) { _, _ ->
                val t = input.text.toString().trim()
                if (t.isNotEmpty()) onOk(t)
            }
            .setNegativeButton(R.string.offline_cancel, null)
            .show()
    }

    /** Nuevo destino (index null) o cambiar la dirección de uno: nombre + dirección, buscada en OsmAnd. */
    private fun askPlace(index: Int?) {
        if (NavLaunch.osmand(this) == null) {
            Toast.makeText(this, R.string.places_need_osmand, Toast.LENGTH_LONG).show()
            return
        }
        val current = index?.let { placesEdit.getOrNull(it) }
        val d = resources.displayMetrics.density
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding((20 * d).toInt(), (8 * d).toInt(), (20 * d).toInt(), 0)
        val name = android.widget.EditText(this).apply {
            hint = getString(R.string.places_name)
            setText(current?.name ?: "")
            setSingleLine()
            setTextColor(getColor(R.color.text))
            setHintTextColor(getColor(R.color.muted))
        }
        val address = android.widget.EditText(this).apply {
            hint = getString(R.string.places_address)
            setSingleLine()
            setTextColor(getColor(R.color.text))
            setHintTextColor(getColor(R.color.muted))
        }
        if (current == null) box.addView(name)
        box.addView(address)
        AlertDialog.Builder(this, Theme.dialogTheme(this))
            .setTitle(current?.name ?: getString(R.string.places_add))
            .setView(box)
            .setPositiveButton(R.string.places_search) { _, _ ->
                val n = (if (current == null) name.text.toString() else current.name).trim()
                val a = address.text.toString().trim()
                if (n.isEmpty() || a.isEmpty()) return@setPositiveButton
                Toast.makeText(this, R.string.places_searching, Toast.LENGTH_SHORT).show()
                findPlace(a) { results ->
                    if (results.isEmpty()) {
                        Toast.makeText(this, R.string.places_not_found, Toast.LENGTH_LONG).show()
                        return@findPlace
                    }
                    val labels = results.map { r ->
                        listOfNotNull(r.localName, r.localTypeName?.takeIf { it.isNotBlank() }).joinToString(" · ")
                    }.toTypedArray()
                    AlertDialog.Builder(this, Theme.dialogTheme(this))
                        .setTitle(R.string.places_choose)
                        .setItems(labels) { _, which ->
                            val r = results[which]
                            val p = current?.copy(lat = r.latitude, lon = r.longitude) ?: Place(n, r.latitude, r.longitude)
                            if (index == null) placesEdit.add(p) else placesEdit[index] = p
                            commitPlaces()
                        }
                        .setNegativeButton(R.string.offline_cancel, null)
                        .show()
                }
            }
            .setNegativeButton(R.string.offline_cancel, null)
            .show()
    }

    /** Dirección completa y, si no aparece, solo calle y altura. */
    private fun findPlace(address: String, done: (List<net.osmand.aidlapi.search.SearchResult>) -> Unit) {
        val here = Places.load(this).firstOrNull()
        val lat = here?.lat ?: -34.6037
        val lon = here?.lon ?: -58.3816
        OsmAnd.search(this, address, lat, lon) { results ->
            if (results.isNotEmpty()) return@search done(results)
            val short = address.substringBefore(",").trim()
            if (short == address) return@search done(emptyList())
            OsmAnd.search(this, short, lat, lon) { done(it) }
        }
    }

    override fun onResume() {
        super.onResume()
        // Los destinos pueden haber cambiado desde el inicio o desde destinos.txt.
        renderPlacesList()
        findViewById<TextView>(R.id.call_box_detail).setText(if (CallBox.enabled(this)) R.string.call_box_on else R.string.call_box_off)
    }


    private fun setupTheme() {
        val options = mapOf(
            R.id.theme_light to Prefs.THEME_LIGHT,
            R.id.theme_dark to Prefs.THEME_DARK,
            R.id.theme_auto to Prefs.THEME_AUTO
        )
        val current = Prefs.theme(this)
        for ((id, value) in options) {
            val view = findViewById<View>(id)
            view.isSelected = value == current
            view.setOnClickListener {
                if (value == Prefs.theme(this)) return@setOnClickListener
                Prefs.setTheme(this, value)
                recreate()
            }
        }
    }

    // ---------- Menú lateral ----------

    // 8 secciones: entran todas sin deslizar en la pantalla de 600 px.
    private val menu = listOf(
        Triple("pantalla", R.drawable.ic_display, R.string.menu_display),
        Triple("destinos", R.drawable.ic_map_pin, R.string.menu_places),
        Triple("nav", R.drawable.ic_nav_arrow, R.string.menu_nav),
        Triple("sonido", R.drawable.ic_vol_high, R.string.menu_sound),
        Triple("musica", R.drawable.ic_music, R.string.menu_music),
        Triple("viaje", R.drawable.ic_car, R.string.menu_trip),
        Triple("celular", R.drawable.ic_phone, R.string.menu_phone),
        Triple("equipo", R.drawable.ic_settings, R.string.menu_device),
    )
    /** Tarjetas (android:tag) que muestra cada sección. */
    private val sectionCards = mapOf("pantalla" to setOf("pantalla", "barra"), "nav" to setOf("nav", "mapa"))
    private var section = "pantalla"

    private fun setupMenu() {
        val list = findViewById<LinearLayout>(R.id.settings_menu)
        val d = resources.displayMetrics.density
        list.removeAllViews()
        for ((cat, icon, label) in menu) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding((14 * d).toInt(), 0, (10 * d).toInt(), 0)
                background = getDrawable(R.drawable.bg_dock_item)
                tag = cat
                isClickable = true
                setOnClickListener { showSection(cat) }
            }
            row.addView(ImageView(this).apply {
                setImageResource(icon)
                tag = "icon"
            }, LinearLayout.LayoutParams((20 * d).toInt(), (20 * d).toInt()))
            row.addView(TextView(this).apply {
                setText(label)
                textSize = 14f
                tag = "label"
                setPadding((14 * d).toInt(), 0, 0, 0)
            })
            list.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (37 * d).toInt()).apply { bottomMargin = (1 * d).toInt() })
        }
        showSection(intent?.getStringExtra("section") ?: section)
    }

    private fun showSection(cat: String, keepScroll: Boolean = false) {
        section = cat
        val list = findViewById<LinearLayout>(R.id.settings_menu)
        for (i in 0 until list.childCount) {
            val row = list.getChildAt(i)
            val on = row.tag == cat
            row.background = getDrawable(if (on) R.drawable.bg_dock_item_active else R.drawable.bg_dock_item)
            val color = getColor(if (on) R.color.selected_text else R.color.text)
            row.findViewWithTag<ImageView>("icon")?.imageTintList = android.content.res.ColorStateList.valueOf(color)
            row.findViewWithTag<TextView>("label")?.setTextColor(color)
        }
        val content = findViewById<LinearLayout>(R.id.settings_content)
        for (i in 0 until content.childCount) {
            val v = content.getChildAt(i)
            v.visibility = if (v.tag in (sectionCards[cat] ?: setOf(cat))) View.VISIBLE else View.GONE
        }
        if (!keepScroll) findViewById<android.widget.ScrollView>(R.id.settings_scroll).scrollTo(0, 0)
        if (cat == "musica") renderCoverCounts()
        if (cat == "viaje") {
            renderService()
            renderTrips()
        }
        if (cat == "equipo") renderSpace()
        if (cat == "celular") setupPhoneAndBackup()
    }

    private fun renderSpace() {
        val fs = StatFs(filesDir.path)
        findViewById<TextView>(R.id.space_detail).text = getString(
            R.string.space_detail, Formatter.formatShortFileSize(this, fs.availableBytes), Formatter.formatShortFileSize(this, fs.totalBytes)
        )
    }

    private fun renderCoverCounts() {
        val lyr = Lyrics.dir(this).list()?.count { it.endsWith(".lrc") } ?: 0
        val loc = java.util.Locale("es", "AR")
        findViewById<TextView>(R.id.covers_counts).text = getString(R.string.covers_counts, String.format(loc, "%,d", Covers.count(this)))
        findViewById<TextView>(R.id.lyrics_counts).text = getString(R.string.lyrics_counts, String.format(loc, "%,d", lyr))
    }

    private fun setupDestMode() {
        val phone = findViewById<View>(R.id.dest_phone)
        val osmand = findViewById<View>(R.id.dest_osmand)
        fun render() {
            phone.isSelected = Prefs.destOnPhone(this)
            osmand.isSelected = !Prefs.destOnPhone(this)
        }
        phone.setOnClickListener { Prefs.setDestOnPhone(this, true); render() }
        osmand.setOnClickListener { Prefs.setDestOnPhone(this, false); render() }
        render()
    }

    private fun setupStyle() {
        val options = mapOf(
            R.id.style_mercedes to Prefs.STYLE_MERCEDES, R.id.style_classic to Prefs.STYLE_CLASSIC,
            R.id.style_sport to Prefs.STYLE_SPORT, R.id.style_analog to Prefs.STYLE_ANALOG
        )
        for ((id, value) in options) {
            val view = findViewById<View>(id)
            view.isSelected = value == Prefs.style(this)
            view.setOnClickListener {
                if (value == Prefs.style(this)) return@setOnClickListener
                Prefs.setStyle(this, value)
                recreate()
            }
        }
    }

    // ---------- Viajes (y service) ----------

    private val esAr = Locale("es", "AR")
    private fun fmtKm(km: Double) = String.format(esAr, "%,d", Math.round(km))
    private var tripsShown = TRIPS_PAGE

    private fun setupTrip() {
        findViewById<View>(R.id.service_edit).setOnClickListener { editService() }
        findViewById<View>(R.id.service_done).setOnClickListener { confirmService() }
        renderService()
    }

    private fun renderService() {
        val left = Trip.kmToService(this)
        val every = Trip.serviceEveryKm(this)
        val since = Trip.kmSinceService(this)
        findViewById<TextView>(R.id.service_label).setText(if (left > 0) R.string.service_label else R.string.service_label_over)
        findViewById<TextView>(R.id.service_left).text = getString(R.string.service_km, fmtKm(Math.abs(left)))
        findViewById<ProgressBar>(R.id.service_bar).apply {
            progress = (since / every * 1000).toInt().coerceIn(0, 1000)
            progressTintList = if (left > SERVICE_SOON) getColorStateList(R.color.accent)
            else android.content.res.ColorStateList.valueOf(0xFFF2A33A.toInt())
        }
        findViewById<TextView>(R.id.service_since).text = getString(R.string.service_since, fmtKm(since.coerceAtLeast(0.0)))
        findViewById<TextView>(R.id.service_every).text = getString(R.string.service_every, fmtKm(every.toDouble()))
        // Recién cuando se acerca pasa a ser lo principal; antes está adentro de Editar.
        findViewById<View>(R.id.service_done).visibility = if (left <= SERVICE_SOON) View.VISIBLE else View.GONE
    }

    private fun saveService(change: () -> Unit) {
        change()
        renderService()
        PhoneLink.sendAsync(Trip.carStats(this))
    }

    private fun confirmService() {
        AlertDialog.Builder(this, Theme.dialogTheme(this))
            .setTitle(R.string.service_confirm)
            .setMessage(getString(R.string.service_confirm_text, fmtKm(Trip.serviceEveryKm(this).toDouble())))
            .setPositiveButton(R.string.service_yes) { _, _ -> saveService { Trip.serviceDone(this) } }
            .setNegativeButton(R.string.offline_cancel, null)
            .show()
    }

    /** Dos barras: cuánto falta (lo que dice el tablero) y cada cuánto es. */
    private fun editService() {
        val d = resources.displayMetrics.density
        var every = Trip.serviceEveryKm(this).coerceIn(Trip.EVERY_MIN, Trip.EVERY_MAX)
        var left = Trip.kmToService(this)
        var touched = false
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding((20 * d).toInt(), (6 * d).toInt(), (20 * d).toInt(), 0)

        class Slider(label: Int, val step: Int, val min: Int, var max: Int, val onValue: (Int) -> Unit) {
            val number = TextView(this@SettingsActivity).apply {
                setTextColor(getColor(R.color.text))
                textSize = 22f
                typeface = android.graphics.Typeface.create(getString(R.string.font_ui), android.graphics.Typeface.NORMAL)
            }
            val bar = SeekBar(this@SettingsActivity)

            init {
                val head = LinearLayout(this@SettingsActivity)
                head.gravity = Gravity.BOTTOM
                head.addView(TextView(this@SettingsActivity).apply {
                    setText(label)
                    setTextColor(getColor(R.color.muted))
                    textSize = 12f
                }, LinearLayout.LayoutParams(0, -2, 1f))
                head.addView(number)
                box.addView(head)
                val line = LinearLayout(this@SettingsActivity)
                line.gravity = Gravity.CENTER_VERTICAL
                line.addView(stepButton(R.drawable.ic_minus, R.string.offline_less) { move(-1) }, LinearLayout.LayoutParams((40 * d).toInt(), (40 * d).toInt()))
                bar.progressTintList = getColorStateList(R.color.accent)
                bar.progressBackgroundTintList = getColorStateList(R.color.track)
                bar.thumbTintList = getColorStateList(R.color.text)
                bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                        if (fromUser) onValue(min + progress * step)
                    }

                    override fun onStartTrackingTouch(seekBar: SeekBar) {}
                    override fun onStopTrackingTouch(seekBar: SeekBar) {}
                })
                line.addView(bar, LinearLayout.LayoutParams(0, (40 * d).toInt(), 1f))
                line.addView(stepButton(R.drawable.ic_plus, R.string.offline_more) { move(1) }, LinearLayout.LayoutParams((40 * d).toInt(), (40 * d).toInt()))
                box.addView(line, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = (8 * d).toInt() })
            }

            private fun move(n: Int) = onValue((min + (bar.progress + n) * step).coerceIn(min, max))

            fun show(v: Double) {
                bar.max = (max - min) / step
                bar.progress = Math.round((v - min) / step).toInt().coerceIn(0, bar.max)
                number.text = getString(R.string.service_km, fmtKm(v))
            }
        }

        lateinit var leftBar: Slider
        lateinit var everyBar: Slider
        fun render() {
            leftBar.max = every
            leftBar.show(left)
            everyBar.show(every.toDouble())
        }
        leftBar = Slider(R.string.service_edit_left, 100, 0, every) { touched = true; left = it.toDouble(); render() }
        everyBar = Slider(R.string.service_edit_every, 1000, Trip.EVERY_MIN, Trip.EVERY_MAX) {
            // Los km hechos son los mismos: cambia lo que falta.
            touched = true
            left += it - every
            every = it
            render()
        }
        render()
        AlertDialog.Builder(this, Theme.dialogTheme(this))
            .setTitle(R.string.service_edit_title)
            .setView(box)
            .setPositiveButton(R.string.dock_ok) { _, _ -> if (touched) saveService { Trip.setService(this, every, left) } }
            .setNegativeButton(R.string.offline_cancel, null)
            .setNeutralButton(R.string.service_done_button) { _, _ -> confirmService() }
            .show()
    }

    private fun stepButton(icon: Int, desc: Int, onTap: () -> Unit) = android.widget.ImageButton(this).apply {
        val pad = (10 * resources.displayMetrics.density).toInt()
        setImageResource(icon)
        imageTintList = getColorStateList(R.color.text)
        contentDescription = getString(desc)
        setBackgroundResource(R.drawable.bg_round_button)
        scaleType = ImageView.ScaleType.FIT_CENTER
        setPadding(pad, pad, pad, pad)
        setOnClickListener { onTap() }
    }

    /** Las calles del mapa sin conexión se buscan en el disco: la lista se arma aparte. */
    private fun renderTrips() {
        findViewById<TextView>(R.id.trips_day).text =
            getString(R.string.trips_day, String.format(esAr, "%.1f", Trip.day(this).km))
        worker.execute {
            val places = Places.load(this)
            val now = TripLog.current(this)
            val all = TripLog.all(this)
            val shown = (listOfNotNull(now) + all.take(tripsShown)).map { it to TripLog.title(this, places, it) }
            main.post { if (!isFinishing) fillTrips(shown, now, all.size > tripsShown) }
        }
    }

    private fun fillTrips(trips: List<Pair<TripLog.Entry, String>>, now: TripLog.Entry?, more: Boolean) {
        val list = findViewById<LinearLayout>(R.id.trips_list)
        list.removeAllViews()
        val d = resources.displayMetrics.density
        fun text(s: String, size: Float, color: Int) = TextView(this).apply {
            text = s
            textSize = size
            setTextColor(getColor(color))
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        if (trips.isEmpty()) list.addView(text(getString(R.string.trips_empty), 11f, R.color.muted).apply { setPadding(0, (6 * d).toInt(), 0, (10 * d).toInt()) })
        val day = SimpleDateFormat("EEE d MMM", esAr)
        val hour = SimpleDateFormat("HH:mm", esAr)
        trips.forEachIndexed { i, (t, title) ->
            if (i > 0) list.addView(View(this).apply { setBackgroundColor(getColor(R.color.track)) }, LinearLayout.LayoutParams(-1, 1))
            val row = LinearLayout(this)
            row.gravity = Gravity.CENTER_VERTICAL
            row.minimumHeight = (44 * d).toInt()
            val texts = LinearLayout(this)
            texts.orientation = LinearLayout.VERTICAL
            val live = t === now
            texts.addView(text(if (live) getString(R.string.trip_now_title) else title, 12f, if (live) R.color.accent else R.color.text))
            val time = if (t.minutes >= 60) "${t.minutes / 60} h ${t.minutes % 60} min" else "${t.minutes} min"
            texts.addView(
                text(
                    getString(
                        R.string.trip_detail, day.format(Date(t.start)).replace(".", "").replaceFirstChar { it.uppercase() },
                        hour.format(Date(t.start)), hour.format(Date(t.end)), time
                    ), 10f, R.color.muted
                )
            )
            row.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(text(getString(R.string.service_km, String.format(esAr, if (t.km < 100) "%.1f" else "%,.0f", t.km)), 14f, R.color.text).apply { setPadding((10 * d).toInt(), 0, (8 * d).toInt(), 0) })
            row.addView(ImageView(this).apply {
                setImageResource(R.drawable.ic_back)
                rotation = 180f
                imageTintList = getColorStateList(R.color.muted)
            }, LinearLayout.LayoutParams((14 * d).toInt(), (14 * d).toInt()))
            row.isClickable = true
            row.setOnClickListener {
                startActivity(Intent(this, TripActivity::class.java).putExtra(TripActivity.START, t.start).putExtra(TripActivity.TITLE, title))
            }
            list.addView(row)
        }
        if (more) list.addView(text(getString(R.string.trips_more), 12f, R.color.accent).apply {
            gravity = Gravity.CENTER
            setOnClickListener {
                tripsShown += TRIPS_PAGE
                renderTrips()
            }
        }, LinearLayout.LayoutParams(-1, (44 * d).toInt()))
    }

    /** Cambió algo con el celular mientras se mira la pantalla. */
    private val phoneListener: () -> Unit = { showSection(section, keepScroll = true) }

    override fun onStart() {
        super.onStart()
        PhoneLink.listeners.add(phoneListener)
        TripLog.onChange = { main.post { if (section == "viaje" && !isFinishing) renderTrips() } }
    }

    override fun onStop() {
        PhoneLink.listeners.remove(phoneListener)
        TripLog.onChange = null
        super.onStop()
    }

    // ---------- App del celular y copia de seguridad ----------

    private fun setupPhoneAndBackup() {
        findViewById<View>(R.id.call_box_row).setOnClickListener {
            openFirst(
                Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS),
                Intent(android.provider.Settings.ACTION_SETTINGS)
            )
        }
        val on = PhoneLink.connected
        findViewById<TextView>(R.id.phone_status).apply {
            setText(if (on) R.string.phone_connected else R.string.phone_waiting)
            setTextColor(getColor(if (on) R.color.accent else R.color.text))
        }
        findViewById<TextView>(R.id.phone_detail).text = if (on) PhoneLink.phoneName.orEmpty() else getString(R.string.phone_waiting_detail)
        fun show(msg: String) {
            equipoStatus.text = msg
            equipoStatus.visibility = View.VISIBLE
        }
        findViewById<View>(R.id.backup_save).setOnClickListener {
            findOnUsb { false }
            @Suppress("DEPRECATION")
            val internal = android.os.Environment.getExternalStorageDirectory().path
            val usb = lastRoots.filter {
                it.path.startsWith("/storage/") && !it.path.startsWith(internal) &&
                    !it.path.startsWith("/storage/emulated") && !it.path.startsWith("/storage/self") && it.canWrite()
            }
            val path = try { Backup.save(this, usb) } catch (e: Exception) { null }
            show(if (path != null) getString(R.string.backup_saved, path) else getString(R.string.backup_no_usb))
        }
        findViewById<View>(R.id.backup_restore).setOnClickListener {
            val f = findOnUsb(Backup.FILE)
            if (f == null) {
                show(getString(R.string.backup_not_found))
                return@setOnClickListener
            }
            try {
                Backup.restore(this, f)
                Toast.makeText(this, R.string.backup_restored, Toast.LENGTH_LONG).show()
                recreate()
            } catch (e: Exception) {
                show(getString(R.string.backup_error, e.message ?: e.toString()))
            }
        }
    }

    // ---------- Tarjeta inferior ----------

    private fun setupBottomCard() {
        val options = mapOf(
            R.id.card_places to Prefs.CARD_PLACES,
            R.id.card_clock to Prefs.CARD_CLOCK,
            R.id.card_compass to Prefs.CARD_COMPASS,
            R.id.card_speedo to Prefs.CARD_SPEEDO
        )
        fun render() {
            val current = Prefs.bottomCard(this)
            for ((id, value) in options) findViewById<View>(id).isSelected = value == current
        }
        for ((id, value) in options) {
            findViewById<View>(id).setOnClickListener {
                Prefs.setBottomCard(this, value)
                render()
            }
        }
        render()
    }

    // ---------- Volumen ----------

    private fun setupVolumes() {
        val container = findViewById<LinearLayout>(R.id.volumes)
        addStreamRow(container, R.string.vol_music, AudioManager.STREAM_MUSIC)
        container.addView(TextView(this).apply {
            setText(R.string.volume_alerts_title)
            setTextColor(getColor(R.color.muted))
            textSize = 11f
            val d = resources.displayMetrics.density
            setPadding(0, (12 * d).toInt(), 0, (2 * d).toInt())
        })
        // A cuánto baja la música mientras habla OsmAnd (la voz va por "Notificaciones").
        addRow(container, R.string.vol_duck, audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC), Prefs.duckVolume(this)) { value, _ ->
            Prefs.setDuckVolume(this, value)
        }

        // Fotomultas: volumen propio del launcher, con una muestra al soltar.
        soundPool = SoundPool.Builder().setMaxStreams(1).build().also {
            alertSound = it.load(this, R.raw.alerta, 1)
        }
        addRow(container, R.string.vol_alerts, 100, Prefs.alertVolume(this)) { value, done ->
            Prefs.setAlertVolume(this, value)
            if (done) soundPool?.play(alertSound, value / 100f, value / 100f, 1, 0, 1f)
        }

        addStreamRow(container, R.string.vol_notifications, AudioManager.STREAM_NOTIFICATION)
        addStreamRow(container, R.string.vol_system, AudioManager.STREAM_SYSTEM)
    }

    private fun addStreamRow(container: LinearLayout, label: Int, stream: Int) {
        val max = audio.getStreamMaxVolume(stream)
        addRow(container, label, max, audio.getStreamVolume(stream)) { value, _ ->
            try {
                audio.setStreamVolume(stream, value, 0)
            } catch (e: Exception) {
            }
        }
    }

    private fun addRow(container: LinearLayout, label: Int, max: Int, value: Int, onChange: (Int, Boolean) -> Unit) {
        val d = resources.displayMetrics.density
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL

        val name = TextView(this)
        name.setText(label)
        name.setTextColor(getColor(R.color.text))
        name.textSize = 10f
        row.addView(name, LinearLayout.LayoutParams((80 * d).toInt(), LinearLayout.LayoutParams.WRAP_CONTENT))

        val bar = SeekBar(this)
        // Íconos a los costados: también bajan y suben de a un paso (10 en el volumen propio de 0 a 100).
        val step = if (max > 30) 10 else 1
        fun iconButton(icon: Int, desc: Int, delta: Int): android.widget.ImageButton {
            val b = android.widget.ImageButton(this)
            b.setImageResource(icon)
            b.contentDescription = getString(desc)
            b.setBackgroundResource(R.drawable.bg_round_button)
            b.scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
            val pad = (7 * d).toInt()
            b.setPadding(pad, pad, pad, pad)
            b.setOnClickListener {
                val v = (bar.progress + delta).coerceIn(0, max)
                bar.progress = v
                onChange(v, true)
            }
            return b
        }
        val iconSize = (28 * d).toInt()
        row.addView(iconButton(R.drawable.ic_vol_low, R.string.vol_down, -step), LinearLayout.LayoutParams(iconSize, iconSize))
        bar.max = max
        bar.progress = value
        bar.progressTintList = getColorStateList(R.color.accent)
        bar.progressBackgroundTintList = getColorStateList(R.color.track)
        bar.thumbTintList = getColorStateList(R.color.text)
        row.addView(bar, LinearLayout.LayoutParams(0, (30 * d).toInt(), 1f))
        row.addView(iconButton(R.drawable.ic_vol_high, R.string.vol_up, step), LinearLayout.LayoutParams(iconSize, iconSize))

        val number = TextView(this)
        number.text = value.toString()
        number.setTextColor(getColor(R.color.muted))
        number.textSize = 9f
        number.gravity = Gravity.END
        row.addView(number, LinearLayout.LayoutParams((24 * d).toInt(), LinearLayout.LayoutParams.WRAP_CONTENT))

        bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                number.text = progress.toString()
                if (fromUser) onChange(progress, false)
            }

            override fun onStartTrackingTouch(seekBar: SeekBar) {}
            override fun onStopTrackingTouch(seekBar: SeekBar) = onChange(seekBar.progress, true)
        })
        container.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (30 * d).toInt()))
    }

    // ---------- Mapa sin conexión ----------

    private lateinit var offlineButton: TextView
    private lateinit var ambaButton: TextView
    private lateinit var offlineStatus: TextView
    private lateinit var offlineProgress: ProgressBar
    private lateinit var radiusValue: TextView
    private lateinit var radiusEstimate: TextView
    /** Qué botón inició la descarga en curso (para mostrar "Cancelar" en ese). */
    private var activeButton: TextView? = null

    companion object {
        /** Desde acá «Hice el service» pasa a la vista (y avisa el celular). */
        private const val SERVICE_SOON = 1000
        private const val TRIPS_PAGE = 15

        private const val ZOOM_MIN = OfflineAreas.ZOOM_MIN
        private const val ZOOM_MAX = OfflineAreas.ZOOM_MAX
        private const val AMBA_ID = "amba"
        private const val AROUND_ID = "around"

        /** CABA y Zonas Norte, Oeste y Sur (igual que tools/offline_map.py, el mapa para USB). */
        private val AMBA = listOf(
            BoundingBox(-34.52, -58.33, -34.71, -58.54),
            BoundingBox(-34.36, -58.44, -34.54, -58.95),
            BoundingBox(-34.54, -58.50, -34.80, -58.95),
            BoundingBox(-34.64, -57.88, -35.00, -58.50)
        )

        // Peso promedio de una tesela, medido con el mapa del AMBA (~12 KB las dos juntas).
        private const val KB_DARK = 4
        private const val KB_DARK_LABELS = 5
        private const val KB_LIGHT = 6
    }

    private fun setupOfflineMap() {
        offlineButton = findViewById(R.id.offline_button)
        ambaButton = findViewById(R.id.amba_button)
        offlineStatus = findViewById(R.id.offline_status)
        offlineProgress = findViewById(R.id.offline_progress)
        radiusValue = findViewById(R.id.radius_value)
        radiusEstimate = findViewById(R.id.radius_estimate)

        findViewById<View>(R.id.radius_less).setOnClickListener { changeRadius(-5) }
        findViewById<View>(R.id.radius_more).setOnClickListener { changeRadius(5) }
        renderRadius()
        findViewById<TextView>(R.id.amba_estimate).text = getString(R.string.offline_estimate, estimateMb(AMBA))
        showSaved()

        offlineButton.setOnClickListener {
            if (activeButton != null) cancelDownload() else aroundBoxes()?.let { startDownload(it, offlineButton, aroundArea(it)) }
        }
        ambaButton.setOnClickListener {
            if (activeButton != null) cancelDownload() else startDownload(AMBA, ambaButton, ambaArea())
        }

        val saveVisited = findViewById<Switch>(R.id.save_visited)
        saveVisited.isChecked = Prefs.saveVisited(this)
        saveVisited.setOnCheckedChangeListener { _, on -> Prefs.setSaveVisited(this, on) }
        findViewById<View>(R.id.save_visited_row).setOnClickListener { saveVisited.toggle() }

        findViewById<View>(R.id.offline_manage).setOnClickListener { showManage() }
        findViewById<View>(R.id.offline_import).setOnClickListener { importFromUsb() }
        findViewById<View>(R.id.covers_usb).setOnClickListener { importFromUsb() }
        watchImport()
    }

    private fun ambaArea() = OfflineAreas.Area(AMBA_ID, getString(R.string.area_amba), AMBA, 0)

    private fun aroundArea(boxes: List<BoundingBox>) =
        OfflineAreas.Area(AROUND_ID, getString(R.string.area_around, Prefs.offlineRadius(this)), boxes, 0)

    private fun changeRadius(delta: Int) {
        Prefs.setOfflineRadius(this, (Prefs.offlineRadius(this) + delta).coerceIn(5, 50))
        renderRadius()
    }

    private fun renderRadius() {
        radiusValue.text = getString(R.string.offline_radius, Prefs.offlineRadius(this))
        val boxes = aroundBoxes(quiet = true)
        radiusEstimate.text = if (boxes != null) getString(R.string.offline_estimate, estimateMb(boxes)) else ""
    }

    /** Con calles-amba, los nombres los dibuja el launcher: se bajan las teselas sin nombres. */
    private fun sources(): List<CartoTiles> {
        val own = Roads.available(this)
        val dark = if (own) listOf(NavMap.DARK_TILES) else listOf(NavMap.DARK_TILES, NavMap.DARK_LABELS)
        val light = listOf(if (own) NavMap.LIGHT_BASE else NavMap.LIGHT_TILES)
        return when (Prefs.theme(this)) {
            Prefs.THEME_LIGHT -> light
            Prefs.THEME_DARK -> dark
            else -> dark + light
        }
    }

    /** Teselas de las zonas, sumando los temas que se van a bajar. */
    private fun estimateMb(boxes: List<BoundingBox>): Int {
        val tiles = boxes.sumOf { tileCount(it) }
        val kb = sources().sumOf {
            when {
                it === NavMap.DARK_TILES -> KB_DARK
                it === NavMap.DARK_LABELS -> KB_DARK_LABELS
                else -> KB_LIGHT
            }
        }
        return (tiles.toLong() * kb / 1024).toInt()
    }

    private fun tileCount(box: BoundingBox): Int {
        var total = 0
        for (z in ZOOM_MIN..ZOOM_MAX) {
            total += (OfflineAreas.tileX(box.lonEast, z) - OfflineAreas.tileX(box.lonWest, z) + 1) *
                (OfflineAreas.tileY(box.latSouth, z) - OfflineAreas.tileY(box.latNorth, z) + 1)
        }
        return total
    }

    @SuppressLint("MissingPermission")
    private fun aroundBoxes(quiet: Boolean = false): List<BoundingBox>? {
        val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val loc = try {
            lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)
                ?: lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
        } catch (e: Exception) {
            null
        }
        if (loc == null) {
            if (!quiet) offlineStatus.text = getString(R.string.offline_no_location)
            return null
        }
        val km = Prefs.offlineRadius(this)
        val dLat = km / 111.0
        val dLon = km / (111.0 * Math.cos(Math.toRadians(loc.latitude)))
        return listOf(BoundingBox(loc.latitude + dLat, loc.longitude + dLon, loc.latitude - dLat, loc.longitude - dLon))
    }

    private fun cacheSizeMb(): Int {
        val dir = Configuration.getInstance().osmdroidTileCache
        val bytes = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        return (bytes / (1024 * 1024)).toInt()
    }

    private fun showSaved() {
        val fs = StatFs(filesDir.path)
        offlineStatus.text = getString(
            R.string.offline_saved, cacheSizeMb(),
            Formatter.formatShortFileSize(this, fs.availableBytes),
            Formatter.formatShortFileSize(this, fs.totalBytes)
        )
    }

    private fun startDownload(boxes: List<BoundingBox>, button: TextView, area: OfflineAreas.Area) {
        val w = writer ?: SqlTileWriter().also { writer = it }
        val jobs = sources().flatMap { source -> boxes.map { source to it } }
        var total = 0
        var done = 0
        var finished = 0
        var errors = 0
        activeButton = button
        button.setText(R.string.offline_cancel)
        offlineProgress.visibility = View.VISIBLE
        offlineProgress.progress = 0

        for ((source, box) in jobs) {
            val manager = CacheManager(source, w, ZOOM_MIN, ZOOM_MAX)
            downloads.add(manager)
            total += manager.possibleTilesInArea(box, ZOOM_MIN, ZOOM_MAX)
            manager.downloadAreaAsyncNoUI(this, box, ZOOM_MIN, ZOOM_MAX, object : CacheManager.CacheManagerCallback {
                private var mine = 0

                override fun onTaskComplete() = finishOne()

                override fun onTaskFailed(errors1: Int) {
                    errors += errors1
                    finishOne()
                }

                override fun updateProgress(progress: Int, currentZoomLevel: Int, zoomMin: Int, zoomMax: Int) {
                    done += progress - mine
                    mine = progress
                    offlineProgress.max = total
                    offlineProgress.progress = done
                    offlineStatus.text = getString(R.string.offline_progress, done, total)
                }

                override fun downloadStarted() {}
                override fun setPossibleTilesInArea(total1: Int) {}

                private fun finishOne() {
                    finished++
                    if (finished < jobs.size) return
                    endDownload()
                    OfflineAreas.save(
                        this@SettingsActivity,
                        OfflineAreas.Area(area.id, area.name, area.boxes, System.currentTimeMillis())
                    )
                    offlineStatus.text = if (errors > 0) getString(R.string.offline_failed, errors)
                    else getString(R.string.offline_done)
                }
            })
        }
    }

    private fun endDownload() {
        downloads.clear()
        offlineProgress.visibility = View.GONE
        offlineButton.setText(R.string.offline_download)
        ambaButton.setText(R.string.offline_download)
        activeButton = null
    }

    private fun cancelDownload() {
        downloads.forEach { it.cancelAllJobs() }
        endDownload()
        showSaved()
    }

    // ---------- Importar desde USB ----------

    private val importName = "mapa-amba.sqlite"
    private val reqStorage = 41
    private val reqPick = 42
    private var importing = false

    private fun importFromUsb() {
        if (importing || MapImport.running || activeButton != null) return
        if (importFound()) return
        if (checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(android.Manifest.permission.READ_EXTERNAL_STORAGE), reqStorage)
            return
        }
        pickFile()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != reqStorage) return
        if (!importFound()) pickFile()
    }

    private val callesName = "calles-amba.sqlite"

    /** Carga lo que haya en el pendrive: calles y radares (rápido) y el mapa (en tandas). */
    private fun importFound(): Boolean {
        val calles = findOnUsb(callesName)
        val mapa = findOnUsb(importName)
        val destinos = findDestinos()
        val portadas = findOnUsb { it.name.lowercase().let { n -> n.startsWith("portadas") && n.endsWith(".txt") } }
        // Pueden ser varios: portadas.zip, portadas2.zip, letras.zip…
        val zips = findAllOnUsb { it.name.lowercase().let { n -> (n.startsWith("portadas") || n.startsWith("letras")) && n.endsWith(".zip") } }
        // De paso deja en el pendrive los temas que sonaron sin portada (pendientes.txt).
        val exported = exportPending()
        if (exported != null) {
            val msg = getString(R.string.pending_exported, Missing.count(this))
            equipoMessage(msg)
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
        }
        if (calles == null && mapa == null && destinos == null && portadas == null && zips.isEmpty()) return exported != null
        if (zips.isNotEmpty()) importZips(zips)
        if (destinos != null) importDestinos(destinos)
        if (portadas != null) preloadCovers(readLines(portadas))
        if (calles != null) importCalles(calles, temporary = false)
        if (mapa != null) importFile(mapa, temporary = false)
        return true
    }

    /**
     * destinos.txt: un destino por renglón, "Nombre; dirección". Los 3 primeros quedan a la vista.
     * Las direcciones se ubican con los mapas de OsmAnd (sin internet) y quedan también como favoritos.
     */
    private fun importDestinos(file: File) {
        val bytes = try {
            file.readBytes()
        } catch (e: Exception) {
            ByteArray(0)
        }
        // UTF-8 (con o sin BOM) o, si lo guardó el Bloc de notas viejo, Windows-1252.
        var text = String(bytes, Charsets.UTF_8)
        if (text.contains('\uFFFD')) text = String(bytes, charset("windows-1252"))
        val lines = text.removePrefix("\uFEFF").lines()
            .map { it.trim().removePrefix("\uFEFF") }
            .filter { it.contains(";") && !it.startsWith("#") }
            .filter { it.substringBefore(";").isNotBlank() && it.substringAfter(";").isNotBlank() }
        if (lines.isEmpty()) {
            showDestinos(getString(R.string.destinos_empty))
            return
        }
        if (NavLaunch.osmand(this) == null) {
            showDestinos(getString(R.string.destinos_need_osmand))
            return
        }
        showDestinos(getString(R.string.destinos_searching, lines.size))
        Diag.log("destinos", "leído ${file.name}: ${lines.size} renglones")
        val old = Places.load(this)
        val found = arrayOfNulls<Place>(lines.size)
        var refused = false
        var pending = lines.size
        fun finish() {
            val list = found.filterNotNull()
            if (list.isEmpty()) {
                showDestinos(getString(if (refused) R.string.destinos_refused else R.string.destinos_none))
                return
            }
            Places.save(this, list)
            OsmAnd.syncFavorites(this, old, list)
            renderPlacesList()
            val missing = lines.indices.filter { found[it] == null }.map { lines[it].substringBefore(";").trim() }
            showDestinos(
                if (missing.isEmpty()) getString(R.string.destinos_done, list.size)
                else getString(R.string.destinos_partial, list.size, missing.joinToString(", "))
            )
        }
        lines.forEachIndexed { i, line ->
            val name = line.substringBefore(";").trim()
            val address = line.substringAfter(";").trim()
            searchAddress(address) { place, wasRefused ->
                if (wasRefused) refused = true
                if (place != null) found[i] = Place(name, place.first, place.second, old.firstOrNull { it.name == name }?.routes.orEmpty())
                pending--
                offlineStatus.text = getString(R.string.destinos_progress, lines.size - pending, lines.size)
                if (pending == 0) finish()
            }
        }
    }

    /** Busca la dirección completa; si no aparece, solo calle y altura; después sin "Avenida". */
    private fun searchAddress(address: String, done: (Pair<Double, Double>?, Boolean) -> Unit) {
        val tries = LinkedHashSet<String>()
        tries.add(address)
        val short = address.substringBefore(",").trim()
        tries.add(short)
        tries.add(short.replace(Regex("^(Avenida|Av\\.?) ", RegexOption.IGNORE_CASE), ""))
        val list = tries.filter { it.isNotBlank() }
        fun attempt(index: Int, refused: Boolean) {
            if (index >= list.size) return done(null, refused)
            OsmAnd.searchOrFail(this, list[index], -34.6037, -58.3816) { results ->
                val r = results?.firstOrNull()
                if (r != null) done(r.latitude to r.longitude, false)
                else attempt(index + 1, refused || results == null)
            }
        }
        attempt(0, false)
    }

    /** Renglones útiles de un .txt (UTF-8 o Windows-1252, sin comentarios). */
    private fun readLines(file: File): List<String> {
        val bytes = try {
            file.readBytes()
        } catch (e: Exception) {
            return emptyList()
        }
        var text = String(bytes, Charsets.UTF_8)
        if (text.contains('\uFFFD')) text = String(bytes, charset("windows-1252"))
        return text.removePrefix("\uFEFF").lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
    }

    /** Portadas de discos de una vez (de portadas.txt o escritas a mano). Hace falta conexión una vez. */
    private fun preloadCovers(lines: List<String>) {
        if (lines.isEmpty()) return
        equipoMessage(getString(R.string.covers_preloading, 0, lines.size, 0))
        Covers.preload(this, lines,
            progress = { doneCount, total, saved -> equipoMessage(getString(R.string.covers_preloading, doneCount, total, saved)) },
            done = { saved, offline ->
                equipoMessage(getString(if (offline) R.string.covers_offline else R.string.covers_done, saved))
            })
    }

    /** portadas*.zip y letras*.zip: se copian sin conexión. */
    private fun importZips(zips: List<File>) {
        equipoMessage(getString(R.string.covers_zip_importing))
        worker.execute {
            var covers = 0
            var lyrics = 0
            val errors = ArrayList<String>()
            for (z in zips) {
                try {
                    if (z.name.lowercase().startsWith("letras")) lyrics += Lyrics.importZip(this, z)
                    else covers += Covers.importZip(this, z)
                } catch (e: Exception) {
                    errors.add("${z.name}: ${e.message ?: e.javaClass.simpleName}")
                }
            }
            val msg = getString(R.string.zips_done, covers, lyrics) +
                (if (errors.isEmpty()) "" else "\n" + getString(R.string.covers_zip_failed, errors.joinToString("; ")))
            main.post {
                equipoMessage(msg)
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun askCovers() {
        val d = resources.displayMetrics.density
        val input = android.widget.EditText(this)
        input.hint = getString(R.string.covers_hint)
        input.minLines = 4
        input.gravity = Gravity.TOP
        input.setTextColor(getColor(R.color.text))
        input.setHintTextColor(getColor(R.color.muted))
        val box = android.widget.FrameLayout(this)
        box.setPadding((20 * d).toInt(), (8 * d).toInt(), (20 * d).toInt(), 0)
        box.addView(input)
        AlertDialog.Builder(this, Theme.dialogTheme(this))
            .setTitle(R.string.covers_preload)
            .setMessage(R.string.covers_explain)
            .setView(box)
            .setPositiveButton(R.string.covers_go) { _, _ ->
                preloadCovers(input.text.toString().split('\n', ',').map { it.trim() }.filter { it.isNotEmpty() })
            }
            .setNegativeButton(R.string.offline_cancel, null)
            .show()
    }

    private fun showDestinos(text: String) {
        offlineStatus.text = text
        Toast.makeText(applicationContext, text, Toast.LENGTH_LONG).show()
    }

    /** calles-amba: se copia tal cual (unos 20 MB) y el inicio pasa a usarlo. */
    private fun importCalles(file: File, temporary: Boolean) {
        val app = applicationContext
        Thread {
            var error: String? = null
            try {
                val tmp = File(app.filesDir, Roads.FILE + ".tmp")
                file.inputStream().use { input -> tmp.outputStream().use { input.copyTo(it, 1 shl 16) } }
                Roads.reset()
                val target = Roads.file(app)
                target.delete()
                if (!tmp.renameTo(target)) error = "no se pudo guardar"
            } catch (e: Exception) {
                error = e.message ?: e.javaClass.simpleName
            }
            if (temporary) file.delete()
            Roads.reset()
            main.post {
                val text = if (error == null) app.getString(R.string.import_calles_done)
                else app.getString(R.string.import_failed) + " (calles): " + error
                Toast.makeText(app, text, Toast.LENGTH_LONG).show()
            }
        }.start()
    }

    private fun isSqlite(file: File): Boolean = try {
        val head = ByteArray(15)
        file.inputStream().use { it.read(head) } == 15 && String(head, Charsets.US_ASCII) == "SQLite format 3"
    } catch (e: Exception) {
        false
    }

    /** Archivo elegido con el selector: se mira qué es por su contenido. */
    private fun isCallesFile(file: File): Boolean = try {
        android.database.sqlite.SQLiteDatabase.openDatabase(file.path, null, android.database.sqlite.SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='ways'", null).use { it.moveToFirst() }
        }
    } catch (e: Exception) {
        false
    }

    /** Busca el archivo en la raíz (o una carpeta adentro) de cada memoria conectada. */
    private fun findOnUsb(name: String): File? = findOnUsb { it.name == name }

    /** destinos.txt sin importar mayúsculas ni el ".txt" repetido que deja Windows al ocultar extensiones. */
    private fun findDestinos(): File? = findOnUsb {
        val n = it.name.lowercase()
        n.startsWith("destinos") && n.endsWith(".txt")
    }

    /** Lugares que se pudieron leer en la última búsqueda (para explicar si no aparece nada). */
    private var lastRoots: List<File> = emptyList()

    private fun notFoundText(): String {
        val seen = lastRoots.filter { (it.listFiles()?.size ?: 0) > 0 }.map { it.path }
        return getString(R.string.import_not_found) + "\n" +
            if (seen.isEmpty()) getString(R.string.import_no_storage) else getString(R.string.import_seen, seen.joinToString(" · "))
    }

    /** Deja en el pendrive la lista de temas sin portada (pendientes.txt), para armar un zip con Claude. */
    private fun exportPending(): String? {
        val text = Missing.exportText(this)
        if (text.isBlank()) return null
        @Suppress("DEPRECATION")
        val internal = android.os.Environment.getExternalStorageDirectory().path
        val usb = lastRoots.filter {
            it.path.startsWith("/storage/") && !it.path.startsWith(internal) &&
                !it.path.startsWith("/storage/emulated") && !it.path.startsWith("/storage/self") && it.canWrite()
        }
        for (r in usb) {
            try {
                File(r, "pendientes.txt").writeText(text)
                return File(r, "pendientes.txt").path
            } catch (e: Exception) {
            }
        }
        return null
    }

    private fun findAllOnUsb(match: (File) -> Boolean): List<File> {
        findOnUsb { false } // arma la lista de lugares
        val out = LinkedHashMap<String, File>()
        for (root in lastRoots) {
            val top = root.listFiles() ?: continue
            top.filter { it.isFile && match(it) && it.canRead() }.forEach { out.putIfAbsent(it.name.lowercase() + it.length(), it) }
            for (sub in top) {
                if (!sub.isDirectory) continue
                sub.listFiles()?.filter { it.isFile && match(it) && it.canRead() }?.forEach { out.putIfAbsent(it.name.lowercase() + it.length(), it) }
            }
        }
        return out.values.toList()
    }

    private fun findOnUsb(match: (File) -> Boolean): File? {
        val roots = LinkedHashSet<File>()
        try {
            val sm = getSystemService(Context.STORAGE_SERVICE) as android.os.storage.StorageManager
            for (v in sm.storageVolumes) {
                try {
                    (v.javaClass.getMethod("getPath").invoke(v) as? String)?.let { roots.add(File(it)) }
                } catch (e: Exception) {
                }
            }
        } catch (e: Exception) {
        }
        for (base in listOf("/storage", "/mnt", "/mnt/media_rw", "/mnt/usb_storage", "/mnt/udisk")) {
            File(base).listFiles()?.forEach { roots.add(it) }
        }
        // También la memoria del estéreo (por ejemplo, si se bajó con el navegador a Descargas).
        @Suppress("DEPRECATION")
        val internal = android.os.Environment.getExternalStorageDirectory()
        roots.add(internal)
        roots.add(File(internal, "Download"))
        lastRoots = roots.filter { it.canRead() }
        for (root in roots) {
            val top = root.listFiles() ?: continue
            top.firstOrNull { it.isFile && match(it) && it.canRead() }?.let { return it }
            for (sub in top) {
                if (!sub.isDirectory) continue
                sub.listFiles()?.firstOrNull { it.isFile && match(it) && it.canRead() }?.let { return it }
            }
        }
        return null
    }

    private fun pickFile() {
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(
                Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"),
                reqPick
            )
        } catch (e: Exception) {
            offlineStatus.text = notFoundText()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == reqDockApp) {
            onDockAppPicked(resultCode, data)
            return
        }
        if (requestCode != reqPick) return
        val uri = data?.data
        if (resultCode != RESULT_OK || uri == null) {
            offlineStatus.text = notFoundText()
            return
        }
        // Elegido con el selector: hay que copiarlo primero (no hay ruta directa).
        importing = true
        val temp = File(filesDir, "import.sqlite")
        worker.execute {
            val ok = try {
                contentResolver.openInputStream(uri)!!.use { input ->
                    temp.outputStream().use { out ->
                        val buf = ByteArray(1 shl 16)
                        var total = 0L
                        var shown = -1
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            total += n
                            val mb = (total / (1024 * 1024)).toInt()
                            if (mb / 10 != shown) {
                                shown = mb / 10
                                main.post { offlineStatus.text = getString(R.string.import_copying, mb) }
                            }
                        }
                    }
                }
                true
            } catch (e: Exception) {
                false
            }
            main.post {
                importing = false
                if (ok && !isSqlite(temp)) {
                    importDestinos(temp)
                    temp.delete()
                } else if (ok && isCallesFile(temp)) importCalles(temp, temporary = true)
                else if (ok) importFile(temp, temporary = true) else {
                    temp.delete()
                    offlineStatus.setText(R.string.import_failed)
                }
            }
        }
    }

    private fun importFile(file: File, temporary: Boolean) {
        MapImport.start(this, file, temporary, ambaArea())
        watchImport()
    }

    /** Muestra el avance real de la importación (sigue aunque se salga de Ajustes). */
    private fun watchImport() {
        if (!MapImport.running) {
            MapImport.listener = null
            return
        }
        importing = true
        offlineProgress.visibility = View.VISIBLE
        offlineProgress.max = 100
        fun render(p: Int) {
            when (p) {
                -1, -2 -> {
                    importing = false
                    offlineProgress.visibility = View.GONE
                    if (p == -1) showSaved()
                    else offlineStatus.text = getString(R.string.import_failed) + (MapImport.lastError?.let { ": $it" } ?: "")
                }
                else -> {
                    offlineProgress.progress = p
                    offlineStatus.text = getString(if (MapImport.copying) R.string.import_copy_progress else R.string.import_progress, p)
                }
            }
        }
        render(MapImport.percent)
        MapImport.listener = { render(it) }
    }

    // ---------- Administrar mapas guardados ----------

    private var manageDialog: AlertDialog? = null

    private fun showManage() {
        val d = resources.displayMetrics.density
        val list = LinearLayout(this)
        list.orientation = LinearLayout.VERTICAL
        list.setPadding((18 * d).toInt(), (6 * d).toInt(), (18 * d).toInt(), 0)
        val loading = TextView(this)
        loading.setText(R.string.manage_loading)
        loading.setTextColor(getColor(R.color.muted))
        list.addView(loading)

        manageDialog = AlertDialog.Builder(this, Theme.dialogTheme(this))
            .setTitle(R.string.manage_title)
            .setView(android.widget.ScrollView(this).apply { addView(list) })
            .setPositiveButton(R.string.manage_close, null)
            .show()

        val areas = OfflineAreas.list(this)
        worker.execute {
            val usage = try {
                store.usage(areas)
            } catch (e: Exception) {
                emptyMap()
            }
            main.post { fillManage(list, areas, usage) }
        }
    }

    private fun mb(bytes: Long?) = ((bytes ?: 0L) / (1024 * 1024)).toInt()

    private fun date(ms: Long) = SimpleDateFormat("d/M", Locale.getDefault()).format(Date(ms))

    private fun fillManage(list: LinearLayout, areas: List<OfflineAreas.Area>, usage: Map<String, Long>) {
        list.removeAllViews()
        for (area in areas) {
            val others = areas.filter { it.id != area.id }
            manageRow(
                list, area.name, getString(R.string.manage_area_detail, date(area.date), mb(usage[area.id])),
                onUpdate = { updateArea(area, others) },
                onDelete = {
                    confirmDelete(area.name) {
                        OfflineAreas.remove(this, area.id)
                        deleteTiles(mb(usage[area.id])) { key -> area.contains(key) && others.none { it.contains(key) } }
                    }
                }
            )
        }
        val visited = usage[""] ?: 0L
        if (visited > 0) {
            val name = getString(R.string.manage_visited)
            manageRow(list, name, getString(R.string.manage_visited_detail, mb(visited)), onUpdate = null, onDelete = {
                confirmDelete(name) { deleteTiles(mb(visited)) { key -> areas.none { it.contains(key) } } }
            })
        }
        val camerasAt = try {
            JSONObject(File(filesDir, "cameras.json").readText()).getLong("at")
        } catch (e: Exception) {
            0L
        }
        manageRow(
            list, getString(R.string.manage_radars),
            if (camerasAt > 0) getString(R.string.manage_radars_detail, date(camerasAt)) else getString(R.string.manage_radars_never),
            onUpdate = { updateRoadData() }, onDelete = null
        )
    }

    private fun manageRow(list: LinearLayout, title: String, detail: String, onUpdate: (() -> Unit)?, onDelete: (() -> Unit)?) {
        val d = resources.displayMetrics.density
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.setPadding(0, (6 * d).toInt(), 0, (6 * d).toInt())

        val texts = LinearLayout(this)
        texts.orientation = LinearLayout.VERTICAL
        val name = TextView(this)
        name.text = title
        name.setTextColor(getColor(R.color.text))
        name.textSize = 11f
        val sub = TextView(this)
        sub.text = detail
        sub.setTextColor(getColor(R.color.muted))
        sub.textSize = 9f
        texts.addView(name)
        texts.addView(sub)
        row.addView(texts, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        fun button(label: Int, action: () -> Unit) {
            val b = TextView(this)
            b.setText(label)
            b.setTextColor(getColor(R.color.text))
            b.textSize = 10f
            b.gravity = Gravity.CENTER
            b.setBackgroundResource(R.drawable.bg_option)
            b.setPadding((12 * d).toInt(), 0, (12 * d).toInt(), 0)
            b.setOnClickListener { action() }
            val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, (32 * d).toInt())
            lp.marginStart = (6 * d).toInt()
            row.addView(b, lp)
        }
        onUpdate?.let { button(R.string.manage_update, it) }
        onDelete?.let { button(R.string.manage_delete, it) }
        list.addView(row)
    }

    private fun onWifi(): Boolean {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        return cm.getNetworkCapabilities(cm.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
    }

    private fun confirmDelete(name: String, action: () -> Unit) {
        AlertDialog.Builder(this, Theme.dialogTheme(this))
            .setMessage(getString(R.string.manage_confirm_delete, name))
            .setPositiveButton(R.string.manage_delete) { _, _ -> action() }
            .setNegativeButton(R.string.offline_cancel, null)
            .show()
    }

    private fun deleteTiles(freedMb: Int, match: (Long) -> Boolean) {
        manageDialog?.dismiss()
        offlineStatus.setText(R.string.manage_deleting)
        worker.execute {
            try {
                store.deleteWhere(match)
            } catch (e: Exception) {
            }
            main.post {
                showSaved()
                Toast.makeText(this, getString(R.string.manage_deleted, freedMb), Toast.LENGTH_SHORT).show()
            }
        }
    }

    /** Vuelve a bajar la zona: borra lo viejo (sin tocar lo que comparte con otra zona) y descarga. */
    private fun updateArea(area: OfflineAreas.Area, others: List<OfflineAreas.Area>) {
        if (!onWifi()) {
            Toast.makeText(this, R.string.manage_need_wifi, Toast.LENGTH_SHORT).show()
            return
        }
        if (activeButton != null) return
        manageDialog?.dismiss()
        offlineStatus.setText(R.string.manage_deleting)
        worker.execute {
            try {
                store.deleteWhere { key -> area.contains(key) && others.none { it.contains(key) } }
            } catch (e: Exception) {
            }
            main.post {
                startDownload(area.boxes, if (area.id == AMBA_ID) ambaButton else offlineButton, area)
            }
        }
    }

    /** Radares y máximas/nombres de calles: se descartan y el mapa los vuelve a pedir con señal. */
    private fun updateRoadData() {
        File(filesDir, "cameras.json").delete()
        getSharedPreferences("maxspeed", Context.MODE_PRIVATE).edit().clear().apply()
        manageDialog?.dismiss()
        Toast.makeText(this, R.string.manage_radars_updated, Toast.LENGTH_LONG).show()
    }

    override fun onDestroy() {
        downloads.forEach { it.cancelAllJobs() }
        writer?.onDetach()
        soundPool?.release()
        manageDialog?.dismiss()
        MapImport.listener = null
        PhoneLink.placesListeners.remove(placesListener)
        worker.shutdown()
        super.onDestroy()
    }
}

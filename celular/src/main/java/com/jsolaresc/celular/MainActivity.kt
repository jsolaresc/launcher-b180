package com.jsolaresc.celular

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.bluetooth.BluetoothAdapter
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.format.DateUtils
import android.view.View
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import org.json.JSONObject

class MainActivity : Activity() {
    private lateinit var store: Store
    private val refresh: () -> Unit = { render() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        CrashLog.install(this)
        store = Store(this)
        CrashLog.read(this)?.let { err ->
            AlertDialog.Builder(this, R.style.Dialogo)
                .setTitle("La app se cerró por un error")
                .setMessage(err.take(1500))
                .setPositiveButton("Copiar") { _, _ ->
                    getSystemService(android.content.ClipboardManager::class.java)
                        .setPrimaryClip(android.content.ClipData.newPlainText("error", err))
                    CrashLog.clear(this)
                }
                .setNegativeButton("Cerrar") { _, _ -> CrashLog.clear(this) }
                .show()
        }
        askPermissions()
        findViewById<View>(R.id.status_row).setOnClickListener { pickStereo() }
        findViewById<Switch>(R.id.open_maps).apply {
            isChecked = store.openMapsOnShare
            setOnCheckedChangeListener { _, v -> store.openMapsOnShare = v }
        }
        findViewById<View>(R.id.clear_dest).setOnClickListener {
            store.clearDest()
            RouteSender.pending = false
            Link.send(JSONObject().put("t", "route_clear"))
            render()
        }
        findViewById<View>(R.id.park_map).setOnClickListener {
            if (store.parkAt != 0L) startActivity(Parking.mapsIntent(store.parkLat, store.parkLon))
        }
        findViewById<View>(R.id.park_walk).setOnClickListener {
            if (store.parkAt != 0L) try { startActivity(Parking.walkIntent(store.parkLat, store.parkLon)) } catch (e: Exception) {}
        }
        findViewById<View>(R.id.space_open).setOnClickListener { startActivity(Intent(this, SpaceActivity::class.java)) }
        findViewById<View>(R.id.service_done).setOnClickListener {
            AlertDialog.Builder(this, R.style.Dialogo)
                .setTitle("¿Hiciste el service?")
                .setMessage("El contador vuelve a cero en el estéreo.")
                .setPositiveButton("Sí") { _, _ -> Link.send(JSONObject().put("t", "service_done")) }
                .setNegativeButton("Cancelar", null)
                .show()
        }
        setupParkExtras()
    }

    override fun onResume() {
        super.onResume()
        Link.listeners.add(refresh)
        if (listenerEnabled()) {
            Link.start(this)
            if (!MapsListener.active) try {
                android.service.notification.NotificationListenerService.requestRebind(ComponentName(this, MapsListener::class.java))
            } catch (e: Exception) {
            }
        }
        Fetcher.maybeRun(this, force = true)
        Trips.closeStale(this)
        if (Link.connected) Link.send(JSONObject().put("t", "car_get"))
        // El mapa chico de la versión anterior salió sin clave ("API KEY REQUIRED"): se rehace una vez.
        getSharedPreferences("celular", MODE_PRIVATE).let { sp ->
            if (!sp.getBoolean("mapa_con_clave", false)) {
                Parking.mapFile(this).delete()
                sp.edit().putBoolean("mapa_con_clave", true).apply()
            }
        }
        // Mapa de la ubicación guardada antes de que existiera el mapa chico.
        if (store.parkAt != 0L && !Parking.mapFile(this).exists()) Parking.parked(this)
        render()
    }

    override fun onPause() {
        Link.listeners.remove(refresh)
        super.onPause()
    }

    private fun askPermissions() {
        val want = ArrayList<String>()
        if (Build.VERSION.SDK_INT >= 31) want.add(Manifest.permission.BLUETOOTH_CONNECT)
        if (Build.VERSION.SDK_INT >= 33) want.add(Manifest.permission.POST_NOTIFICATIONS)
        want.add(Manifest.permission.ACCESS_FINE_LOCATION)
        val missing = want.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) requestPermissions(missing.toTypedArray(), 1)
    }

    private fun listenerEnabled() = Checks.listenerEnabled(this)

    private fun granted(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    private fun render() {
        // Estado: una línea arriba; el detalle chico debajo.
        val on = Link.connected
        findViewById<View>(R.id.link_dot).setBackgroundResource(if (on) R.drawable.dot_on else R.drawable.dot_off)
        findViewById<TextView>(R.id.link_status).text = when {
            store.stereoAddress == null -> "Tocá para elegir el estéreo"
            !listenerEnabled() -> "Falta un permiso: mirá Permisos"
            else -> (if (on) "Conectado" else Link.status) + " · " + (store.stereoName ?: "")
        }
        val detail = listOfNotNull(
            if (GpsShare.running) "Pasándole el GPS al auto" else GpsShare.lastError?.let { "GPS al auto: no se pudo ($it)" },
            if (Link.navSent > 0) "${Link.navSent} indicaciones de Maps enviadas" else null,
        )
        findViewById<TextView>(R.id.link_detail).apply {
            text = detail.joinToString("\n")
            visibility = if (detail.isEmpty()) View.GONE else View.VISIBLE
        }

        // Ubicación del auto. Conectado = el auto está en uso: se muestra eso, no la vieja.
        if (Link.connected) {
            findViewById<View>(R.id.park_map).visibility = View.GONE
            findViewById<TextView>(R.id.park_where).text = "En uso"
            findViewById<TextView>(R.id.park_when).text = "La ubicación se guarda al apagar el auto."
            findViewById<View>(R.id.park_walk).visibility = View.GONE
        } else renderParking()

        // Recorrido: solo si hay uno.
        findViewById<View>(R.id.dest_card).visibility = if (store.destName != null) View.VISIBLE else View.GONE
        findViewById<TextView>(R.id.dest_name).text = store.destName.orEmpty()

        renderService()
        renderSpace()
        renderParkExtras()
        renderMore()
        renderMedia()
    }

    private fun km(v: Double) = String.format(java.util.Locale("es", "AR"), "%,.0f km", v)
    private fun ago(t: Long) = DateUtils.getRelativeTimeSpanString(t, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString().lowercase()

    private fun renderService() {
        val j = store.carStats?.let { try { JSONObject(it) } catch (e: Exception) { null } }
        findViewById<View>(R.id.service_card).visibility = if (j == null) View.GONE else View.VISIBLE
        if (j == null) return
        val every = j.optDouble("every", 10000.0)
        val since = j.optDouble("since", 0.0)
        val left = every - since
        findViewById<TextView>(R.id.service_left).text = if (left > 0) "Faltan ${km(left)}" else "Toca service (pasado por ${km(-left)})"
        findViewById<android.widget.ProgressBar>(R.id.service_bar).progress = (since / every * 1000).toInt().coerceIn(0, 1000)
        val day = j.optDouble("day", 0.0)
        val parts = listOfNotNull(
            "Total ${km(j.optDouble("total", 0.0))}",
            if (day >= 0.5) "hoy ${km(day)}" else null,
            if (Link.connected) "en vivo" else "dato de ${ago(store.carStatsAt)}"
        )
        findViewById<TextView>(R.id.service_detail).text = parts.joinToString(" · ")
        findViewById<View>(R.id.service_done).visibility = if (Link.connected) View.VISIBLE else View.GONE
    }

    private fun renderSpace() {
        val j = store.space?.let { try { JSONObject(it) } catch (e: Exception) { null } }
        val bar = findViewById<android.widget.ProgressBar>(R.id.space_bar)
        val line = findViewById<TextView>(R.id.space_line)
        if (j == null) {
            bar.visibility = View.GONE
            line.text = if (Link.connected) "Tocá Administrar" else "Se lee al conectar con el auto"
            return
        }
        val total = j.optLong("total", 1L).coerceAtLeast(1L)
        val free = j.optLong("free", 0L)
        bar.visibility = View.VISIBLE
        bar.progress = ((total - free) * 1000 / total).toInt()
        line.text = "${SpaceActivity.fmt(free)} libres de ${SpaceActivity.fmt(total)}"
    }

    private fun renderParking() {
        val parked = store.parkAt != 0L
        val map = findViewById<android.widget.ImageView>(R.id.park_map)
        val file = Parking.mapFile(this)
        if (parked && file.exists()) {
            map.setImageBitmap(BitmapFactory.decodeFile(file.path))
            map.visibility = View.VISIBLE
        } else map.visibility = View.GONE
        findViewById<TextView>(R.id.park_where).text = when {
            !parked -> "Todavía no hay una ubicación"
            else -> store.parkAddress ?: String.format(java.util.Locale.US, "%.5f, %.5f", store.parkLat, store.parkLon)
        }
        findViewById<TextView>(R.id.park_when).text = if (!parked) "Se guarda al apagar el auto."
        else "Estacionado " + DateUtils.getRelativeTimeSpanString(store.parkAt, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString().lowercase()
        findViewById<View>(R.id.park_walk).visibility = if (parked) View.VISIBLE else View.GONE
    }

    private fun renderMedia() {
        val q = Fetcher.queued(this)
        val r = Fetcher.ready(this)
        findViewById<TextView>(R.id.media_status).text = when {
            q == 0 && r == 0 -> "Portadas: no falta nada"
            Fetcher.isRunning -> "Portadas: bajando… $q por bajar · $r listas"
            q > 0 && !Fetcher.onWifi(this) -> "Portadas: $q esperan Wi-Fi · $r listas para el auto"
            else -> "Portadas: $q por bajar · $r listas para el auto"
        }
    }

    // ---------- Al estacionar: foto, nota y hasta qué hora está pago ----------

    private fun renderParkExtras() {
        // En marcha no se muestra lo anotado en el estacionamiento anterior.
        val old = ParkExtras.old(this)
        val note = if (old) null else ParkExtras.note(this)
        findViewById<TextView>(R.id.park_note).apply {
            text = note
            visibility = if (note == null) View.GONE else View.VISIBLE
        }
        val until = ParkExtras.until(this)
        findViewById<TextView>(R.id.park_until).apply {
            text = if (until > System.currentTimeMillis()) "Vence a las ${ParkExtras.clock(until)}" else "Venció a las ${ParkExtras.clock(until)}"
            visibility = if (old || until == 0L) View.GONE else View.VISIBLE
        }
        findViewById<android.widget.ImageView>(R.id.park_photo).apply {
            val f = ParkExtras.photo(this@MainActivity)
            visibility = if (!old && ParkExtras.hasPhoto(this@MainActivity)) View.VISIBLE else View.GONE
            if (visibility == View.VISIBLE && tag != f.lastModified()) {
                tag = f.lastModified()
                val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(f.path, o)
                setImageBitmap(BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = (maxOf(o.outWidth, o.outHeight) / 1000).coerceAtLeast(1) }))
            }
        }
    }

    private fun setupParkExtras() {
        findViewById<View>(R.id.park_add_note).setOnClickListener {
            Ui.askText(this, "Dónde quedó", if (ParkExtras.old(this)) "" else ParkExtras.note(this).orEmpty(), "Piso -2, cochera 14") { ParkExtras.setNote(this, it); render() }
        }
        findViewById<View>(R.id.park_add_photo).setOnClickListener { takePhoto() }
        findViewById<View>(R.id.park_photo).setOnClickListener {
            val i = Intent(Intent.ACTION_VIEW).setDataAndType(ParkExtras.photoUri(this), "image/jpeg").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            try { startActivity(i) } catch (e: Exception) {}
        }
        findViewById<View>(R.id.park_add_alarm).setOnClickListener { pickUntil() }
    }

    private fun takePhoto() {
        ParkExtras.mark(this)
        val uri = ParkExtras.photoUri(this)
        val i = Intent(android.provider.MediaStore.ACTION_IMAGE_CAPTURE).putExtra(android.provider.MediaStore.EXTRA_OUTPUT, uri)
            .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        i.clipData = android.content.ClipData.newRawUri("foto", uri)
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(i, 40)
        } catch (e: Exception) {
            android.widget.Toast.makeText(this, "No pude abrir la cámara", android.widget.Toast.LENGTH_LONG).show()
        }
    }

    private fun pickUntil() {
        val opts = listOf("30 minutos" to 30, "1 hora" to 60, "2 horas" to 120, "Elegir la hora" to -1) +
            (if (ParkExtras.until(this) != 0L) listOf("Quitar" to 0) else emptyList())
        Ui.dialog(this).setTitle("Está pago hasta dentro de…").setItems(opts.map { it.first }.toTypedArray()) { _, w ->
            when (val min = opts[w].second) {
                0 -> until(0L)
                -1 -> {
                    val c = java.util.Calendar.getInstance()
                    android.app.TimePickerDialog(this, R.style.Dialogo, { _, h, m ->
                        val t = java.util.Calendar.getInstance().apply {
                            set(java.util.Calendar.HOUR_OF_DAY, h); set(java.util.Calendar.MINUTE, m); set(java.util.Calendar.SECOND, 0)
                        }
                        if (t.timeInMillis <= System.currentTimeMillis()) t.add(java.util.Calendar.DAY_OF_MONTH, 1)
                        until(t.timeInMillis)
                    }, c.get(java.util.Calendar.HOUR_OF_DAY), c.get(java.util.Calendar.MINUTE), true).show()
                }
                else -> until(System.currentTimeMillis() + min * 60_000L)
            }
        }.show()
    }

    private fun until(at: Long) {
        ParkExtras.setUntil(this, at)
        render()
    }

    // ---------- Más: las otras pantallas ----------

    private fun renderMore() {
        val rows = findViewById<LinearLayout>(R.id.more_rows)
        rows.removeAllViews()
        fun row(title: String, detail: String, end: String = "›", color: Int = R.color.muted, action: () -> Unit) {
            if (rows.childCount > 0) rows.addView(View(this).apply { setBackgroundColor(getColor(R.color.line)) }, LinearLayout.LayoutParams(-1, 1))
            rows.addView(Ui.row(this, title, detail, end, color, action))
        }
        fun open(c: Class<*>) = startActivity(Intent(this, c))

        val last = Trips.all(this).firstOrNull()
        row("Viajes", if (last == null) "Todavía no hay ninguno" else "Último: ${Trips.title(last)} · ${Trips.km(last.km)}") { open(TripsActivity::class.java) }
        val places = QuickPlaces.list(this)
        row(
            "Destinos rápidos", when {
                places == null -> "Se traen al conectar con el auto"
                QuickPlaces.pending(this) -> "${places.size} · cambios para mandar al auto"
                else -> "${places.size} en el estéreo"
            }
        ) { open(PlacesActivity::class.java) }
        val reports = Reports.all(this)
        row("Reportes del estéreo", if (reports.isEmpty()) "Sin pendrive, por Bluetooth" else "${reports.size} guardados") { open(ReportsActivity::class.java) }
        val missing = Checks.missing(this)
        row("Permisos", if (missing == 0) "Todo activado" else if (missing == 1) "Falta 1" else "Faltan $missing", if (missing == 0) "✓" else "›", if (missing == 0) R.color.accent else R.color.chrome) { open(ChecksActivity::class.java) }
        val staged = Updates.staged(this)
        val detail = Updates.status ?: Updates.toStereo ?: listOfNotNull(
            if (Updates.available(this)) "Hay una nueva: 0.1.${Updates.latest(this)}" else "Instalada: ${BuildConfig.VERSION_NAME}",
            if (staged != null) "la 0.1.$staged del estéreo se pasa al conectar" else null
        ).joinToString(" · ")
        row("Buscar actualización", detail, if (Updates.busy) "…" else "›", if (Updates.available(this)) R.color.accent else R.color.muted) { updateApp() }
    }

    private fun updateApp() {
        if (!packageManager.canRequestPackageInstalls()) {
            Ui.dialog(this).setTitle("Permiso para actualizarse")
                .setMessage("En la pantalla que sigue, activá «Permitir de esta fuente» y volvé a tocar «Buscar actualización».")
                .setPositiveButton("Seguir") { _, _ ->
                    try { startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName"))) } catch (e: Exception) {}
                }.setNegativeButton("Cancelar", null).show()
            return
        }
        Updates.updateSelf(this)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (Build.VERSION.SDK_INT >= 29 && granted(Manifest.permission.ACCESS_FINE_LOCATION) &&
            !granted(Manifest.permission.ACCESS_BACKGROUND_LOCATION) && requestCode == 1
        ) {
            AlertDialog.Builder(this, R.style.Dialogo)
                .setTitle("GPS para el auto")
                .setMessage("Para pasarle tu GPS al estéreo al arrancar, en la pantalla que sigue elegí «Permitir todo el tiempo».")
                .setPositiveButton("Seguir") { _, _ -> requestPermissions(arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION), 2) }
                .setNegativeButton("Ahora no", null)
                .show()
        }
    }

    @SuppressLint("MissingPermission")
    private fun pickStereo() {
        val adapter = BluetoothAdapter.getDefaultAdapter() ?: return
        val devices = try { adapter.bondedDevices.toList() } catch (e: SecurityException) { askPermissions(); return }
        if (devices.isEmpty()) {
            AlertDialog.Builder(this, R.style.Dialogo).setMessage("No hay equipos vinculados por Bluetooth. Vinculá el estéreo primero.").setPositiveButton("OK", null).show()
            return
        }
        val names = devices.map { (it.name ?: it.address) }.toTypedArray()
        AlertDialog.Builder(this, R.style.Dialogo)
            .setTitle("¿Cuál es el estéreo?")
            .setItems(names) { _, i ->
                store.stereoAddress = devices[i].address
                store.stereoName = names[i]
                Link.start(this)
                Link.reconnect()
                render()
            }
            .show()
    }
}

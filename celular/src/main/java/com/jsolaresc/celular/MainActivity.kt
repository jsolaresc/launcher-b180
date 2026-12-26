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
import android.view.Gravity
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
            AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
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
            AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle("¿Hiciste el service?")
                .setMessage("El contador vuelve a cero en el estéreo.")
                .setPositiveButton("Sí") { _, _ -> Link.send(JSONObject().put("t", "service_done")) }
                .setNegativeButton("Cancelar", null)
                .show()
        }
        findViewById<TextView>(R.id.version).text = "Mercedes " + try {
            packageManager.getPackageInfo(packageName, 0).versionName
        } catch (e: Exception) { "" }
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

    private fun listenerEnabled(): Boolean {
        val flat = Settings.Secure.getString(contentResolver, "enabled_notification_listeners").orEmpty()
        return flat.contains(ComponentName(this, MapsListener::class.java).flattenToString())
    }

    private fun granted(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    private fun render() {
        // Estado: una línea arriba; el detalle chico debajo.
        val on = Link.connected
        findViewById<View>(R.id.link_dot).setBackgroundResource(if (on) R.drawable.dot_on else R.drawable.dot_off)
        findViewById<TextView>(R.id.link_status).text = when {
            store.stereoAddress == null -> "Tocá para elegir el estéreo"
            !listenerEnabled() -> "Falta configurar"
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
        renderSetup()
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
            if (Link.connected) "en vivo" else "al ${ago(store.carStatsAt)}"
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

    /** Lo que hay que activar una vez: cada renglón dice si está y lleva a donde se activa. */
    private fun renderSetup() {
        val rows = findViewById<LinearLayout>(R.id.setup_rows)
        rows.removeAllViews()
        val appDetails = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
        val listener = listenerEnabled() && MapsListener.active
        val items = listOf(
            Triple(
                "Indicaciones de Maps en el auto",
                when {
                    !listenerEnabled() -> "Activar"
                    !MapsListener.active -> "Apagá y prendé el acceso"
                    else -> null
                },
                Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
            ),
            Triple("Abrir Maps desde el estéreo", if (Settings.canDrawOverlays(this)) null else "Activar",
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))),
            Triple(
                "GPS para el auto (ubicación todo el tiempo)",
                if (Build.VERSION.SDK_INT < 29 || granted(Manifest.permission.ACCESS_BACKGROUND_LOCATION)) null else "Activar",
                appDetails
            ),
            Triple("Inicio automático y batería sin restricciones", "Revisar", appDetails),
        )
        val d = resources.displayMetrics.density
        for ((label, action, intent) in items) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, (10 * d).toInt(), 0, (10 * d).toInt())
                setOnClickListener { try { startActivity(intent) } catch (e: Exception) {} }
            }
            row.addView(TextView(this).apply {
                text = label
                textSize = 15f
                setTextColor(getColor(R.color.text))
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(TextView(this).apply {
                text = action ?: "✓"
                textSize = if (action == null) 18f else 12f
                letterSpacing = if (action == null) 0f else 0.1f
                isAllCaps = action != null
                setTextColor(getColor(if (action == null) R.color.accent else R.color.chrome))
            })
            rows.addView(row)
        }
        if (!listener && listenerEnabled()) {
            // Xiaomi y otros: sin "Inicio automático" Android no engancha el lector de notificaciones.
            findViewById<TextView>(R.id.link_detail).apply {
                text = (text.toString() + "\nPara las indicaciones: activá «Inicio automático» y después apagá y prendé el acceso a notificaciones.").trim()
                visibility = View.VISIBLE
            }
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (Build.VERSION.SDK_INT >= 29 && granted(Manifest.permission.ACCESS_FINE_LOCATION) &&
            !granted(Manifest.permission.ACCESS_BACKGROUND_LOCATION) && requestCode == 1
        ) {
            AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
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
            AlertDialog.Builder(this).setMessage("No hay equipos vinculados por Bluetooth. Vinculá el estéreo primero.").setPositiveButton("OK", null).show()
            return
        }
        val names = devices.map { (it.name ?: it.address) }.toTypedArray()
        AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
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

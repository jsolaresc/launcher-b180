package com.jsolaresc.celular

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.bluetooth.BluetoothAdapter
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Geocoder
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.format.DateUtils
import android.view.View
import android.widget.Switch
import android.widget.TextView
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.Executors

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
        findViewById<View>(R.id.pick_stereo).setOnClickListener { pickStereo() }
        findViewById<View>(R.id.grant_listener).setOnClickListener {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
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
        findViewById<View>(R.id.grant_overlay).setOnClickListener {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, android.net.Uri.parse("package:$packageName")))
        }
        findViewById<View>(R.id.park_map).setOnClickListener {
            if (store.parkAt != 0L) startActivity(Parking.mapsIntent(store.parkLat, store.parkLon))
        }
        findViewById<View>(R.id.park_walk).setOnClickListener {
            if (store.parkAt != 0L) try { startActivity(Parking.walkIntent(store.parkLat, store.parkLon)) } catch (e: Exception) {}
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
            // Después de actualizar la app, Android a veces no vuelve a enganchar el lector de
            // notificaciones hasta reiniciar: se le pide que lo haga.
            if (!MapsListener.active) try {
                android.service.notification.NotificationListenerService.requestRebind(ComponentName(this, MapsListener::class.java))
            } catch (e: Exception) {
            }
        }
        Fetcher.maybeRun(this, force = true)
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
        // Para calcular el recorrido cuando el estéreo todavía no tiene GPS.
        want.add(Manifest.permission.ACCESS_FINE_LOCATION)
        val missing = want.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) requestPermissions(missing.toTypedArray(), 1)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        // Ubicación "todo el tiempo": hace falta para pasarle el GPS al auto con la app cerrada.
        if (Build.VERSION.SDK_INT >= 29 &&
            checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED &&
            checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) != PackageManager.PERMISSION_GRANTED
        ) {
            AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle("GPS para el auto")
                .setMessage("Para pasarle tu GPS al estéreo al arrancar, en la pantalla que sigue elegí «Permitir todo el tiempo».")
                .setPositiveButton("Seguir") { _, _ -> requestPermissions(arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION), 2) }
                .setNegativeButton("Ahora no", null)
                .show()
        }
    }

    private fun listenerEnabled(): Boolean {
        val flat = Settings.Secure.getString(contentResolver, "enabled_notification_listeners").orEmpty()
        return flat.contains(ComponentName(this, MapsListener::class.java).flattenToString())
    }

    private fun render() {
        val on = Link.connected
        findViewById<View>(R.id.link_dot).setBackgroundResource(if (on) R.drawable.dot_on else R.drawable.dot_off)
        findViewById<TextView>(R.id.link_status).text = if (!listenerEnabled()) "Falta dar acceso" else Link.status
        val gps = when {
            GpsShare.running -> "\nPasándole el GPS al auto"
            GpsShare.lastError != null -> "\nGPS al auto: no se pudo (${GpsShare.lastError})"
            else -> ""
        }
        findViewById<TextView>(R.id.stereo_name).text = (store.stereoName?.let { "Estéreo: $it" } ?: "Todavía no elegiste el estéreo") + gps +
            (Link.lastMessage?.let { "\nÚltimo pedido del estéreo: $it" } ?: "")

        val enabled = listenerEnabled()
        findViewById<TextView>(R.id.listener_status).text = when {
            !enabled -> "Desactivadas"
            !MapsListener.active -> "Activadas · esperando a Android"
            Link.navSent > 0 -> "Activadas · ${Link.navSent} enviadas al auto"
            else -> "Activadas"
        }
        findViewById<View>(R.id.grant_listener).visibility = if (enabled) View.GONE else View.VISIBLE

        findViewById<TextView>(R.id.dest_name).text = store.destName ?: "Sin recorrido"
        findViewById<View>(R.id.clear_dest).visibility = if (store.destName != null) View.VISIBLE else View.GONE

        val overlay = Settings.canDrawOverlays(this)
        findViewById<TextView>(R.id.overlay_status).text = if (overlay) "Se abre Maps solo" else "Con una notificación"
        findViewById<View>(R.id.grant_overlay).visibility = if (overlay) View.GONE else View.VISIBLE
        val q = Fetcher.queued(this)
        val r = Fetcher.ready(this)
        findViewById<TextView>(R.id.media_status).text = when {
            q == 0 && r == 0 -> "No falta nada"
            Fetcher.isRunning -> "Bajando… $q por bajar · $r listas"
            q > 0 && !Fetcher.onWifi(this) -> "Esperando Wi-Fi · $q por bajar · $r listas"
            else -> "$q por bajar · $r listas para llevar"
        }

        val parkWhen = findViewById<TextView>(R.id.park_when)
        val parkWhere = findViewById<TextView>(R.id.park_where)
        if (store.parkAt == 0L) {
            parkWhen.text = "Todavía no hay datos"
            parkWhere.text = "Cuando apagues el auto con la app conectada, queda guardado acá."
        } else {
            parkWhen.text = DateUtils.getRelativeTimeSpanString(store.parkAt, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString().replaceFirstChar { it.uppercase() }
            parkWhere.text = String.format(Locale.US, "%.5f, %.5f", store.parkLat, store.parkLon)
            val lat = store.parkLat
            val lon = store.parkLon
            Executors.newSingleThreadExecutor().execute {
                @Suppress("DEPRECATION")
                val addr = try { Geocoder(this, Locale("es", "AR")).getFromLocation(lat, lon, 1)?.firstOrNull()?.getAddressLine(0) } catch (e: Exception) { null }
                if (addr != null) runOnUiThread { parkWhere.text = addr }
            }
        }
        findViewById<View>(R.id.park_map).alpha = if (store.parkAt != 0L) 1f else 0.4f
        findViewById<View>(R.id.park_walk).alpha = if (store.parkAt != 0L) 1f else 0.4f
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

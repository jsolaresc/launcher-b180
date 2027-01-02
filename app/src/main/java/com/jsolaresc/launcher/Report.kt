package com.jsolaresc.launcher

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.usb.UsbManager
import android.location.LocationManager
import android.os.Build
import android.os.SystemClock
import java.io.File

/**
 * Reporte para diagnosticar a distancia: versión, permisos, GPS, pendrive, apps
 * relacionadas, eventos recientes y errores. No incluye direcciones ni datos personales.
 */
object Report {
    const val FILE = "reporte-launcher.txt"

    private val APPS = listOf(
        "net.osmand.plus" to "OsmAnd",
        "net.osmand" to "OsmAnd (Play)",
        Dock.OWN_AUTO to "Android Auto (propio)",
        "com.andrerinas.headunitrevived" to "Open Headunit",
        "gb.xxy.hr" to "Headunit Reloaded",
        "gb.xxy.trial" to "Headunit Reloaded (prueba)",
        "com.google.android.apps.youtube.music" to "YouTube Music",
        "com.google.android.apps.maps" to "Google Maps",
        "com.ts.MainUI" to "Sistema del estéreo (MainUI)",
        "com.jsolaresc.ohu" to "Inicio Android Auto"
    )

    fun build(ctx: Context, storageRoots: List<File>): String {
        val sb = StringBuilder()
        fun line(s: String = "") = sb.append(s).append('\n')
        fun section(t: String) {
            line()
            line("== $t ==")
        }

        line("Reporte Launcher B180")
        line("Generado: ${RealTime.date()}  (reloj del estéreo: ${java.util.Date()})")
        line("Versión: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
        line("Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · ${Build.MANUFACTURER} ${Build.MODEL} · ${Build.HARDWARE}")
        val dm = ctx.resources.displayMetrics
        line("Pantalla: ${dm.widthPixels}×${dm.heightPixels} · ${dm.densityDpi} dpi")
        line("Encendido hace: ${SystemClock.elapsedRealtime() / 60_000} min")

        section("Permisos")
        for (p in listOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.READ_EXTERNAL_STORAGE,
            Manifest.permission.WRITE_SECURE_SETTINGS
        )) {
            val ok = ctx.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
            line("${p.substringAfterLast('.')}: ${if (ok) "sí" else "no"}")
        }
        line("Instalar apps: ${if (ctx.packageManager.canRequestPackageInstalls()) "sí" else "no (se pide al actualizar)"}")

        line("Achicar cartel de llamada: ${if (CallBox.enabled(ctx)) "sí" else "no"}")

        section("Apps relacionadas")
        for ((pkg, name) in APPS) {
            val v = try {
                ctx.packageManager.getPackageInfo(pkg, 0).versionName ?: "?"
            } catch (e: Exception) {
                null
            }
            if (v != null) line("$name ($pkg): $v")
        }
        line("Android Auto del dock abre: ${Dock.autoIntent(ctx)?.let { it.component?.flattenToShortString() ?: it.`package` } ?: "ninguna app instalada"}")

        section("Ajustes del launcher")
        line("Tema: ${Prefs.theme(ctx)} · tarjeta inferior: ${Prefs.bottomCard(ctx)}")
        line("Abrir Android Auto al conectar USB: ${Prefs.autoOnUsb(ctx)}")
        line("Bajar música cuando habla OsmAnd: ${Prefs.pauseForVoice(ctx)} (a ${Prefs.duckVolume(ctx)})")
        line("Guardar zonas recorridas: ${Prefs.saveVisited(ctx)} · radio ${Prefs.offlineRadius(ctx)} km")
        line("Barra inferior: " + DockConfig.load(ctx).joinToString(", ") { (if (it.visible) "" else "(oculto) ") + it.label })
        line("Destinos rápidos: ${Places.load(ctx).size}")
        line("Calles sin conexión (calles-amba): ${if (Roads.available(ctx)) "cargadas" else "no"}")
        line("Portadas guardadas: ${Covers.count(ctx)} · letras: ${File(ctx.filesDir, "lyrics").list()?.size ?: 0}")
        dirSize(File(ctx.filesDir, "osmdroid"))?.let { line("Mapa guardado: ${it / (1024 * 1024)} MB") }

        section("GPS")
        val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        try {
            line("Proveedores: ${lm.allProviders.joinToString()} · GPS activo: ${lm.isProviderEnabled(LocationManager.GPS_PROVIDER)}")
        } catch (e: Exception) {
            line("Proveedores: error ${e.message}")
        }
        line("Satélites (último dato): ${Diag.gnss}")
        try {
            @Suppress("MissingPermission")
            val last = lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)
            if (last == null) line("Última posición del sistema: ninguna")
            else {
                val age = (SystemClock.elapsedRealtimeNanos() - last.elapsedRealtimeNanos) / 1_000_000_000L
                line("Última posición del sistema: hace ${age}s · precisión ${last.accuracy.toInt()} m")
            }
        } catch (e: Exception) {
            line("Última posición del sistema: sin permiso")
        }

        section("Celular y viaje")
        line("App del celular: ${if (PhoneLink.connected) "conectada (${PhoneLink.phoneName ?: "?"})" else "sin conectar"} · recorrido: ${PhoneLink.route?.let { "${it.name}, ${it.points.size} puntos" } ?: "no"} · tramo hasta el giro: ${if (PhoneLink.step != null) "sí" else "no"}")
        line("Este viaje: ${Trip.format(Trip.trip(ctx))} · total contado: ${Trip.totalKm(ctx).toInt()} km · desde el service: ${Trip.kmSinceService(ctx).toInt()} km")
        line("Temas sin portada esperando internet: ${Missing.count(ctx)} · estilo: ${Prefs.style(ctx)}")

        section("Audio")
        try {
            val am = ctx.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
            line("Volumen música: ${am.getStreamVolume(android.media.AudioManager.STREAM_MUSIC)} de ${am.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC)}")
            line("Sonando algo en el estéreo: ${am.isMusicActive} · modo ${am.mode} · micrófono silenciado ${am.isMicrophoneMute}")
        } catch (e: Exception) {
            line("Audio: error ${e.message}")
        }
        try {
            val bt = android.bluetooth.BluetoothAdapter.getDefaultAdapter()
            if (bt == null) line("Bluetooth: no hay")
            else {
                // 11 = A2DP_SINK (el estéreo recibe la música del celular).
                @Suppress("MissingPermission")
                val sink = bt.getProfileConnectionState(11)
                val names = mapOf(0 to "desconectado", 1 to "conectando", 2 to "conectado", 3 to "desconectando")
                line("Bluetooth: ${if (bt.isEnabled) "prendido" else "apagado"} · audio del celular: ${names[sink] ?: sink}")
            }
        } catch (e: Exception) {
            line("Bluetooth: error ${e.message}")
        }

        line(SoundWatch.describe())

        section("USB conectado")
        val usb = ctx.getSystemService(Context.USB_SERVICE) as UsbManager
        val devices = try {
            usb.deviceList.values.toList()
        } catch (e: Exception) {
            emptyList()
        }
        if (devices.isEmpty()) line("(nada)")
        for (d in devices) {
            val classes = (0 until d.interfaceCount).map { d.getInterface(it).interfaceClass }
            line("${d.manufacturerName ?: "?"} ${d.productName ?: ""} · %04x:%04x · clases $classes".format(d.vendorId, d.productId))
        }

        section("Almacenamiento")
        for (r in storageRoots) {
            val names = r.listFiles()?.map { it.name }?.sorted()
            line("${r.path}: " + (names?.take(30)?.joinToString(", ") ?: "no se puede leer"))
        }
        ctx.getExternalFilesDirs(null).filterNotNull().forEach { line("Carpeta de la app: ${it.path}") }

        section("Eventos recientes")
        Diag.events().forEach { line(it) }

        section("Android Auto (propio)")
        line(autoLog())

        section("Cierres inesperados")
        line(Diag.crashes(ctx).ifBlank { "(ninguno)" })

        section("Registro del sistema (solo el launcher)")
        line(logcat())
        return sb.toString()
    }

    // ---------- Al celular, por Bluetooth ----------

    /** Reportes que se guardaron solos (corte de música) y todavía no llegaron al celular. */
    private fun pendingDir(ctx: Context) = File(ctx.filesDir, "reportes").apply { mkdirs() }

    /** Se guarda en el estéreo (los últimos 5) hasta que el celular lo reciba. */
    fun keepForPhone(ctx: Context, text: String, reason: String) {
        val dir = pendingDir(ctx)
        // Se escribe aparte y se renombra: si justo se está mandando, no sale a medias.
        val tmp = File(ctx.filesDir, "reporte.tmp")
        tmp.writeText(text)
        tmp.renameTo(File(dir, "${RealTime.now()}-$reason.txt"))
        dir.listFiles()?.sortedByDescending { it.name }?.drop(5)?.forEach { it.delete() }
    }

    fun sendPending(ctx: Context) {
        for (f in pendingDir(ctx).listFiles()?.sortedBy { it.name } ?: emptyList()) {
            val reason = f.nameWithoutExtension.substringAfter('-')
            if (!sendText(ctx, f.readText(), reason, f.name.substringBefore('-').toLongOrNull())) return
        }
    }

    /** El celular lo guardó: recién ahí se borra (al apagar el auto se puede cortar a mitad de camino). */
    fun received(ctx: Context, id: Long) {
        pendingDir(ctx).listFiles()?.filter { it.name.startsWith("$id-") }?.forEach { it.delete() }
    }

    /** Comprimido y en pedazos: entre pedazo y pedazo pasan las indicaciones de Maps. */
    fun sendText(ctx: Context, text: String, reason: String, at: Long? = null): Boolean {
        val bytes = java.io.ByteArrayOutputStream()
        java.util.zip.GZIPOutputStream(bytes).use { it.write(text.toByteArray(Charsets.UTF_8)) }
        val data = android.util.Base64.encodeToString(bytes.toByteArray(), android.util.Base64.NO_WRAP)
        val parts = data.chunked(12_000)
        val id = at ?: RealTime.now()
        for ((i, p) in parts.withIndex()) {
            val ok = PhoneLink.send(
                org.json.JSONObject().put("t", "report").put("id", id).put("why", reason).put("i", i).put("n", parts.size).put("d", p)
            )
            if (!ok) return false
            Thread.sleep(60)
        }
        return true
    }

    /** Pendrives donde se puede escribir. */
    fun usbRoots(): List<File> = (File("/storage").listFiles() ?: emptyArray())
        .filter { it.name != "emulated" && it.name != "self" && it.isDirectory && it.canWrite() }

    private fun dirSize(f: File): Long? = try {
        if (!f.exists()) null else f.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    } catch (e: Exception) {
        null
    }

    /** Lo último que anotó nuestro Android Auto (en qué paso de la conexión quedó), sin direcciones de equipos. */
    private fun autoLog(): String = try {
        val dir = File(android.os.Environment.getExternalStorageDirectory(), "Android/data/${Dock.OWN_AUTO}/files")
        val all = dir.walkTopDown().maxDepth(2).filter { it.isFile && it.name.startsWith("OHU_Log") }.sortedByDescending { it.name }.toList()
        // Al encender queda uno casi vacío: sirve el último en el que se intentó conectar.
        val last = all.firstOrNull { f -> f.length() < 20_000_000 && f.useLines { l -> l.any { "Conectar:" in it } } } ?: all.firstOrNull()
        if (last == null) "(sin registro)"
        else java.io.RandomAccessFile(last, "r").use { f ->
            val size = minOf(f.length(), 60_000L)
            f.seek(f.length() - size)
            val bytes = ByteArray(size.toInt()).also(f::readFully)
            "Registros: ${all.size} · ${last.name}\n" + String(bytes, Charsets.UTF_8).replace(Regex("([0-9A-Fa-f]{2}:){5}(?=[0-9A-Fa-f]{2})"), "··:")
        }
    } catch (e: Exception) {
        "no disponible: ${e.message}"
    }

    private fun logcat(): String = try {
        val p = Runtime.getRuntime().exec(arrayOf("logcat", "-d", "-t", "600", "-v", "time"))
        val text = p.inputStream.bufferedReader().readText()
        p.waitFor()
        text.takeLast(120_000)
    } catch (e: Exception) {
        "no disponible: ${e.message}"
    }

    /**
     * Guarda el reporte: en la raíz del pendrive si se puede y, si no, en la carpeta de la
     * app dentro del pendrive (Android/data/com.jsolaresc.launcher/files), que siempre se puede.
     */
    fun save(ctx: Context, text: String, usbRoots: List<File>): List<String> {
        val saved = ArrayList<String>()
        for (root in usbRoots) {
            try {
                val f = File(root, FILE)
                f.writeText(text)
                saved.add(f.path)
            } catch (e: Exception) {
            }
        }
        if (saved.isEmpty()) {
            for (dir in ctx.getExternalFilesDirs(null).filterNotNull()) {
                try {
                    dir.mkdirs()
                    val f = File(dir, FILE)
                    f.writeText(text)
                    saved.add(f.path)
                } catch (e: Exception) {
                }
            }
        }
        return saved
    }
}

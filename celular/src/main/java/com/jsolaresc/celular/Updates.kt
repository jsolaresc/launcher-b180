package com.jsolaresc.celular

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.service.notification.NotificationListenerService
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.Executors

/** Versiones publicadas en GitHub: la de esta app y la del estéreo (que se le lleva por Bluetooth). */
object Updates {
    private const val LATEST = "https://api.github.com/repos/jsolaresc/launcher-b180/releases/latest"
    private const val PHONE = "mercedes.apk"
    private const val STEREO = "launcher-b180.apk"
    private const val STEREO_PREVIOUS = "launcher-b180-anterior.apk"

    private val work = Executors.newSingleThreadExecutor()
    private val sender = Executors.newSingleThreadExecutor()

    /** Lo que se muestra en la pantalla. */
    @Volatile var status: String? = null
        private set
    @Volatile var busy = false
        private set
    @Volatile var toStereo: String? = null
        private set

    private fun p(ctx: Context) = ctx.getSharedPreferences("versiones", Context.MODE_PRIVATE)
    fun latest(ctx: Context) = p(ctx).getInt("latest", 0)
    fun available(ctx: Context) = latest(ctx) > BuildConfig.VERSION_CODE

    private fun show(s: String?) {
        status = s
        Link.refresh()
    }

    private class Asset(val url: String, val size: Long, val sha: String)

    private fun release(ctx: Context): Pair<Int, Map<String, Asset>> {
        val j = JSONObject(open(LATEST).use { it.readBytes().toString(Charsets.UTF_8) })
        val build = j.getString("tag_name").removePrefix("build-").toInt()
        val arr = j.getJSONArray("assets")
        val assets = (0 until arr.length()).map { arr.getJSONObject(it) }
            .associate { it.getString("name") to Asset(it.getString("browser_download_url"), it.getLong("size"), it.optString("digest").removePrefix("sha256:")) }
        p(ctx).edit().putInt("latest", build).putLong("checked", System.currentTimeMillis()).apply()
        return build to assets
    }

    /**
     * Con Wi-Fi, cada 3 horas: se fija si hay versión nueva y deja bajada la del estéreo para
     * llevársela. La de esta app solo se avisa.
     */
    fun checkOnWifi(ctx: Context) {
        val app = ctx.applicationContext
        if (!due(app)) return
        work.execute {
            if (!Fetcher.onWifi(app) || !due(app)) return@execute
            try {
                val (build, assets) = release(app)
                stageForStereo(app, build, assets)
                Link.refresh()
            } catch (e: Exception) {
            }
        }
    }

    /** Pasaron 3 horas, o se sabe que el estéreo está atrasado y falta bajarle la versión (cada 10 min). */
    private fun due(ctx: Context): Boolean {
        val ago = System.currentTimeMillis() - p(ctx).getLong("checked", 0)
        val has = Store(ctx).stereoVersion
        val behind = has in 1 until latest(ctx) && offer(ctx)?.optInt("v") != latest(ctx)
        return ago > 3 * 3600_000L || (behind && (ago > 10 * 60_000L || !p(ctx).getBoolean("tried", false)))
    }

    /** Botón: busca, baja e instala la de esta app. */
    fun updateSelf(ctx: Context) {
        val app = ctx.applicationContext
        if (busy) return
        busy = true
        show("Buscando…")
        work.execute {
            try {
                val (build, assets) = release(app)
                if (build <= BuildConfig.VERSION_CODE) {
                    show("Tenés la última versión")
                } else {
                    val a = assets[PHONE] ?: throw Exception("esa versión no trae la app")
                    val f = File(FilesProvider.folder(app, FilesProvider.UPDATE), PHONE)
                    download(a, f) { show("Bajando la 0.1.$build… $it%") }
                    show("Instalando la 0.1.$build. Si Android pregunta, tocá «Actualizar».")
                    install(app, f)
                }
                if (Fetcher.onWifi(app)) stageForStereo(app, build, assets)
            } catch (e: Exception) {
                show("No se pudo: ${e.message ?: e.javaClass.simpleName}")
            }
            busy = false
            Link.refresh()
        }
    }

    private fun install(ctx: Context, apk: File) {
        val installer = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(ctx.packageName)
        if (Build.VERSION.SDK_INT >= 31) params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        val id = installer.createSession(params)
        installer.openSession(id).use { s ->
            s.openWrite("app", 0, apk.length()).use { out ->
                apk.inputStream().use { it.copyTo(out) }
                s.fsync(out)
            }
            // Android completa la respuesta en este aviso: tiene que ser modificable.
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            s.commit(PendingIntent.getBroadcast(ctx, id, Intent(ctx, InstallReceiver::class.java), flags).intentSender)
        }
    }

    fun onResult(ctx: Context, intent: Intent) {
        when (val st = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                ctx.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            PackageInstaller.STATUS_SUCCESS -> show(null)
            PackageInstaller.STATUS_FAILURE_ABORTED -> show("Instalación cancelada")
            else -> {
                show("El instalador respondió: ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: st}")
                // Algunos Xiaomi traban este camino: se abre el instalador común.
                val uri = FilesProvider.uri(ctx, FilesProvider.UPDATE, PHONE)
                try {
                    ctx.startActivity(
                        Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    )
                } catch (e: Exception) {
                }
            }
        }
    }

    // ---------- La del estéreo ----------

    private fun dir(ctx: Context) = File(ctx.filesDir, "para-el-estereo").apply { mkdirs() }
    private fun offerFile(ctx: Context) = File(dir(ctx), "oferta.json")
    private fun offer(ctx: Context) = try { JSONObject(offerFile(ctx).readText()) } catch (e: Exception) { null }

    /** Versión del estéreo lista para llevar, si es más nueva que la que tiene. */
    fun staged(ctx: Context): Int? {
        val v = offer(ctx)?.optInt("v") ?: return null
        val has = Store(ctx).stereoVersion
        return if (has in 1 until v) v else null
    }

    private fun stageForStereo(ctx: Context, build: Int, assets: Map<String, Asset>) {
        val has = Store(ctx).stereoVersion
        // La primera vez que se intenta no espera; si falla, reintenta a los 10 minutos.
        p(ctx).edit().putBoolean("tried", has != 0).apply()
        if (has == 0 || has >= build || offer(ctx)?.optInt("v") == build) return
        val new = assets[STEREO] ?: return
        offerFile(ctx).delete()
        val files = JSONArray()
        for ((kind, a) in listOf("nueva" to new, "anterior" to assets[STEREO_PREVIOUS])) {
            if (a == null) continue
            val f = File(dir(ctx), "$kind.apk")
            download(a, f) {}
            files.put(JSONObject().put("k", kind).put("size", f.length()).put("sha", sha(f)))
        }
        offerFile(ctx).writeText(JSONObject().put("t", "apk_offer").put("v", build).put("name", "0.1.$build").put("files", files).toString())
        if (Link.connected) sendOffer(ctx)
    }

    fun sendOffer(ctx: Context) {
        val o = offer(ctx) ?: return
        if (o.optInt("v") > Store(ctx).stereoVersion) Link.send(o)
    }

    /**
     * El estéreo pide desde dónde seguir. Va de a pedazos chicos y con pausas para no cortar la
     * música, que usa el mismo Bluetooth (unos 80 KB por segundo).
     */
    fun onWant(ctx: Context, m: JSONObject) {
        val v = m.getInt("v")
        val kind = m.getString("k")
        if (kind !in setOf("nueva", "anterior") || offer(ctx)?.optInt("v") != v) return
        val file = File(dir(ctx), "$kind.apk")
        val from = m.getLong("from")
        sender.execute {
            try {
                RandomAccessFile(file, "r").use { f ->
                    var off = from
                    val buf = ByteArray(8192)
                    var shown = -1L
                    while (off < f.length() && Link.connected) {
                        f.seek(off)
                        val n = f.read(buf)
                        if (n <= 0) break
                        val msg = JSONObject().put("t", "apk").put("v", v).put("k", kind).put("off", off)
                            .put("d", Base64.encodeToString(buf, 0, n, Base64.NO_WRAP))
                        if (!Link.sendNow(msg.toString())) break
                        off += n
                        val pct = off * 100 / f.length()
                        if (pct / 10 != shown) {
                            shown = pct / 10
                            toStereo = "Pasando la 0.1.$v al estéreo… $pct%" + if (kind == "anterior") " (copia para volver)" else ""
                            Link.refresh()
                        }
                        Thread.sleep(100)
                    }
                }
            } catch (e: Exception) {
            }
            toStereo = null
            Link.refresh()
        }
    }

    fun onDone(ctx: Context, v: Int) {
        toStereo = "La 0.1.$v ya está en el estéreo: falta tocar «Instalar» ahí"
        Link.refresh()
    }

    // ---------- Bajar ----------

    private fun open(address: String): java.io.InputStream {
        val c = URL(address).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000
        c.readTimeout = 30_000
        c.setRequestProperty("User-Agent", "launcher-b180")
        if (c.responseCode != 200) throw Exception("el servidor respondió ${c.responseCode}")
        return c.inputStream
    }

    private fun download(a: Asset, f: File, progress: (Int) -> Unit) {
        val part = File(f.path + ".parte")
        open(a.url).use { i ->
            part.outputStream().use { o ->
                val b = ByteArray(1 shl 16)
                var done = 0L
                var shown = -1
                while (true) {
                    val n = i.read(b)
                    if (n < 0) break
                    o.write(b, 0, n)
                    done += n
                    val pct = (done * 100 / a.size.coerceAtLeast(1)).toInt()
                    if (pct / 10 != shown) {
                        shown = pct / 10
                        progress(pct)
                    }
                }
            }
        }
        if (part.length() != a.size || (a.sha.isNotEmpty() && sha(part) != a.sha)) {
            part.delete()
            throw Exception("la descarga llegó dañada")
        }
        f.delete()
        if (!part.renameTo(f)) throw Exception("no hay lugar")
    }

    private fun sha(f: File): String {
        val d = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { i ->
            val b = ByteArray(1 shl 16)
            while (true) {
                val n = i.read(b)
                if (n < 0) break
                d.update(b, 0, n)
            }
        }
        return d.digest().joinToString("") { "%02x".format(it) }
    }
}

/** Respuesta del instalador de Android. */
class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = Updates.onResult(context, intent)
}

/**
 * Después de actualizarse o de reiniciar el celular: reengancha el lector de Maps y repone la
 * alarma del estacionamiento.
 */
class StartReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        ParkExtras.schedule(context)
        CarWidget.update(context)
        try {
            NotificationListenerService.requestRebind(ComponentName(context, MapsListener::class.java))
        } catch (e: Exception) {
        }
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("version", "Actualizaciones", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(context, 9, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        nm.notify(
            9, Notification.Builder(context, "version").setSmallIcon(R.drawable.ic_estrella)
                .setContentTitle("Mercedes se actualizó a la ${BuildConfig.VERSION_NAME}")
                .setContentIntent(open).setAutoCancel(true).build()
        )
    }
}

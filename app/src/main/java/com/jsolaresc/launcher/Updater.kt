package com.jsolaresc.launcher

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Actualización desde Ajustes: mira la última versión publicada en GitHub, la baja
 * y la instala con el instalador de Android (que pide confirmar). Sin navegador.
 * Primero Android Auto y después el launcher, que al instalarse se cierra.
 */
object Updater {
    private const val LATEST = "https://api.github.com/repos/jsolaresc/launcher-b180/releases/latest"
    private const val RELEASES = "https://api.github.com/repos/jsolaresc/launcher-b180/releases/tags/build-"
    private const val ASSET = "launcher-b180.apk"
    /** La versión anterior, compilada con el número de la nueva: Android la deja instalar encima. */
    const val ASSET_PREVIOUS = "launcher-b180-anterior.apk"
    private const val ASSET_AUTO = "android-auto.apk"
    const val ACTION_INSTALL = "com.jsolaresc.launcher.INSTALL_RESULT"

    private val main = Handler(Looper.getMainLooper())

    @Volatile
    var running = false
        private set

    /** Lo que sigue cuando termina de instalarse (o se cancela) Android Auto. */
    @Volatile
    private var afterAuto: (() -> Unit)? = null

    fun run(ctx: Context, status: (String) -> Unit) = run(ctx, true, status)

    private fun run(ctx: Context, auto: Boolean, status: (String) -> Unit) {
        if (running) return
        running = true
        val app = ctx.applicationContext
        fun post(s: String) = main.post { status(s) }
        Thread {
            try {
                RealTime.installTlsFix()
                post(app.getString(R.string.update_checking))
                val json = try {
                    JSONObject(get(LATEST).bufferedReader().use { it.readText() })
                } catch (e: Exception) {
                    // Sin internet: la que trajo el celular por Bluetooth, si hay.
                    val localAuto = if (auto) PhoneApk.Auto.ready(app) else null
                    if (localAuto != null) {
                        installAuto(app, localAuto.file, status)
                        post(app.getString(R.string.update_auto_installing))
                        return@Thread
                    }
                    val local = PhoneApk.Launcher.ready(app) ?: throw e
                    Rollback.keep(app, local.code, local.previous, local.previousName)
                    install(app, local.file)
                    post(app.getString(R.string.update_installing, local.name))
                    return@Thread
                }
                val tag = json.optString("tag_name")
                val build = tag.removePrefix("build-").toIntOrNull()
                    ?: throw Exception("versión publicada desconocida ($tag)")
                val name = versionName(build)
                Diag.log("update", "publicada $tag, instalada ${BuildConfig.VERSION_CODE}")
                // Si Android Auto falla, el launcher se actualiza igual.
                var autoError: Exception? = null
                if (auto) try {
                    val f = newAuto(app, json) { post(app.getString(R.string.update_auto_downloading, it)) }
                    if (f != null) {
                        installAuto(app, f, status)
                        post(app.getString(R.string.update_auto_installing))
                        return@Thread
                    }
                } catch (e: Exception) {
                    Diag.log("update", "Android Auto: ${e.message}")
                    autoError = e
                }
                if (build <= BuildConfig.VERSION_CODE) {
                    autoError?.let { throw it }
                    post(app.getString(R.string.update_none, BuildConfig.VERSION_NAME))
                    return@Thread
                }
                val url = asset(json, ASSET) ?: throw Exception("la versión $name no trae el APK")

                val file = File(app.cacheDir, "update.apk")
                download(url, file) { post(app.getString(R.string.update_downloading, name, it)) }
                // La anterior queda guardada antes de instalar: si la nueva falla, se vuelve sin internet.
                try {
                    asset(json, ASSET_PREVIOUS)?.let { u ->
                        val prev = File(app.cacheDir, "previous.apk")
                        get(u).use { i -> prev.outputStream().use { i.copyTo(it) } }
                        Rollback.keep(app, build, prev, Rollback.nameOf(app, prev))
                    }
                } catch (e: Exception) {
                    Diag.log("update", "no se guardó la versión anterior: ${e.message}")
                }
                install(app, file)
                post(app.getString(R.string.update_installing, name))
            } catch (e: Exception) {
                Diag.log("update", "error: ${e.message}")
                post(app.getString(R.string.update_failed, e.message ?: e.javaClass.simpleName))
            } finally {
                running = false
            }
        }.start()
    }

    private fun asset(release: JSONObject, name: String) = find(release, name)?.optString("browser_download_url")

    private fun find(release: JSONObject, name: String): JSONObject? {
        val assets = release.getJSONArray("assets")
        return (0 until assets.length()).map { assets.getJSONObject(it) }.firstOrNull { it.optString("name") == name }
    }

    private fun download(url: String, file: File, percent: (Int) -> Unit) {
        get(url).use { input ->
            file.outputStream().use { out ->
                val total = lastLength
                val buf = ByteArray(1 shl 16)
                var done = 0L
                var shown = -1
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    done += n
                    val pct = if (total > 0) (done * 100 / total).toInt() else 0
                    if (pct / 5 != shown) {
                        shown = pct / 5
                        percent(pct)
                    }
                }
            }
        }
    }

    /**
     * Android Auto publicado, si no es el que ya está. Su número es propio (si no cambió, sale igual en
     * varias versiones), así que se compara el archivo instalado con el publicado antes de bajar 14 MB.
     */
    private fun newAuto(ctx: Context, release: JSONObject, percent: (Int) -> Unit): File? {
        val a = find(release, ASSET_AUTO) ?: return null
        val sha = a.optString("digest").removePrefix("sha256:")
        val now = try { File(ctx.packageManager.getApplicationInfo(Dock.OWN_AUTO, 0).sourceDir) } catch (e: Exception) { null }
        if (now != null && now.length() == a.getLong("size") && (sha.isEmpty() || PhoneApk.sha(now) == sha)) return null
        // Puede haberla traído ya el celular.
        PhoneApk.Auto.ready(ctx)?.file?.let { if (it.length() == a.getLong("size") && (sha.isEmpty() || PhoneApk.sha(it) == sha)) return it }
        val f = File(ctx.cacheDir, "auto.apk")
        download(a.getString("browser_download_url"), f, percent)
        if (sha.isNotEmpty() && PhoneApk.sha(f) != sha) throw Exception("Android Auto llegó dañado")
        @Suppress("DEPRECATION")
        val v = ctx.packageManager.getPackageArchiveInfo(f.path, 0)?.versionCode ?: throw Exception("Android Auto llegó dañado")
        return f.takeIf { v >= PhoneApk.Auto.installed(ctx) }
    }

    private fun installAuto(ctx: Context, apk: File, status: (String) -> Unit) {
        afterAuto = { run(ctx, false, status) }
        install(ctx, apk, Dock.OWN_AUTO)
    }

    /** Baja la versión anterior a la instalada (si no quedó guardada al actualizar). */
    fun downloadPrevious(ctx: Context): File {
        RealTime.installTlsFix()
        val json = JSONObject(get(RELEASES + BuildConfig.VERSION_CODE).bufferedReader().use { it.readText() })
        val url = asset(json, ASSET_PREVIOUS) ?: throw Exception("esta versión no tiene una anterior publicada")
        val f = File(ctx.cacheDir, "previous.apk")
        get(url).use { i -> f.outputStream().use { i.copyTo(it) } }
        return f
    }

    @Volatile
    private var lastLength = -1L

    /** GET siguiendo redirecciones (GitHub manda el APK desde otro dominio). */
    private fun get(address: String): java.io.InputStream {
        var url = URL(address)
        repeat(6) {
            val c = url.openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = 15_000
            c.readTimeout = 30_000
            c.setRequestProperty("User-Agent", "launcher-b180")
            c.setRequestProperty("Accept", "application/vnd.github+json, application/octet-stream, */*")
            val code = c.responseCode
            if (code in 300..399) {
                url = URL(url, c.getHeaderField("Location"))
                c.disconnect()
                return@repeat
            }
            if (code != 200) throw Exception("el servidor respondió $code")
            lastLength = c.contentLengthLong
            return c.inputStream
        }
        throw Exception("demasiadas redirecciones")
    }

    fun install(ctx: Context, apk: File, pkg: String = ctx.packageName) {
        val installer = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(pkg)
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            session.openWrite("launcher", 0, apk.length()).use { out ->
                apk.inputStream().use { it.copyTo(out) }
                session.fsync(out)
            }
            val intent = Intent(ctx, InstallReceiver::class.java).setAction(ACTION_INSTALL)
            val pi = PendingIntent.getBroadcast(ctx, id, intent, PendingIntent.FLAG_UPDATE_CURRENT)
            session.commit(pi.intentSender)
        }
    }

    private fun goOn() {
        val next = afterAuto ?: return
        afterAuto = null
        // Que la búsqueda anterior termine de cerrarse.
        main.postDelayed(next, 500)
    }

    /** Respuesta del instalador: si pide confirmación, se muestra la pantalla de Android. */
    fun onInstallResult(ctx: Context, intent: Intent): String? {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            @Suppress("DEPRECATION")
            val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return null
            ctx.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return null
        }
        if (status == PackageInstaller.STATUS_SUCCESS) {
            if (intent.getStringExtra(PackageInstaller.EXTRA_PACKAGE_NAME) != Dock.OWN_AUTO) return null
            val v = PhoneApk.Auto.installed(ctx)
            Diag.log("update", "Android Auto instalado: ${versionName(v)}")
            PhoneApk.Auto.clean(ctx)
            PhoneLink.sendAsync(JSONObject().put("t", "auto_have").put("v", v))
            File(ctx.cacheDir, "auto.apk").delete()
            goOn()
            return ctx.getString(R.string.phone_auto_done)
        }
        val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "código $status"
        Diag.log("update", "instalador: $msg")
        goOn()
        return ctx.getString(R.string.update_failed, msg)
    }
}

/**
 * Después de actualizarse: Android cierra el launcher para reemplazarlo. Se vuelve a abrir solo
 * (en estos estéreos no siempre vuelve hasta tocar Menú).
 */
class UpdatedReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        Diag.log("update", "actualizado a ${BuildConfig.VERSION_NAME}")
        try {
            context.startActivity(
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            )
        } catch (e: Exception) {
        }
    }
}

/** Recibe la respuesta del instalador de Android. */
class InstallReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val msg = Updater.onInstallResult(context, intent) ?: return
        android.widget.Toast.makeText(context, msg, android.widget.Toast.LENGTH_LONG).show()
    }
}

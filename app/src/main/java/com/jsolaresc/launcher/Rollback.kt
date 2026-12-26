package com.jsolaresc.launcher

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import java.io.File

/**
 * Volver a la versión anterior. Android no deja instalar un número de versión más bajo, así que
 * GitHub publica con cada versión la anterior compilada con el mismo número que la nueva.
 * Se guarda al actualizar: para volver no hace falta internet. Los ajustes no se tocan.
 */
object Rollback {
    private fun dir(ctx: Context) = File(ctx.filesDir, "anterior").apply { mkdirs() }
    private fun apk(ctx: Context, code: Int) = File(dir(ctx), "$code.apk")

    @Suppress("DEPRECATION")
    fun nameOf(ctx: Context, f: File): String? = try {
        ctx.packageManager.getPackageArchiveInfo(f.path, 0)?.versionName
    } catch (e: Exception) {
        null
    }

    /** Antes de instalar la versión [code]: guarda la que sirve para volver desde ella. */
    fun keep(ctx: Context, code: Int, file: File?, name: String?) {
        if (file == null || name == null) return
        // La de la versión instalada queda hasta que la nueva arranque bien.
        dir(ctx).listFiles()?.filter { it.name != "${BuildConfig.VERSION_CODE}.apk" }?.forEach { it.delete() }
        file.copyTo(apk(ctx, code), overwrite = true)
        Diag.log("update", "guardada la $name para poder volver")
    }

    /** Versión a la que se puede volver sin internet, o null. */
    fun available(ctx: Context): String? {
        val f = apk(ctx, BuildConfig.VERSION_CODE)
        return if (f.exists()) nameOf(ctx, f)?.takeIf { it != BuildConfig.VERSION_NAME } else null
    }

    /** Instala la anterior (la baja si no está guardada). [status] llega en el hilo principal. */
    fun run(ctx: Context, status: (String) -> Unit) {
        val app = ctx.applicationContext
        val main = Handler(Looper.getMainLooper())
        Thread {
            val msg = try {
                val f = apk(app, BuildConfig.VERSION_CODE).takeIf { it.exists() }
                    ?: Updater.downloadPrevious(app).also { keep(app, BuildConfig.VERSION_CODE, it, nameOf(app, it)) }
                val name = nameOf(app, f) ?: throw Exception("el archivo guardado está dañado")
                if (name == BuildConfig.VERSION_NAME) app.getString(R.string.rollback_already, name)
                else {
                    Updater.install(app, f)
                    app.getString(R.string.update_installing, name)
                }
            } catch (e: Exception) {
                Diag.log("update", "volver: ${e.message}")
                app.getString(R.string.rollback_failed, e.message ?: e.javaClass.simpleName)
            }
            main.post { status(msg) }
        }.start()
    }
}

/** Cuenta los cierres apenas abierto: con 3 seguidos se ofrece volver a la versión anterior. */
object Rescue {
    private const val SOON = 60_000L
    private const val LIMIT = 3
    private val startedAt = SystemClock.elapsedRealtime()

    private fun p(ctx: Context) = ctx.getSharedPreferences("rescate", Context.MODE_PRIVATE)

    fun onCrash(ctx: Context) {
        if (SystemClock.elapsedRealtime() - startedAt > SOON) return
        val sp = p(ctx)
        val same = sp.getString("version", null) == BuildConfig.VERSION_NAME
        // commit: el proceso se está cerrando.
        sp.edit().putString("version", BuildConfig.VERSION_NAME).putInt("n", (if (same) sp.getInt("n", 0) else 0) + 1).commit()
    }

    fun needed(ctx: Context): Boolean =
        p(ctx).getString("version", null) == BuildConfig.VERSION_NAME && p(ctx).getInt("n", 0) >= LIMIT

    fun reset(ctx: Context) = p(ctx).edit().clear().commit()

    /** Si aguantó un minuto abierto, anda bien. */
    fun watch(ctx: Context) {
        val app = ctx.applicationContext
        Handler(Looper.getMainLooper()).postDelayed({ if (p(app).contains("n")) reset(app) }, SOON)
    }
}

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Diag.installCrashLog(this)
    }
}

/** Pantalla mínima, sin mapa ni música, para cuando el launcher no logra abrir. */
class RescueActivity : Activity() {
    /** Con el diseño elegido; si justo eso es lo que falla, con el de siempre. */
    override fun attachBaseContext(base: Context) =
        super.attachBaseContext(try { Theme.wrap(base) } catch (e: Exception) { base })

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val d = resources.displayMetrics.density
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.bg_ground)
            setPadding((40 * d).toInt(), 0, (40 * d).toInt(), 0)
        }
        fun text(s: String, size: Float) = TextView(this).apply {
            text = s
            textSize = size
            gravity = Gravity.CENTER
            setTextColor(getColor(R.color.text))
            setPadding(0, (6 * d).toInt(), 0, (6 * d).toInt())
        }.also { root.addView(it) }
        if (Prefs.style(this) == Prefs.STYLE_MERCEDES) root.addView(android.widget.ImageView(this).apply {
            setImageResource(R.drawable.wordmark)
            contentDescription = "Mercedes-Benz"
        }, LinearLayout.LayoutParams((150 * d).toInt(), (18 * d).toInt()).apply { bottomMargin = (18 * d).toInt() })
        text(getString(R.string.rescue_title), 20f)
        val status = text(getString(R.string.rescue_text, BuildConfig.VERSION_NAME), 13f)
        fun button(s: String, main: Boolean = false, action: () -> Unit) = TextView(this).apply {
            text = s
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(getColor(if (main) R.color.on_accent else R.color.text))
            setBackgroundResource(if (main) R.drawable.bg_button_accent else R.drawable.bg_button_plain)
            setOnClickListener { action() }
        }.also {
            root.addView(it, LinearLayout.LayoutParams((340 * d).toInt(), (44 * d).toInt()).apply { topMargin = (10 * d).toInt() })
        }
        val prev = Rollback.available(this)
        button(if (prev != null) getString(R.string.rollback_to, prev) else getString(R.string.rollback), true) {
            status.text = getString(R.string.update_checking)
            Rollback.run(this) { status.text = it }
        }
        button(getString(R.string.update_check)) { Updater.run(this) { status.text = it } }
        button(getString(R.string.rescue_open)) {
            Rescue.reset(this)
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            finish()
        }
        setContentView(root)
    }
}

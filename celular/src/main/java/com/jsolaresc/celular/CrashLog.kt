package com.jsolaresc.celular

import android.content.Context
import java.io.File

/** Si la app se cierra por un error, guarda el detalle para mostrarlo al abrirla (y pasármelo). */
object CrashLog {
    private fun file(ctx: Context) = File(ctx.filesDir, "ultimo-error.txt")

    fun install(ctx: Context) {
        val app = ctx.applicationContext
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        if (prev is Handler) return
        Thread.setDefaultUncaughtExceptionHandler(Handler(app, prev))
    }

    private class Handler(val app: Context, val prev: Thread.UncaughtExceptionHandler?) : Thread.UncaughtExceptionHandler {
        override fun uncaughtException(t: Thread, e: Throwable) {
            try {
                file(app).writeText(java.util.Date().toString() + "\n" + android.util.Log.getStackTraceString(e).take(4000))
            } catch (x: Exception) {
            }
            prev?.uncaughtException(t, e)
        }
    }

    fun read(ctx: Context): String? = file(ctx).takeIf { it.exists() }?.readText()
    fun clear(ctx: Context) = file(ctx).delete()
}

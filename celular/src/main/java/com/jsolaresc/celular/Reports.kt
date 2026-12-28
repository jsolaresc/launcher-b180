package com.jsolaresc.celular

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.format.DateUtils
import android.util.Base64
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.GZIPInputStream

/** Reportes del estéreo que llegan por Bluetooth, sin pendrive. Quedan los últimos 10. */
object Reports {
    private var id = 0L
    private var parts: Array<String?> = emptyArray()

    /** Se tocó "Pedir" y todavía no llegó. */
    @Volatile var askedAt = 0L
        private set

    fun dir(ctx: Context) = FilesProvider.folder(ctx, FilesProvider.REPORTS)
    fun all(ctx: Context) = dir(ctx).listFiles()?.sortedByDescending { it.lastModified() } ?: emptyList()
    fun isCut(f: File) = f.name.contains("corte")

    fun ask() {
        askedAt = System.currentTimeMillis()
        Link.send(JSONObject().put("t", "report_get"))
        Link.refresh()
    }

    fun onPart(ctx: Context, m: JSONObject) {
        val n = m.getInt("n")
        if (n !in 1..500) return
        if (m.getLong("id") != id || parts.size != n) {
            id = m.getLong("id")
            parts = arrayOfNulls(n)
        }
        parts[m.getInt("i")] = m.getString("d")
        if (parts.any { it == null }) return
        val data = parts.joinToString("")
        parts = emptyArray()
        val text = GZIPInputStream(ByteArrayInputStream(Base64.decode(data, Base64.DEFAULT))).use { it.readBytes() }
        val cut = m.optString("why") == "corte"
        val name = (if (cut) "reporte-corte-" else "reporte-") + SimpleDateFormat("yyyy-MM-dd-HHmm", Locale.US).format(Date(id)) + ".txt"
        val f = File(dir(ctx), name)
        val again = f.exists()
        f.writeBytes(text)
        Link.send(JSONObject().put("t", "report_ok").put("id", id))
        all(ctx).drop(10).forEach { it.delete() }
        askedAt = 0
        Link.refresh()
        if (cut && !again) notify(ctx, f)
    }

    fun shareIntent(ctx: Context, f: File): Intent {
        val uri = FilesProvider.uri(ctx, FilesProvider.REPORTS, f.name)
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = ClipData.newRawUri(f.name, uri)
        return Intent.createChooser(send, "Compartir reporte").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    private fun notify(ctx: Context, f: File) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("reportes", "Reportes del estéreo", NotificationManager.IMPORTANCE_DEFAULT))
        val pi = PendingIntent.getActivity(ctx, 10, Intent(ctx, ReportsActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        nm.notify(
            10, Notification.Builder(ctx, "reportes").setSmallIcon(R.drawable.ic_estrella)
                .setContentTitle("Se cortó la música en el auto")
                .setContentText("El estéreo guardó un reporte. Tocá para compartirlo.")
                .setContentIntent(pi).setAutoCancel(true).build()
        )
    }
}

class ReportsActivity : Page() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setup("Reportes")
    }

    override fun render() {
        body.removeAllViews()
        val waiting = System.currentTimeMillis() - Reports.askedAt < 60_000
        when {
            !Link.connected -> note("Para pedir uno nuevo, conectá el celular al auto.")
            waiting -> note("Esperando el reporte del estéreo…")
            else -> button("Pedir reporte al estéreo", true) { Reports.ask() }
        }
        val all = Reports.all(this)
        if (all.isEmpty()) note("Todavía no hay reportes. Si la música se corta, el estéreo manda uno solo.")
        for (f in all) row(
            if (Reports.isCut(f)) "Corte de música" else "Reporte pedido",
            DateUtils.formatDateTime(this, f.lastModified(), DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME) + " · ${f.length() / 1024 + 1} KB",
            "Compartir"
        ) { startActivity(Reports.shareIntent(this, f)) }
    }
}

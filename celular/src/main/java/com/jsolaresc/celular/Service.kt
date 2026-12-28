package com.jsolaresc.celular

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.util.Locale

/**
 * Service del auto. Los km los cuenta el estéreo; acá se ven, se editan y se avisa cuando falta
 * poco. Lo editado sin conexión queda guardado y se manda al conectar, hasta que el estéreo confirme.
 */
object Service {
    class Stats(val total: Double, val since: Double, val every: Double, val day: Double, val pending: Boolean, val stereoKnows: Boolean) {
        val left get() = every - since
        val progress get() = (since / every * 1000).toInt().coerceIn(0, 1000)
    }

    /** Desde acá se avisa y «Hice el service» pasa a la vista. */
    const val SOON = 1000
    private const val FAR = 1_000_000

    private fun p(ctx: Context) = ctx.getSharedPreferences("service", Context.MODE_PRIVATE)

    /** null: el estéreo todavía no mandó nada. */
    fun read(ctx: Context): Stats? {
        val j = try { JSONObject(Store(ctx).carStats ?: return null) } catch (e: Exception) { return null }
        val total = j.optDouble("total", 0.0)
        val sp = p(ctx)
        val pending = sp.contains("id")
        return Stats(
            total,
            if (pending) total - sp.getFloat("at", 0f) else j.optDouble("since", 0.0),
            if (pending) sp.getInt("every", 10_000).toDouble() else j.optDouble("every", 10_000.0).coerceAtLeast(1.0),
            j.optDouble("day", 0.0), pending, j.has("ack")
        )
    }

    /** Cada cuántos km es y cuánto falta. */
    fun edit(ctx: Context, every: Int, left: Double) {
        val s = read(ctx) ?: return
        p(ctx).edit().putLong("id", System.currentTimeMillis()).putInt("every", every)
            .putFloat("at", (s.total - (every - left)).toFloat())
            .putInt("told", level(left)).apply() // lo acaba de ver: no hace falta avisarle
        push(ctx)
        CarWidget.update(ctx)
        Link.refresh()
    }

    fun done(ctx: Context) {
        val s = read(ctx) ?: return
        edit(ctx, s.every.toInt(), s.every)
    }

    fun push(ctx: Context) {
        val sp = p(ctx)
        if (!Link.connected || !sp.contains("id")) return
        Link.send(JSONObject().put("t", "service_set").put("id", sp.getLong("id", 0L)).put("every", sp.getInt("every", 10_000)).put("at", sp.getFloat("at", 0f).toDouble()))
    }

    private fun level(left: Double) = when {
        left <= 0 -> 0
        left <= 500 -> 500
        left <= SOON -> SOON
        else -> FAR
    }

    /** Llegaron los km del auto. */
    fun onCar(ctx: Context, j: JSONObject) {
        val sp = p(ctx)
        if (sp.contains("id") && j.optLong("ack", 0L) == sp.getLong("id", 0L)) sp.edit().remove("id").remove("every").remove("at").apply()
        val s = read(ctx) ?: return
        val now = level(s.left)
        val told = sp.getInt("told", FAR)
        if (now == told) return
        sp.edit().putInt("told", now).apply()
        if (now < told) notify(ctx, s)
    }

    /** Un aviso a los 1.000 km, otro a los 500 y otro al llegar. */
    private fun notify(ctx: Context, s: Stats) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("service", "Service", NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(ctx, 12, Intent(ctx, ServiceActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        try {
            nm.notify(
                12, Notification.Builder(ctx, "service").setSmallIcon(R.drawable.ic_estrella)
                    .setContentTitle(if (s.left > 0) "Faltan ${km(s.left)} para el service" else "Toca hacer el service")
                    .setContentText("${km(s.since)} desde el último")
                    .setContentIntent(open).setAutoCancel(true).build()
            )
        } catch (e: SecurityException) {
        }
    }

    fun km(v: Double) = String.format(Locale("es", "AR"), "%,.0f km", v)

    fun confirm(ctx: Context, after: () -> Unit = {}) {
        val s = read(ctx) ?: return
        Ui.dialog(ctx).setTitle("¿Hiciste el service?")
            .setMessage("El contador vuelve a ${km(s.every)}.")
            .setPositiveButton("Sí") { _, _ -> done(ctx); after() }
            .setNegativeButton("Cancelar", null).show()
    }
}

/** Editar el service: cuánto falta y cada cuánto es. */
class ServiceActivity : Page() {
    private lateinit var label: TextView
    private lateinit var big: TextView
    private lateinit var bar: ProgressBar
    private lateinit var state: TextView
    private var left: EditText? = null
    private var every: EditText? = null
    private var dirty = false
    private var filling = false
    private var leftTyped = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setup("Service")
        label = note("")
        if (Service.read(this) == null) {
            label.text = "Conectá el celular al auto una vez para traer los km."
            return
        }
        big = TextView(this).apply {
            textSize = 48f
            includeFontPadding = false
            typeface = android.graphics.Typeface.create("sans-serif-thin", android.graphics.Typeface.NORMAL)
            setTextColor(getColor(R.color.text))
        }
        body.addView(big)
        bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            progressBackgroundTintList = getColorStateList(R.color.line)
        }
        body.addView(bar, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(10) })
        state = note("")
        left = field("Faltan")
        every = field("Cada")
        button("Guardar", true) { save() }
        button("Hice el service") { Service.confirm(this) { dirty = false; render() } }
        note("Te avisa cuando faltan 1.000 y 500 km.").apply { setPadding(0, px(18), 0, 0) }
    }

    private fun field(name: String): EditText {
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; minimumHeight = px(56) }
        row.addView(TextView(this).apply { text = name; textSize = 16f; setTextColor(getColor(R.color.text)) }, LinearLayout.LayoutParams(0, -2, 1f))
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            textSize = 20f
            gravity = Gravity.END
            contentDescription = "$name, en kilómetros"
            imeOptions = EditorInfo.IME_ACTION_DONE
            filters = arrayOf(android.text.InputFilter.LengthFilter(5))
            setSelectAllOnFocus(true)
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) { if (!filling) typed(name) }
                override fun afterTextChanged(s: android.text.Editable?) {}
            })
        }
        row.addView(input, LinearLayout.LayoutParams(px(110), -2))
        row.addView(TextView(this).apply { text = "km"; textSize = 16f; setTextColor(getColor(R.color.muted)); setPadding(px(8), 0, 0, 0) })
        body.addView(row)
        return input
    }

    /** Si solo se cambia cada cuánto es, los km hechos son los mismos: se corre lo que falta. */
    private fun typed(name: String) {
        dirty = true
        if (name == "Faltan") leftTyped = true
        if (leftTyped) return
        val e = every?.text.toString().toIntOrNull() ?: return
        val s = Service.read(this) ?: return
        filling = true
        left?.setText(Math.round(e - s.since).coerceAtLeast(0).toString())
        filling = false
    }

    private fun save() {
        val l = left?.text.toString().toIntOrNull()
        val e = every?.text.toString().toIntOrNull()
        if (e == null || e !in 1_000..50_000) return error(every, "Entre 1.000 y 50.000")
        if (l == null || l > e) return error(left, "Hasta ${Service.km(e.toDouble())}")
        // Sin tocar los campos no se cambia nada (se perderían los metros, o lo que está pasado).
        if (dirty) Service.edit(this, e, if (leftTyped) l.toDouble() else e - (Service.read(this)?.since ?: 0.0))
        dirty = false
        Toast.makeText(this, "Guardado", Toast.LENGTH_SHORT).show()
        finish()
    }

    private fun error(f: EditText?, s: String) {
        f?.error = s
        f?.requestFocus()
    }

    override fun render() {
        val s = Service.read(this) ?: return
        if (left == null) return recreate()
        label.text = if (s.left > 0) "Faltan" else "Pasado por"
        big.text = Service.km(Math.abs(s.left))
        bar.progress = s.progress
        bar.progressTintList = android.content.res.ColorStateList.valueOf(getColor(if (s.left > Service.SOON) R.color.accent else R.color.warn))
        state.text = "${Service.km(s.since.coerceAtLeast(0.0))} desde el último" + when {
            !s.pending -> ""
            Link.connected && !s.stereoKnows -> "\nActualizá el estéreo para que tome el cambio."
            else -> "\nEl cambio pasa al estéreo al conectar."
        }
        if (dirty) return
        filling = true
        left?.setText(Math.round(s.left).coerceAtLeast(0).toString())
        every?.setText(s.every.toInt().toString())
        filling = false
    }
}

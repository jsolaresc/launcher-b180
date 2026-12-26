package com.jsolaresc.celular

import android.app.ActivityOptions
import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.os.Build
import android.service.notification.StatusBarNotification
import org.json.JSONObject

/**
 * Llamadas para la tarjeta del estéreo. Sale todo de la notificación de la llamada (teléfono,
 * WhatsApp…), con el acceso a notificaciones que ya está dado: no pide permiso de teléfono.
 */
object Calls {
    private var key: String? = null
    private var keyPackage: String? = null
    private var endedAt = 0L
    private var answer: PendingIntent? = null
    private var end: PendingIntent? = null
    private var last: JSONObject? = null

    private val ANSWER = Regex("atender|contestar|responder|aceptar|answer|accept", RegexOption.IGNORE_CASE)
    private val END = Regex("rechazar|declinar|ignorar|colgar|cortar|finalizar|terminar|decline|reject|hang|end", RegexOption.IGNORE_CASE)

    fun posted(ctx: Context, sbn: StatusBarNotification) {
        val n = sbn.notification
        val e = n.extras
        // Al atender, algunos teléfonos reescriben la notificación sin la categoría de llamada.
        val follows = sbn.packageName == keyPackage && (key != null || System.currentTimeMillis() - endedAt < 5_000) && n.flags and Notification.FLAG_ONGOING_EVENT != 0
        if (n.category != Notification.CATEGORY_CALL && !follows) return
        fun intent(name: String): PendingIntent? = @Suppress("DEPRECATION") e.getParcelable(name)
        fun action(re: Regex) = n.actions?.firstOrNull { re.containsMatchIn(it.title?.toString().orEmpty()) }?.actionIntent
        val ans = intent("android.answerIntent") ?: action(ANSWER)
        val stop = intent("android.declineIntent") ?: intent("android.hangUpIntent") ?: action(END)
        // 1 = entrante, 2 = en curso, 3 = filtrando. Sin ese dato: suena si se puede atender.
        val ringing = when (e.getInt("android.callType", 0)) { 1, 3 -> true; 2 -> false; else -> ans != null }
        val label = try {
            ctx.packageManager.run { getApplicationLabel(getApplicationInfo(sbn.packageName, 0)).toString() }
        } catch (x: Exception) { "" }
        key = sbn.key
        keyPackage = sbn.packageName
        answer = ans
        end = stop
        val m = JSONObject().put("t", "call").put("state", if (ringing) "ringing" else "active")
            .put("name", e.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()).put("app", label)
            .put("answer", ans != null).put("end", stop != null)
        // La notificación se reescribe a cada segundo con la duración.
        if (m.toString() == last?.toString()) return
        last = m
        Link.send(m)
    }

    fun removed(sbn: StatusBarNotification) {
        if (sbn.key != key) return
        endedAt = System.currentTimeMillis()
        key = null; answer = null; end = null; last = null
        Link.send(JSONObject().put("t", "call").put("state", "end"))
    }

    /** El estéreo se conectó con una llamada en curso. */
    fun resend() {
        last?.let { Link.send(it) }
    }

    /** Botón tocado en el estéreo. */
    fun act(ctx: Context, what: String) {
        val pi = (if (what == "answer") answer else end) ?: return
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                val o = ActivityOptions.makeBasic()
                o.setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
                pi.send(ctx, 0, null, null, null, null, o.toBundle())
            } else pi.send()
        } catch (e: Exception) {
        }
    }
}

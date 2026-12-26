package com.jsolaresc.celular

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.text.format.DateUtils
import android.view.View
import android.widget.RemoteViews
import org.json.JSONObject

/** Widget: dónde está el auto y cuánto falta para el service. */
class CarWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = update(context)

    companion object {
        fun update(ctx: Context) {
            val m = AppWidgetManager.getInstance(ctx) ?: return
            val me = ComponentName(ctx, CarWidget::class.java)
            if (m.getAppWidgetIds(me).isEmpty()) return
            m.updateAppWidget(me, views(ctx))
        }

        internal fun views(ctx: Context): RemoteViews {
            val s = Store(ctx)
            val v = RemoteViews(ctx.packageName, R.layout.widget_car)
            val parked = s.parkAt != 0L && !Link.connected
            v.setTextViewText(
                R.id.w_where, when {
                    Link.connected -> "En uso"
                    !parked -> "Todavía sin ubicación"
                    else -> s.parkAddress ?: "Ubicación guardada"
                }
            )
            val day = if (DateUtils.isToday(s.parkAt)) 0 else DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH or DateUtils.FORMAT_NO_YEAR
            v.setTextViewText(
                R.id.w_when, if (!parked) "" else
                    listOfNotNull("Estacionado " + DateUtils.formatDateTime(ctx, s.parkAt, DateUtils.FORMAT_SHOW_TIME or day), ParkExtras.note(ctx)).joinToString(" · ")
            )
            v.setViewVisibility(R.id.w_when, if (parked) View.VISIBLE else View.GONE)
            val j = s.carStats?.let { try { JSONObject(it) } catch (e: Exception) { null } }
            v.setViewVisibility(R.id.w_service, if (j == null) View.GONE else View.VISIBLE)
            if (j != null) {
                val left = j.optDouble("every", 10000.0) - j.optDouble("since", 0.0)
                v.setTextViewText(R.id.w_service, if (left > 0) String.format(java.util.Locale("es", "AR"), "Service en %,.0f km", left) else "Toca service")
            }
            val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            v.setOnClickPendingIntent(R.id.w_root, PendingIntent.getActivity(ctx, 30, Intent(ctx, MainActivity::class.java), flags))
            v.setViewVisibility(R.id.w_go, if (parked) View.VISIBLE else View.GONE)
            if (parked) v.setOnClickPendingIntent(R.id.w_go, PendingIntent.getActivity(ctx, 31, Parking.walkIntent(s.parkLat, s.parkLon), flags))
            return v
        }
    }
}

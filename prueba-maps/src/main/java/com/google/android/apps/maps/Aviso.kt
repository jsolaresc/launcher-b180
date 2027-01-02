package com.google.android.apps.maps

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Pone la indicación (extras titulo y texto) o, sin extras, la saca: como al terminar de navegar. */
class Aviso : BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        val title = i.getStringExtra("titulo") ?: return nm.cancel(1)
        nm.createNotificationChannel(NotificationChannel("nav", "Navegación", NotificationManager.IMPORTANCE_LOW))
        nm.notify(1, Notification.Builder(ctx, "nav").setSmallIcon(android.R.drawable.ic_menu_directions)
            .setContentTitle(title).setContentText(i.getStringExtra("texto")).setSubText("12 min · 4,2 km · 18:40")
            .setCategory(Notification.CATEGORY_NAVIGATION).setOngoing(true).build())
    }
}

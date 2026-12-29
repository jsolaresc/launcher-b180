package com.jsolaresc.auto

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.andrerinas.openheadunit.App
import com.andrerinas.openheadunit.aap.AapService
import com.andrerinas.openheadunit.utils.Settings

/** El launcher avisa cuando pasa a día o a noche. Sin Android Auto abierto solo queda anotado. */
class NightReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (!intent.hasExtra(ConectarActivity.EXTRA_NIGHT)) return
        set(ctx, intent.getBooleanExtra(ConectarActivity.EXTRA_NIGHT, true))
    }

    companion object {
        fun set(ctx: Context, night: Boolean) {
            val component = App.provide(ctx)
            val mode = if (night) Settings.NightMode.NIGHT else Settings.NightMode.DAY
            if (component.settings.nightMode == mode) return
            component.settings.nightMode = mode
            if (component.commManager.isConnected) {
                ctx.startService(Intent(ctx, AapService::class.java).setAction(AapService.ACTION_REQUEST_NIGHT_MODE_UPDATE))
            }
        }
    }
}

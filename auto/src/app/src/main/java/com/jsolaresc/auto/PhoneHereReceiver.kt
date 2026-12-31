package com.jsolaresc.auto

import android.bluetooth.BluetoothAdapter
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import com.andrerinas.openheadunit.App
import com.andrerinas.openheadunit.aap.AapService
import com.andrerinas.openheadunit.connection.ConnectionStage
import com.andrerinas.openheadunit.connection.ConnectionStageTracker
import com.andrerinas.openheadunit.utils.AppLog

/**
 * El launcher avisa que el celular se conectó por Bluetooth: se lo llama igual que al tocar Android Auto,
 * pero sin pantalla. Cuando conecta, Android Auto se abre solo. Se apaga con «Iniciar al arrancar».
 */
class PhoneHereReceiver : BroadcastReceiver() {
    @Suppress("DEPRECATION")
    override fun onReceive(ctx: Context, intent: Intent) {
        val app = ctx.applicationContext
        val mac = intent.getStringExtra(ConectarActivity.EXTRA_MAC)
        if (mac == null || !BluetoothAdapter.checkBluetoothAddress(mac)) return
        if (!App.provide(app).settings.autoStartOnBoot || busy(app)) return
        val wifi = app.getSystemService(Context.WIFI_SERVICE) as WifiManager
        val wait = if (wifi.isWifiEnabled) 0L else 4_000L
        try {
            if (wait > 0) wifi.isWifiEnabled = true
        } catch (e: SecurityException) {
            AppLog.w("Conectar: no se pudo prender el Wi-Fi: ${e.message}")
        }
        val pending = goAsync()
        Handler(Looper.getMainLooper()).postDelayed({
            try {
                if (!busy(app)) {
                    AppLog.i("Conectar: llegó el celular, se lo llama sin abrir la pantalla")
                    ContextCompat.startForegroundService(
                        app, Intent(app, AapService::class.java).setAction(AapService.ACTION_NATIVE_AA_POKE)
                            .putExtra(AapService.EXTRA_MAC, mac).putExtra(AapService.EXTRA_EXPLICIT_PICK, true)
                    )
                }
            } catch (e: Exception) {
                AppLog.w("Conectar: no se pudo llamar al celular: ${e.message}")
            } finally {
                pending.finish()
            }
        }, wait)
    }

    /** Ya está conectado o el celular ya contestó: llamarlo de nuevo lo cortaría. */
    private fun busy(ctx: Context): Boolean =
        App.provide(ctx).commManager.isBusy ||
            (ConnectionStageTracker.stage.value?.rank ?: 0) >= ConnectionStage.PHONE_ANSWERED.rank
}

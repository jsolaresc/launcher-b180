package com.jsolaresc.launcher

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.widget.Toast

/**
 * Accesos del dock. Cada botón abre la app guardada para ese lugar.
 * Si todavía no hay ninguna (radio, música BT, teléfono), abre el selector
 * para elegirla. Mantener apretado un botón permite cambiarla.
 */
object Dock {
    const val MAPS = "maps"
    // Claves nuevas: las de la 0.1.x guardaban la app "Bluetooth" genérica.
    const val MUSIC = "music_bt"
    const val PHONE = "phone"
    const val RADIO = "radio_ts"
    const val SETTINGS = "settings"
    const val AUTO = "auto"

    /** Nuestro Android Auto (carpeta auto/ del repo). */
    const val OWN_AUTO = "com.jsolaresc.auto"

    /** Android Auto: el nuestro primero; si no está, Open Headunit o Headunit Reloaded (paga o de prueba). */
    private val AUTO_PACKAGES = listOf(OWN_AUTO, "com.andrerinas.headunitrevived", "gb.xxy.hr", "gb.xxy.trial")

    private const val PREFS = "dock"
    private const val MAPS_PACKAGE = "com.google.android.apps.maps"

    /** Nombre del navegador que abre el dock (para los textos). */
    fun navigatorName(ctx: Context): String = when {
        saved(ctx, MAPS) != null -> saved(ctx, MAPS)!!.let { c ->
            try {
                ctx.packageManager.getApplicationLabel(ctx.packageManager.getApplicationInfo(c.packageName, 0)).toString()
            } catch (e: Exception) {
                "Maps"
            }
        }
        NavLaunch.osmand(ctx) != null -> "OsmAnd"
        else -> "Google Maps"
    }

    private fun installed(ctx: Context, pkg: String) = try {
        ctx.packageManager.getPackageInfo(pkg, 0)
        true
    } catch (e: Exception) {
        false
    }

    // Pantallas del fabricante (com.ts.MainUI), confirmadas en su APK.
    private const val TS_PACKAGE = "com.ts.MainUI"
    val BT_MUSIC = ComponentName(TS_PACKAGE, "com.ts.bt.BtMusicActivity")
    private val RADIO_SCREEN = ComponentName(TS_PACKAGE, "com.ts.main.radio.RadioMainActivity")

    fun saved(ctx: Context, key: String): ComponentName? =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(key, null)
            ?.let { ComponentName.unflattenFromString(it) }

    /** La app de Android Auto que se abriría (la elegida o Open Headunit / Headunit Reloaded), o null. */
    fun autoIntent(ctx: Context): Intent? {
        preferOwnAuto(ctx)
        val intent = saved(ctx, AUTO)?.let { c ->
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setComponent(c)
        } ?: defaultIntent(ctx, AUTO)
        // Al nuestro se le dice qué celular es (el que ya está vinculado) y si es de día o de noche.
        if (intent != null && (intent.component?.packageName ?: intent.`package`) == OWN_AUTO) {
            PhoneLink.address(ctx)?.let { intent.putExtra("mac", it) }
            intent.putExtra("noche", Theme.isNight(ctx))
        }
        return intent
    }

    /** La primera vez que aparece el nuestro, reemplaza al elegido antes. Después se respeta lo que se elija. */
    private fun preferOwnAuto(ctx: Context) {
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (p.getBoolean("own_auto_seen", false) || !installed(ctx, OWN_AUTO)) return
        p.edit().remove(AUTO).putBoolean("own_auto_seen", true).apply()
    }

    /** Cambió a día o a noche: que Android Auto cambie también. */
    fun tellAutoNight(ctx: Context, night: Boolean) {
        ctx.sendBroadcast(Intent("$OWN_AUTO.NOCHE").setPackage(OWN_AUTO).putExtra("noche", night))
    }

    /** Recién prendido: que nuestro Android Auto deje listo el Wi-Fi y espere al celular, sin pantalla. */
    fun prepareAuto(ctx: Context): Boolean {
        if (!installed(ctx, OWN_AUTO)) return false
        ctx.sendBroadcast(Intent("$OWN_AUTO.PREPARAR").setPackage(OWN_AUTO).addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES))
        return true
    }

    /** Llegó el celular: que nuestro Android Auto lo llame sin abrir la pantalla. */
    fun tellAutoPhone(ctx: Context): Boolean {
        val mac = PhoneLink.address(ctx) ?: return false
        if (!installed(ctx, OWN_AUTO)) return false
        ctx.sendBroadcast(
            Intent("$OWN_AUTO.CELULAR").setPackage(OWN_AUTO).putExtra("mac", mac).addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES)
        )
        return true
    }

    fun save(ctx: Context, key: String, component: ComponentName) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(key, component.flattenToString())
            .apply()
    }

    private fun defaultIntent(ctx: Context, key: String): Intent? = when (key) {
        MAPS -> NavLaunch.osmand(ctx)?.let { ctx.packageManager.getLaunchIntentForPackage(it) }
            ?: ctx.packageManager.getLaunchIntentForPackage(MAPS_PACKAGE)
        SETTINGS -> Intent(Settings.ACTION_SETTINGS)
        AUTO -> AUTO_PACKAGES.firstNotNullOfOrNull { ctx.packageManager.getLaunchIntentForPackage(it) }
        MUSIC -> Intent(Intent.ACTION_MAIN).setComponent(BT_MUSIC)
        RADIO -> Intent(Intent.ACTION_MAIN).setComponent(RADIO_SCREEN)
        else -> null
    }

    fun open(activity: Activity, key: String, label: String) {
        val component = saved(activity, key)
        val intent = if (key == AUTO) {
            autoIntent(activity)
        } else if (component != null) {
            Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER)
                .setComponent(component)
        } else {
            defaultIntent(activity, key)
        }

        if (intent == null) {
            pick(activity, key, label)
            return
        }

        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        try {
            activity.startActivity(intent)
            if ((intent.component?.packageName ?: intent.`package`) == OWN_AUTO) PhoneLink.sendAsync(org.json.JSONObject().put("t", "auto_open"))
        } catch (e: Exception) {
            Toast.makeText(activity, "No pude abrir $label. Elegí la app.", Toast.LENGTH_SHORT).show()
            pick(activity, key, label)
        }
    }

    fun pick(activity: Activity, key: String, label: String) {
        activity.startActivity(
            Intent(activity, AppsActivity::class.java)
                .putExtra(AppsActivity.EXTRA_PICK_KEY, key)
                .putExtra(AppsActivity.EXTRA_PICK_LABEL, label)
        )
    }
}

package com.jsolaresc.celular

import android.Manifest
import android.app.AppOpsManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.os.Process
import android.provider.Settings
import android.widget.Toast

/** Permisos y ajustes que necesita la app, con lo que Xiaomi bloquea aparte. */
object Checks {
    enum class State { OK, MISSING, UNKNOWN }

    class Item(val title: String, val why: String, val state: State, val intents: List<Intent>, val permissions: Array<String> = emptyArray())

    val xiaomi get() = Build.MANUFACTURER.lowercase() in setOf("xiaomi", "redmi", "poco")

    // Permisos propios de Xiaomi (no figuran en Android): se consultan por número.
    private const val OP_AUTOSTART = 10008
    private const val OP_SHOW_LOCKED = 10020
    private const val OP_BACKGROUND_START = 10021

    fun listenerEnabled(ctx: Context) = Settings.Secure.getString(ctx.contentResolver, "enabled_notification_listeners").orEmpty()
        .contains(ComponentName(ctx, MapsListener::class.java).flattenToString())

    private fun xiaomiOp(ctx: Context, op: Int): State = try {
        val r = AppOpsManager::class.java.getMethod("checkOpNoThrow", Int::class.java, Int::class.java, String::class.java)
            .invoke(ctx.getSystemService(AppOpsManager::class.java), op, Process.myUid(), ctx.packageName) as Int
        if (r == AppOpsManager.MODE_ALLOWED) State.OK else State.MISSING
    } catch (e: Exception) {
        State.UNKNOWN
    }

    fun all(ctx: Context): List<Item> {
        val pkg = Uri.parse("package:${ctx.packageName}")
        val details = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkg)
        fun has(p: String) = ctx.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
        fun st(b: Boolean) = if (b) State.OK else State.MISSING
        val out = ArrayList<Item>()
        if (Build.VERSION.SDK_INT >= 31) out.add(
            Item("Bluetooth", "Conectarse con el estéreo.", st(has(Manifest.permission.BLUETOOTH_CONNECT)), listOf(details), arrayOf(Manifest.permission.BLUETOOTH_CONNECT))
        )
        val on = listenerEnabled(ctx)
        out.add(
            Item(
                "Acceso a notificaciones",
                if (on && !MapsListener.active) "Está dado, pero Android no lo enganchó: apagalo y prendelo." else "Indicaciones de Maps y llamadas en el estéreo.",
                st(on && MapsListener.active), listOf(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            )
        )
        out.add(
            Item(
                "Mostrar sobre otras apps", "Abrir Maps solo al tocar un destino en el estéreo.", st(Settings.canDrawOverlays(ctx)),
                listOf(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, pkg))
            )
        )
        out.add(Item("Ubicación", "Pasarle el GPS al estéreo.", st(has(Manifest.permission.ACCESS_FINE_LOCATION)), listOf(details), arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)))
        if (Build.VERSION.SDK_INT >= 29) out.add(
            Item(
                "Ubicación todo el tiempo", "Pasar el GPS con la app cerrada. Elegí «Permitir todo el tiempo».",
                st(has(Manifest.permission.ACCESS_BACKGROUND_LOCATION)), listOf(details),
                if (has(Manifest.permission.ACCESS_FINE_LOCATION)) arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION) else emptyArray()
            )
        )
        if (Build.VERSION.SDK_INT >= 33) out.add(
            Item("Notificaciones", "Ubicación del auto, estacionamiento y cortes de música.", st(has(Manifest.permission.POST_NOTIFICATIONS)), listOf(details), arrayOf(Manifest.permission.POST_NOTIFICATIONS))
        )
        out.add(
            Item(
                "Batería sin restricciones", "Que no se corte la conexión con la pantalla apagada.",
                st(ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName)),
                listOf(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, pkg), Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS), details)
            )
        )
        out.add(
            Item(
                "Instalar actualizaciones", "Que la app se actualice sola desde acá.", st(ctx.packageManager.canRequestPackageInstalls()),
                listOf(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, pkg), details)
            )
        )
        if (xiaomi) {
            val editor = listOf(
                Intent("miui.intent.action.APP_PERM_EDITOR").setClassName("com.miui.securitycenter", "com.miui.permcenter.permissions.PermissionsEditorActivity").putExtra("extra_pkgname", ctx.packageName),
                Intent("miui.intent.action.APP_PERM_EDITOR").putExtra("extra_pkgname", ctx.packageName), details
            )
            out.add(
                Item(
                    "Xiaomi: inicio automático", "Sin esto, Xiaomi no deja que la app se active sola al subir al auto.", xiaomiOp(ctx, OP_AUTOSTART),
                    listOf(Intent().setClassName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"), Intent("miui.intent.action.OP_AUTO_START"), details)
                )
            )
            out.add(Item("Xiaomi: abrir ventanas en segundo plano", "Sin esto, Maps no se abre al elegir un destino en el estéreo.", xiaomiOp(ctx, OP_BACKGROUND_START), editor))
            out.add(Item("Xiaomi: mostrar en pantalla de bloqueo", "Que Maps se abra con el celular bloqueado.", xiaomiOp(ctx, OP_SHOW_LOCKED), editor))
        }
        return out
    }

    fun missing(ctx: Context) = all(ctx).count { it.state == State.MISSING }
}

class ChecksActivity : Page() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setup("Permisos")
    }

    override fun render() {
        body.removeAllViews()
        val all = Checks.all(this).sortedBy { it.state == Checks.State.OK }
        val n = all.count { it.state == Checks.State.MISSING }
        note(if (n == 0) "No falta ninguno." else "Tocá cada uno para ir al ajuste. Al volver se actualiza.")
        for (i in all) row(
            i.title, i.why,
            when (i.state) { Checks.State.OK -> "✓"; Checks.State.MISSING -> "Activar"; Checks.State.UNKNOWN -> "Revisar" },
            if (i.state == Checks.State.OK) R.color.accent else R.color.chrome
        ) { open(i) }
    }

    private var asked = HashSet<String>()

    private fun open(i: Checks.Item) {
        // La primera vez, el cartel de Android; si ya se rechazó, Android no lo muestra más: a Ajustes.
        if (i.state != Checks.State.OK && i.permissions.isNotEmpty() && asked.add(i.title)) {
            requestPermissions(i.permissions, 1)
            return
        }
        for (intent in i.intents) try {
            startActivity(intent)
            return
        } catch (e: Exception) {
        }
        Toast.makeText(this, "No pude abrir ese ajuste", Toast.LENGTH_LONG).show()
    }
}

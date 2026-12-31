package com.jsolaresc.auto

import android.Manifest
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.hardware.usb.UsbManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.andrerinas.openheadunit.App
import com.andrerinas.openheadunit.aap.AapProjectionActivity
import com.andrerinas.openheadunit.aap.AapService
import com.andrerinas.openheadunit.connection.ConnectionStage
import com.andrerinas.openheadunit.connection.ConnectionStageTracker
import com.andrerinas.openheadunit.connection.usb.UsbDeviceCompat
import com.andrerinas.openheadunit.main.SettingsActivity
import com.andrerinas.openheadunit.utils.AppLog
import com.andrerinas.openheadunit.utils.AppPermissions
import com.andrerinas.openheadunit.utils.BluetoothHelper
import com.andrerinas.openheadunit.utils.Settings
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel

/**
 * Lo único que se ve entre tocar "Android Auto" en el launcher y tener Android Auto en pantalla.
 * Si ya está conectado, lo trae al frente. Si no, conecta solo (cable si hay, si no sin cable) y
 * cuenta en qué paso va. Si algo falla dice cuál fue el paso y qué hacer.
 *
 * Extras del launcher: [EXTRA_MAC] (celular vinculado) y [EXTRA_NIGHT] (colores).
 */
class ConectarActivity : Activity() {
    private enum class Screen { WORKING, FAILED, PICK }

    private val ui = Handler(Looper.getMainLooper())
    private lateinit var body: FrameLayout
    private var night = true
    private var screen: Screen? = null
    private var title: TextView? = null
    private var note: TextView? = null
    private var steps: Steps? = null

    private var target: String? = null
    private var byCable = false
    private var running = false
    private var startedAt = 0L
    private var best = 0
    private var askedPermissions = false
    private var inSettings = false
    /** El celular no respondió, pero se lo sigue esperando: puede estar por vincularse de nuevo. */
    private var listening = false

    private val scope = MainScope()
    private val wifiServer by lazy { WifiServer(App.provide(this).commManager, scope) }

    private val settings: Settings get() = App.provide(this).settings
    private val connected: Boolean get() = App.provide(this).commManager.isConnected

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        body = FrameLayout(this)
        setContentView(body)
        begin(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (running && !connected) return
        begin(intent)
    }

    private fun begin(intent: Intent) {
        night = intent.getBooleanExtra(EXTRA_NIGHT, night)
        val bg = if (night) Color.BLACK else 0xFFE9EBEE.toInt()
        body.setBackgroundColor(bg)
        window.statusBarColor = bg
        window.navigationBarColor = bg
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility =
            if (night) 0 else View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        if (Log.isLoggable("b180demo", Log.DEBUG)) return demo(intent)
        if (intent.hasExtra(EXTRA_NIGHT)) NightReceiver.set(this, night)
        if (connected) return showProjection()
        val mac = intent.getStringExtra(EXTRA_MAC)
        if (mac != null && BluetoothAdapter.checkBluetoothAddress(mac)) target = mac
        val missing = AppPermissions.missingNormalPermissions(this)
        if (missing.isNotEmpty() && !askedPermissions && Build.VERSION.SDK_INT >= 23) {
            askedPermissions = true
            showWorking()
            requestPermissions(missing.toTypedArray(), 1)
        } else connect()
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        connect()
    }

    override fun onStart() {
        super.onStart()
        if (inSettings) {
            inSettings = false
            ui.post(afterSettings)
        } else if (running) ui.post(tick)
    }

    /** Ajustes apaga la conexión mientras está abierto y no la vuelve a prender: al cerrarlo se arranca de cero. */
    private val afterSettings = object : Runnable {
        override fun run() {
            if (inSettings) return
            if (SettingsActivity.isForeground) { ui.postDelayed(this, 300); return }
            ui.postDelayed({ if (!inSettings && !running) begin(getIntent()) }, 1_500)
        }
    }

    private fun openSettings() {
        running = false
        inSettings = true
        wifiServer.stop()
        ui.removeCallbacks(tick)
        startActivity(Intent(this, SettingsActivity::class.java))
    }

    override fun onStop() {
        super.onStop()
        ui.removeCallbacks(tick)
        // Android Auto ya tapó esta pantalla: al salir se vuelve al launcher, no acá.
        if (connected) finish()
    }

    override fun onDestroy() {
        ui.removeCallbacksAndMessages(null)
        scope.cancel()
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (screen == Screen.PICK && target != null) connect() else cancel()
    }

    // --- Conexión ---

    private fun connect() {
        byCable = phoneOnCable()
        if (byCable) {
            start()
            service(AapService.ACTION_CHECK_USB) { putExtra(AapService.EXTRA_USER_REQUESTED, true) }
            return
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != 0) {
            return fail("Falta un permiso", "Sin el permiso de ubicación, Android no deja crear el Wi-Fi para el celular.")
        }
        val bt = BluetoothAdapter.getDefaultAdapter()
            ?: return fail("Sin Bluetooth", "Probá con el cable USB.")
        start()
        wakeRadios(bt, SystemClock.elapsedRealtime() + RADIO_WAIT_MS)
    }

    /** Prende Bluetooth y Wi-Fi si estaban apagados y recién ahí llama al celular. */
    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private fun wakeRadios(bt: BluetoothAdapter, limit: Long) {
        if (!running) return
        val wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        val ready = try {
            if (!bt.isEnabled) bt.enable()
            if (!wifi.isWifiEnabled) wifi.isWifiEnabled = true
            bt.isEnabled && wifi.isWifiEnabled
        } catch (e: SecurityException) {
            AppLog.w("Conectar: no se pudo prender Bluetooth o Wi-Fi: ${e.message}")
            true
        }
        if (!ready && SystemClock.elapsedRealtime() < limit) {
            ui.postDelayed({ wakeRadios(bt, limit) }, 500)
            return
        }
        val mac = target ?: knownPhone()
        if (mac == null) {
            running = false
            return pick()
        }
        target = mac
        callPhone(mac)
    }

    private fun callPhone(mac: String) {
        val bond = try { BluetoothAdapter.getDefaultAdapter()?.getRemoteDevice(mac)?.bondState } catch (e: Exception) { null }
        wifiServer.start()
        AppLog.i("Conectar: llamando al celular por Bluetooth (vínculo $bond; 12 es vinculado)")
        service(AapService.ACTION_NATIVE_AA_POKE) {
            putExtra(AapService.EXTRA_MAC, mac)
            putExtra(AapService.EXTRA_EXPLICIT_PICK, true)
        }
    }

    /** El último elegido, o el único celular posible. Si hay duda devuelve null y se pregunta. */
    private fun knownPhone(): String? {
        val phones = phones() ?: return null
        val saved = getSharedPreferences("b180", MODE_PRIVATE).getString("celular", null)
        return phones.offered.firstOrNull { it.address == saved }?.address
            ?: phones.connectedOffered.singleOrNull()?.address
            ?: phones.offered.singleOrNull()?.address
    }

    private fun phones(): BluetoothHelper.DriverCandidates? = try {
        BluetoothHelper.driverCandidates(this, settings.nativePhonesList, settings.nativeProvenPhones)
    } catch (e: Exception) {
        AppLog.w("Conectar: no se pudo leer la lista de celulares: ${e.message}")
        null
    }

    private fun phoneOnCable(): Boolean = try {
        (getSystemService(Context.USB_SERVICE) as UsbManager).deviceList.values
            .any { UsbDeviceCompat.isConnectable(this, it) }
    } catch (e: Exception) {
        false
    }

    private fun service(action: String, extras: Intent.() -> Unit = {}) {
        ContextCompat.startForegroundService(
            this, Intent(this, AapService::class.java).setAction(action).apply(extras)
        )
    }

    private fun showProjection() {
        startActivity(
            Intent(this, AapProjectionActivity::class.java)
                .putExtra(AapProjectionActivity.EXTRA_FOCUS, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        )
        finish()
    }

    private fun start() {
        running = true
        listening = false
        ui.removeCallbacks(stopListening)
        best = 0
        PhoneAnswer.clear()
        startedAt = SystemClock.elapsedRealtime()
        showWorking()
        ui.removeCallbacks(tick)
        ui.post(tick)
    }

    private fun cancel() {
        val wasRunning = running || listening
        wifiServer.stop()
        listening = false
        ui.removeCallbacks(stopListening)
        running = false
        // Lo mismo que cancelar en Open Headunit: deja de llamar y suelta el Wi-Fi.
        if (wasRunning && !connected) service(AapService.ACTION_CANCEL_WIRELESS) {
            putExtra(AapService.EXTRA_USB_ATTEMPT, byCable)
        }
        finish()
    }

    private val tick = object : Runnable {
        override fun run() {
            if (!running) return
            val stage = ConnectionStageTracker.stage.value
            val step = if (connected) 3 else maxOf(stepOf(stage), if (wifiServer.joined && !byCable) 2 else 0)
            best = maxOf(best, step)
            title?.text = when {
                step == 3 -> "Abriendo Android Auto"
                byCable -> "Conectando por cable"
                step == 2 -> "Conectando el Wi-Fi"
                step == 1 -> "Llamando al celular"
                else -> "Preparando"
            }
            steps?.at = step
            note?.text = if (step == 3 || byCable) "" else PhoneAnswer.problem() ?: if (wifiServer.joined && stepOf(stage) < 2) START_SERVER else ""
            if (SystemClock.elapsedRealtime() - startedAt > LIMIT_MS) return timeout()
            ui.postDelayed(this, 300)
        }
    }

    private fun stepOf(stage: ConnectionStage?): Int = when (stage) {
        null, ConnectionStage.ARMED, ConnectionStage.PREPARING_NETWORK, ConnectionStage.CREATING_NETWORK -> 0
        ConnectionStage.SEARCHING, ConnectionStage.WAITING_FOR_PHONE, ConnectionStage.WAKING_PHONE,
        ConnectionStage.USB_ATTACHED -> 1
        ConnectionStage.PHONE_ANSWERED, ConnectionStage.SENDING_CREDENTIALS, ConnectionStage.PHONE_JOINING,
        ConnectionStage.USB_SWITCHING -> 2
        ConnectionStage.CONNECTING, ConnectionStage.SECURING, ConnectionStage.STARTING_PROJECTION -> 3
    }

    private fun timeout() {
        AppLog.w("Conectar: sin conexión después de ${LIMIT_MS / 1000} s, llegó al paso $best, cable=$byCable")
        val hint = when {
            byCable -> "Desenchufá el cable, desbloqueá el celular y volvé a enchufarlo."
            best < 3 && PhoneAnswer.problem() != null -> PhoneAnswer.problem()!!
            wifiServer.joined && best < 3 -> START_SERVER
            best == 0 -> "El estéreo no pudo crear su Wi-Fi. Apagá y prendé el Wi-Fi del estéreo."
            best == 1 -> "El celular no respondió. Olvidá este estéreo en su Bluetooth y vinculalo de nuevo ahora."
            best == 2 -> "El celular no entró al Wi-Fi del estéreo. Prendé su Wi-Fi y apagá compartir internet."
            else -> "El celular se conectó, pero Android Auto no abrió. Desbloquealo y reintentá."
        }
        if (!byCable && best in 1..2) {
            // Sigue ofreciendo Android Auto: si se vincula con esta pantalla abierta, conecta solo.
            listening = true
            ui.postDelayed(stopListening, LISTEN_MS)
        } else service(AapService.ACTION_CANCEL_WIRELESS) { putExtra(AapService.EXTRA_USB_ATTEMPT, byCable) }
        fail("No se pudo conectar", hint)
    }

    private val stopListening = Runnable {
        if (!listening) return@Runnable
        listening = false
        wifiServer.stop()
        if (!connected) service(AapService.ACTION_CANCEL_WIRELESS) { putExtra(AapService.EXTRA_USB_ATTEMPT, false) }
    }

    /** Corta la espera y arranca de cero. */
    private fun retry() {
        askedPermissions = false
        if (!listening) return begin(getIntent())
        ui.removeCallbacks(stopListening)
        stopListening.run()
        showWorking()
        ui.postDelayed({ if (!running) begin(getIntent()) }, 1_500)
    }

    // --- Pantallas ---

    private fun demo(intent: Intent) {
        running = false
        when (intent.getStringExtra("demo")) {
            "falla" -> fail("No se pudo conectar", "El celular no respondió. Olvidá este estéreo en su Bluetooth y vinculalo de nuevo ahora.")
            "wifi" -> { start(); wifiServer.start() }
            "elegir" -> pick(listOf("Celular A" to "00:00:00:00:00:01", "Celular B" to "00:00:00:00:00:02"))
            else -> { showWorking(); title?.text = "Conectando el Wi-Fi"; note?.text = PhoneAnswer.explain(-11); steps?.at = 2 }
        }
    }

    private fun showWorking() {
        val col = page(Screen.WORKING)
        steps = Steps(this).also { col.addView(it, LinearLayout.LayoutParams(dp(300), dp(6)).apply { bottomMargin = dp(28) }) }
        title = label("Preparando", 32f, TEXT, true).also(col::addView)
        note = label("", 19f, MUTED, false).apply { setPadding(0, dp(10), 0, 0) }.also(col::addView)
        row(col, button("Cancelar", false) { cancel() }, button("Otro celular", false) {
            running = false
            pick()
        })
    }

    private fun fail(what: String, hint: String) {
        running = false
        ui.removeCallbacks(tick)
        val col = page(Screen.FAILED)
        col.addView(label(what, 32f, TEXT, true))
        col.addView(label(hint, 19f, MUTED, false).apply { setPadding(0, dp(10), 0, 0) })
        row(col, button("Reintentar", true) { retry() },
            button("Otro celular", false) { pick() })
    }

    @SuppressLint("MissingPermission")
    private fun pick(list: List<Pair<String, String>>? = null) {
        val phones = list ?: phones()?.let { p ->
            (p.offered + p.hidden.map { it.device }).distinctBy { it.address }.map { (it.name ?: it.address) to it.address }
        }.orEmpty()
        if (phones.isEmpty()) return fail("No hay celulares vinculados", "Vinculá el celular desde el Bluetooth del estéreo.")
        val col = page(Screen.PICK)
        col.addView(label("¿Qué celular?", 28f, TEXT, true))
        val rows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        for ((name, mac) in phones) {
            rows.addView(button(name, false) {
                getSharedPreferences("b180", MODE_PRIVATE).edit().putString("celular", mac).apply()
                target = mac
                connect()
            }, LinearLayout.LayoutParams(-1, dp(60)).apply { topMargin = dp(10) })
        }
        col.addView(ScrollView(this).apply { addView(rows) }, LinearLayout.LayoutParams(dp(420), 0, 1f).apply { topMargin = dp(10) })
        (col.layoutParams as FrameLayout.LayoutParams).height = -1
        col.gravity = Gravity.CENTER_HORIZONTAL
        col.setPadding(0, dp(24), 0, dp(16))
    }

    private fun page(which: Screen): LinearLayout {
        screen = which
        title = null
        note = null
        steps = null
        body.removeAllViews()
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }
        body.addView(col, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER).apply { leftMargin = dp(72); rightMargin = dp(72) })
        // Conectando no hay Ajustes: abrirlos corta la conexión.
        if (which == Screen.WORKING) return col
        val gear = button("Ajustes", false) { openSettings() }
        gear.textSize = 15f
        body.addView(gear, FrameLayout.LayoutParams(-2, dp(48), Gravity.TOP or Gravity.END).apply { topMargin = dp(16); rightMargin = dp(16) })
        return col
    }

    private fun row(col: LinearLayout, vararg buttons: View) {
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER }
        buttons.forEachIndexed { i, b ->
            row.addView(b, LinearLayout.LayoutParams(dp(190), dp(64)).apply { if (i > 0) leftMargin = dp(14) })
        }
        col.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(36) })
    }

    private fun label(text: String, size: Float, color: Int, strong: Boolean) = TextView(this).apply {
        this.text = text
        textSize = size
        setTextColor(tone(color))
        gravity = Gravity.CENTER
        if (strong) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    private fun button(text: String, main: Boolean, click: () -> Unit) = TextView(this).apply {
        this.text = text
        textSize = 19f
        gravity = Gravity.CENTER
        maxLines = 1
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setPadding(dp(20), 0, dp(20), 0)
        setTextColor(if (main) Color.BLACK else tone(TEXT))
        val shape = GradientDrawable().apply {
            cornerRadius = dp(14).toFloat()
            setColor(if (main) ACCENT else tone(TILE))
            if (!main) setStroke(dp(1), tone(EDGE))
        }
        background = RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), shape, null)
        isFocusable = true
        setOnClickListener { click() }
    }

    private fun tone(night: Int): Int = if (this.night) night else when (night) {
        TEXT -> 0xFF14171B.toInt()
        MUTED -> 0xFF5A6068.toInt()
        TILE -> 0xFFF7F8F9.toInt()
        EDGE -> 0xFFC9CDD2.toInt()
        else -> night
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density + .5f).toInt()

    /** Barra de tres tramos (Bluetooth, Wi-Fi, Android Auto). El tramo en curso late. */
    private inner class Steps(ctx: Context) : View(ctx) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private var pulse = 1f
        var at = 0
            set(v) { if (field != v) { field = v; invalidate() } }
        private val anim = ValueAnimator.ofFloat(.25f, 1f).apply {
            duration = 900
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            interpolator = LinearInterpolator()
            addUpdateListener { pulse = it.animatedValue as Float; invalidate() }
        }

        override fun onAttachedToWindow() { super.onAttachedToWindow(); anim.start() }
        override fun onDetachedFromWindow() { anim.cancel(); super.onDetachedFromWindow() }

        override fun onDraw(c: Canvas) {
            val gap = dp(8).toFloat()
            val w = (width - gap * 2) / 3
            val now = (at - 1).coerceAtLeast(0)
            for (i in 0..2) {
                val x = i * (w + gap)
                paint.color = tone(EDGE)
                c.drawRoundRect(x, 0f, x + w, height.toFloat(), height / 2f, height / 2f, paint)
                if (i > now) continue
                paint.color = ACCENT
                paint.alpha = if (i == now) (pulse * 255).toInt() else 255
                c.drawRoundRect(x, 0f, x + w, height.toFloat(), height / 2f, height / 2f, paint)
            }
        }
    }

    companion object {
        const val EXTRA_MAC = "mac"
        const val EXTRA_NIGHT = "noche"

        /** Tres llamadas de Bluetooth más el tiempo de entrar al Wi-Fi. */
        private const val LIMIT_MS = 120_000L
        private const val START_SERVER = "El celular ya está en el Wi-Fi. Iniciá el servidor en Android Auto."

        /** Lo que se espera a que lo vinculen de nuevo. */
        private const val LISTEN_MS = 300_000L
        private const val RADIO_WAIT_MS = 10_000L

        private const val TEXT = 0xFFF2F3F5.toInt()
        private const val MUTED = 0xFF8E959F.toInt()
        private const val TILE = 0xFF15181D.toInt()
        private const val EDGE = 0xFF3A3F47.toInt()
        private const val ACCENT = 0xFF00ADEF.toInt()
    }
}

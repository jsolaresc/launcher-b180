package com.jsolaresc.launcher

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.location.Location
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import org.osmdroid.views.MapView
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

class MainActivity : Activity() {

    companion object {
        /** Ya se revisó el USB en este encendido (vive mientras viva el proceso). */
        private var bootUsbChecked = false

        /** Última versión traída por el celular que ya se ofreció. */
        private var offeredApk = 0

        /** Cuánto se espera el recorrido antes de preguntar adónde vas. */
        private const val ASK_DEST_MS = 8000L
    }


    private val handler = Handler(Looper.getMainLooper())
    private val locale = Locale("es", "AR")
    private val timeFormat = SimpleDateFormat("HH:mm", locale)
    private val dateFormat = SimpleDateFormat("EEEE d MMM", locale)
    private val dialogTheme get() = Theme.dialogTheme(this)

    private fun AlertDialog.Builder.showHere(): AlertDialog = show()

    // ---------- Android Auto al conectar el celular ----------

    /**
     * Celular enchufado al USB: se abre Open Headunit (o la app elegida para Android Auto).
     * Un pendrive, un hub o un teclado no cuentan.
     */
    private var lastAutoLaunch = -60_000L

    private val usbReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            @Suppress("DEPRECATION")
            val device = intent.getParcelableExtra<android.hardware.usb.UsbDevice>(android.hardware.usb.UsbManager.EXTRA_DEVICE) ?: return
            Diag.log("usb", "conectado %04x:%04x %s".format(device.vendorId, device.productId, device.productName ?: ""))
            openAutoFor(device, 1200)
        }
    }

    /** Celular (o adaptador inalámbrico) en el USB: abrir la app de Android Auto. */
    private fun openAutoFor(device: android.hardware.usb.UsbDevice, delay: Long): Boolean {
        if (!Prefs.autoOnUsb(this)) return false
        if (!looksLikePhone(device)) return false
        // Al arrancar Android Auto el celular se reconecta solo: no se vuelve a abrir.
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastAutoLaunch < 30_000) return false
        val launch = Dock.autoIntent(this) ?: return false
        lastAutoLaunch = now
        handler.postDelayed({
            try {
                startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (e: Exception) {
            }
        }, delay)
        return true
    }

    /**
     * Al encender: si el celular o el adaptador inalámbrico ya estaba enchufado, el aviso de
     * "conectado" pasó antes de que el launcher arrancara. Se revisa una vez por encendido.
     */
    private fun checkUsbAtStart() {
        if (bootUsbChecked) return
        bootUsbChecked = true
        handler.postDelayed({
            val usb = getSystemService(Context.USB_SERVICE) as android.hardware.usb.UsbManager
            val devices = try {
                usb.deviceList.values.toList()
            } catch (e: Exception) {
                emptyList()
            }
            for (d in devices) {
                if (openAutoFor(d, 0)) {
                    Diag.log("usb", "ya conectado al encender: %04x:%04x %s".format(d.vendorId, d.productId, d.productName ?: ""))
                    break
                }
            }
        }, 3000)
    }

    /**
     * Un celular por USB se presenta como MTP/PTP (clase "imagen") o con interfaces propias del
     * fabricante (la que usa Android Auto). Pendrives, cámaras, hubs o teclados no.
     */
    private fun looksLikePhone(d: android.hardware.usb.UsbDevice): Boolean =
        (0 until d.interfaceCount).any {
            val c = d.getInterface(it).interfaceClass
            c == android.hardware.usb.UsbConstants.USB_CLASS_STILL_IMAGE ||
                c == android.hardware.usb.UsbConstants.USB_CLASS_VENDOR_SPEC
        }

    // ---------- Voz de OsmAnd sobre la música ----------

    /** Volumen que tenía la música antes de bajarla para una indicación (-1: no se bajó). */
    // Se guarda también en disco: si el launcher se rearma (tema día/noche) o Android lo cierra
    // durante una indicación, al volver a abrir sube la música igual y no queda casi muda.
    private var duckedFrom: Int
        get() = getSharedPreferences("voz", MODE_PRIVATE).getInt("ducked_from", -1)
        set(v) = getSharedPreferences("voz", MODE_PRIVATE).edit().putInt("ducked_from", v).apply()
    private val restoreAfterVoice = Runnable {
        val from = duckedFrom
        if (from >= 0) {
            // Solo se vuelve si nadie lo tocó mientras tanto.
            if (audio.getStreamVolume(AudioManager.STREAM_MUSIC) == Prefs.duckVolume(this)) {
                setMusicVolume(from)
                Diag.log("voz", "música vuelve a $from")
            }
            duckedFrom = -1
        }
    }

    private fun setMusicVolume(v: Int) {
        try {
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, v, 0)
        } catch (e: Exception) {
        }
        refreshVolume()
    }

    /**
     * El Bluetooth de este estéreo no baja la música cuando OsmAnd habla y la voz no se escucha.
     * El launcher baja la música (por ejemplo, de 8 a 2) mientras dura la indicación y la vuelve
     * a subir. La voz de OsmAnd tiene que salir por "Notificación" para no bajar con la música.
     */
    private fun onNavigationVoice(phrases: List<String>) {
        if (!Prefs.pauseForVoice(this)) return
        val duck = Prefs.duckVolume(this)
        if (duckedFrom < 0) {
            val current = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
            if (current <= duck) return
            duckedFrom = current
            setMusicVolume(duck)
            Diag.log("voz", "OsmAnd habla: música de $current a $duck")
        }
        val chars = phrases.sumOf { it.length }
        val ms = (1500L + chars * 75L).coerceAtMost(9000L)
        handler.removeCallbacks(restoreAfterVoice)
        handler.postDelayed(restoreAfterVoice, ms)
    }

    private var startedNight = false
    private var startedStyle = ""
    private var resumedFully = false

    // Reloj y estado
    private lateinit var clock: TextView
    private lateinit var date: TextView
    private lateinit var statusWifi: ImageView
    private lateinit var weatherIcon: ImageView
    private lateinit var weatherTemp: TextView

    // Música
    private lateinit var music: Music
    private lateinit var source: Source
    private lateinit var sourceButton: View
    private lateinit var sourceIcon: ImageView
    private lateinit var musicSource: TextView
    private lateinit var trackAlbum: TextView
    private lateinit var playButton: ImageButton
    private lateinit var trackTitle: TextView
    private lateinit var trackArtist: TextView
    private lateinit var cover: ImageView
    private lateinit var coverPlaceholder: ImageView
    private lateinit var progressGroup: View
    private lateinit var progress: SeekBar
    private lateinit var timeNow: TextView
    private lateinit var timeTotal: TextView
    private lateinit var volume: SeekBar
    private lateinit var audio: AudioManager

    // Mapa
    private lateinit var navMap: NavMap
    private lateinit var navBanner: View
    private lateinit var navIcon: ImageView
    private lateinit var navTitle: TextView
    private lateinit var navText: TextView
    private lateinit var mapSearch: View
    private lateinit var speedText: TextView
    private lateinit var speedUnit: TextView
    private lateinit var speedBadge: View
    private lateinit var speedLimitView: TextView
    private lateinit var speedGroup: View
    private lateinit var mapButtons: View
    private lateinit var pickCross: View
    private lateinit var pickBar: View
    private lateinit var speedLimit: SpeedLimit
    private lateinit var weather: Weather
    private var currentLimit: Int? = null
    private lateinit var cameras: Cameras
    private lateinit var cameraAlert: View
    private lateinit var cameraAlertTitle: TextView
    private lateinit var cameraAlertDetail: TextView
    private lateinit var btnAlerts: ImageButton
    private var alertVisible = false

    // Servicio del estéreo: USB, radio y fuente activa.
    private lateinit var ts: TsCommon
    private var tsMode: Int? = null
    private var tsTitle: String? = null
    private var tsPlaying = false
    private var tsCur = 0
    private var tsTotal = 0
    private var radioFreq: String? = null
    private var radioBand: String? = null

    // Destinos
    private lateinit var placesView: LinearLayout
    private var places: MutableList<Place> = mutableListOf()
    private val placeDetails = mutableListOf<TextView>()
    /** -1: agregando uno nuevo; >= 0: moviendo ese; null: no se está eligiendo. */
    private var pickingIndex: Int? = null

    // Tarjeta inferior (destinos, reloj, brújula o velocímetro)
    private var bottomCard = Prefs.CARD_PLACES
    private var cardMain: TextView? = null
    private var cardSub: TextView? = null
    private var cardNeedle: ImageView? = null

    private var online = false
    private var startedWithRoads = false
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    private val volumeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            refreshVolume()
        }
    }

    // La hora se actualiza justo al cambiar de minuto.
    private val tick = object : Runnable {
        override fun run() {
            updateClock()
            val seconds = Calendar.getInstance().apply { time = RealTime.date() }.get(Calendar.SECOND)
            handler.postDelayed(this, (60 - seconds) * 1000L)
        }
    }

    // USB y radio no tienen sesión de música: se consulta al estéreo cada segundo.
    private val tsTick = object : Runnable {
        override fun run() {
            pollTs()
            staleStreetCheck()
            handler.postDelayed(this, 1000)
        }
    }

    // Tema automático: luces del auto (cable de iluminación) o, si no, el sol.
    /** Si el GPS dejó de dar ubicaciones, no se deja el nombre de la última calle. */
    private fun staleStreetCheck() {
        if (!::speedLimit.isInitialized) return
        val loc = navMap.lastFix
        val stale = loc == null || loc.provider != android.location.LocationManager.GPS_PROVIDER ||
            android.os.SystemClock.elapsedRealtimeNanos() - loc.elapsedRealtimeNanos > 15_000_000_000L
        if (stale) speedLimit.clear()
        navMap.checkStale()
        if (online) Missing.process(this)
    }

    private val themeTick = object : Runnable {
        override fun run() {
            checkAutoTheme()
            handler.postDelayed(this, 20_000)
        }
    }

    // El progreso de la canción avanza de a un segundo mientras suena.
    private val progressTick = object : Runnable {
        override fun run() {
            renderProgress()
            // Con la letra a la vista, más seguido para que el renglón cambie a tiempo.
            if (music.isPlaying || demo) handler.postDelayed(this, if (musicFull && showLyrics) 250L else 1000L)
        }
    }

    override fun attachBaseContext(base: Context) = super.attachBaseContext(Theme.wrap(base))

    private var restoredState: Bundle? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        restoredState = savedInstanceState
        if (Rescue.needed(this)) {
            startActivity(Intent(this, RescueActivity::class.java))
            finish()
            return
        }
        Rescue.watch(this)
        if (demo) {
            // Capturas: estilo y tema pedidos por la línea de comandos.
            val st = intent.getStringExtra("demo_style") ?: Prefs.STYLE_CLASSIC
            val th = intent.getStringExtra("demo_theme") ?: Prefs.THEME_DARK
            if (st != Prefs.style(this) || th != Prefs.theme(this)) {
                Prefs.setStyle(this, st)
                Prefs.setTheme(this, th)
                recreate()
            }
        }
        RealTime.installTlsFix()
        startedWithRoads = Roads.available(this)
        NavMap.configure(this)
        CartoTiles.purgeOld(this)
        startedNight = Theme.isNight(this)
        startedStyle = Prefs.style(this)
        setContentView(R.layout.activity_main)
        Diag.log("inicio", "launcher ${BuildConfig.VERSION_NAME} abierto")
        ts = TsCommon(this)
        ts.connect()
        registerReceiver(usbReceiver, IntentFilter(android.hardware.usb.UsbManager.ACTION_USB_DEVICE_ATTACHED))
        checkUsbAtStart()

        setupMap()
        setupMusic()
        setupDock()
        if (NavLaunch.osmand(this) != null) {
            OsmAnd.connect(this)
            OsmAnd.onVoice = { onNavigationVoice(it) }
        }

        placesView = findViewById(R.id.places)
        places = Places.load(this)
        savedPlaces = places.toList()

        clock = findViewById(R.id.clock)
        date = findViewById(R.id.date)
        statusWifi = findViewById(R.id.status_wifi)
        weatherIcon = findViewById(R.id.weather_icon)
        weatherTemp = findViewById(R.id.weather_temp)
        weather = Weather { temp, icon ->
            currentTemp = "$temp°"
            currentIcon = icon
            if (!showingDest) {
                weatherTemp.text = currentTemp
                weatherIcon.setImageResource(icon)
            }
        }

    }

    // ---------- Mapa ----------

    private fun setupMap() {
        val mapPanel = findViewById<View>(R.id.map_panel)
        mapPanel.clipToOutline = true
        navMap = NavMap(this, mapPanel)
        navBanner = findViewById(R.id.nav_banner)
        navIcon = findViewById(R.id.nav_icon)
        navTitle = findViewById(R.id.nav_title)
        navText = findViewById(R.id.nav_text)
        mapSearch = findViewById(R.id.map_search)
        speedText = findViewById(R.id.speed)
        speedUnit = findViewById(R.id.speed_unit)
        speedBadge = findViewById(R.id.speed_badge)
        speedLimitView = findViewById(R.id.speed_limit)
        speedGroup = findViewById(R.id.speed_group)
        mapButtons = findViewById(R.id.map_buttons)
        pickCross = findViewById(R.id.pick_cross)
        pickBar = findViewById(R.id.pick_bar)

        navBanner.setOnClickListener { openMaps() }
        mapSearch.setOnClickListener { openMaps() }
        findViewById<View>(R.id.btn_open_maps).setOnClickListener { setFullMap(!fullMap) }
        findViewById<View>(R.id.map_status).setOnClickListener {
            if (!navMap.hasPermission()) requestLocation()
        }
        findViewById<View>(R.id.pick_cancel).setOnClickListener { endPick() }
        findViewById<View>(R.id.pick_save).setOnClickListener { savePick() }

        speedLimit = SpeedLimit(this) { limit, street ->
            currentLimit = limit
            navMap.street = street
            renderSpeed(navMap.lastFix)
        }
        cameraAlert = findViewById(R.id.camera_alert)
        cameraAlertTitle = findViewById(R.id.camera_alert_title)
        cameraAlertDetail = findViewById(R.id.camera_alert_detail)
        btnAlerts = findViewById(R.id.btn_alerts)
        cameras = Cameras(this, findViewById<MapView>(R.id.map), { currentLimit }) { camera, meters ->
            renderCameraAlert(camera, meters)
        }
        renderAlertsButton()
        btnAlerts.setOnClickListener {
            cameras.soundOn = !cameras.soundOn
            renderAlertsButton()
            Toast.makeText(this, if (cameras.soundOn) R.string.alerts_on else R.string.alerts_off, Toast.LENGTH_SHORT).show()
        }

        navMap.onLocation = { loc ->
            renderSpeed(loc)
            cameras.update(loc, online)
            speedLimit.update(loc, online)
            weather.update(loc, online)
            renderPlaceDistances()
            renderCardLive(loc)
            checkClock(loc)
            if (DestWeather.current?.let { loc.distanceTo(Location("d").apply { latitude = it.lat; longitude = it.lon }) < 300 } == true) DestWeather.clear()
        }
        setupPhone()
        // Primera vez con una versión nueva: se avisa.
        getSharedPreferences("settings", MODE_PRIVATE).let { sp ->
            val last = sp.getInt("last_version", 0)
            if (last != 0 && last < BuildConfig.VERSION_CODE) {
                handler.postDelayed({ Toast.makeText(this, getString(R.string.update_done, BuildConfig.VERSION_NAME), Toast.LENGTH_LONG).show() }, 1500)
            }
            if (last != BuildConfig.VERSION_CODE) sp.edit().putInt("last_version", BuildConfig.VERSION_CODE).apply()
        }

        if (!navMap.hasPermission()) requestLocation()
    }

    private fun openMaps() = Dock.open(this, Dock.MAPS, getString(R.string.label_maps))

    // ---------- App del celular: indicaciones de Google Maps y recorrido ----------

    private val phoneListener: () -> Unit = { renderPhone() }

    private fun setupPhone() {
        PhoneLink.listeners.add(phoneListener)
        PhoneLink.placesListeners.add(placesListener)
        PhoneApk.onReady = { offerPhoneApk() }
        SoundWatch.onAlert = { if (resumedFully) showSoundAlert() else Toast.makeText(this, R.string.sound_text, Toast.LENGTH_LONG).show() }
        // Mientras el GPS del estéreo engancha, se usa la posición del celular.
        PhoneLink.onPhoneFix = { loc ->
            if (!navMap.hasOwnGps()) {
                navMap.onLocationChanged(loc)
                RouteWatch.onFix(loc, android.os.SystemClock.elapsedRealtime())
            }
        }
        DestWeather.onChange = { renderDestWeather() }
        renderPhone()
        renderDestWeather()
        // Aviso de service (una vez por encendido).
        handler.postDelayed({
            if (!isFinishing && Trip.shouldWarnService(this)) {
                android.app.AlertDialog.Builder(this, Theme.dialogTheme(this))
                    .setTitle(R.string.service_due_title)
                    .setMessage(getString(R.string.service_due_text, String.format(locale, "%,d", Trip.kmSinceService(this).toInt()), String.format(locale, "%,d", Trip.serviceEveryKm(this))))
                    .setPositiveButton(R.string.ok, null)
                    .show()
            }
        }, 8000)
    }

    /** Destinos rápidos editados desde el celular. */
    private val placesListener: () -> Unit = {
        if (pickingIndex == null) {
            places = Places.load(this)
            savedPlaces = places.toList()
            renderBottomCard()
        }
    }

    // ---------- Versión nueva que trajo el celular ----------

    /** Se ofrece con el auto parado, una vez por versión mientras el launcher esté abierto. */
    private fun offerPhoneApk() {
        handler.removeCallbacks(offerTick)
        handler.post(offerTick)
    }

    private val offerTick = object : Runnable {
        override fun run() {
            val r = PhoneApk.ready(this@MainActivity) ?: return
            if (r.code == offeredApk || isFinishing) return
            val loc = navMap.lastFix
            val moving = loc != null && loc.hasSpeed() && loc.speed > 1.5f &&
                android.os.SystemClock.elapsedRealtimeNanos() - loc.elapsedRealtimeNanos < 10_000_000_000L
            if (moving || !resumedFully || PhoneLink.call != null) {
                handler.postDelayed(this, 15_000)
                return
            }
            offeredApk = r.code
            notice = AlertDialog.Builder(this@MainActivity, dialogTheme)
                .setTitle(getString(R.string.phone_apk_title, r.name))
                .setMessage(R.string.phone_apk_text)
                .setPositiveButton(R.string.phone_apk_install) { _, _ -> installPhoneApk(r) }
                .setNegativeButton(R.string.phone_apk_later, null)
                .showHere()
        }
    }

    private fun installPhoneApk(r: PhoneApk.Ready) {
        if (!packageManager.canRequestPackageInstalls()) {
            offeredApk = 0
            startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
            handler.postDelayed(offerTick, 5_000)
            return
        }
        Toast.makeText(this, getString(R.string.update_installing, r.name), Toast.LENGTH_LONG).show()
        Thread {
            try {
                Rollback.keep(this, r.code, r.previous, r.previousName)
                Updater.install(applicationContext, r.file)
            } catch (e: Exception) {
                runOnUiThread { Toast.makeText(this, getString(R.string.update_failed, e.message ?: "$e"), Toast.LENGTH_LONG).show() }
            }
        }.start()
    }

    // ---------- La música avanza y no suena ----------

    private fun showSoundAlert() {
        if (isFinishing) return
        notice = AlertDialog.Builder(this, dialogTheme)
            .setTitle(R.string.sound_title)
            .setMessage(R.string.sound_text)
            .setPositiveButton(R.string.sound_retry) { _, _ -> SoundWatch.retry() }
            .setNegativeButton(R.string.close, null)
            .showHere()
    }

    // ---------- Llamadas del celular ----------

    /** Aviso abierto (versión nueva, corte de música): se corre mientras suena una llamada. */
    private var notice: AlertDialog? = null
    private var callCard: View? = null
    private var callShown: PhoneLink.Call? = null

    /** El cartel del estéreo se achica solo si esta tarjeta se ve y permite atender y cortar. */
    private fun updateCallBox() {
        val c = PhoneLink.call
        CallBox.update(c != null, c != null && resumedFully && c.canEnd && (!c.ringing || c.canAnswer))
        fitBanner()
    }

    /** La indicación de Maps se angosta un poco para que el cuadradito del estéreo no la pise. */
    private fun fitBanner() {
        val d = resources.displayMetrics.density
        val at = IntArray(2)
        navBanner.getLocationOnScreen(at)
        val full = (310 * d).toInt()
        val free = CallBox.small?.let { it.left - at[0] - (6 * d).toInt() } ?: full
        val w = if (free >= full * 2 / 3) minOf(full, free) else full
        if (navBanner.layoutParams.width != w) navBanner.layoutParams = navBanner.layoutParams.apply { width = w }
    }

    private fun renderCall() {
        val c = PhoneLink.call
        updateCallBox()
        if (c == callShown) return
        callShown = c
        callCard?.let { (it.parent as? ViewGroup)?.removeView(it) }
        callCard = null
        notice?.takeIf { !isFinishing && it.window?.decorView?.isAttachedToWindow == true }?.let { if (c == null) it.show() else it.hide() }
        if (c == null) return
        val d = resources.displayMetrics.density
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundResource(R.drawable.bg_menu)
            elevation = 12 * d
            isClickable = true
            setPadding((14 * d).toInt(), (10 * d).toInt(), (10 * d).toInt(), (10 * d).toInt())
        }
        card.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_phone)
            imageTintList = android.content.res.ColorStateList.valueOf(getColor(R.color.text))
        }, LinearLayout.LayoutParams((26 * d).toInt(), (26 * d).toInt()))
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(TextView(this).apply {
            text = c.name
            textSize = 18f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setTextColor(getColor(R.color.text))
        })
        texts.addView(TextView(this).apply {
            text = listOf(getString(if (c.ringing) R.string.call_incoming else R.string.call_active), c.app).filter { it.isNotBlank() }.joinToString(" · ")
            textSize = 11f
            setTextColor(getColor(R.color.muted))
        })
        card.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = (12 * d).toInt(); marginEnd = (12 * d).toInt()
        })
        fun button(label: Int, action: String, accent: Boolean) = card.addView(TextView(this).apply {
            setText(label)
            textSize = 13f
            gravity = Gravity.CENTER
            setTextColor(getColor(if (accent) R.color.on_accent else R.color.text))
            setBackgroundResource(if (accent) R.drawable.bg_button_accent else R.drawable.bg_button_plain)
            setPadding((16 * d).toInt(), 0, (16 * d).toInt(), 0)
            setOnClickListener { PhoneLink.sendAsync(org.json.JSONObject().put("t", "call_do").put("do", action)) }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, (44 * d).toInt()).apply { marginStart = (6 * d).toInt() })
        if (c.canEnd) button(if (c.ringing) R.string.call_decline else R.string.call_hang_up, "end", false)
        if (c.ringing && c.canAnswer) button(R.string.call_answer, "answer", true)
        addContentView(card, FrameLayout.LayoutParams((430 * d).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START))
        callCard = card
        card.viewTreeObserver.addOnGlobalLayoutListener { if (callCard === card) placeCall(card) }
        placeCall(card)
    }

    /** Sobre el mapa, sin tapar la música ni la indicación de Maps. Con la música en grande, arriba al centro. */
    private fun placeCall(card: View) {
        val d = resources.displayMetrics.density
        val box = card.parent as? View ?: return
        if (box.width == 0) return
        val map = findViewById<View>(R.id.map_panel)
        val area = if (map != null && map.isShown && map.width > 0) map else box
        val at = IntArray(2)
        val origin = IntArray(2)
        box.getLocationInWindow(origin)
        area.getLocationInWindow(at)
        val w = minOf((430 * d).toInt(), area.width - (20 * d).toInt())
        // Debajo de la indicación y del aviso de radar.
        val stack = findViewById<ViewGroup>(R.id.map_stack)
        val below = if (area === map && stack != null && (0 until stack.childCount).any { stack.getChildAt(it).isShown }) stack.bottom else 0
        val left = at[0] - origin[0] + (area.width - w) / 2
        var top = at[1] - origin[1] + below + (10 * d).toInt()
        // El cuadradito en que queda el cartel del estéreo tampoco tiene que tapar la tarjeta.
        CallBox.small?.let { s ->
            val screen = IntArray(2)
            box.getLocationOnScreen(screen)
            val r = android.graphics.Rect(s).apply { offset(-screen[0], -screen[1]) }
            if (r.intersects(left, top, left + w, top + card.height)) top = r.bottom + (6 * d).toInt()
        }
        val lp = card.layoutParams as FrameLayout.LayoutParams
        if (lp.width == w && lp.leftMargin == left && lp.topMargin == top) return
        lp.width = w
        lp.leftMargin = left
        lp.topMargin = top
        card.layoutParams = lp
    }

    private var routeShown: PhoneLink.Route? = null
    private var lineShown: List<org.osmdroid.util.GeoPoint>? = null

    private fun renderPhone() {
        renderCall()
        // El celular pudo haber pasado la hora.
        if (::clock.isInitialized) updateClock()
        val r = PhoneLink.route
        // Con el celular conectado: buscar el viaje en curso (si Maps navega, recorrido e
        // indicaciones de nuevo; si no, se borra la línea vieja).
        findViewById<View>(R.id.route_end)?.apply {
            visibility = if (PhoneLink.connected) View.VISIBLE else View.GONE
            setOnClickListener {
                if (PhoneLink.sendAsync(org.json.JSONObject().put("t", "sync"))) {
                    Toast.makeText(this@MainActivity, R.string.route_syncing, Toast.LENGTH_SHORT).show()
                    animate().rotationBy(360f).setDuration(600).start()
                }
            }
        }
        renderAskDest()
        val line = r?.points ?: PhoneLink.step
        if (line !== lineShown) {
            lineShown = line
            navMap.setRoute(line)
        }
        if (r !== routeShown) {
            routeShown = r
            if (r != null && r.durationSec >= 3600) DestWeather.fetch(r.name.ifBlank { getString(R.string.dest_generic) }, r.dest.latitude, r.dest.longitude, RealTime.now() + r.durationSec * 1000L)
            else DestWeather.clear()
        }
    }

    private var currentTemp: String = "--°"
    private var currentIcon = R.drawable.ic_cloud
    private var showingDest = false

    /**
     * Clima en el destino: solo en viajes de más de una hora, en el lugar del clima de arriba,
     * alternando cada 5 s con el actual ("Destino 22°"). Así no se mezcla con la hora de llegada.
     */
    private fun renderDestWeather() {
        handler.removeCallbacks(destWeatherTick)
        if (!::weatherTemp.isInitialized) return // todavía armando la pantalla
        if (DestWeather.current == null) {
            showingDest = false
            weatherTemp.text = currentTemp
            weatherIcon.setImageResource(currentIcon)
            return
        }
        handler.post(destWeatherTick)
    }

    private val destWeatherTick = object : Runnable {
        override fun run() {
            val f = DestWeather.current ?: return renderDestWeather()
            showingDest = !showingDest
            if (showingDest) {
                weatherTemp.text = getString(R.string.dest_temp, f.temp)
                weatherIcon.setImageResource(f.iconRes)
            } else {
                weatherTemp.text = currentTemp
                weatherIcon.setImageResource(currentIcon)
            }
            handler.postDelayed(this, 5000)
        }
    }
    /**
     * Si la fecha del estéreo está muy corrida (por ejemplo, 2018), las conexiones seguras
     * fallan y no anda nada online. El GPS trae la hora real: se avisa una vez por sesión.
     */
    private var clockWarned = false

    private fun checkClock(loc: android.location.Location) {
        // La fecha del estéreo la pisa el GPS del fabricante (2007): no tiene sentido pedir que se corrija
        // a mano. El launcher usa la fecha real; si tiene permiso, además pide la hora a internet.
        if (clockWarned || !RealTime.systemClockWrong()) return
        clockWarned = true
        RealTime.tryNetworkResync(this)
    }

    /** Mapa propio en pantalla completa (sin columna ni dock). Google Maps se abre desde el dock. */
    private var fullMap = false

    private fun setFullMap(on: Boolean) {
        if (on && musicFull) setMusicFull(false)
        fullMap = on
        val gone = if (on) View.GONE else View.VISIBLE
        findViewById<View>(R.id.right_column).visibility = gone
        findViewById<View>(R.id.dock_bar).visibility = gone
        findViewById<android.widget.ImageButton>(R.id.btn_open_maps).apply {
            setImageResource(if (on) R.drawable.ic_close_full else R.drawable.ic_open_full)
            contentDescription = getString(if (on) R.string.map_exit_fullscreen else R.string.map_fullscreen)
        }
    }

    private fun renderAlertsButton() {
        btnAlerts.setImageResource(if (cameras.soundOn) R.drawable.ic_bell else R.drawable.ic_bell_off)
    }

    private fun renderCameraAlert(camera: Cameras.Camera?, meters: Int) {
        val show = camera != null && pickingIndex == null
        if (show != alertVisible) {
            alertVisible = show
            cameraAlert.visibility = if (show) View.VISIBLE else View.GONE
            renderNav()
        }
        if (camera == null) return
        val distance = "${(meters / 10) * 10} m"
        if (camera.kind == Cameras.Camera.RED_LIGHT) {
            cameraAlertTitle.text = getString(R.string.camera_red, distance)
            cameraAlertDetail.text = getString(R.string.camera_red_detail)
        } else {
            cameraAlertTitle.text = getString(R.string.camera_speed, distance)
            cameraAlertDetail.text = camera.limit?.let { getString(R.string.camera_speed_detail_limit, it) }
                ?: getString(R.string.camera_speed_detail)
        }
    }

    private fun renderSpeed(loc: Location?) {
        val fresh = loc != null && android.os.SystemClock.elapsedRealtimeNanos() - loc.elapsedRealtimeNanos < 10_000_000_000L && loc.hasSpeed()
        val kmh = if (fresh) (loc!!.speed * 3.6f).roundToInt() else null
        speedText.text = kmh?.toString() ?: "--"

        val limit = currentLimit
        speedLimitView.visibility = if (limit != null) View.VISIBLE else View.GONE
        speedLimitView.text = limit?.toString()

        // Excedido (con 3 km/h de margen por la precisión del GPS): todo en rojo.
        val over = limit != null && kmh != null && kmh > limit + 3
        speedBadge.setBackgroundResource(if (over) R.drawable.bg_speed_over else R.drawable.bg_speed_dark)
        val color = if (over) Color.parseColor("#F6AEA9") else getColor(R.color.text)
        speedText.setTextColor(color)
        speedUnit.setTextColor(if (over) color else getColor(R.color.muted))
    }

    private fun renderNav() {
        val info = Nav.current
        val picking = pickingIndex != null
        // Sin barra de búsqueda: el destino se elige en Organic Maps; el mapa gana espacio.
        mapSearch.visibility = View.GONE
        renderArrival()
        renderAskDest()
        if (info == null || picking) {
            navBanner.visibility = View.GONE
            return
        }
        navBanner.visibility = View.VISIBLE
        val step = NavText.parse(info.title, info.text)
        val (distance, street, maneuver) = step
        navTitle.text = street
        navText.text = maneuver
        navText.visibility = if (maneuver.isBlank()) View.GONE else View.VISIBLE
        findViewById<TextView>(R.id.nav_distance).apply {
            text = distance
            visibility = if (distance.isBlank()) View.GONE else View.VISIBLE
        }
        if (info.icon != null) {
            navIcon.setImageBitmap(info.icon)
            if (info.tintIcon) navIcon.setColorFilter(Color.WHITE) else navIcon.clearColorFilter()
            navIcon.scaleX = 1f
            navIcon.visibility = View.VISIBLE
        } else {
            // Maps no mandó la flecha: sale del texto ("Gira a la izquierda").
            val turn = step.turn
            val res = turnIcon(turn)
            if (res != 0) navIcon.setImageResource(res)
            navIcon.clearColorFilter()
            navIcon.scaleX = if (turn?.left == true || turn == Turn.UTURN) -1f else 1f
            navIcon.visibility = if (res != 0) View.VISIBLE else View.GONE
        }
    }

    /** Dibujadas hacia la derecha: las de la izquierda (y la vuelta en U) van espejadas. */
    private fun turnIcon(turn: Turn?): Int = when (turn) {
        Turn.LEFT, Turn.RIGHT -> R.drawable.ic_turn
        Turn.SLIGHT_LEFT, Turn.SLIGHT_RIGHT -> R.drawable.ic_turn_slight
        Turn.SHARP_LEFT, Turn.SHARP_RIGHT -> R.drawable.ic_turn_sharp
        Turn.UTURN -> R.drawable.ic_turn_u
        Turn.ROUNDABOUT -> R.drawable.ic_turn_round
        Turn.STRAIGHT -> R.drawable.ic_turn_straight
        Turn.ARRIVE -> R.drawable.ic_map_pin
        null -> 0
    }

    /** Hora de llegada, minutos y km que faltan (lo de abajo de la notificación de Maps). */
    private fun renderArrival() {
        val v = findViewById<TextView>(R.id.dest_weather) ?: return
        val sub = Nav.current?.sub?.trim().orEmpty()
        if (sub.isBlank() || pickingIndex != null) {
            v.visibility = View.GONE
            return
        }
        v.setCompoundDrawablesRelative(null, null, null, null)
        v.text = sub.replaceFirstChar { it.uppercase() }
        v.textSize = 13f
        v.visibility = View.VISIBLE
    }

    private fun requestLocation() {
        requestPermissions(
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
            1
        )
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        navMap.stop()
        navMap.start()
    }

    // ---------- Destinos rápidos ----------

    private fun renderBottomCard() {
        bottomCard = Prefs.bottomCard(this)
        cardMain = null
        cardSub = null
        cardNeedle = null
        if (bottomCard == Prefs.CARD_PLACES) {
            renderPlaces()
            return
        }
        placesView.removeAllViews()
        placeDetails.clear()
        val d = resources.displayMetrics.density
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER

        if (bottomCard == Prefs.CARD_COMPASS) {
            val needle = ImageView(this)
            needle.setImageResource(R.drawable.ic_compass_needle)
            row.addView(needle, LinearLayout.LayoutParams((52 * d).toInt(), (52 * d).toInt()))
            cardNeedle = needle
        }
        val texts = LinearLayout(this)
        texts.orientation = LinearLayout.VERTICAL
        texts.gravity = Gravity.CENTER
        val main = TextView(this)
        main.setTextColor(getColor(R.color.text))
        main.textSize = if (bottomCard == Prefs.CARD_COMPASS) 22f else 30f
        main.includeFontPadding = false
        main.gravity = Gravity.CENTER
        val sub = TextView(this)
        sub.setTextColor(getColor(R.color.muted))
        sub.textSize = 10f
        sub.gravity = Gravity.CENTER
        texts.addView(main)
        texts.addView(sub)
        val textParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        if (cardNeedle != null) textParams.marginStart = (14 * d).toInt()
        row.addView(texts, textParams)
        placesView.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        cardMain = main
        cardSub = sub
        if (bottomCard == Prefs.CARD_CLOCK) updateClock() else renderCardLive(navMap.lastFix)
    }

    private fun renderCardLive(loc: Location?) {
        val main = cardMain ?: return
        val sub = cardSub ?: return
        when (bottomCard) {
            Prefs.CARD_SPEEDO -> {
                val fresh = loc != null && android.os.SystemClock.elapsedRealtimeNanos() - loc.elapsedRealtimeNanos < 10_000_000_000L && loc.hasSpeed()
                main.text = if (fresh) "${(loc!!.speed * 3.6f).roundToInt()} km/h" else "-- km/h"
                sub.text = currentLimit?.let { getString(R.string.speedo_limit, it) } ?: ""
            }
            Prefs.CARD_COMPASS -> {
                val bearing = loc?.takeIf { it.hasBearing() && it.hasSpeed() && it.speed > 1.5f }?.bearing
                if (bearing == null) {
                    main.text = "—"
                    sub.text = ""
                    return
                }
                val names = arrayOf("N", "NE", "E", "SE", "S", "SO", "O", "NO")
                main.text = names[((bearing + 22.5f) / 45f).toInt() % 8]
                sub.text = "${bearing.roundToInt()}°"
                cardNeedle?.rotation = -bearing
            }
        }
    }

    private fun checkAutoTheme() {
        if (Prefs.theme(this) != Prefs.THEME_AUTO) return
        // De noche siempre oscuro; de día, oscuro si prendés las luces (túnel, lluvia).
        val night = ts.isNight() == true || Theme.sunIsDown(navMap.lastFix)
        if (night != Prefs.autoNight(this)) {
            Prefs.setAutoNight(this, night)
            recreate()
        }
    }

    /** 3 destinos a la vista y el 4.º lugar es "Más" (o "Agregar" si no hay más). */
    private fun renderPlaces() {
        placesView.removeAllViews()
        placeDetails.clear()
        val gap = (6 * resources.displayMetrics.density).toInt()
        val extra = Places.more(places)
        for (row in 0 until 2) {
            val rowView = LinearLayout(this)
            rowView.orientation = LinearLayout.HORIZONTAL
            val rowParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            if (row == 1) rowParams.topMargin = gap
            placesView.addView(rowView, rowParams)

            for (col in 0 until 2) {
                val index = row * 2 + col
                val tile = LayoutInflater.from(this).inflate(R.layout.item_place, rowView, false)
                val params = tile.layoutParams as LinearLayout.LayoutParams
                if (col == 1) params.marginStart = gap
                val name = tile.findViewById<TextView>(R.id.place_name)
                val icon = tile.findViewById<ImageView>(R.id.place_icon)
                val detail = tile.findViewById<TextView>(R.id.place_detail)

                val place = if (index < Places.VISIBLE) places.getOrNull(index) else null
                when {
                    place != null -> {
                        name.text = place.name
                        icon.setImageResource(place.iconRes)
                        detail.tag = place
                        placeDetails.add(detail)
                        tile.setOnClickListener { chooseRoute(place) }
                        tile.setOnLongClickListener {
                            placeOptions(index)
                            true
                        }
                    }
                    index == 3 && extra.isNotEmpty() -> {
                        // "Más": abre la lista con el resto, del ancho de la tarjeta.
                        name.text = getString(R.string.places_more)
                        icon.setImageResource(R.drawable.ic_chevron_down)
                        detail.text = getString(R.string.places_more_count, extra.size)
                        tile.setOnClickListener { showMorePlaces() }
                    }
                    index == places.size || (index == 3 && extra.isEmpty()) -> {
                        tile.setBackgroundResource(R.drawable.bg_tile_add)
                        (tile as LinearLayout).gravity = Gravity.CENTER
                        name.text = getString(R.string.add_place)
                        name.setTextColor(getColor(R.color.muted))
                        name.textAlignment = View.TEXT_ALIGNMENT_CENTER
                        icon.setImageResource(R.drawable.ic_plus)
                        detail.visibility = View.GONE
                        tile.setOnClickListener { addPlace() }
                    }
                    else -> tile.visibility = View.INVISIBLE
                }
                rowView.addView(tile, params)
            }
        }
        renderPlaceDistances()
    }

    private fun distanceText(place: Place): String {
        val here = navMap.lastFix ?: return "—"
        val result = FloatArray(1)
        Location.distanceBetween(here.latitude, here.longitude, place.lat, place.lon, result)
        val meters = result[0]
        return if (meters < 1000) "${(meters / 10).roundToInt() * 10} m" else String.format(locale, "%.1f km", meters / 1000)
    }

    /** Lista desplegable con los otros destinos (orden alfabético) y "Agregar". */
    private fun showMorePlaces() {
        val density = resources.displayMetrics.density
        val menu = LinearLayout(this)
        menu.orientation = LinearLayout.VERTICAL
        menu.setBackgroundResource(R.drawable.bg_menu)
        val pad = (6 * density).toInt()
        menu.setPadding(pad, pad, pad, pad)
        val scroll = android.widget.ScrollView(this)
        scroll.addView(menu)
        val popup = PopupWindow(scroll, placesView.width, ViewGroup.LayoutParams.WRAP_CONTENT, true)

        for (place in Places.more(places)) {
            val row = LinearLayout(this)
            row.orientation = LinearLayout.HORIZONTAL
            row.gravity = Gravity.CENTER_VERTICAL
            row.setBackgroundResource(R.drawable.bg_menu_item)
            row.setPadding((10 * density).toInt(), 0, (10 * density).toInt(), 0)
            val name = TextView(this)
            name.text = place.name
            name.setTextColor(getColor(R.color.text))
            name.textSize = 12f
            name.setTypeface(name.typeface, android.graphics.Typeface.BOLD)
            row.addView(name, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            val dist = TextView(this)
            dist.text = distanceText(place)
            dist.setTextColor(getColor(R.color.muted))
            dist.textSize = 10f
            row.addView(dist)
            row.setOnClickListener {
                popup.dismiss()
                chooseRoute(place)
            }
            row.setOnLongClickListener {
                popup.dismiss()
                placeOptions(places.indexOf(place))
                true
            }
            menu.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (40 * density).toInt()))
        }
        val add = TextView(this)
        add.text = "+  " + getString(R.string.add_place)
        add.setTextColor(getColor(R.color.muted))
        add.textSize = 11f
        add.gravity = Gravity.CENTER_VERTICAL
        add.setPadding((10 * density).toInt(), 0, 0, 0)
        add.setBackgroundResource(R.drawable.bg_menu_item)
        add.setOnClickListener {
            popup.dismiss()
            addPlace()
        }
        menu.addView(add, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (40 * density).toInt()))

        popup.elevation = 12 * density
        // Se abre hacia arriba desde la tarjeta, que está abajo de todo.
        val max = (resources.displayMetrics.heightPixels * 0.7f).toInt()
        scroll.measure(
            View.MeasureSpec.makeMeasureSpec(placesView.width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(max, View.MeasureSpec.AT_MOST)
        )
        popup.height = scroll.measuredHeight
        popup.showAsDropDown(placesView, 0, -placesView.height - scroll.measuredHeight - pad)
    }

    /**
     * Agregar destino: con OsmAnd, por dirección (la busca en sus mapas, sin internet);
     * si no, marcándolo en el mapa del launcher.
     */
    private fun addPlace() {
        if (NavLaunch.osmand(this) == null) {
            startPick(-1)
            return
        }
        askName("") { name ->
            askName("", R.string.place_address_title, R.string.place_address_hint) { address ->
                val here = navMap.lastFix
                OsmAnd.search(this, address, here?.latitude ?: -34.6037, here?.longitude ?: -58.3816) { results ->
                    val r = results.firstOrNull()
                    if (r == null) {
                        Toast.makeText(this, getString(R.string.place_not_found, address), Toast.LENGTH_LONG).show()
                    } else {
                        places.add(Place(name, r.latitude, r.longitude))
                        savePlaces()
                        Toast.makeText(this, getString(R.string.place_found, name, r.localName ?: address), Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    private fun renderPlaceDistances() {
        val here = navMap.lastFix
        for (detail in placeDetails) {
            val place = detail.tag as? Place ?: continue
            if (here == null) {
                detail.text = "—"
                continue
            }
            val result = FloatArray(1)
            Location.distanceBetween(here.latitude, here.longitude, place.lat, place.lon, result)
            val meters = result[0]
            detail.text = if (meters < 1000) "${(meters / 10).roundToInt() * 10} m"
            else String.format(locale, "%.1f km", meters / 1000)
        }
    }

    /** Destino con ruta guardada que sirve desde acá: dos botones grandes. Si no, navega directo. */
    private fun chooseRoute(place: Place) {
        val here = navMap.lastFix
        val routes = place.routes.filter { r ->
            val f = r.from
            f == null || here == null || FloatArray(1).also { Location.distanceBetween(here.latitude, here.longitude, f[0], f[1], it) }[0] < 1500
        }
        if (routes.isEmpty()) return navigateTo(place)
        // OsmAnd no sigue las rutas guardadas: hace falta el celular (o Google Maps en el estéreo).
        val ready = (Prefs.destOnPhone(this) && PhoneLink.connected) || NavLaunch.osmand(this) == null
        val d = resources.displayMetrics.density
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((20 * d).toInt(), (8 * d).toInt(), (20 * d).toInt(), (16 * d).toInt())
        }
        val dialog = AlertDialog.Builder(this, dialogTheme).setTitle(place.name).setView(box).create()
        fun option(label: String, main: Boolean, go: () -> Unit) = box.addView(TextView(this).apply {
            text = label
            textSize = 18f
            gravity = Gravity.CENTER
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(getColor(if (main) R.color.on_accent else R.color.text))
            setBackgroundResource(if (main) R.drawable.bg_button_accent else R.drawable.bg_button_plain)
            setOnClickListener { dialog.dismiss(); go() }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (64 * d).toInt()).apply { topMargin = (10 * d).toInt() })
        for (r in routes) {
            if (ready) option(r.name, r === routes[0]) { navigateTo(place, r) }
            else option(getString(R.string.route_needs_phone, r.name), false) { Toast.makeText(this, R.string.route_connect_phone, Toast.LENGTH_LONG).show() }
        }
        option(getString(R.string.route_best), !ready) { navigateTo(place) }
        dialog.show()
    }

    /** Maps navega con un destino que no salió de acá: hasta saber cuál, solo se ve el próximo giro. */
    private var destAsked = false
    private var noRouteSince = 0L
    private val askDestTick = Runnable { renderAskDest() }

    private fun renderAskDest() {
        val button = findViewById<View>(R.id.btn_ask_dest) ?: return
        handler.removeCallbacks(askDestTick)
        val navigating = Nav.current?.key == PhoneLink.NAV_KEY
        if (!navigating) destAsked = false
        var show = false
        if (navigating && PhoneLink.connected && PhoneLink.route == null && !destAsked && savedPlaces.isNotEmpty()) {
            val now = android.os.SystemClock.elapsedRealtime()
            if (noRouteSince == 0L) noRouteSince = now
            // El recorrido de un destino elegido acá tarda unos segundos en llegar.
            show = now - noRouteSince >= ASK_DEST_MS
            if (!show) handler.postDelayed(askDestTick, ASK_DEST_MS - (now - noRouteSince))
        } else noRouteSince = 0
        val v = if (show) View.VISIBLE else View.GONE
        if (button.visibility == v) return
        button.visibility = v
        button.setOnClickListener { askDest() }
        // La tarjeta de llamada va debajo de esta columna.
        callCard?.let { c -> c.post { placeCall(c) } }
    }

    private fun askDest() {
        val d = resources.displayMetrics.density
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((20 * d).toInt(), 0, (20 * d).toInt(), (16 * d).toInt())
        }
        val dialog = AlertDialog.Builder(this, dialogTheme).setTitle(R.string.ask_dest)
            .setView(android.widget.ScrollView(this).apply { addView(box) }).create()
        fun option(label: String, go: () -> Unit) = TextView(this).apply {
            text = label
            textSize = 18f
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(getColor(R.color.text))
            setBackgroundResource(R.drawable.bg_button_plain)
            setPadding((10 * d).toInt(), 0, (10 * d).toInt(), 0)
            setOnClickListener {
                dialog.dismiss()
                destAsked = true
                go()
                renderAskDest()
            }
        }
        val options = savedPlaces.map { p ->
            option(p.name) {
                val sent = PhoneLink.sendAsync(org.json.JSONObject().put("t", "dest").put("name", p.name).put("lat", p.lat).put("lon", p.lon))
                if (sent) Toast.makeText(this, getString(R.string.route_syncing), Toast.LENGTH_SHORT).show() else destAsked = false
            }
        } + option(getString(R.string.ask_dest_other)) { Toast.makeText(this, R.string.ask_dest_other_hint, Toast.LENGTH_LONG).show() }
        // De a dos por fila: entran más sin deslizar.
        for (pair in options.chunked(2)) {
            val row = LinearLayout(this)
            pair.forEachIndexed { i, v -> row.addView(v, LinearLayout.LayoutParams(0, (56 * d).toInt(), 1f).apply { if (i > 0) marginStart = (10 * d).toInt() }) }
            if (pair.size == 1) row.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f).apply { marginStart = (10 * d).toInt() })
            box.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = (10 * d).toInt() })
        }
        dialog.show()
    }

    private fun navigateTo(place: Place, route: SavedRoute? = null) {
        // Clima en el destino a la hora estimada de llegada (en línea recta a ~30 km/h).
        navMap.lastFix?.let { here ->
            val r = FloatArray(1)
            Location.distanceBetween(here.latitude, here.longitude, place.lat, place.lon, r)
            // Solo viajes largos (más de ~1 hora a 30 km/h promedio).
            val secs = r[0] / 8.3f
            if (online && secs >= 3600) DestWeather.fetch(place.name, place.lat, place.lon, RealTime.now() + (secs * 1000).toLong())
        }
        // Con la app del celular conectada: navega con Google Maps del celular (el recorrido vuelve al mapa).
        if (Prefs.destOnPhone(this) && PhoneLink.connected) {
            val ok = PhoneLink.sendAsync(
                org.json.JSONObject().put("t", "navigate").put("name", place.name).put("lat", place.lat).put("lon", place.lon)
                    .apply { route?.let { put("via", SavedRoute.points(it.via)) } }
            )
            if (ok) {
                Toast.makeText(this, getString(R.string.dest_on_phone_toast, place.name), Toast.LENGTH_LONG).show()
                return
            }
        }
        // Con OsmAnd: abre OsmAnd navegando directo desde tu posición (sin confirmar) y queda ahí.
        val osmand = NavLaunch.osmand(this)
        if (osmand != null && route == null) {
            val uri = "osmand.api://navigate?dest_lat=${place.lat}&dest_lon=${place.lon}" +
                "&dest_name=${Uri.encode(place.name)}&profile=car&force=true"
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(uri)).setPackage(osmand).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return
            } catch (e: Exception) {
            }
        }
        val target = if (route == null) "google.navigation:q=${place.lat},${place.lon}"
        else "https://www.google.com/maps/dir/?api=1&destination=${place.lat},${place.lon}&travelmode=driving&dir_action=navigate&waypoints=" +
            Uri.encode(route.via.joinToString("|") { "${it[0]},${it[1]}" })
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(target))
            .setPackage("com.google.android.apps.maps")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            startActivity(intent)
        } catch (e: Exception) {
            Toast.makeText(this, R.string.place_no_maps, Toast.LENGTH_SHORT).show()
        }
    }

    private fun placeOptions(index: Int) {
        val place = places[index]
        val options = arrayOf(
            getString(R.string.place_rename),
            getString(R.string.place_move),
            getString(R.string.place_delete)
        )
        AlertDialog.Builder(this, dialogTheme)
            .setTitle(place.name)
            .setItems(options) { _, which ->
                when (which) {
                    0 -> askName(place.name) { name ->
                        places[index] = place.copy(name = name)
                        savePlaces()
                    }
                    1 -> if (NavLaunch.osmand(this) != null) {
                        // Cambiar la dirección (se busca en los mapas de OsmAnd).
                        askName("", R.string.place_address_title, R.string.place_address_hint) { address ->
                            val here = navMap.lastFix
                            OsmAnd.search(this, address, here?.latitude ?: -34.6037, here?.longitude ?: -58.3816) { results ->
                                val r = results.firstOrNull()
                                if (r == null) {
                                    Toast.makeText(this, getString(R.string.place_not_found, address), Toast.LENGTH_LONG).show()
                                } else {
                                    places[index] = place.copy(lat = r.latitude, lon = r.longitude)
                                    savePlaces()
                                }
                            }
                        }
                    } else startPick(index)
                    2 -> {
                        places.removeAt(index)
                        savePlaces()
                    }
                }
            }
            .showHere()
    }

    private fun startPick(index: Int) {
        pickingIndex = index
        navMap.setPicking(true)
        pickCross.visibility = View.VISIBLE
        pickBar.visibility = View.VISIBLE
        speedGroup.visibility = View.GONE
        mapButtons.visibility = View.GONE
        renderNav()
    }

    private fun endPick() {
        pickingIndex = null
        navMap.setPicking(false)
        pickCross.visibility = View.GONE
        pickBar.visibility = View.GONE
        speedGroup.visibility = View.VISIBLE
        mapButtons.visibility = View.VISIBLE
        renderNav()
    }

    private fun savePick() {
        val index = pickingIndex ?: return
        val point = navMap.center
        endPick()
        if (index >= 0) {
            places[index] = places[index].copy(lat = point.latitude, lon = point.longitude)
            savePlaces()
        } else {
            askName("") { name ->
                places.add(Place(name, point.latitude, point.longitude))
                savePlaces()
            }
        }
    }

    private fun askName(
        current: String,
        title: Int = R.string.place_name_title,
        hint: Int = R.string.place_name_hint,
        onName: (String) -> Unit
    ) {
        val input = EditText(this)
        input.setText(current)
        input.hint = getString(hint)
        input.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        input.setSingleLine()
        val pad = (20 * resources.displayMetrics.density).toInt()
        val container = FrameLayout(this)
        container.setPadding(pad, pad / 2, pad, 0)
        container.addView(input)
        AlertDialog.Builder(this, dialogTheme)
            .setTitle(title)
            .setView(container)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val name = input.text.toString().trim()
                if (name.isNotEmpty()) onName(name)
            }
            .setNegativeButton(R.string.cancel, null)
            .showHere()
    }

    private var savedPlaces: List<Place> = emptyList()

    private fun savePlaces() {
        Places.save(this, places)
        // También quedan como favoritos de OsmAnd (grupo "Launcher"), marcados en su mapa.
        OsmAnd.syncFavorites(this, savedPlaces, places.toList())
        savedPlaces = places.toList()
        renderPlaces()
    }

    // ---------- Música ----------

    private fun setupMusic() {
        sourceButton = findViewById(R.id.source_button)
        sourceIcon = findViewById(R.id.source_icon)
        musicSource = findViewById(R.id.music_source)
        playButton = findViewById(R.id.btn_play)
        trackTitle = findViewById(R.id.track_title)
        trackArtist = findViewById(R.id.track_artist)
        trackAlbum = findViewById(R.id.track_album)
        cover = findViewById(R.id.cover)
        coverPlaceholder = findViewById(R.id.cover_placeholder)
        progressGroup = findViewById(R.id.progress_group)
        progress = findViewById(R.id.progress)
        timeNow = findViewById(R.id.time_now)
        timeTotal = findViewById(R.id.time_total)

        source = Sources.selected(this)
        music = Music(this) { runOnUiThread { renderMusic() } }
        music.preferredPackage = source.sessionPackage

        sourceButton.setOnClickListener { showSourceMenu() }
        findViewById<View>(R.id.track_row).setOnClickListener { openSource() }
        // Mantener apretada: en radio, ponerle nombre a la emisora; si no, diagnóstico de sesiones.
        findViewById<View>(R.id.track_row).setOnLongClickListener {
            val freq = radioFreq
            if (source.id == Sources.RADIO && freq != null) {
                askName(stationName(freq) ?: "", R.string.station_name_title, R.string.station_name_hint) { name ->
                    getSharedPreferences("stations", Context.MODE_PRIVATE).edit().putString(freq, name).apply()
                    renderMusic()
                }
            } else {
                Toast.makeText(this, music.describeSessions(), Toast.LENGTH_LONG).show()
            }
            true
        }

        findViewById<View>(R.id.btn_prev).setOnClickListener { skip(next = false) }
        findViewById<View>(R.id.btn_next).setOnClickListener { skip(next = true) }
        setupMusicFull()
        // recreate() (cambio de tema día/noche al arrancar) o Android cerró el launcher: se vuelve como estaba.
        if (restoredState?.getBoolean("musicFull") == true) {
            showLyrics = restoredState!!.getBoolean("showLyrics")
            setMusicFull(true)
        }
        if (demo) {
            showLyrics = intent.getBooleanExtra("demo_lyrics", false)
            if (intent.getBooleanExtra("demo_full", false)) handler.postDelayed({ setMusicFull(true) }, 300)
            if (intent.getBooleanExtra("demo_nav", false)) handler.postDelayed({ demoPhoneNav() }, 2500)
            if (intent.getBooleanExtra("demo_sound", false)) handler.postDelayed({ SoundWatch.demo(this) }, 4000)
        }
        playButton.setOnClickListener {
            if (source.sessionPackage == null) {
                tsPlayPause()
                return@setOnClickListener
            }
            if (!music.hasAccess()) {
                requestAccess()
                return@setOnClickListener
            }
            when (music.playPause()) {
                Music.PlayResult.DONE -> {}
                Music.PlayResult.NEEDS_SOURCE -> startSource()
                // Si el estéreo no tenía la fuente BT activa, el celular arranca y se
                // vuelve a pausar: en ese caso, activarla.
                Music.PlayResult.VERIFY -> handler.postDelayed({
                    if (!music.isPlaying && source.isBluetooth) startSource()
                }, 1500)
            }
        }

        audio = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        // Quedó bajada por una indicación que no terminó (launcher cerrado en el medio): se sube.
        if (duckedFrom >= 0) handler.postDelayed(restoreAfterVoice, 3000)
        volume = findViewById(R.id.volume)
        volume.max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        volume.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, value: Int, fromUser: Boolean) {
                if (fromUser) audio.setStreamVolume(AudioManager.STREAM_MUSIC, value, 0)
            }
            override fun onStartTrackingTouch(bar: SeekBar) {}
            override fun onStopTrackingTouch(bar: SeekBar) {}
        })
        findViewById<View>(R.id.vol_down).setOnClickListener { stepVolume(-1) }
        findViewById<View>(R.id.vol_up).setOnClickListener { stepVolume(1) }
    }

    /**
     * Pone a sonar la fuente elegida.
     * - Bluetooth, USB y radio: se le pide al estéreo que cambie de fuente (y Play);
     *   si a los 2 segundos no cambió, se abre su pantalla un instante y se vuelve.
     * - Apps de música: se abren.
     */
    private fun startSource() {
        val mode = source.tsMode
        if (mode == null) {
            openSource()
            return
        }
        if (ts.connected) {
            ts.enterMode(mode)
            when {
                source.isBluetooth -> music.play()
                source.id == Sources.USB -> ts.sendKey(TsCommon.KEY_PLAY)
            }
            handler.postDelayed({ if (!sourceActive()) flashOpen() }, 1800)
        } else {
            flashOpen()
        }
    }

    private fun sourceActive(): Boolean = when {
        source.isBluetooth -> music.isPlaying
        source.tsMode != null -> ts.workMode() == source.tsMode
        else -> true
    }

    private fun skip(next: Boolean) {
        if (source.sessionPackage == null) {
            // USB y radio: las mismas teclas que el volante (siguiente/anterior).
            if (tsMode == source.tsMode) ts.sendKey(if (next) TsCommon.KEY_NEXT else TsCommon.KEY_PREV)
            else startSource()
            return
        }
        if (!music.hasAccess()) {
            requestAccess()
            return
        }
        val done = if (next) music.next() else music.previous()
        if (!done) startSource()
    }

    private fun tsPlayPause() {
        if (tsMode != source.tsMode) {
            startSource()
            return
        }
        // La radio no tiene pausa: el botón solo indica que está al aire.
        if (source.id == Sources.USB) ts.sendKey(if (tsPlaying) TsCommon.KEY_PAUSE else TsCommon.KEY_PLAY)
    }

    // ---------- Retomar el Bluetooth al volver de la radio o el USB ----------

    private var btWasPlaying = false
    private var leftBtPlaying = false
    private var leftBtAt = 0L

    private fun resumeBluetooth(before: Int?, now: Int?) {
        val t = android.os.SystemClock.elapsedRealtime()
        if (before == TsCommon.MODE_BT && now != TsCommon.MODE_BT) {
            leftBtPlaying = btWasPlaying
            leftBtAt = t
        }
        if (now != TsCommon.MODE_BT) return
        if (before != null && before != TsCommon.MODE_BT && leftBtPlaying && t - leftBtAt < 2 * 3600_000L) {
            leftBtPlaying = false
            // Si al volver quedó en pausa, sigue sonando lo que estaba.
            handler.postDelayed({
                if (music.hasSession && !music.isPlaying && music.play()) Diag.log("fuente", "vuelve el Bluetooth: sigue la música")
            }, 2000)
        }
        btWasPlaying = music.isPlaying
    }

    private fun pollTs() {
        if (!ts.connected) return
        val mode = ts.workMode()
        val changed = mode != tsMode
        if (mode != tsMode) Diag.log("fuente", "estéreo en modo ${mode ?: "?"} (1 radio, 3 USB, 5 Bluetooth)")
        resumeBluetooth(tsMode, mode)
        tsMode = mode
        when (source.id) {
            Sources.USB -> {
                if (mode == TsCommon.MODE_USB) {
                    tsTitle = ts.songName()?.substringAfterLast('/')?.substringBeforeLast('.')
                    tsPlaying = ts.playState() == 1
                    tsCur = ts.currentTime() ?: 0
                    tsTotal = ts.totalTime() ?: 0
                } else {
                    tsPlaying = false
                }
                renderMusic()
            }
            Sources.RADIO -> {
                if (mode == TsCommon.MODE_RADIO) {
                    radioFreq = ts.freq()
                    radioBand = ts.band()
                }
                renderMusic()
            }
            else -> if (changed) renderMusic()
        }
    }

    private fun stationName(freq: String): String? =
        getSharedPreferences("stations", Context.MODE_PRIVATE).getString(freq, null)

    private fun openSource() {
        val intent = Sources.openIntent(this, source) ?: return
        try {
            startActivity(intent)
        } catch (e: Exception) {
            Toast.makeText(this, R.string.open_failed, Toast.LENGTH_SHORT).show()
        }
    }

    private fun selectSource(newSource: Source) {
        source = newSource
        Sources.select(this, newSource.id)
        music.preferredPackage = newSource.sessionPackage
        renderMusic()
        startSource()
    }

    private fun showSourceMenu() {
        val density = resources.displayMetrics.density
        val menu = LinearLayout(this)
        menu.orientation = LinearLayout.VERTICAL
        menu.setBackgroundResource(R.drawable.bg_menu)
        val pad = (5 * density).toInt()
        menu.setPadding(pad, pad, pad, pad)
        menu.elevation = 12 * density

        val popup = PopupWindow(menu, sourceButton.width + (16 * density).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT, true)
        popup.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        popup.elevation = 12 * density

        val title = TextView(this)
        title.text = getString(R.string.source_title)
        title.setTextColor(getColor(R.color.muted))
        title.textSize = 9f
        title.setPadding((8 * density).toInt(), (6 * density).toInt(), 0, (6 * density).toInt())
        menu.addView(title)

        for (item in Sources.all(this)) {
            val row = LayoutInflater.from(this).inflate(R.layout.item_source, menu, false)
            bindSourceIcon(row.findViewById(R.id.source_item_icon), item)
            row.findViewById<TextView>(R.id.source_item_name).text = item.name
            val detailView = row.findViewById<TextView>(R.id.source_item_detail)
            detailView.text = item.detail
            detailView.visibility = if (item.detail.isEmpty()) View.GONE else View.VISIBLE
            val selected = item.id == source.id
            row.isSelected = selected
            row.findViewById<View>(R.id.source_item_check).visibility = if (selected) View.VISIBLE else View.INVISIBLE
            row.setOnClickListener {
                popup.dismiss()
                selectSource(item)
            }
            val pkg = item.appPackage
            if (pkg != null) {
                row.setOnLongClickListener {
                    popup.dismiss()
                    AlertDialog.Builder(this, dialogTheme)
                        .setMessage(getString(R.string.source_remove, item.name))
                        .setPositiveButton(R.string.remove) { _, _ ->
                            Sources.removeApp(this, pkg)
                            source = Sources.selected(this)
                            music.preferredPackage = source.sessionPackage
                            renderMusic()
                        }
                        .setNegativeButton(R.string.cancel, null)
                        .showHere()
                    true
                }
            }
            menu.addView(row)
        }

        val add = TextView(this)
        add.text = "+  " + getString(R.string.source_add)
        add.setTextColor(getColor(R.color.muted))
        add.textSize = 10f
        add.gravity = Gravity.CENTER_VERTICAL
        add.setBackgroundResource(R.drawable.bg_header)
        add.setPadding((10 * density).toInt(), 0, 0, 0)
        add.setOnClickListener {
            popup.dismiss()
            startActivity(
                Intent(this, AppsActivity::class.java)
                    .putExtra(AppsActivity.EXTRA_PICK_KEY, AppsActivity.PICK_MUSIC_APP)
                    .putExtra(AppsActivity.EXTRA_PICK_LABEL, getString(R.string.label_music))
            )
        }
        menu.addView(add, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (34 * density).toInt()))

        popup.showAsDropDown(sourceButton, -(8 * density).toInt(), -sourceButton.height)
    }

    private fun bindSourceIcon(view: ImageView, item: Source) {
        if (item.iconRes != null) {
            val circle = GradientDrawable()
            circle.shape = GradientDrawable.OVAL
            circle.setColor(item.color)
            view.background = circle
            view.setImageResource(item.iconRes)
        } else {
            view.background = null
            view.setPadding(0, 0, 0, 0)
            view.setImageDrawable(Sources.appIcon(this, item))
        }
    }

    /**
     * Abre la pantalla de la fuente en el estéreo un instante y vuelve al launcher.
     * Al abrirse, esa pantalla cambia el audio a su fuente y da Play
     * (por ejemplo, com.ts.bt.BtMusicActivity.onResume).
     */
    private fun flashOpen() {
        val intent = Sources.openIntent(this, source) ?: return
        try {
            startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION))
        } catch (e: Exception) {
            Toast.makeText(this, R.string.open_failed, Toast.LENGTH_SHORT).show()
            return
        }
        handler.postDelayed({
            startActivity(
                Intent(this, MainActivity::class.java)
                    .addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                            Intent.FLAG_ACTIVITY_NO_ANIMATION
                    )
            )
        }, 1200)
    }

    private fun requestAccess() {
        Toast.makeText(this, R.string.grant_access, Toast.LENGTH_LONG).show()
        try {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        } catch (e: Exception) {
            startActivity(Intent(Settings.ACTION_SETTINGS))
        }
    }

    /** "Bluetooth · <nombre del celular conectado>", o "Bluetooth" si no se puede saber. */
    private fun btLabel(): String {
        val name = try {
            val adapter = android.bluetooth.BluetoothAdapter.getDefaultAdapter()
            adapter?.bondedDevices?.firstOrNull { d ->
                try {
                    d.javaClass.getMethod("isConnected").invoke(d) as Boolean
                } catch (e: Exception) {
                    false
                }
            }?.name
        } catch (e: Exception) {
            null
        }
        return if (name.isNullOrBlank()) "Bluetooth" else "Bluetooth · $name"
    }

    // ---------- Modo demostración (solo en la versión de prueba, para capturas) ----------

    private val demo by lazy { BuildConfig.DEBUG && intent?.getBooleanExtra("demo", false) == true }
    private val demoStart = android.os.SystemClock.elapsedRealtime()
    private val demoDuration = 214_000L
    private val demoLyrics by lazy {
        Lyrics.parse(
            listOf(
                "[00:30.00]Arranca el motor en la avenida", "[00:34.50]la ciudad se enciende de a poco",
                "[00:39.00]y el mapa dibuja la salida", "[00:43.50]con la radio sonando a lo loco",
                "[00:48.00]Ruta abierta, nadie nos espera", "[00:52.50]vamos lejos sin mirar atrás",
                "[00:57.00]cada semáforo es una frontera", "[01:01.50]que cruzamos para llegar más",
                "[01:06.00]", "[01:08.00]Y canto fuerte con las ventanas bajas",
                "[01:12.50]el viento se lleva la canción", "[01:17.00]las luces pasan como estrellas bajas",
                "[01:21.50]y el camino late en el corazón"
            ).joinToString("\n")
        )
    }
    private val demoCover by lazy {
        val size = 600
        val bmp = android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(bmp)
        val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        p.shader = android.graphics.LinearGradient(0f, 0f, size.toFloat(), size.toFloat(), 0xFF1E3A5F.toInt(), 0xFF8AB4F8.toInt(), android.graphics.Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, size.toFloat(), size.toFloat(), p)
        p.shader = null
        p.color = 0xCCF6AEA9.toInt()
        c.drawCircle(size * 0.68f, size * 0.32f, size * 0.14f, p)
        p.color = 0xFF0E1116.toInt()
        val path = android.graphics.Path()
        path.moveTo(0f, size.toFloat()); path.lineTo(size * 0.35f, size * 0.55f); path.lineTo(size * 0.6f, size * 0.78f)
        path.lineTo(size * 0.8f, size * 0.6f); path.lineTo(size.toFloat(), size * 0.82f); path.lineTo(size.toFloat(), size.toFloat()); path.close()
        c.drawPath(path, p)
        bmp
    }

    /** Captura con la app del celular: indicación de Maps, recorrido y clima en el destino. */
    private fun demoPhoneNav() {
        val d = resources.displayMetrics.density
        val arrow = android.graphics.Bitmap.createBitmap((48 * d).toInt(), (48 * d).toInt(), android.graphics.Bitmap.Config.ARGB_8888)
        android.graphics.Canvas(arrow).apply {
            val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; strokeWidth = 6 * d; style = android.graphics.Paint.Style.STROKE; strokeCap = android.graphics.Paint.Cap.ROUND; strokeJoin = android.graphics.Paint.Join.ROUND }
            val path = android.graphics.Path().apply { moveTo(16 * d, 42 * d); lineTo(16 * d, 20 * d); lineTo(36 * d, 20 * d) }
            drawPath(path, paint)
            val head = android.graphics.Path().apply { moveTo(30 * d, 12 * d); lineTo(40 * d, 20 * d); lineTo(30 * d, 28 * d) }
            drawPath(head, paint)
        }
        Nav.update(Nav.Info(PhoneLink.NAV_KEY, "300 m", "Doblá a la derecha en Av. Directorio", "12 min · 4,2 km · llegada 18:40", arrow))
        PhoneLink.demoRoute(
            listOf(
                org.osmdroid.util.GeoPoint(-34.6118, -58.4373), org.osmdroid.util.GeoPoint(-34.6131, -58.4373),
                org.osmdroid.util.GeoPoint(-34.6131, -58.4335), org.osmdroid.util.GeoPoint(-34.6160, -58.4330),
                org.osmdroid.util.GeoPoint(-34.6185, -58.4290)
            )
        )
        DestWeather.demo(getString(R.string.dest_generic), RealTime.now() + 80 * 60_000L)
    }

    private fun demoPos() = (40_000L + android.os.SystemClock.elapsedRealtime() - demoStart) % demoDuration

    private fun renderDemoMusic() {
        musicSource.text = "Bluetooth · Celular de ejemplo"
        cover.visibility = View.VISIBLE
        coverPlaceholder.visibility = View.GONE
        cover.setImageBitmap(demoCover)
        trackTitle.text = "Ventanas Bajas"
        trackArtist.text = "Banda de Ejemplo"
        trackAlbum.text = "Ruta Abierta"
        trackAlbum.visibility = View.VISIBLE
        playButton.setImageResource(R.drawable.ic_pause)
        progressGroup.visibility = View.VISIBLE
        renderDemoProgress()
        if (musicFull) {
            fullCover.visibility = View.VISIBLE
            fullCoverPlaceholder.visibility = View.GONE
            fullCover.setImageBitmap(demoCover)
            fullTitle.text = trackTitle.text
            fullArtist.text = trackArtist.text
            fullAlbum.text = trackAlbum.text
            fullTitleSmall.text = trackTitle.text
            fullArtistSmall.text = trackArtist.text
            fullPlay.setImageResource(R.drawable.ic_pause)
            findViewById<View>(R.id.full_cover_box).visibility = if (showLyrics) View.GONE else View.VISIBLE
            findViewById<View>(R.id.full_info).visibility = if (showLyrics) View.GONE else View.VISIBLE
            findViewById<View>(R.id.full_header_small).visibility = if (showLyrics) View.VISIBLE else View.INVISIBLE
            fullLyrics.visibility = if (showLyrics) View.VISIBLE else View.GONE
            findViewById<View>(R.id.btn_lyrics).alpha = if (showLyrics) 1f else 0.6f
            if (showLyrics) fullLyrics.setSong(demoLyrics)
        }
        handler.removeCallbacks(progressTick)
        handler.post(progressTick)
    }

    private fun renderDemoProgress() {
        val pos = demoPos()
        progress.progress = (pos * 1000 / demoDuration).toInt()
        timeNow.text = formatTime(pos)
        timeTotal.text = formatTime(demoDuration)
        if (musicFull) {
            fullProgress.visibility = View.VISIBLE
            fullProgress.progress = progress.progress
            fullTimeNow.text = timeNow.text
            fullTimeTotal.text = timeTotal.text
            if (showLyrics) fullLyrics.setPosition(pos)
        }
    }

    private fun renderMusic() {
        if (demo) {
            renderDemoMusic()
            return
        }
        bindSourceIcon(sourceIcon, source)
        sourceIcon.setPadding(
            if (source.iconRes != null) (3 * resources.displayMetrics.density).toInt() else 0,
            if (source.iconRes != null) (3 * resources.displayMetrics.density).toInt() else 0,
            if (source.iconRes != null) (3 * resources.displayMetrics.density).toInt() else 0,
            if (source.iconRes != null) (3 * resources.displayMetrics.density).toInt() else 0
        )
        musicSource.text = if (source.isBluetooth) btLabel() else source.name
        trackAlbum.visibility = View.GONE

        if (source.sessionPackage == null) {
            renderTsMusic()
            return
        }

        // Sin portada desde el celular (Bluetooth): se busca por disco (una por álbum).
        val art = music.art ?: Covers.cached(this, music.artist, music.title, music.album).also {
            if (it == null && music.hasSession) Covers.lookup(this, music.artist, music.title, music.album, online) { renderMusic() }
        }
        cover.visibility = if (art != null) View.VISIBLE else View.GONE
        coverPlaceholder.visibility = if (art != null) View.GONE else View.VISIBLE
        if (art != null) cover.setImageBitmap(art)

        when {
            !music.hasAccess() -> {
                trackTitle.text = getString(R.string.music_no_access_title)
                trackArtist.text = getString(R.string.music_no_access)
            }
            music.hasSession -> {
                trackTitle.text = music.title?.takeIf { it.isNotBlank() } ?: source.name
                trackArtist.text = music.artist?.takeIf { it.isNotBlank() } ?: music.stateName
                val album = music.album?.takeIf { it.isNotBlank() && it != music.title }
                trackAlbum.text = album
                trackAlbum.visibility = if (album != null) View.VISIBLE else View.GONE
            }
            source.sessionPackage == null -> {
                trackTitle.text = source.name
                trackArtist.text = getString(R.string.source_open_hint)
            }
            else -> {
                trackTitle.text = getString(R.string.music_idle_title)
                trackArtist.text = getString(R.string.music_idle_hint)
            }
        }
        playButton.setImageResource(if (music.isPlaying) R.drawable.ic_pause else R.drawable.ic_play)
        renderMusicFull(art)

        handler.removeCallbacks(progressTick)
        handler.post(progressTick)
    }

    private fun renderTsMusic() {
        cover.visibility = View.GONE
        coverPlaceholder.visibility = View.VISIBLE
        val active = tsMode == source.tsMode
        if (source.id == Sources.RADIO) {
            coverPlaceholder.setImageResource(R.drawable.ic_radio)
            val freq = radioFreq
            if (active && freq != null) {
                val band = radioBand ?: "FM"
                trackTitle.text = stationName(freq) ?: "$band $freq"
                trackArtist.text = if (stationName(freq) != null) "$band $freq" else getString(R.string.station_hint)
            } else {
                trackTitle.text = source.name
                trackArtist.text = getString(if (ts.connected) R.string.source_not_active else R.string.source_open_hint)
            }
            playButton.setImageResource(if (active) R.drawable.ic_radio_onair else R.drawable.ic_play)
            progressGroup.visibility = View.GONE
        } else {
            coverPlaceholder.setImageResource(R.drawable.ic_file)
            if (active) {
                trackTitle.text = tsTitle ?: source.name
                trackArtist.text = getString(R.string.usb_label)
            } else {
                trackTitle.text = source.name
                trackArtist.text = getString(if (ts.connected) R.string.source_not_active else R.string.source_open_hint)
            }
            playButton.setImageResource(if (active && tsPlaying) R.drawable.ic_pause else R.drawable.ic_play)
            if (active && tsTotal > 0) {
                // El reproductor del estéreo puede informar segundos o milisegundos.
                val factor = if (tsTotal > 20_000) 1L else 1000L
                val total = tsTotal * factor
                val cur = (tsCur * factor).coerceIn(0, total)
                progressGroup.visibility = View.VISIBLE
                progress.progress = (cur * 1000 / total).toInt()
                timeNow.text = formatTime(cur)
                timeTotal.text = formatTime(total)
            } else {
                progressGroup.visibility = View.GONE
            }
        }
    }

    private fun renderProgress() {
        if (demo) {
            renderDemoProgress()
            return
        }
        if (source.sessionPackage == null) return
        val duration = music.duration
        if (!music.hasSession || duration <= 0) {
            progressGroup.visibility = View.GONE
            return
        }
        progressGroup.visibility = View.VISIBLE
        val pos = music.position()
        if (!seeking) {
            progress.progress = (pos * 1000 / duration).toInt()
            timeNow.text = formatTime(pos)
        }
        timeTotal.text = formatTime(duration)
        if (musicFull) {
            if (!seeking) fullProgress.progress = progress.progress
            fullTimeNow.text = timeNow.text
            fullTimeTotal.text = timeTotal.text
            if (showLyrics) fullLyrics.setPosition(pos)
        }
    }

    // ---------- Música en grande ----------

    private var musicFull = false
    private var showLyrics = false
    private lateinit var fullCover: ImageView
    private lateinit var fullCoverPlaceholder: ImageView
    private lateinit var fullTitle: TextView
    private lateinit var fullArtist: TextView
    private lateinit var fullAlbum: TextView
    private lateinit var fullTitleSmall: TextView
    private lateinit var fullArtistSmall: TextView
    private lateinit var fullLyrics: LyricsView
    private lateinit var fullProgress: SeekBar
    private lateinit var fullTimeNow: TextView
    private lateinit var fullTimeTotal: TextView
    private lateinit var fullPlay: android.widget.ImageButton
    private var lyricsFor: String? = null

    private fun setupMusicFull() {
        fullCover = findViewById(R.id.full_cover)
        fullCoverPlaceholder = findViewById(R.id.full_cover_placeholder)
        fullTitle = findViewById(R.id.full_title)
        fullArtist = findViewById(R.id.full_artist)
        fullAlbum = findViewById(R.id.full_album)
        fullTitleSmall = findViewById(R.id.full_title_small)
        fullArtistSmall = findViewById(R.id.full_artist_small)
        fullLyrics = findViewById(R.id.full_lyrics)
        fullProgress = findViewById(R.id.full_progress)
        fullTimeNow = findViewById(R.id.full_time_now)
        fullTimeTotal = findViewById(R.id.full_time_total)
        fullPlay = findViewById(R.id.full_play)
        findViewById<View>(R.id.btn_music_full).setOnClickListener { setMusicFull(true) }
        findViewById<View>(R.id.btn_music_small).setOnClickListener { setMusicFull(false) }
        findViewById<View>(R.id.full_prev).setOnClickListener { skip(next = false) }
        findViewById<View>(R.id.full_next).setOnClickListener { skip(next = true) }
        fullPlay.setOnClickListener { playButton.performClick() }
        findViewById<View>(R.id.btn_lyrics).setOnClickListener {
            showLyrics = !showLyrics
            renderMusic()
        }
        fullLyrics.onSeek = { ms -> if (music.seekTo(ms)) handler.postDelayed({ renderProgress() }, 300) }
        noSeek(progress)
        noSeek(fullProgress)
    }

    /** Se está arrastrando la barra de progreso (ya no se puede: el Bluetooth del estéreo no adelanta). */
    private val seeking = false

    /** La barra solo muestra el avance: por Bluetooth el estéreo no deja adelantar la canción. */
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun noSeek(bar: SeekBar) {
        bar.thumb?.alpha = 0
        bar.setOnTouchListener { _, _ -> true }
    }

    /** Agranda la tarjeta de música a toda la pantalla (el dock queda). */
    private fun setMusicFull(on: Boolean) {
        if (on && fullMap) setFullMap(false)
        musicFull = on
        findViewById<View>(R.id.content_row).visibility = if (on) View.GONE else View.VISIBLE
        findViewById<View>(R.id.music_full).visibility = if (on) View.VISIBLE else View.GONE
        renderMusic()
    }

    private fun renderMusicFull(art: android.graphics.Bitmap?) {
        if (!musicFull) return
        fullCover.visibility = if (art != null) View.VISIBLE else View.GONE
        fullCoverPlaceholder.visibility = if (art != null) View.GONE else View.VISIBLE
        if (art != null) fullCover.setImageBitmap(art)
        fullTitle.text = trackTitle.text
        fullArtist.text = trackArtist.text
        fullAlbum.text = if (trackAlbum.visibility == View.VISIBLE) trackAlbum.text else ""
        fullTitleSmall.text = trackTitle.text
        fullArtistSmall.text = trackArtist.text
        fullPlay.setImageResource(if (music.isPlaying) R.drawable.ic_pause else R.drawable.ic_play)
        // Con letra: la portada se va y la letra ocupa el lugar del título (estilo Android Auto).
        findViewById<View>(R.id.full_cover_box).visibility = if (showLyrics) View.GONE else View.VISIBLE
        findViewById<View>(R.id.full_info).visibility = if (showLyrics) View.GONE else View.VISIBLE
        findViewById<View>(R.id.full_header_small).visibility = if (showLyrics) View.VISIBLE else View.INVISIBLE
        fullLyrics.visibility = if (showLyrics) View.VISIBLE else View.GONE
        findViewById<View>(R.id.btn_lyrics).alpha = if (showLyrics) 1f else 0.6f
        val hasTimes = music.hasSession && music.duration > 0
        fullProgress.visibility = if (hasTimes) View.VISIBLE else View.INVISIBLE
        if (showLyrics) renderLyrics()
    }

    private fun renderLyrics() {
        val title = music.title
        val artist = music.artist
        if (!music.hasSession || title.isNullOrBlank()) {
            lyricsFor = null
            fullLyrics.setMessage(getString(R.string.lyrics_none))
            return
        }
        val song = Lyrics.cached(this, artist, title)
        val id = "$artist|$title"
        if (song != null) {
            fullLyrics.setSong(song)
            lyricsFor = id
            fullLyrics.setPosition(music.position())
            return
        }
        if (lyricsFor == id + "?") return
        lyricsFor = id + "?"
        when {
            Lyrics.knownMissing(artist, title) -> fullLyrics.setMessage(getString(R.string.lyrics_none))
            online -> {
                fullLyrics.setMessage(getString(R.string.lyrics_searching))
                Lyrics.lookup(this, artist, title, music.album, music.duration, online) {
                    lyricsFor = null
                    renderMusic()
                }
            }
            else -> fullLyrics.setMessage(getString(R.string.lyrics_offline))
        }
    }

    private fun formatTime(ms: Long): String {
        val total = ms / 1000
        return String.format(locale, "%d:%02d", total / 60, total % 60)
    }

    /** Un paso de volumen. Igual que el deslizable (adjustStreamVolume no siempre anda en el estéreo). */
    private fun stepVolume(delta: Int) {
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val next = (audio.getStreamVolume(AudioManager.STREAM_MUSIC) + delta).coerceIn(0, max)
        try {
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, next, 0)
        } catch (e: Exception) {
        }
        volume.progress = next
    }

    private fun refreshVolume() {
        volume.progress = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
    }

    // ---------- Dock, reloj y conexión ----------

    private lateinit var dockItems: LinearLayout

    private fun setupDock() {
        // Se guarda la referencia: en modo OsmAnd la barra pasa a otra ventana.
        dockItems = findViewById(R.id.dock_items)
        renderDock()
    }

    /** Arma la barra según Ajustes (DockConfig). */
    private fun renderDock() {
        val d = resources.displayMetrics.density
        dockItems.removeAllViews()
        for (item in DockConfig.load(this)) {
            if (!item.visible) continue
            val box = LinearLayout(this)
            box.orientation = LinearLayout.VERTICAL
            box.gravity = Gravity.CENTER
            box.setBackgroundResource(R.drawable.bg_dock_item)
            box.minimumWidth = (58 * d).toInt()
            box.setPadding((6 * d).toInt(), 0, (6 * d).toInt(), 0)
            box.isClickable = true
            val icon = ImageView(this)
            icon.setImageDrawable(DockConfig.drawable(this, item))
            icon.scaleType = ImageView.ScaleType.FIT_CENTER
            icon.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            box.addView(icon, LinearLayout.LayoutParams((17 * d).toInt(), (17 * d).toInt()))
            val label = TextView(this)
            label.text = item.label
            label.setTextColor(getColor(R.color.text))
            label.textSize = 9f
            label.maxLines = 1
            val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lp.topMargin = (3 * d).toInt()
            box.addView(label, lp)
            box.setOnClickListener { openDockItem(item) }
            if (item.id in listOf(DockConfig.AUTO, DockConfig.MAPS, DockConfig.RADIO, DockConfig.PHONE)) {
                // Mantener apretado: elegir otra app para ese botón.
                box.setOnLongClickListener {
                    Dock.pick(this, item.id, item.label)
                    true
                }
            }
            val blp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, (44 * d).toInt())
            blp.marginStart = (3 * d).toInt()
            blp.marginEnd = (3 * d).toInt()
            dockItems.addView(box, blp)
        }
        fitWordmark()
    }

    /** La marca a la izquierda de la barra: solo en el diseño Mercedes y si quedan todos los accesos a la vista. */
    private fun fitWordmark() {
        val mark = findViewById<View>(R.id.wordmark) ?: return
        mark.visibility = View.GONE
        if (Prefs.style(this) != Prefs.STYLE_MERCEDES) return
        val items = dockItems
        items.post {
            val any = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
            var need = 0
            for (i in 0 until items.childCount) {
                val v = items.getChildAt(i)
                v.measure(any, any)
                val lp = v.layoutParams as LinearLayout.LayoutParams
                need += v.measuredWidth + lp.marginStart + lp.marginEnd
            }
            if (items.width - need >= 130 * resources.displayMetrics.density) mark.visibility = View.VISIBLE
            items.requestLayout()
        }
    }

    private fun openDockItem(item: DockConfig.Item) {
        val component = item.component
        if (component != null) {
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                .setComponent(ComponentName.unflattenFromString(component))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            try {
                startActivity(intent)
            } catch (e: Exception) {
                Toast.makeText(this, getString(R.string.dock_open_failed, item.label), Toast.LENGTH_SHORT).show()
            }
            return
        }
        when (item.id) {
            DockConfig.APPS -> startActivity(Intent(this, AppsActivity::class.java))
            DockConfig.SETTINGS -> startActivity(Intent(this, SettingsActivity::class.java))
            DockConfig.MUSIC -> openSource()
            // Con OsmAnd en el inicio, "Mapa" lo pone a pantalla completa.
            DockConfig.MAPS -> Dock.open(this, Dock.MAPS, item.label)
            else -> Dock.open(this, item.id, item.label)
        }
    }

    private fun updateClock() {
        // Fecha real aunque el estéreo diga 2007 (ver RealTime).
        val now = RealTime.date()
        clock.text = timeFormat.format(now)
        date.text = dateFormat.format(now)
        if (bottomCard == Prefs.CARD_CLOCK) {
            cardMain?.text = timeFormat.format(now)
            cardSub?.text = dateFormat.format(now)
        }
    }

    private fun setOnline(value: Boolean) {
        online = value
        if (value) Missing.process(this)
        statusWifi.setImageResource(if (value) R.drawable.ic_wifi else R.drawable.ic_wifi_off)
        navMap.offline = !value
        if (!value) {
            currentTemp = "--°"
            currentIcon = R.drawable.ic_cloud
            weatherTemp.text = currentTemp
            weatherIcon.setImageResource(R.drawable.ic_cloud)
        } else {
            weather.update(navMap.lastFix, true)
        }
    }

    private fun watchNetwork() {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val caps = cm.getNetworkCapabilities(cm.activeNetwork)
        setOnline(caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true)
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                val ok = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                runOnUiThread { setOnline(ok) }
            }

            override fun onLost(network: Network) {
                runOnUiThread { setOnline(false) }
            }
        }
        try {
            cm.registerDefaultNetworkCallback(callback)
            networkCallback = callback
        } catch (e: Exception) {
        }
    }

    private fun unwatchNetwork() {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        networkCallback?.let {
            try {
                cm.unregisterNetworkCallback(it)
            } catch (e: Exception) {
            }
        }
        networkCallback = null
    }

    override fun onResume() {
        super.onResume()
        offerPhoneApk()
        // El tema pudo cambiar en Ajustes.
        if (Theme.isNight(this) != startedNight || Prefs.style(this) != startedStyle) {
            recreate()
            return
        }
        renderDock()
        if (navMap.hasPermission()) CarService.start(this)
        renderPhone()
        resumedFully = true
        CallBox.onSmall = { fitBanner(); callCard?.let { placeCall(it) } }
        updateCallBox()
        // Los destinos pudieron cambiar desde Ajustes (destinos.txt).
        places = Places.load(this)
        savedPlaces = places.toList()
        renderBottomCard()
        handler.removeCallbacks(themeTick)
        handler.postDelayed(themeTick, 3000)
        handler.removeCallbacks(tick)
        handler.post(tick)
        refreshVolume()
        registerReceiver(volumeReceiver, IntentFilter("android.media.VOLUME_CHANGED_ACTION"))

        // La fuente pudo cambiar desde la lista de apps ("Agregar otra app de música").
        source = Sources.selected(this)
        music.preferredPackage = source.sessionPackage
        music.start()
        handler.removeCallbacks(tsTick)
        handler.post(tsTick)

        // Si se cargaron las calles sin conexión, el mapa cambia (nombres propios): se rearma.
        if (startedWithRoads != Roads.available(this)) {
            recreate()
            return
        }
        watchNetwork()
        findViewById<TextView>(R.id.where_to_hint).text = getString(R.string.where_to_hint_app, Dock.navigatorName(this))
        cameras.reloadIfCleared()
        navMap.start()
        Nav.listener = { runOnUiThread { renderNav() } }
        renderNav()
        renderPlaceDistances()
    }

    override fun onPause() {
        if (!resumedFully) {
            super.onPause()
            return
        }
        resumedFully = false
        CallBox.onSmall = null
        updateCallBox()
        handler.removeCallbacks(tick)
        handler.removeCallbacks(progressTick)
        handler.removeCallbacks(tsTick)
        handler.removeCallbacks(themeTick)
        unregisterReceiver(volumeReceiver)
        music.stop()
        unwatchNetwork()
        navMap.stop()
        Nav.listener = null
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean("musicFull", musicFull)
        outState.putBoolean("showLyrics", showLyrics)
    }

    override fun onDestroy() {
        if (!::ts.isInitialized) {
            super.onDestroy()
            return
        }
        handler.removeCallbacks(offerTick)
        try {
            unregisterReceiver(usbReceiver)
        } catch (e: Exception) {
        }
        ts.disconnect()
        cameras.release()
        PhoneLink.listeners.remove(phoneListener)
        PhoneLink.placesListeners.remove(placesListener)
        PhoneLink.onPhoneFix = null
        PhoneApk.onReady = null
        SoundWatch.onAlert = null
        DestWeather.onChange = null
        super.onDestroy()
    }

    // Es la pantalla de inicio: "atrás" cancela la elección de lugar y nada más.
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (pickingIndex != null) endPick()
        else if (musicFull) setMusicFull(false)
        else if (fullMap) setFullMap(false)
    }
}

package com.jsolaresc.launcher

import android.content.ComponentName
import android.content.Context
import android.media.AudioManager
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import org.json.JSONObject
import java.util.concurrent.Executors

/**
 * Detecta el Bluetooth colgado: la canción avanza, el volumen está arriba y el estéreo está en
 * Bluetooth, pero Android no está reproduciendo nada. Guarda el reporte solo (en el momento justo,
 * porque al apagar el auto se pierde todo) y avisa.
 *
 * Solo cuenta si antes, en este encendido, se vio sonar bien: así se sabe que en este estéreo
 * el dato "está sonando" es confiable.
 */
object SoundWatch {
    private const val EVERY = 3_000L
    /** Mientras se espera al celular: cada segundo cuenta para que suene y abra Android Auto antes. */
    private const val EVERY_ARRIVING = 1_000L
    private const val ASK_AFTER = 15_000L
    private const val ALERT_AFTER = 21_000L
    private const val QUIET_BETWEEN = 10 * 60_000L

    /** A2DP_SINK, AVRCP_CONTROLLER y HEADSET_CLIENT: los perfiles del lado del estéreo. */
    private val PROFILES = listOf(11 to "audio", 12 to "controles", 16 to "llamadas")

    /** Menos que esto sin Bluetooth es un corte (llamar a Android Auto lo corta un momento), no una llegada. */
    private const val AWAY = 45_000L
    private const val SETTLE = 8_000L
    /** Con los tres perfiles arriba ya no hay con qué chocar. */
    private const val SETTLE_ALL = 2_000L

    private val main = Handler(Looper.getMainLooper())
    private val work = Executors.newSingleThreadExecutor()
    private var app: Context? = null
    private var ts: TsCommon? = null
    private var goodSince = 0L
    private var heardOk = false
    private var silentSince = 0L
    private var asked = false
    private var lastAlert = -QUIET_BETWEEN
    private var lastProfiles = ""
    @Volatile private var phone: JSONObject? = null
    private var alerts = 0

    /** Avisar en pantalla (hilo principal); si no hay nadie escuchando, queda una notificación. */
    var onAlert: (() -> Unit)? = null

    fun start(ctx: Context) {
        if (app != null) return
        val a = ctx.applicationContext
        app = a
        ts = TsCommon(a).also { it.connect() }
        main.postDelayed(tick, EVERY_ARRIVING)
        // Que vaya armando el Wi-Fi mientras engancha el Bluetooth: el aviso de encendido de Android llega
        // recién a los 3 minutos.
        if (Dock.prepareAuto(a)) Diag.log("android auto", "se prepara para cuando llegue el celular")
    }

    fun stop() {
        main.removeCallbacks(tick)
        ts?.disconnect()
        ts = null
        app = null
    }

    fun onPhoneAudio(m: JSONObject) {
        phone = m
    }

    private val tick = object : Runnable {
        override fun run() {
            val ctx = app ?: return
            try {
                check(ctx)
            } catch (e: Exception) {
            }
            main.postDelayed(this, if (told && !btStart.busy) EVERY else EVERY_ARRIVING)
        }
    }

    private fun session(ctx: Context): MediaController? = try {
        (ctx.getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager)
            .getActiveSessions(ComponentName(ctx, MediaListener::class.java))
            .firstOrNull { it.packageName == Music.BT_PACKAGE }
    } catch (e: SecurityException) {
        null
    }

    private fun check(ctx: Context) {
        logProfiles()
        val now = SystemClock.elapsedRealtime()
        watchPhone(ctx, now)
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val mode = ts?.workMode()
        val session = session(ctx)
        startBluetooth(now, mode, am, session)
        val shouldSound = session?.playbackState?.state == PlaybackState.STATE_PLAYING &&
            am.getStreamVolume(AudioManager.STREAM_MUSIC) > 0 && am.mode == AudioManager.MODE_NORMAL &&
            (mode == null || mode == TsCommon.MODE_BT)
        if (!shouldSound) {
            goodSince = 0
            silentSince = 0
            return
        }
        if (am.isMusicActive) {
            if (goodSince == 0L) goodSince = now
            if (now - goodSince > 5_000) heardOk = true
            silentSince = 0
            return
        }
        goodSince = 0
        if (!heardOk) return
        if (silentSince == 0L) {
            silentSince = now
            asked = false
        }
        val silent = now - silentSince
        if (silent >= ASK_AFTER && !asked) {
            // Qué ve el celular en este momento: si está en volumen 0 o en pausa, no es un cuelgue.
            asked = true
            phone = null
            PhoneLink.sendAsync(JSONObject().put("t", "audio_get"))
        }
        if (silent >= ALERT_AFTER && now - lastAlert > QUIET_BETWEEN) {
            val p = phone
            if (p != null && (!p.optBoolean("playing", true) || p.optInt("vol", 1) == 0)) return
            lastAlert = now
            alert(ctx, silent, p)
        }
    }

    private val btStart = BtStart()

    /** Apenas engancha el audio del celular: fuente Bluetooth y Play, sin abrir la pantalla del estéreo. */
    private fun startBluetooth(now: Long, mode: Int?, am: AudioManager, session: MediaController?) {
        val playing = session?.playbackState?.state == PlaybackState.STATE_PLAYING
        when (btStart.step(now, connected(PROFILES[0].first), mode, playing, am.mode != AudioManager.MODE_NORMAL)) {
            BtStart.Act.SOURCE -> {
                ts?.enterMode(TsCommon.MODE_BT)
                Diag.log("sonido", "llegó el celular: fuente Bluetooth")
            }
            BtStart.Act.PLAY -> {
                // Sin acceso a la sesión, la misma tecla Play del frente.
                if (session != null) session.transportControls.play() else ts?.sendKey(TsCommon.KEY_PLAY)
                Diag.log("sonido", "llegó el celular: Play")
            }
            BtStart.Act.NONE -> {}
        }
    }

    private fun alert(ctx: Context, silent: Long, p: JSONObject?) {
        alerts++
        Diag.log("sonido", "la canción avanza y no suena hace ${silent / 1000} s · celular: ${p?.toString() ?: "no contestó"}")
        work.execute {
            try {
                val roots = Report.usbRoots()
                val text = Report.build(ctx, roots)
                Report.keepForPhone(ctx, text, "corte")
                Report.save(ctx, text, roots)
                PhoneLink.background { Report.sendPending(ctx) }
            } catch (e: Exception) {
                Diag.log("sonido", "no se pudo guardar el reporte: ${e.message}")
            }
        }
        val show = onAlert
        if (show != null) show() else notify(ctx)
    }

    /** Solo para la prueba en el emulador: como si se hubiera detectado un corte. */
    fun demo(ctx: Context) = alert(ctx.applicationContext, ALERT_AFTER, null)

    private fun notify(ctx: Context) {
        val nm = ctx.getSystemService(android.app.NotificationManager::class.java)
        nm.createNotificationChannel(
            android.app.NotificationChannel("sonido", ctx.getString(R.string.sound_channel), android.app.NotificationManager.IMPORTANCE_HIGH)
        )
        val open = android.app.PendingIntent.getActivity(ctx, 0, android.content.Intent(ctx, MainActivity::class.java), android.app.PendingIntent.FLAG_IMMUTABLE)
        nm.notify(
            8, android.app.Notification.Builder(ctx, "sonido").setSmallIcon(R.drawable.ic_car)
                .setContentTitle(ctx.getString(R.string.sound_title)).setContentText(ctx.getString(R.string.sound_text))
                .setContentIntent(open).setAutoCancel(true).build()
        )
    }

    /** Pausa, vuelve a pedir la fuente Bluetooth y play. Queda anotado si sirvió. */
    fun retry() {
        val ctx = app ?: return
        val c = session(ctx)
        c?.transportControls?.pause()
        main.postDelayed({
            ts?.enterMode(TsCommon.MODE_BT)
            session(ctx)?.transportControls?.play()
        }, 1200)
        main.postDelayed({
            val ok = (ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager).isMusicActive
            Diag.log("sonido", "reintento: ${if (ok) "volvió a sonar" else "sigue sin sonar"}")
            if (!ok) android.widget.Toast.makeText(ctx, R.string.sound_retry_failed, android.widget.Toast.LENGTH_LONG).show()
        }, 8_000)
    }

    private fun profiles(): String = try {
        val names = mapOf(0 to "no", 1 to "conectando", 2 to "sí", 3 to "desconectando")
        val a = android.bluetooth.BluetoothAdapter.getDefaultAdapter()
        if (a == null) "sin Bluetooth"
        else PROFILES.joinToString(" · ") { (id, n) ->
            @Suppress("MissingPermission")
            val s = a.getProfileConnectionState(id)
            "$n ${names[s] ?: s}"
        }
    } catch (e: Exception) {
        "?"
    }

    private fun logProfiles() {
        val p = profiles()
        if (p != lastProfiles) {
            lastProfiles = p
            Diag.log("bluetooth", p)
        }
    }

    private var seenAt = 0L
    private var allAt = 0L
    private var goneAt = 0L
    private var told = false

    /** Llegó el celular al auto: Android Auto conecta solo, sin tocar nada. */
    private fun watchPhone(ctx: Context, now: Long) {
        if (!phoneHere()) {
            seenAt = 0
            allAt = 0
            if (goneAt == 0L) goneAt = now
            if (now - goneAt > AWAY) told = false
            return
        }
        goneAt = 0
        if (seenAt == 0L) seenAt = now
        if (told || now - seenAt < SETTLE) {
            if (told || !PROFILES.all { (id, _) -> connected(id) }) return
            if (allAt == 0L) allAt = now
            if (now - allAt < SETTLE_ALL) return
        }
        told = true
        if (Dock.tellAutoPhone(ctx)) Diag.log("android auto", "llegó el celular: se lo llama")
    }

    private fun phoneHere() = PROFILES.any { (id, _) -> connected(id) }

    @Suppress("MissingPermission")
    private fun connected(profile: Int): Boolean = try {
        android.bluetooth.BluetoothAdapter.getDefaultAdapter()?.getProfileConnectionState(profile) ==
            android.bluetooth.BluetoothProfile.STATE_CONNECTED
    } catch (e: Exception) {
        false
    }

    /** Para el reporte. */
    fun describe(): String =
        "Detector de cortes: ${if (heardOk) "calibrado" else "todavía no oyó música en este encendido"} · cortes detectados: $alerts · Bluetooth: ${profiles()}"
}

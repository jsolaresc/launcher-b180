package com.jsolaresc.celular

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.io.BufferedReader
import java.io.Closeable
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.Executors

/**
 * Conexión con el launcher del estéreo por Bluetooth (al lado de la música). El celular se conecta
 * al estéreo elegido; si se corta, reintenta cada 15 s. Una línea JSON por mensaje.
 */
object Link {
    val UUID_LINK: UUID = UUID.fromString("6f5b1a80-b180-4c0a-9d1e-5a1d0c0b1801")

    @Volatile var connected = false
        private set
    @Volatile var connectedAt = 0L
        private set
    @Volatile var status: String = "Sin conectar"
        private set
    val listeners = mutableListOf<() -> Unit>()

    /** Para revisar: cuántas indicaciones de Maps se mandaron al estéreo. */
    @Volatile var navSent = 0

    /** Para revisar: el último pedido que llegó del estéreo y a qué hora. */
    @Volatile var lastMessage: String? = null
        private set

    private val main = Handler(Looper.getMainLooper())
    private val work = Executors.newSingleThreadExecutor()
    private var thread: Thread? = null
    @Volatile private var running = false
    @Volatile private var socket: Closeable? = null
    @Volatile private var out: OutputStream? = null
    private lateinit var app: Context
    private lateinit var store: Store

    /** Mensajes del estéreo (en el hilo principal). */
    var onMessage: ((JSONObject) -> Unit)? = null

    /** Cambió algo que muestra la pantalla (por ejemplo, el destino). */
    fun refresh() = main.post { listeners.toList().forEach { it() } }

    private fun changed(s: String) {
        status = s
        main.post { listeners.toList().forEach { it() } }
    }

    fun start(ctx: Context) {
        app = ctx.applicationContext
        CrashLog.install(app)
        store = Store(app)
        if (running) return
        running = true
        thread = Thread({ loop() }, "link").apply { isDaemon = true; start() }
    }

    fun stop() {
        running = false
        try { socket?.close() } catch (e: Exception) {}
    }

    /** Cambió el estéreo elegido: se reconecta ya. */
    fun reconnect() {
        try { socket?.close() } catch (e: Exception) {}
        thread?.interrupt()
    }

    @SuppressLint("MissingPermission")
    private fun loop() {
        while (running) {
            val addr = store.stereoAddress
            val adapter = BluetoothAdapter.getDefaultAdapter()
            when {
                // Emulador (sin Bluetooth): las dos apps de prueba se hablan por la red interna.
                BuildConfig.DEBUG && adapter?.isEnabled != true -> try {
                    val s = java.net.Socket("127.0.0.1", 18180)
                    session(s.getInputStream(), s.getOutputStream(), s)
                } catch (e: Exception) {
                    changed("Esperando al estéreo")
                }
                adapter == null -> changed("Este celular no tiene Bluetooth")
                !adapter.isEnabled -> changed("Bluetooth apagado")
                addr == null -> changed("Elegí el estéreo")
                else -> try {
                    val dev = adapter.getRemoteDevice(addr)
                    changed("Buscando el estéreo…")
                    val s = dev.createRfcommSocketToServiceRecord(UUID_LINK)
                    // cancelDiscovery() pide el permiso de buscar equipos (BLUETOOTH_SCAN), que no hace falta.
                    try { adapter.cancelDiscovery() } catch (e: SecurityException) {}
                    s.connect()
                    session(s.inputStream, s.outputStream, s)
                } catch (e: SecurityException) {
                    changed("Falta el permiso de Bluetooth")
                } catch (e: Exception) {
                    changed("Esperando al estéreo")
                }
            }
            try { Thread.sleep(15_000) } catch (e: InterruptedException) {}
        }
    }

    private fun session(input: InputStream, output: OutputStream, s: Closeable) {
        socket = s
        out = output
        connectedAt = System.currentTimeMillis()
        connected = true
        changed("Conectado")
        CarWidget.update(app)
        // La hora, para que el estéreo no muestre ni use la fecha de 2007 hasta que enganche el GPS.
        send(JSONObject().put("t", "time").put("ms", System.currentTimeMillis()))
        // GPS del celular para el auto hasta que el del estéreo enganche.
        main.post { GpsShare.start(app) }
        try {
            val r = BufferedReader(InputStreamReader(input, Charsets.UTF_8))
            while (running) {
                val line = r.readLine() ?: break
                val m = try { JSONObject(line) } catch (e: Exception) { continue }
                if (m.optString("t") == "pos") {
                    store.setCarPos(m.getDouble("lat"), m.getDouble("lon"), System.currentTimeMillis())
                }
                val type = m.optString("t")
                if (type != "pos") lastMessage = type + " · " + java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date())
                main.post {
                    try { CarMessages.handle(app, m) } catch (e: Exception) {}
                    if (type != "pos") refresh()
                    onMessage?.invoke(m)
                }
            }
        } catch (e: Exception) {
        }
        try { s.close() } catch (e: Exception) {}
        socket = null
        out = null
        connected = false
        main.post { GpsShare.stop(app) }
        changed("Esperando al estéreo")
        CarWidget.update(app)
        // Se cortó con el auto. Puede ser solo la conexión de la app (el auto sigue prendido):
        // se espera 40 s y se confirma que el celular ya no está conectado al estéreo por Bluetooth
        // (música / llamadas). Recién ahí se guarda la ubicación y se avisa.
        main.postDelayed({
            if (!connected && !stereoAudioConnected()) {
                // La última posición guardada, aunque sea de la conexión anterior (el launcher se reinició).
                if (store.carAt > store.parkAt && System.currentTimeMillis() - store.carAt < 6 * 60_000L) {
                    store.park(store.carLat, store.carLon, System.currentTimeMillis())
                    Parking.parked(app)
                }
                Trips.finish(app)
            }
        }, 40_000)
    }

    /** ¿El celular sigue conectado al estéreo para música o llamadas? (= el auto está prendido) */
    @SuppressLint("MissingPermission")
    private fun stereoAudioConnected(): Boolean = try {
        val a = BluetoothAdapter.getDefaultAdapter()
        a != null && a.isEnabled && (
            a.getProfileConnectionState(android.bluetooth.BluetoothProfile.A2DP) == android.bluetooth.BluetoothProfile.STATE_CONNECTED ||
                a.getProfileConnectionState(android.bluetooth.BluetoothProfile.HEADSET) == android.bluetooth.BluetoothProfile.STATE_CONNECTED
            )
    } catch (e: Exception) {
        false
    }

    /** Manda ya, en este hilo; false si no se pudo. */
    fun sendNow(line: String): Boolean {
        val o = out ?: return false
        return try {
            synchronized(this) {
                o.write((line.replace("\n", " ") + "\n").toByteArray(Charsets.UTF_8))
                o.flush()
            }
            true
        } catch (e: Exception) {
            false
        }
    }

    fun send(m: JSONObject) {
        work.execute {
            val o = out ?: return@execute
            try {
                synchronized(this) {
                    o.write((m.toString() + "\n").toByteArray(Charsets.UTF_8))
                    o.flush()
                }
            } catch (e: Exception) {
            }
        }
    }
}

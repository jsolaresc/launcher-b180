package com.jsolaresc.auto

import com.andrerinas.openheadunit.connection.CommManager
import com.andrerinas.openheadunit.connection.ConnectionPriorityPolicy
import com.andrerinas.openheadunit.utils.AppLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket

/**
 * El otro camino para conectar sin cable, que no usa Bluetooth: el celular está en el Wi-Fi del estéreo
 * y tiene prendido el servidor de Android Auto (Ajustes de Android Auto, modo desarrollador). Mientras se
 * llama al celular también se lo busca por acá, y se usa lo que conteste primero.
 */
class WifiServer(private val comm: CommManager, private val scope: CoroutineScope) {
    /** El celular ya entró al Wi-Fi del estéreo. */
    @Volatile var joined = false
        private set
    private var job: Job? = null

    fun start() {
        if (job?.isActive == true) return
        joined = false
        job = scope.launch(Dispatchers.IO) {
            var round = 0
            while (isActive) {
                if (comm.isConnected) return@launch
                if (round++ % 5 == 0) knock()
                val peers = peers(try { File(ARP).readText() } catch (e: Exception) { "" })
                if (peers.isNotEmpty() != joined) {
                    joined = peers.isNotEmpty()
                    AppLog.i("Conectar: ${if (joined) "el celular entró al" else "no hay nadie en el"} Wi-Fi del estéreo")
                }
                if (!comm.isBusy) for (ip in peers) if (dial(ip)) break
                delay(3_000)
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        joined = false
    }

    /** El servidor atiende una sola conexión: la que se abre para probar es la que se usa. */
    private suspend fun dial(ip: String): Boolean {
        val s = Socket()
        try {
            s.connect(InetSocketAddress(ip, PORT), 700)
        } catch (e: Exception) {
            s.close()
            return false
        }
        if (comm.isBusy) { s.close(); return true }
        AppLog.i("Conectar: el servidor de Android Auto del celular contestó por Wi-Fi")
        // Aparte: la pantalla se cierra apenas conecta y no tiene que llevarse la conexión.
        CoroutineScope(Dispatchers.IO).launch { comm.connect(s, ConnectionPriorityPolicy.Tier.USER, ip to PORT) }.join()
        // Si aceptó y se quedó mudo, insistir enseguida lo traba más.
        delay(20_000)
        return true
    }

    /** Un paquete a cada dirección posible, para que el estéreo sepa quién está. */
    private fun knock() = try {
        DatagramSocket().use { u ->
            for (i in 2..254) u.send(DatagramPacket(ByteArray(1), 1, InetAddress.getByAddress(byteArrayOf(192.toByte(), 168.toByte(), 49, i.toByte())), 9))
        }
    } catch (e: Exception) {
        // Todavía no hay red.
    }

    companion object {
        private const val ARP = "/proc/net/arp"
        private const val PORT = 5277

        /** Equipos que contestaron en la red del Wi-Fi Direct (siempre 192.168.49.x). */
        fun peers(arp: String): List<String> = arp.lineSequence().map { it.trim().split(Regex("\\s+")) }
            .filter { it.size >= 6 && it[0].startsWith("192.168.49.") && it[0] != "192.168.49.1" && it[2] == "0x2" }
            .map { it[0] }.toList()
    }
}

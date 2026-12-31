package com.jsolaresc.auto

import org.junit.Assert.assertEquals
import org.junit.Test

class WifiServerTest {
    @Test
    fun soloLosQueContestaronEnElWifiDelEstereo() {
        val arp = """IP address       HW type     Flags       HW address            Mask     Device
192.168.49.37    0x1         0x2         02:00:00:00:00:01     *        p2p0
192.168.49.38    0x1         0x0         00:00:00:00:00:00     *        p2p0
192.168.1.10     0x1         0x2         02:00:00:00:00:02     *        wlan0
"""
        assertEquals(listOf("192.168.49.37"), WifiServer.peers(arp))
        assertEquals(emptyList<String>(), WifiServer.peers(""))
    }
}

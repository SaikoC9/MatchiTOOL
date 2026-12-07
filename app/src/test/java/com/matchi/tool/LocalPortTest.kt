package com.matchi.tool

import java.net.ServerSocket
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalPortTest {
    @Test fun openWhileListening() {
        ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")).use {
            assertTrue(LocalPort.isOpen("127.0.0.1", it.localPort, 500))
        }
    }

    @Test fun closedAfterTheListenerStops() {
        val port = ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")).use { it.localPort }
        assertFalse(LocalPort.isOpen("127.0.0.1", port, 500))
    }
}

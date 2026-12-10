package com.matchi.tool

import java.net.InetSocketAddress
import java.net.Socket

object LocalPort {
    fun isOpen(host: String, port: Int, timeoutMs: Int): Boolean = try {
        Socket().use { it.connect(InetSocketAddress(host, port), timeoutMs); true }
    } catch (_: Exception) { false }
}

package com.matchi.tool

import android.content.Context
import io.ktor.server.application.*
import io.ktor.server.engine.*
import io.ktor.server.netty.Netty

internal class KtorHost(private val ctx: Context, private val port: Int, private val bind: String = "0.0.0.0") {
    @Volatile private var server: EmbeddedServer<*, *>? = null

    val running: Boolean get() = server != null

    fun start(destroyed: () -> Boolean = { false }, module: Application.() -> Unit): Boolean {
        Tls.ready = false
        val keys = Tls.softwareKeyStore(ctx)
        if (keys != null) for (protos in protocolSets()) {
            if (destroyed()) return false
            Tls.active = true
            if (!listen(keys, protos, destroyed, module)) { Tls.active = false; return false }
            if (Tls.selfTest(port)) { Tls.ready = true; LogCatcher.log("INFO", "KtorHost", "Web host listening on port $port (https, ${Tls.keySource} key, ${protos.joinToString("+")})"); return true }
            LogCatcher.log("WARNING", "KtorHost", "HTTPS handshake failed (${protos.joinToString("+")}); trying the next option")
            stop()
            try { Thread.sleep(500) } catch (_: InterruptedException) { Thread.currentThread().interrupt(); Tls.active = false; return false }
        }
        if (destroyed()) return false
        LogCatcher.log("WARNING", "KtorHost", "HTTPS did not work; starting plain HTTP")
        Tls.active = false
        if (!listen(null, emptyList(), destroyed, module)) return false
        Tls.ready = true
        LogCatcher.log("INFO", "KtorHost", "Web host listening on port $port (http)")
        return true
    }

    fun stop() {
        val s = server
        server = null
        try { s?.stop(300, 1500) } catch (e: Exception) { Quiet.note("KtorHost.stop", e) }
    }

    private fun listen(keys: Tls.SoftKeys?, protos: List<String>, destroyed: () -> Boolean, module: Application.() -> Unit): Boolean {
        for (attempt in 1..8) {
            if (destroyed()) return false
            val s = build(keys, protos, module)
            try {
                s.start(wait = false)
                server = s
                return true
            } catch (e: Exception) {
                LogCatcher.log("WARNING", "KtorHost", "Web host start failed (attempt $attempt): ${e.message}")
                try { s.stop(0, 0) } catch (e2: Exception) { Quiet.note("KtorHost.listen", e2) }
                try { Thread.sleep(700) } catch (_: InterruptedException) { Thread.currentThread().interrupt(); return false }
            }
        }
        return false
    }

    private fun build(keys: Tls.SoftKeys?, protos: List<String>, module: Application.() -> Unit): EmbeddedServer<*, *> {
        val p = port
        val b = bind
        return embeddedServer(Netty, environment = applicationEnvironment { }, configure = {
            connectionGroupSize = 1; workerGroupSize = 2; callGroupSize = 4
            enableHttp2 = false
            if (keys != null) sslConnector(keyStore = keys.keyStore, keyAlias = keys.alias, keyStorePassword = { keys.password }, privateKeyPassword = { keys.password }) {
                host = b; port = p; enabledProtocols = protos
            } else connector { host = b; port = p }
        }, module = module)
    }

    /** TLS 1.3 only where this device has it. Never TLS 1.0/1.1. */
    private fun protocolSets(): List<List<String>> {
        val supported: Set<String> = try { javax.net.ssl.SSLContext.getDefault().supportedSSLParameters.protocols.toSet() } catch (e: Exception) { Quiet.note("KtorHost.protocols", e); emptySet<String>() }
        val first = listOf("TLSv1.3", "TLSv1.2").filter { it in supported }.ifEmpty { listOf("TLSv1.2") }
        return listOf(first, listOf("TLSv1.2")).distinct()
    }
}

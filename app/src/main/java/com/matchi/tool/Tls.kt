package com.matchi.tool

import android.content.Context
import android.util.Log
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetSocketAddress
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.spec.PKCS8EncodedKeySpec
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.security.cert.X509Certificate
import java.util.Date
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

object Tls {
    private const val SW_ALIAS = "matchitool_sw"
    private val SW_PASS = "matchi".toCharArray()
    @Volatile var active = false

    @Volatile var ready = false
    val scheme: String get() = if (active) "https" else "http"

    @Volatile var keySource = ""

    @Volatile private var servedCertDer: ByteArray? = null

    class SoftKeys(val keyStore: KeyStore, val alias: String, val password: CharArray)

    fun softwareKeyStore(ctx0: Context): SoftKeys? = try {
        val dir = ctx0.filesDir
        val keyF = File(dir, "tls_sw.key"); val crtF = File(dir, "tls_sw.crt")
        var cert: X509Certificate? = null
        var priv: java.security.PrivateKey? = null
        val wanted = wantedIps(ctx0)
        var known = emptySet<String>()
        try {
            if (keyF.isFile && crtF.isFile) {
                cert = CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(crtF.readBytes())) as X509Certificate
                priv = KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(keyF.readBytes()))
                known = certIps(cert)
                if (cert.notAfter.time - System.currentTimeMillis() < 30L * 24 * 3600 * 1000) { cert = null; priv = null }
                else if (!sanCovers(certIps(cert), wanted)) { cert = null; priv = null }
            }
        } catch (e: Exception) { Quiet.note("Tls.loadCert", e); cert = null; priv = null }
        if (cert == null || priv == null) {
            val kp: KeyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048, SecureRandom()) }.generateKeyPair()
            val der = selfSignedCert(kp, (wanted + known).distinct().take(8))
            cert = CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(der)) as X509Certificate
            priv = kp.private
            writePrivate(keyF, priv.encoded); writePrivate(crtF, der)
        }
        val pw = SW_PASS.copyOf()
        val ks = KeyStore.getInstance("PKCS12").apply { load(null, null); setKeyEntry(SW_ALIAS, priv, pw, arrayOf(cert)) }
        servedCertDer = cert.encoded
        keySource = "software"
        SoftKeys(ks, SW_ALIAS, pw)
    } catch (e: Exception) {
        LogCatcher.log("WARNING", "Tls", "TLS setup (software key) failed: ${e.javaClass.simpleName}: ${e.message}")
        null
    }

    private fun writePrivate(f: File, data: ByteArray) {
        val t = File(f.parentFile, f.name + ".new")
        t.writeBytes(data)
        t.setReadable(false, false); t.setWritable(false, false); t.setReadable(true, true); t.setWritable(true, true)
        if (!t.renameTo(f)) { f.delete(); if (!t.renameTo(f)) throw java.io.IOException("cannot save ${f.name}") }
    }

    private fun der(tag: Int, body: ByteArray): ByteArray {
        val o = ByteArrayOutputStream()
        o.write(tag)
        val n = body.size
        when {
            n < 0x80 -> o.write(n)
            n < 0x100 -> { o.write(0x81); o.write(n) }
            n < 0x10000 -> { o.write(0x82); o.write(n shr 8); o.write(n and 0xff) }
            else -> { o.write(0x83); o.write(n shr 16); o.write((n shr 8) and 0xff); o.write(n and 0xff) }
        }
        o.write(body)
        return o.toByteArray()
    }
    private fun cat(vararg p: ByteArray): ByteArray { val o = ByteArrayOutputStream(); p.forEach { o.write(it) }; return o.toByteArray() }
    private fun utc(ms: Long): ByteArray {
        val f = SimpleDateFormat("yyMMddHHmmss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        return der(0x17, f.format(Date(ms)).toByteArray(Charsets.US_ASCII))
    }

    private val ipv4 = Regex("^(25[0-5]|2[0-4][0-9]|1[0-9]{2}|[1-9]?[0-9])(\\.(25[0-5]|2[0-4][0-9]|1[0-9]{2}|[1-9]?[0-9])){3}$")

    fun wantedIps(ctx: Context): List<String> {
        val found = linkedSetOf("127.0.0.1")
        try { found.add(Prefs.zteHost(ctx).substringBefore(':')) } catch (e: Exception) { Quiet.note("Tls.wantedIps", e) }
        try { found.add(HostControl.webAddress(ctx).substringBefore(':')) } catch (e: Exception) { Quiet.note("Tls.wantedIps", e) }
        return found.filter { ipv4.matches(it) }
    }

    fun certIps(cert: X509Certificate): Set<String> = try {
        cert.subjectAlternativeNames.orEmpty().filter { it[0] == 7 }.map { it[1].toString() }.toSet()
    } catch (e: Exception) { Quiet.note("Tls.certIps", e); emptySet() }

    fun sanCovers(have: Set<String>, wanted: Collection<String>): Boolean = have.isNotEmpty() && have.containsAll(wanted)

    private fun extensions(ips: List<String>): ByteArray {
        if (ips.isEmpty()) return ByteArray(0)
        val names = ips.map { ip -> der(0x87, ByteArray(4) { ip.split(".")[it].toInt().toByte() }) }
        val san = der(0x30, cat(der(0x06, byteArrayOf(0x55, 0x1d, 0x11)), der(0x04, der(0x30, cat(*names.toTypedArray())))))
        val serverAuth = byteArrayOf(0x2b, 0x06, 0x01, 0x05, 0x05, 0x07, 0x03, 0x01)
        val eku = der(0x30, cat(der(0x06, byteArrayOf(0x55, 0x1d, 0x25)), der(0x04, der(0x30, der(0x06, serverAuth)))))
        return der(0xa3, der(0x30, cat(san, eku)))
    }

    fun selfSignedCert(kp: KeyPair, ips: List<String> = emptyList()): ByteArray {
        val now = System.currentTimeMillis()
        val sigAlg = der(0x30, cat(der(0x06, byteArrayOf(0x2a, 0x86.toByte(), 0x48, 0x86.toByte(), 0xf7.toByte(), 0x0d, 0x01, 0x01, 0x0b)), der(0x05, ByteArray(0))))   // sha256WithRSAEncryption
        val name = der(0x30, der(0x31, der(0x30, cat(der(0x06, byteArrayOf(0x55, 0x04, 0x03)), der(0x0c, "MatchiTOOL".toByteArray(Charsets.UTF_8))))))
        val serial = ByteArray(16).also { SecureRandom().nextBytes(it); it[0] = ((it[0].toInt() and 0x3f) or 0x40).toByte() }   // positive, no leading zero
        val validity = der(0x30, cat(utc(now - 24L * 3600 * 1000), utc(now + 3650L * 24 * 3600 * 1000)))
        val tbs = der(0x30, cat(
            der(0xa0, der(0x02, byteArrayOf(2))),   // version v3
            der(0x02, serial), sigAlg, name, validity, name, kp.public.encoded, extensions(ips)))
        val sig = Signature.getInstance("SHA256withRSA").apply { initSign(kp.private); update(tbs) }.sign()
        return der(0x30, cat(tbs, sigAlg, der(0x03, cat(byteArrayOf(0), sig))))
    }

    fun selfTest(port: Int): Boolean = try {
        val pinned = servedCertDer ?: throw java.security.cert.CertificateException("no server certificate recorded")
        val pinnedOnly = object : X509TrustManager {
            override fun checkClientTrusted(c: Array<X509Certificate>?, a: String?) { throw java.security.cert.CertificateException("client certificates are not used") }
            override fun checkServerTrusted(c: Array<X509Certificate>?, a: String?) {
                val leaf = c?.firstOrNull() ?: throw java.security.cert.CertificateException("server sent no certificate")
                if (!leaf.encoded.contentEquals(pinned)) throw java.security.cert.CertificateException("server certificate is not the one this app made")
            }
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        val ctx = SSLContext.getInstance("TLS").apply { init(null, arrayOf(pinnedOnly), SecureRandom()) }
        (ctx.socketFactory.createSocket() as SSLSocket).use { s ->
            s.soTimeout = 5000
            s.connect(InetSocketAddress("127.0.0.1", port), 3000)
            s.startHandshake()
            LogCatcher.log("INFO", "Tls", "TLS self-test ok (${keySource}, ${s.session.protocol}, ${s.session.cipherSuite})")
            true
        }
    } catch (e: Exception) {
        LogCatcher.log("WARNING", "Tls", "TLS self-test failed: ${e.javaClass.simpleName}: ${e.message}" + (e.cause?.let { " (cause: ${it.javaClass.simpleName}: ${it.message})" } ?: ""))
        false
    }
}

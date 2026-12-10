package com.matchi.tool

import java.io.ByteArrayInputStream
import java.security.KeyPairGenerator
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TlsCertTest {
    private fun cert(ips: List<String>): X509Certificate {
        val kp = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val der = Tls.selfSignedCert(kp, ips)
        return CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(der)) as X509Certificate
    }

    @Test fun certListsTheGivenAddresses() {
        val c = cert(listOf("127.0.0.1", "192.168.0.1"))
        assertEquals(setOf("127.0.0.1", "192.168.0.1"), Tls.certIps(c))
        c.checkValidity()
    }

    @Test fun certWithoutAddressesHasNoSan() {
        assertTrue(Tls.certIps(cert(emptyList())).isEmpty())
    }

    @Test fun certKeepsItsServerAuthUse() {
        assertEquals(listOf("1.3.6.1.5.5.7.3.1"), cert(listOf("192.168.0.1")).extendedKeyUsage)
    }

    @Test fun certIsSelfSignedAndVerifies() {
        val c = cert(listOf("192.168.0.1"))
        c.verify(c.publicKey)
    }

    @Test fun oldCertWithoutSanIsReplaced() {
        assertFalse(Tls.sanCovers(emptySet(), listOf("192.168.0.1")))
    }

    @Test fun certIsKeptWhileItCoversTheAddresses() {
        assertTrue(Tls.sanCovers(setOf("127.0.0.1", "192.168.0.1", "10.0.0.1"), listOf("127.0.0.1", "192.168.0.1")))
    }

    @Test fun certIsReplacedWhenTheHotspotAddressChanges() {
        assertFalse(Tls.sanCovers(setOf("127.0.0.1", "192.168.0.1"), listOf("127.0.0.1", "192.168.43.1")))
    }
}

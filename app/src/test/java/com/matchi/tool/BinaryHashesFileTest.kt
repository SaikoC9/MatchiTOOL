package com.matchi.tool

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class BinaryHashesFileTest {
    private fun binDir(): File {
        var dir: File? = File(System.getProperty("user.dir")).absoluteFile
        while (dir != null) {
            for (rel in listOf("app/src/main/assets/bin", "src/main/assets/bin")) {
                val d = File(dir, rel)
                if (d.isDirectory) return d
            }
            dir = dir.parentFile
        }
        throw AssertionError("assets/bin not found from ${System.getProperty("user.dir")}")
    }

    @Test fun everyBundledToolIsListed() {
        val want = listOf("curl", "jq", "matchi-doctor", "matchi-guard", "matchi-sampler", "sendat", "sha256", "zreq") + (if (File(binDir(), "iperf3").isFile) listOf("iperf3") else emptyList())
        assertEquals(want.sorted(), BinaryHashes.names().sorted())
    }

    @Test fun everyHashLooksLikeSha256() {
        for (name in BinaryHashes.names()) {
            val h = BinaryHashes.expected(name)
            assertNotNull(name, h)
            assertTrue("$name: $h", Regex("^[0-9a-f]{64}$").matches(h!!))
        }
    }

    @Test fun theListMatchesTheFilesInTheApk() {
        val dir = binDir()
        for (name in BinaryHashes.names()) {
            assertEquals("$name in assets/bin is not the one BinaryHashes.kt was made from (run scripts/gen_binary_hashes.py)",
                BinaryHashes.expected(name), BinaryGuard.hashFile(File(dir, name)))
        }
    }

    @Test fun anUnlistedNameHasNoHash() {
        assertEquals(null, BinaryHashes.expected("imei_apply.sh"))
    }
}

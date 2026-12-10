package com.matchi.tool

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ScrcpyServerAssetTest {
    private fun jar(): File {
        var dir: File? = File(System.getProperty("user.dir")).absoluteFile
        while (dir != null) {
            for (rel in listOf("app/src/main/assets/", "src/main/assets/")) {
                val f = File(dir, rel + ScrcpyServer.ASSET)
                if (f.isFile) return f
            }
            dir = dir.parentFile
        }
        throw AssertionError("${ScrcpyServer.ASSET} not found from ${System.getProperty("user.dir")}")
    }

    @Test fun theJarMatchesThePinnedHash() {
        assertEquals("assets/${ScrcpyServer.ASSET} is not scrcpy-server ${ScrcpyServer.VERSION}",
            ScrcpyServer.SHA256, BinaryGuard.hashFile(jar()))
    }

    @Test fun theHashLooksLikeSha256() {
        assertTrue(Regex("^[0-9a-f]{64}$").matches(ScrcpyServer.SHA256))
    }

    @Test fun theJarIsNotInTheExecutableList() {
        assertTrue(!BinaryHashes.names().contains("scrcpy-server"))
    }
}

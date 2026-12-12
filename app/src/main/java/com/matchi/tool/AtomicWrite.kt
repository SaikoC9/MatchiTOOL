package com.matchi.tool

import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

object AtomicWrite {
    const val SUFFIX = ".tmp"

    fun write(target: File, bytes: ByteArray) {
        val tmp = File(target.parentFile, target.name + SUFFIX)
        try {
            FileOutputStream(tmp).use { out ->
                out.write(bytes)
                out.flush()
                out.fd.sync()
            }
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (e: Exception) {
            tmp.delete()
            throw e
        }
    }

    fun cleanStale(dir: File) {
        dir.listFiles { f -> f.isFile && f.name.endsWith(SUFFIX) }?.forEach { it.delete() }
    }
}

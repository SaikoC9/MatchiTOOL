package com.matchi.tool

import java.io.File
import java.io.InputStream
import java.nio.file.attribute.PosixFilePermission
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

object BinaryGuard {
    enum class Verdict { OK, MISSING, MISMATCH, UNKNOWN }

    fun verdict(name: String, actual: String?, table: Map<String, String> = BinaryHashes.table()): Verdict {
        val want = table[name] ?: return Verdict.UNKNOWN
        return when {
            actual == null -> Verdict.MISSING
            actual.equals(want, ignoreCase = true) -> Verdict.OK
            else -> Verdict.MISMATCH
        }
    }

    fun hashStream(input: InputStream): String {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(65536)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            md.update(buf, 0, n)
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    fun hashFile(f: File): String? {
        if (!f.isFile) return null
        return try { f.inputStream().use { hashStream(it) } } catch (e: Exception) { Quiet.note("BinaryGuard.hashFile", e); null }
    }

    private val refused = ConcurrentHashMap<String, String>()

    fun refuse(name: String, why: String) { refused[name] = why }
    fun clearRefusal(name: String) { refused.remove(name) }
    fun refusals(): Map<String, String> = refused.toSortedMap()
    fun resetForTest() { refused.clear(); stamps.clear() }

    private val stamps = ConcurrentHashMap<String, Pair<Long, Long>>()

    fun isStamped(name: String, size: Long, modified: Long): Boolean = stamps[name] == (size to modified)
    fun stamp(name: String, size: Long, modified: Long) { stamps[name] = size to modified }
    fun unstamp(name: String) { stamps.remove(name) }

    fun othersCanWrite(perms: Set<PosixFilePermission>): Boolean =
        PosixFilePermission.GROUP_WRITE in perms || PosixFilePermission.OTHERS_WRITE in perms

    fun folderOpenToOthers(perms: Set<PosixFilePermission>): Boolean = PosixFilePermission.OTHERS_WRITE in perms

    /** One line for Full diagnose. */
    fun reportLine(name: String, verdict: Verdict, refusal: String?): String = when {
        refusal != null -> "$name: REFUSED - $refusal"
        verdict == Verdict.OK -> "$name: ok (matches the hash from the build)"
        verdict == Verdict.MISSING -> "$name: not installed"
        verdict == Verdict.MISMATCH -> "$name: DIFFERENT from the build (it will be refused)"
        else -> "$name: not in the hash list"
    }
}

package com.matchi.tool

import java.security.MessageDigest
import java.security.SecureRandom

class SessionStore(
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val idleMs: Long = IDLE_MS,
    private val maxAgeMs: Long = MAX_AGE_MS,
    private val maxSessions: Int = MAX_SESSIONS,
    private val persist: (String) -> Unit = {},
    private val mono: () -> Long = { System.nanoTime() / 1_000_000 },   // limits hold if the clock moves back
) {
    private class Entry(val created: Long, var lastSeen: Long, val createdM: Long, var seenM: Long)

    private val rng = SecureRandom()
    private val map = LinkedHashMap<String, Entry>()   // insertion order = oldest login first
    private var lastPersistAt = 0L

    fun load(serialized: String?) {
        val now = clock()
        synchronized(map) {
            map.clear()
            if (!serialized.isNullOrEmpty()) {
                for (line in serialized.lines()) {
                    val p = line.trim().split(",")
                    if (p.size != 3 || !HASH_RX.matches(p[0])) continue
                    val created = p[1].toLongOrNull() ?: continue
                    val seen = p[2].toLongOrNull() ?: continue
                    if (created > now || seen > now) continue   // the clock moved back: cannot tell the age
                    val m = mono()
                    val e = Entry(created, seen, m - (now - created), m - (now - seen))
                    if (!expired(e, now)) map[p[0]] = e
                }
            }
        }
    }

    fun issue(): String {
        val raw = ByteArray(32)
        rng.nextBytes(raw)
        val token = raw.joinToString("") { "%02x".format(it) }
        val now = clock()
        synchronized(map) {
            map.values.removeAll { expired(it, now) }
            while (map.size >= maxSessions) {
                val victim = map.entries.minByOrNull { it.value.seenM }?.key ?: break
                map.remove(victim)
            }
            val m = mono()
            map[hash(token)] = Entry(now, now, m, m)
            lastPersistAt = now
            persistLocked()
        }
        return token
    }

    fun validate(token: String?, touch: Boolean = true): Boolean {
        if (token.isNullOrEmpty() || token.length > MAX_TOKEN_LEN) return false
        val key = hash(token)
        val now = clock()
        val ok = synchronized(map) {
            val e = map[key]
            when {
                e == null -> false
                expired(e, now) -> {
                    map.remove(key)
                    persistLocked()
                    false
                }
                !touch -> true
                else -> {
                    e.lastSeen = now
                    e.seenM = mono()
                    if (now - lastPersistAt >= PERSIST_EVERY_MS) {
                        lastPersistAt = now
                        persistLocked()
                    }
                    true
                }
            }
        }
        return ok
    }

    fun ageMs(token: String?): Long? {
        if (token.isNullOrEmpty() || token.length > MAX_TOKEN_LEN) return null
        val now = clock()
        return synchronized(map) {
            val e = map[hash(token)]
            if (e == null || expired(e, now)) null else maxOf(now - e.created, mono() - e.createdM)
        }
    }

    fun revoke(token: String?) {
        if (token.isNullOrEmpty() || token.length > MAX_TOKEN_LEN) return
        val key = hash(token)
        synchronized(map) { if (map.remove(key) != null) persistLocked() }
    }

    fun revokeAll() {
        synchronized(map) { map.clear(); persistLocked() }
    }

    fun revokeAllExcept(keep: String?) {
        val keepKey = if (keep.isNullOrEmpty() || keep.length > MAX_TOKEN_LEN) null else hash(keep)
        synchronized(map) { map.keys.removeAll { it != keepKey }; persistLocked() }
    }

    fun count(): Int = synchronized(map) { map.size }

    private fun expired(e: Entry, now: Long): Boolean {
        val m = mono()
        return maxOf(now - e.lastSeen, m - e.seenM) > idleMs || maxOf(now - e.created, m - e.createdM) > maxAgeMs
    }

    private fun persistLocked() { persist(serialize()) }

    private fun serialize(): String =
        map.entries.joinToString("\n") { "${it.key},${it.value.created},${it.value.lastSeen}" }

    private fun hash(token: String): String =
        MessageDigest.getInstance("SHA-256").digest(token.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    companion object {
        const val IDLE_MS = 2L * 60 * 60 * 1000        // signed out after 2 h without a request
        const val MAX_AGE_MS = 12L * 60 * 60 * 1000    // and in any case after 12 h
        const val MAX_SESSIONS = 16
        private const val PERSIST_EVERY_MS = 60_000L
        private const val MAX_TOKEN_LEN = 128
        private val HASH_RX = Regex("^[0-9a-f]{64}$")
    }
}

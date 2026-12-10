package com.matchi.tool

import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

object SambaHook {
    const val SAMBA_SH = "/data/samba/samba.sh"
    const val DIR = "/data/local/matchitool"
    const val HOOK_SH = "$DIR/hook.sh"
    const val LOOP_DIR = "/data/adb/service.d"
    const val LOOP_SH = "$LOOP_DIR/matchi_samba.sh"
    const val PID = "$DIR/samba_loop.pid"
    const val APK_NAME = "pending.apk"
    const val NO_SH = "No samba.sh"
    const val MAX_JOBS = 20
    private const val DELIM = "MATCHI_HOOK_EOF"
    private const val LOOP_DELIM = "MATCHI_LOOP_EOF"
    private val SHA = Regex("^[0-9a-f]{64}$")
    private val ID = Regex("^[0-9]{1,20}$")

    enum class Job(val id: String) { MOUNTS_ON("mounts_on"), MOUNTS_OFF("mounts_off"), INSTALL_APK("install_apk") }

    data class Parsed(val job: Job, val apk: String?, val sha: String?)
    data class Status(val root: Boolean, val sh: Boolean, val block: Int, val hook: Boolean, val sha: String, val loop: Boolean, val lsha: String, val running: Boolean)

    fun block(): String = "${SambaShares.BEGIN}\n[ -f $HOOK_SH ] && /system/bin/sh $HOOK_SH </dev/null >/dev/null 2>&1\n${SambaShares.END}\n"

    fun check(text: String): String? {
        val l = text.split("\n").map { it.trim() }
        val b = l.count { it == SambaShares.BEGIN }
        val e = l.count { it == SambaShares.END }
        if (b != e || SambaShares.strip(text) == null) return "Markers unbalanced"
        if (b > 1) return "More than one block"
        return null
    }

    fun apply(text: String, on: Boolean): SambaShares.Edit {
        val base = SambaShares.strip(text) ?: return SambaShares.Edit(null, "Markers unbalanced")
        if (!on) return SambaShares.Edit(base, null)
        val head = if (base.isEmpty() || base.endsWith("\n")) base else base + "\n"
        return SambaShares.Edit(head + block(), null)
    }

    fun sha256(text: String): String = hex(MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)))

    fun sha256(f: File): String = f.inputStream().use { i ->
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(64 * 1024)
        while (true) { val n = i.read(buf); if (n < 0) break; md.update(buf, 0, n) }
        hex(md.digest())
    }

    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

    fun validSha(s: String?): Boolean = s != null && SHA.matches(s)

    fun parse(text: String): Parsed? {
        if (text.length > 512) return null
        val kv = text.lines().filter { it.contains("=") }.associate { it.substringBefore("=") to it.substringAfter("=") }
        val job = Job.values().firstOrNull { it.id == kv["job"] } ?: return null
        if (job != Job.INSTALL_APK) return Parsed(job, null, null)
        val apk = kv["apk"]
        val sha = kv["sha"]
        if (apk != APK_NAME || !validSha(sha)) return null
        return Parsed(job, apk, sha)
    }

    fun jobText(job: Job, sha: String? = null): String {
        if (job != Job.INSTALL_APK) return "job=${job.id}\n"
        require(validSha(sha)) { "bad sha" }
        return "job=${job.id}\napk=$APK_NAME\nsha=$sha\n"
    }

    fun hookDir(files: File) = File(files, "hook")
    fun jobsDir(files: File) = File(hookDir(files), "jobs")

    /** Guards the job and APK files in the hook folder. Not the object lock: set() and reapply() hold that while a root command runs (up to 60 s). */
    private val fileLock = Any()

    /** Atomic rename that replaces the target in one step and throws if it cannot. */
    fun atomicMove(from: File, to: File) {
        Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    private fun writeSynced(f: File, bytes: ByteArray) {
        FileOutputStream(f).use { o -> o.write(bytes); o.flush(); o.fd.sync() }
    }

    /**
     * One critical section covers the job-count check, the id, the temp write and the rename, so concurrent callers can't pass the
     * limit together or share an id. The job appears under its final name only when complete and on disk. Only *.job files are read by the hook.
     */
    fun submit(files: File, job: Job, sha: String? = null, move: (File, File) -> Unit = ::atomicMove): String = synchronized(fileLock) {
        val dir = jobsDir(files)
        dir.mkdirs()
        // temp files left by a crashed attempt: nothing else writes here while we hold the lock
        dir.listFiles { f -> f.name.endsWith(".tmp") }?.forEach { it.delete() }
        if ((dir.listFiles { f -> f.name.endsWith(".job") }?.size ?: 0) >= MAX_JOBS) throw IllegalStateException("Too many jobs")
        val text = jobText(job, sha)
        var id = System.currentTimeMillis()
        while (File(dir, "$id.job").exists() || File(dir, "$id.res").exists()) id++
        val tmp = File.createTempFile("job", ".tmp", dir)
        try {
            writeSynced(tmp, text.toByteArray(Charsets.UTF_8))
            move(tmp, File(dir, "$id.job"))
        } catch (e: Exception) {
            tmp.delete()
            throw IllegalStateException("Could not write the job: ${e.message}")
        }
        id.toString()
    }

    /**
     * Copies the APK to a temp file, syncs it, hashes the temp file and renames it over pending.apk in one step.
     * The old pending.apk is never deleted first, so a failure at any point leaves it as it was. Returns the hash of the file that was put in place.
     */
    fun stageApk(files: File, src: File, move: (File, File) -> Unit = ::atomicMove): String = synchronized(fileLock) {
        val dir = hookDir(files)
        dir.mkdirs()
        dir.listFiles { f -> f.name.startsWith("$APK_NAME.") && f.name.endsWith(".tmp") }?.forEach { it.delete() }
        val out = File(dir, APK_NAME)
        val tmp = File.createTempFile("$APK_NAME.", ".tmp", dir)
        try {
            src.inputStream().use { i -> FileOutputStream(tmp).use { o -> i.copyTo(o); o.flush(); o.fd.sync() } }
            val sha = sha256(tmp)
            try { move(tmp, out) } catch (e: Exception) { throw IllegalStateException("Could not stage the APK: ${e.message}") }
            sha
        } catch (e: Exception) {
            tmp.delete()
            throw e
        }
    }

    fun result(files: File, id: String): String? {
        if (!ID.matches(id)) return null
        val f = File(jobsDir(files), "$id.res")
        return if (f.isFile) f.readText().trim().take(200) else null
    }

    fun lastResult(files: File): String {
        val f = jobsDir(files).listFiles { x -> x.name.endsWith(".res") }?.maxByOrNull { it.name.removeSuffix(".res").toLongOrNull() ?: 0L }
        return f?.readText()?.trim()?.take(200).orEmpty()
    }

    fun clearJobs(files: File) {
        synchronized(fileLock) { hookDir(files).deleteRecursively() }
    }

    fun statusScript(): String = """
        echo "h_uid=§(id -u)"
        [ -f ${SambaShares.q(SAMBA_SH)} ] && echo h_sh=1 || echo h_sh=0
        echo "h_block=§(grep -c '^${SambaShares.BEGIN}§' ${SambaShares.q(SAMBA_SH)} 2>/dev/null)"
        [ -f ${SambaShares.q(HOOK_SH)} ] && echo h_hook=1 || echo h_hook=0
        echo "h_sha=§(sha256sum ${SambaShares.q(HOOK_SH)} 2>/dev/null | cut -d' ' -f1)"
        [ -f ${SambaShares.q(LOOP_SH)} ] && echo h_loop=1 || echo h_loop=0
        echo "h_lsha=§(sha256sum ${SambaShares.q(LOOP_SH)} 2>/dev/null | cut -d' ' -f1)"
        p=§(head -n 1 ${SambaShares.q(PID)} 2>/dev/null)
        case §p in ''|*[!0-9]*) echo h_run=0;; *) if kill -0 §p 2>/dev/null && ps -A -o pid,args 2>/dev/null | grep -q "^ *§p .*matchi_samba"; then echo h_run=1; else echo h_run=0; fi;; esac
        """.trimIndent().replace("§", "$")

    fun parseStatus(out: String): Status {
        val kv = out.lines().filter { it.startsWith("h_") && it.contains("=") }.associate { it.substringBefore("=") to it.substringAfter("=").trim() }
        return Status(kv["h_uid"] == "0", kv["h_sh"] == "1", kv["h_block"]?.toIntOrNull() ?: 0, kv["h_hook"] == "1", kv["h_sha"].orEmpty(), kv["h_loop"] == "1", kv["h_lsha"].orEmpty(), kv["h_run"] == "1")
    }

    fun isOn(s: Status, sha: String, lsha: String): Boolean = s.block == 1 && s.hook && s.sha == sha && s.loop && s.lsha == lsha && s.running

    fun needsFix(want: Boolean, s: Status, sha: String, lsha: String): Boolean = want && s.root && s.sh && !isOn(s, sha, lsha)

    private fun stopLoop(): String = "p=§(head -n 1 ${SambaShares.q(PID)} 2>/dev/null); case §p in ''|*[!0-9]*) ;; *) ps -A -o pid,args 2>/dev/null | grep -q \"^ *§p .*matchi_samba\" && kill §p 2>/dev/null;; esac; rm -f ${SambaShares.q(PID)}".replace("§", "$")

    /**
     * Some firmware (seen on ZTE builds that launch smbd straight from
     * /system/etc/init/samba.rc -> /system/bin/smbd.sh) never ships
     * /data/samba/samba.sh at all - there's nothing broken, the vendor
     * just doesn't create that file. matchi_samba.sh (the loop installed
     * by [installScript]) only needs it to exist as a plain, readable,
     * non-symlink file; it doesn't need to be wired into init/smbd in any
     * way. So when it's missing, create an empty placeholder matching the
     * surrounding /data/samba ownership/context instead of refusing with
     * [NO_SH]. A pre-existing symlink is left alone and reported as an
     * error rather than papered over, since the loop refuses to run a
     * symlinked samba.sh.
     */
    fun createScript(): String = listOf(
        "f=${SambaShares.q(SAMBA_SH)}",
        "d=${SambaShares.q("/data/samba")}",
        "[ -L \"\$f\" ] && { echo \"ERR samba.sh is a symlink\"; exit 1; }",
        "[ -f \"\$f\" ] && { echo OK; exit 0; }",
        ": > \"\$f\" || { echo \"ERR create failed\"; exit 1; }",
        "chown --reference=\"\$d\" \"\$f\" 2>/dev/null || chown root:root \"\$f\" 2>/dev/null",
        "chmod 755 \"\$f\" || { rm -f \"\$f\"; echo \"ERR chmod failed\"; exit 1; }",
        "chcon --reference=\"\$d\" \"\$f\" 2>/dev/null",
        "[ -f \"\$f\" ] && [ ! -L \"\$f\" ] && echo OK || echo \"ERR verify failed\""
    ).joinToString("\n")

    fun installScript(body: String, loop: String): String {
        require(body.split("\n").none { it == DELIM }) { "content holds the here-doc marker" }
        require(loop.split("\n").none { it == LOOP_DELIM }) { "content holds the here-doc marker" }
        val sha = sha256(body)
        val lsha = sha256(loop)
        return """
        d=${SambaShares.q(DIR)}; f=${SambaShares.q(HOOK_SH)}; t="§f.tmp"
        mkdir -p "§d" || { echo "ERR No folder"; exit 1; }
        cat > "§t" <<'$DELIM'
        """.trimIndent().replace("§", "$") + "\n" + body.removeSuffix("\n") + "\n$DELIM\n" + """
        chown 0:0 "§t" 2>/dev/null; chmod 700 "§t" || { rm -f "§t"; echo "ERR chmod failed"; exit 1; }
        chcon --reference="§d" "§t" 2>/dev/null
        [ "§(sha256sum "§t" | cut -d' ' -f1)" = "$sha" ] || { rm -f "§t"; echo "ERR Hook copy failed"; exit 1; }
        mv "§t" "§f" || { rm -f "§t"; echo "ERR Rename failed"; exit 1; }
        ld=${SambaShares.q(LOOP_DIR)}; l=${SambaShares.q(LOOP_SH)}; lt="§l.tmp"
        """.trimIndent().replace("§", "$") + "\n" + stopLoop() + "\n" + """
        mkdir -p "§ld" || { echo "ERR No service folder"; exit 1; }
        cat > "§lt" <<'$LOOP_DELIM'
        """.trimIndent().replace("§", "$") + "\n" + loop.removeSuffix("\n") + "\n$LOOP_DELIM\n" + """
        chown 0:0 "§lt" 2>/dev/null; chmod 755 "§lt" || { rm -f "§lt"; echo "ERR chmod failed"; exit 1; }
        chcon u:object_r:magisk_file:s0 "§lt" 2>/dev/null
        [ "§(sha256sum "§lt" | cut -d' ' -f1)" = "$lsha" ] || { rm -f "§lt"; echo "ERR Loop copy failed"; exit 1; }
        mv "§lt" "§l" || { rm -f "§lt"; echo "ERR Rename failed"; exit 1; }
        if command -v setsid >/dev/null 2>&1; then ss=setsid; else ss=; fi
        §ss nohup /system/bin/sh "§l" run </dev/null >/dev/null 2>&1 &
        echo OK
        """.trimIndent().replace("§", "$")
    }

    fun removeScript(): String = "rm -f ${SambaShares.q(HOOK_SH)} ${SambaShares.q("$HOOK_SH.tmp")} ${SambaShares.q("$DIR/hook.log")}; ${stopLoop()}; rm -f ${SambaShares.q(LOOP_SH)} ${SambaShares.q("$LOOP_SH.tmp")}; rm -rf ${SambaShares.q("$DIR/hooktmp")} ${SambaShares.q("$DIR/hook.lock")}; echo OK"

    @Synchronized
    fun set(on: Boolean, body: String, loop: String, run: (String) -> ShellResult): SambaShares.Result {
        var st = parseStatus(run(statusScript()).content)
        if (!st.root) return SambaShares.Result(false, SambaShares.NEEDS_ROOT)
        if (!st.sh && on) {
            SambaShares.failure(run(createScript()).content)?.let { return SambaShares.Result(false, it) }
            st = parseStatus(run(statusScript()).content)
        }
        if (!st.sh) return SambaShares.Result(false, NO_SH)
        val conf = SambaShares.parseConf(run(SambaShares.readScript(SAMBA_SH)).content) ?: return SambaShares.Result(false, NO_SH)
        val e = apply(conf, on)
        val text = e.text ?: return SambaShares.Result(false, e.error)
        if (on) SambaShares.failure(run(installScript(body, loop)).content)?.let { run(removeScript()); return SambaShares.Result(false, it) }
        if (text != conf) SambaShares.failure(run(SambaShares.writeScript(SAMBA_SH, text, SambaShares.Check.SH, false)).content)?.let {
            if (on) run(removeScript())
            return SambaShares.Result(false, it)
        }
        if (!on) run(removeScript())
        return SambaShares.Result(true, null)
    }

    /** Like [reapply], but asks inside the object lock (the one set() holds). A switch that finished while this waited is not undone. */
    @Synchronized
    fun reapplyWhile(wanted: () -> Boolean, body: String, loop: String, run: (String) -> ShellResult): SambaShares.Result? =
        if (wanted()) reapply(true, body, loop, run) else null

    fun reapply(want: Boolean, body: String, loop: String, run: (String) -> ShellResult): SambaShares.Result? {
        if (!want) return null
        val st = parseStatus(run(statusScript()).content)
        if (isOn(st, sha256(body), sha256(loop))) return SambaShares.Result(true, null)
        return set(true, body, loop, run)
    }
}

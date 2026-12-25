package com.matchi.tool

import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

object SambaHook {
    const val DIR = "/data/local/matchitool"
    const val HOOK_SH = "$DIR/hook.sh"
    const val HOOKD = "$DIR/saikohookd"
    const val HOOKD_PID = "$DIR/hookd.pid"
    const val JOBS = "/data/data/com.matchi.tool/files/hook/jobs"
    const val APK_NAME = "pending.apk"
    const val MAX_JOBS = 20
    const val OLD_SAMBA_SH = "/data/samba/samba.sh"
    const val OLD_LOOP_SH = "/data/adb/service.d/matchi_samba.sh"
    const val OLD_PID = "$DIR/samba_loop.pid"
    private const val DELIM = "MATCHI_HOOK_EOF"
    private val SHA = Regex("^[0-9a-f]{64}$")
    private val ID = Regex("^[0-9]{1,20}$")

    enum class Job(val id: String) { MOUNTS_ON("mounts_on"), MOUNTS_OFF("mounts_off"), INSTALL_APK("install_apk") }

    data class Parsed(val job: Job, val apk: String?, val sha: String?)
    data class Status(val root: Boolean, val sh: Boolean, val block: Int, val hook: Boolean, val sha: String, val bsha: String, val running: Boolean, val old: Boolean)
    data class Bin(val path: String, val sha: String)

    fun dropBlock(text: String): SambaShares.Edit {
        val base = SambaShares.strip(text) ?: return SambaShares.Edit(null, "Markers unbalanced")
        return SambaShares.Edit(base, null)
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

    // Separate lock: the object lock can be held for 60 s.
    private val fileLock = Any()

    fun atomicMove(from: File, to: File) {
        Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    private fun writeSynced(f: File, bytes: ByteArray) {
        FileOutputStream(f).use { o -> o.write(bytes); o.flush(); o.fd.sync() }
    }

    // One lock for count, id and rename, so callers cannot collide.
    fun submit(files: File, job: Job, sha: String? = null, move: (File, File) -> Unit = ::atomicMove): String = synchronized(fileLock) {
        val dir = jobsDir(files)
        dir.mkdirs()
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

    // Old APK stays until the new one is fully written.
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

    // Keeps the jobs folder unless all: the daemon watches it.
    fun clearJobs(files: File, all: Boolean = false) {
        synchronized(fileLock) {
            if (all) { hookDir(files).deleteRecursively(); return }
            jobsDir(files).listFiles()?.forEach { it.delete() }
            File(hookDir(files), APK_NAME).delete()
        }
    }

    fun ensureJobsDir(files: File) { jobsDir(files).mkdirs() }

    fun statusScript(): String = """
        echo "h_uid=§(id -u)"
        [ -f ${SambaShares.q(OLD_SAMBA_SH)} ] && echo h_sh=1 || echo h_sh=0
        echo "h_block=§(grep -c '^${SambaShares.BEGIN}§' ${SambaShares.q(OLD_SAMBA_SH)} 2>/dev/null)"
        [ -f ${SambaShares.q(HOOK_SH)} ] && echo h_hook=1 || echo h_hook=0
        echo "h_sha=§(sha256sum ${SambaShares.q(HOOK_SH)} 2>/dev/null | cut -d' ' -f1)"
        echo "h_bsha=§(sha256sum ${SambaShares.q(HOOKD)} 2>/dev/null | cut -d' ' -f1)"
        p=§(head -n 1 ${SambaShares.q(HOOKD_PID)} 2>/dev/null)
        case §p in ''|*[!0-9]*) echo h_run=0;; *) [ "§(cat /proc/§p/comm 2>/dev/null)" = saikohookd ] && echo h_run=1 || echo h_run=0;; esac
        [ -e ${SambaShares.q(OLD_LOOP_SH)} ] || [ -e ${SambaShares.q(OLD_PID)} ] && echo h_old=1 || echo h_old=0
        """.trimIndent().replace("§", "$")

    fun parseStatus(out: String): Status {
        val kv = out.lines().filter { it.startsWith("h_") && it.contains("=") }.associate { it.substringBefore("=") to it.substringAfter("=").trim() }
        return Status(kv["h_uid"] == "0", kv["h_sh"] == "1", kv["h_block"]?.toIntOrNull() ?: 0, kv["h_hook"] == "1", kv["h_sha"].orEmpty(), kv["h_bsha"].orEmpty(), kv["h_run"] == "1", kv["h_old"] == "1")
    }

    fun isOn(s: Status, sha: String, bsha: String): Boolean = s.hook && s.sha == sha && s.bsha == bsha && s.running && !s.old

    fun needsFix(want: Boolean, s: Status, sha: String, bsha: String): Boolean = want && s.root && !isOn(s, sha, bsha)

    private fun stopDaemon(): String = """
        p=§(head -n 1 ${SambaShares.q(HOOKD_PID)} 2>/dev/null)
        case §p in ''|*[!0-9]*) ;; *) if [ "§(cat /proc/§p/comm 2>/dev/null)" = saikohookd ]; then kill §p 2>/dev/null; i=0; while kill -0 §p 2>/dev/null && [ §i -lt 5 ]; do sleep 1; i=§((i + 1)); done; kill -0 §p 2>/dev/null && alive=1; fi;; esac
        [ -n "§alive" ] || rm -f ${SambaShares.q(HOOKD_PID)}
        """.trimIndent().replace("§", "$")

    // Loop script of the earlier version.
    private fun dropOldLoop(): String = """
        p=§(head -n 1 ${SambaShares.q(OLD_PID)} 2>/dev/null)
        case §p in ''|*[!0-9]*) ;; *) ps -A -o pid,args 2>/dev/null | grep -q "^ *§p .*matchi_samba" && kill §p 2>/dev/null;; esac
        rm -f ${SambaShares.q(OLD_PID)} ${SambaShares.q(OLD_LOOP_SH)} ${SambaShares.q("$OLD_LOOP_SH.tmp")}
        """.trimIndent().replace("§", "$")

    fun installScript(body: String, bin: Bin): String {
        require(body.split("\n").none { it == DELIM }) { "content holds the here-doc marker" }
        require(validSha(bin.sha)) { "bad sha" }
        val sha = sha256(body)
        return """
        d=${SambaShares.q(DIR)}; f=${SambaShares.q(HOOK_SH)}; t="§f.tmp"
        mkdir -p "§d" || { echo "ERR No folder"; exit 1; }
        cat > "§t" <<'$DELIM'
        """.trimIndent().replace("§", "$") + "\n" + body.removeSuffix("\n") + "\n$DELIM\n" + """
        chown 0:0 "§t" 2>/dev/null; chmod 700 "§t" || { rm -f "§t"; echo "ERR chmod failed"; exit 1; }
        chcon --reference="§d" "§t" 2>/dev/null
        [ "§(sha256sum "§t" | cut -d' ' -f1)" = "$sha" ] || { rm -f "§t"; echo "ERR Hook copy failed"; exit 1; }
        mv "§t" "§f" || { rm -f "§t"; echo "ERR Rename failed"; exit 1; }
        b=${SambaShares.q(HOOKD)}; bt="§b.tmp"
        """.trimIndent().replace("§", "$") + "\n" + dropOldLoop() + "\n" + stopDaemon() + "\n" + """
        cp ${SambaShares.q(bin.path)} "§bt" || { rm -f "§bt"; echo "ERR Daemon copy failed"; exit 1; }
        chown 0:0 "§bt" 2>/dev/null; chmod 700 "§bt" || { rm -f "§bt"; echo "ERR chmod failed"; exit 1; }
        chcon --reference="§d" "§bt" 2>/dev/null
        [ "§(sha256sum "§bt" | cut -d' ' -f1)" = "${bin.sha}" ] || { rm -f "§bt"; echo "ERR Daemon copy failed"; exit 1; }
        mv "§bt" "§b" || { rm -f "§bt"; echo "ERR Rename failed"; exit 1; }
        if command -v setsid >/dev/null 2>&1; then ss=setsid; else ss=; fi
        §ss nohup "§b" ${SambaShares.q(JOBS)} "§f" "§d" </dev/null >/dev/null 2>&1 &
        i=0; up=
        while [ §i -lt 5 ] && [ -z "§up" ]; do
          p=§(head -n 1 ${SambaShares.q(HOOKD_PID)} 2>/dev/null)
          case §p in ''|*[!0-9]*) ;; *) [ "§(cat /proc/§p/comm 2>/dev/null)" = saikohookd ] && up=1;; esac
          [ -n "§up" ] || sleep 1; i=§((i + 1))
        done
        [ -n "§up" ] && echo OK || echo "ERR Daemon did not start"
        """.trimIndent().replace("§", "$")
    }

    fun removeScript(): String {
        val files = listOf(HOOK_SH, "$HOOK_SH.tmp", "$DIR/hook.log", HOOKD, "$HOOKD.tmp", "$DIR/hookd.log", "$DIR/hookd.log.1", "$DIR/hookd.lock")
            .joinToString(" ") { SambaShares.q(it) }
        val dirs = listOf("$DIR/hooktmp", "$DIR/hook.lock").joinToString(" ") { SambaShares.q(it) }
        return "alive=; left=\n" + stopDaemon() + "\n" + dropOldLoop() + "\n" +
            "rm -f $files; rm -rf $dirs\n" +
            "for f in $files $dirs; do [ -e \"\$f\" ] && left=1; done\n" +
            "[ -z \"\$alive\$left\" ] && echo OK || echo 'ERR The hook could not be removed'"
    }

    // The earlier version put a block in samba.sh. Cut it out; remove the file if nothing is left.
    private fun dropOldBlock(st: Status, run: (String) -> ShellResult) {
        if (!st.sh || st.block == 0) return
        val conf = SambaShares.parseConf(run(SambaShares.readScript(OLD_SAMBA_SH)).content) ?: return
        val text = dropBlock(conf).text ?: return
        val cmd = if (text.isBlank()) "rm -f ${SambaShares.q(OLD_SAMBA_SH)}; echo OK" else SambaShares.writeScript(OLD_SAMBA_SH, text, SambaShares.Check.SH, false)
        run(cmd)
    }

    @Synchronized
    fun set(on: Boolean, body: String, bin: Bin, run: (String) -> ShellResult): SambaShares.Result {
        val st = parseStatus(run(statusScript()).content)
        if (!st.root) return SambaShares.Result(false, SambaShares.NEEDS_ROOT)
        if (on) SambaShares.failure(run(installScript(body, bin)).content)?.let { run(removeScript()); return SambaShares.Result(false, it) }
        else SambaShares.failure(run(removeScript()).content)?.let { return SambaShares.Result(false, it) }
        dropOldBlock(st, run)
        return SambaShares.Result(true, null)
    }

    // Check inside the lock so a finished switch is not undone.
    @Synchronized
    fun reapplyWhile(wanted: () -> Boolean, body: String, bin: () -> Bin, run: (String) -> ShellResult): SambaShares.Result? =
        if (wanted()) reapply(true, body, bin(), run) else null

    fun reapply(want: Boolean, body: String, bin: Bin, run: (String) -> ShellResult): SambaShares.Result? {
        if (!want) return null
        val st = parseStatus(run(statusScript()).content)
        if (isOn(st, sha256(body), bin.sha)) return SambaShares.Result(true, null)
        return set(true, body, bin, run)
    }
}

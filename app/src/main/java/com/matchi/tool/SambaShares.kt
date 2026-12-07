package com.matchi.tool

object SambaShares {
    const val CONF = "/data/samba/etc/smb.conf"
    const val BASE = "/data/SAMBA_SHARE"
    const val NAME = "MatchiTOOL"
    const val BEGIN = "# MatchiTOOL begin"
    const val END = "# MatchiTOOL end"
    const val WARN = "Visible to the hotspot"
    const val NEEDS_ROOT = "Needs root"
    const val NO_SMBD = "No smbd"
    const val NO_CONF = "No smb.conf"
    private const val DELIM = "MATCHI_EOF"

    data class Source(val src: String, val dir: String)
    data class Edit(val text: String?, val error: String?)
    data class Result(val ok: Boolean, val error: String?)
    data class Mount(val dir: String, val source: Boolean, val mounted: Boolean, val ro: Boolean)
    data class Status(
        val root: Boolean,
        val smbd: Boolean,
        val checker: Boolean,
        val conf: Boolean,
        val locked: Boolean,
        val block: Int,
        val mounts: List<Mount>
    )

    enum class Check { TESTPARM, SH }

    val SOURCES = listOf(
        Source("/sdcard/DCIM", "$BASE/机内存储"),
        Source("/mnt/media_rw", "$BASE/外部存储"),
        Source("/storage/sdcard0", "$BASE/SD卡")
    )

    fun block(ro: Boolean, guest: Boolean): String {
        val l = mutableListOf(BEGIN, "[$NAME]", "    comment = $NAME", "    path = $BASE", "    browseable = yes", "    read only = ${if (ro) "yes" else "no"}")
        if (guest) l += "    guest ok = yes"
        l += END
        return l.joinToString("\n") + "\n"
    }

    fun strip(conf: String): String? {
        val out = mutableListOf<String>()
        var inside = false
        for (line in conf.split("\n")) {
            val t = line.trim()
            when {
                t == BEGIN -> { if (inside) return null; inside = true }
                t == END -> { if (!inside) return null; inside = false }
                !inside -> out += line
            }
        }
        return if (inside) null else out.joinToString("\n")
    }

    fun sections(conf: String): List<String> =
        Regex("^\\s*\\[([^\\]]+)]\\s*$", RegexOption.MULTILINE).findAll(conf).map { it.groupValues[1].trim().lowercase() }.toList()

    fun guestAllowed(conf: String): Boolean {
        val base = strip(conf) ?: conf
        return Regex("^\\s*(guest ok|public)\\s*=\\s*(yes|true|1)\\s*$", setOf(RegexOption.MULTILINE, RegexOption.IGNORE_CASE)).containsMatchIn(base)
    }

    private fun blockPaths(conf: String): List<String> {
        val paths = mutableListOf<String>()
        var inside = false
        for (line in conf.split("\n")) {
            val t = line.trim()
            if (t == BEGIN) inside = true
            else if (t == END) inside = false
            else if (inside && t.startsWith("path")) paths += t.substringAfter("=").trim()
        }
        return paths
    }

    fun check(conf: String, exists: (String) -> Boolean): String? {
        val begins = conf.split("\n").count { it.trim() == BEGIN }
        val ends = conf.split("\n").count { it.trim() == END }
        if (begins != ends || strip(conf) == null) return "Markers unbalanced"
        if (begins > 1) return "More than one block"
        val dup = sections(conf).groupBy { it }.filter { it.value.size > 1 }.keys.firstOrNull()
        if (dup != null) return "Duplicate share: $dup"
        val missing = blockPaths(conf).firstOrNull { !exists(it) }
        if (missing != null) return "No folder: $missing"
        return null
    }

    fun apply(conf: String, on: Boolean, ro: Boolean, exists: (String) -> Boolean): Edit {
        val base = strip(conf) ?: return Edit(null, "Markers unbalanced")
        if (!on) return Edit(base, null)
        if (sections(base).contains(NAME.lowercase())) return Edit(null, "Share name in use: $NAME")
        val head = if (base.isEmpty() || base.endsWith("\n")) base else base + "\n"
        val text = head + block(ro, guestAllowed(base))
        val err = check(text, exists)
        return if (err != null) Edit(null, err) else Edit(text, null)
    }

    fun q(s: String): String = "'" + s.replace("'", "'\\''") + "'"

    fun writeScript(file: String, content: String, check: Check, reload: Boolean): String {
        require(content.split("\n").none { it == DELIM }) { "content holds the here-doc marker" }
        val body = content.removeSuffix("\n")
        val chk = when (check) {
            Check.TESTPARM -> "command -v testparm >/dev/null 2>&1 && { testparm -s \"§t\" >/dev/null 2>&1 || fail 'testparm rejected it'; }"
            Check.SH -> "sh -n \"§t\" 2>/dev/null || fail 'sh -n rejected it'"
        }
        val rl = if (reload) "if command -v smbcontrol >/dev/null 2>&1; then smbcontrol smbd reload-config >/dev/null 2>&1; else kill -HUP §(pidof smbd) 2>/dev/null; fi" else ":"
        val reloadStep = if (reload) "rl || fail 'Reload failed'" else ":"
        val head = """
        f=${q(file)}; t="§f.matchi.tmp"; pre=''; imm=0; did=0
        sig() { set -- §(ls -lZ "§1" 2>/dev/null); echo "§1 §3 §4 §5"; }
        rl() { $rl; }
        lock() { [ "§imm" = 1 ] && chattr +i "§f" 2>/dev/null; return 0; }
        fail() { rm -f "§t"; if [ "§did" = 1 ]; then chattr -i "§f" 2>/dev/null; [ -n "§pre" ] && cp -p "§pre" "§f" 2>/dev/null; fi; lock; [ "§did" = 1 ] && rl >/dev/null 2>&1; echo "ERR §1"; exit 1; }
        [ -f "§f" ] || fail "No §f"
        a=§(lsattr "§f" 2>/dev/null | cut -d' ' -f1); case "§a" in ????i*) imm=1;; esac
        s0=§(sig "§f"); set -- §(ls -lZ "§f"); own=§3; grp=§4; ctx=§5; mode=§(stat -c %a "§f" 2>/dev/null)
        if [ -e "§f.matchi.bak" ]; then pre="§f.matchi.prev"; else pre="§f.matchi.bak"; fi
        cp -p "§f" "§pre" || fail 'Backup failed'
        [ "§pre" = "§f.matchi.bak" ] && ls -lZ "§f" > "§f.matchi.meta"
        [ "§imm" = 1 ] && { chattr -i "§f" || fail 'Cannot unlock'; }
        """.trimIndent().replace("§", "$")
        val tail = """
        chown --reference="§f" "§t" 2>/dev/null || chown "§own:§grp" "§t" || fail 'chown failed'
        chmod --reference="§f" "§t" 2>/dev/null || chmod "§mode" "§t" || fail 'chmod failed'
        chcon --reference="§f" "§t" 2>/dev/null || [ "§ctx" = '?' ] || chcon "§ctx" "§t" || fail 'chcon failed'
        $chk
        mv "§t" "§f" || fail 'Rename failed'
        did=1
        [ "§(sig "§f")" = "§s0" ] || fail 'Permissions changed'
        lock
        $reloadStep
        echo OK
        """.trimIndent().replace("§", "$")
        return head + "\ncat > \"\$t\" <<'$DELIM'\n" + body + "\n$DELIM\n" + tail
    }

    fun mountScript(): String {
        val calls = SOURCES.joinToString("\n") { "mt ${q(it.src)} ${q(it.dir)}" }
        return """
        rc=0; err=''
        mt() {
          s="§1"; d="§2"
          [ -d "§s" ] || { echo "skip §s"; return 0; }
          if ! grep -q " §d " /proc/mounts; then
            e=§(mkdir -p "§d" && mount -o bind "§s" "§d" 2>&1) || { [ -n "§err" ] || err="mount §d: §(echo §e)"; rc=1; return 1; }
          fi
          echo "ok §d"
        }
        $calls
        [ "§rc" = 0 ] && echo OK || echo "ERR §err"
        """.trimIndent().replace("§", "$")
    }

    fun unmountScript(): String {
        val calls = SOURCES.joinToString("\n") { "um ${q(it.dir)}" }
        return """
        rc=0
        um() {
          grep -q " §1 " /proc/mounts || return 0
          umount "§1" 2>/dev/null || umount -l "§1" || { echo "ERR umount §1"; rc=1; }
        }
        $calls
        [ "§rc" = 0 ] && echo OK || echo "ERR umount"
        """.trimIndent().replace("§", "$")
    }

    fun reloadScript(): String = """
        if command -v smbcontrol >/dev/null 2>&1; then smbcontrol smbd reload-config >/dev/null 2>&1; else kill -HUP §(pidof smbd) 2>/dev/null; fi && echo OK || echo "ERR Reload failed"
        """.trimIndent().replace("§", "$")

    fun statusScript(file: String = CONF): String {
        val calls = SOURCES.joinToString("\n") { "ms ${q(it.src)} ${q(it.dir)}" }
        return """
        f=${q(file)}
        echo "uid=§(id -u)"
        pidof smbd >/dev/null 2>&1 && echo smbd=1 || echo smbd=0
        command -v testparm >/dev/null 2>&1 && echo checker=1 || echo checker=0
        [ -f "§f" ] && echo conf=1 || echo conf=0
        case "§(lsattr "§f" 2>/dev/null | cut -d' ' -f1)" in ????i*) echo locked=1;; *) echo locked=0;; esac
        echo "block=§(grep -c '^$BEGIN§' "§f" 2>/dev/null)"
        ms() {
          [ -d "§1" ] && a=1 || a=0
          if grep -q " §2 " /proc/mounts; then b=1; grep " §2 " /proc/mounts | cut -d' ' -f4 | grep -q '^ro' && c=1 || c=0; else b=0; c=0; fi
          echo "m|§2|§a|§b|§c"
        }
        $calls
        """.trimIndent().replace("§", "$")
    }

    fun parse(out: String): Status {
        val kv = mutableMapOf<String, String>()
        val mounts = mutableListOf<Mount>()
        for (line in out.lines()) {
            if (line.startsWith("m|")) {
                val p = line.split("|")
                if (p.size == 5) mounts += Mount(p[1], p[2] == "1", p[3] == "1", p[4] == "1")
            } else if (line.contains("=")) kv[line.substringBefore("=").trim()] = line.substringAfter("=").trim()
        }
        return Status(
            root = kv["uid"] == "0",
            smbd = kv["smbd"] == "1",
            checker = kv["checker"] == "1",
            conf = kv["conf"] == "1",
            locked = kv["locked"] == "1",
            block = kv["block"]?.toIntOrNull() ?: 0,
            mounts = mounts
        )
    }

    fun reason(s: Status, hook: Boolean): String? = when {
        !s.root && !hook -> NEEDS_ROOT
        !s.smbd -> NO_SMBD
        !s.conf -> NO_CONF
        else -> null
    }

    fun isOn(s: Status): Boolean = s.block == 1 && s.mounts.filter { it.source }.let { m -> m.isNotEmpty() && m.all { it.mounted } }

    fun readScript(file: String = CONF): String = "echo MATCHI_BEGIN; cat ${q(file)}; printf '\\nMATCHI_END\\n'"

    fun parseConf(out: String): String? {
        val l = out.lines()
        val a = l.indexOf("MATCHI_BEGIN")
        val b = l.lastIndexOf("MATCHI_END")
        return if (a < 0 || b < a) null else l.subList(a + 1, b).joinToString("\n")
    }

    fun failure(out: String): String? {
        val last = out.trim().lines().lastOrNull().orEmpty()
        return if (last == "OK") null else last.removePrefix("ERR ").ifEmpty { "Failed" }
    }

    fun needsFix(want: Boolean, s: Status, hook: Boolean): Boolean = want && s.root && !isOn(s) && reason(s, hook) == null

    fun waitable(error: String?): Boolean = error == NO_SMBD || error == NO_CONF

    @Synchronized
    fun reapply(want: Boolean, ro: Boolean, hook: Boolean, run: (String) -> ShellResult): Result? {
        if (!want) return null
        val st = parse(run(statusScript()).content)
        if (isOn(st)) return Result(true, null)
        return set(true, ro, hook, run)
    }

    @Synchronized
    fun set(on: Boolean, ro: Boolean, hook: Boolean, run: (String) -> ShellResult): Result {
        val st = parse(run(statusScript()).content)
        reason(st, hook)?.let { return Result(false, it) }
        if (!st.root) return Result(false, NEEDS_ROOT)
        val conf = parseConf(run(readScript()).content) ?: return Result(false, NO_CONF)
        return if (on) enable(st, conf, ro, run) else disable(conf, run)
    }

    private fun enable(st: Status, conf: String, ro: Boolean, run: (String) -> ShellResult): Result {
        val was = isOn(st)
        fun undo() { if (!was) run(unmountScript()) }
        failure(run(mountScript()).content)?.let { undo(); return Result(false, it) }
        val e = apply(conf, true, ro) { run("[ -d ${q(it)} ] && echo Y").content.trim() == "Y" }
        if (e.text == null) { undo(); return Result(false, e.error) }
        if (e.text != conf) failure(run(writeScript(CONF, e.text, Check.TESTPARM, true)).content)?.let { undo(); return Result(false, it) }
        return Result(true, null)
    }

    private fun disable(conf: String, run: (String) -> ShellResult): Result {
        val e = apply(conf, false, true) { true }
        if (e.text == null) return Result(false, e.error)
        if (e.text != conf) failure(run(writeScript(CONF, e.text, Check.TESTPARM, false)).content)?.let { return Result(false, it) }
        failure(run(unmountScript()).content)?.let { return Result(false, it) }
        failure(run(reloadScript()).content)?.let { return Result(false, it) }
        return Result(true, null)
    }
}

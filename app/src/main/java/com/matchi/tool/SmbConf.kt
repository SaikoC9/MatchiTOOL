package com.matchi.tool

object SmbConf {
    const val CONF = "/data/samba/etc/smb.conf"
    private const val DELIM = "MATCHI_EOF"
    private val guard = Any()

    enum class Check { TESTPARM, SH, NONE }

    fun <T> locked(block: () -> T): T = synchronized(guard) { block() }

    fun strip(conf: String, begin: String, end: String): String? {
        val out = mutableListOf<String>()
        var inside = false
        for (line in conf.split("\n")) {
            val t = line.trim()
            when {
                t == begin -> { if (inside) return null; inside = true }
                t == end -> { if (!inside) return null; inside = false }
                !inside -> out += line
            }
        }
        return if (inside) null else out.joinToString("\n")
    }

    fun q(s: String): String = "'" + s.replace("'", "'\\''") + "'"

    fun readScript(file: String): String = listOf(
        "f=${q(file)}",
        "[ -f \"\$f\" ] || { echo \"ERR No config\"; exit 1; }",
        "echo MATCHI_BEGIN",
        "cat \"\$f\" 2>/dev/null || { echo \"ERR Read failed\"; exit 1; }",
        "printf '\\nMATCHI_END\\n'"
    ).joinToString("\n")

    fun overwriteScript(file: String, content: String): String {
        require(content.split("\n").none { it == DELIM }) { "content holds the here-doc marker" }
        return listOf(
            "f=${q(file)}",
            "[ -f \"\$f\" ] || { echo \"ERR No config\"; exit 1; }",
            "cat > \"\$f\" <<'$DELIM'",
            content.removeSuffix("\n"),
            DELIM,
            "[ \$? = 0 ] && echo OK || echo \"ERR Write failed\""
        ).joinToString("\n")
    }

    fun lockScript(file: String): String = listOf(
        "f=${q(file)}",
        "chattr +i \"\$f\" 2>/dev/null",
        "case \"\$(lsattr \"\$f\" 2>/dev/null | cut -d' ' -f1)\" in ????i*) echo OK;; *) echo \"ERR Not locked\";; esac"
    ).joinToString("\n")

    fun unlockScript(file: String): String = listOf(
        "f=${q(file)}",
        "chattr -i \"\$f\" 2>/dev/null",
        "case \"\$(lsattr \"\$f\" 2>/dev/null | cut -d' ' -f1)\" in ????i*) echo \"ERR Still locked\";; *) echo OK;; esac"
    ).joinToString("\n")

    fun writeScript(file: String, content: String, check: Check, reload: Boolean): String {
        require(content.split("\n").none { it == DELIM }) { "content holds the here-doc marker" }
        val body = content.removeSuffix("\n")
        val chk = when (check) {
            Check.TESTPARM -> "command -v testparm >/dev/null 2>&1 && { testparm -s \"§t\" >/dev/null 2>&1 || fail 'testparm rejected it'; }"
            Check.SH -> "sh -n \"§t\" 2>/dev/null || fail 'sh -n rejected it'"
            Check.NONE -> ":"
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
}

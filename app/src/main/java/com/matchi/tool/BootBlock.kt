package com.matchi.tool

object BootBlock {
    const val BEGIN = "# MatchiTOOL bootstrap begin"
    const val END = "# MatchiTOOL bootstrap end"
    const val RECOVERY_FAILED = "recovery failed"
    private val FALLBACK = setOf("Backup failed", "chown failed", "chmod failed", "Rename failed")

    fun block(share: String, bootScriptPath: String): String = listOf(
        BEGIN,
        "[$share]",
        "    comment = Android Server",
        "    path = /data/local/matchitool/share",
        "    hosts allow = 127.0.0.1",
        "    browseable = no",
        "    writable = no",
        "    public = yes",
        "    guest ok = yes",
        "    root preexec = /system/bin/sh $bootScriptPath",
        END
    ).joinToString("\n") + "\n"

    fun strip(conf: String): String? = SmbConf.strip(conf, BEGIN, END)

    fun add(conf: String, share: String, bootScriptPath: String): SambaShares.Edit {
        val base = strip(conf) ?: return SambaShares.Edit(null, "Markers unbalanced")
        if (SambaShares.sections(base).contains(share.lowercase())) return SambaShares.Edit(null, "Share name in use: $share")
        val wanted = block(share, bootScriptPath)
        if (conf.split("\n").count { it.trim() == BEGIN } == 1 && conf.contains(wanted)) return SambaShares.Edit(conf, null)
        val head = if (base.isEmpty() || base.endsWith("\n")) base else base + "\n"
        return SambaShares.Edit(head + wanted, null)
    }

    fun remove(conf: String): SambaShares.Edit {
        val base = strip(conf) ?: return SambaShares.Edit(null, "Markers unbalanced")
        return SambaShares.Edit(base, null)
    }

    fun same(a: String, b: String): Boolean = a.trimEnd('\n') == b.trimEnd('\n')

    fun read(file: String, run: (String) -> ShellResult): String? = SambaShares.parseConf(run(SmbConf.readScript(file)).content)

    private fun write(file: String, text: String, check: SmbConf.Check, run: (String) -> ShellResult): String? {
        val first = SambaShares.failure(run(SmbConf.writeScript(file, text, check, false)).content)
        if (first == null || first !in FALLBACK) return first
        return SambaShares.failure(run(SmbConf.overwriteScript(file, text)).content)
    }

    private fun intact(file: String, before: String, after: String, run: (String) -> ShellResult): Boolean {
        val now = read(file, run) ?: return false
        if (!same(now, after)) return false
        val outside = strip(now) ?: return false
        return same(outside, strip(before) ?: before)
    }

    fun commit(file: String, before: String, after: String, run: (String) -> ShellResult): SambaShares.Result {
        if (same(before, after)) return SambaShares.Result(true, null)
        val err = write(file, after, SmbConf.Check.TESTPARM, run)
        if (err == null && intact(file, before, after, run)) return SambaShares.Result(true, null)
        val reason = err ?: "Read-back did not match"
        val now = read(file, run)
        if (now != null && same(now, before)) return SambaShares.Result(false, "$reason; previous config kept")
        write(file, before, SmbConf.Check.NONE, run)
        val back = read(file, run)
        val kept = back != null && same(back, before)
        return SambaShares.Result(false, if (kept) "$reason; previous config kept" else "$reason; $RECOVERY_FAILED")
    }
}

package com.matchi.tool

internal const val STOP_TOTAL_MS = 60_000L

internal fun stopBlockedReason(integrity: String): String? = when (integrity) {
    "ok", "untracked" -> null
    "changed" -> "the plugin file is not the one you approved; approve it again first"
    else -> "the plugin file's state is unknown; approve it again first"
}

internal fun refuseUninstallCommand(command: String, sandboxed: Boolean, grant: List<String>, shellProblem: (String) -> String?): String? {
    shellProblem(command)?.let { return "refused by the command filter ($it)" }
    if (sandboxed && (SBX_SHELL + command) !in grant)
        return "not approved: a sandboxed plugin may only run an uninstall command it declared with \"@matchi-needs shell:\" and you approved"
    return null
}

internal class StopCommands(val run: List<String>, val check: String?, val refused: List<Pair<String, String>>)

internal fun checkUninstallCommands(decls: UninstallDecls, sandboxed: Boolean, grant: List<String>, shellProblem: (String) -> String?): StopCommands {
    val run = ArrayList<String>()
    val refused = ArrayList<Pair<String, String>>()
    for (c in decls.commands) {
        val why = refuseUninstallCommand(c, sandboxed, grant, shellProblem)
        if (why == null) run.add(c) else refused.add(c to why)
    }
    var check: String? = null
    val declaredCheck = decls.check
    if (declaredCheck != null) {
        val why = refuseUninstallCommand(declaredCheck, sandboxed, grant, shellProblem)
        if (why == null) {
            check = declaredCheck
        } else {
            refused.add(declaredCheck to why)
        }
    }
    return StopCommands(run, check, refused)
}

internal class StopPlan(
    val commands: List<String>,
    val check: String?,
    val refused: List<Pair<String, String>>,
    val bootFiles: List<String>,
    val blocked: String?,
    val shared: List<String>,
    val planHash: String,
) {
    val isEmpty: Boolean get() = commands.isEmpty()
}

internal fun stopPlanHash(commands: List<String>, check: String?, bootFiles: List<String>): String {
    if (commands.isEmpty()) return ""
    val sb = StringBuilder()
    for (c in commands) sb.append("run:").append(c).append('\n')
    if (check != null) sb.append("check:").append(check).append('\n')
    for (b in bootFiles) sb.append("boot:").append(b).append('\n')
    return sha256Hex(sb.toString().toByteArray(Charsets.UTF_8))
}

internal fun stopPlan(
    name: String,
    code: String,
    integrity: String,
    sandboxed: Boolean,
    grant: List<String>,
    others: List<Pair<String, String>>,
    shellProblem: (String) -> String?,
    mapPath: (String) -> String,
): StopPlan {
    val decls = pluginUninstallDeclarations(code)
    val bootFiles = decls.bootFiles.map(mapPath)
    val blocked = stopBlockedReason(integrity)
    if (blocked != null) {
        val all = decls.commands + listOfNotNull(decls.check)
        return StopPlan(emptyList(), null, all.map { it to blocked }, bootFiles, blocked.takeIf { all.isNotEmpty() }, emptyList(), "")
    }
    val sorted = checkUninstallCommands(decls, sandboxed, grant) { shellProblem(mapPath(it)) }
    val commands = sorted.run.map(mapPath)
    val check = sorted.check?.let(mapPath)
    val sharedWith = LinkedHashSet<String>()
    if (commands.isNotEmpty()) {
        for ((otherName, otherCode) in others) {
            if (otherName == name) continue
            val o = pluginUninstallDeclarations(otherCode)
            val theirs = o.commands.map(mapPath).toSet()
            val theirBoot = o.bootFiles.map(mapPath).toSet()
            if (commands.any { it in theirs } || bootFiles.any { it in theirBoot }) sharedWith.add(otherName)
        }
    }
    return StopPlan(commands, check, sorted.refused, bootFiles, null, sharedWith.toList(), stopPlanHash(commands, check, bootFiles))
}

internal const val MIN_STOP_COMMAND_MS = 1_000L
internal const val STOP_OUTPUT_MAX = 300

internal class CommandOutcome(val command: String, val status: String, val output: String)

internal fun runStopCommands(
    commands: List<String>,
    totalMs: Long,
    now: () -> Long,
    exec: (String, Long) -> ShellResult,
    onRun: (String) -> Unit = {},
    start: Long = now(),
): List<CommandOutcome> {
    val out = ArrayList<CommandOutcome>()
    for (c in commands) {
        val left = totalMs - (now() - start)
        if (left < MIN_STOP_COMMAND_MS) { out.add(CommandOutcome(c, "notRun", "the ${totalMs / 1000} s total ran out")); continue }
        onRun(c)
        val r = try { exec(c, left) } catch (e: Exception) { ShellResult(false, "could not run: ${e.message ?: e.javaClass.simpleName}") }
        val status = when {
            r.success -> "ok"
            r.content.contains("[timeout after") -> "timeout"
            else -> "failed"
        }
        out.add(CommandOutcome(c, status, r.content.trim().take(STOP_OUTPUT_MAX)))
    }
    return out
}

internal enum class StopMode { NONE, SKIP, RUN }

internal fun stopMode(stop: Boolean, skipStop: Boolean, plan: StopPlan, sweepFound: Int = 0, undoCount: Int = 0): StopMode = when {
    !stop -> StopMode.NONE
    skipStop -> StopMode.SKIP
    plan.isEmpty && plan.refused.isEmpty() && sweepFound == 0 && undoCount == 0 -> StopMode.NONE
    else -> StopMode.RUN
}

internal val HOOK_STATUSES = setOf("ok", "failed", "timeout", "dead", "none")

internal fun hookAuditLine(name: String, ran: Boolean, status: String): String =
    "hook " + name + " ran=" + ran + " status=" + (if (status in HOOK_STATUSES) status else "unknown")

internal fun stopHashMatches(sent: String, plan: StopPlan): Boolean = sent == plan.planHash

internal class StopVerify(val checkRan: Boolean, val checkPassed: Boolean, val leftovers: List<String>, val notes: List<String> = emptyList(), val declared: Int = 0) {
    companion object { val NOT_RUN = StopVerify(false, false, emptyList()) }
}

private val BOOT_PROBE_PATH = Regex("^/[A-Za-z0-9._/-]{1,199}$")

internal fun bootProbeScript(paths: List<String>): String =
    "for p in " + paths.joinToString(" ") { "'$it'" } + "; do if [ -e \"\$p\" ] || [ -L \"\$p\" ]; then echo \"EXISTS \$p\"; fi; done; true"

internal fun parseBootLeftovers(output: String, asked: List<String>): List<String> {
    val found = output.lineSequence().map { it.trim() }.filter { it.startsWith("EXISTS ") }.map { it.removePrefix("EXISTS ") }.toSet()
    return asked.filter { it in found }
}

internal fun verifyStop(
    plan: StopPlan,
    totalMs: Long,
    start: Long,
    now: () -> Long,
    exec: (String, Long) -> ShellResult,
    onRun: (String) -> Unit = {},
): StopVerify {
    val notes = ArrayList<String>()
    val leftovers = ArrayList<String>()
    var declared = 0; var done = 0; var passed = 0
    fun left() = totalMs - (now() - start)
    fun run(cmd: String): ShellResult? {
        if (left() < MIN_STOP_COMMAND_MS) return null
        onRun(cmd)
        return try { exec(cmd, left()) } catch (e: Exception) { ShellResult(false, "could not run: ${e.message ?: e.javaClass.simpleName}") }
    }
    val check = plan.check
    if (check != null) {
        declared++
        val r = run(check)
        if (r == null) notes.add("check command did not run (the ${totalMs / 1000} s total ran out)")
        else {
            done++
            if (r.success) passed++
            else leftovers.add("the check command says something is still there" + r.content.trim().take(STOP_OUTPUT_MAX).let { if (it.isEmpty()) "" else ": " + it.replace('\n', ' ') })
        }
    }
    if (plan.bootFiles.isNotEmpty()) {
        declared++
        val safe = plan.bootFiles.filter { BOOT_PROBE_PATH.matches(it) && it.split('/').drop(1).none { p -> p.isEmpty() || p == "." || p == ".." } }
        if (safe.size != plan.bootFiles.size) notes.add("boot file test skipped for a path with unusual characters")
        val r = if (safe.isEmpty()) null else run(bootProbeScript(safe))
        if (safe.size != plan.bootFiles.size || r == null || !r.success) {
            if (r == null && safe.isNotEmpty()) notes.add("boot file test did not run (the ${totalMs / 1000} s total ran out)")
            else if (r != null && !r.success) notes.add("boot file test failed: " + r.content.trim().take(STOP_OUTPUT_MAX).replace('\n', ' '))
        } else {
            done++
            val still = parseBootLeftovers(r.content, safe)
            if (still.isEmpty()) passed++ else for (b in still) leftovers.add("boot file still there: $b")
        }
    }
    return StopVerify(done > 0, done > 0 && done == declared && passed == done, leftovers, notes, declared)
}

internal fun withSweepVerify(base: StopVerify, sweep: SweepStopResult?): StopVerify {
    if (sweep == null || !sweep.counts) return base
    val baseOk = base.declared == 0 || base.checkPassed
    return StopVerify(
        base.checkRan || sweep.rescanRan,
        baseOk && sweep.rescanRan && sweep.leftovers.isEmpty(),
        base.leftovers + sweep.leftovers,
        base.notes,
        base.declared + 1,
    )
}

internal class StopReport(val success: Boolean, val log: String, val leftovers: List<String>, val notChecked: List<String>, val outcomes: List<CommandOutcome>)

internal fun stopReport(plan: StopPlan, outcomes: List<CommandOutcome>, verify: StopVerify, headline: String? = null, sweep: SweepStopResult? = null): StopReport {
    val notChecked = ArrayList<String>()
    for ((c, why) in plan.refused) notChecked.add("refused: $c ($why)")
    for (o in outcomes) if (o.status == "notRun") notChecked.add("not run: ${o.command} (${o.output})")
    notChecked.addAll(verify.notes)
    if (sweep != null) notChecked.addAll(sweep.notChecked)
    if (plan.check == null) notChecked.add("no check command declared")
    else if (!verify.checkRan && verify.notes.none { it.startsWith("check command") }) notChecked.add("check command did not run")
    if (plan.bootFiles.isEmpty()) notChecked.add("no boot file declared")
    val allRan = outcomes.size == plan.commands.size && outcomes.all { it.status == "ok" }
    val success = allRan && plan.refused.isEmpty() && plan.blocked == null && verify.checkRan && verify.checkPassed && verify.leftovers.isEmpty() &&
        (sweep == null || !sweep.counts || sweep.clean)
    val sb = StringBuilder()
    if (headline != null) sb.append(headline).append('\n')
    for (o in outcomes) {
        val label = when (o.status) { "ok" -> "ok"; "timeout" -> "TIMEOUT"; "notRun" -> "NOT RUN"; else -> "FAILED" }
        sb.append(label).append(": ").append(o.command)
        if (o.status != "ok" && o.output.isNotEmpty()) sb.append(" - ").append(o.output.replace('\n', ' '))
        sb.append('\n')
    }
    if (sweep != null) for (l in sweep.killLog) sb.append(l.replace('\n', ' ')).append('\n')
    return StopReport(success, sb.toString().trimEnd().take(2000), verify.leftovers, notChecked, outcomes)
}

internal fun pathsOverlap(a: String, b: String): Boolean {
    val x = a.trimEnd('/'); val y = b.trimEnd('/')
    if (x.isEmpty() || y.isEmpty()) return false
    return x == y || x.startsWith("$y/") || y.startsWith("$x/")
}

internal fun pluginsUsingPath(path: String, others: Map<String, List<String>>): List<String> =
    others.filter { (_, ps) -> ps.any { pathsOverlap(path, it) } }.keys.sorted()

internal fun commandPaths(commands: List<String>, check: String?): List<String> {
    val re = Regex("(?<![A-Za-z0-9_./-])/[A-Za-z0-9_./-]+")
    val out = LinkedHashSet<String>()
    for (c in commands + listOfNotNull(check)) for (m in re.findAll(c)) {
        val p = m.value.trimEnd('/', '.')
        if (p.split('/').count { it.isNotEmpty() } >= 3) out.add(p)
    }
    return out.toList()
}

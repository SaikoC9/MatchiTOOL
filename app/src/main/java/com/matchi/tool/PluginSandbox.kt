package com.matchi.tool

internal const val SBX_PREFIX = "sbx:"
internal const val SBX_AT = "sbx:at.read"
internal const val SBX_ROUTER = "sbx:router:"
internal const val SBX_SHELL = "sbx:shell:"
internal const val SBX_NET = "sbx:net:"

internal const val SBX_MAX_ROUTER = 20
internal const val SBX_MAX_SHELL = 10
internal const val SBX_MAX_NET = 10
internal const val SBX_SHELL_MAX_LEN = 300

internal class SandboxNeeds(val caps: List<String>, val problems: List<String>)

private val NEEDS_DECL = Regex("^\\s*(?://+|/?\\*+|#)?\\s*@matchi-needs\\s+(\\S.*?)\\s*$")
private val ROUTER_FIELD = Regex("^[A-Za-z0-9_]{1,60}$")
private val NET_HOST = Regex("^[a-z0-9](?:[a-z0-9.-]{0,98}[a-z0-9])?$")

internal fun sandboxNeeds(code: String, shellProblem: (String) -> String? = { null }): SandboxNeeds {
    var at = false
    val router = java.util.TreeSet<String>()
    val shell = LinkedHashSet<String>()
    val net = java.util.TreeSet<String>()
    val problems = ArrayList<String>()
    for (line in code.lineSequence().take(80)) {
        val spec = NEEDS_DECL.find(line)?.groupValues?.get(1) ?: continue
        val kind = spec.substringBefore(':').trim().lowercase()
        val value = if (spec.contains(':')) spec.substringAfter(':').trim() else ""
        when (kind) {
            "at.read" -> if (value.isEmpty()) at = true else problems.add("at.read takes no value")
            "router" -> {
                val names = value.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                if (names.isEmpty()) problems.add("router needs field names, for example: router: signalbar,lan_ipaddr")
                for (n in names) {
                    if (!ROUTER_FIELD.matches(n)) problems.add("router field \"${n.take(30)}\" is not allowed (letters, digits and _ only)")
                    else if (n !in router && router.size >= SBX_MAX_ROUTER) problems.add("at most $SBX_MAX_ROUTER router fields")
                    else router.add(n)
                }
            }
            "shell" -> {
                val why: String? = when {
                    value.isEmpty() -> "shell needs a command"
                    value.length > SBX_SHELL_MAX_LEN -> "a shell command is longer than $SBX_SHELL_MAX_LEN characters"
                    value.any { it.code < 32 || it.code == 127 } -> "a shell command may not hold control characters"
                    else -> shellProblem(value)?.let { "shell command refused ($it)" }
                }
                if (why != null) problems.add(why)
                else if (value !in shell && shell.size >= SBX_MAX_SHELL) problems.add("at most $SBX_MAX_SHELL shell commands")
                else shell.add(value)
            }
            "net" -> {
                val h = value.lowercase().removePrefix("https://").trimEnd('/')
                if (!NET_HOST.matches(h) || h.contains("..")) problems.add("net host \"${value.take(40)}\" is not a plain host name")
                else if (h !in net && net.size >= SBX_MAX_NET) problems.add("at most $SBX_MAX_NET hosts")
                else net.add(h)
            }
            else -> problems.add("unknown need \"${kind.take(30)}\"")
        }
    }
    val caps = ArrayList<String>()
    if (at) caps.add(SBX_AT)
    for (n in router) caps.add(SBX_ROUTER + n)
    for (c in shell) caps.add(SBX_SHELL + c)
    for (h in net) caps.add(SBX_NET + h)
    return SandboxNeeds(caps, problems)
}

internal fun effectiveCaps(code: String, hosts: List<String>, sandboxed: Boolean, shellProblem: (String) -> String? = { null }): List<String> =
    if (sandboxed) sandboxNeeds(code, shellProblem).caps + uninstallCaps(code) else pluginCaps(code, hosts)

internal fun sandboxGrant(approvedCaps: List<String>?, integrity: String): List<String> =
    if (integrity == "ok") (approvedCaps ?: emptyList()).filter { it.startsWith(SBX_PREFIX) } else emptyList()

internal fun describeSandboxCap(cap: String): String = when {
    cap == SBX_AT -> "in the sandbox: reads the modem with read-only AT commands, including IMEI, IMSI, ICCID and SIM number"
    cap.startsWith(SBX_ROUTER) -> "in the sandbox: reads router field " + cap.removePrefix(SBX_ROUTER)
    cap.startsWith(SBX_SHELL) -> "in the sandbox: runs this root command: " + cap.removePrefix(SBX_SHELL)
    cap.startsWith(SBX_NET) -> "in the sandbox: contacts " + cap.removePrefix(SBX_NET)
    else -> cap
}

internal fun sandboxCallError(grant: List<String>, op: String, args: List<String>): String? = when (op) {
    "at" -> when {
        SBX_AT !in grant -> "Denied: \"at.read\" not declared."
        args.size != 1 || !RootGate.isReadOnlyAt(args[0]) -> "Read-only AT commands only."
        else -> null
    }
    "router.get" -> {
        val allowed = grant.filter { it.startsWith(SBX_ROUTER) }.map { it.removePrefix(SBX_ROUTER) }.toSet()
        when {
            allowed.isEmpty() -> "not approved: this plugin did not declare any router field"
            args.isEmpty() || args.size > SBX_MAX_ROUTER -> "ask for 1 to $SBX_MAX_ROUTER router fields"
            args.any { it.trim() !in allowed } -> "a router field was not approved"
            else -> null
        }
    }
    "shell" ->
        if (args.size == 1 && (SBX_SHELL + args[0]) in grant) null
        else "Denied: only declared \"shell:\" commands may run."
    else -> "unknown operation"
}

package com.matchi.tool

internal class UndoUse(val chains: List<String>, val bootFiles: List<String>, val commandText: String)

internal class UndoItem(val kind: String, val label: String, val table: String = "", val chain: String = "", val tool: String = "", val path: String = "")

internal class UndoPlan(val items: List<UndoItem>, val notUndone: List<String>, val hash: String)

internal const val UNDO_MAX_CHAINS = 20
internal const val UNDO_MAX_BOOT_FILES = 10

private fun mentionsWord(text: String, word: String): Boolean =
    Regex("(?<![A-Za-z0-9_-])" + Regex.escape(word) + "(?![A-Za-z0-9_-])").containsMatchIn(text)

internal fun undoHash(items: List<UndoItem>): String {
    if (items.isEmpty()) return ""
    val lines = items.map { if (it.kind == "chain") "chain:${it.table} ${it.chain} ${it.tool}" else "boot:${it.path}" }.sorted()
    return sha256Hex(lines.joinToString("\n", postfix = "\n").toByteArray(Charsets.UTF_8))
}

internal fun undoPlan(chains: List<String>, bootFiles: List<String>, others: Map<String, UndoUse>): UndoPlan {
    val items = ArrayList<UndoItem>()
    val notUndone = ArrayList<String>()
    var ignored = 0
    val names = others.keys.sorted()
    val seenChains = LinkedHashSet<String>()
    var chainCount = 0
    for (entry in chains.distinct()) {
        val parsed = parseChainEntry(entry)
        if (parsed == null) { ignored++; continue }
        val (table, chain, tool) = parsed
        if (!seenChains.add(entry)) continue
        val label = "firewall chain $chain ($tool, table $table)"
        val sharers = names.filter { n -> val u = others.getValue(n); entry in u.chains || mentionsWord(u.commandText, chain) }
        if (sharers.isNotEmpty()) { notUndone.add("$label: also used by ${sharers.joinToString(", ")}, so it is kept"); continue }
        if (chainCount >= UNDO_MAX_CHAINS) { notUndone.add("$label: not listed, more than $UNDO_MAX_CHAINS chains"); continue }
        chainCount++
        items.add(UndoItem("chain", label, table = table, chain = chain, tool = tool))
    }
    var bootCount = 0
    for (path in bootFiles.distinct()) {
        if (!isSafeBootFile(path)) { ignored++; continue }
        val label = "boot script ${path.substringAfterLast('/')}"
        val sharers = names.filter { n -> val u = others.getValue(n); path in u.bootFiles || u.commandText.contains(path) }
        if (sharers.isNotEmpty()) { notUndone.add("$label: also used by ${sharers.joinToString(", ")}, so it is kept"); continue }
        if (bootCount >= UNDO_MAX_BOOT_FILES) { notUndone.add("$label: not listed, more than $UNDO_MAX_BOOT_FILES boot scripts"); continue }
        bootCount++
        items.add(UndoItem("boot", label, path = path))
    }
    if (ignored > 0) notUndone.add("$ignored ledger line(s) ignored: not a valid chain or boot script entry")
    return UndoPlan(items, notUndone, undoHash(items))
}

internal const val UNDO_MIN_MS = 5_000L

internal const val UNDO_TIMEOUT_MS = 20_000L

internal const val UNDO_MAX_JUMPS = 40

private val UNDO_CHAIN_STATUSES = setOf("removed", "absent", "failed", "notool")
private val UNDO_BOOT_STATUSES = setOf("removed", "absent", "failed", "refused-symlink", "refused-notfile", "refused-owner", "refused-dir")

internal fun undoScript(plan: UndoPlan, pathPrefix: String = ""): String? {
    if (plan.items.isEmpty()) return null
    val calls = ArrayList<String>()
    for (i in plan.items) {
        when (i.kind) {
            "chain" -> {
                if (chainEntry(i.table, i.chain, i.tool) == null) return null
                calls.add("undo_chain '${i.table}' '${i.chain}' '${i.tool}'")
            }
            "boot" -> {
                if (!isSafeBootFile(i.path)) return null
                calls.add("undo_boot '${i.path}'")
            }
            else -> return null
        }
    }
    if (pathPrefix.any { !(it.isLetterOrDigit() || it == '/' || it == '.' || it == '_' || it == '-') }) return null
    val template = """
set -f
PFX='@PFX@'
find_jump() {
  JP=; JN=
  all=^("^IPT" ^W -t "^T" -S 2>/dev/null)
  parents=
  while IFS= read -r l; do
    case "^l" in
      "-A "*" -j ^C"|"-A "*" -g ^C")
        set -- ^l
        case "^2" in
          ''|"^C"|*[!A-Za-z0-9_-]*) ;;
          *) case " ^parents " in *" ^2 "*) ;; *) parents="^parents ^2" ;; esac ;;
        esac ;;
    esac
  done <<MTUNDO_EOF
^all
MTUNDO_EOF
  for p in ^parents; do
    rules=^("^IPT" ^W -t "^T" -S "^p" 2>/dev/null)
    i=0
    while IFS= read -r l; do
      case "^l" in
        "-A ^p "*)
          i=^((i+1))
          case "^l" in *" -j ^C"|*" -g ^C") JP=^p; JN=^i; return 0 ;; esac ;;
      esac
    done <<MTUNDO_EOF
^rules
MTUNDO_EOF
  done
  return 1
}
undo_chain() {
  T=^1; C=^2; IPT=^3
  if ! command -v "^IPT" >/dev/null 2>&1; then echo "MTUNDO|chain|^T|^C|^IPT|notool"; return; fi
  W=; if "^IPT" -w 5 -t "^T" -S >/dev/null 2>&1; then W="-w 5"; fi   # wait for the xtables lock only where iptables knows -w (1.6.2+); "-w 5" is a fixed word, never plugin text
  if ! "^IPT" ^W -t "^T" -S "^C" >/dev/null 2>&1; then echo "MTUNDO|chain|^T|^C|^IPT|absent"; return; fi
  d=0; k=0
  while [ ^k -lt @MAXJUMPS@ ] && find_jump; do
    k=^((k+1))
    "^IPT" ^W -t "^T" -D "^JP" "^JN" >/dev/null 2>&1 || break
    d=^((d+1))
  done
  echo "MTUNDO|jumps|^T|^C|^IPT|^d"
  if find_jump; then echo "MTUNDO|chain|^T|^C|^IPT|failed"; return; fi
  "^IPT" ^W -t "^T" -F "^C" >/dev/null 2>&1
  "^IPT" ^W -t "^T" -X "^C" >/dev/null 2>&1
  if "^IPT" ^W -t "^T" -S "^C" >/dev/null 2>&1; then echo "MTUNDO|chain|^T|^C|^IPT|failed"; else echo "MTUNDO|chain|^T|^C|^IPT|removed"; fi
}
undo_boot() {
  f="^PFX^1"; d=^{f%/*}; dd=^{d%/*}
  if [ -L "^dd" ] || [ -L "^d" ]; then echo "MTUNDO|boot|^1|refused-dir"; return; fi
  if [ -L "^f" ]; then echo "MTUNDO|boot|^1|refused-symlink"; return; fi
  if [ ! -e "^f" ]; then echo "MTUNDO|boot|^1|absent"; return; fi
  if [ ! -f "^f" ]; then echo "MTUNDO|boot|^1|refused-notfile"; return; fi
  u=^(stat -c %u "^f" 2>/dev/null)
  if [ "^u" != 0 ]; then echo "MTUNDO|boot|^1|refused-owner"; return; fi
  rm -f "^f" 2>/dev/null
  if [ -e "^f" ] || [ -L "^f" ]; then echo "MTUNDO|boot|^1|failed"; else echo "MTUNDO|boot|^1|removed"; fi
}
@CALLS@
echo "MTUNDO-END"
""".trimIndent()
    return template.replace('^', '$').replace("@PFX@", pathPrefix).replace("@MAXJUMPS@", UNDO_MAX_JUMPS.toString()).replace("@CALLS@", calls.joinToString("\n"))
}

internal class UndoAnswers(val status: Map<String, String>, val jumps: Map<String, Int>)

internal fun parseUndoRun(output: String): UndoAnswers {
    val st = LinkedHashMap<String, String>(); val jumps = LinkedHashMap<String, Int>()
    for (raw in output.split('\n')) {
        val f = raw.trimEnd('\r').split('|')
        if (f.isEmpty() || f[0] != "MTUNDO") continue
        when {
            f.size == 6 && f[1] == "chain" && f[5] in UNDO_CHAIN_STATUSES && chainEntry(f[2], f[3], f[4]) != null -> st["chain ${f[2]} ${f[3]} ${f[4]}"] = f[5]
            f.size == 6 && f[1] == "jumps" && chainEntry(f[2], f[3], f[4]) != null -> f[5].toIntOrNull()?.let { jumps["${f[2]} ${f[3]} ${f[4]}"] = it }
            f.size == 4 && f[1] == "boot" && isSafeBootFile(f[2]) && f[3] in UNDO_BOOT_STATUSES -> st["boot ${f[2]}"] = f[3]
        }
    }
    return UndoAnswers(st, jumps)
}

internal class UndoStopResult(val counts: Boolean, val ran: Boolean, val log: List<String>, val leftovers: List<String>, val notChecked: List<String>) {
    val clean: Boolean get() = !counts || (ran && leftovers.isEmpty())

    companion object {
        fun notRun(plan: UndoPlan, why: String) = UndoStopResult(
            plan.items.isNotEmpty(), false, plan.items.map { "NOT RUN: undo ${it.label}" },
            plan.items.map { "not undone: ${it.label} ($why)" }, listOf("undo did not run ($why)"),
        )
    }
}

private fun undoKey(i: UndoItem) = if (i.kind == "chain") "chain ${i.table} ${i.chain} ${i.tool}" else "boot ${i.path}"

internal fun runUndoStop(
    plan: UndoPlan,
    totalMs: Long,
    start: Long,
    now: () -> Long,
    exec: (String, Long) -> ShellResult,
    onRun: (String) -> Unit = {},
    pathPrefix: String = "",
): UndoStopResult {
    if (plan.items.isEmpty()) return UndoStopResult(false, false, emptyList(), emptyList(), emptyList())
    val script = undoScript(plan, pathPrefix) ?: return UndoStopResult.notRun(plan, "an item could not be used safely")
    val t = totalMs - (now() - start)
    if (t < UNDO_MIN_MS) return UndoStopResult.notRun(plan, "the ${totalMs / 1000} s total ran out")
    for (i in plan.items) onRun("undo ${i.label}")
    val r = try { exec(script, minOf(t, UNDO_TIMEOUT_MS)) } catch (e: Exception) { ShellResult(false, "could not run: ${e.message ?: e.javaClass.simpleName}") }
    val ans = parseUndoRun(r.content)
    val log = ArrayList<String>(); val left = ArrayList<String>()
    for (i in plan.items) {
        val st = ans.status[undoKey(i)]
        val jumps = if (i.kind == "chain") ans.jumps["${i.table} ${i.chain} ${i.tool}"] ?: 0 else 0
        val extra = if (jumps > 0) " ($jumps jump rule(s) removed first)" else ""
        when (st) {
            "removed" -> log.add("undo: removed ${i.label}$extra")
            "absent" -> log.add("undo: already gone: ${i.label}")
            "notool" -> { log.add("undo: NOT DONE ${i.label}: ${i.tool} not found"); left.add("not undone: ${i.label} (${i.tool} not found)") }
            "failed" -> { log.add("undo: FAILED ${i.label}$extra"); left.add("still there: ${i.label}") }
            null -> { log.add("undo: NO ANSWER for ${i.label}"); left.add("not undone: ${i.label} (the undo script gave no answer)") }
            else -> { log.add("undo: refused ${i.label} ($st)"); left.add("not undone: ${i.label} (${st.orEmpty().removePrefix("refused-")} check failed)") }
        }
    }
    if (!r.success) log.add((if (r.content.contains("[timeout after")) "undo TIMEOUT: " else "undo FAILED: ") + r.content.trim().take(STOP_OUTPUT_MAX).replace('\n', ' '))
    return UndoStopResult(true, true, log, left, emptyList())
}

internal fun withUndo(base: StopReport, undo: UndoStopResult?): StopReport {
    if (undo == null || !undo.counts) return base
    val log = (base.log.lines() + undo.log).filter { it.isNotEmpty() }.joinToString("\n").take(2000)
    return StopReport(base.success && undo.clean, log, (base.leftovers + undo.leftovers).distinct(), base.notChecked + undo.notChecked, base.outcomes)
}

private val VERIFY_CHAIN_STATUSES = setOf("present", "absent", "notool", "error")
private val VERIFY_BOOT_STATUSES = setOf("present", "absent")

internal fun undoVerifyScript(plan: UndoPlan, pathPrefix: String = ""): String? {
    if (plan.items.isEmpty()) return null
    val calls = ArrayList<String>()
    for (i in plan.items) {
        when (i.kind) {
            "chain" -> { if (chainEntry(i.table, i.chain, i.tool) == null) return null; calls.add("chk_chain '${i.table}' '${i.chain}' '${i.tool}'") }
            "boot" -> { if (!isSafeBootFile(i.path)) return null; calls.add("chk_boot '${i.path}'") }
            else -> return null
        }
    }
    if (pathPrefix.any { !(it.isLetterOrDigit() || it == '/' || it == '.' || it == '_' || it == '-') }) return null
    val verifyTemplate = """
set -f
PFX='@PFX@'
chk_chain() {
  T=^1; C=^2; IPT=^3
  if ! command -v "^IPT" >/dev/null 2>&1; then echo "MTCHK|chain|^T|^C|^IPT|notool"; return; fi
  W=; if "^IPT" -w 5 -t "^T" -S >/dev/null 2>&1; then W="-w 5"; fi   # wait for the xtables lock only where iptables knows -w (1.6.2+); "-w 5" is a fixed word, never plugin text
  all=^("^IPT" ^W -t "^T" -S 2>&1); rc=^?
  if [ ^rc -ne 0 ]; then
    # the kernel has no such table (for example no IPv6 nat on this router): it cannot hold the chain, so it is "absent". Any other failure (lock, permission) stays "error".
    case "^all" in
      *"Table does not exist"*|*"can't initialize"*) echo "MTCHK|chain|^T|^C|^IPT|absent"; return ;;
    esac
    echo "MTCHK|chain|^T|^C|^IPT|error"; return
  fi
  st=absent
  while IFS= read -r l; do
    if [ "^l" = "-N ^C" ]; then st=present; fi
  done <<MTCHK_EOF
^all
MTCHK_EOF
  echo "MTCHK|chain|^T|^C|^IPT|^st"
}
chk_boot() {
  f="^PFX^1"
  if [ -e "^f" ] || [ -L "^f" ]; then echo "MTCHK|boot|^1|present"; else echo "MTCHK|boot|^1|absent"; fi
}
@CALLS@
echo "MTCHK-END"
""".trimIndent()
    return verifyTemplate.replace('^', '$').replace("@PFX@", pathPrefix).replace("@CALLS@", calls.joinToString("\n"))
}

internal fun parseUndoVerify(output: String): Map<String, String> {
    val out = LinkedHashMap<String, String>()
    for (raw in output.split('\n')) {
        val f = raw.trimEnd('\r').split('|')
        if (f.isEmpty() || f[0] != "MTCHK") continue
        when {
            f.size == 6 && f[1] == "chain" && f[5] in VERIFY_CHAIN_STATUSES && chainEntry(f[2], f[3], f[4]) != null -> out["chain ${f[2]} ${f[3]} ${f[4]}"] = f[5]
            f.size == 4 && f[1] == "boot" && isSafeBootFile(f[2]) && f[3] in VERIFY_BOOT_STATUSES -> out["boot ${f[2]}"] = f[3]
        }
    }
    return out
}

internal class UndoVerify(val counts: Boolean, val ran: Boolean, val leftovers: List<String>, val notes: List<String>) {
    companion object {
        fun notRun(plan: UndoPlan, why: String) = UndoVerify(plan.items.isNotEmpty(), false, emptyList(), if (plan.items.isEmpty()) emptyList() else listOf("undo re-check did not run ($why)"))
    }
}

internal fun verifyUndo(
    plan: UndoPlan,
    totalMs: Long,
    start: Long,
    now: () -> Long,
    exec: (String, Long) -> ShellResult,
    onRun: (String) -> Unit = {},
    pathPrefix: String = "",
): UndoVerify {
    if (plan.items.isEmpty()) return UndoVerify(false, false, emptyList(), emptyList())
    val script = undoVerifyScript(plan, pathPrefix) ?: return UndoVerify.notRun(plan, "an item could not be used safely")
    val t = totalMs - (now() - start)
    if (t < MIN_STOP_COMMAND_MS) return UndoVerify.notRun(plan, "the ${totalMs / 1000} s total ran out")
    onRun("undo re-check (read-only: is each item still there)")
    val r = try { exec(script, minOf(t, SWEEP_PROBE_TIMEOUT_MS)) } catch (e: Exception) { ShellResult(false, "could not run: ${e.message ?: e.javaClass.simpleName}") }
    val st = parseUndoVerify(r.content)
    val left = ArrayList<String>(); val notes = ArrayList<String>()
    var answered = 0
    for (i in plan.items) {
        when (st[undoKey(i)]) {
            "present" -> { answered++; left.add("still there: ${i.label}") }
            "absent" -> answered++
            "notool" -> notes.add("re-check: ${i.tool} not found, so it cannot show that ${i.label} is gone")
            "error" -> notes.add("re-check: the ${i.tool} list of table ${i.table} could not be read, so it cannot show that ${i.label} is gone")
            else -> notes.add("re-check gave no answer for ${i.label}")
        }
    }
    if (answered < plan.items.size && !r.success) notes.add("re-check failed: " + r.content.trim().take(STOP_OUTPUT_MAX).replace('\n', ' '))
    return UndoVerify(true, answered == plan.items.size, left, notes)
}

internal fun withUndoVerify(base: StopVerify, v: UndoVerify?): StopVerify {
    if (v == null || !v.counts) return base
    val baseOk = base.declared == 0 || base.checkPassed
    return StopVerify(
        base.checkRan || v.ran,
        baseOk && v.ran && v.leftovers.isEmpty(),
        (base.leftovers + v.leftovers).distinct(),
        base.notes + v.notes,
        base.declared + 1,
    )
}

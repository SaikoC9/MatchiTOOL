package com.matchi.tool

object ReaperModel {
    const val BASE_DIR = Footprint.BASE_DIR
    const val DIR = "$BASE_DIR/reaper"
    const val SCRIPT_PATH = "$DIR/matchi_reaper.sh"
    const val PID_FILE = "$DIR/watch.pid"

    const val STUB_PATH = "/data/adb/service.d/matchi_reaper.sh"

    const val SNAP_PATH = "$DIR/plugins.snap"
    const val MANIFEST_PATH = "$DIR/plugins.manifest"

    const val UPDATING_MARKER = "$BASE_DIR/updating"

    const val STUB_VERSION = 1
    const val SCRIPT_MARK = "@@REAPER_SCRIPT@@"
    const val SIZE_MARK = "@@SIZE@@"
    const val EOF_MARK = "MATCHI_REAPER_EOF"
    const val SNAP_EOF_MARK = "MATCHI_SNAP_EOF"
    const val MANIFEST_EOF_MARK = "MATCHI_MANIFEST_EOF"
    const val SNAP_TEXT_MARK = "@@SNAP_TEXT@@"
    const val MANIFEST_TEXT_MARK = "@@MANIFEST_TEXT@@"
    const val SNAP_SIZE_MARK = "@@SNAP_SIZE@@"
    const val MANIFEST_SIZE_MARK = "@@MANIFEST_SIZE@@"

    private val versionRx = Regex("^# MATCHI_REAPER_VERSION=(\\d+)\\s*$", RegexOption.MULTILINE)

    /** The "# MATCHI_REAPER_VERSION=n" header of a script text, or null. */
    fun scriptVersion(text: String): Int? = versionRx.find(text.take(2000))?.groupValues?.get(1)?.toIntOrNull()

    fun needsReinstall(installed: Int?, bundled: Int?): Boolean = bundled != null && (installed == null || installed < bundled)

    /** Same rule for the stub text: its "# MATCHI_REAPER_STUB=n" header must equal [STUB_VERSION]. */
    fun stubCurrent(installedStub: Int?): Boolean = installedStub == STUB_VERSION

    fun installCommand(script: String): String? {
        val body = script.trimEnd('\n')
        if (scriptVersion(body) == null || body.contains(EOF_MARK) || body.contains("MATCHI_STUB_EOF")) return null
        val size = body.toByteArray(Charsets.UTF_8).size + 1   // the here-document adds the final newline
        return INSTALL_TEMPLATE.replace('\u00a7', '$').replace(SIZE_MARK, size.toString()).replace(SCRIPT_MARK, body)
    }

    fun snapshotCommand(snap: String, manifest: String): String? {
        val s = snap.trimEnd('\n'); val m = manifest.trimEnd('\n')
        for (t in listOf(s, m)) {
            if (t.isEmpty() || t.contains("@@") || t.contains('\u00a7') || t.contains(SNAP_EOF_MARK) || t.contains(MANIFEST_EOF_MARK)) return null
            if (t.any { it != '\n' && it.code !in 32..126 }) return null
        }
        return SNAPSHOT_TEMPLATE.replace('\u00a7', '$')
            .replace(SNAP_SIZE_MARK, (s.length + 1).toString()).replace(MANIFEST_SIZE_MARK, (m.length + 1).toString())
            .replace(SNAP_TEXT_MARK, s).replace(MANIFEST_TEXT_MARK, m)
    }

    fun removeCommand(): String = REMOVE_SCRIPT.replace('\u00a7', '$')

    fun statusCommand(): String = STATUS_SCRIPT.replace('\u00a7', '$')

    fun updatingMarkerCommand(): String = "rm -f $UPDATING_MARKER; ( set -C; date +%s > $UPDATING_MARKER ) 2>/dev/null; chmod 600 $UPDATING_MARKER 2>/dev/null"

    data class Status(val installed: Boolean, val version: Int?, val running: Boolean, val stub: Boolean, val stubVersion: Int?)

    fun parseStatus(out: String): Status {
        val m = out.lineSequence().mapNotNull { l -> val i = l.indexOf('='); if (i > 0) l.substring(0, i).trim() to l.substring(i + 1).trim() else null }.toMap()
        return Status(m["INSTALLED_SCRIPT"] == "1", m["INSTALLED_VERSION"]?.toIntOrNull(), m["RUNNING"] == "1", m["STUB"] == "1", m["STUB_VERSION"]?.toIntOrNull())
    }

    private const val RUNNING_FN = """
isrun() {
  RUN=0; f=§D/watch.pid
  [ -f "§f" ] || return 0
  p=§(head -n 1 "§f" 2>/dev/null)
  case §p in ''|*[!0-9]*) return 0;; esac
  [ "§p" = "§§" ] && return 0
  kill -0 §p 2>/dev/null || return 0
  T=§(command -v timeout 2>/dev/null) && T='timeout 6'
  a=§(§T ps -A -o PID,ARGS 2>/dev/null | while read -r q r; do [ "§q" = "§p" ] && { echo "§r"; break; }; done)
  case "§a" in *matchi_reaper*) RUN=1;; esac
  return 0
}
stopold() {
  isrun
  if [ "§RUN" = 1 ]; then
    kill §p 2>/dev/null; sleep 1
    kill -0 §p 2>/dev/null && kill -9 §p 2>/dev/null
  fi
  rm -f §D/watch.pid
  return 0
}
"""

    private const val INSTALL_TEMPLATE = """
B=/data/local/matchitool
D=§B/reaper
S=§D/matchi_reaper.sh
STUB=/data/adb/service.d/matchi_reaper.sh
fail() { echo "ERROR=§1"; exit 0; }
$RUNNING_FN
if [ ! -d /data/adb/magisk ] && [ ! -d /data/adb/ksu ] && [ ! -d /data/adb/ap ]; then echo 'NOTE=No Magisk folder found; the watcher keeps running only until the next reboot'; fi
[ -L §B ] && fail 'matchitool folder is a symlink'
mkdir -p §B /data/adb/service.d || fail 'cannot create folders'
[ -L §B ] && fail 'matchitool folder is a symlink'
[ -L §D ] && fail 'reaper folder is a symlink'
mkdir -p §D || fail 'cannot create the reaper folder'
[ -L §D ] && fail 'reaper folder is a symlink'
chown 0:0 §B §D 2>/dev/null
chmod go-w §B 2>/dev/null
chmod 700 §D 2>/dev/null
[ "§(stat -c %u §B 2>/dev/null)" = 0 ] || fail 'matchitool folder is not owned by root'
[ "§(stat -c %u §D 2>/dev/null)" = 0 ] || fail 'reaper folder is not owned by root'
rm -f §S.new §STUB.new
cat > "§S.new" <<'MATCHI_REAPER_EOF'
@@REAPER_SCRIPT@@
MATCHI_REAPER_EOF
chmod 700 "§S.new" 2>/dev/null; chown 0:0 "§S.new" 2>/dev/null
[ "§(wc -c < "§S.new" 2>/dev/null)" = @@SIZE@@ ] || { rm -f "§S.new"; fail 'reaper file was not written completely'; }
cat > "§STUB.new" <<'MATCHI_STUB_EOF'
#!/system/bin/sh
# MATCHI_REAPER_STUB=1
# MatchiTOOL uninstall reaper: boot stub. Starts the watcher at boot. Removes itself when the watcher file is gone.
S=/data/local/matchitool/reaper/matchi_reaper.sh
P=/data/adb/service.d/matchi_reaper.sh
[ -d /data/local ] || exit 0
if [ ! -f "§S" ]; then rm -f "§P" 2>/dev/null; exit 0; fi
if command -v setsid >/dev/null 2>&1; then SS=setsid; else SS=; fi
§SS nohup sh "§S" watch </dev/null >/dev/null 2>&1 &
exit 0
MATCHI_STUB_EOF
chmod 755 "§STUB.new" 2>/dev/null; chown 0:0 "§STUB.new" 2>/dev/null
stopold
mv "§S.new" "§S" || { rm -f "§S.new" "§STUB.new"; fail 'cannot write the reaper'; }
mv "§STUB.new" "§STUB" || { rm -f "§STUB.new"; fail 'cannot write the boot stub'; }
chcon u:object_r:magisk_file:s0 "§STUB" 2>/dev/null
if command -v setsid >/dev/null 2>&1; then SS=setsid; else SS=; fi
§SS nohup sh "§S" watch </dev/null >/dev/null 2>&1 &
i=0; RUN=0
while [ §i -lt 6 ]; do sleep 1; isrun; [ "§RUN" = 1 ] && break; i=§((i + 1)); done
echo INSTALLED=1
echo RUNNING=§RUN
"""

    private const val SNAPSHOT_TEMPLATE = """
B=/data/local/matchitool
D=§B/reaper
fail() { echo "ERROR=§1"; exit 0; }
[ -L §B ] && fail 'matchitool folder is a symlink'
[ -d §D ] || fail 'reaper folder is missing'
[ -L §D ] && fail 'reaper folder is a symlink'
[ "§(stat -c %u §B 2>/dev/null)" = 0 ] || fail 'matchitool folder is not owned by root'
[ "§(stat -c %u §D 2>/dev/null)" = 0 ] || fail 'reaper folder is not owned by root'
rm -f §D/plugins.snap.new §D/plugins.manifest.new
cat > "§D/plugins.snap.new" <<'MATCHI_SNAP_EOF'
@@SNAP_TEXT@@
MATCHI_SNAP_EOF
cat > "§D/plugins.manifest.new" <<'MATCHI_MANIFEST_EOF'
@@MANIFEST_TEXT@@
MATCHI_MANIFEST_EOF
chmod 600 "§D/plugins.snap.new" "§D/plugins.manifest.new" 2>/dev/null
chown 0:0 "§D/plugins.snap.new" "§D/plugins.manifest.new" 2>/dev/null
[ "§(wc -c < "§D/plugins.snap.new" 2>/dev/null)" = @@SNAP_SIZE@@ ] || { rm -f §D/plugins.snap.new §D/plugins.manifest.new; fail 'plugins.snap was not written completely'; }
[ "§(wc -c < "§D/plugins.manifest.new" 2>/dev/null)" = @@MANIFEST_SIZE@@ ] || { rm -f §D/plugins.snap.new §D/plugins.manifest.new; fail 'plugins.manifest was not written completely'; }
mv "§D/plugins.manifest.new" "§D/plugins.manifest" || { rm -f §D/plugins.snap.new §D/plugins.manifest.new; fail 'cannot write plugins.manifest'; }
mv "§D/plugins.snap.new" "§D/plugins.snap" || { rm -f §D/plugins.snap.new; fail 'cannot write plugins.snap'; }
echo SNAPSHOT=1
"""

    private const val REMOVE_SCRIPT = """
D=/data/local/matchitool/reaper
STUB=/data/adb/service.d/matchi_reaper.sh
$RUNNING_FN
stopold
rm -f §STUB
[ -L §D ] && rm -f §D || rm -rf §D
echo REMOVED=1
"""

    private const val STATUS_SCRIPT = """
D=/data/local/matchitool/reaper
S=§D/matchi_reaper.sh
STUB=/data/adb/service.d/matchi_reaper.sh
$RUNNING_FN
if [ -f §S ]; then
  echo INSTALLED_SCRIPT=1
  sed -n 's/^# MATCHI_REAPER_VERSION=/INSTALLED_VERSION=/p' §S | head -n 1
fi
isrun
echo RUNNING=§RUN
if [ -f §STUB ]; then
  echo STUB=1
  sed -n 's/^# MATCHI_REAPER_STUB=/STUB_VERSION=/p' §STUB | head -n 1
else
  echo STUB=0
fi
"""
}

package com.matchi.tool

import android.app.*
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.util.Log
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class HostService : Service() {
    @Volatile private var host: KtorHost? = null
    @Volatile private var web: WebServer? = null
    private val initialized = AtomicBoolean(false)
    private val bootTasksRunning = AtomicBoolean(false)
    @Volatile private var destroyed = false
    private val seenLanIfs = HashSet<String>()   // only touched by the single fixed-delay watcher task
    private var lanTicks = 0                      // same: only that task
    private val workers: ScheduledExecutorService by lazy { Executors.newScheduledThreadPool(4) }   // boot scripts + IMEI keeper hold two threads for up to ~3 min; the firewall check, router detection and retries must not queue behind them

    override fun onStartCommand(i: Intent?, f: Int, id: Int): Int {
        LogCatcher.initialize(applicationContext)
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel("matchi") == null) nm.createNotificationChannel(NotificationChannel("matchi", "MatchiTOOL", NotificationManager.IMPORTANCE_MIN))
        val n = (if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, "matchi") else Notification.Builder(this))
            .setContentTitle("MatchiTOOL running").setContentText("LAN · port ${Prefs.PORT}")
            .setSmallIcon(R.drawable.ic_stat_matchi).build()
        startForeground(1, n)
        if (!DeviceGate.supported) {   // ZTE F50 only: nothing may start on another device
            LogCatcher.log("WARNING", "HostService", "Device not supported (ZTE F50 only): ${DeviceGate.describe().replace('\n', ' ')}")
            stopForeground(Service.STOP_FOREGROUND_REMOVE); stopSelf()
            return START_NOT_STICKY
        }

        if (initialized.compareAndSet(false, true)) {
            workers.execute { startWebHost() }
            // Hide the "MatchiTOOL running" notification. Android needs a notification for a foreground service, so the service keeps
            // running; the root manager is asked to stop showing this app's notifications (the same switch as Settings > Apps >
            // MatchiTOOL > Notifications). Needs root; without it nothing changes and the silent notification stays.
            // Root is often not ready right after boot, so it is tried a few times and stops after the first success.
            val notificationHidden = AtomicBoolean(false)
            for (delay in longArrayOf(6, 45, 120)) {
                workers.schedule(Runnable {
                    try {
                        if (!notificationHidden.get()) {
                            // Set it, then read it back: "yes" only when Android really reports the switch as ignore (an unknown
                            // operation name on this ROM must not count as success and stop the retries).
                            val r = RootShell.run(applicationContext, "cmd appops set $packageName POST_NOTIFICATION ignore; cmd appops get $packageName POST_NOTIFICATION", 10_000)
                            val done = r.success && r.content.contains("ignore", ignoreCase = true)
                            // Root answered but this ROM ignores the switch ("No operations"): retrying cannot help, so stop and say so once.
                            val unsupported = !done && r.success && r.content.contains("No operations", ignoreCase = true)
                            if (done || unsupported) notificationHidden.set(true)
                            LogCatcher.log("INFO", "HostService", "Notification hidden: ${if (done) "yes" else if (unsupported) "not supported on this ROM (hide it in Android app settings)" else "no (root not available): ${r.content.take(120)}"}")
                        }
                    } catch (e: Exception) { LogCatcher.log("WARNING", "HostService", "Hide notification failed: ${e.message}") }
                }, delay, TimeUnit.SECONDS)
            }
            // Exclude this app from Android battery optimization (the fix the Full diagnose names for "Host is slow"). Needs root; tried at 20 s and 120 s,
            // stops after the first success. Nothing else changes: no wake lock is held.
            val idleWhitelisted = AtomicBoolean(false)
            for (delay in longArrayOf(20, 120)) {
                workers.schedule(Runnable {
                    try {
                        if (!idleWhitelisted.get()) {
                            val r = RootShell.run(applicationContext, "cmd deviceidle whitelist +$packageName; cmd deviceidle whitelist | grep -c $packageName", 10_000)
                            val done = r.success && (r.content.trim().lastOrNull() ?: '0') != '0'
                            if (done) idleWhitelisted.set(true)
                            LogCatcher.log("INFO", "HostService", "Battery optimization exemption: ${if (done) "yes" else "no: " + r.content.take(100)}")
                        }
                    } catch (e: Exception) { LogCatcher.log("WARNING", "HostService", "Battery exemption failed: ${e.message}") }
                }, delay, TimeUnit.SECONDS)
            }
            // The router web API (and root) are often not ready 4 s after boot, so the password search is retried a few times;
            // each call returns at once when the password is already known or the search has ended.
            for (delay in longArrayOf(4, 30, 90, 180)) {
                workers.schedule({
                    try { ZteClient.autoDetect(applicationContext) }
                    catch (e: Exception) { LogCatcher.log("WARNING", "HostService", "Router auto-detect failed: ${e.message}") }
                }, delay, TimeUnit.SECONDS)
            }
            // Recheck the firewall after boot/network bring-up without spawning duplicate thread sets.
            for (delay in longArrayOf(3, 30, 90)) {
                workers.schedule({
                    try { HostControl.openLanFirewall(applicationContext) }
                    catch (e: Exception) { LogCatcher.log("WARNING", "HostService", "LAN firewall check failed: ${e.message}") }
                }, delay, TimeUnit.SECONDS)
            }
            // A hotspot or USB tether switched on AFTER the checks above never got its rule. Every 45 s the interface list is read
            // (no root needed) and the firewall is opened again when a new interface name shows up. As a safety net (Android may
            // hide an interface from the app) the script also runs about every 5 minutes anyway; it checks with "iptables -C"
            // first, so a repeat is harmless. workers.shutdownNow() in onDestroy() stops this timer.
            workers.scheduleWithFixedDelay({
                try {
                    lanTicks++
                    val names = HostControl.lanInterfaceNames().split(',').filter { it.isNotEmpty() }
                    val fresh = names.filter { it !in seenLanIfs }
                    seenLanIfs.retainAll(names.toSet())   // a vanished interface is forgotten, so it is opened again when it returns
                    val periodic = lanTicks % 7 == 0
                    if (fresh.isNotEmpty() || periodic) {
                        seenLanIfs.addAll(names)
                        LogCatcher.log("INFO", "HostService", "LAN firewall opened (new interfaces: ${fresh.joinToString(",").ifEmpty { "none" }}, periodic=$periodic)")
                        HostControl.openLanFirewall(applicationContext)
                    }
                } catch (e: Exception) { LogCatcher.log("WARNING", "HostService", "LAN interface watch failed: ${e.message}") }
            }, 45, 45, TimeUnit.SECONDS)
            // "Turn Wi-Fi off while USB tethering is on": starts its own loop when the switch is on (and, with the switch off, looks once for a
            // state file left by a killed app, so Wi-Fi is never left off). See WifiAutoLoop.
            try { WifiAutoLoop.sync(applicationContext) } catch (e: Exception) { LogCatcher.log("WARNING", "HostService", "Wi-Fi auto switch start failed: ${e.message}") }
            // Saved per-device speed limits: the loop applies them once the hotspot is up and again after a hotspot restart. See SpeedLimitLoop.
            try { SpeedLimitLoop.sync(applicationContext) } catch (e: Exception) { LogCatcher.log("WARNING", "HostService", "Speed limit loop start failed: ${e.message}") }
            workers.scheduleWithFixedDelay({
                try { DailyUsage.poll(applicationContext) } catch (e: Exception) { Quiet.note("HostService.dailyUsage", e) }
            }, 40, 60, TimeUnit.SECONDS)
            // Uninstall reaper: a small root watcher outside the app sandbox that wipes the root-side leftovers after Android removed the app
            // (see Reaper, docs/UNINSTALL_WIPE.md). Installed and started when the switch is ON (default); asks for no root when it is OFF.
            // Root is often not ready right after boot, so it is tried again later and stops after the first success.
            val reaperReady = AtomicBoolean(false)
            for (delay in longArrayOf(20, 150)) {
                workers.schedule(Runnable {
                    try { if (!reaperReady.get() && Reaper.ensureCurrent(applicationContext)) reaperReady.set(true) }
                    catch (e: Exception) { LogCatcher.log("WARNING", "HostService", "Reaper check failed: ${e.message}") }
                }, delay, TimeUnit.SECONDS)
            }
            // One-time: delete the root temp files older versions left in /data/local/tmp (they are no longer used).
            if (!Prefs.oldTmpCleaned(applicationContext)) workers.schedule({ cleanOldTmpFiles() }, 200, TimeUnit.SECONDS)   // after the boot tasks, when root slots are free
        }
        if (i?.action == ACTION_RUN_BOOT_TASKS) runBootTasks()
        // After an app update only the boot-capture script and the uninstall reaper are refreshed (both ask for no root when switched off).
        // The reaper kept watching during the update (it skips while the "updating" marker is fresh); a newer shipped version replaces it here.
        if (i?.action == ACTION_AFTER_UPDATE) workers.execute {
            try { BootLogd.ensureCurrent(this) } catch (e: Exception) { LogCatcher.log("ERROR", "HostService", "Boot capture check failed: ${e.message}") }
            try { Reaper.ensureCurrent(this) } catch (e: Exception) { LogCatcher.log("ERROR", "HostService", "Reaper check failed: ${e.message}") }
        }
        return START_STICKY
    }

    /**
     * Starts the console (Ktor + Netty, see KtorHost): HTTPS with the software key (TLS 1.3 + 1.2, then 1.2), plain HTTP only as the last resort.
     * KtorHost sets [Tls.active] before it listens and checks every HTTPS try with a real handshake. [destroyed] is checked between steps,
     * so a host that was still starting when onDestroy() ran stops again instead of keeping the port bound with no service.
     * The shared state (WebServer) is made once and lives as long as the service, so the login lockout survives a host restart.
     */
    private fun startWebHost() {
        if (destroyed || host != null) return
        val w = web ?: try { WebServer(applicationContext).also { web = it } } catch (e: Exception) {
            LogCatcher.log("ERROR", "HostService", "Web host could not be created: ${e.message}")
            scheduleStartRetry()
            return
        }
        val h = KtorHost(applicationContext, Prefs.PORT)
        val env = KtorGuardEnv(applicationContext, w.guard)
        host = h
        val ok = try { h.start(destroyed = { destroyed }) { matchiModule(w, env) } } catch (e: Exception) {
            LogCatcher.log("ERROR", "HostService", "Web host start failed: ${e.message}")
            false
        }
        if (destroyed) { stopQuietly(h); if (host === h) host = null; return }
        if (ok) return   // KtorHost logged the address and set Tls.ready
        stopQuietly(h)
        if (host === h) host = null
        Tls.active = false
        Tls.ready = false
        LogCatcher.log("ERROR", "HostService", "Web host did not start after retries")
        scheduleStartRetry()
    }

    private fun stopQuietly(h: KtorHost) { try { h.stop() } catch (e: Exception) { Quiet.note("HostService.stopQuietly", e) } }

    private fun scheduleStartRetry() {
        if (!destroyed && !workers.isShutdown) workers.schedule({ if (host == null) startWebHost() }, 15, TimeUnit.SECONDS)
    }

    /** Exact names only. rm does not follow symlinks, so a planted link is removed, never its target. Retried at the next start if root was not available. */
    private fun cleanOldTmpFiles() {
        try {
            val r = RootShell.run(this, OLD_TMP_CLEANUP, 20_000)
            if (r.success) Prefs.setOldTmpCleaned(applicationContext)
            LogCatcher.log("INFO", "HostService", "Old temp files: ${if (r.success) "removed" else "not removed (root not available?)"}")
        } catch (e: Exception) { LogCatcher.log("WARNING", "HostService", "Old temp cleanup failed: ${e.message}") }
    }

    private fun runBootTasks() {
        if (!bootTasksRunning.compareAndSet(false, true)) return
        // The boot scripts (up to 170 s) and the IMEI keeper run in separate workers, so the modem is not left on the
        // factory IMEI for minutes while a slow boot script runs. The flag is released when both have finished.
        val pending = java.util.concurrent.atomic.AtomicInteger(3)
        fun finished() { if (pending.decrementAndGet() == 0) bootTasksRunning.set(false) }
        workers.execute {
            try {
                val result = RootShell.run(this, BOOT_SCRIPT.replace('\u00a7', '$'), 170_000)
                LogCatcher.log("INFO", "HostService", "Boot tasks: ${if (result.success) "completed" else "not completed"}: ${result.content.take(1200)}")
                if (!result.success) logHungBootScript()
            } catch (e: Exception) { LogCatcher.log("ERROR", "HostService", "Boot tasks failed: ${e.message}") }
            finally { finished() }
        }
        workers.execute {
            // The console promises "Saved for every boot" for a chosen IMEI: write it again if the firmware put the old one
            // back. Waits up to 60 s for the modem; does nothing when no IMEI was saved; at most 3 failed tries per slot.
            try {
                val imei = ImeiGuard.apply(this, 20, false)
                LogCatcher.log("INFO", "HostService", "IMEI keeper: ${imei.take(600)}")
            } catch (e: Exception) { LogCatcher.log("ERROR", "HostService", "IMEI keeper failed: ${e.message}") }
            finally { finished() }
        }
        // A router IP change leaves a pending note; check that the router came back as wanted (own thread: it can wait up to 2 minutes).
        LanRevert.start(this, 0L)
        workers.execute { try { AghDoor.closeAll(this) } catch (e: Exception) { Quiet.note("HostService.aghDoor", e) } }   // no AdGuard Home page door survives a host restart
        workers.execute {
            // Why did the app process die last time (crash, ANR, memory kill, update)? Android 11+ only.
            try { ExitReasons.logNew(this) } catch (e: Exception) { LogCatcher.log("ERROR", "HostService", "Exit reasons failed: ${e.message}") }
        }
        workers.execute {
            // Boot-time log capture: re-install the Magisk script after an app update, or start it if it is not running.
            try { BootLogd.ensureCurrent(this) } catch (e: Exception) { LogCatcher.log("ERROR", "HostService", "Boot capture check failed: ${e.message}") }
            finally { finished() }
        }
    }

    /** After a boot run that did not finish: name the script that was running (boot.current) in events.log, then remove the marker. */
    private fun logHungBootScript() {
        try {
            val r = RootShell.run(this, HUNG_RUN_NOTE.replace('\u00a7', '$'), 10_000)
            if (r.content.isNotBlank()) LogCatcher.log("WARNING", "HostService", "Boot tasks did not finish: ${r.content.take(300)}")
        } catch (e: Exception) { Quiet.note("HostService.logHungBootScript", e) }
    }

    override fun onDestroy() {
        destroyed = true   // first: a host that is still starting sees this and stops itself again
        Tls.ready = false
        try { workers.shutdownNow() } catch (e: Exception) { Quiet.note("HostService.onDestroy", e) }
        try { WifiAutoLoop.shutdown() } catch (e: Exception) { Quiet.note("HostService.onDestroy", e) }   // the state file stays; the next start carries on
        try { SpeedLimitLoop.stop() } catch (e: Exception) { Quiet.note("HostService.onDestroy", e) }   // the rules stay on the phone; the next start carries on
        // Netty's stop waits up to ~1.5 s: never on the main thread. Not joined; a new host retries its port (KtorHost.listen).
        val h = host
        host = null
        if (h != null) Thread({ stopQuietly(h) }, "host-stop").apply { isDaemon = true }.start()
        try { stopLiveHub() } catch (e: Exception) { Quiet.note("HostService.liveHub", e) }   // no root reader left behind when the service stops
        // Close the hotspot-side port again. Run off the main thread and wait at most 3 s, so stopping the service can never hang.
        // (If the process is killed without onDestroy the rule stays; the next start finds it with "iptables -C" and reuses it.)
        try {
            val closer = Thread { try { HostControl.closeLanFirewall(applicationContext) } catch (e: Exception) { Quiet.note("HostService.closeFirewall", e) } }
            closer.isDaemon = true; closer.start(); closer.join(3000)
        } catch (e: Exception) { Quiet.note("HostService.onDestroy", e) }
        try {
            val door = Thread { try { AghDoor.closeAll(applicationContext) } catch (e: Exception) { Quiet.note("HostService.aghDoor", e) } }
            door.isDaemon = true; door.start(); door.join(3000)
        } catch (e: Exception) { Quiet.note("HostService.onDestroy", e) }
        RootShell.closeAll()
        initialized.set(false)
        super.onDestroy()
    }

    override fun onBind(i: Intent?): IBinder? = null

    companion object {
        const val ACTION_RUN_BOOT_TASKS = "com.matchi.tool.RUN_BOOT_TASKS"
        const val ACTION_AFTER_UPDATE = "com.matchi.tool.AFTER_UPDATE"

        /** Files that versions before the root-only temp folder left behind (names are fixed, nothing is matched by pattern). */
        private const val OLD_TMP_CLEANUP = "rm -rf /data/local/tmp/matchi_jobs /data/local/tmp/matchi_memory_clean\n" +
            "rm -f /data/local/tmp/mt_isms.sh /data/local/tmp/matchi_update.log /data/local/tmp/.matchi_out_prev.apk\n" +
            "rm -f /data/local/matchitool/sms_delete_debug.txt\n" +   // written by 1.2.27 builds before patched14; it lists SMS text
            "exit 0"

        /**
         * Boot tasks run as root, so they only run from files nobody else can change: the folder, boot.sh and every
         * boot.d script must be a real file/folder (no symlink) owned by root. If group/other can write to a root-owned
         * entry, that permission is removed first. Anything else is skipped and written to events.log. Each script runs
         * with its own 25 s limit (`timeout`); a timeout or a non-zero exit is written to events.log and the next script
         * still runs. The whole call may take up to 170 s (it used to be one 60 s limit for ALL scripts together, so one
         * slow script silently cancelled the rest).
         * (\u00a7 stands for the dollar sign so this block stays readable; it is replaced before the script runs.)
         */
        private const val HUNG_RUN_NOTE = """
D=/data/local/matchitool
[ ! -L §D ] && [ "§(stat -c %u §D 2>/dev/null)" = 0 ] || exit 0
S=§(cat §D/boot.current 2>/dev/null | head -c 200)
if [ -n "§S" ]; then
  echo "§(date '+%F %T') boot: run did not finish; last script running: §S" >> §D/events.log 2>/dev/null
  echo "last script running: §S"
fi
rm -f §D/boot.current 2>/dev/null
true
"""
        private const val BOOT_SCRIPT = """
D=/data/local/matchitool
LOG=§D/events.log
note() { echo "boot: §*"; echo "§(date '+%F %T') boot: §*" >> §LOG 2>/dev/null; }
trusted() {
  [ ! -L "§1" ] || return 1
  st=§(stat -c '%u %A' "§1" 2>/dev/null) || return 1
  set -- "§1" §st
  [ "§2" = 0 ] || return 1
  case "§3" in ?????-??-?) ;; *) chmod go-w "§1" 2>/dev/null ;; esac
  return 0
}
# Why a path was refused, in plain words: "symlink", "owner uid N (must be root)" or "stat failed". Same checks as trusted() above.
why() {
  [ ! -L "§1" ] || { echo "symlink"; return; }
  u=§(stat -c %u "§1" 2>/dev/null) || { echo "stat failed"; return; }
  echo "owner uid §u (must be root)"
}
T=25
# One script, its own time limit: a slow or failing script is logged to events.log and the next one still runs.
runone() {
  echo "§1" > §D/boot.current 2>/dev/null   # if the whole run is killed by the outer limit, the app reads this to log which script hung
  # Everything this script starts carries MATCHI_PLUGIN=boot-NAME (NAME = the script's file name), so the Plugin guard can see programs that
  # only start at boot (AdGuard Home, Bypass). Without a tag they were invisible to it until the plugin was switched off and on again.
  b=§(basename "§1" .sh | sed 's/[^A-Za-z0-9._-]/_/g' | cut -c1-34)
  if [ "§b" = boot ] || [ -z "§b" ]; then G=boot; else G="boot-§b"; fi
  export MATCHI_PLUGIN="§G"
  if command -v timeout >/dev/null 2>&1; then timeout §T /system/bin/sh "§1"; rc=§?
  else
    # No timeout command on this ROM: a small watchdog stops the script after §T s, so one hanging script cannot block the rest.
    /system/bin/sh "§1" & P=§!
    ( sleep §T; kill -9 §P 2>/dev/null ) >/dev/null 2>&1 & W=§!
    wait §P; rc=§?
    kill §W 2>/dev/null
  fi
  unset MATCHI_PLUGIN
  case §rc in
    0) ;;
    124|137|143) note "§1 stopped: no answer within §{T}s (timeout), later scripts continue" ;;
    *) note "§1 exited with code §rc" ;;
  esac
}
[ -d §D ] || { echo 'No MatchiTOOL boot tasks registered'; exit 0; }
trusted §D || { note "skipped: §D: §(why §D)"; exit 0; }
rm -f §D/boot.current 2>/dev/null
if [ -f §D/boot.sh ]; then
  if trusted §D/boot.sh; then runone §D/boot.sh; else note "skipped boot.sh: §(why §D/boot.sh)"; fi
else echo 'No MatchiTOOL boot tasks registered'; fi
if [ -d §D/boot.d ]; then
  if trusted §D/boot.d; then
    for f in §D/boot.d/*.sh; do
      [ -f "§f" ] || continue
      if trusted "§f"; then runone "§f"; else note "skipped §f: §(why "§f")"; fi
    done
  else note "skipped boot.d: §(why §D/boot.d)"; fi
fi
rm -f §D/boot.current 2>/dev/null
true
"""
    }
}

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
    private val seenLanIfs = HashSet<String>()
    private var lanTicks = 0                      // same: only that task
    private val workers: ScheduledExecutorService by lazy { Executors.newScheduledThreadPool(4) }

    private var shutdownReceiver: android.content.BroadcastReceiver? = null
    private fun registerShutdownReceiver() {
        if (shutdownReceiver != null) return
        val r = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                try { SaikoRoot.unlockBeforeShutdown(applicationContext) } catch (e: Exception) { Quiet.note("HostService.shutdownReceiver", e) }
            }
        }
        shutdownReceiver = r
        registerReceiver(r, android.content.IntentFilter(Intent.ACTION_SHUTDOWN))
    }

    override fun onStartCommand(i: Intent?, f: Int, id: Int): Int {
        LogCatcher.initialize(applicationContext)
        startForegroundNotification()
        if (!DeviceGate.supported) return stopUnsupported()
        if (initialized.compareAndSet(false, true)) startOnce()
        if (i?.action == ACTION_RUN_BOOT_TASKS) runBootTasks()
        if (i?.action == ACTION_AFTER_UPDATE) workers.execute { refreshBootHelpers() }
        return START_STICKY
    }

    private fun startForegroundNotification() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            if (nm.getNotificationChannel(NotifyChannel.ID) == null) nm.createNotificationChannel(NotificationChannel(NotifyChannel.ID, "MatchiTOOL", NotificationManager.IMPORTANCE_MIN))
            if (nm.getNotificationChannel(NotifyChannel.OLD_ID) != null) nm.deleteNotificationChannel(NotifyChannel.OLD_ID)
        }
        val n = (if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, NotifyChannel.ID) else Notification.Builder(this))
            .setContentTitle("MatchiTOOL running").setContentText("LAN · port ${Prefs.PORT}")
            .setSmallIcon(R.drawable.ic_stat_matchi).build()
        startForeground(1, n)
    }

    private fun stopUnsupported(): Int {
        LogCatcher.log("WARNING", "HostService", "Device not supported (ZTE F50 only): ${DeviceGate.describe().replace('\n', ' ')}")
        stopForeground(Service.STOP_FOREGROUND_REMOVE); stopSelf()
        return START_NOT_STICKY
    }

    private fun startOnce() {
        registerShutdownReceiver()
        workers.execute { startWebHost() }
        hideNotificationLater()
        exemptBatteryLater()
        detectRouterLater()
        keepLanFirewallOpen()
        keepRootArmed()
        startLoops()
        ensureReaperLater()
        cleanOldTmpLater()
    }

    private fun hideNotificationLater() {
        val notificationHidden = AtomicBoolean(false)
        for (delay in longArrayOf(6, 45, 120)) {
            workers.schedule(Runnable {
                try {
                    if (!notificationHidden.get()) {
                        val r = RootShell.run(applicationContext, "cmd appops set $packageName POST_NOTIFICATION ignore; cmd appops get $packageName POST_NOTIFICATION", 10_000)
                        val done = r.success && r.content.contains("ignore", ignoreCase = true)
                        val unsupported = !done && r.success && r.content.contains("No operations", ignoreCase = true)
                        if (done || unsupported) notificationHidden.set(true)
                        LogCatcher.log("INFO", "HostService", "Notification hidden: ${if (done) "yes" else if (unsupported) "not supported on this ROM (hide it in Android app settings)" else "no (root not available): ${r.content.take(120)}"}")
                    }
                } catch (e: Exception) { LogCatcher.log("WARNING", "HostService", "Hide notification failed: ${e.message}") }
            }, delay, TimeUnit.SECONDS)
        }
    }

    private fun exemptBatteryLater() {
        val idleWhitelisted = AtomicBoolean(false)
        for (delay in longArrayOf(20, 120)) {
            workers.schedule(Runnable {
                try {
                    if (!idleWhitelisted.get()) {
                        val pm = getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
                        if (pm.isIgnoringBatteryOptimizations(packageName)) {
                            idleWhitelisted.set(true)
                            Prefs.setBatteryNeeded(applicationContext, false)
                            LogCatcher.log("INFO", "HostService", "Battery optimization exemption: already on")
                            return@Runnable
                        }
                        val r = RootShell.run(applicationContext, "cmd deviceidle whitelist +$packageName; cmd deviceidle whitelist | grep -c $packageName", 10_000)
                        val done = r.success && (r.content.trim().lastOrNull() ?: '0') != '0'
                        if (done) idleWhitelisted.set(true)
                        if (!done && delay == 120L) Prefs.setBatteryNeeded(applicationContext, true)
                        LogCatcher.log("INFO", "HostService", "Battery optimization exemption: ${if (done) "yes" else "no: " + r.content.take(100)}")
                    }
                } catch (e: Exception) { LogCatcher.log("WARNING", "HostService", "Battery exemption failed: ${e.message}") }
            }, delay, TimeUnit.SECONDS)
        }
    }

    private fun detectRouterLater() {
        for (delay in longArrayOf(4, 30, 90, 180)) {
            workers.schedule({
                try { ZteClient.autoDetect(applicationContext) }
                catch (e: Exception) { LogCatcher.log("WARNING", "HostService", "Router auto-detect failed: ${e.message}") }
            }, delay, TimeUnit.SECONDS)
        }
    }

    private fun keepLanFirewallOpen() {
        for (delay in longArrayOf(3, 30, 90)) {
            workers.schedule({
                try { HostControl.openLanFirewall(applicationContext) }
                catch (e: Exception) { LogCatcher.log("WARNING", "HostService", "LAN firewall check failed: ${e.message}") }
            }, delay, TimeUnit.SECONDS)
        }
        workers.scheduleWithFixedDelay({
            try {
                lanTicks++
                val names = HostControl.lanInterfaceNames().split(',').filter { it.isNotEmpty() }
                val fresh = names.filter { it !in seenLanIfs }
                seenLanIfs.retainAll(names.toSet())
                val periodic = lanTicks % 7 == 0
                if (fresh.isNotEmpty() || periodic) {
                    seenLanIfs.addAll(names)
                    LogCatcher.log("INFO", "HostService", "LAN firewall opened (new interfaces: ${fresh.joinToString(",").ifEmpty { "none" }}, periodic=$periodic)")
                    HostControl.openLanFirewall(applicationContext)
                }
            } catch (e: Exception) { LogCatcher.log("WARNING", "HostService", "LAN interface watch failed: ${e.message}") }
        }, 45, 45, TimeUnit.SECONDS)
    }

    private fun keepRootArmed() {
        val rearmPacer = SaikoCore.RearmPacer()
        fun rearmTick() {
            var wait = 30L
            try { wait = rearmPacer.next(SaikoRoot.rearm(applicationContext)) { LogCatcher.log("INFO", "HostService", it) } }
            catch (e: Exception) { LogCatcher.log("WARNING", "HostService", "Root bootstrap re-arm failed: ${e.message}") }
            try { workers.schedule(Runnable { rearmTick() }, wait, TimeUnit.SECONDS) }
            catch (_: java.util.concurrent.RejectedExecutionException) { }
        }
        workers.schedule(Runnable { rearmTick() }, 20, TimeUnit.SECONDS)
    }

    private fun startLoops() {
        try { WifiAutoLoop.sync(applicationContext) } catch (e: Exception) { LogCatcher.log("WARNING", "HostService", "Wi-Fi auto switch start failed: ${e.message}") }
        try { SpeedLimitLoop.sync(applicationContext) } catch (e: Exception) { LogCatcher.log("WARNING", "HostService", "Speed limit loop start failed: ${e.message}") }
        workers.scheduleWithFixedDelay({
            try { DailyUsage.poll(applicationContext) } catch (e: Exception) { Quiet.note("HostService.dailyUsage", e) }
        }, 40, 60, TimeUnit.SECONDS)
    }

    private fun ensureReaperLater() {
        val reaperReady = AtomicBoolean(false)
        for (delay in longArrayOf(20, 150)) {
            workers.schedule(Runnable {
                try { if (!reaperReady.get() && Reaper.ensureCurrent(applicationContext)) reaperReady.set(true) }
                catch (e: Exception) { LogCatcher.log("WARNING", "HostService", "Reaper check failed: ${e.message}") }
            }, delay, TimeUnit.SECONDS)
        }
    }

    private fun cleanOldTmpLater() {
        if (!Prefs.oldTmpCleaned(applicationContext)) workers.schedule({ cleanOldTmpFiles() }, 200, TimeUnit.SECONDS)
    }

    private fun refreshBootHelpers() {
        try { BootLogd.ensureCurrent(this) } catch (e: Exception) { LogCatcher.log("ERROR", "HostService", "Boot capture check failed: ${e.message}") }
        try { Reaper.ensureCurrent(this) } catch (e: Exception) { LogCatcher.log("ERROR", "HostService", "Reaper check failed: ${e.message}") }
        try { hookBoot() } catch (e: Exception) { LogCatcher.log("ERROR", "HostService", "Hook update failed: ${e.message}") }
    }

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
        if (ok) return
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

    private fun cleanOldTmpFiles() {
        try {
            when (OldTmpGate.step(Prefs.oldTmpCleaned(applicationContext), RootShell.inMatchiUserMode())) {
                OldTmpGate.Step.DONE -> return
                OldTmpGate.Step.SKIP_USER -> { LogCatcher.log("INFO", "HostService", "Old temp files: skipped (app user)"); return }
                OldTmpGate.Step.RUN -> {}
            }
            val r = RootShell.run(this, OLD_TMP_CLEANUP, 20_000)
            if (r.success) Prefs.setOldTmpCleaned(applicationContext)
            val msg = if (r.success) "removed" else if (RootShell.matchiUserMode(r)) "skipped (app user)" else "not removed"
            LogCatcher.log("INFO", "HostService", "Old temp files: $msg")
        } catch (e: Exception) { LogCatcher.log("WARNING", "HostService", "Old temp cleanup failed: ${e.message}") }
    }

    private fun runBootTasks() {
        if (!bootTasksRunning.compareAndSet(false, true)) return
        val pending = java.util.concurrent.atomic.AtomicInteger(3)
        fun finished() { if (pending.decrementAndGet() == 0) bootTasksRunning.set(false) }
        workers.execute {
            try {
                SaikoRoot.rearm(this)
                SaikoRoot.waitUntilActiveIfWanted(this, 20_000L)
                val result = RootShell.run(this, BOOT_SCRIPT.replace('\u00a7', '$'), 170_000)
                LogCatcher.log("INFO", "HostService", "Boot tasks: ${if (result.success) "completed" else "not completed"}: ${result.content.take(1200)}")
                if (!result.success) logHungBootScript()
            } catch (e: Exception) { LogCatcher.log("ERROR", "HostService", "Boot tasks failed: ${e.message}") }
            finally { finished() }
        }
        workers.execute {
            try {
                SaikoRoot.waitUntilActiveIfWanted(this, 20_000L)
                val imei = ImeiGuard.apply(this, 20, false)
                LogCatcher.log("INFO", "HostService", "IMEI keeper: ${imei.take(600)}")
            } catch (e: Exception) { LogCatcher.log("ERROR", "HostService", "IMEI keeper failed: ${e.message}") }
            finally { finished() }
        }
        LanRevert.start(this, 0L)
        workers.execute { try { AghDoor.closeAll(this) } catch (e: Exception) { Quiet.note("HostService.aghDoor", e) } }
        workers.execute {
            try { ExitReasons.logNew(this) } catch (e: Exception) { LogCatcher.log("ERROR", "HostService", "Exit reasons failed: ${e.message}") }
        }
        workers.execute {
            try { sambaBoot() } catch (e: Exception) { LogCatcher.log("ERROR", "HostService", "Samba boot failed: ${e.message}") }
        }
        workers.execute {
            try { BootLogd.ensureCurrent(this) } catch (e: Exception) { LogCatcher.log("ERROR", "HostService", "Boot capture check failed: ${e.message}") }
            finally { finished() }
        }
    }

    private fun hookBoot() {
        if (!Prefs.hookOn(this)) return
        try { SaikoRoot.rearm(this) } catch (e: Exception) { Quiet.note("HostService.hookBoot", e) }
        SambaHook.ensureJobsDir(filesDir)
        for (i in 0 until SAMBA_TRIES) {
            val h = SambaHook.reapplyWhile({ Prefs.hookOn(this) }, HookAsset.body(this), { HookAsset.bin(this) }) { RootShell.run(this, it, 60_000L) }
            LogCatcher.log("INFO", "HostService", "Hook boot: ${if (h?.ok == true) "ok" else h?.error}")
            // Root can come a little after the app does.
            if (h == null || h.ok || h.error != SambaShares.NEEDS_ROOT) break
            if (i < SAMBA_TRIES - 1) Thread.sleep(SAMBA_WAIT_MS)
        }
    }

    private fun sambaBoot() {
        try { SaikoRoot.rearm(this) } catch (e: Exception) { Quiet.note("HostService.sambaBoot", e) }
        hookBoot()
        if (!Prefs.sambaOn(this)) return
        repeat(SAMBA_TRIES) { i ->
            val r = SambaShares.reapplyWhile({ Prefs.sambaOn(this) }, { Prefs.sambaRo(this) }, { Prefs.hookOn(this) }) { RootShell.run(this, it, 60_000L) }
            LogCatcher.log("INFO", "HostService", "Samba boot: ${if (r?.ok == true) "ok" else r?.error}")
            if (r == null || r.ok || !SambaShares.waitable(r.error)) return
            if (i < SAMBA_TRIES - 1) Thread.sleep(SAMBA_WAIT_MS)
        }
    }

    private fun logHungBootScript() {
        try {
            val r = RootShell.run(this, HUNG_RUN_NOTE.replace('\u00a7', '$'), 10_000)
            if (r.content.isNotBlank()) LogCatcher.log("WARNING", "HostService", "Boot tasks did not finish: ${r.content.take(300)}")
        } catch (e: Exception) { Quiet.note("HostService.logHungBootScript", e) }
    }

    override fun onDestroy() {
        destroyed = true
        Tls.ready = false
        try { shutdownReceiver?.let { unregisterReceiver(it) } } catch (e: Exception) { Quiet.note("HostService.shutdownReceiver.unregister", e) }
        shutdownReceiver = null
        try { SaikoRoot.unlockBeforeShutdown(applicationContext) } catch (e: Exception) { Quiet.note("HostService.onDestroy.unlockBeforeShutdown", e) }
        try { workers.shutdownNow() } catch (e: Exception) { Quiet.note("HostService.onDestroy", e) }
        try { WifiAutoLoop.shutdown() } catch (e: Exception) { Quiet.note("HostService.onDestroy", e) }
        try { SpeedLimitLoop.stop() } catch (e: Exception) { Quiet.note("HostService.onDestroy", e) }
        val h = host
        host = null
        if (h != null) Thread({ stopQuietly(h) }, "host-stop").apply { isDaemon = true }.start()
        try { stopLiveHub() } catch (e: Exception) { Quiet.note("HostService.liveHub", e) }
        ParallelShutdown.run(3000, listOf<Pair<String, () -> Unit>>(
            "screenVideo" to { ScreenVideoHub.shutdown(applicationContext); Unit },
            "closeFirewall" to { HostControl.closeLanFirewall(applicationContext); Unit },
            "aghDoor" to { AghDoor.closeAll(applicationContext); Unit }
        )) { site, e -> Quiet.note("HostService.onDestroy.$site", e) }
        RootShell.closeAll()
        initialized.set(false)
        super.onDestroy()
    }

    override fun onBind(i: Intent?): IBinder? = null

    companion object {
        const val ACTION_RUN_BOOT_TASKS = "com.matchi.tool.RUN_BOOT_TASKS"
        const val ACTION_AFTER_UPDATE = "com.matchi.tool.AFTER_UPDATE"
        private const val SAMBA_TRIES = 6
        private const val SAMBA_WAIT_MS = 20_000L

        private const val OLD_TMP_CLEANUP = "rm -rf /data/local/tmp/matchi_jobs /data/local/tmp/matchi_memory_clean /data/local/tmp/matchi_scrdbg\n" +
            "rm -f /data/local/tmp/mt_isms.sh /data/local/tmp/matchi_update.log /data/local/tmp/.matchi_out_prev.apk\n" +
            "rm -f /data/local/matchitool/sms_delete_debug.txt\n" +
            "exit 0"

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
  # Tag with MATCHI_PLUGIN=boot-NAME so the Plugin guard sees boot-only programs.
  b=§(basename "§1" .sh | sed 's/[^A-Za-z0-9._-]/_/g' | cut -c1-34)
  if [ "§b" = boot ] || [ -z "§b" ]; then G=boot; else G="boot-§b"; fi
  export MATCHI_PLUGIN="§G"
  if command -v timeout >/dev/null 2>&1; then timeout §T /system/bin/sh "§1"; rc=§?
  else
    # No timeout command on this ROM: a watchdog stops the script after §T s.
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

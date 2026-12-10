package com.matchi.tool

import android.content.Context
import jcifs.CIFSContext
import jcifs.config.PropertyConfiguration
import jcifs.context.BaseContext
import jcifs.smb.SmbFile
import java.util.Properties
import java.util.concurrent.atomic.AtomicBoolean

/** Self-connects to this device's own SMB share so smbd runs its root preexec immediately, instead of waiting for an external client to browse the share first,... */
object SaikoConnect {
    private val running = AtomicBoolean(false)
    private const val MAX_TRIES = 6
    private const val RETRY_DELAY_MS = 2_000L

    private fun freshContext(): CIFSContext {
        val props = Properties().apply {
            setProperty("jcifs.smb.client.connTimeout", "4000")
            setProperty("jcifs.smb.client.responseTimeout", "4000")
        }
        return BaseContext(PropertyConfiguration(props))
    }

    fun trigger(ctx: Context, shareName: String) {
        if (!running.compareAndSet(false, true)) return
        Thread {
            val cifs = freshContext()
            try {
                val url = "smb://127.0.0.1/$shareName/"
                var tries = 0
                while (tries < MAX_TRIES && !SaikoRoot.isActive(ctx)) {
                    tries++
                    try {
                        SmbFile(url, cifs).exists()
                    } catch (_: Exception) {
                        // smbd may not have picked up the new conf yet; retry
                    }
                    if (!SaikoRoot.isActive(ctx)) Thread.sleep(RETRY_DELAY_MS)
                }
            } finally {
                try { cifs.close() } catch (e: Exception) { Quiet.note("SaikoConnect.close", e) }
                running.set(false)
            }
        }.start()
    }
}

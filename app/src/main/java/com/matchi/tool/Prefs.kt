package com.matchi.tool

import android.content.Context
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import android.util.Log

object Prefs {
    private fun sp(c: Context) = c.getSharedPreferences("matchi", Context.MODE_PRIVATE)
    fun disabled(c: Context): Set<String> = sp(c).getStringSet("disabled", emptySet())!!.toSet()
    fun setEnabled(c: Context, name: String, enabled: Boolean) {
        val d = disabled(c).toMutableSet()
        if (enabled) d.remove(name) else d.add(name)
        sp(c).edit().putStringSet("disabled", d).apply()
    }
    fun pluginOrder(c: Context): List<String> = parsePluginOrder(sp(c).getString("plugin_order", null))
    fun setPluginOrder(c: Context, names: List<String>) {
        sp(c).edit().putString("plugin_order", org.json.JSONArray(names.distinct()).toString()).apply()
    }
    fun pluginTitles(c: Context): Map<String, String> = parsePluginTitles(sp(c).getString("plugin_titles", null))
    fun setPluginTitle(c: Context, name: String, title: String?) {
        val m = pluginTitles(c).toMutableMap()
        if (title.isNullOrBlank()) m.remove(name) else m[name] = title
        sp(c).edit().putString("plugin_titles", org.json.JSONObject(m as Map<*, *>).toString()).apply()
    }
    internal fun pluginRecords(c: Context): Map<String, PluginRecord> = parsePluginRecords(sp(c).getString("plugin_records", null))
    @Synchronized internal fun setPluginRecord(c: Context, name: String, rec: PluginRecord?) {
        val m = pluginRecords(c).toMutableMap()
        if (rec == null) m.remove(name) else m[name] = rec
        sp(c).edit().putString("plugin_records", encodePluginRecords(m)).apply()
    }
    internal fun pluginModes(c: Context): Map<String, String> = parsePluginModes(sp(c).getString("plugin_modes", null))
    @Synchronized internal fun setPluginSandboxed(c: Context, name: String, sandboxed: Boolean) {
        val m = pluginModes(c).toMutableMap()
        if (sandboxed) m[name] = "sandbox" else m.remove(name)
        sp(c).edit().putString("plugin_modes", encodePluginModes(m)).apply()
    }
    fun forgetPlugin(c: Context, name: String) {
        setPluginOrder(c, pluginOrder(c).filter { it != name })
        setPluginTitle(c, name, null)
        setPluginRecord(c, name, null)
        setPluginSandboxed(c, name, false)
    }
    internal fun gatePorts(c: Context): Map<String, Int> = GatePortTable.decode(sp(c).getString("gate_ports", null))
    @Synchronized internal fun setGatePorts(c: Context, m: Map<String, Int>) { sp(c).edit().putString("gate_ports", GatePortTable.encode(m)).apply() }
    fun netStrict(c: Context): Boolean = sp(c).getBoolean("net_strict", true)
    fun setNetStrict(c: Context, v: Boolean) { sp(c).edit().putBoolean("net_strict", v).apply() }
    fun netHosts(c: Context): List<String> = NetPolicy.parse(sp(c).getString("net_hosts", null))
    fun setNetHosts(c: Context, hosts: List<String>) {
        sp(c).edit().putString("net_hosts", org.json.JSONArray(NetPolicy.cleanList(hosts)).toString()).apply()
    }
    fun oldTmpCleaned(c: Context): Boolean = sp(c).getBoolean("old_tmp_cleaned", false)
    fun setOldTmpCleaned(c: Context) { sp(c).edit().putBoolean("old_tmp_cleaned", true).apply() }
    fun batteryNeeded(c: Context): Boolean = sp(c).getBoolean("battery_needed", false)
    fun setBatteryNeeded(c: Context, v: Boolean) { sp(c).edit().putBoolean("battery_needed", v).apply() }
    fun batteryAsks(c: Context): Int = sp(c).getInt("battery_asks", 0)
    fun bumpBatteryAsks(c: Context) { sp(c).edit().putInt("battery_asks", batteryAsks(c) + 1).apply() }
    fun rootOverHttp(c: Context): Boolean = sp(c).getBoolean("root_over_http", false)
    fun setRootOverHttp(c: Context, v: Boolean) { sp(c).edit().putBoolean("root_over_http", v).apply() }
    fun userMode(c: Context): Boolean = sp(c).getBoolean("user_mode", false)
    fun setUserMode(c: Context, v: Boolean) { sp(c).edit().putBoolean("user_mode", v).apply() }
    fun unknownAsks(c: Context): Int = sp(c).getInt("unknown_asks", 0)
    fun bumpUnknownAsks(c: Context) { sp(c).edit().putInt("unknown_asks", unknownAsks(c) + 1).apply() }
    fun adbAuthorized(c: Context): Boolean = sp(c).getBoolean("adb_authorized", false)
    fun setAdbAuthorized(c: Context, v: Boolean) { sp(c).edit().putBoolean("adb_authorized", v).apply() }
    fun adbWarmups(c: Context): Int = sp(c).getInt("adb_warmups", 0)
    fun bumpAdbWarmups(c: Context) { sp(c).edit().putInt("adb_warmups", adbWarmups(c) + 1).apply() }
    fun sambaOn(c: Context): Boolean = sp(c).getBoolean("samba_on", false)
    fun setSambaOn(c: Context, v: Boolean) { sp(c).edit().putBoolean("samba_on", v).apply() }
    fun sambaRo(c: Context): Boolean = sp(c).getBoolean("samba_ro", true)
    fun setSambaRo(c: Context, v: Boolean) { sp(c).edit().putBoolean("samba_ro", v).apply() }
    fun pluginPwOff(c: Context): Boolean = sp(c).getBoolean("plugin_pw_off", false)
    fun setPluginPwOff(c: Context, v: Boolean) { sp(c).edit().putBoolean("plugin_pw_off", v).apply() }
    fun hookOn(c: Context): Boolean = sp(c).getBoolean("hook_on", false)
    fun setHookOn(c: Context, v: Boolean) { sp(c).edit().putBoolean("hook_on", v).apply() }
    fun sambaBootstrapWanted(c: Context): Boolean = sp(c).getBoolean("samba_bootstrap_wanted", false)
    fun setSambaBootstrapWanted(c: Context, v: Boolean) { sp(c).edit().putBoolean("samba_bootstrap_wanted", v).commit() }
    fun wifiAutoTether(c: Context): Boolean = sp(c).getBoolean("wifi_auto_tether", false)
    fun setWifiAutoTether(c: Context, v: Boolean) { sp(c).edit().putBoolean("wifi_auto_tether", v).apply() }
    fun speedLimits(c: Context): String? = sp(c).getString("speed_limits", null)
    @Synchronized fun setSpeedLimits(c: Context, v: String) { sp(c).edit().putString("speed_limits", v).apply() }

    fun liveBinary(c: Context): Boolean = sp(c).getBoolean("live_binary", false)
    fun setLiveBinary(c: Context, v: Boolean) { sp(c).edit().putBoolean("live_binary", v).apply() }
    fun guardOn(c: Context): Boolean = sp(c).getBoolean("guard_on", false)
    fun setGuardOn(c: Context, v: Boolean) { sp(c).edit().putBoolean("guard_on", v).apply() }
    fun guardInterval(c: Context): Int = sp(c).getInt("guard_interval", GuardHost.INTERVAL_S).let { if (GuardHost.validInterval(it)) it else GuardHost.INTERVAL_S }
    fun setGuardInterval(c: Context, v: Int) { if (GuardHost.validInterval(v)) sp(c).edit().putInt("guard_interval", v).apply() }
    fun guardAction(c: Context): String = sp(c).getString("guard_action", GuardHost.ACTION_DEFAULT).let { if (it != null && GuardHost.validAction(it)) it else GuardHost.ACTION_DEFAULT }
    fun setGuardAction(c: Context, v: String) { if (GuardHost.validAction(v)) sp(c).edit().putString("guard_action", v).apply() }
    fun guardRunaway(c: Context): Boolean = sp(c).getBoolean("guard_runaway", true)
    fun setGuardRunaway(c: Context, v: Boolean) { sp(c).edit().putBoolean("guard_runaway", v).apply() }
    fun terms(c: Context): String? = sp(c).getString("terms", null)
    fun setTerms(c: Context, v: String) { sp(c).edit().putString("terms", v).apply() }
    fun termsInit(c: Context) {
        if (terms(c) != null) return
        val state = try {
            @Suppress("DEPRECATION")
            val p = c.packageManager.getPackageInfo(c.packageName, 0)
            TermsGate.firstState(seededVersion(c), p.firstInstallTime, p.lastUpdateTime)
        } catch (e: Exception) { Quiet.note("Prefs.termsInit", e); TermsGate.OK }
        setTerms(c, state)
    }
    fun seededVersion(c: Context): Int = sp(c).getInt("seeded", 0)
    fun setSeededVersion(c: Context, v: Int) { sp(c).edit().putInt("seeded", v).apply() }
    fun zteHost(c: Context): String = sp(c).getString("zte_host", null)?.takeIf { RouterHost.isValid(it) } ?: "192.168.0.1"
    fun setZteHost(c: Context, h: String) {
        require(RouterHost.isValid(h)) { "router address must be a local IPv4 address such as 192.168.0.1 (optionally :port)" }
        sp(c).edit().putString("zte_host", h).apply()
    }
    private const val ZTE_PASS_ENC = "zte_pass_enc"
    private const val ZTE_PASS_LEGACY = "zte_pass"
    private const val STORAGE_RESET = "zte_pass_reset"
    private const val ZTE_KEY_ALIAS = "matchitool_router_credential_v1"

    private fun credentialKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = try { ks.getKey(ZTE_KEY_ALIAS, null) as? SecretKey } catch (e: Exception) {
            if (e is java.security.UnrecoverableKeyException || e is android.security.keystore.KeyPermanentlyInvalidatedException) {
                try { ks.deleteEntry(ZTE_KEY_ALIAS) } catch (e: Exception) { Quiet.note("Prefs.credentialKey", e) }
                null
            } else throw e
        }
        existing?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(KeyGenParameterSpec.Builder(ZTE_KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true)
            .build())
        return gen.generateKey()
    }

    private fun encryptCredential(value: String): String? = try {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, credentialKey())
        val encrypted = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        Base64.encodeToString(cipher.iv + encrypted, Base64.NO_WRAP)
    } catch (e: Exception) { Quiet.note("Prefs.encrypt", e); null }

    private const val GONE = "\u0000gone"
    private const val RETRY = "\u0000retry"

    private fun decryptCredential(value: String): String? = try {
        val all = Base64.decode(value, Base64.NO_WRAP)
        if (all.size <= 12) throw IllegalArgumentException("invalid encrypted credential")
        val iv = all.copyOfRange(0, 12)
        val encrypted = all.copyOfRange(12, all.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, credentialKey(), GCMParameterSpec(128, iv))
        String(cipher.doFinal(encrypted), Charsets.UTF_8)
    } catch (e: Exception) {
        LogCatcher.log("WARNING", "Prefs", "Router password could not be decrypted: ${e.javaClass.simpleName}")
        val permanent = e is javax.crypto.AEADBadTagException || e is java.security.UnrecoverableKeyException ||
            e is android.security.keystore.KeyPermanentlyInvalidatedException || e is IllegalArgumentException
        if (permanent) GONE else RETRY
    }

    @Synchronized fun ztePass(c: Context): String {
        val prefs = sp(c)
        prefs.getString(ZTE_PASS_ENC, null)?.let { blob ->
            val d = decryptCredential(blob)
            if (d == RETRY) return ""
            if (d != null && d != GONE) return d
            LogCatcher.log("WARNING", "Prefs", "Router password storage was reset: the saved password cannot be decrypted. Enter it again.")
            prefs.edit().remove(ZTE_PASS_ENC).putBoolean(STORAGE_RESET, true).apply()
            return ""
        }
        val legacy = prefs.getString(ZTE_PASS_LEGACY, "") ?: ""
        if (legacy.isNotEmpty()) {
            val encrypted = encryptCredential(legacy)
            if (encrypted != null) prefs.edit().putString(ZTE_PASS_ENC, encrypted).remove(ZTE_PASS_LEGACY).apply()
        }
        return legacy
    }

    fun passwordStoredInClear(c: Context): Boolean = !sp(c).getString(ZTE_PASS_LEGACY, "").isNullOrEmpty()

    fun passwordStorageReset(c: Context): Boolean = sp(c).getBoolean(STORAGE_RESET, false)

    @Synchronized fun setZtePass(c: Context, p: String): Boolean {
        val prefs = sp(c)
        if (p.isEmpty()) {
            prefs.edit().remove(ZTE_PASS_ENC).remove(ZTE_PASS_LEGACY).apply()
            return true
        }
        val encrypted = encryptCredential(p)
        if (encrypted == null) {
            LogCatcher.log("WARNING", "Prefs", "Keystore encryption failed: the router password was NOT saved (it is never stored unencrypted)")
            return false
        }
        prefs.edit().remove(STORAGE_RESET).putString(ZTE_PASS_ENC, encrypted).remove(ZTE_PASS_LEGACY).apply()
        return true
    }
    const val MIN_CONSOLE_PW = 10
    private const val CONSOLE_PW = "console_pw"
    private const val CONSOLE_PW_ITER = 310_000

    fun hasConsolePassword(c: Context): Boolean = !sp(c).getString(CONSOLE_PW, null).isNullOrEmpty()

    private fun pbkdf2(pw: String, salt: ByteArray, iter: Int): ByteArray =
        javax.crypto.SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(javax.crypto.spec.PBEKeySpec(pw.toCharArray(), salt, iter, 256)).encoded

    @Synchronized fun setConsolePassword(c: Context, pw: String?) {
        if (pw.isNullOrEmpty()) { sp(c).edit().remove(CONSOLE_PW).commit(); return }
        if (pw.length < MIN_CONSOLE_PW) throw IllegalArgumentException("The console password needs at least $MIN_CONSOLE_PW characters")
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val h = pbkdf2(pw, salt, CONSOLE_PW_ITER)
        sp(c).edit().putString(CONSOLE_PW, "$CONSOLE_PW_ITER:" + Base64.encodeToString(salt, Base64.NO_WRAP) + ":" + Base64.encodeToString(h, Base64.NO_WRAP)).commit()
    }

    @Synchronized private fun rehashIfUnchanged(c: Context, pw: String, checkedAgainst: String) {
        if (sp(c).getString(CONSOLE_PW, "") == checkedAgainst) setConsolePassword(c, pw)
    }

    private fun checkConsolePassword(c: Context, pw: String): Boolean = try {
        val stored = sp(c).getString(CONSOLE_PW, "")!!
        val parts = stored.split(":")
        if (parts.size != 3) false
        else {
            val iter = parts[0].toInt()
            val ok = MessageDigest.isEqual(Base64.decode(parts[2], Base64.NO_WRAP), pbkdf2(pw, Base64.decode(parts[1], Base64.NO_WRAP), iter))
            if (ok && iter < CONSOLE_PW_ITER) {
                try { rehashIfUnchanged(c, pw, stored) } catch (e: Exception) { Quiet.note("Prefs.rehash", e) }
            }
            ok
        }
    } catch (_: Exception) { false }

    fun hasAdminPassword(c: Context): Boolean = hasConsolePassword(c) || ztePass(c).isNotEmpty()
    fun checkAdminPassword(c: Context, pw: String): Boolean {
        if (hasConsolePassword(c)) return checkConsolePassword(c, pw)
        val saved = ztePass(c)
        return saved.isNotEmpty() && MessageDigest.isEqual(saved.toByteArray(Charsets.UTF_8), pw.toByteArray(Charsets.UTF_8))
    }
    const val PORT = 2334
}

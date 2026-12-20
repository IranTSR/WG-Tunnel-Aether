package com.zaneschepke.wireguardautotunnel.aether

import android.content.Context
import android.content.SharedPreferences

/**
 * Shared state for the Aether WARP mode: the running status and the live log of the core process.
 * The VPN service writes it, the Aether screen reads it.
 */
object AetherState {

    @Volatile var running: Boolean = false

    @Volatile var status: String = "Stopped"

    private val logBuffer = StringBuilder()

    private const val MAX_LOG_CHARS = 120_000
    private const val TRIM_TO_CHARS = 80_000

    @Synchronized
    fun log(line: String) {
        logBuffer.append(line).append('\n')
        if (logBuffer.length > MAX_LOG_CHARS) {
            logBuffer.delete(0, logBuffer.length - TRIM_TO_CHARS)
        }
    }

    @Synchronized
    fun clearLog() {
        logBuffer.setLength(0)
    }

    @Synchronized
    fun snapshot(): String = logBuffer.toString()
}

/** Settings of the Aether WARP mode, kept in their own preferences file. */
object AetherPrefs {

    const val PREFS = "aether_warp_settings"
    const val KEY_HELPER_TUNNEL_ID = "helper_tunnel_id"
    const val KEY_SCAN = "scan"
    const val KEY_NOIZE = "noize"
    const val KEY_SNI = "sni"

    val SCAN_PROFILES = listOf("balanced", "turbo", "thorough", "ironclad")
    val NOIZE_PROFILES = listOf("balanced", "firewall", "gfw", "light", "off")

    const val DEFAULT_SCAN = "balanced"
    const val DEFAULT_NOIZE = "balanced"

    fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun helperTunnelId(context: Context): Int = prefs(context).getInt(KEY_HELPER_TUNNEL_ID, -1)

    fun setHelperTunnelId(context: Context, id: Int) {
        prefs(context).edit().putInt(KEY_HELPER_TUNNEL_ID, id).apply()
    }

    fun scan(context: Context): String =
        prefs(context).getString(KEY_SCAN, DEFAULT_SCAN) ?: DEFAULT_SCAN

    fun setScan(context: Context, value: String) {
        prefs(context).edit().putString(KEY_SCAN, value).apply()
    }

    fun noize(context: Context): String =
        prefs(context).getString(KEY_NOIZE, DEFAULT_NOIZE) ?: DEFAULT_NOIZE

    fun setNoize(context: Context, value: String) {
        prefs(context).edit().putString(KEY_NOIZE, value).apply()
    }

    fun sni(context: Context): String = prefs(context).getString(KEY_SNI, "").orEmpty()

    fun setSni(context: Context, value: String) {
        prefs(context).edit().putString(KEY_SNI, value.trim()).apply()
    }
}

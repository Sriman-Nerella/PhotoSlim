package com.photoslim.device

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings

/**
 * Helpers for the settings Vivo/iQOO needs before background work is reliable.
 * Vendor screens are tried only if they exist on this device; the app-details page is
 * always available as a fallback.
 */
object BatteryGuidance {

    data class Shortcut(val label: String, val intent: Intent)

    fun isIgnoringBatteryOptimizations(context: Context): Boolean =
        context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)

    /** System dialog: "Let app always run in background?" */
    @SuppressLint("BatteryLife") // personal sideloaded utility, not distributed on Play
    fun requestExemptionIntent(context: Context): Intent =
        Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}"))

    fun appDetailsIntent(context: Context): Intent =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))

    /** Vivo / iQOO power screens found on OriginOS (verified present on iQOO Neo 10, OriginOS 7). */
    fun vendorShortcuts(context: Context): List<Shortcut> {
        val candidates = listOf(
            Shortcut(
                "iQOO background power usage",
                Intent().setComponent(ComponentName("com.iqoo.powersaving", "com.iqoo.powersaving.BackgroundHighUsageActivity")),
            ),
            Shortcut(
                "Vivo high background power",
                Intent("com.vivo.abe.highpower.search.powermanageractivity").setPackage("com.vivo.abe"),
            ),
            Shortcut(
                "iQOO power manager",
                Intent().setComponent(ComponentName("com.iqoo.powersaving", "com.iqoo.powersaving.PowerManagerSettingsActivity")),
            ),
        )
        val pm = context.packageManager
        return candidates.filter { it.intent.resolveActivity(pm) != null }
    }

    /** Manual steps, shown in the app and in README. */
    val steps = listOf(
        "Battery → Background power consumption (or \"High background power usage\") → PhotoSlim → Allow",
        "Apps → Autostart → PhotoSlim on",
        "Allow \"unrestricted\" battery use when PhotoSlim asks",
        "Open Recents and lock PhotoSlim (swipe down on its card), so clearing Recents does not stop it",
        "Photos permission: \"Allow all\", not \"Select photos\"",
    )
}

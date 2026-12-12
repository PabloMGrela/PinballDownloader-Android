package io.github.pablomgrela.pinballdl.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings

/** Battery optimisation exemption, so downloads keep going with the screen off. */
object Battery {
    fun unrestricted(ctx: Context): Boolean =
        ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName)

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("ui", Context.MODE_PRIVATE)

    /** Ask once, before the first download. */
    fun shouldAsk(ctx: Context): Boolean = !unrestricted(ctx) && !prefs(ctx).getBoolean("batteryAsked", false)

    fun markAsked(ctx: Context) = prefs(ctx).edit().putBoolean("batteryAsked", true).apply()

    @SuppressLint("BatteryLife") // sideloaded download manager: long downloads with the screen off
    fun request(ctx: Context) {
        markAsked(ctx)
        val direct = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}"))
        runCatching { ctx.startActivity(direct) }.onFailure {
            runCatching { ctx.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
        }
    }

    /** Per-brand tips for phones that kill background apps anyway (Samsung, Xiaomi, Huawei...). */
    fun openDontKillMyApp(ctx: Context) {
        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://dontkillmyapp.com/")))
    }
}

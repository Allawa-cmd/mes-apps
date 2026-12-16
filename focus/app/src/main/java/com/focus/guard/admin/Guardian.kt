package com.focus.guard.admin

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings
import android.util.Log
import com.focus.guard.Protection
import com.focus.guard.data.Store
import com.focus.guard.screen.ScreenGuardService

/** Surveillance toutes les 10 s (depuis le filtre reseau, toujours actif). */
object Guardian {
    private const val TAG = "FocusGuardian"
    private var ticks = 0
    private var notRunningTicks = 0
    private var restarting = false

    fun tick(ctx: Context) {
        if (!Store.protectionEnabled) return
        if (restarting) {
            // 2e temps de la relance : on la remet 10 s apres l'avoir coupee (le systeme voit bien le changement).
            restarting = false
            ensureAccessibility(ctx)
        } else {
            ensureAccessibility(ctx)
            // Lecture d'ecran "activee" mais tombee (plantage) : on la coupe ici, on la remet au tour suivant.
            if (isAccessibilityEnabled(ctx) && ScreenGuardService.instance == null && Protection.isScreenOn(ctx)) {
                if (++notRunningTicks >= 3 && canWriteSecureSettings(ctx)) {
                    Log.w(TAG, "Relance de la lecture d'ecran")
                    disableAccessibility(ctx)
                    restarting = true
                    notRunningTicks = 0
                }
            } else {
                notRunningTicks = 0
            }
        }
        if (ticks % 6 == 0) Lockdown.enforce(ctx)
        ticks++
    }

    fun component(ctx: Context) = ComponentName(ctx, ScreenGuardService::class.java)

    fun canWriteSecureSettings(ctx: Context) =
        ctx.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

    fun isAccessibilityEnabled(ctx: Context): Boolean {
        val s = Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
        val me = component(ctx)
        return s.split(':').any { ComponentName.unflattenFromString(it) == me }
    }

    /** Remet la lecture d'ecran si elle a ete coupee (possible grace a la permission donnee par le script PC). */
    fun ensureAccessibility(ctx: Context): Boolean {
        if (isAccessibilityEnabled(ctx)) return true
        if (!canWriteSecureSettings(ctx)) return false
        return try {
            val cr = ctx.contentResolver
            val me = component(ctx)
            val current = Settings.Secure.getString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
            val list = current.split(':').filter { it.isNotBlank() && ComponentName.unflattenFromString(it) != me } +
                me.flattenToString()
            Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, list.joinToString(":"))
            Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
            true
        } catch (t: Throwable) {
            Log.w(TAG, "ensureAccessibility", t)
            false
        }
    }

    fun disableAccessibility(ctx: Context) {
        if (!canWriteSecureSettings(ctx)) return
        try {
            val cr = ctx.contentResolver
            val me = component(ctx)
            val current = Settings.Secure.getString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
            val list = current.split(':').filter { it.isNotBlank() && ComponentName.unflattenFromString(it) != me }
            Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, list.joinToString(":"))
        } catch (t: Throwable) {
            Log.w(TAG, "disableAccessibility", t)
        }
    }
}

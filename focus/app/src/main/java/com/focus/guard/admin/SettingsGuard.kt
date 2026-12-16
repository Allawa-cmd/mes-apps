package com.focus.guard.admin

import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.provider.Settings
import android.util.Log
import com.focus.guard.data.Store

/**
 * Verrou moyen, cote reglages (sans "proprietaire de l'appareil") : remet aussitot
 * - l'heure automatique : sinon, avancer la date de 24 h validerait tout de suite une desactivation demandee ;
 * - le DNS prive en automatique : un DNS prive nomme (dns.google...) contournerait le filtre de Focus.
 *
 * Aucun minuteur : Android previent quand l'un de ces deux reglages change (batterie nulle le reste du temps).
 * Possible grace a la permission WRITE_SECURE_SETTINGS donnee par le script PC.
 */
class SettingsGuard(private val ctx: Context, private val handler: Handler) {
    private companion object {
        const val TAG = "FocusSettings"
        const val PRIVATE_DNS_MODE = "private_dns_mode"
        const val PRIVATE_DNS_SPECIFIER = "private_dns_specifier"
    }

    private val observer = object : ContentObserver(handler) {
        override fun onChange(selfChange: Boolean) = enforce()
    }
    private var registered = false

    fun start() {
        if (registered || !Guardian.canWriteSecureSettings(ctx)) return
        val cr = ctx.contentResolver
        try {
            cr.registerContentObserver(Settings.Global.getUriFor(Settings.Global.AUTO_TIME), false, observer)
            cr.registerContentObserver(Settings.Global.getUriFor(PRIVATE_DNS_MODE), false, observer)
            cr.registerContentObserver(Settings.Global.getUriFor(PRIVATE_DNS_SPECIFIER), false, observer)
            registered = true
        } catch (t: Throwable) {
            Log.w(TAG, "start", t)
        }
        enforce()
    }

    fun stop() {
        if (!registered) return
        registered = false
        try {
            ctx.contentResolver.unregisterContentObserver(observer)
        } catch (_: Throwable) {
        }
    }

    fun enforce() {
        if (!Store.protectionEnabled) return
        val cr = ctx.contentResolver
        try {
            if (Settings.Global.getInt(cr, Settings.Global.AUTO_TIME, 1) != 1) {
                Log.i(TAG, "Heure automatique remise")
                Settings.Global.putInt(cr, Settings.Global.AUTO_TIME, 1)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "auto_time", t)
        }
        try {
            if (Settings.Global.getString(cr, PRIVATE_DNS_MODE) == "hostname") {
                Log.i(TAG, "DNS prive remis en automatique")
                Settings.Global.putString(cr, PRIVATE_DNS_MODE, "opportunistic")
            }
        } catch (t: Throwable) {
            Log.w(TAG, "private_dns", t)
        }
    }
}

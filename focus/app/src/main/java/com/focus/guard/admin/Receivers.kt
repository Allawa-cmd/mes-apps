package com.focus.guard.admin

import android.app.admin.DeviceAdminReceiver
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.focus.guard.Protection

/** Recepteur du verrou fort. */
class AdminReceiver : DeviceAdminReceiver() {
    override fun onEnabled(context: Context, intent: Intent) {
        Lockdown.enforceAsync(context)
    }

    override fun onDisableRequested(context: Context, intent: Intent): CharSequence =
        "Pour désactiver Focus, passe par l'application (délai de 24 h)."
}

/**
 * Sortie de secours, declenchee uniquement depuis le PC :
 *   adb shell am broadcast -n com.focus.guard/.admin.EmergencyReceiver
 * Protegee par la permission DUMP, que seul adb possede (aucune appli ne peut l'envoyer).
 */
class EmergencyReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Log.w("FocusEmergency", "Sortie de secours declenchee depuis le PC")
        Protection.disableEverything(context, wait = true)
        resultCode = 1
        resultData = "Focus desactive"
    }
}

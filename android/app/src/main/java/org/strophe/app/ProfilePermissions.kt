package org.strophe.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.SharedPreferences

fun interface ProfilePermissionHandler {
    fun ask(
        profileName: String,
        origin: String,
        kinds: List<String>,
        onResult: (Boolean) -> Unit
    )
}

class AlertDialogProfilePermissionHandler(
    private val context: Context
) : ProfilePermissionHandler {
    override fun ask(
        profileName: String,
        origin: String,
        kinds: List<String>,
        onResult: (Boolean) -> Unit
    ) {
        val activity = context as? Activity
        if (activity == null) {
            onResult(false)
            return
        }
        val label = kinds.joinToString(" and ")
        AlertDialog.Builder(activity)
            .setTitle("Allow $label?")
            .setMessage("Profile $profileName on $origin")
            .setPositiveButton("Allow") { _, _ -> onResult(true) }
            .setNegativeButton("Deny") { _, _ -> onResult(false) }
            .setOnCancelListener { onResult(false) }
            .show()
    }
}

class ProfilePermissionStore(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun key(profileName: String, origin: String, kind: String): String {
        return "$profileName\n$origin\n$kind"
    }

    fun decided(profileName: String, origin: String, kind: String): Boolean {
        return prefs.contains(key(profileName, origin, kind))
    }

    fun allowed(profileName: String, origin: String, kind: String): Boolean {
        return prefs.getBoolean(key(profileName, origin, kind), false)
    }

    fun remember(
        profileName: String,
        origin: String,
        kinds: List<String>,
        allowed: Boolean
    ) {
        val editor = prefs.edit()
        for (kind in kinds) {
            editor.putBoolean(key(profileName, origin, kind), allowed)
        }
        editor.apply()
    }

    fun clearProfile(profileName: String) {
        val prefix = "$profileName\n"
        val editor = prefs.edit()
        for (key in prefs.all.keys) {
            if (key.startsWith(prefix)) {
                editor.remove(key)
            }
        }
        editor.apply()
    }

    companion object {
        private const val PREFS = "compose_profile_permissions"
    }
}

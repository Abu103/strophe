package org.strophe.app

import android.content.Context
import androidx.webkit.ProfileStore

/**
 * Queues engine profile deletion for the next process start. The WebView
 * profile store refuses to delete a profile that was loaded in this process,
 * so startup processes the queue before any WebView exists.
 */
object ProfileDeletion {
    private const val PREFS = "compose_profile_deletes"
    private const val KEY = "pending"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun queue(context: Context, profileName: String): String? {
        if (profileName.isEmpty()) return "profile name is empty"
        if (profileName == ProfileWebViewFactory.DEFAULT_PROFILE_NAME) {
            return "the engine Default profile cannot be queued for deletion"
        }
        return try {
            val store = prefs(context)
            val pending = LinkedHashSet(
                store.getStringSet(KEY, emptySet()) ?: emptySet()
            )
            pending.add(profileName)
            if (!store.edit().putStringSet(KEY, pending).commit()) {
                return "could not persist queued profile delete"
            }
            null
        } catch (t: Throwable) {
            "could not queue profile delete: ${t.javaClass.simpleName}"
        }
    }

    fun pending(context: Context): List<String> {
        return try {
            prefs(context).getStringSet(KEY, emptySet())?.sorted() ?: emptyList()
        } catch (_: Throwable) {
            emptyList()
        }
    }

    fun processPending(context: Context): List<String> {
        val processed = ArrayList<String>()
        try {
            val store = prefs(context)
            val pending = LinkedHashSet(
                store.getStringSet(KEY, emptySet()) ?: emptySet()
            )
            if (pending.isEmpty()) return processed
            val existing = try {
                ProfileStore.getInstance().getAllProfileNames().toSet()
            } catch (_: Throwable) {
                emptySet()
            }
            for (name in pending.toList()) {
                try {
                    if (name !in existing) {
                        pending.remove(name)
                        processed.add(name)
                        continue
                    }
                    if (ProfileStore.getInstance().deleteProfile(name)) {
                        pending.remove(name)
                        processed.add(name)
                    }
                } catch (_: Throwable) {
                    // Keep the name queued for the next process start.
                }
            }
            store.edit().putStringSet(KEY, pending).commit()
        } catch (_: Throwable) {
        }
        return processed
    }
}

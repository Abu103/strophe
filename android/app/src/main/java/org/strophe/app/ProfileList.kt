package org.strophe.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

data class ProfileEntry(
    val id: String,
    val label: String,
    val colorArgb: Int,
    val monogram: String,
    val lastUrl: String
)

interface ProfileList {
    fun all(): List<ProfileEntry>
    fun create(label: String): ProfileEntry
    fun rename(id: String, label: String): ProfileEntry?
    fun delete(id: String): ProfileEntry?
    fun updateUrl(id: String, url: String)
    fun profileName(id: String): String
}

class SharedPrefsProfileList(context: Context) : ProfileList {
    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    override fun all(): List<ProfileEntry> {
        val raw = prefs.getString(KEY, null) ?: return emptyList()
        return try {
            val array = JSONArray(raw)
            val entries = ArrayList<ProfileEntry>()
            for (i in 0 until array.length()) {
                val item = array.getJSONObject(i)
                entries.add(
                    ProfileEntry(
                        id = item.getString("id"),
                        label = item.getString("label"),
                        colorArgb = item.getInt("colorArgb"),
                        monogram = item.getString("monogram"),
                        lastUrl = item.optString("lastUrl", "")
                    )
                )
            }
            entries
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private fun save(entries: List<ProfileEntry>) {
        val array = JSONArray()
        for (entry in entries) {
            array.put(
                JSONObject()
                    .put("id", entry.id)
                    .put("label", entry.label)
                    .put("colorArgb", entry.colorArgb)
                    .put("monogram", entry.monogram)
                    .put("lastUrl", entry.lastUrl)
            )
        }
        prefs.edit().putString(KEY, array.toString()).apply()
    }

    override fun create(label: String): ProfileEntry {
        val entries = all().toMutableList()
        val clean = label.trim().ifEmpty { "Profile ${entries.size + 1}" }
        val entry = ProfileEntry(
            id = "p" + UUID.randomUUID().toString().replace("-", "").take(8),
            label = clean,
            colorArgb = PALETTE[entries.size % PALETTE.size],
            monogram = monogramFor(clean),
            lastUrl = ""
        )
        entries.add(entry)
        save(entries)
        return entry
    }

    override fun rename(id: String, label: String): ProfileEntry? {
        val clean = label.trim().ifEmpty { return null }
        val entries = all().toMutableList()
        val index = entries.indexOfFirst { it.id == id }
        if (index < 0) return null
        val updated = entries[index].copy(label = clean, monogram = monogramFor(clean))
        entries[index] = updated
        save(entries)
        return updated
    }

    override fun delete(id: String): ProfileEntry? {
        val entries = all().toMutableList()
        val index = entries.indexOfFirst { it.id == id }
        if (index < 0) return null
        val removed = entries.removeAt(index)
        save(entries)
        return removed
    }

    override fun updateUrl(id: String, url: String) {
        val entries = all().toMutableList()
        val index = entries.indexOfFirst { it.id == id }
        if (index < 0) return
        entries[index] = entries[index].copy(lastUrl = url)
        save(entries)
    }

    override fun profileName(id: String): String = "strophe_$id"

    private fun monogramFor(label: String): String {
        return label.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "?"
    }

    companion object {
        private const val PREFS = "compose_profiles"
        private const val KEY = "entries"
        private val PALETTE = intArrayOf(
            0xFF0F766E.toInt(),
            0xFF1D4ED8.toInt(),
            0xFFB45309.toInt(),
            0xFFBE123C.toInt(),
            0xFF0369A1.toInt(),
            0xFF047857.toInt(),
            0xFF9A3412.toInt(),
            0xFF334155.toInt()
        )
    }
}

package ua.kandove.radio

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

data class Station(
    val id: String,
    val name: String,
    val url: String
)

object StationStore {
    private const val PREFS_NAME = "kandove_radio_prefs"
    private const val KEY_STATIONS = "stations_json"

    fun loadAll(context: Context): MutableList<Station> {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_STATIONS, null) ?: return mutableListOf()
        val result = mutableListOf<Station>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val id = obj.optString("id")
                val name = obj.optString("name")
                val url = obj.optString("url")
                if (id.isNotBlank() && name.isNotBlank() && url.isNotBlank()) {
                    result.add(Station(id, name, url))
                }
            }
        } catch (_: Exception) {
            // Ignore corrupted data
        }
        return result
    }

    fun findById(context: Context, id: String?): Station? {
        if (id.isNullOrBlank()) return null
        return loadAll(context).firstOrNull { it.id == id }
    }

    fun add(context: Context, name: String, url: String): Station {
        val list = loadAll(context)
        val station = Station(
            id = UUID.randomUUID().toString(),
            name = name.trim(),
            url = url.trim()
        )
        list.add(station)
        saveAll(context, list)
        return station
    }

    fun update(context: Context, id: String, name: String, url: String): Station? {
        val list = loadAll(context)
        val idx = list.indexOfFirst { it.id == id }
        if (idx < 0) return null
        val updated = Station(id, name.trim(), url.trim())
        list[idx] = updated
        saveAll(context, list)
        return updated
    }

    fun delete(context: Context, id: String) {
        val list = loadAll(context)
        if (list.removeAll { it.id == id }) {
            saveAll(context, list)
        }
    }

    private fun saveAll(context: Context, list: List<Station>) {
        val arr = JSONArray()
        for (s in list) {
            val obj = JSONObject()
            obj.put("id", s.id)
            obj.put("name", s.name)
            obj.put("url", s.url)
            arr.put(obj)
        }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_STATIONS, arr.toString())
            .apply()
    }
}

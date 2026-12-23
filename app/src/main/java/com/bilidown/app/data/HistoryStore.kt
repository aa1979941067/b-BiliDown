package com.bilidown.app.data

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

object HistoryStore {
    private lateinit var sp: SharedPreferences
    private val _items = MutableStateFlow<List<HistoryItem>>(emptyList())
    val items: StateFlow<List<HistoryItem>> = _items.asStateFlow()

    fun init(ctx: Context) {
        sp = ctx.applicationContext.getSharedPreferences("history", Context.MODE_PRIVATE)
        load()
    }

    @Synchronized
    fun add(item: HistoryItem) {
        _items.value = (listOf(item) + _items.value.filter { it.path != item.path }).take(300)
        persist()
    }

    @Synchronized
    fun remove(id: String) {
        _items.value = _items.value.filter { it.id != id }
        persist()
    }

    @Synchronized
    fun clear() {
        _items.value = emptyList()
        persist()
    }

    private fun load() {
        val raw = sp.getString("items", "[]") ?: "[]"
        val list = mutableListOf<HistoryItem>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                list.add(
                    HistoryItem(
                        id = o.optString("id"),
                        title = o.optString("title"),
                        bvid = o.optString("bvid"),
                        quality = o.optString("quality"),
                        path = o.optString("path"),
                        size = o.optLong("size"),
                        time = o.optLong("time"),
                        cover = o.optString("cover")
                    )
                )
            }
        } catch (_: Exception) {
        }
        _items.value = list
    }

    private fun persist() {
        val arr = JSONArray()
        _items.value.forEach { h ->
            arr.put(
                JSONObject().apply {
                    put("id", h.id)
                    put("title", h.title)
                    put("bvid", h.bvid)
                    put("quality", h.quality)
                    put("path", h.path)
                    put("size", h.size)
                    put("time", h.time)
                    put("cover", h.cover)
                }
            )
        }
        sp.edit().putString("items", arr.toString()).apply()
    }
}

// SPDX-FileCopyrightText: 2026 RawLens contributors
// SPDX-License-Identifier: GPL-3.0-or-later
package com.matthew.rawlens

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Series (grouping) metadata on top of the existing LUT library: which LUT belongs to which
 * series and in what order. Files, parsing and rendering are the library's job; this store
 * never touches them, so a deleted or unreadable LUT stays in its list and the render path
 * sees exactly what it saw before.
 *
 * A LUT no series claims is "未分组" (null here), which is also where every LUT imported
 * before this feature lives -- nothing is lost on upgrade.
 */
internal class PhotoLutSeriesStore(context: Context) {
    private val prefs = context.applicationContext
        .getSharedPreferences("photo_lut_series", Context.MODE_PRIVATE)

    private fun read(): JSONObject =
        runCatching { JSONObject(prefs.getString(KEY, "{}") ?: "{}") }.getOrDefault(JSONObject())

    private fun write(json: JSONObject) {
        prefs.edit().putString(KEY, json.toString()).apply()
    }

    fun series(): List<String> {
        val order = read().optJSONArray("order") ?: return emptyList()
        return (0 until order.length()).mapNotNull { order.optString(it).takeIf(String::isNotBlank) }
    }

    fun members(series: String): List<String> {
        val array = read().optJSONObject("members")?.optJSONArray(series) ?: return emptyList()
        return (0 until array.length()).mapNotNull { array.optString(it).takeIf(String::isNotBlank) }
    }

    fun seriesOf(id: String): String? = series().firstOrNull { id in members(it) }

    /** Creates [name]; false when it is blank or already taken (so a rename cannot collide). */
    fun create(name: String): Boolean {
        val clean = name.trim().take(MAX_NAME)
        if (clean.isEmpty()) return false
        val json = read()
        val order = json.optJSONArray("order") ?: JSONArray()
        if ((0 until order.length()).any { order.optString(it) == clean }) return false
        order.put(clean)
        json.put("order", order)
        write(json)
        return true
    }

    fun rename(old: String, new: String): Boolean {
        val clean = new.trim().take(MAX_NAME)
        if (clean.isEmpty() || clean == old) return false
        val json = read()
        val order = json.optJSONArray("order") ?: return false
        if ((0 until order.length()).any { order.optString(it) == clean }) return false
        val renamed = JSONArray()
        for (i in 0 until order.length()) {
            renamed.put(if (order.optString(i) == old) clean else order.optString(i))
        }
        json.put("order", renamed)
        val members = json.optJSONObject("members") ?: JSONObject()
        members.optJSONArray(old)?.let { members.put(clean, it) }
        members.remove(old)
        json.put("members", members)
        write(json)
        return true
    }

    /** Drops the series only: its LUTs fall back to 未分组 and their files stay on disk. */
    fun delete(series: String) {
        val json = read()
        json.optJSONArray("order")?.let { order ->
            val kept = JSONArray()
            for (i in 0 until order.length()) {
                if (order.optString(i) != series) kept.put(order.optString(i))
            }
            json.put("order", kept)
        }
        val members = json.optJSONObject("members") ?: JSONObject()
        members.remove(series)
        json.put("members", members)
        write(json)
    }

    /** Moves [ids] into [series], appending in the given order and never leaving an id in two. */
    fun move(ids: Collection<String>, series: String) {
        if (ids.isEmpty()) return
        val json = read()
        val members = json.optJSONObject("members") ?: JSONObject()
        for (name in series()) {
            val list = members.optJSONArray(name) ?: continue
            val kept = JSONArray()
            for (i in 0 until list.length()) {
                val id = list.optString(i)
                if (id !in ids) kept.put(id)
            }
            members.put(name, kept)
        }
        val target = members.optJSONArray(series) ?: JSONArray()
        val present = (0 until target.length()).map(target::optString).toSet()
        for (id in ids) if (id !in present) target.put(id)
        members.put(series, target)
        json.put("members", members)
        write(json)
    }

    /** Puts [ids] back in 未分组: no series claims them, the files stay. */
    fun detach(ids: Collection<String>) {
        if (ids.isEmpty()) return
        val json = read()
        val members = json.optJSONObject("members") ?: return
        for (name in series()) {
            val list = members.optJSONArray(name) ?: continue
            val kept = JSONArray()
            for (i in 0 until list.length()) {
                val id = list.optString(i)
                if (id !in ids) kept.put(id)
            }
            members.put(name, kept)
        }
        json.put("members", members)
        write(json)
    }

    /** Order of a series; null is the 未分组 bucket. LUTs whose file vanished are skipped. */
    fun idsIn(series: String?, library: EncodedVideoLutLibrary): List<String> {
        val existing = library.entries().map { it.name }
        if (series == null) {
            val grouped = series().flatMap { members(it) }.toSet()
            return existing.filter { it !in grouped }
        }
        return members(series).filter { it in existing }
    }

    /** What 上一张 / 下一张 walks: the selected LUT's series, else everything ungrouped. */
    fun orderedIds(selection: PhotoLutSelection): List<String> {
        val series = seriesOf(selection.selected)
        return idsIn(series, selection.library).ifEmpty { idsIn(null, selection.library) }
    }

    companion object {
        private const val KEY = "series_json"
        private const val MAX_NAME = 24
        const val UNGROUPED = "未分组"
    }
}

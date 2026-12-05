package com.windrest.doubaorc

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * 本机任务记录：最近 20 条，存 SharedPreferences，不上传、不联网。
 *
 * 只有通道、没有账号和云端库，执行历史只能留在本机。记录只含指令、时间、成败和步数；
 * 截图之类的原始内容不入库，否则等于把手机内容复制到另一个地方。
 */
object TaskHistory {

    private const val KEY = "task_history"
    private const val MAX = 20

    data class Item(
        val at: Long,
        val goal: String,
        val ok: Boolean,
        val steps: Int,
        val detail: List<String> = emptyList()
    )

    fun add(ctx: Context, goal: String, ok: Boolean, steps: Int, detail: List<String> = emptyList()) {
        val goalText = goal.trim().ifEmpty { "（未命名任务）" }.take(60)
        val arr = read(ctx).put(
            JSONObject()
                .put("at", System.currentTimeMillis())
                .put("goal", goalText)
                .put("ok", ok)
                .put("steps", steps)
                .put("detail", JSONArray(detail))
        )
        val trimmed = JSONArray()
        for (i in maxOf(0, arr.length() - MAX) until arr.length()) trimmed.put(arr.get(i))
        ctx.getSharedPreferences("bridge", Context.MODE_PRIVATE).edit()
            .putString(KEY, trimmed.toString()).apply()
    }

    fun list(ctx: Context): List<Item> = buildList {
        val arr = read(ctx)
        // 倒序：最近一次排在最前
        for (i in arr.length() - 1 downTo 0) {
            val o = arr.optJSONObject(i) ?: continue
            val d = o.optJSONArray("detail")
            val detail = buildList {
                if (d != null) for (k in 0 until d.length()) add(d.optString(k))
            }
            add(Item(o.optLong("at"), o.optString("goal"), o.optBoolean("ok"), o.optInt("steps"), detail))
        }
    }

    fun clear(ctx: Context) {
        ctx.getSharedPreferences("bridge", Context.MODE_PRIVATE).edit().remove(KEY).apply()
    }

    private fun read(ctx: Context): JSONArray {
        val raw = ctx.getSharedPreferences("bridge", Context.MODE_PRIVATE).getString(KEY, null)
        return runCatching { JSONArray(raw ?: "[]") }.getOrElse { JSONArray() }
    }
}

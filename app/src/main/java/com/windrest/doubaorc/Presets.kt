package com.windrest.doubaorc

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * 场景预设：存一句给豆包看的话，不存动作序列。
 *
 * 存动作要写死坐标，换机型或换版本就失效；存句子则由豆包每次自行判断，跨机型成立。
 * 点一条只做复制，不在后台直接执行。
 */
object Presets {

    private const val KEY = "presets"
    private const val MAX = 12

    data class Item(val title: String, val prompt: String)

    /** 首次打开时的默认条目。 */
    private val SEEDS = listOf(
        Item("截图发给豆包", "截一张当前屏幕，把图发给我"),
        Item("回到桌面", "回到桌面，然后告诉我屏幕上有什么"),
        Item("调到通知栏", "拉下通知栏，把里面没读的通知读一遍"),
        Item("屏幕上有啥", "读一下当前界面，用一句话说清这是什么页面")
    )

    fun list(ctx: Context): List<Item> = buildList {
        val raw = ctx.getSharedPreferences("bridge", Context.MODE_PRIVATE).getString(KEY, null)
        if (raw == null) {
            addAll(SEEDS)
        } else {
            val arr = runCatching { JSONArray(raw) }.getOrElse { JSONArray() }
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val p = o.optString("prompt")
                if (p.isNotEmpty()) add(Item(o.optString("title", p.take(8)), p))
            }
        }
    }

    fun add(ctx: Context, prompt: String) {
        val items = list(ctx).toMutableList()
        items.add(0, Item(prompt.take(10), prompt))
        val arr = JSONArray()
        items.take(MAX).forEach {
            arr.put(JSONObject().put("title", it.title).put("prompt", it.prompt))
        }
        ctx.getSharedPreferences("bridge", Context.MODE_PRIVATE).edit()
            .putString(KEY, arr.toString()).apply()
    }

    fun remove(ctx: Context, prompt: String) {
        val items = list(ctx).filterNot { it.prompt == prompt }
        val arr = JSONArray()
        items.take(MAX).forEach {
            arr.put(JSONObject().put("title", it.title).put("prompt", it.prompt))
        }
        ctx.getSharedPreferences("bridge", Context.MODE_PRIVATE).edit()
            .putString(KEY, arr.toString()).apply()
    }
}

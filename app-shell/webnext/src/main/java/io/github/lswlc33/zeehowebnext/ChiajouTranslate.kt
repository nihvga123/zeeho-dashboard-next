package io.github.lswlc33.zeehowebnext

import android.content.Context
import org.json.JSONObject

/**
 * 甲胄官方参数语言表 translate.json 的兜底。
 *
 * 本机中文表 [ChiajouCatalog] 已经把当前控制器用到的名字都收录了；
 * 这里再带上官方全量词典，固件升级后多出来的英文名只要在词典里就能直接显示中文，
 * 不必每次重新出包。词典键是控制器上报的英文名。
 */
internal object ChiajouTranslate {
    private var map: Map<String, String>? = null

    fun ensureLoaded(context: Context) {
        if (map != null) return
        map = runCatching<Map<String, String>> {
            val text = context.assets.open("chiajou_translate.json")
                .bufferedReader(Charsets.UTF_8).use { it.readText() }
            val json = JSONObject(text)
            val out = HashMap<String, String>(json.length())
            val keys = json.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val value = json.optString(key, "")
                if (value.isNotBlank()) out[normalize(key)] = value
            }
            out
        }.getOrElse { emptyMap() }
    }

    fun of(english: String): String? = map?.get(normalize(english))

    private fun normalize(text: String): String =
        text.trim().replace(Regex("\\s+"), " ").lowercase()
}

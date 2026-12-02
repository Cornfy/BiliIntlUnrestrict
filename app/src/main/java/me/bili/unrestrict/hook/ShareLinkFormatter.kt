package me.bili.unrestrict.hook

import java.net.URI
import java.net.URLDecoder

/** Pure text policy. Unknown parameters and fragments retain their original encoding. */
internal object ShareLinkFormatter {
    private val bv = Regex("BV1[1-9A-NP-Za-km-z]{9}")
    private val av = Regex("av[1-9][0-9]*")
    private val videoPath = Regex("/video/([^/]+)/?")
    private val dynamicPath = Regex("/[1-9][0-9]*/?")
    private val opusPath = Regex("/opus/[1-9][0-9]*/?")
    private val tracking = setOf(
        "buvid", "mid", "share_source", "share_medium", "share_plat", "share_session_id",
        "share_tag", "share_times", "timestamp", "ts", "unique_k", "vd_source", "bbid",
        "spm_id_from", "from_spmid", "share_from",
    )

    data class Content(val title: String, val url: String) {
        val text: String get() = if (title.isEmpty()) url else "$title\n$url"
    }

    fun isTargetChannel(channel: String?) = channel == "COPY" || channel == "GENERIC"
    fun isBvid(value: String) = bv.matches(value)
    fun isAvid(value: String) = av.matches(value)

    fun format(title: String?, url: String?, bvidForAv: (String) -> String? = { null }): Content? {
        formatDynamic(title, url)?.let { return it }
        if (title.isNullOrBlank()) return null
        val uri = parseUrl(url) ?: return null
        if (uri.host != "www.bilibili.com") return null
        val id = videoPath.matchEntire(uri.rawPath.orEmpty())?.groupValues?.get(1) ?: return null
        val bvid = when {
            isBvid(id) -> id
            isAvid(id) -> bvidForAv(id)?.takeIf(::isBvid) ?: return null
            else -> return null
        }
        return Content(heading(title), cleanUrl(uri, "/video/$bvid"))
    }

    fun formatDynamic(title: String?, url: String?): Content? {
        val uri = parseUrl(url) ?: return null
        val path = uri.rawPath.orEmpty()
        val matches = when (uri.host) {
            "t.bilibili.com" -> dynamicPath.matches(path)
            "www.bilibili.com" -> opusPath.matches(path)
            else -> false
        }
        if (!matches) return null
        return Content(heading(title), cleanUrl(uri, path.removeSuffix("/")))
    }

    fun isCleanDynamicText(text: String): Boolean {
        val split = text.lastIndexOf('\n')
        val title = if (split >= 0) text.substring(0, split) else null
        return formatDynamic(title, text.substring(split + 1))?.text == text
    }

    private fun parseUrl(url: String?): URI? {
        if (url.isNullOrBlank()) return null
        return runCatching { URI(url) }.getOrNull()?.takeIf {
            (it.scheme == "http" || it.scheme == "https") && it.rawUserInfo == null && it.port == -1
        }
    }

    private fun cleanUrl(uri: URI, path: String): String {
        val query = uri.rawQuery?.split('&')?.filterNot { parameter ->
            val key = runCatching {
                URLDecoder.decode(parameter.substringBefore('='), "UTF-8")
            }.getOrNull()
            key in tracking
        }?.joinToString("&")?.takeIf { it.isNotEmpty() }
        return buildString {
            append("https://").append(uri.host).append(path)
            if (query != null) append('?').append(query)
            uri.rawFragment?.let { append('#').append(it) }
        }
    }

    private fun heading(title: String?): String = title.orEmpty().trim().let {
        if (it.isEmpty() || it.startsWith('【') && it.endsWith('】')) it else "【$it】"
    }
}

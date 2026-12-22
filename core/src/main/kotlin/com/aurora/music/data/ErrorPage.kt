package com.aurora.music.data

// servers, sign-in pages and proxies also report errors with status 200, and such a page must never be kept as a song
object ErrorPage {
    const val START_BYTES = 64L
    private val KINDS = listOf("html", "xml", "json")

    fun isPage(contentType: String?): Boolean {
        val subtype = contentType.orEmpty().substringBefore(';').substringAfter('/', "").trim().lowercase()
        return KINDS.any { subtype == it || subtype.endsWith("+$it") }
    }

    // with the first bytes of the answer, because some servers give their audio no type or a wrong one
    fun isPage(contentType: String?, start: ByteArray): Boolean = when {
        isPage(contentType) -> isText(start)
        contentType.isNullOrBlank() || contentType.startsWith("text/", ignoreCase = true) ->
            start.toString(Charsets.UTF_8).trimStart('\uFEFF', ' ', '\t', '\r', '\n').let { it.startsWith('<') || it.startsWith('{') }
        else -> false
    }

    // every audio format has control characters right at its start
    private fun isText(start: ByteArray) = start.none { it in 0..8 || it in 14..31 }
}

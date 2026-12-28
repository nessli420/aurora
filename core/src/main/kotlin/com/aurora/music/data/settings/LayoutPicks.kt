package com.aurora.music.data.settings

import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import com.aurora.music.data.PageLayout
import com.aurora.music.data.SettingsKeys as Keys

/** Which layout each part of the app has: one for all of them, or a pick per part. */
internal class LayoutPicks(private val p: Preferences) {
    val page = pick(Keys.UI_PAGE_LAYOUT) ?: PageLayout.CLASSIC
    // whoever mixed layouts before there was one switch for the whole app keeps the mix
    val matched = p[Keys.UI_LAYOUT_MATCH] ?: PARTS.all { before(it) == page }

    operator fun get(part: Preferences.Key<Int>): Int = when {
        matched -> page
        p[Keys.UI_LAYOUT_MATCH] == null -> before(part)
        else -> pick(part) ?: page
    }

    private fun pick(key: Preferences.Key<Int>) = p[key]?.let(::known)

    // bars and search each had a switch of their own
    private fun before(part: Preferences.Key<Int>): Int = when {
        part == Keys.UI_BAR_STYLE && p[Keys.UI_BARS_MATCH] == true -> page
        part == Keys.UI_SEARCH_STYLE && p[Keys.UI_SEARCH_OWN] != true -> page
        else -> pick(part) ?: PageLayout.CLASSIC
    }

    companion object {
        private val PARTS = listOf(Keys.UI_BAR_STYLE, Keys.UI_SEARCH_STYLE, Keys.UI_PLAYER_STYLE, Keys.UI_DETAIL_STYLE,
            Keys.UI_SONG_LIST_STYLE, Keys.UI_SETTINGS_STYLE, Keys.UI_OTHER_STYLE)

        private fun known(v: Int) = v.coerceIn(PageLayout.CLASSIC, PageLayout.COVER)

        fun setPage(p: MutablePreferences, v: Int) {
            settle(p)
            p[Keys.UI_PAGE_LAYOUT] = known(v)
        }

        // a part with a style of its own ends the matching, and the rest stays as it looked
        fun setPart(p: MutablePreferences, part: Preferences.Key<Int>, v: Int) {
            settle(p)
            val now = LayoutPicks(p)
            if (now.matched) PARTS.forEach { p[it] = now.page }
            p[Keys.UI_LAYOUT_MATCH] = false
            p[part] = known(v)
        }

        // picks made before the matching come back after it, and parts without one stay as they look
        fun setMatched(p: MutablePreferences, v: Boolean) {
            settle(p)
            val page = LayoutPicks(p).page
            if (!v) PARTS.forEach { if (p[it] == null) p[it] = page }
            p[Keys.UI_LAYOUT_MATCH] = v
        }

        /** Settings from an older version, merged over newer ones, count as picked back then. */
        fun imported(p: MutablePreferences, names: Set<String>) {
            if (Keys.UI_LAYOUT_MATCH.name !in names && (PARTS + Keys.UI_PAGE_LAYOUT).any { it.name in names }) p.remove(Keys.UI_LAYOUT_MATCH)
        }

        // writes down what the old switches meant, so a later change can't alter it
        private fun settle(p: MutablePreferences) {
            if (p[Keys.UI_LAYOUT_MATCH] != null) return
            val now = LayoutPicks(p.toPreferences())
            if (!now.matched) PARTS.forEach { p[it] = now[it] }
            else {
                if (p[Keys.UI_BARS_MATCH] == true) p.remove(Keys.UI_BAR_STYLE)
                if (p[Keys.UI_SEARCH_OWN] != true) p.remove(Keys.UI_SEARCH_STYLE)
            }
            p[Keys.UI_LAYOUT_MATCH] = now.matched
            p.remove(Keys.UI_BARS_MATCH)
            p.remove(Keys.UI_SEARCH_OWN)
        }
    }
}

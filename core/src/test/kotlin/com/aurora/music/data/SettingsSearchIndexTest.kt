package com.aurora.music.data

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

// keeps the settings search index in step with the settings screens on both platforms
class SettingsSearchIndexTest {
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").exists() }
    private val english: Map<String, String> = File(root, "app/src/main/res/values").listFiles { f -> f.extension == "xml" }.orEmpty()
        .flatMap { STRING.findAll(it.readText()).map { m -> m.groupValues[1] to m.groupValues[2] }.toList() }.toMap()

    @Test fun androidIndexCoversEverySettingsRow() = check(ANDROID)

    @Test fun desktopIndexCoversEverySettingsRow() = check(DESKTOP)

    @Test fun everyEntryStillHasItsRow() = listOf(ANDROID, DESKTOP).forEach { path ->
        val pages = pages(path).joinToString("\n") { it.readText() }
        val gone = ENTRY.findAll(File(root, "$path/SettingsSearchIndex.kt").readText()).map { it.groupValues[1] }.filter { !Regex("""R\.string\.$it\b""").containsMatchIn(pages) }.toList()
        assertTrue("the search leads to rows that are gone in $path: $gone", gone.isEmpty())
    }

    // a switch that only sets a variable of its own page has to be read somewhere else on that page
    @Test fun everySwitchChangesSomething() {
        val idle = listOf(ANDROID, DESKTOP).flatMap(::pages).flatMap { file ->
            val source = file.readText()
            PAGE_SWITCH.findAll(source).map { it.groupValues[1] }.filter { Regex("""\b$it\b""").findAll(source).count() <= 3 }.map { "${file.name}: $it" }
        }
        assertTrue("these switches do nothing: $idle", idle.isEmpty())
    }

    // the pages of one app, with those both apps share
    private fun pages(path: String) = (SHARED + path).flatMap { File(root, it).listFiles { f -> f.extension == "kt" && f.name != "SettingsSearchIndex.kt" }.orEmpty().toList() }

    private fun check(path: String) {
        val dir = File(root, path)
        val index = File(dir, "SettingsSearchIndex.kt").readText()
        val missing = pages(path).filter { it.name !in SKIPPED }.flatMap { file ->
            rowTitles(file.readText()).filter { "R.string.$it," !in index }.map { "${file.name}: $it" }
        }
        assertTrue("add these settings rows to $path/SettingsSearchIndex.kt:\n" + missing.joinToString("\n"), missing.isEmpty())
    }

    // the string resource each settings row is titled with, as the screens write it
    private fun rowTitles(source: String): List<String> = ROW.findAll(source).mapNotNull { m ->
        var i = m.range.last + 1
        var depth = 1
        val start = i
        while (i < source.length && depth > 0) {
            when (source[i]) { '(' -> depth++; ')' -> depth-- }
            i++
        }
        val args = source.substring(start, (i - 1).coerceAtLeast(start))
        val title = TITLE.find(args) ?: return@mapNotNull null
        if ('{' in args.substring(0, title.range.first)) return@mapNotNull null
        title.groupValues[1].takeUnless { english[it].orEmpty().contains('%') }
    }.toList()

    private companion object {
        const val ANDROID = "app/src/main/java/com/aurora/music/ui/screens/settings"
        const val DESKTOP = "desktop/src/main/kotlin/com/aurora/music/ui/screens/settings"
        val SHARED = listOf("app/src/main/java/com/aurora/music/ui/diagnostics", "app/src/main/java/com/aurora/music/ui/rating", "app/src/main/java/com/aurora/music/ui/correction")
        val ENTRY = Regex("""\be\(R\.string\.(\w+),""")
        val PAGE_SWITCH = Regex("""SettingsSwitchRow\(.*, (\w+)\) \{ \1 = it \}""")
        val SKIPPED = setOf("SettingsComponents.kt", "SettingsDestinations.kt", "SettingsSearchIndex.kt")
        val ROW = Regex("""Settings(Switch|Nav|Slider)Row\(""")
        val TITLE = Regex("""(?:appString|stringResource)\(\s*(?:com\.aurora\.music\.)?R\.string\.(\w+)""")
        val STRING = Regex("""<string name="(\w+)"[^>]*>(.*?)</string>""", RegexOption.DOT_MATCHES_ALL)
    }
}

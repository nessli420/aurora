package com.aurora.music.explore

import com.aurora.music.data.EverySource
import com.aurora.music.data.artistsMatch
import com.aurora.music.data.plainTitle
import com.aurora.music.data.recordingKey
import com.aurora.music.data.recordingVariants
import com.aurora.music.foryou.creditNames
import com.aurora.music.model.Song
import java.text.Normalizer
import kotlin.math.abs

// the song as this source has it, if it surely is that song
internal suspend fun EverySource.Source.copyOf(song: Song): Song? = twin(song)?.takeIf { Versions.isTwin(song, it) }

// tells a song from a version of it: a live take, a cover, a remix, or a copy that a listener uploaded
internal object Versions {
    // these are the same recording under a longer name
    private const val PLAIN = "(?<!album )(?<!single )(?<!original )(?<!studio )(?<!full )(?<!stereo )(?<!mono )(?<!explicit )(?<!clean )(?<!deluxe )(?<!lp )(?<!long )(?<!short )(?<!master )(?<!remastered )(?<!radio )(?<!video )(?<!ep )(?<!main )(?<!\\d\" )(?<!\\d )"
    private const val TAKES = "live|unplugged|acoustic|cover(?:ed|s)?|tribute|instrumental|demo|reworked|rework|reimagined|bootleg|flip|sessions?|tik ?tok|tutorial|" +
        "loop(?:ed)?|1 hour|reverb|8d|in the style of|made famous|originally performed|en vivo|ao vivo|en directo|dal vivo|ac[uú]stic[oa]|akustik|${PLAIN}version|(?<!radio )(?<!single )edit"
    private val MARK = Regex("(?:[(\\[|]|\\s[-–—~]+\\s)[^()\\[\\]]*\\b(?:$TAKES)\\b", RegexOption.IGNORE_CASE)
    // said without brackets just as often
    private val ANYWHERE = Regex("\\b(?:slowed|sped[ -]?up|speed up|nightcore|karaoke|bass boosted|\\d{3} ?hz|8d audio|remix(?:ed)?|mashup|re-?upload(?:ed)?|cover(?:ed)? (?:by|of|version))\\b|\\scover$|" +
        "歌ってみた|弾き語り|カバー|ライブ|커버|라이브|翻唱|现场|現場", RegexOption.IGNORE_CASE)
    private val ALBUM = Regex("\\blive (?:at|from|in|on|@)\\b|[(\\[]live\\b|\\blive!?$|\\bunplugged\\b|\\bkaraoke\\b|\\btribute\\b|\\bcovers\\b|\\blullaby (?:versions|renditions)|in the style of|made famous", RegexOption.IGNORE_CASE)
    private val ARTIST = Regex("\\b(?:karaoke|tribute|covers?|nightcore|instrumentals?|rockabye baby|twinkle twinkle|vitamin string quartet)\\b", RegexOption.IGNORE_CASE)
    private val BRACKETS = Regex("[(\\[][^()\\[\\]]*[)\\]]")
    private val PARTS = Regex("\\s+[-–—|~]+\\s+|\\s*(?:\\|\\||//)\\s*")
    private val APOSTROPHES = Regex("['’‘`´]")
    private val CHANNEL = Regex("official|music|band|vevo|topic")
    // youtube's own name for a channel, and fans who keep somebody else's songs
    private val REPOST = Regex("\\s[-–—]\\s*topic$|\\w[ _](?:archives?|offline|online|unreleased|leaks|re-?uploads?)\\b", RegexOption.IGNORE_CASE)
    private val SEASONAL = Regex("\\b(?:christmas|x-?mas|santa claus|jingle bells?|navidad|weihnacht\\w*|kerst(?:mis)?)\\b", RegexOption.IGNORE_CASE)
    private const val SAME_LENGTH = 1
    private const val TELLING = 12

    // fancy letters and hard spaces become plain ones
    private fun plain(text: String) = Normalizer.normalize(text.take(500), Normalizer.Form.NFKC)
    private fun key(text: String) = recordingKey(APOSTROPHES.replace(plain(text), ""))

    // the title without what brackets and version marks add to it
    fun tune(title: String): String = plain(title).let { said -> key(plainTitle(BRACKETS.replace(said, " ").ifBlank { said })) }

    // its own title, album or artist says it is another take on a song
    fun isMarked(song: Song): Boolean = plain(song.title).let { MARK.containsMatchIn(it) || ANYWHERE.containsMatchIn(it) } ||
        ALBUM.containsMatchIn(plain(song.album)) || ARTIST.containsMatchIn(plain(song.artist))

    // "Somebody - Song" from someone who is neither: a listener's upload, which has no album
    fun isCopy(song: Song): Boolean {
        if (REPOST.containsMatchIn(song.artist)) return true
        if (song.album.isNotBlank()) return false
        val parts = PARTS.split(plain(song.title)).filter { it.isNotBlank() }
        return parts.size > 1 && parts.none { isBy(song.artist, it) }
    }

    private fun isBy(credit: String, name: String): Boolean {
        fun squeezed(text: String) = key(text).replace(" ", "")
        return creditNames(plain(credit), ExploreEngine.artistKey(name)) || squeezed(credit).replace(CHANNEL, "").let { it.isNotEmpty() && it == squeezed(name).replace(CHANNEL, "") }
    }

    // [other] is a version of the same song, going by the names
    fun isSame(song: Song, other: Song): Boolean {
        val tune = tune(song.title).ifEmpty { return false }
        return tune == tune(other.title) || PARTS.split(plain(other.title)).any { tune(it) == tune } || names(song, other)
    }

    // the title of [song] names the artist of [other] too, as in "Song (Somebody)"
    fun names(song: Song, other: Song): Boolean {
        val said = key(song.title.replace(Regex("[()\\[\\]]"), " "))
        val tune = tune(other.title)
        val artist = key(ExploreEngine.leadOf(other.artist))
        return tune.isNotEmpty() && artist.isNotEmpty() && !artistsMatch(song.artist, other.artist) && (said == "$tune $artist" || said == "$artist $tune")
    }

    // a copy found by its name and length alone is often another song with a common name
    fun isTwin(song: Song, copy: Song): Boolean = recordingVariants(copy).any { artistsMatch(song.artist, it.artist) } || isTelling(tune(song.title))

    // radios bring these up in december, whatever they start from
    fun isSeasonal(song: Song): Boolean = SEASONAL.containsMatchIn(song.title) || SEASONAL.containsMatchIn(song.album)

    // three words, or two long ones, are seldom thought of twice
    private fun isTelling(tune: String) = tune.split(' ').size.let { it >= 3 || it == 2 && tune.length > TELLING }

    // many songs share a short title, so where only the names speak for [other] something else has to agree
    fun isSure(song: Song, other: Song, byTitle: Boolean): Boolean = artistsMatch(song.artist, other.artist) || names(song, other) || byTitle && isTelling(tune(song.title)) ||
        song.durationSec > 0 && other.durationSec > 0 && abs(song.durationSec - other.durationSec) <= SAME_LENGTH
}

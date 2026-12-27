package com.aurora.music.data.remote

import com.aurora.music.data.SearchResults
import com.aurora.music.data.HomeData
import com.aurora.music.data.HomeFeedItem
import com.aurora.music.data.HomeFeedSection
import com.aurora.music.model.Album
import com.aurora.music.model.Artist
import com.aurora.music.model.Playlist
import com.aurora.music.model.Song
import com.aurora.music.util.accentArgbFor
import com.google.gson.JsonElement
import com.google.gson.JsonObject

/** Only content renderers become items; menu endpoints are never interpreted as tracks. */
object YouTubeMusicParser {
    fun home(root: JsonObject): HomeData {
        val sections = mutableListOf<HomeFeedSection>()
        fun visit(node: JsonElement) {
            if (node.isJsonArray) { node.asJsonArray.forEach(::visit); return }
            if (!node.isJsonObject) return
            node.asJsonObject.entrySet().forEach { (key, value) ->
                if (key in setOf("musicCarouselShelfRenderer", "musicImmersiveCarouselShelfRenderer", "musicShelfRenderer", "musicGridRenderer") && value.isJsonObject) {
                    val shelf = value.asJsonObject
                    val header = shelf.obj("header").entrySet().firstOrNull { it.value.isJsonObject }?.value?.asJsonObject ?: JsonObject()
                    val title = header.obj("title").label().ifBlank { shelf.obj("title").label() }
                    val contents = shelf.array("contents").takeIf { it.size() > 0 } ?: shelf.array("items")
                    val items = contents.flatMap { child ->
                        val parsed = results(child)
                        parsed.songs.map { HomeFeedItem.Track(it) } + parsed.albums.map { HomeFeedItem.Record(it) } +
                            parsed.playlists.map { HomeFeedItem.Collection(it) } + parsed.artists.map { HomeFeedItem.Performer(it) }
                    }.distinctBy { it.key }
                    if (title.isNotBlank() && items.isNotEmpty()) sections += HomeFeedSection(
                        "${shelf.string("shelfId")}:$title", title, header.obj("strapline").label(), items)
                } else if (key !in setOf("menu", "header", "overlay", "buttons", "trackingParams")) visit(value)
            }
        }
        visit(root)
        // A carousel can have its own continuation; only follow the page's section list.
        val list = root.objects("sectionListRenderer").firstOrNull()
            ?: root.obj("continuationContents").obj("sectionListContinuation")
        val token = list.array("continuations").firstOrNull()?.let { continuation(it) }
            ?: list.array("contents").lastOrNull()?.takeIf { it.isJsonObject && it.asJsonObject.has("continuationItemRenderer") }?.let { continuation(it) }
        return HomeData(sections = sections.distinctBy { it.id }, continuation = token)
    }

    // the mood and genre buttons on the explore pages, grouped under their shelf titles
    fun categories(root: JsonElement): List<com.aurora.music.data.ExploreGroup> {
        val groups = mutableListOf<com.aurora.music.data.ExploreGroup>()
        fun visit(node: JsonElement) {
            if (node.isJsonArray) { node.asJsonArray.forEach(::visit); return }
            if (!node.isJsonObject) return
            node.asJsonObject.entrySet().forEach { (key, value) ->
                if (key in setOf("gridRenderer", "musicCarouselShelfRenderer") && value.isJsonObject) {
                    val shelf = value.asJsonObject
                    val header = shelf.obj("header").entrySet().firstOrNull { it.value.isJsonObject }?.value?.asJsonObject ?: JsonObject()
                    val title = header.obj("title").label()
                    val buttons = shelf.objects("musicNavigationButtonRenderer").mapNotNull { button ->
                        val browse = button.obj("clickCommand").obj("browseEndpoint")
                        val params = browse.string("params")
                        if (browse.string("browseId") != "FEmusic_moods_and_genres_category" || params.isBlank()) return@mapNotNull null
                        val color = button.obj("solid").get("leftStripeColor")?.takeIf { it.isJsonPrimitive }?.asLong ?: 0L
                        com.aurora.music.data.ExploreCategory(button.obj("buttonText").label(), params, color)
                    }.filter { it.title.isNotBlank() }.distinctBy { it.params }
                    if (buttons.isNotEmpty()) groups += com.aurora.music.data.ExploreGroup(title, buttons) else visit(value)
                } else if (key !in setOf("menu", "overlay", "trackingParams")) visit(value)
            }
        }
        visit(root)
        return groups
    }

    // the watch page links a track to its related page through one of its tabs
    fun relatedBrowseId(root: JsonElement): String? = root.objects("browseEndpoint")
        .map { it.string("browseId") }.firstOrNull { it.startsWith("MPTRt_") }

    // [played] hears how often everyone played a song, where the list says so
    fun results(root: JsonElement, played: (String, Long) -> Unit = { _, _ -> }): SearchResults {
        val songs = mutableListOf<Song>()
        val albums = mutableListOf<Album>()
        val artists = mutableListOf<Artist>()
        val playlists = mutableListOf<Playlist>()
        fun visit(node: JsonElement) {
            if (node.isJsonArray) { node.asJsonArray.forEach(::visit); return }
            if (!node.isJsonObject) return
            node.asJsonObject.entrySet().forEach { (key, value) ->
                if (key in ITEM_RENDERERS && value.isJsonObject) {
                    val item = value.asJsonObject
                    val title = item.obj("title").label().ifBlank { item.obj("headline").label() }
                        .ifBlank { columns(item).firstOrNull()?.label().orEmpty() }
                    val endpoint = item.obj("navigationEndpoint").takeIf { it.size() > 0 }
                        ?: item.obj("onTap").takeIf { it.size() > 0 }
                        ?: item.obj("title").objects("navigationEndpoint").firstOrNull() ?: JsonObject()
                    val videoId = item.string("videoId").ifBlank { item.obj("playlistItemData").string("videoId") }
                        .ifBlank { endpoint.obj("watchEndpoint").string("videoId") }
                        .ifBlank { item.obj("onTap").obj("watchEndpoint").string("videoId") }
                        .ifBlank { columns(item).firstOrNull()?.array("runs")?.firstOrNull()?.let {
                            it.asJsonObject.obj("navigationEndpoint").obj("watchEndpoint").string("videoId")
                        }.orEmpty() }
                        .ifBlank { item.objects("musicPlayButtonRenderer").firstOrNull()
                            ?.obj("playNavigationEndpoint")?.obj("watchEndpoint")?.string("videoId").orEmpty() }
                    val browse = endpoint.obj("browseEndpoint")
                    val browseId = browse.string("browseId").ifBlank {
                        columns(item).firstOrNull()?.objects("browseEndpoint")?.firstOrNull()?.string("browseId").orEmpty()
                    }.ifBlank { endpoint.obj("watchPlaylistEndpoint").string("playlistId").let { if (it.isBlank()) "" else "VL$it" } }
                    val art = artwork(item)
                    val metadata = columns(item).drop(1) + listOf(item.obj("subtitle"), item.obj("longBylineText"))
                    val runs = metadata.flatMap { it.array("runs").toList() }.filter { it.isJsonObject }.map { it.asJsonObject }
                    val artistRuns = runs.filter { it.obj("navigationEndpoint").obj("browseEndpoint").string("browseId").startsWith("UC") }
                    val albumRun = runs.firstOrNull { it.obj("navigationEndpoint").obj("browseEndpoint").string("browseId").startsWith("MPRE") }
                    val subtitle = metadata.map { it.label() }.filter { it.isNotBlank() }.joinToString(" · ")
                    val artist = artistRuns.joinToString(", ") { it.string("text") }.ifBlank {
                        // one without a page of their own stands before the album and the year
                        item.obj("longBylineText").label().substringBefore(" • ").ifBlank {
                            val labels = metadata.firstOrNull()?.label().orEmpty().split(" • ")
                            // "Song • 3:08" has no artist in it
                            if (labels.size <= 2 && duration(labels.last()) != null) "" else labels.dropWhile { it in setOf("Song", "Video", "Album", "Single", "EP") }.firstOrNull().orEmpty()
                        }
                    }
                    if (title.isBlank()) return@forEach
                    when {
                        !browseId.startsWith("MPRE") && !browseId.startsWith("UC") && !browseId.startsWith("VL") && videoId.matches(VIDEO_ID) -> {
                            if (item.string("musicItemRendererDisplayPolicy") == "MUSIC_ITEM_RENDERER_DISPLAY_POLICY_GREY_OUT" ||
                                item.get("isPlayable")?.takeIf { it.isJsonPrimitive }?.asBoolean == false) return@forEach
                            runs.firstNotNullOfOrNull { plays(it.string("text")) }?.let { played(videoId, it) }
                            val durations = item.objects("musicResponsiveListItemFixedColumnRenderer").map { it.obj("text").label() } +
                                listOf(item.obj("lengthText").label()) + runs.map { it.string("text") }
                            songs += Song(videoId, title, artist, albumRun?.string("text").orEmpty(), art,
                                durations.firstNotNullOfOrNull { duration(it) } ?: 0,
                                liked = item.objects("likeButtonRenderer").any { it.string("likeStatus") == "LIKE" },
                                explicit = item.objects("icon").any { it.string("iconType") == "MUSIC_EXPLICIT_BADGE" },
                                accentArgb = accentArgbFor(videoId), streamUrl = sentinel(videoId),
                                albumId = albumRun?.obj("navigationEndpoint")?.obj("browseEndpoint")?.string("browseId").orEmpty(),
                                artistId = artistRuns.firstOrNull()?.obj("navigationEndpoint")?.obj("browseEndpoint")?.string("browseId").orEmpty())
                        }
                        browseId.startsWith("MPRE") -> albums += Album(browseId, title, artist, art,
                            runs.mapNotNull { it.string("text").toIntOrNull()?.takeIf { y -> y in 1900..2200 } }.firstOrNull() ?: 0, 0)
                        browseId.startsWith("UC") -> artists += Artist(browseId, title, art, 0)
                        browseId.startsWith("VL") -> playlists += Playlist(browseId.removePrefix("VL"), title, subtitle, art, 0, accentArgbFor(browseId))
                    }
                    if (key == "musicCardShelfRenderer") {
                        val before = songs.size
                        visit(item.array("contents"))
                        // songs under an artist's card are theirs without saying so
                        if (browseId.startsWith("UC")) for (i in before until songs.size) if (songs[i].artist.isBlank()) songs[i] = songs[i].copy(artist = title, artistId = browseId)
                    }
                } else if (key !in setOf("menu", "overlay", "buttons", "trackingParams")) visit(value)
            }
        }
        visit(root)
        return SearchResults(songs, albums.distinctBy { it.id }, artists.distinctBy { it.id }, playlists.distinctBy { it.id })
    }

    // the songs of an album or a shelf with how often each was played, 0 for not said
    fun counted(root: JsonElement): List<Pair<Song, Long>> {
        val plays = HashMap<String, Long>()
        return results(root) { id, count -> plays[id] = count }.songs.map { it to (plays[it.id] ?: 0) }
    }

    // the best known songs of an artist, and who their listeners play as well
    fun artistPage(root: JsonElement): MusicIndex.Page = MusicIndex.Page(root.objects("musicShelfRenderer").firstOrNull()?.let(::counted).orEmpty(),
        root.objects("musicTwoRowItemRenderer").mapNotNull { item ->
            val id = item.obj("navigationEndpoint").obj("browseEndpoint").string("browseId").takeIf { it.startsWith("UC") } ?: return@mapNotNull null
            MusicIndex.Related(id, item.obj("title").label(), plays(item.obj("subtitle").label()) ?: return@mapNotNull null)
        }.distinctBy { it.id })

    // the shelf of a related page with the covers and other takes of its song
    fun versions(root: JsonElement): List<Pair<Song, Long>> = root.objects("musicCarouselShelfRenderer")
        .firstOrNull { it.obj("header").objects("title").firstOrNull()?.label() == "Other performances" }?.let(::counted).orEmpty()

    // "469M plays", "2.02K subscribers"
    fun plays(label: String): Long? = PLAYS.matchEntire(label)?.let { found ->
        val (number, unit) = found.destructured
        val times = when (unit) { "K" -> 1e3; "M" -> 1e6; "B" -> 1e9; else -> 1.0 }
        (number.replace(",", "").toDoubleOrNull() ?: return null).times(times).toLong()
    }

    private fun columns(item: JsonObject): List<JsonObject> = item.array("flexColumns").mapNotNull {
        it.takeIf { v -> v.isJsonObject }?.asJsonObject?.obj("musicResponsiveListItemFlexColumnRenderer")?.obj("text")
    }

    fun artwork(root: JsonElement): String = root.objects("musicThumbnailRenderer").firstOrNull()?.let { thumbnail(it.obj("thumbnail")) }
        ?.takeIf { it.isNotBlank() } ?: root.takeIf { it.isJsonObject }?.asJsonObject?.let {
            thumbnail(it.obj("thumbnail")).ifBlank { thumbnail(it.obj("foregroundThumbnail")) }
        }.orEmpty()

    fun thumbnail(root: JsonObject): String = root.array("thumbnails").lastOrNull()?.takeIf { it.isJsonObject }
        ?.asJsonObject?.string("url").orEmpty().let(::fullSize)

    // list rows only list 60-120px art, but google's image urls serve any size the url asks for
    fun fullSize(url: String): String = resized(url, "maxresdefault.jpg", 1200)

    // for a view of known size; a dimension of 0 means unknown and keeps full size
    fun sized(url: String, width: Int, height: Int): String {
        val side = maxOf(width, height)
        return when {
            width <= 0 || height <= 0 || side > 544 -> fullSize(url)
            // mqdefault is 180px tall so it blurs in anything bigger, and hqdefault has black bars in a square crop
            side <= 240 -> resized(url, "mqdefault.jpg", 240)
            else -> resized(url, "maxresdefault.jpg", 544)
        }
    }

    private fun resized(url: String, videoFile: String, side: Int): String {
        val host = runCatching { java.net.URI(url).host }.getOrNull().orEmpty()
        if (host == "i.ytimg.com") return VIDEO_THUMBNAIL.find(url)
            ?.let { "https://i.ytimg.com/vi/${it.groupValues[1]}/$videoFile" } ?: url
        if (!host.endsWith("googleusercontent.com") && !host.endsWith("ggpht.com")) return url
        return url.replace(WIDTH_HEIGHT, "=w$side-h$side").replace(SQUARE, "=s$side")
    }

    fun duration(value: String): Int? {
        if (!value.matches(DURATION)) return null
        return value.split(':').fold(0) { total, part -> total * 60 + part.toInt() }
    }

    fun sentinel(videoId: String): String {
        require(videoId.matches(VIDEO_ID))
        return "aurora-yt://video/$videoId"
    }

    fun continuation(root: JsonElement): String? = root.objects("nextContinuationData").firstOrNull()?.string("continuation")
        ?.takeIf { it.isNotBlank() } ?: root.objects("continuationItemRenderer").firstOrNull()
        ?.obj("continuationEndpoint")?.obj("continuationCommand")?.string("token")?.takeIf { it.isNotBlank() }

    fun trackShelf(root: JsonElement): JsonElement = listOf("musicPlaylistShelfRenderer", "musicPlaylistShelfContinuation", "musicShelfContinuation", "musicShelfRenderer")
        .firstNotNullOfOrNull { root.objects(it).firstOrNull() } ?: root

    fun albumPlaylistId(root: JsonObject): String? {
        val canonical = root.obj("microformat").obj("microformatDataRenderer").string("urlCanonical")
        val fromUrl = runCatching { java.net.URI(canonical).rawQuery.orEmpty().split('&')
            .firstOrNull { it.startsWith("list=") }?.substringAfter('=') }.getOrNull()
        if (fromUrl?.startsWith("OLAK5uy_") == true) return fromUrl
        val buttons = root.objects("musicPlayButtonRenderer").map {
            it.obj("playNavigationEndpoint").obj("watchPlaylistEndpoint").string("playlistId")
        }
        val rows = trackShelf(root).objects("musicResponsiveListItemRenderer").map {
            it.obj("navigationEndpoint").obj("watchEndpoint").string("playlistId")
        }
        return (buttons + rows).firstOrNull { it.startsWith("OLAK5uy_") }
    }

    private val ITEM_RENDERERS = setOf("musicResponsiveListItemRenderer", "musicTwoRowItemRenderer", "playlistPanelVideoRenderer", "musicCardShelfRenderer")
    private val VIDEO_THUMBNAIL = Regex("""^https://i\.ytimg\.com/vi(?:_webp)?/([A-Za-z0-9_-]{11})/""")
    private val PLAYS = Regex("""([\d.,]+)([KMB]?) (?:plays?|views?|monthly audience|subscribers?)""")
    private val VIDEO_ID = Regex("[A-Za-z0-9_-]{11}")
    private val DURATION = Regex("\\d{1,3}:[0-5]\\d(?::[0-5]\\d)?")
    private val WIDTH_HEIGHT = Regex("""=w\d+-h\d+""")
    private val SQUARE = Regex("""=s\d+(?=-|$)""")
}

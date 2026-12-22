package com.aurora.music.data.remote

import com.aurora.music.data.artistKey
import com.aurora.music.data.artwork.CoverSearchRateLimit
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.annotations.SerializedName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

data class ArtistInfo(
    val name: String = "",
    val bio: String = "",
    val imageUrl: String = "",
    val tags: List<String> = emptyList(),
    val country: String = "",
    val yearsActive: String = "",
    val wikipediaUrl: String = "",
    val mbid: String = "",
    val found: Boolean = false,
    // false when wikipedia could not be asked, so it is worth another try soon
    val complete: Boolean = true,
)

// nullable per gson rule
private data class MbArtistSearch(val artists: List<MbArtistFull>? = emptyList())
private data class MbArtistFull(
    val id: String? = "",
    val name: String? = "",
    @SerializedName("sort-name") val sortName: String? = "",
    val aliases: List<MbAlias>? = emptyList(),
    val country: String? = "",
    val disambiguation: String? = "",
    val type: String? = "",
    @SerializedName("life-span") val lifeSpan: MbLifeSpan? = null,
    val tags: List<MbTag>? = emptyList(),
    val relations: List<MbRelation>? = emptyList(),
)
private data class MbAlias(val name: String? = "")
private data class MbLifeSpan(val begin: String? = "", val end: String? = "", val ended: Boolean? = false)
private data class MbTag(val name: String? = "", val count: Int? = 0)
private data class MbRelation(val type: String? = "", val url: MbUrl? = null)
private data class MbUrl(val resource: String? = "")

private data class WikiSummary(
    val extract: String? = "",
    val thumbnail: WikiImage? = null,
    val originalimage: WikiImage? = null,
    @SerializedName("content_urls") val contentUrls: WikiContentUrls? = null,
)
private data class WikiImage(val source: String? = "")
private data class WikiContentUrls(val desktop: WikiPage? = null)
private data class WikiPage(val page: String? = "")

class ArtistInfoClient(base: OkHttpClient = OkHttpClient(), private val beforeSearch: suspend () -> Unit = { CoverSearchRateLimit.awaitTurn() }) {
    private val http = base.newBuilder()
        .addInterceptor { chain ->
            chain.proceed(chain.request().newBuilder().header("User-Agent", USER_AGENT).build())
        }
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .build()
    private val gson = Gson()

    // throws when musicbrainz can't be asked, which says nothing about the artist
    suspend fun lookup(artistName: String): ArtistInfo = withContext(Dispatchers.IO) {
        val name = artistName.trim()
        if (name.isBlank()) return@withContext ArtistInfo(name = artistName, found = false)

        val quoted = name.replace("\\", "\\\\").replace("\"", "\\\"")
        beforeSearch()
        val search = getJson("https://musicbrainz.org/ws/2/artist?query=artist:%22${enc(quoted)}%22&fmt=json&limit=5", MbArtistSearch::class.java)
        // the search always offers somebody, so only an artist who goes by this name counts
        val artist = search?.artists.orEmpty().firstOrNull { it.goesBy(name) }
            ?: return@withContext ArtistInfo(name = name, found = false)
        val mbid = artist.id?.takeIf { it.isNotBlank() }
            ?: return@withContext ArtistInfo(name = name, found = false)

        val tags = artist.tags.orEmpty()
            .filter { (it.count ?: 0) > 0 && !it.name.isNullOrBlank() }
            .sortedByDescending { it.count ?: 0 }
            .mapNotNull { it.name }
            .map { it.replaceFirstChar { c -> c.uppercase() } }
            .distinct()
            .take(6)
        val years = formatYears(artist.lifeSpan)

        beforeSearch()
        val full = getJson("https://musicbrainz.org/ws/2/artist/$mbid?inc=url-rels&fmt=json", MbArtistFull::class.java)
        val rels = full?.relations.orEmpty()
        val wikipediaUrl = rels.firstOrNull { it.type.equals("wikipedia", true) }?.url?.resource?.takeIf { it.isNotBlank() }
        val wikidataUrl = rels.firstOrNull { it.type.equals("wikidata", true) }?.url?.resource?.takeIf { it.isNotBlank() }

        var bio = ""
        var image = ""
        var pageUrl = ""
        var failed = false
        // where wikipedia is blocked the tags and years are still worth showing
        fun <T> optional(ask: () -> T?): T? = try { ask() } catch (_: IOException) { failed = true; null }

        wikipediaUrl?.let { url -> optional { pageFromWikipediaUrl(url) } }?.let { page ->
            bio = page.bio
            image = page.image
            pageUrl = page.url ?: wikipediaUrl.orEmpty()
        }
        if (bio.isBlank() && wikidataUrl != null) {
            val (wTitle, p18) = optional { resolveWikidata(wikidataUrl) } ?: (null to null)
            if (!wTitle.isNullOrBlank()) {
                optional { pageFromWikipediaTitle("en", wTitle) }?.let { page ->
                    bio = page.bio
                    if (image.isBlank()) image = page.image
                    pageUrl = page.url ?: pageUrl
                }
            }
            if (image.isBlank() && !p18.isNullOrBlank()) image = commonsImageUrl(p18)
        }

        val found = bio.isNotBlank() || image.isNotBlank() || tags.isNotEmpty()
        ArtistInfo(
            name = artist.name?.takeIf { it.isNotBlank() } ?: name,
            bio = bio.trim(),
            imageUrl = image,
            tags = tags,
            country = artist.country.orEmpty(),
            yearsActive = years,
            wikipediaUrl = pageUrl,
            mbid = mbid,
            found = found,
            complete = !failed || bio.isNotBlank(),
        )
    }

    // artists are also filed under translated names and as "last, first"
    private fun MbArtistFull.goesBy(wanted: String): Boolean {
        fun key(value: String) = artistKey(value).replace(" and ", " ").ifEmpty { value.trim().lowercase() }
        val names = listOf(name, sortName, sortName?.split(", ")?.reversed()?.joinToString(" ")) + aliases.orEmpty().map { it.name }
        return names.any { !it.isNullOrBlank() && key(it) == key(wanted) }
    }

    // null when there is no such page
    private fun <T> getJson(url: String, type: Class<T>): T? =
        http.newCall(Request.Builder().url(url).build()).execute().use { resp ->
            if (resp.code == 404) return null
            if (!resp.isSuccessful) throw IOException("Artist info HTTP ${resp.code}")
            try { gson.fromJson(resp.body?.string(), type) } catch (e: JsonParseException) { throw IOException(e) }
        }

    private class Page(val bio: String, val image: String, val url: String?)

    private fun pageFromWikipediaUrl(url: String): Page? {
        val host = url.toHttpUrlOrNull()?.host ?: return null
        val lang = host.substringBefore(".wikipedia.org").ifBlank { "en" }
        // raw path not lastPathSegment so slash titles like AC/DC survive
        val rawPath = url.substringAfter("/wiki/", "").substringBefore("?").substringBefore("#")
        if (rawPath.isBlank()) return null
        val title = runCatching { URLDecoder.decode(rawPath.replace("+", "%2B"), "UTF-8") }.getOrNull() ?: return null
        return pageFromWikipediaTitle(lang, title)
    }

    // title must be plain decoded this percent-encodes it
    private fun pageFromWikipediaTitle(lang: String, title: String): Page? {
        if (title.isBlank()) return null
        val seg = encodeSegment(title.replace(" ", "_"))
        val summary = getJson("https://$lang.wikipedia.org/api/rest_v1/page/summary/$seg", WikiSummary::class.java) ?: return null
        // the original is the whole upload, often many megabytes, so the wiki is asked for a smaller one
        val original = summary.originalimage?.source?.takeIf { it.isNotBlank() }
        val path = original?.toHttpUrlOrNull()?.encodedPathSegments.orEmpty()
        // of a drawing it is a finished picture, thumb/../Logo.svg/1200px-Logo.svg.png, so the name comes one part earlier
        val file = path.getOrNull(path.size - if ("thumb" in path) 2 else 1)?.takeIf { it.isNotEmpty() }
        val image = if (file != null) "https://$lang.wikipedia.org/wiki/Special:FilePath/$file?width=960" else original ?: summary.thumbnail?.source.orEmpty()
        return Page(summary.extract.orEmpty(), image, summary.contentUrls?.desktop?.page)
    }

    private fun resolveWikidata(wikidataUrl: String): Pair<String?, String?> {
        val qid = wikidataUrl.toHttpUrlOrNull()?.pathSegments?.lastOrNull { it.isNotEmpty() } ?: return null to null
        val json = getJson("https://www.wikidata.org/wiki/Special:EntityData/$qid.json", JsonObject::class.java)
            ?: return null to null
        return runCatching {
            val entity = json.getAsJsonObject("entities").getAsJsonObject(qid)
            val title = entity.getAsJsonObject("sitelinks")?.getAsJsonObject("enwiki")?.get("title")?.asString
            val p18 = entity.getAsJsonObject("claims")?.getAsJsonArray("P18")
                ?.firstOrNull()?.asJsonObject
                ?.getAsJsonObject("mainsnak")?.getAsJsonObject("datavalue")?.get("value")?.asString
            title to p18
        }.getOrDefault(null to null)
    }

    private fun commonsImageUrl(filename: String): String =
        "https://commons.wikimedia.org/wiki/Special:FilePath/${enc(filename.replace(" ", "_"))}?width=600"

    private fun formatYears(span: MbLifeSpan?): String {
        val begin = span?.begin?.take(4).orEmpty()
        if (begin.isBlank()) return ""
        val end = span?.end?.take(4).orEmpty()
        return when {
            end.isNotBlank() -> "$begin–$end"
            span?.ended == true -> begin
            else -> "$begin–present"
        }
    }

    private fun enc(s: String): String = runCatching { URLEncoder.encode(s, "UTF-8") }.getOrDefault(s)

    // same unreserved set as android Uri.encode
    private fun encodeSegment(s: String): String = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
        .replace("%21", "!").replace("%27", "'").replace("%28", "(").replace("%29", ")").replace("%7E", "~")

    private companion object {
        const val USER_AGENT = com.aurora.music.data.artwork.CoverArtClient.USER_AGENT
    }
}

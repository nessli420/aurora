package com.aurora.music.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import java.util.Locale

/** Measured presets. The lists of models come with the app, a preset is downloaded when it is picked. */
class AutoEqRepository(private val http: OkHttpClient, private val headphoneBase: String = RAW_BASE, private val speakerBase: String = SPEAKER_RAW_BASE) {

    @Volatile private var index: List<EqProfile>? = null

    suspend fun ensureIndex(): List<EqProfile> {
        index?.let { return it }
        return withContext(Dispatchers.IO) {
            val list = listOf("autoeq_index.tsv" to EqProvider.AUTOEQ, "spinorama_index.tsv" to EqProvider.SPINORAMA).flatMap { (name, provider) ->
                runCatching { checkNotNull(AutoEqRepository::class.java.getResourceAsStream("/$name")).bufferedReader().useLines { lines ->
                    lines.mapNotNull { ln ->
                        val p = ln.split('\t')
                        if (!ln.startsWith('#') && p.size >= 3 && p[0].isNotBlank()) EqProfile(p[0], p[1], p[2], provider) else null
                    }.toList()
                } }.getOrDefault(emptyList())
            }
            index = list
            list
        }
    }

    suspend fun search(query: String, kind: EqDeviceKind = EqDeviceKind.ALL, limit: Int = Int.MAX_VALUE): List<EqProfile> = withContext(Dispatchers.IO) {
        val q = query.trim().lowercase(Locale.ROOT)
        val terms = q.split(Regex("\\s+")).filter { it.isNotBlank() }
        val matches = ensureIndex().asSequence()
            .filter { kind == EqDeviceKind.ALL || it.kind == kind }
            .filter { p -> terms.all { term -> p.name.lowercase(Locale.ROOT).contains(term) } }
            .sortedWith(compareByDescending<EqProfile> { p ->
                if (q.isBlank()) kind.examples.any { p.name.contains(it, ignoreCase = true) }
                else p.name.startsWith(q, ignoreCase = true)
            }.thenBy { if (q.isBlank()) it.name.lowercase(Locale.ROOT) else "" }.thenBy { it.name.length })
            .distinctBy { it.name.lowercase(Locale.ROOT) + "|" + it.source.lowercase(Locale.ROOT) }
            .toList()
        // Give each example a visible starting point instead of filling the first page with one model's rigs.
        val featured = if (q.isBlank()) kind.examples.mapNotNull { example ->
            matches.filter { it.name.contains(example, ignoreCase = true) }.minByOrNull { it.name.length }
        } else emptyList()
        (featured + matches).distinctBy { it.path }.take(limit)
    }

    /** Null when the preset cannot be loaded. */
    suspend fun fetch(profile: EqProfile): EqImport? = withContext(Dispatchers.IO) {
        try {
            val path = profile.path.split('/').joinToString("/") { URLEncoder.encode(it, "UTF-8").replace("+", "%20") }
            val base = if (profile.provider == EqProvider.SPINORAMA) speakerBase else headphoneBase
            http.newCall(Request.Builder().url("$base/$path").build()).execute().use { if (it.isSuccessful) it.body?.string() else null }
                ?.let { RackEqTextCodec.read(it).getOrNull() }
        } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
    }

    private companion object {
        // both at one revision, so a preset stays what it was when the list was made
        const val RAW_BASE = "https://raw.githubusercontent.com/jaakkopasanen/AutoEq/7ae0f56d53074872b028649617a22bbb4232feb7"
        const val SPEAKER_RAW_BASE = "https://raw.githubusercontent.com/pierreaubert/spinorama/b38d2715441f134a63b737b2fd913d14058a2643"
    }
}

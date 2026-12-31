package com.aurora.music.ui.correction

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.setValue
import com.aurora.music.data.AutoEqRepository
import com.aurora.music.data.CorrectionShape
import com.aurora.music.data.EqDeviceKind
import com.aurora.music.data.EqImport
import com.aurora.music.data.EqProfile
import com.aurora.music.data.EqProvider
import com.aurora.music.data.HeadphoneSearch
import com.aurora.music.data.SquigEqRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal sealed interface Preview {
    data object Loading : Preview
    data object Failed : Preview
    /** the headphones already sound like the target. */
    data object Nothing : Preview
    class Ready(val preset: EqImport, val shape: CorrectionShape) : Preview
}

internal enum class WebSearch { IDLE, RUNNING, DONE, FAILED }

// one search over the library and squig.link, and the open result
internal class HeadphoneFinder {
    var query by mutableStateOf("")
        private set
    var kind by mutableStateOf(EqDeviceKind.ALL)
    var web by mutableStateOf(WebSearch.IDLE)
        private set
    var opened by mutableStateOf<EqProfile?>(null)
        private set
    var preview by mutableStateOf<Preview>(Preview.Loading)
        private set
    var visible by mutableIntStateOf(PAGE)
        private set
    private var found by mutableStateOf<Pair<String, List<EqProfile>>?>(null)
    private var site: String? = null
    private val loaded = HashMap<String, Preview>()

    val typed: String get() = query.trim()
    val asks: Boolean get() = typed.length >= HeadphoneSearch.LEAST
    /** the library has answered, squig.link can still be on its way. */
    val answered: Boolean get() = found?.first == typed
    /** until the next answer is there, the rows of the last one that fit what is typed now. */
    val rows: List<EqProfile> get() = found?.takeIf { asks }
        ?.let { (asked, rows) -> if (asked == typed) rows else rows.filter { HeadphoneSearch.matches(it.name, typed) } }.orEmpty()
    /** everything from squig.link counts as in-ear, so the other kinds have nothing to wait for. */
    val webCounts: Boolean get() = kind == EqDeviceKind.ALL || kind == EqDeviceKind.IN_EAR

    fun type(text: String) {
        if (text.trim() != typed) { opened = null; visible = PAGE }
        query = text
    }

    fun open(profile: EqProfile) {
        if (opened?.id == profile.id) { opened = null; return }
        preview = Preview.Loading
        opened = profile
    }

    fun more() { visible += PAGE }

    fun clear() { type(""); kind = EqDeviceKind.ALL }

    suspend fun search(library: AutoEqRepository, squig: SquigEqRepository, site: String) {
        val asked = typed
        if (!asks) { found = null; web = WebSearch.IDLE; return }
        // rows of another site can't be loaded from this one
        var live = if (site == this.site) rows.filter { it.provider == EqProvider.SQUIG } else emptyList()
        web = WebSearch.RUNNING
        val own = library.search(asked)
        show(asked, own, live, false)
        this.site = site
        delay(PAUSE)
        web = try {
            live = squig.search(asked, site)
            WebSearch.DONE
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive() // the search for a longer word has taken over
            WebSearch.FAILED
        }
        show(asked, own, live, opened != null)
    }

    private suspend fun show(asked: String, own: List<EqProfile>, live: List<EqProfile>, append: Boolean) {
        found = asked to withContext(Dispatchers.Default) { HeadphoneSearch.merge(own, live, asked, append) }
    }

    suspend fun load(profile: EqProfile, library: AutoEqRepository, squig: SquigEqRepository, site: String, target: String) {
        val key = if (profile.provider == EqProvider.SQUIG) "${profile.id}|$site|$target" else profile.id
        preview = loaded[key] ?: Preview.Loading
        if (preview != Preview.Loading) return
        val got = try {
            withContext(Dispatchers.Default) {
                val preset = if (profile.provider == EqProvider.SQUIG) squig.generate(profile, site, target)?.let { EqImport(it) } else library.fetch(profile)
                when {
                    preset == null -> Preview.Failed
                    preset.eq.filterCount > 0 -> Preview.Ready(preset, CorrectionShape.of(preset.eq))
                    else -> if (profile.provider == EqProvider.SQUIG) Preview.Nothing else Preview.Failed
                }
            }.also { if (it != Preview.Failed) loaded[key] = it }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            Preview.Failed
        }
        if (opened?.id == profile.id) preview = got
    }

    companion object {
        const val PAGE = 20
        private const val PAUSE = 200L
        private const val KEPT = 100

        // the rows come back with the page, so the list stands where it was before the search has run again
        val Saved: Saver<HeadphoneFinder, Any> = listSaver(save = { f ->
            val rows = if (f.answered) f.rows.take(minOf(KEPT, f.visible)) else emptyList()
            listOf(f.query, f.kind.name, f.visible.toString(), f.opened?.id.orEmpty(), f.site.orEmpty()) +
                rows.flatMap { listOf(it.provider.name, it.name, it.source, it.path) }
        }, restore = { saved ->
            HeadphoneFinder().apply {
                query = saved[0]; kind = EqDeviceKind.valueOf(saved[1]); visible = saved[2].toInt(); site = saved[4].ifEmpty { null }
                val rows = saved.drop(5).chunked(4) { (provider, name, source, path) -> EqProfile(name, source, path, EqProvider.valueOf(provider)) }
                if (asks) found = typed to rows
                opened = rows.firstOrNull { it.id == saved[3] }
            }
        })
    }
}

package com.aurora.music.ui.rating

import androidx.compose.ui.platform.ClipboardManager
import androidx.compose.ui.text.AnnotatedString
import com.aurora.music.data.ListenBrainzAccount
import com.aurora.music.data.MusicBrainzLogin
import com.aurora.music.data.MusicBrainzSignIn
import com.aurora.music.data.RatingCenter
import com.aurora.music.data.RatingKind
import com.aurora.music.data.RatingMatch
import com.aurora.music.data.RatingSubject
import com.aurora.music.data.RatingTarget
import com.aurora.music.ui.auth.AccountEnvironment
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.withContext
import java.nio.file.Files

// the real one belongs to whoever sits at the computer
internal class FakeClipboard : ClipboardManager {
    var copied: AnnotatedString? = null
    override fun getText() = copied
    override fun setText(annotatedString: AnnotatedString) { copied = annotatedString }
}

// signs in as alex once [answer] says so, and asks no server
internal class FakeMusicBrainzLogin(name: String? = null, refused: Boolean = false) : MusicBrainzLogin {
    override val name = MutableStateFlow(name)
    override val refused = MutableStateFlow(refused)
    val tries = mutableListOf<Pair<String, String>>()
    var answer = CompletableDeferred<MusicBrainzSignIn>()
    var leave = CompletableDeferred(Unit)
    // a cancelled try only ends then, as one that waits for an answer
    var ended = CompletableDeferred(Unit)
    var listening = 0
    var signedOut = 0

    override suspend fun signIn(clientId: String, clientSecret: String, open: (String) -> Unit): MusicBrainzSignIn {
        listening++
        try {
            tries += clientId to clientSecret
            open("https://example.com/authorize?try=${tries.size}")
            return answer.await().also { if (it == MusicBrainzSignIn.DONE) { refused.value = false; name.value = "alex" } }
        } finally {
            listening--
            withContext(NonCancellable) { ended.await() }
        }
    }

    override suspend fun signOut() {
        leave.await()
        signedOut++
        refused.value = false
        name.value = null
    }

    override suspend fun token(): String? = null
    override suspend fun tokenRefused(token: String) = Unit
}

// ratings of their own that find nothing and never leave the computer
internal fun AccountEnvironment.ratings(login: MusicBrainzLogin) =
    RatingCenter(Files.createTempDirectory(root.toPath(), "ratings").toFile(), container.scope, login, flowOf(ListenBrainzAccount()), { RatingMatch.Missing }, { _, _ -> null }, sendStars = flowOf(false))

// as if [songs] and [albums] had been rated, each found under two names
internal fun RatingCenter.have(songs: Int, albums: Int) = listOf(RatingKind.SONG to songs, RatingKind.ALBUM to albums).forEach { (kind, count) ->
    repeat(count) { i ->
        val target = RatingTarget(kind, "$kind-$i", "$i", "Mara Quinn")
        listOf("one", "two").forEach { choose(RatingSubject(kind, "$it ${target.mbid}", target.artist), target) }
        saved.setStars(target.mbid, 1 + i % 5)
    }
}

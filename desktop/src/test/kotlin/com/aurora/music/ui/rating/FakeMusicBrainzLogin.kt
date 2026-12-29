package com.aurora.music.ui.rating

import androidx.compose.ui.platform.ClipboardManager
import androidx.compose.ui.text.AnnotatedString
import com.aurora.music.data.MusicBrainzLogin
import com.aurora.music.data.MusicBrainzSignIn
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext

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
    // a cancelled try keeps the port until then
    var free = CompletableDeferred(Unit)
    var listening = 0
    var signedOut = 0

    override suspend fun signIn(clientId: String, clientSecret: String, open: (String) -> Unit): MusicBrainzSignIn {
        check(listening == 0) { "the port is still taken by the last try" }
        listening++
        try {
            tries += clientId to clientSecret
            open("https://example.com/authorize?try=${tries.size}")
            return answer.await().also { if (it == MusicBrainzSignIn.DONE) { refused.value = false; name.value = "alex" } }
        } finally {
            withContext(NonCancellable) { free.await() }
            listening--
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

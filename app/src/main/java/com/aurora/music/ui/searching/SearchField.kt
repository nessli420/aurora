package com.aurora.music.ui.searching

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue

/** What stands in a search field and where its caret is. Only a query from elsewhere, a recent search or a clear, replaces what was typed here. */
@Stable
internal class FieldText(query: String) {
    var value by mutableStateOf(atEnd(query))
        private set
    // the query last seen and the text last typed here
    private var seen = query
    private var typed = query

    fun follow(query: String) {
        if (query == seen) return
        seen = query
        if (query == typed) return
        typed = query
        value = atEnd(query)
    }

    fun type(next: TextFieldValue, onQuery: (String) -> Unit) {
        value = next
        if (next.text == typed) return
        typed = next.text
        onQuery(next.text)
    }

    private fun atEnd(text: String) = TextFieldValue(text, TextRange(text.length))
}

@Composable
internal fun rememberFieldText(query: String): FieldText = remember { FieldText(query) }.apply { follow(query) }

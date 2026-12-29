package com.aurora.music.data

import com.aurora.music.model.Song
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonDeserializer

// a field another version of aurora didn't write gets its default, where gson would leave a null
val songGson: Gson = Gson().let { plain ->
    val blank = plain.toJsonTree(Song("", "", "", "", "", 0)).asJsonObject
    GsonBuilder().registerTypeAdapter(Song::class.java, JsonDeserializer { json, _, _ ->
        plain.fromJson(blank.deepCopy().apply { json.asJsonObject.entrySet().forEach { add(it.key, it.value) } }, Song::class.java)
    }).create()
}

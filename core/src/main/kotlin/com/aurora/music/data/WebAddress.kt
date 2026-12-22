package com.aurora.music.data

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

// a picture or audio address from a feed or the station directory, blank unless it leads to the web: file: would open files here,
// and windows signs in to a network share as soon as an address names it
fun webAddress(address: String?): String = address?.trim()?.takeIf { it.toHttpUrlOrNull() != null }.orEmpty()

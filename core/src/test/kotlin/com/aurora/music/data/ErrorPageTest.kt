package com.aurora.music.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ErrorPageTest {
    private val flac = "fLaC".toByteArray() + byteArrayOf(0, 0, 0, 0x22, 0x10, 0)
    private val mp3 = "ID3".toByteArray() + byteArrayOf(3, 0, 0, 0, 0, 0x21)
    private val mp4 = byteArrayOf(0, 0, 0, 0x20) + "ftypM4A ".toByteArray()

    @Test fun pagesAreToldFromAudioByTheirType() {
        listOf("text/html", "TEXT/HTML; charset=utf-8", "text/xml", "application/xml", "application/json;charset=UTF-8",
            "application/problem+json", "application/xhtml+xml").forEach { assertTrue(it, ErrorPage.isPage(it)) }
        listOf(null, "", "audio/flac", "audio/mpeg", "audio/mp4; codecs=\"mp4a.40.2\"", "application/ogg", "application/octet-stream",
            "binary/octet-stream", "video/mp4", "text/plain").forEach { assertFalse(it.orEmpty(), ErrorPage.isPage(it)) }
    }

    @Test fun anErrorIsFoundUnderAnyOfTheTypesItComesWith() {
        assertTrue(ErrorPage.isPage("text/html", "Access denied".toByteArray()))
        assertTrue(ErrorPage.isPage("application/json", "[]".toByteArray()))
        for (type in listOf(null, "", "text/plain; charset=utf-8", "text/xml")) {
            listOf("<?xml version=\"1.0\"?>", "\uFEFF<html>", "\r\n  {\"error\":70}").forEach { assertTrue("$type $it", ErrorPage.isPage(type, it.toByteArray())) }
        }
    }

    @Test fun aSongWithAWrongTypeStaysASong() {
        for (type in listOf(null, "text/html; charset=UTF-8", "text/plain", "application/json", "audio/mpeg", "application/octet-stream")) {
            listOf(flac, mp3, mp4).forEach { assertFalse(type.orEmpty(), ErrorPage.isPage(type, it)) }
        }
    }
}

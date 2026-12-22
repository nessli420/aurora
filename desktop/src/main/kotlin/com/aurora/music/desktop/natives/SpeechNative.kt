package com.aurora.music.desktop.natives

object SpeechNative {
    init { NativeLoader.load("aurora_native") }

    /** False when no voice in windows speaks the language. */
    external fun toWave(text: String, path: String, language: String): Boolean
}

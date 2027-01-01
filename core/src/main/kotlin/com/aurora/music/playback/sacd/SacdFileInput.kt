package com.aurora.music.playback.sacd

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

class SacdFileInput(private val channel: FileChannel) : SacdInput, AutoCloseable {
    override val length: Long = channel.size()

    override fun read(position: Long, size: Int): ByteArray {
        require(position >= 0 && size >= 0 && position <= length - size)
        val buffer = ByteBuffer.allocate(size)
        while (buffer.hasRemaining()) {
            val count = channel.read(buffer, position + buffer.position())
            if (count <= 0) throw IOException("SACD image is no longer readable.")
        }
        return buffer.array()
    }

    override fun close() = channel.close()
}

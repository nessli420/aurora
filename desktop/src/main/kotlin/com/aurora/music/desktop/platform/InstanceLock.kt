package com.aurora.music.desktop.platform

import com.aurora.music.desktop.natives.SystemNative
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.channels.FileChannel
import java.nio.channels.OverlappingFileLockException
import java.nio.file.StandardOpenOption
import java.util.UUID
import kotlin.concurrent.thread

class InstanceLock private constructor(
    private val channel: FileChannel,
    private val server: ServerSocket,
    private val token: String,
    private val portFile: File,
) : AutoCloseable {
    private val _activations = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val activations: SharedFlow<Unit> = _activations.asSharedFlow()

    init {
        thread(isDaemon = true, name = "aurora-instance") {
            while (!server.isClosed) {
                runCatching {
                    server.accept().use { socket ->
                        socket.soTimeout = 2000
                        // the token and its line break, however much more somebody sends
                        val sent = socket.getInputStream().readNBytes(token.length + 1)
                        if (String(sent).trimEnd() == token) _activations.tryEmit(Unit)
                    }
                }
            }
        }
    }

    // a quitting instance stops answering first, so a launch meanwhile waits for the lock instead of waking it
    fun stopListening() {
        runCatching { server.close() }
        portFile.delete()
    }

    override fun close() {
        stopListening()
        runCatching { channel.close() }
    }

    companion object {
        fun acquire(dir: File, waitMs: Long = 15_000, allowForeground: (Long) -> Unit = ::grantForeground): InstanceLock? {
            dir.mkdirs()
            val channel = FileChannel.open(File(dir, "instance.lock").toPath(), StandardOpenOption.CREATE, StandardOpenOption.WRITE)
            fun tryLock() = try { channel.tryLock() } catch (_: OverlappingFileLockException) { null }
            var lock = tryLock()
            val deadline = System.nanoTime() + waitMs * 1_000_000
            while (lock == null && !signal(dir, allowForeground) && System.nanoTime() < deadline) {
                Thread.sleep(100)
                lock = tryLock()
            }
            if (lock == null) {
                channel.close()
                return null
            }
            val server = ServerSocket(0, 8, InetAddress.getLoopbackAddress())
            val token = UUID.randomUUID().toString()
            val portFile = File(dir, "instance.port").apply { writeText("${server.localPort} $token ${ProcessHandle.current().pid()}") }
            return InstanceLock(channel, server, token, portFile)
        }

        // windows only lets the running instance take the foreground if the launched one hands its right over
        fun signal(dir: File, allowForeground: (Long) -> Unit = ::grantForeground): Boolean = runCatching {
            val parts = File(dir, "instance.port").readText().trim().split(' ')
            val (port, token) = parts
            parts.getOrNull(2)?.toLongOrNull()?.let(allowForeground)
            Socket().use { socket ->
                socket.connect(InetSocketAddress(InetAddress.getLoopbackAddress(), port.toInt()), 1000)
                socket.getOutputStream().write("$token\n".toByteArray())
            }
        }.isSuccess

        private fun grantForeground(pid: Long) {
            if (HostPlatform.isWindows) runCatching { SystemNative.allowForeground(pid) }
        }
    }
}

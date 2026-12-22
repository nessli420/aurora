package com.aurora.music.ui.testing

import androidx.compose.runtime.Composable
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.semantics.SemanticsOwner
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.Dispatchers
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import java.io.File
import javax.swing.SwingUtilities

internal fun <T> edt(block: () -> T): T {
    if (SwingUtilities.isEventDispatchThread()) return block()
    var result: Result<T>? = null
    SwingUtilities.invokeAndWait { result = runCatching(block) }
    return result!!.getOrThrow()
}

// composes on the edt like the app so recomposition and snapshot apply callbacks never race
internal class EdtScene(width: Int, height: Int, content: @Composable () -> Unit) : AutoCloseable {
    private val scene = edt { ImageComposeScene(width, height, Density(1f), coroutineContext = Dispatchers.Main, content = content) }
    var millis = 0L

    fun frame(advanceMillis: Long, applyChanges: Boolean = true): Image = edt {
        if (applyChanges) Snapshot.sendApplyNotifications()
        millis += advanceMillis
        scene.render(millis * 1_000_000)
    }

    fun <T> input(block: ImageComposeScene.() -> T): T = edt { scene.block() }

    fun click(x: Float, y: Float, button: PointerButton = PointerButton.Primary, pressed: PointerButtons = PointerButtons(isPrimaryPressed = true)) = input {
        sendPointerEvent(PointerEventType.Move, Offset(x, y), timeMillis = millis)
        sendPointerEvent(PointerEventType.Press, Offset(x, y), timeMillis = millis, buttons = pressed, button = button)
        millis += 40
        sendPointerEvent(PointerEventType.Release, Offset(x, y), timeMillis = millis, buttons = PointerButtons(), button = button)
    }

    // a mouse held past the long-press timeout, which runs on real time rather than the frame clock
    fun hold(x: Float, y: Float, heldMillis: Long = 900) {
        input {
            sendPointerEvent(PointerEventType.Move, Offset(x, y), timeMillis = millis)
            sendPointerEvent(PointerEventType.Press, Offset(x, y), timeMillis = millis, buttons = PointerButtons(isPrimaryPressed = true), button = PointerButton.Primary)
        }
        Thread.sleep(heldMillis)
        millis += heldMillis
        input { sendPointerEvent(PointerEventType.Release, Offset(x, y), timeMillis = millis, buttons = PointerButtons(), button = PointerButton.Primary) }
    }

    @OptIn(InternalComposeUiApi::class)
    fun type(text: String) {
        // a text field only takes a typed key that carries the awt event it came from
        val source = javax.swing.JLabel()
        text.forEach { char ->
            val typed = java.awt.event.KeyEvent(source, java.awt.event.KeyEvent.KEY_TYPED, millis, 0, java.awt.event.KeyEvent.VK_UNDEFINED, char)
            input { sendKeyEvent(KeyEvent(Key.Unknown, KeyEventType.Unknown, codePoint = char.code, nativeEvent = typed)) }
        }
    }

    // every text and description on screen with its middle, popups and dialogs included. the scene itself has no way to its semantics
    fun labels(): List<Pair<String, Offset>> = edt {
        fun Any.read(field: String): Any = javaClass.getDeclaredField(field).apply { isAccessible = true }.get(this)
        val layers = scene.read("scene")
        val owners = listOf(layers.read("mainOwner")) + (layers.read("layers") as List<*>).map { it!!.read("owner") }
        owners.flatMap { owner ->
            val semantics = owner.javaClass.getMethod("getSemanticsOwner").invoke(owner) as SemanticsOwner
            semantics.getAllSemanticsNodes(mergingEnabled = false).filterNot { it.boundsInWindow.isEmpty }.flatMap { node ->
                val texts = node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } +
                    listOfNotNull(node.config.getOrNull(SemanticsProperties.EditableText)?.text) +
                    node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
                texts.map { it to node.boundsInWindow.center }
            }
        }
    }

    override fun close() {
        edt { scene.close() }
        edt { }
    }
}

internal fun Image.saveTo(dir: File?, name: String): Image {
    dir?.let { File(it.apply { mkdirs() }, "$name.png").writeBytes(encodeToData(EncodedImageFormat.PNG)!!.bytes) }
    return this
}

internal fun Image.distinctColors(step: Int = 5): Int {
    val bitmap = Bitmap.makeFromImage(this)
    val colors = HashSet<Int>()
    for (y in 0 until height step step) for (x in 0 until width step step) colors += bitmap.getColor(x, y)
    return colors.size
}

internal fun Image.differsFrom(other: Image): Boolean =
    !Bitmap.makeFromImage(this).readPixels()!!.contentEquals(Bitmap.makeFromImage(other).readPixels()!!)

internal fun Image.inkRows(x0: Int = 8, x1: Int = width - 16): Int {
    val bitmap = Bitmap.makeFromImage(this)
    val background = bitmap.getColor(width - 3, height - 3)
    return (0 until height).count { y -> (x0 until x1 step 3).any { x -> bitmap.getColor(x, y) != background } }
}

internal fun Image.pixel(x: Int, y: Int): Int = Bitmap.makeFromImage(this).getColor(x, y)

internal fun Image.region(x0: Int, y0: Int, x1: Int, y1: Int): IntArray {
    val bitmap = Bitmap.makeFromImage(this)
    return IntArray((x1 - x0) * (y1 - y0)) { i -> bitmap.getColor(x0 + i % (x1 - x0), y0 + i / (x1 - x0)) }
}

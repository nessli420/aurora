package com.aurora.music.ui.stats

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.aurora.music.data.DetailedPlay
import com.aurora.music.data.PlayContext
import com.aurora.music.data.PlayedTrack
import com.aurora.music.ui.components.MapCamera
import com.aurora.music.ui.components.MapMarker
import com.aurora.music.ui.components.MapPoint
import com.aurora.music.ui.components.MapTiles
import com.aurora.music.ui.components.TileMap
import com.aurora.music.ui.screens.stats.ListeningMapScreen
import com.aurora.music.ui.settings.general.GeneralSettingsScene
import com.aurora.music.ui.testing.EdtScene
import com.aurora.music.ui.testing.distinctColors
import com.aurora.music.ui.testing.pixel
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.imageio.ImageIO
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.tan

class ListeningMapTest {
    @get:Rule val temp = TemporaryFolder()

    private val latitude = 48.8584
    private val longitude = 2.2945

    // tiles come from disk and anything that reaches for the network is refused
    private fun tiles(): MapTiles {
        val dir = temp.newFolder("tiles")
        val tile = BufferedImage(256, 256, BufferedImage.TYPE_INT_RGB).apply {
            for (x in 0 until 256) for (y in 0 until 256) setRGB(x, y, if ((x / 32 + y / 32) % 2 == 0) 0xe8e4d8 else 0xc9dff2)
        }
        val z = 16
        val n = 2.0.pow(z)
        val cx = floor((longitude + 180) / 360 * n).toInt()
        val r = Math.toRadians(latitude)
        val cy = floor((1 - ln(tan(r) + 1 / cos(r)) / PI) / 2 * n).toInt()
        for (x in cx - 4..cx + 4) for (y in cy - 4..cy + 4) File(dir, "$z/$x/$y.png").apply { parentFile.mkdirs(); ImageIO.write(tile, "png", this) }
        val refusing = OkHttpClient.Builder().addInterceptor { throw IOException("offline") }.build()
        return MapTiles(dir, refusing)
    }

    private fun online(answer: (path: String) -> Int): OkHttpClient = OkHttpClient.Builder().addInterceptor { chain ->
        val color = answer(chain.request().url.encodedPath)
        val png = ByteArrayOutputStream().also { ImageIO.write(BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB).apply { for (x in 0 until 8) for (y in 0 until 8) setRGB(x, y, color) }, "png", it) }
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK").body(png.toByteArray().toResponseBody()).build()
    }.build()

    private fun await(what: String, condition: () -> Boolean) {
        val until = System.currentTimeMillis() + 20_000
        while (!condition()) { assertTrue(what, System.currentTimeMillis() < until); Thread.sleep(5) }
    }

    private fun play(id: String, at: Long, lat: Double, lon: Double) = DetailedPlay(id, at, at + 120_000, 120_000,
        PlayedTrack("song-$id", "Track $id", "Aurora", "", "", "", 200), PlayContext(latitude = lat, longitude = lon, locationAccuracyM = 20f))

    @Test fun showsLocatedPlaysOnTheMap() {
        val now = System.currentTimeMillis()
        val tiles = tiles()
        GeneralSettingsScene("listening-map", height = 900, seed = {
            listeningDetails.save(play("one", now - 60_000, latitude, longitude))
            listeningDetails.save(play("two", now - 30_000, latitude + 0.0021, longitude + 0.0032))
            listeningDetails.summary()
        }) {
            ListeningMapScreen(PaddingValues(), onBack = {}, tiles = tiles)
        }.use { scene ->
            Thread.sleep(500)
            assertTrue(scene.shot().distinctColors() > 20)
        }
    }

    @Test fun tilesTheMapHasMovedPastAreNotFetchedAndOldOnesAreLetGo() {
        val asked = Collections.synchronizedList(ArrayList<String>())
        val network = CountDownLatch(1)
        val tiles = MapTiles(temp.newFolder("online"), online { asked += it; network.await(20, TimeUnit.SECONDS); 0 })
        tiles.show((0 until 60).mapTo(HashSet()) { "6/$it/0" })
        await("two at a time") { asked.size == 2 }
        val street = setOf("16/1/1", "16/1/2", "16/2/1")
        tiles.show(street)
        network.countDown()
        await("the street") { tiles.images.keys.containsAll(street) }
        assertEquals("$asked", 5, asked.size)
        assertEquals(street, tiles.images.keys.toSet())

        repeat(12) { row ->
            val view = (0 until 40).mapTo(HashSet()) { "10/$it/$row" }
            tiles.show(view)
            await("row $row") { tiles.images.keys.containsAll(view) }
            assertTrue("${tiles.images.size}", tiles.images.size < MapTiles.MOST_IMAGES + 40)
        }
        tiles.release()
        assertTrue(tiles.images.isEmpty())
    }

    @Test fun theMapStaysAtTheDotThatWasClicked() {
        val tiles = MapTiles(temp.newFolder("levels"), online { if (it.startsWith("/16/")) 0xff0000 else 0x0000ff })
        val dots = listOf(MapPoint(latitude, longitude - 0.01), MapPoint(latitude, longitude + 0.01)).map { MapMarker(it.longitude, it, false) }
        var selected by mutableStateOf<Double?>(null)
        EdtScene(400, 420) {
            Column {
                TileMap(tiles, dots, dots.firstOrNull { it.key == selected }?.point, { selected = it }, Modifier.fillMaxWidth().weight(1f))
                if (selected != null) Spacer(Modifier.height(120.dp)) // the plays at that place
            }
        }.use { scene ->
            fun shows(color: Int) = scene.frame(16).pixel(200, 60) and 0xffffff == color
            await("the overview") { shows(0x0000ff) }
            scene.click(200 - 400 / 1.3f / 2, 210f)
            await("the street") { shows(0xff0000) }
            repeat(50) { Thread.sleep(10); assertTrue("jumped back", shows(0xff0000)) }
        }
    }

    @Test fun theMapKeepsThePlaceTheListenerChose() {
        val paris = MapMarker("paris", MapPoint(latitude, longitude), false)
        val lyon = MapMarker("lyon", MapPoint(45.7640, 4.8357), false)
        val nice = MapMarker("nice", MapPoint(43.7102, 7.2620), false)
        val camera = MapCamera()
        fun resize(width: Int, height: Int, focus: MapPoint?) { camera.size = IntSize(width, height); camera.follow(listOf(paris, lyon), focus) }
        camera.follow(listOf(paris, lyon), null)
        resize(800, 600, null)
        val overview = camera.zoom
        assertTrue("framed once the size is known, $overview", overview in 5.0..10.0)
        resize(400, 300, null)
        assertEquals("an overview nobody moved still fits", overview - 1, camera.zoom, 0.01)

        resize(400, 160, paris.point)
        assertEquals(paris.point to 16.0, camera.center to camera.zoom)
        resize(400, 200, paris.point)
        assertEquals(paris.point to 16.0, camera.center to camera.zoom)

        val own = MapPoint(48.0, 3.0) to 12.5
        camera.center = own.first; camera.zoom = own.second
        resize(900, 700, paris.point)
        resize(900, 700, null)
        assertEquals(own, camera.center to camera.zoom)

        camera.follow(listOf(nice, lyon), null)
        assertEquals((43.7102 + 45.7640) / 2, camera.center.latitude, 1e-6)
        camera.follow(listOf(nice, lyon, paris), lyon.point)
        assertEquals("a chosen dot wins over the overview", lyon.point, camera.center)
    }
}

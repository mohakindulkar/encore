package app.encore.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import app.encore.audio.BuiltInPresets
import app.encore.audio.EqPreset
import app.encore.EncoreApp
import app.encore.audio.OutputMode
import app.encore.audio.OutputStatus
import app.encore.audio.PcmFormat
import app.encore.audio.PlayerState
import app.encore.audio.Vis
import app.encore.library.FolderRef
import app.encore.library.Track
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.math.PI
import kotlin.math.sin

/** Renders real screens with sample data, so the design can be checked without a phone. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w411dp-h891dp-xxhdpi", application = TestApp::class)
class Screenshots {
    @get:Rule val rule = createComposeRule()
    private val out = System.getenv("ENCORE_SHOTS") ?: "build/shots"
    private lateinit var app: EncoreApp
    private lateinit var tracks: List<Track>

    private val albums = listOf(
        Triple("Midnight Static", "Neon Harbor", 0xFF7C4DFF.toInt() to 0xFFFF4081.toInt()),
        Triple("Glass Gardens", "Aurora Vale", 0xFF00BFA5.toInt() to 0xFF1DE9B6.toInt()),
        Triple("Low Tide Radio", "The Saltlines", 0xFFFF6D00.toInt() to 0xFFFFD600.toInt()),
        Triple("Paper Moons", "Lila Okafor", 0xFF2962FF.toInt() to 0xFF00E5FF.toInt()),
        Triple("Concrete Bloom", "Neon Harbor", 0xFFD50000.toInt() to 0xFFFF8A80.toInt()),
        Triple("Velvet Machines", "Kōji & The Wires", 0xFF6200EA.toInt() to 0xFFB388FF.toInt()),
        Triple("Sunday Engines", "Marrow Club", 0xFF00C853.toInt() to 0xFFC6FF00.toInt()),
        Triple("Satellite Hymns", "Aurora Vale", 0xFF263238.toInt() to 0xFF80DEEA.toInt()),
    )

    private fun cover(file: File, c1: Int, c2: Int, seed: Int) {
        val b = Bitmap.createBitmap(600, 600, Bitmap.Config.ARGB_8888)
        val cv = Canvas(b)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = LinearGradient(0f, 0f, 600f, 600f, c1, c2, Shader.TileMode.CLAMP)
        cv.drawRect(0f, 0f, 600f, 600f, p)
        val r = java.util.Random(seed.toLong())
        repeat(5) {
            p.shader = RadialGradient(r.nextFloat() * 600, r.nextFloat() * 600, 80f + r.nextFloat() * 220,
                0x66FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP)
            cv.drawCircle(r.nextFloat() * 600, r.nextFloat() * 600, 300f, p)
        }
        p.shader = null; p.color = 0x22000000
        for (i in 0 until 12) cv.drawCircle(300f, 300f, 40f + i * 22f, p.apply { style = Paint.Style.STROKE; strokeWidth = 3f })
        file.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 90, it) }
    }

    @Before fun setup() {
        app = ApplicationProvider.getApplicationContext()
        val t0 = System.currentTimeMillis()
        while (!app.library.loaded.value && System.currentTimeMillis() - t0 < 5000) Thread.sleep(20)
        val artDir = File(app.filesDir, "art").apply { mkdirs() }
        val names = listOf("Overture", "Signal Fire", "Night Bus", "Glasshouse", "Halcyon", "Tidal", "Northern Lights",
            "Static Bloom", "Echo Chamber", "Paper Planes", "Slow Motion", "Afterglow")
        val list = ArrayList<Track>()
        albums.forEachIndexed { ai, (album, artist, colors) ->
            val art = File(artDir, "a$ai.jpg").also { cover(it, colors.first, colors.second, ai) }.path
            val hi = ai % 3 != 1
            for (n in 0 until 6 + ai % 4) {
                list += Track(
                    id = "t$ai-$n", fileName = "%02d %s.flac".format(n + 1, names[(n + ai) % names.size]),
                    title = names[(n + ai * 5) % names.size], artist = artist, albumArtist = artist, album = album,
                    trackNo = n + 1, discNo = 1, year = 2014 + ai, genre = "", durationMs = 150_000L + n * 23_000L + ai * 9_000L,
                    sampleRate = if (hi) (if (ai % 2 == 0) 96000 else 192000) else 44100, bitDepth = if (hi) 24 else 16, channels = 2,
                    size = 40_000_000, md5 = null, modified = 0, added = 1_700_000_000_000L + ai * 86_400_000L,
                    folderId = "f$ai", folderName = album, art = art,
                )
            }
        }
        tracks = list
        app.library.setTracks(list)
        app.library.updateSettings { it.copy(signedIn = true, name = "Alex Rivera", email = "alex@example.com", folders = listOf(FolderRef("x", "Music · FLAC"))) }
        list.take(6).forEach { app.library.setFavorite(it.id, true) }
        list.shuffled(java.util.Random(3)).take(20).forEachIndexed { i, t -> repeat(1 + i % 5) { app.library.recordPlay(t.id) } }
        File(out).mkdirs()
    }

    private fun shot(name: String, settleMs: Long = 1500) {
        rule.mainClock.advanceTimeBy(settleMs)
        rule.onRoot().captureRoboImage("$out/$name.png")
    }

    private fun content() {
        rule.mainClock.autoAdvance = false
        rule.setContent { EncoreRoot(SignInUi(), {}, {}) }
    }

    private fun playing(index: Int = 3) {
        // A music-like signal for the visualizer.
        Vis.reset(48000)
        val d = IntArray(48000 * 2)
        for (i in 0 until 48000) {
            val t = i / 48000.0
            val v = 0.5 * sin(2 * PI * 60 * t) + 0.25 * sin(2 * PI * 440 * t) + 0.12 * sin(2 * PI * 2500 * t) + 0.06 * sin(2 * PI * 7000 * t)
            d[i * 2] = (v * 8_000_000).toInt(); d[i * 2 + 1] = d[i * 2]
        }
        Vis.push(d, 48000, 2, 24)
        app.engine.previewState(
            PlayerState(
                queue = tracks.filter { it.album == tracks[index * 7].album },
                index = 2, playWhenReady = true,
                output = OutputStatus(OutputMode.Direct, PcmFormat(96000, 2, 24), "24-bit in 32 / 96 kHz", "USB DAC · Audiocular D07", true, null, hardwareVolume = true),
                downloaded = 1f,
            ),
        )
    }

    @Test fun home() { content(); shot("01_home") }

    @Test fun homeWithMiniPlayer() { playing(); content(); shot("02_home_playing") }

    @Test fun albums() {
        content(); rule.mainClock.advanceTimeBy(500)
        rule.onNodeWithContentDescription("Albums").performClick(); shot("03_albums")
    }

    @Test fun artists() {
        content(); rule.mainClock.advanceTimeBy(500)
        rule.onNodeWithContentDescription("Artists").performClick(); shot("04_artists")
    }

    @Test fun albumDetail() {
        playing(); content(); rule.mainClock.advanceTimeBy(500)
        rule.onNodeWithContentDescription("Albums").performClick(); rule.mainClock.advanceTimeBy(800)
        rule.onNodeWithText("Glass Gardens").performClick(); shot("05_album", 2500)
    }

    /** Quiet bed, then a kick drum: lets the beat detector fire just before the shot. */
    private fun kick() {
        val n = 4096
        val d = IntArray(n * 2)
        for (i in 0 until n) {
            val t = i / 48000.0
            val env = if (i < n / 2) 0.05 else kotlin.math.exp(-(i - n / 2) / 2400.0)
            val v = env * (0.9 * sin(2 * PI * 55 * t) + 0.3 * sin(2 * PI * 110 * t)) + 0.1 * sin(2 * PI * 880 * t) + 0.05 * sin(2 * PI * 5000 * t)
            d[i * 2] = (v * 8_000_000).toInt(); d[i * 2 + 1] = d[i * 2]
        }
        Vis.push(d, n, 2, 24)
    }

    private fun nowPlayingWith(vis: Int, name: String) {
        playing(); app.library.updateSettings { it.copy(visualizer = vis) }
        content(); rule.mainClock.advanceTimeBy(500)
        rule.onNodeWithText(tracks.filter { it.album == tracks[21].album }[2].title).performClick()
        rule.mainClock.advanceTimeBy(2500)
        kick()
        shot(name, 90)
    }

    @Test fun nowPlaying() = nowPlayingWith(0, "06_now_playing_halo")
    @Test fun nowPlayingSpectrum() = nowPlayingWith(1, "07_now_playing_spectrum")
    @Test fun nowPlayingWaveform() = nowPlayingWith(2, "07b_now_playing_waveform")
    @Test fun nowPlayingStardust() = nowPlayingWith(3, "07c_now_playing_stardust")

    @Test fun tempoSheet() {
        playing(); content(); rule.mainClock.advanceTimeBy(500)
        rule.onNodeWithText(tracks.filter { it.album == tracks[21].album }[2].title).performClick()
        rule.mainClock.advanceTimeBy(2000)
        rule.onNodeWithText("Transpose").performClick()
        rule.mainClock.advanceTimeBy(1500)
        rule.onNodeWithText("Original key").assertExists()
    }

    @Test fun settings() {
        playing(); content(); rule.mainClock.advanceTimeBy(500)
        rule.onNodeWithText("A").performClick(); shot("08_settings", 2000)
    }

    @Test fun equalizer() {
        playing()
        val v = BuiltInPresets.first { it.name == "V-Shape" }
        app.library.updateEq { it.copy(enabled = true, bands = v.bands, preset = v.name,
            custom = listOf(EqPreset("My IEMs", v.bands.mapIndexed { i, b -> if (i == 6) b.copy(gain = 3f) else b }))) }
        content(); rule.mainClock.advanceTimeBy(500)
        rule.onNodeWithText(tracks.filter { it.album == tracks[21].album }[2].title).performClick()
        rule.mainClock.advanceTimeBy(2000)
        rule.onNodeWithContentDescription("Equalizer").performClick()
        shot("09_equalizer", 2000)
    }

    @Test fun volumePanel() {
        playing(); content(); rule.mainClock.advanceTimeBy(800)
        app.engine.showVolume()
        shot("10_volume", 700)
    }

    @Test fun welcome() {
        app.library.updateSettings { it.copy(signedIn = false) }
        content(); shot("00_welcome", 2500)
    }
}

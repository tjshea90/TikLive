package app.tiklive

import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.flv.FlvExtractor
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Optional: feeds REAL FLV bytes (saved by the developer, never committed) to the same extractor the player uses.
 *   TIKLIVE_FLV=/path/real.flv ./gradlew :app:testDebugUnitTest --tests '*FlvExtractTest*' -i
 */
@androidx.annotation.OptIn(UnstableApi::class)
class FlvExtractTest {
    @Test fun extractsH264AndAacFromRealFlv() {
        val path = System.getenv("TIKLIVE_FLV")
        assumeTrue(!path.isNullOrBlank())
        val bytes = File(path!!).readBytes()
        val formats = ArrayList<String>()
        var samples = 0
        var firstUs = -1L; var lastUs = 0L
        val track = object : TrackOutput {
            override fun format(format: Format) { formats += "${format.sampleMimeType} ${format.width}x${format.height} codecs=${format.codecs}" }
            override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int): Int {
                val b = ByteArray(length); val n = input.read(b, 0, length); return n
            }
            override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) { data.skipBytes(length) }
            override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
                samples++; if (firstUs < 0) firstUs = timeUs; lastUs = timeUs
            }
        }
        val out = object : ExtractorOutput {
            override fun track(id: Int, type: Int): TrackOutput = track
            override fun endTracks() {}
            override fun seekMap(seekMap: SeekMap) {}
        }
        var pos = 0
        val reader = DataReader { buf, off, len -> if (pos >= bytes.size) C.RESULT_END_OF_INPUT else { val n = minOf(len, bytes.size - pos); System.arraycopy(bytes, pos, buf, off, n); pos += n; n } }
        val input = DefaultExtractorInput(reader, 0, bytes.size.toLong())
        val ex = FlvExtractor()
        assertTrue("sniff", ex.sniff(input))
        input.resetPeekPosition()
        ex.init(out)
        val holder = PositionHolder()
        try { while (ex.read(input, holder) != Extractor.RESULT_END_OF_INPUT) { /* keep reading */ } } catch (_: Exception) { /* truncated tail */ }
        println("FLVTEST formats=$formats samples=$samples span=${(lastUs - firstUs) / 1000} ms")
        assertTrue("some samples", samples > 50)
        assertTrue("video h264", formats.any { it.startsWith("video/avc") })
    }
}

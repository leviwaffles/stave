package com.stave.data.notation

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import androidx.core.content.res.ResourcesCompat
import com.stave.R
import com.stave.data.annotations.AnnotatedPdfExporter
import com.stave.notation.engrave.LayoutStyle
import com.stave.notation.engrave.PageLayout
import com.stave.notation.engrave.PagedScore
import com.stave.notation.engrave.StaffLayout
import com.stave.notation.engrave.SvgExport
import com.stave.notation.engrave.TextFace
import com.stave.notation.engrave.smufl.Glyph
import com.stave.notation.io.Midi
import com.stave.notation.io.MusicXmlExport
import com.stave.notation.model.Part
import com.stave.notation.model.Score
import com.stave.notation.model.mixOf
import com.stave.notation.playback.Interpreter
import com.stave.notation.playback.PlayOptions
import com.stave.notation.playback.Schedule
import com.stave.notation.playback.Strip
import com.stave.notation.playback.WavWriter
import com.stave.notation.render.SystemPainter
import com.stave.notation.synth.NativeSynth
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.coroutineContext

/** What a composed score can be saved as. */
enum class ExportFormat(val label: String, val detail: String, val extension: String) {
    PDF("PDF", "Pages for printing or reading anywhere.", "pdf"),
    PNG("Images (PNG)", "One picture per page.", "png"),
    SVG("SVG", "One drawing per page, sharp at any size.", "svg"),
    MUSICXML("MusicXML", "Opens in MuseScore, Sibelius, Finale, Dorico and others.", "musicxml"),
    MXL("Compressed MusicXML", "The same, zipped (.mxl).", "mxl"),
    MIDI("MIDI", "The notes as played, for a DAW or keyboard.", "mid"),
    WAV("Audio (WAV)", "A recording, uncompressed.", "wav"),
    M4A("Audio (M4A)", "A recording, small.", "m4a"),
    ;

    /** Pictures and recordings can be of one part; MusicXML and MIDI too. */
    val audio: Boolean get() = this == WAV || this == M4A
}

/**
 * Makes files from a composed score: pages (PDF, PNG, SVG) as laid out in page view, MusicXML,
 * MIDI, and audio rendered through the same synth as playback. Files land in cache/share for the
 * share sheet (or for adding to the library).
 */
@Singleton
class NotationExports @Inject constructor(@ApplicationContext private val context: Context) {
    /** [onProgress] gets 0..1. A [part] exports that part on its own. */
    suspend fun export(score: Score, title: String, format: ExportFormat, part: Part? = null, onProgress: (Float) -> Unit = {}): List<File> = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "share").apply { deleteRecursively(); mkdirs() }
        val base = AnnotatedPdfExporter.fileName(title.ifBlank { "Score" }) + (part?.let { " - ${AnnotatedPdfExporter.fileName(it.name)}" } ?: "")
        val only = part?.let { p -> score.copy(parts = listOf(p)) } ?: score
        val files = when (format) {
            ExportFormat.PDF -> listOf(pdf(score, part, File(dir, "$base.pdf"), onProgress))
            ExportFormat.PNG -> png(score, part, dir, base, onProgress)
            ExportFormat.SVG -> svg(score, part, dir, base, onProgress)
            ExportFormat.MUSICXML -> listOf(File(dir, "$base.musicxml").apply { writeText(MusicXmlExport.write(only)) })
            ExportFormat.MXL -> listOf(File(dir, "$base.mxl").apply { writeBytes(MusicXmlExport.writeMxl(only)) })
            ExportFormat.MIDI -> listOf(File(dir, "$base.mid").apply { writeBytes(Midi.write(only)) })
            ExportFormat.WAV -> listOf(File(dir, "$base.wav").also { f -> WavWriter(f, RATE).use { w -> render(only, onProgress) { buf, n -> w.write(buf, n) } } })
            ExportFormat.M4A -> listOf(File(dir, "$base.m4a").also { f -> m4a(only, f, onProgress) })
        }
        onProgress(1f)
        files
    }

    // ------------------------------------------------------------------ pages

    private fun pages(score: Score, part: Part?): PagedScore {
        val engraver = StaffLayout(LayoutStyle(quarterSpace = 3.0 * score.style.spacing))
        return PageLayout(engraver).layout(score, part)
    }

    private fun spaceMm(score: Score, part: Part?): Double =
        (part?.let { score.partLayouts[it.id.value.toString()]?.style } ?: score.style).staffSpaceMm

    private suspend fun pdf(score: Score, part: Part?, file: File, onProgress: (Float) -> Unit): File {
        val paged = pages(score, part)
        val painter = SystemPainter(context)
        // PDF units are points (1/72 inch).
        val space = (spaceMm(score, part) / 25.4 * 72).toFloat()
        val doc = PdfDocument()
        try {
            paged.pages.forEachIndexed { i, page ->
                coroutineContext.ensureActive()
                val info = PdfDocument.PageInfo.Builder((page.width * space).toInt(), (page.height * space).toInt(), i + 1).create()
                val p = doc.startPage(info)
                painter.paintPage(p.canvas, page, 0f, 0f, space, INK, PAPER, printed = true)
                doc.finishPage(p)
                onProgress((i + 1f) / paged.pages.size)
            }
            file.outputStream().use { doc.writeTo(it) }
        } finally { doc.close() }
        return file
    }

    private suspend fun png(score: Score, part: Part?, dir: File, base: String, onProgress: (Float) -> Unit): List<File> {
        val paged = pages(score, part)
        val painter = SystemPainter(context)
        val space = (spaceMm(score, part) / 25.4 * PNG_DPI).toFloat()
        return paged.pages.mapIndexed { i, page ->
            coroutineContext.ensureActive()
            val bmp = Bitmap.createBitmap((page.width * space).toInt(), (page.height * space).toInt(), Bitmap.Config.ARGB_8888)
            try {
                painter.paintPage(android.graphics.Canvas(bmp), page, 0f, 0f, space, INK, PAPER, printed = true)
                val f = File(dir, if (paged.pages.size == 1) "$base.png" else "$base - page ${i + 1}.png")
                f.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                onProgress((i + 1f) / paged.pages.size)
                f
            } finally { bmp.recycle() }
        }
    }

    private suspend fun svg(score: Score, part: Part?, dir: File, base: String, onProgress: (Float) -> Unit): List<File> {
        val paged = pages(score, part)
        val outlines = AndroidOutlines(context)
        return paged.pages.mapIndexed { i, page ->
            coroutineContext.ensureActive()
            val f = File(dir, if (paged.pages.size == 1) "$base.svg" else "$base - page ${i + 1}.svg")
            f.writeText(SvgExport.page(page, spaceMm(score, part), outlines))
            onProgress((i + 1f) / paged.pages.size)
            f
        }
    }

    // ------------------------------------------------------------------ audio

    /** Plays the score into [sink] a block at a time, as fast as the phone can, with a second or two of ring at the end. */
    private suspend fun render(score: Score, onProgress: (Float) -> Unit, sink: (FloatArray, Int) -> Unit) {
        val synth = NativeSynth.offline(context.assets, RATE) ?: throw IllegalStateException("The sounds couldn't be loaded.")
        try {
            val perf = Interpreter.perform(score)
            if (!synth.prepare(perf.sounds.filter { !it.percussion }.map { it.program }.toSet(), perf.sounds.any { it.percussion })) {
                throw IllegalStateException("The sounds couldn't be loaded.")
            }
            val schedule = Schedule(perf, RATE, PlayOptions(mixer = score.parts.map { p -> score.mixOf(p).let { Strip(it.volume, it.pan, it.mute, it.solo) } }))
            synth.now(schedule.setup())
            val end = (schedule.endFrame ?: 0L) + RATE * 2L
            val buf = FloatArray(BLOCK * 2)
            var f = 0L
            while (f < end) {
                coroutineContext.ensureActive()
                val n = minOf(BLOCK.toLong(), end - f).toInt()
                synth.play(schedule.between(f, f + n), 0)
                synth.render(buf, n)
                sink(buf, n)
                f += n
                if (f % (RATE * 2) < BLOCK) onProgress(f.toFloat() / end)
            }
        } finally { synth.release() }
    }

    /** AAC in an MPEG-4 file, through the phone's encoder. */
    private suspend fun m4a(score: Score, file: File, onProgress: (Float) -> Unit) {
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, RATE, 2).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 192_000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, BLOCK * 4 * 2)
        }
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
        val muxer = MediaMuxer(file.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var track = -1
        var framesIn = 0L
        val info = MediaCodec.BufferInfo()
        fun drain(final: Boolean) {
            while (true) {
                val i = codec.dequeueOutputBuffer(info, if (final) 10_000 else 0)
                when {
                    i == MediaCodec.INFO_TRY_AGAIN_LATER -> if (!final) return
                    i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> { track = muxer.addTrack(codec.outputFormat); muxer.start() }
                    i >= 0 -> {
                        val out = codec.getOutputBuffer(i)!!
                        if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                        if (info.size > 0 && track >= 0) muxer.writeSampleData(track, out, info)
                        codec.releaseOutputBuffer(i, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                    }
                }
            }
        }
        fun feed(pcm: ByteBuffer, frames: Int, last: Boolean) {
            while (true) {
                val i = codec.dequeueInputBuffer(10_000)
                if (i < 0) { drain(false); continue }
                val input = codec.getInputBuffer(i)!!
                input.clear()
                input.put(pcm)
                codec.queueInputBuffer(i, 0, frames * 4, framesIn * 1_000_000L / RATE, if (last) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                framesIn += frames
                drain(false)
                return
            }
        }
        try {
            val pcm = ByteBuffer.allocateDirect(BLOCK * 4).order(ByteOrder.LITTLE_ENDIAN)
            render(score, onProgress) { buf, n ->
                pcm.clear()
                for (k in 0 until n * 2) pcm.putShort((buf[k].coerceIn(-1f, 1f) * 32767f).toInt().toShort())
                pcm.flip()
                feed(pcm, n, false)
            }
            pcm.clear(); pcm.flip()
            feed(pcm, 0, true)
            drain(true)
        } finally {
            runCatching { codec.stop() }; codec.release()
            runCatching { if (track >= 0) muxer.stop() }; muxer.release()
        }
    }

    private companion object {
        const val INK = 0xFF000000.toInt()
        const val PAPER = 0xFFFFFFFF.toInt()
        const val PNG_DPI = 300.0
        const val RATE = 44_100
        const val BLOCK = 1024
    }
}

/**
 * Glyph and word outlines for SVG, from the same fonts the screen uses. Android can't list a
 * path's curves before API 34, so outlines are traced finely into straight segments.
 */
private class AndroidOutlines(context: Context) : SvgExport.Outlines {
    private val music: Typeface = ResourcesCompat.getFont(context, R.font.bravura) ?: Typeface.DEFAULT
    private val faces = mapOf(
        TextFace.MUSIC to music,
        TextFace.PLAIN to (ResourcesCompat.getFont(context, R.font.ibmplexmono_regular) ?: Typeface.MONOSPACE),
        TextFace.PLAIN_BOLD to (ResourcesCompat.getFont(context, R.font.ibmplexmono_semibold) ?: Typeface.MONOSPACE),
        TextFace.PLAIN_ITALIC to (ResourcesCompat.getFont(context, R.font.ibmplexmono_italic) ?: Typeface.MONOSPACE),
    )
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    /** Traced at 100 units per staff space, written in spaces. */
    private fun trace(text: String, typeface: Typeface, emSpaces: Double): String {
        paint.typeface = typeface
        paint.textSize = (emSpaces * SCALE).toFloat()
        val path = Path()
        paint.getTextPath(text, 0, text.length, 0f, 0f, path)
        val pts = path.approximate(0.2f)
        val sb = StringBuilder()
        var i = 0
        var lastFraction = -1f
        while (i + 2 < pts.size) {
            val f = pts[i]; val x = pts[i + 1] / SCALE; val y = pts[i + 2] / SCALE
            // A repeated fraction marks a jump to a new contour.
            if (sb.isEmpty() || f == lastFraction) sb.append(if (sb.isEmpty()) "M" else "ZM") else sb.append('L')
            sb.append(String.format(Locale.US, "%.3f %.3f", x, y))
            lastFraction = f
            i += 3
        }
        if (sb.isNotEmpty()) sb.append('Z')
        return sb.toString()
    }

    override fun glyph(glyph: Glyph): String = trace(glyph.text, music, 4.0)
    override fun text(text: String, face: TextFace, size: Double): String = trace(text, faces.getValue(face), size)

    private companion object { const val SCALE = 100.0 }
}

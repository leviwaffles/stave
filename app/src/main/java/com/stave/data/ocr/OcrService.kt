package com.stave.data.ocr

import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.stave.data.render.PageRenderer
import com.stave.domain.importing.MetadataGuess
import com.stave.domain.importing.MetadataGuesser
import com.stave.domain.importing.TextLine
import com.stave.domain.model.Page
import kotlinx.coroutines.tasks.await
import javax.inject.Inject
import javax.inject.Singleton

/** On-device text recognition (ML Kit) for suggesting a new score's title and composer. */
@Singleton
class OcrService @Inject constructor(private val renderer: PageRenderer) {
    private val recognizer by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }

    /** Null when nothing useful was found or recognition isn't available on this device. */
    suspend fun suggest(firstPage: Page): MetadataGuess? = runCatching {
        val bmp = renderer.render(firstPage, OCR_WIDTH) ?: return null
        val text = recognizer.process(InputImage.fromBitmap(bmp, 0)).await()
        val lines = text.textBlocks.flatMap { block ->
            block.lines.mapNotNull { line ->
                val box = line.boundingBox ?: return@mapNotNull null
                TextLine(line.text, box.left, box.top, box.right, box.bottom)
            }
        }
        MetadataGuesser.guess(lines, bmp.width, bmp.height).takeIf { it.title != null || it.composer != null }
    }.getOrNull()

    /** All the words on [page], one line per line of text; empty if none. Null if recognition failed. */
    suspend fun readText(page: Page): String? = runCatching {
        val bmp = renderer.render(page, OCR_WIDTH, cache = false) ?: return null
        val text = recognizer.process(InputImage.fromBitmap(bmp, 0)).await()
        bmp.recycle()
        text.textBlocks.flatMap { b -> b.lines.map { it.text.trim() } }.filter { it.length > 1 }.joinToString("\n")
    }.getOrNull()

    companion object {
        const val OCR_WIDTH = 1400
    }
}

package com.stave.ui.reader

import android.Manifest
import android.content.pm.PackageManager
import android.os.SystemClock
import android.util.Size
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.stave.domain.model.Page
import com.stave.domain.reader.FaceGesture
import com.stave.domain.reader.FaceTurnDetector
import com.stave.domain.reader.ReaderView
import com.stave.domain.reader.Turn
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.isActive
import java.util.concurrent.Executors

/**
 * Pages stacked vertically and drifting upward at a steady pace: one page height every
 * [secondsPerPage] seconds while [playing]. Drag to adjust; it carries on from there.
 */
@Composable
fun AutoScrollReader(
    pages: List<Page>,
    env: PageEnv,
    startPage: Int,
    secondsPerPage: Float,
    playing: Boolean,
    onVisiblePage: (Int) -> Unit,
) {
    val list = rememberLazyListState(initialFirstVisibleItemIndex = startPage.coerceIn(0, (pages.size - 1).coerceAtLeast(0)))
    val visible by rememberUpdatedState(onVisiblePage)
    LaunchedEffect(list) {
        snapshotFlow { list.firstVisibleItemIndex }.distinctUntilChanged().collect { visible(it) }
    }
    LaunchedEffect(playing, secondsPerPage) {
        if (!playing) return@LaunchedEffect
        var last = 0L
        var carry = 0f
        while (isActive) {
            withFrameNanos { now ->
                if (last != 0L) {
                    val pageHeight = list.layoutInfo.visibleItemsInfo.firstOrNull()?.size ?: return@withFrameNanos
                    // Sub-pixel steps add up, so slow tempos still move smoothly.
                    carry += pageHeight / secondsPerPage * ((now - last) / 1_000_000_000f)
                    val whole = carry.toInt()
                    if (whole != 0) {
                        list.dispatchRawDelta(whole.toFloat())
                        carry -= whole
                    }
                }
                last = now
            }
        }
    }
    LazyColumn(state = list, modifier = Modifier.fillMaxSize()) {
        itemsIndexed(pages, key = { i, p -> "${p.id}-$i" }) { i, _ ->
            Box(Modifier.fillMaxWidth().aspectRatio(PAGE_ASPECT)) {
                ViewContent(ReaderView.Single(i), pages, env)
            }
        }
    }
}

/**
 * Watches the front camera for a head tilt or wink and turns the page. Runs only while the
 * reader is open and hands-free is on; frames are analysed on the device and never stored.
 */
@Composable
fun HandsFreeTurns(enabled: Boolean, gesture: FaceGesture, sensitivity: Float, onTurn: (Turn) -> Unit, onFace: (Boolean) -> Unit) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current
    val turn by rememberUpdatedState(onTurn)
    val face by rememberUpdatedState(onFace)
    val allowed = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    DisposableEffect(enabled, allowed, gesture, sensitivity, lifecycle) {
        if (!enabled || !allowed) return@DisposableEffect onDispose { }
        val detector = FaceDetection.getClient(
            FaceDetectorOptions.Builder()
                .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
                .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_ALL) // eye-open probabilities
                .setMinFaceSize(0.25f)
                .build(),
        )
        val logic = FaceTurnDetector(gesture, sensitivity)
        val executor = Executors.newSingleThreadExecutor()
        val analysis = ImageAnalysis.Builder()
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setResolutionSelector(
                ResolutionSelector.Builder()
                    .setResolutionStrategy(ResolutionStrategy(Size(640, 480), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER))
                    .build(),
            )
            .build()
        analysis.setAnalyzer(executor) { proxy ->
            @androidx.annotation.OptIn(androidx.camera.core.ExperimentalGetImage::class)
            val media = proxy.image
            if (media == null) {
                proxy.close()
                return@setAnalyzer
            }
            detector.process(InputImage.fromMediaImage(media, proxy.imageInfo.rotationDegrees))
                .addOnSuccessListener { faces ->
                    val f = faces.maxByOrNull { it.boundingBox.width() * it.boundingBox.height() }
                    face(f != null)
                    if (f == null) logic.onNoFace()
                    else logic.onFace(f.headEulerAngleZ, f.leftEyeOpenProbability, f.rightEyeOpenProbability, SystemClock.uptimeMillis())?.let(turn)
                }
                .addOnCompleteListener { proxy.close() }
        }
        var provider: ProcessCameraProvider? = null
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            provider = runCatching { future.get() }.getOrNull()
            runCatching { provider?.bindToLifecycle(lifecycle, CameraSelector.DEFAULT_FRONT_CAMERA, analysis) }
                .onFailure { face(false) }
        }, ContextCompat.getMainExecutor(context))
        onDispose {
            provider?.unbind(analysis)
            analysis.clearAnalyzer()
            executor.shutdown()
            detector.close()
            face(false)
        }
    }
}

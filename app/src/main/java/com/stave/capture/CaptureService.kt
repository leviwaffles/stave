package com.stave.capture

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.stave.MainActivity
import com.stave.R
import com.stave.data.AppRequest
import com.stave.data.AppRequests
import com.stave.data.importer.ImportManager
import com.stave.data.importer.ImportRequest
import com.stave.data.importer.ImportSource
import com.stave.data.settings.AppSettings
import com.stave.data.settings.SettingsStore
import com.stave.data.settings.ThemeMode
import com.stave.domain.capture.CaptureGeometry
import com.stave.domain.capture.Selection
import com.stave.domain.model.Score
import com.stave.domain.model.SourceType
import com.stave.domain.repository.ScoreRepository
import com.stave.ui.theme.StaveTheme
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject
import kotlin.math.hypot

/** Where the capture flow is. */
sealed interface CaptureStage {
    /** Just the floating bubble. */
    data object Bubble : CaptureStage
    /** Screen frozen; drawing a selection. [blank] = the app on screen blocks capture. */
    /** [suggested]: where the music seems to be, to start the selection from (null if none found). */
    data class Selecting(val frame: Bitmap, val blank: Boolean, val suggested: Selection? = null) : CaptureStage
    /** A region was chosen; save it, add it, or retake. */
    data class Confirm(val frame: Bitmap, val crop: Bitmap) : CaptureStage
    /** Choosing which score the capture joins. */
    data class PickScore(val frame: Bitmap, val crop: Bitmap) : CaptureStage
}

/**
 * Screen overlay capture: a foreground service that keeps a MediaProjection open, floats a
 * bubble over other apps, and turns selected regions into score pages.
 */
@AndroidEntryPoint
class CaptureService : LifecycleService(), SavedStateRegistryOwner {
    @Inject lateinit var imports: ImportManager
    @Inject lateinit var requests: AppRequests
    @Inject lateinit var scores: ScoreRepository
    @Inject lateinit var settingsStore: SettingsStore

    private val savedStateController = SavedStateRegistryController.create(this)
    override val savedStateRegistry: SavedStateRegistry get() = savedStateController.savedStateRegistry

    private lateinit var wm: WindowManager
    private var grabber: ScreenGrabber? = null

    private val _stage = MutableStateFlow<CaptureStage>(CaptureStage.Bubble)
    val stage: StateFlow<CaptureStage> = _stage.asStateFlow()
    private val _continuous = MutableStateFlow(false)
    private val _pending = MutableStateFlow(emptyList<File>())
    private val _nearDismiss = MutableStateFlow(false)
    private lateinit var appSettings: StateFlow<AppSettings?>
    private lateinit var library: StateFlow<List<Score>>

    private var bubble: View? = null
    private var bubbleParams: WindowManager.LayoutParams? = null
    private var dismissTarget: View? = null
    private var selection: View? = null

    override fun onCreate() {
        savedStateController.performAttach()
        savedStateController.performRestore(null)
        super.onCreate()
        wm = getSystemService(WindowManager::class.java)
        appSettings = settingsStore.settings.stateIn(lifecycleScope, SharingStarted.Eagerly, null)
        library = scores.observeScores().stateIn(lifecycleScope, SharingStarted.Eagerly, emptyList())
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            ACTION_STOP -> { stopSelf(); return START_NOT_STICKY }
            ACTION_START -> if (grabber == null) start(intent)
        }
        return START_NOT_STICKY // a projection can't be resumed without new consent
    }

    private fun start(intent: Intent) {
        val code = intent.getIntExtra(EXTRA_CODE, 0)
        @Suppress("DEPRECATION")
        val data: Intent = (if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(EXTRA_DATA, Intent::class.java) else intent.getParcelableExtra(EXTRA_DATA))
            ?: run { stopSelf(); return }
        // Android 14+: foreground first (typed mediaProjection), then fetch the projection.
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        val projection = getSystemService(MediaProjectionManager::class.java).getMediaProjection(code, data)
        if (projection == null) { stopSelf(); return }
        grabber = try {
            ScreenGrabber(this, projection) {
                // The user stopped sharing (status bar chip, lock screen, another capture).
                lifecycleScope.launch { stopSelf() }
            }
        } catch (e: Exception) {
            Toast.makeText(this, "Screen capture couldn't start", Toast.LENGTH_SHORT).show()
            stopSelf()
            return
        }
        running.value = true
        showBubble()
        Toast.makeText(this, "Tap the bubble to capture. To turn it off, drag it onto the ✕.", Toast.LENGTH_LONG).show()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        grabber?.resizeIfNeeded()
        bubbleParams?.let { p ->
            val (x, y) = snapTarget(p.x, p.y)
            p.x = x; p.y = y
            bubble?.let { runCatching { wm.updateViewLayout(it, p) } }
        }
    }

    override fun onDestroy() {
        // Pages captured in continuous mode are never thrown away: save them as a score.
        if (_pending.value.isNotEmpty()) {
            imports.start(request(_pending.value))
            Toast.makeText(this, "Saved ${_pending.value.size} captured pages to your library", Toast.LENGTH_SHORT).show()
            _pending.value = emptyList()
        }
        removeAll()
        grabber?.release()
        grabber = null
        running.value = false
        super.onDestroy()
    }

    // ---------------------------------------------------------------- capture flow

    fun capture() {
        lifecycleScope.launch {
            bubble?.visibility = View.INVISIBLE
            // Two frames for the bubble to leave the screen before taking the newest frame.
            delay(160)
            val frame = grabber?.grab()
            if (frame == null) {
                bubble?.visibility = View.VISIBLE
                Toast.makeText(this@CaptureService, "Nothing to capture yet. Try again in a moment.", Toast.LENGTH_SHORT).show()
                return@launch
            }
            val (blank, suggested) = withContext(Dispatchers.Default) {
                val small = Bitmap.createScaledBitmap(frame, frame.width / 8, frame.height / 8, false)
                val px = IntArray(small.width * small.height).also { small.getPixels(it, 0, small.width, 0, 0, small.width, small.height) }
                val blank = CaptureGeometry.looksBlank(px, small.width, small.height)
                // Start the selection around the music, so usually it's just "Capture".
                blank to if (blank) null else com.stave.data.render.MusicCrop.find(frame)
            }
            _stage.value = CaptureStage.Selecting(frame, blank, suggested)
            hideBubble()
            showSelection()
        }
    }

    fun select(s: Selection) {
        val frame = (_stage.value as? CaptureStage.Selecting)?.frame ?: return
        val (x, y, w, h) = CaptureGeometry.pixels(s, frame.width, frame.height).toList()
        _stage.value = CaptureStage.Confirm(frame, Bitmap.createBitmap(frame, x, y, w, h))
    }

    fun retake() {
        _stage.value = CaptureStage.Bubble
        removeSelection()
        showBubble()
        capture()
    }

    fun cancel() {
        _stage.value = CaptureStage.Bubble
        removeSelection()
        showBubble()
    }

    /** Ends screen capture entirely. Pages collected so far are saved as a score (see onDestroy). */
    fun stopCapturing() {
        removeSelection()
        stopSelf()
    }

    fun setContinuous(on: Boolean) { _continuous.value = on }

    /** Continuous mode: keep this page and go back to the bubble for the next one. */
    fun addPage() = lifecycleScope.launch {
        val crop = currentCrop() ?: return@launch
        val file = writePage(crop, _pending.value.size + 1)
        _pending.value = _pending.value + file
        updateNotification()
        cancel()
    }

    /** Saves the pending pages plus this one as a new score, then opens it for review in Stave. */
    fun saveAsNew() = lifecycleScope.launch {
        val crop = currentCrop() ?: return@launch
        val pages = _pending.value + writePage(crop, _pending.value.size + 1)
        _pending.value = emptyList()
        updateNotification()
        val batch = imports.start(request(pages))
        cancel()
        requests.post(AppRequest.OpenImport(batch.toString()))
        // Allowed from the background because Stave holds the overlay permission.
        startActivity(Intent(this@CaptureService, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    fun pickScore() {
        val s = _stage.value as? CaptureStage.Confirm ?: return
        _stage.value = CaptureStage.PickScore(s.frame, s.crop)
    }

    fun backToConfirm() {
        val s = _stage.value as? CaptureStage.PickScore ?: return
        _stage.value = CaptureStage.Confirm(s.frame, s.crop)
    }

    /** Adds the pending pages plus this one to the end of an existing score. */
    fun addTo(score: Score) = lifecycleScope.launch {
        val crop = currentCrop() ?: return@launch
        val pages = _pending.value + writePage(crop, _pending.value.size + 1)
        _pending.value = emptyList()
        updateNotification()
        imports.start(request(pages, mergeInto = score.id))
        Toast.makeText(this@CaptureService, "Adding ${if (pages.size == 1) "1 page" else "${pages.size} pages"} to ${score.title}", Toast.LENGTH_SHORT).show()
        cancel()
    }

    private fun currentCrop(): Bitmap? = when (val s = _stage.value) {
        is CaptureStage.Confirm -> s.crop
        is CaptureStage.PickScore -> s.crop
        else -> null
    }

    private fun request(pages: List<File>, mergeInto: Long? = null) = ImportRequest(
        sources = pages.map { ImportSource(Uri.fromFile(it).toString()) },
        combine = true,
        sourceType = SourceType.OVERLAY,
        mergeInto = mergeInto,
        deleteSourcesAfter = true,
    )

    private suspend fun writePage(bitmap: Bitmap, n: Int): File = withContext(Dispatchers.IO) {
        val dir = File(cacheDir, "capture").apply { mkdirs() }
        val stamp = SimpleDateFormat("d MMM yyyy, HH.mm", Locale.getDefault()).format(Date())
        // The first page's name becomes the score's working title.
        val name = if (n == 1) "Screen capture $stamp.png" else "Screen capture $stamp p$n.png"
        val file = File(dir, name).let { if (it.exists()) File(dir, "${it.nameWithoutExtension}-${System.nanoTime()}.png") else it }
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        file
    }

    // ---------------------------------------------------------------- windows

    private fun overlayType() = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY

    private fun composeView(content: @Composable () -> Unit) = ComposeView(this).apply {
        setViewTreeLifecycleOwner(this@CaptureService)
        setViewTreeSavedStateRegistryOwner(this@CaptureService)
        setContent { OverlayTheme(content) }
    }

    @Composable
    private fun OverlayTheme(content: @Composable () -> Unit) {
        val s by appSettings.collectAsStateWithLifecycle()
        val dark = when (s?.themeMode) {
            ThemeMode.DARK -> true
            ThemeMode.LIGHT -> false
            else -> (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        }
        StaveTheme(darkTheme = dark, accent = s?.let { Color(it.accentArgb) } ?: com.stave.ui.theme.StavePalette.DefaultAccent, content = content)
    }

    private val bubbleSize get() = (BUBBLE_DP * resources.displayMetrics.density).toInt()
    private val edgeMargin get() = (8 * resources.displayMetrics.density).toInt()

    private fun screenBounds(): Pair<Int, Int> =
        if (Build.VERSION.SDK_INT >= 30) wm.currentWindowMetrics.bounds.let { it.width() to it.height() }
        else resources.displayMetrics.let { it.widthPixels to it.heightPixels }

    private fun snapTarget(x: Int, y: Int): Pair<Int, Int> {
        val (w, h) = screenBounds()
        return CaptureGeometry.snap(x, y, bubbleSize, w, h, edgeMargin)
    }

    private fun showBubble() {
        bubble?.let { it.visibility = View.VISIBLE; return }
        val (w, h) = screenBounds()
        val params = WindowManager.LayoutParams(
            bubbleSize, bubbleSize, overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = w - bubbleSize - edgeMargin
            y = h / 3
        }
        bubbleParams = params
        val view = composeView {
            val pending by _pending.collectAsStateWithLifecycle()
            CaptureBubble(
                pageCount = pending.size,
                host = object : BubbleHost {
                    override fun position() = params.x to params.y
                    override fun moveTo(x: Int, y: Int) {
                        params.x = x; params.y = y
                        bubble?.let { runCatching { wm.updateViewLayout(it, params) } }
                        checkNearDismiss()
                    }
                    override fun dragStarted() = showDismissTarget()
                    override fun dragEnded(): Pair<Int, Int>? {
                        val dismiss = _nearDismiss.value
                        removeDismissTarget()
                        if (dismiss) { stopSelf(); return null }
                        return snapTarget(params.x, params.y)
                    }
                    override fun tap() = capture()
                },
            )
        }
        bubble = view
        wm.addView(view, params)
    }

    private fun checkNearDismiss() {
        val p = bubbleParams ?: return
        val (w, h) = screenBounds()
        val cx = p.x + bubbleSize / 2f
        val cy = p.y + bubbleSize / 2f
        val tx = w / 2f
        val ty = h - DISMISS_FROM_BOTTOM_DP * resources.displayMetrics.density
        _nearDismiss.value = hypot(cx - tx, cy - ty) < 72 * resources.displayMetrics.density
    }

    private fun showDismissTarget() {
        if (dismissTarget != null) return
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT, overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.BOTTOM }
        val view = composeView {
            val near by _nearDismiss.collectAsStateWithLifecycle()
            DismissTarget(near)
        }
        dismissTarget = view
        wm.addView(view, params)
        // Keep the bubble above the target.
        bubble?.let { b -> bubbleParams?.let { runCatching { wm.removeView(b); wm.addView(b, it) } } }
    }

    private fun removeDismissTarget() {
        dismissTarget?.let { runCatching { wm.removeView(it) } }
        dismissTarget = null
        _nearDismiss.value = false
    }

    private fun hideBubble() { bubble?.visibility = View.GONE }

    private fun showSelection() {
        if (selection != null) return
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT, overlayType(),
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            if (Build.VERSION.SDK_INT >= 28) layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            if (Build.VERSION.SDK_INT >= 30) setFitInsetsTypes(0)
        }
        // A plain frame around the ComposeView so the Back key cancels, as in any screen.
        val frame = object : FrameLayout(this) {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                if (event.keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
                    when (_stage.value) {
                        is CaptureStage.PickScore -> backToConfirm()
                        else -> cancel()
                    }
                    return true
                }
                return super.dispatchKeyEvent(event)
            }
        }
        // Compose finds its lifecycle from the window's root view, which is this frame, not the ComposeView inside it.
        frame.setViewTreeLifecycleOwner(this)
        frame.setViewTreeSavedStateRegistryOwner(this)
        frame.addView(composeView {
            val stage by stage.collectAsStateWithLifecycle()
            val continuous by _continuous.collectAsStateWithLifecycle()
            val pending by _pending.collectAsStateWithLifecycle()
            val scores by library.collectAsStateWithLifecycle()
            CaptureOverlay(
                stage = stage,
                continuous = continuous,
                pendingCount = pending.size,
                scores = scores,
                actions = object : CaptureActions {
                    override fun select(s: Selection) = this@CaptureService.select(s)
                    override fun cancel() = this@CaptureService.cancel()
                    override fun stop() = this@CaptureService.stopCapturing()
                    override fun retake() = this@CaptureService.retake()
                    override fun setContinuous(on: Boolean) = this@CaptureService.setContinuous(on)
                    override fun addPage() { this@CaptureService.addPage() }
                    override fun saveAsNew() { this@CaptureService.saveAsNew() }
                    override fun pickScore() = this@CaptureService.pickScore()
                    override fun backToConfirm() = this@CaptureService.backToConfirm()
                    override fun addTo(score: Score) { this@CaptureService.addTo(score) }
                },
            )
        })
        selection = frame
        wm.addView(frame, params)
        frame.requestFocus()
    }

    private fun removeSelection() {
        selection?.let { runCatching { wm.removeView(it) } }
        selection = null
    }

    private fun removeAll() {
        removeSelection()
        removeDismissTarget()
        bubble?.let { runCatching { wm.removeView(it) } }
        bubble = null
    }

    // ---------------------------------------------------------------- notification

    private fun notification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.capture_channel), NotificationManager.IMPORTANCE_LOW))
        }
        val stop = PendingIntent.getService(this, 1, Intent(this, CaptureService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        val open = PendingIntent.getActivity(this, 2, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val pending = _pending.value.size
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_capture)
            .setContentTitle("Screen capture is on")
            .setContentText(
                if (pending > 0) "$pending ${if (pending == 1) "page" else "pages"} captured. Tap the bubble for the next."
                else "Tap the bubble to capture music. Drag it onto the ✕ to turn it off.",
            )
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(0, "Stop screen capture", stop)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    private fun updateNotification() {
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification())
    }

    companion object {
        private const val ACTION_START = "com.stave.capture.START"
        private const val ACTION_STOP = "com.stave.capture.STOP"
        private const val EXTRA_CODE = "code"
        private const val EXTRA_DATA = "data"
        private const val CHANNEL = "capture"
        private const val NOTIFICATION_ID = 4102
        const val BUBBLE_DP = 56
        const val DISMISS_FROM_BOTTOM_DP = 96

        /** Whether a capture session is running; the tile and setup screen show it. */
        val running = MutableStateFlow(false)

        fun start(context: Context, resultCode: Int, data: Intent) {
            val intent = Intent(context, CaptureService::class.java).setAction(ACTION_START)
                .putExtra(EXTRA_CODE, resultCode).putExtra(EXTRA_DATA, data)
            context.startForegroundService(intent)
        }

        fun stop(context: Context) {
            context.startService(Intent(context, CaptureService::class.java).setAction(ACTION_STOP))
        }
    }
}

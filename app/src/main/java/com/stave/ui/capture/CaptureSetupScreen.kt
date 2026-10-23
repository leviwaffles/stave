package com.stave.ui.capture

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.stave.capture.CaptureService
import com.stave.capture.CaptureStartActivity
import com.stave.ui.components.SubtleText
import com.stave.ui.theme.StaveTheme

/**
 * Explains, step by step, what screen capture needs and why, with a button for each
 * permission. Re-checks everything when you come back from Android's settings.
 */
@Composable
fun CaptureSetupScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    // Bumped on resume so the permission checks below run again.
    var tick by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        tick++
        onPauseOrDispose { }
    }
    val overlay = remember(tick) { Settings.canDrawOverlays(context) }
    val notifications = remember(tick) { notificationsAllowed(context) }
    val running by CaptureService.running.collectAsStateWithLifecycle()
    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { tick++ }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(start = 4.dp, top = 8.dp, end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back") }
            Text("Screen capture", style = MaterialTheme.typography.headlineSmall)
        }
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(
                "Capture sheet music shown in any app: a browser, a PDF viewer, even a paused video. " +
                    "A small bubble floats over the other app. Tap it, drag a box around the music, and it becomes a score.",
                style = MaterialTheme.typography.bodyMedium,
            )

            Step(
                number = 1,
                title = "Show the bubble over other apps",
                body = "Android calls this \"Display over other apps\". Stave uses it only for the capture bubble and the selection screen.",
                done = overlay,
                action = "Open settings",
                onAction = {
                    context.startActivity(
                        Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    )
                },
                hint = "Find Stave in the list and switch it on, then come back.",
            )
            Step(
                number = 2,
                title = "Notifications (recommended)",
                body = "While capture is on, a notification shows it and has a Stop button.",
                done = notifications,
                action = "Allow",
                onAction = { if (Build.VERSION.SDK_INT >= 33) askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS) },
            )
            Step(
                number = 3,
                title = "Allow screen capture each time",
                body = "Android asks before every capture session and shows a sharing chip in the status bar while it's on. " +
                    "Stave keeps only what you select, never a recording.",
                done = running,
                action = null,
                onAction = {},
            )

            Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerLow) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Tips", style = MaterialTheme.typography.titleSmall)
                    Text("• Drag the bubble anywhere; it settles at the nearest edge.", style = SubtleText)
                    Text("• Drop it on the ✕ at the bottom to stop.", style = SubtleText)
                    Text("• Turn on Continuous to collect several pages into one score, great for scrolling music.", style = SubtleText)
                    Text("• Add the Stave tile to Quick Settings to start capture from anywhere.", style = SubtleText)
                }
            }
        }
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(20.dp)) {
            if (running) {
                OutlinedButton(onClick = { CaptureService.stop(context) }, shape = MaterialTheme.shapes.small, modifier = Modifier.fillMaxWidth()) {
                    Text("Stop screen capture")
                }
            } else {
                Button(
                    onClick = { context.startActivity(CaptureStartActivity.intent(context)) },
                    enabled = overlay,
                    shape = MaterialTheme.shapes.small,
                    colors = ButtonDefaults.buttonColors(containerColor = StaveTheme.colors.accent, contentColor = StaveTheme.colors.onAccent),
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(if (overlay) "Start screen capture" else "Finish step 1 to start") }
            }
        }
    }
}

@Composable
private fun Step(number: Int, title: String, body: String, done: Boolean, action: String?, onAction: () -> Unit, hint: String? = null) {
    val accent = StaveTheme.colors.accent
    Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerLow, shadowElevation = 1.dp) {
        Row(Modifier.fillMaxWidth().padding(16.dp).semantics { stateDescription = if (done) "Done" else "Not done" }) {
            Box(
                Modifier.size(28.dp).background(if (done) accent else MaterialTheme.colorScheme.surfaceContainerHigh, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                if (done) Icon(Icons.Outlined.Check, null, tint = StaveTheme.colors.onAccent, modifier = Modifier.size(16.dp))
                else Text("$number", style = MaterialTheme.typography.labelLarge)
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(2.dp))
                Text(body, style = SubtleText)
                if (!done && hint != null) {
                    Spacer(Modifier.height(4.dp))
                    Text(hint, style = SubtleText.copy(color = accent))
                }
                if (!done && action != null) {
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(onClick = onAction, shape = MaterialTheme.shapes.small) { Text(action) }
                }
            }
        }
    }
}

private fun notificationsAllowed(context: Context): Boolean =
    Build.VERSION.SDK_INT < 33 ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

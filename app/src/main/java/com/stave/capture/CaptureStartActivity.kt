package com.stave.capture

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import com.stave.MainActivity
import com.stave.data.AppRequest
import com.stave.data.AppRequests
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * Invisible step between "start capture" (the app, the Quick Settings tile) and the service:
 * asks Android for screen-capture consent, which on Android 14+ is needed for every session.
 * Without the overlay permission it sends you to the setup screen instead.
 */
@AndroidEntryPoint
class CaptureStartActivity : ComponentActivity() {
    @Inject lateinit var requests: AppRequests

    private val consent = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            CaptureService.start(this, result.resultCode, data)
        } else {
            Toast.makeText(this, "Screen capture wasn't started", Toast.LENGTH_SHORT).show()
        }
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) return // consent dialog already showing after a config change
        when {
            CaptureService.running.value -> finish()
            !Settings.canDrawOverlays(this) -> {
                requests.post(AppRequest.OpenCaptureSetup)
                startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                finish()
            }
            else -> consent.launch(getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent())
        }
    }

    companion object {
        fun intent(context: Context) = Intent(context, CaptureStartActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
    }
}

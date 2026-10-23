package com.stave.data.importer

import kotlinx.coroutines.flow.first
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.stave.R
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

sealed interface ImportStatus {
    data class Running(val done: Int, val total: Int, val current: String) : ImportStatus
    data class Finished(val report: ImportReport) : ImportStatus
    data class Failed(val message: String) : ImportStatus
}

/**
 * Starts import batches as WorkManager jobs, so a long batch keeps going while you leave the
 * screen. The request and the report travel as small JSON files, since WorkManager's own data
 * payload is limited to 10 KB.
 */
@Singleton
class ImportManager @Inject constructor(@ApplicationContext private val context: Context) {
    private val dir get() = File(context.filesDir, "imports").apply { mkdirs() }
    private val workManager get() = WorkManager.getInstance(context)

    fun start(request: ImportRequest): UUID {
        val id = UUID.randomUUID()
        File(dir, "$id.json").writeText(Json.encodeToString(ImportRequest.serializer(), request))
        val work = OneTimeWorkRequestBuilder<ImportWorker>()
            .setId(id)
            .setInputData(workDataOf(ImportWorker.KEY_ID to id.toString()))
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .addTag(TAG)
            .build()
        workManager.enqueueUniqueWork("import-$id", ExistingWorkPolicy.KEEP, work)
        return id
    }

    fun observe(id: UUID): Flow<ImportStatus?> = workManager.getWorkInfoByIdFlow(id).map { info ->
        when (info?.state) {
            null -> null
            WorkInfo.State.SUCCEEDED -> readReport(id)?.let { ImportStatus.Finished(it) } ?: ImportStatus.Failed("The import finished but its results were lost")
            WorkInfo.State.FAILED, WorkInfo.State.CANCELLED -> ImportStatus.Failed("The import stopped before it finished")
            else -> ImportStatus.Running(
                done = info.progress.getInt(ImportWorker.KEY_DONE, 0),
                total = info.progress.getInt(ImportWorker.KEY_TOTAL, 0),
                current = info.progress.getString(ImportWorker.KEY_CURRENT).orEmpty(),
            )
        }
    }

    internal fun readRequest(id: String): ImportRequest? =
        runCatching { Json.decodeFromString(ImportRequest.serializer(), File(dir, "$id.json").readText()) }.getOrNull()

    internal fun writeReport(id: String, report: ImportReport) {
        File(dir, "$id-report.json").writeText(Json.encodeToString(ImportReport.serializer(), report))
        File(dir, "$id.json").delete()
    }

    private fun readReport(id: UUID): ImportReport? =
        runCatching { Json.decodeFromString(ImportReport.serializer(), File(dir, "$id-report.json").readText()) }.getOrNull()

    companion object {
        const val TAG = "import"
    }
}

@HiltWorker
class ImportWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val importer: ScoreImporter,
    private val manager: ImportManager,
    private val textIndex: com.stave.data.ocr.TextIndex,
    private val settings: com.stave.data.settings.SettingsStore,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val id = inputData.getString(KEY_ID) ?: return@withContext Result.failure()
        val asked = manager.readRequest(id) ?: return@withContext Result.failure()
        // "Crop photos to the music" can be switched off in Settings.
        val request = if (asked.autoCrop && !settings.settings.first().autoCropPhotos) asked.copy(autoCrop = false) else asked
        val report = importer.import(request) { done, total, current ->
            setProgress(workDataOf(KEY_DONE to done, KEY_TOTAL to total, KEY_CURRENT to current))
        }
        manager.writeReport(id, report)
        // Read the new pages' text in the background, for search.
        runCatching { textIndex.schedule() }
        Result.success()
    }

    /** Only used when an expedited job runs as a foreground service (Android 11 and older). */
    override suspend fun getForegroundInfo(): ForegroundInfo {
        val nm = applicationContext.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, applicationContext.getString(R.string.import_channel), NotificationManager.IMPORTANCE_LOW))
        }
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("Importing music")
            .setOngoing(true)
            .setProgress(0, 0, true)
            .build()
        return if (Build.VERSION.SDK_INT >= 29) ForegroundInfo(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else ForegroundInfo(NOTIFICATION_ID, notification)
    }

    companion object {
        const val KEY_ID = "id"
        const val KEY_DONE = "done"
        const val KEY_TOTAL = "total"
        const val KEY_CURRENT = "current"
        private const val CHANNEL = "imports"
        private const val NOTIFICATION_ID = 4101
    }
}

package com.stave.data.settings

import android.content.Context
import androidx.compose.ui.graphics.toArgb
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.stave.domain.library.SortOrder
import com.stave.domain.reader.ReaderPrefs
import com.stave.ui.theme.StavePalette
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

enum class ThemeMode { SYSTEM, LIGHT, DARK }
enum class LibraryLayout { GRID, LIST }
enum class BackupFrequency(val label: String, val days: Int) { OFF("Off", 0), DAILY("Daily", 1), WEEKLY("Weekly", 7) }

data class AppSettings(
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val accentArgb: Int = StavePalette.DefaultAccent.toArgb(),
    val syncLauncherAccent: Boolean = false,
    val libraryLayout: LibraryLayout = LibraryLayout.GRID,
    val librarySort: SortOrder = SortOrder.TITLE,
    val haptics: Boolean = true,
    val reader: ReaderPrefs = ReaderPrefs(),
    /** Tuner and drone reference: A4 in Hz (415–466). */
    val a4: Int = 440,
    val transposition: com.stave.domain.audio.Transposition = com.stave.domain.audio.Transposition.CONCERT,
    /** Automatic backups: a folder the user picked (a document-tree URI), how often, and how many to keep. */
    val backupFolder: String? = null,
    val backupFrequency: BackupFrequency = BackupFrequency.OFF,
    val backupKeep: Int = 5,
    val lastBackupAt: Long = 0,
    /** Why the last automatic backup failed, or empty. */
    val lastBackupError: String = "",
    /** Read the words on pages in the background so search can find them. */
    val readPageText: Boolean = true,
    /** The first-run welcome has been seen (or skipped). */
    val welcomeSeen: Boolean = false,
    /** Gallery photos and shared images are cropped to the music on import. */
    val autoCropPhotos: Boolean = true,
    /** Time with a score open is logged in the practice log. */
    val trackPractice: Boolean = true,
    /** Bumped when page reading improves, so pages read by an older version are read again. */
    val pageTextVersion: Int = 0,
    /** Notes sound briefly as they are entered in the notation editor. */
    val notePreview: Boolean = true,
    /** Composed scores show as pages rather than one long line. */
    val notationPageView: Boolean = false,
)

interface SettingsStore {
    val settings: Flow<AppSettings>
    suspend fun update(transform: (AppSettings) -> AppSettings)
}

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "settings")

@Singleton
class SettingsRepository @Inject constructor(@ApplicationContext context: Context) : SettingsStore {
    private val store = context.dataStore

    private object Keys {
        val theme = stringPreferencesKey("theme_mode")
        val accent = intPreferencesKey("accent_argb")
        val syncLauncher = booleanPreferencesKey("sync_launcher_accent")
        val layout = stringPreferencesKey("library_layout")
        val sort = stringPreferencesKey("library_sort")
        val haptics = booleanPreferencesKey("haptics")
        val turnStyle = stringPreferencesKey("reader_turn_style")
        val spread = stringPreferencesKey("reader_spread")
        val halfPage = booleanPreferencesKey("reader_half_page")
        val tapToTurn = booleanPreferencesKey("reader_tap_to_turn")
        val volumeKeys = booleanPreferencesKey("reader_volume_keys")
        val nextKeys = stringSetPreferencesKey("reader_next_keys")
        val prevKeys = stringSetPreferencesKey("reader_prev_keys")
        val display = stringPreferencesKey("reader_display")
        val handsFree = booleanPreferencesKey("reader_hands_free")
        val faceGesture = stringPreferencesKey("reader_face_gesture")
        val faceSensitivity = floatPreferencesKey("reader_face_sensitivity")
        val a4 = intPreferencesKey("tuner_a4")
        val transposition = stringPreferencesKey("tuner_transposition")
        val backupFolder = stringPreferencesKey("backup_folder")
        val backupFrequency = stringPreferencesKey("backup_frequency")
        val backupKeep = intPreferencesKey("backup_keep")
        val lastBackupAt = longPreferencesKey("backup_last_at")
        val lastBackupError = stringPreferencesKey("backup_last_error")
        val readPageText = booleanPreferencesKey("read_page_text")
        val welcomeSeen = booleanPreferencesKey("welcome_seen")
        val autoCropPhotos = booleanPreferencesKey("auto_crop_photos")
        val trackPractice = booleanPreferencesKey("track_practice")
        val pageTextVersion = intPreferencesKey("page_text_version")
        val notePreview = booleanPreferencesKey("note_preview")
        val notationPageView = booleanPreferencesKey("notation_page_view")
    }

    override val settings: Flow<AppSettings> = store.data.map(::read).distinctUntilChanged()

    override suspend fun update(transform: (AppSettings) -> AppSettings) {
        store.edit { p -> write(p, transform(read(p))) }
    }

    private fun read(p: Preferences): AppSettings {
        val d = AppSettings()
        val r = d.reader
        fun keys(k: Preferences.Key<Set<String>>, default: Set<Int>) = p[k]?.mapNotNull { it.toIntOrNull() }?.toSet() ?: default
        return AppSettings(
            themeMode = p[Keys.theme].toEnum(d.themeMode),
            accentArgb = p[Keys.accent] ?: d.accentArgb,
            syncLauncherAccent = p[Keys.syncLauncher] ?: d.syncLauncherAccent,
            libraryLayout = p[Keys.layout].toEnum(d.libraryLayout),
            librarySort = p[Keys.sort].toEnum(d.librarySort),
            haptics = p[Keys.haptics] ?: d.haptics,
            reader = ReaderPrefs(
                turnStyle = p[Keys.turnStyle].toEnum(r.turnStyle),
                spreadMode = p[Keys.spread].toEnum(r.spreadMode),
                halfPageTurns = p[Keys.halfPage] ?: r.halfPageTurns,
                tapToTurn = p[Keys.tapToTurn] ?: r.tapToTurn,
                volumeKeysTurn = p[Keys.volumeKeys] ?: r.volumeKeysTurn,
                nextKeys = keys(Keys.nextKeys, r.nextKeys),
                prevKeys = keys(Keys.prevKeys, r.prevKeys),
                displayMode = p[Keys.display].toEnum(r.displayMode),
                handsFree = p[Keys.handsFree] ?: r.handsFree,
                faceGesture = p[Keys.faceGesture].toEnum(r.faceGesture),
                faceSensitivity = p[Keys.faceSensitivity] ?: r.faceSensitivity,
            ),
            a4 = (p[Keys.a4] ?: d.a4).coerceIn(415, 466),
            transposition = p[Keys.transposition].toEnum(d.transposition),
            backupFolder = p[Keys.backupFolder]?.takeIf { it.isNotEmpty() },
            backupFrequency = p[Keys.backupFrequency].toEnum(d.backupFrequency),
            backupKeep = (p[Keys.backupKeep] ?: d.backupKeep).coerceIn(1, 30),
            lastBackupAt = p[Keys.lastBackupAt] ?: 0,
            lastBackupError = p[Keys.lastBackupError].orEmpty(),
            readPageText = p[Keys.readPageText] ?: d.readPageText,
            welcomeSeen = p[Keys.welcomeSeen] ?: d.welcomeSeen,
            autoCropPhotos = p[Keys.autoCropPhotos] ?: d.autoCropPhotos,
            trackPractice = p[Keys.trackPractice] ?: d.trackPractice,
            pageTextVersion = p[Keys.pageTextVersion] ?: d.pageTextVersion,
            notePreview = p[Keys.notePreview] ?: d.notePreview,
            notationPageView = p[Keys.notationPageView] ?: d.notationPageView,
        )
    }

    private fun write(p: MutablePreferences, s: AppSettings) {
        p[Keys.theme] = s.themeMode.name
        p[Keys.accent] = s.accentArgb
        p[Keys.syncLauncher] = s.syncLauncherAccent
        p[Keys.layout] = s.libraryLayout.name
        p[Keys.sort] = s.librarySort.name
        p[Keys.haptics] = s.haptics
        val r = s.reader
        p[Keys.turnStyle] = r.turnStyle.name
        p[Keys.spread] = r.spreadMode.name
        p[Keys.halfPage] = r.halfPageTurns
        p[Keys.tapToTurn] = r.tapToTurn
        p[Keys.volumeKeys] = r.volumeKeysTurn
        p[Keys.nextKeys] = r.nextKeys.map { it.toString() }.toSet()
        p[Keys.prevKeys] = r.prevKeys.map { it.toString() }.toSet()
        p[Keys.display] = r.displayMode.name
        p[Keys.handsFree] = r.handsFree
        p[Keys.faceGesture] = r.faceGesture.name
        p[Keys.faceSensitivity] = r.faceSensitivity
        p[Keys.a4] = s.a4
        p[Keys.transposition] = s.transposition.name
        p[Keys.backupFolder] = s.backupFolder.orEmpty()
        p[Keys.backupFrequency] = s.backupFrequency.name
        p[Keys.backupKeep] = s.backupKeep
        p[Keys.lastBackupAt] = s.lastBackupAt
        p[Keys.lastBackupError] = s.lastBackupError
        p[Keys.readPageText] = s.readPageText
        p[Keys.welcomeSeen] = s.welcomeSeen
        p[Keys.autoCropPhotos] = s.autoCropPhotos
        p[Keys.trackPractice] = s.trackPractice
        p[Keys.pageTextVersion] = s.pageTextVersion
        p[Keys.notePreview] = s.notePreview
        p[Keys.notationPageView] = s.notationPageView
    }
}

private inline fun <reified E : Enum<E>> String?.toEnum(default: E): E =
    this?.let { name -> enumValues<E>().firstOrNull { it.name == name } } ?: default


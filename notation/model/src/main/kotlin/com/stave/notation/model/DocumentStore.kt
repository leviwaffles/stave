package com.stave.notation.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** The notation file format's JSON settings: readable, tolerant of fields added later. */
val NotationJson = Json {
    classDiscriminator = "type"
    ignoreUnknownKeys = true
    encodeDefaults = false
}

class NewerFormatException(val version: Int) : Exception("This score was saved by a newer version of Stave (format $version)")

/**
 * Format migrations, one per version step, applied in order when an older file is opened.
 * Version 1 is the first format, so the list starts empty; each later change to the schema
 * adds a step here plus a fixture test.
 */
object Migrations {
    val STEPS: Map<Int, (JsonObject) -> JsonObject> = emptyMap()

    fun migrate(
        doc: JsonObject,
        steps: Map<Int, (JsonObject) -> JsonObject> = STEPS,
        target: Int = NotationDocument.CURRENT_SCHEMA,
    ): JsonObject {
        var version = doc["schemaVersion"]?.jsonPrimitive?.int ?: 1
        if (version > target) throw NewerFormatException(version)
        var current = doc
        while (version < target) {
            val step = steps[version] ?: error("No migration from format $version")
            current = JsonObject(step(current) + ("schemaVersion" to Json.encodeToJsonElement(version + 1)))
            version++
        }
        return current
    }

    fun decode(text: String): NotationDocument {
        val migrated = migrate(NotationJson.parseToJsonElement(text).jsonObject)
        return NotationJson.decodeFromJsonElement(NotationDocument.serializer(), migrated)
    }
}

/** One line of the autosave journal. */
@Serializable
data class JournalEntry(
    val seq: Long,
    /** "do", "undo" or "redo". */
    val op: String,
    val command: Command? = null,
    val key: String? = null,
    val at: Long = 0,
)

/** A saved version the user can roll back to. */
data class Version(val file: File, val savedAt: Long)

/**
 * Keeps a score safe on disk, in its folder:
 *
 * - `score.json`: the last full snapshot (written atomically: temp file, then rename).
 * - `journal.jsonl`: every edit since that snapshot, one line each, appended as it happens.
 *   Opening replays it, so nothing is lost if the app is killed between snapshots.
 * - `history/`: older snapshots kept as versions to roll back to (recent ones all, older ones thinned).
 */
class DocumentStore(val dir: File) {
    private val snapshotFile = File(dir, SNAPSHOT)
    private val journalFile = File(dir, JOURNAL)
    private val historyDir = File(dir, "history")

    @Serializable
    private data class Snapshot(val schemaVersion: Int, val journalSeq: Long, val score: Score)

    /** The opened editor state: the score's undo history rebuilt from the journal, and the next journal number. */
    class Opened(val history: History, val nextSeq: Long, val recovered: Int)

    fun exists() = snapshotFile.exists()

    /** Creates the folder with a first snapshot of [score]. */
    fun create(score: Score) {
        dir.mkdirs()
        writeSnapshot(score, 0)
        journalFile.delete()
    }

    /**
     * Opens the score: the snapshot, then every journal entry after it (a half-written last line,
     * from a crash mid-write, is ignored). [Opened.recovered] says how many edits were replayed.
     */
    fun open(): Opened {
        val (score, seq) = readSnapshot()
        val history = History(score)
        var next = seq + 1
        var replayed = 0
        if (journalFile.exists()) {
            journalFile.readLines().forEach { line ->
                if (line.isBlank()) return@forEach
                val entry = runCatching { NotationJson.decodeFromString(JournalEntry.serializer(), line) }.getOrNull() ?: return@forEach
                if (entry.seq <= seq) return@forEach
                runCatching {
                    when (entry.op) {
                        "do" -> history.execute(entry.command!!, entry.key, entry.at)
                        "undo" -> history.undo()
                        "redo" -> history.redo()
                    }
                }
                next = entry.seq + 1
                replayed++
            }
        }
        return Opened(history, next, replayed)
    }

    /** Appends one edit to the journal and flushes it to the disk. */
    fun append(entry: JournalEntry) {
        dir.mkdirs()
        FileOutputStream(journalFile, true).use { out ->
            out.write((NotationJson.encodeToString(JournalEntry.serializer(), entry) + "\n").toByteArray())
            out.fd.sync()
        }
    }

    /**
     * Writes a full snapshot of [score] (covering the journal up to [seq]) and empties the journal.
     * Every [VERSION_EVERY_MS] the previous snapshot is also kept as a version.
     */
    fun snapshot(score: Score, seq: Long, now: Long = System.currentTimeMillis()) {
        if (snapshotFile.exists()) {
            val newest = versions().firstOrNull()?.savedAt ?: 0
            if (now - newest >= VERSION_EVERY_MS) {
                historyDir.mkdirs()
                snapshotFile.copyTo(File(historyDir, "${stamp(now)}.json"), overwrite = true)
                prune(now)
            }
        }
        writeSnapshot(score, seq)
        journalFile.delete()
    }

    /** Saved versions, newest first. */
    fun versions(): List<Version> = historyDir.listFiles { f -> f.extension == "json" }.orEmpty()
        .mapNotNull { f -> parseStamp(f.nameWithoutExtension)?.let { Version(f, it) } }
        .sortedByDescending { it.savedAt }

    fun readVersion(v: Version): Score = Migrations.decode(v.file.readText()).score

    /** Keeps every version from the last day, one per day for a month, then one per week. */
    private fun prune(now: Long) {
        val keep = HashSet<File>()
        val buckets = HashSet<Long>()
        versions().forEach { v ->
            val age = now - v.savedAt
            val bucket = when {
                age < DAY -> v.savedAt // all
                age < 30 * DAY -> v.savedAt / DAY
                else -> v.savedAt / (7 * DAY) + 1_000_000_000L
            }
            if (buckets.add(bucket)) keep += v.file
        }
        versions().forEach { if (it.file !in keep) it.file.delete() }
    }

    private fun writeSnapshot(score: Score, seq: Long) {
        val tmp = File(dir, "$SNAPSHOT.tmp")
        tmp.writeText(NotationJson.encodeToString(Snapshot.serializer(), Snapshot(NotationDocument.CURRENT_SCHEMA, seq, score)))
        // Replace in one step, so a reader never finds the score missing.
        java.nio.file.Files.move(tmp.toPath(), snapshotFile.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE)
    }

    private fun readSnapshot(): Pair<Score, Long> {
        val text = snapshotFile.readText()
        val migrated = Migrations.migrate(NotationJson.parseToJsonElement(text).jsonObject)
        val seq = migrated["journalSeq"]?.jsonPrimitive?.content?.toLongOrNull() ?: 0
        val score = NotationJson.decodeFromJsonElement(Score.serializer(), migrated["score"]!!)
        return score to seq
    }

    private fun stamp(t: Long) = SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.ROOT).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(t))
    private fun parseStamp(s: String): Long? = runCatching {
        SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.ROOT).apply { timeZone = TimeZone.getTimeZone("UTC") }.parse(s)?.time
    }.getOrNull()

    companion object {
        const val SNAPSHOT = "score.json"
        const val JOURNAL = "journal.jsonl"
        const val VERSION_EVERY_MS = 10 * 60 * 1000L
        private const val DAY = 24 * 60 * 60 * 1000L

        /** Writes a score's document as plain JSON (for sharing and tests). */
        fun encode(score: Score): String = NotationJson.encodeToString(NotationDocument.serializer(), NotationDocument(score = score))
    }
}


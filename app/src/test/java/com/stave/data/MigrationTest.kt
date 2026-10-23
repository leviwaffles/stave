package com.stave.data

import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import android.content.Context
import com.stave.data.db.StaveDatabase
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The library on your phone is version 1. This builds a real version-1 database from the
 * exported schema, then opens it with today's app, which runs the 1 → 2 upgrade, exactly as
 * an installed update does. (Room's MigrationTestHelper trips over Windows paths, hence by hand.)
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MigrationTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun createVersion1(path: String) {
        val schema = context.assets.open("com.stave.data.db.StaveDatabase/1.json").bufferedReader().use { Json.parseToJsonElement(it.readText()) }
        val db = schema.jsonObject.getValue("database").jsonObject
        SQLiteDatabase.openOrCreateDatabase(path, null).use { sql ->
            db.getValue("entities").jsonArray.forEach { e ->
                val table = e.jsonObject.getValue("tableName").jsonPrimitive.content
                sql.execSQL(e.jsonObject.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", table))
                e.jsonObject["indices"]?.jsonArray?.forEach { i ->
                    sql.execSQL(i.jsonObject.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", table))
                }
            }
            db.getValue("setupQueries").jsonArray.forEach { sql.execSQL(it.jsonPrimitive.content) }
            sql.execSQL(
                """INSERT INTO scores (id, title, composer, arranger, instruments, musicalKey, timeSignature, tempoBpm, genre,
                   difficulty, rating, notes, dateAdded, lastOpened, playCount, favorite, sourceType, filePaths, pageCount,
                   thumbnailPath, durationSeconds, fileHash)
                   VALUES (7, 'Clair de Lune', 'Debussy', '', '[]', 'Db', '9/8', NULL, '', 4, 0, '', 1, NULL, 3, 0, 'PDF',
                   '["scores/a/source-01.pdf"]', 5, NULL, NULL, NULL)""",
            )
            sql.version = 1
        }
    }

    @Test fun `version 1 library upgrades to the current version with scores intact`() = runBlocking {
        val file = context.getDatabasePath("upgrade-test.db").apply { parentFile?.mkdirs(); delete() }
        createVersion1(file.path)

        val db = Room.databaseBuilder(context, StaveDatabase::class.java, file.path).allowMainThreadQueries().build()
        try {
            val score = db.scores().get(7)!!.score
            assertEquals("Clair de Lune", score.title)
            assertEquals(3, score.playCount)
            assertEquals(0, score.lastPage) // the new column starts at the first page
            db.links().insert(com.stave.data.db.LinkEntity(scoreId = 7, label = "D.S.", fromPage = 3, fromX = 0.8f, fromY = 0.9f, toPage = 0, toY = 0.2f))
            assertEquals(1, db.links().get(7).size)
            db.annotations().insertLayer(com.stave.data.db.AnnotationLayerEntity(scoreId = 7, name = "Rehearsal", visible = true, position = 0))
            assertEquals(1, db.annotations().getLayers(7).size)
            db.practice().insertSession(com.stave.data.db.PracticeSessionEntity(scoreId = 7, startedAt = 0, seconds = 60, note = ""))
            assertEquals(1, db.practice().observeSessions().first().size)
            // v5: pages carry the words read from them, unread at first.
            db.scores().insertPages(listOf(com.stave.data.db.PageEntity(scoreId = 7, pageOrder = 0, filePath = "scores/a/p.png", pdfPageIndex = null, rotation = 0, cropLeft = 0f, cropTop = 0f, cropRight = 0f, cropBottom = 0f)))
            val page = db.scores().unreadPages(10).single()
            db.scores().setPageText(page.id, "Andante")
            assertTrue(db.scores().unreadPages(10).isEmpty())
            assertEquals(5, db.openHelper.readableDatabase.version)
        } finally {
            db.close()
        }
    }
}

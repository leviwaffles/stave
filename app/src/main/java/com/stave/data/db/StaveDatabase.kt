package com.stave.data.db

import androidx.room.AutoMigration
import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.TypeConverter
import androidx.room.TypeConverters
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

class Converters {
    private val stringList = ListSerializer(String.serializer())

    @TypeConverter
    fun fromList(value: List<String>): String = Json.encodeToString(stringList, value)

    @TypeConverter
    fun toList(value: String): List<String> =
        if (value.isBlank()) emptyList() else runCatching { Json.decodeFromString(stringList, value) }.getOrDefault(emptyList())
}

@Database(
    entities = [
        ScoreEntity::class,
        PageEntity::class,
        TagEntity::class,
        ScoreTagCrossRef::class,
        SetlistEntity::class,
        SetlistItemEntity::class,
        CollectionEntity::class,
        ScoreCollectionCrossRef::class,
        LinkEntity::class,
        AnnotationLayerEntity::class,
        AnnotationEntity::class,
        RecordingEntity::class,
        PracticeSessionEntity::class,
    ],
    version = 5,
    // 1 → 2: scores.lastPage and the links table. Both are additive, so Room writes the SQL.
    // 2 → 3: annotation layers and marks (new tables only).
    // 3 → 4: recordings and practice sessions (new tables only).
    autoMigrations = [AutoMigration(from = 1, to = 2), AutoMigration(from = 2, to = 3), AutoMigration(from = 3, to = 4), AutoMigration(from = 4, to = 5)],
    exportSchema = true,
)
@TypeConverters(Converters::class)
abstract class StaveDatabase : RoomDatabase() {
    abstract fun scores(): ScoreDao
    abstract fun tags(): TagDao
    abstract fun setlists(): SetlistDao
    abstract fun collections(): CollectionDao
    abstract fun links(): LinkDao
    abstract fun annotations(): AnnotationDao
    abstract fun practice(): PracticeDao

    companion object {
        const val NAME = "stave.db"
    }
}

package com.stave.data.repository

import com.stave.data.db.CollectionWithCounts
import com.stave.data.db.PageEntity
import com.stave.data.db.ScoreEntity
import com.stave.data.db.ScoreWithTags
import com.stave.data.db.SetlistWithCount
import com.stave.data.files.FileStore
import com.stave.domain.model.Page
import com.stave.domain.model.PageCrop
import com.stave.domain.model.Score
import com.stave.domain.model.ScoreCollection
import com.stave.domain.model.Setlist

internal fun ScoreWithTags.toDomain(files: FileStore): Score =
    score.toDomain(files, tags.map { it.name }.sortedBy { it.lowercase() })

internal fun ScoreEntity.toDomain(files: FileStore, tags: List<String> = emptyList()) = Score(
    id = id,
    title = title,
    composer = composer,
    arranger = arranger,
    instruments = instruments,
    musicalKey = musicalKey,
    timeSignature = timeSignature,
    tempoBpm = tempoBpm,
    genre = genre,
    difficulty = difficulty,
    tags = tags,
    rating = rating,
    notes = notes,
    dateAdded = dateAdded,
    lastOpened = lastOpened,
    playCount = playCount,
    favorite = favorite,
    sourceType = sourceType,
    filePaths = filePaths.map(files::toAbsolute),
    pageCount = pageCount,
    thumbnailPath = thumbnailPath?.let(files::toAbsolute),
    durationSeconds = durationSeconds,
    fileHash = fileHash,
    lastPage = lastPage,
)

internal fun Score.toEntity(files: FileStore) = ScoreEntity(
    id = id,
    title = title.trim(),
    composer = composer.trim(),
    arranger = arranger.trim(),
    instruments = instruments.map { it.trim() }.filter { it.isNotEmpty() },
    musicalKey = musicalKey.trim(),
    timeSignature = timeSignature.trim(),
    tempoBpm = tempoBpm,
    genre = genre.trim(),
    difficulty = difficulty?.coerceIn(1, 5),
    rating = rating.coerceIn(0, 5),
    notes = notes,
    dateAdded = dateAdded,
    lastOpened = lastOpened,
    playCount = playCount,
    favorite = favorite,
    sourceType = sourceType,
    filePaths = filePaths.map(files::toRelative),
    pageCount = pageCount,
    thumbnailPath = thumbnailPath?.let(files::toRelative),
    durationSeconds = durationSeconds,
    fileHash = fileHash,
    lastPage = lastPage,
)

internal fun PageEntity.toDomain(files: FileStore) = Page(
    id = id,
    scoreId = scoreId,
    order = pageOrder,
    filePath = files.toAbsolute(filePath),
    pdfPageIndex = pdfPageIndex,
    rotation = rotation,
    crop = PageCrop(cropLeft, cropTop, cropRight, cropBottom),
)

internal fun Page.toEntity(files: FileStore, scoreId: Long) = PageEntity(
    id = id,
    scoreId = scoreId,
    pageOrder = order,
    filePath = files.toRelative(filePath),
    pdfPageIndex = pdfPageIndex,
    rotation = rotation,
    cropLeft = crop.left,
    cropTop = crop.top,
    cropRight = crop.right,
    cropBottom = crop.bottom,
)

internal fun SetlistWithCount.toDomain() = Setlist(
    id = setlist.id,
    name = setlist.name,
    notes = setlist.notes,
    dateCreated = setlist.dateCreated,
    dateModified = setlist.dateModified,
    itemCount = itemCount,
)

internal fun CollectionWithCounts.toDomain() = ScoreCollection(
    id = collection.id,
    name = collection.name,
    parentId = collection.parentId,
    dateCreated = collection.dateCreated,
    scoreCount = scoreCount,
    childCount = childCount,
)

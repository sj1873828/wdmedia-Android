package com.example

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "local_folders",
    indices = [
        Index(value = ["parentPath"]),
        Index(value = ["folderName"])
    ]
)
data class LocalFolderEntity(
    @PrimaryKey val folderPath: String,
    val folderName: String,
    val parentPath: String,
    val lastModifiedMs: Long,
    val signature: String,
    val coverPath: String = "",
    val itemCount: Int = 0,
    val audioCount: Int = 0,
    val videoCount: Int = 0,
    val totalSizeBytes: Long = 0L,
    val updatedAtMs: Long = 0L
)

@Entity(
    tableName = "local_media",
    indices = [
        Index(value = ["folderPath"]),
        Index(value = ["mediaType"]),
        Index(value = ["fileName"]),
        Index(value = ["title"]),
        Index(value = ["artist"]),
        Index(value = ["album"])
    ]
)
data class LocalMediaEntity(
    @PrimaryKey val filePath: String,
    val contentUri: String = "",
    val fileName: String,
    val folderPath: String,
    val folderName: String,
    val mediaType: String, // "audio" | "video"
    val title: String,
    val artist: String = "",
    val album: String = "",
    val genre: String = "",
    val year: String = "",
    val durationMs: Long = 0L,
    val trackNumber: Int = 0,
    val mimeType: String = "",
    val sizeBytes: Long = 0L,
    val lastModifiedMs: Long = 0L,
    val signature: String = "",
    val coverPath: String = "",
    val updatedAtMs: Long = 0L
)

@Entity(tableName = "local_sync_state")
data class LocalSyncStateEntity(
    @PrimaryKey val id: Int = 1,
    val lastSyncAtMs: Long = 0L,
    val lastDurationMs: Long = 0L,
    val totalFolders: Int = 0,
    val totalTracks: Int = 0,
    val totalAudio: Int = 0,
    val totalVideo: Int = 0,
    val lastSkippedFolders: Int = 0,
    val lastSkippedTracks: Int = 0,
    val lastUpdatedTracks: Int = 0,
    val lastRemovedTracks: Int = 0
)

data class FolderSignatureProjection(
    val folderPath: String,
    val lastModifiedMs: Long,
    val signature: String,
    val coverPath: String,
    val itemCount: Int,
    val audioCount: Int,
    val videoCount: Int,
    val totalSizeBytes: Long
)

data class MediaSignatureProjection(
    val filePath: String,
    val folderPath: String,
    val sizeBytes: Long,
    val lastModifiedMs: Long,
    val signature: String,
    val coverPath: String
)

data class LocalMediaCounts(
    val totalTracks: Int = 0,
    val totalAudio: Int = 0,
    val totalVideo: Int = 0
)

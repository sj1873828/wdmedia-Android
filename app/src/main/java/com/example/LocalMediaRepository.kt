package com.example

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

class LocalMediaRepository(private val context: Context) {

    private val db: LocalMediaDatabase by lazy { LocalMediaDatabase.getInstance(context) }
    val dao: LocalMediaDao by lazy { db.localMediaDao() }

    val coversDir: File by lazy {
        File(context.filesDir, "local_covers").apply {
            if (!exists()) mkdirs()
        }
    }

    suspend fun getAllFolderSignatureMap(): Map<String, FolderSignatureProjection> {
        return dao.getAllFolderSignatures().associateBy { it.folderPath }
    }

    suspend fun getAllMediaSignatureMap(): Map<String, MediaSignatureProjection> {
        return dao.getAllMediaSignatures().associateBy { it.filePath }
    }

    suspend fun saveFolderBatch(folders: List<LocalFolderEntity>) {
        if (folders.isNotEmpty()) {
            folders.chunked(200).forEach { dao.upsertFolders(it) }
        }
    }

    suspend fun saveMediaBatch(items: List<LocalMediaEntity>) {
        if (items.isNotEmpty()) {
            items.chunked(200).forEach { dao.upsertMedia(it) }
        }
    }

    suspend fun deleteMissingFolders(paths: List<String>) {
        if (paths.isNotEmpty()) {
            paths.chunked(450).forEach { dao.deleteFoldersByPaths(it) }
        }
    }

    suspend fun deleteMissingMedia(paths: List<String>) {
        if (paths.isNotEmpty()) {
            paths.chunked(450).forEach { dao.deleteMediaByPaths(it) }
        }
    }

    suspend fun getSnapshotJson(
        filterType: String = "all",
        folderPath: String = "",
        limit: Int = 80,
        offset: Int = 0
    ): String {
        val safeType = when (filterType.lowercase()) {
            "audio", "video" -> filterType.lowercase()
            else -> "all"
        }
        val safeLimit = limit.coerceIn(1, 500)
        val safeOffset = offset.coerceAtLeast(0)

        val folderCount = dao.getFolderCount()
        val counts = dao.getMediaCounts()
        val syncState = dao.getSyncState()

        val folders = if (folderPath.isBlank()) {
            dao.getFoldersFilteredPaged(safeType, safeLimit, safeOffset)
        } else {
            emptyList()
        }

        val tracks = if (folderPath.isNotBlank()) {
            val allInFolder = dao.getMediaByFolder(folderPath)
            if (safeType == "all") allInFolder else allInFolder.filter { it.mediaType == safeType }
        } else {
            dao.getMediaPaged(safeType, safeLimit, safeOffset)
        }

        return JSONObject().apply {
            put("folderPath", folderPath)
            put("filterType", safeType)
            put("stats", buildStatsJson(folderCount, counts, syncState))
            put("folders", foldersToJsonArray(folders))
            put("tracks", tracksToJsonArray(tracks))
        }.toString()
    }

    suspend fun searchJson(
        query: String,
        filterType: String = "all",
        limit: Int = 120
    ): String {
        val trimmed = query.trim()
        val safeType = when (filterType.lowercase()) {
            "audio", "video" -> filterType.lowercase()
            else -> "all"
        }
        if (trimmed.isEmpty()) {
            return getSnapshotJson(safeType, "", limit, 0)
        }
        val folderCount = dao.getFolderCount()
        val counts = dao.getMediaCounts()
        val syncState = dao.getSyncState()

        val matchingFolders = dao.searchFolders(trimmed, safeType, 40)
        val matchingTracks = dao.searchMedia(trimmed, safeType, limit.coerceIn(1, 300))

        return JSONObject().apply {
            put("query", trimmed)
            put("filterType", safeType)
            put("stats", buildStatsJson(folderCount, counts, syncState))
            put("folders", foldersToJsonArray(matchingFolders))
            put("tracks", tracksToJsonArray(matchingTracks))
        }.toString()
    }

    fun resolveCoverUrl(coverPath: String): String {
        if (coverPath.isBlank()) return ""
        val file = File(coverPath)
        if (!file.exists()) return ""
        // Served instantaneously from persistent app storage via WebViewClient.shouldInterceptRequest
        return if (coverPath.startsWith(coversDir.absolutePath)) {
            "$LOCAL_COVER_ORIGIN${file.name}"
        } else {
            "file://${file.absolutePath}"
        }
    }

    fun folderToJson(f: LocalFolderEntity): JSONObject {
        return JSONObject().apply {
            put("folderPath", f.folderPath)
            put("folderName", f.folderName)
            put("parentPath", f.parentPath)
            put("lastModifiedMs", f.lastModifiedMs)
            put("coverPath", f.coverPath)
            put("coverUrl", resolveCoverUrl(f.coverPath))
            put("itemCount", f.itemCount)
            put("audioCount", f.audioCount)
            put("videoCount", f.videoCount)
            put("totalSizeBytes", f.totalSizeBytes)
        }
    }

    fun trackToJson(m: LocalMediaEntity): JSONObject {
        return JSONObject().apply {
            put("filePath", m.filePath)
            put("contentUri", m.contentUri)
            put("fileName", m.fileName)
            put("folderPath", m.folderPath)
            put("folderName", m.folderName)
            put("mediaType", m.mediaType)
            put("title", m.title)
            put("artist", m.artist)
            put("album", m.album)
            put("genre", m.genre)
            put("year", m.year)
            put("durationMs", m.durationMs)
            put("trackNumber", m.trackNumber)
            put("mimeType", m.mimeType)
            put("sizeBytes", m.sizeBytes)
            put("lastModifiedMs", m.lastModifiedMs)
            put("coverPath", m.coverPath)
            put("coverUrl", resolveCoverUrl(m.coverPath))
        }
    }

    fun foldersToJsonArray(folders: List<LocalFolderEntity>): JSONArray {
        return JSONArray().apply { folders.forEach { put(folderToJson(it)) } }
    }

    fun tracksToJsonArray(tracks: List<LocalMediaEntity>): JSONArray {
        return JSONArray().apply { tracks.forEach { put(trackToJson(it)) } }
    }

    suspend fun buildStatsJson(
        folderCount: Int? = null,
        counts: LocalMediaCounts? = null,
        syncState: LocalSyncStateEntity? = null
    ): JSONObject {
        val fCount = folderCount ?: dao.getFolderCount()
        val mCounts = counts ?: dao.getMediaCounts()
        val state = syncState ?: dao.getSyncState()
        return JSONObject().apply {
            put("totalFolders", fCount)
            put("totalTracks", mCounts.totalTracks)
            put("totalAudio", mCounts.totalAudio)
            put("totalVideo", mCounts.totalVideo)
            put("lastSyncAtMs", state?.lastSyncAtMs ?: 0L)
            put("lastDurationMs", state?.lastDurationMs ?: 0L)
            put("lastSkippedFolders", state?.lastSkippedFolders ?: 0)
            put("lastSkippedTracks", state?.lastSkippedTracks ?: 0)
            put("lastUpdatedTracks", state?.lastUpdatedTracks ?: 0)
            put("lastRemovedTracks", state?.lastRemovedTracks ?: 0)
        }
    }

    companion object {
        const val LOCAL_COVER_ORIGIN = "https://localcover.wdmedia/"
    }
}

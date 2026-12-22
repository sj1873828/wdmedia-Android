package com.example

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.ArrayDeque
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.coroutineContext
import kotlin.math.max
import kotlin.math.roundToInt

data class DiscoveredMediaItem(
    val filePath: String,
    val contentUri: String,
    val fileName: String,
    val folderPath: String,
    val folderName: String,
    val parentPath: String,
    val mediaType: String, // "audio" | "video"
    val sizeBytes: Long,
    val lastModifiedMs: Long,
    val mimeType: String,
    val mediaStoreTitle: String = "",
    val mediaStoreArtist: String = "",
    val mediaStoreAlbum: String = "",
    val mediaStoreDurationMs: Long = 0L
)

object LocalMediaSignature {

    private val AUDIO_EXTS = setOf(
        "mp3", "m4a", "m4b", "aac", "flac", "ogg", "opus", "wav", "wma", "alac", "aiff", "amr"
    )
    private val VIDEO_EXTS = setOf(
        "mp4", "mkv", "avi", "webm", "mov", "m4v", "ts", "m2ts", "mpg", "mpeg", "flv", "wmv", "3gp"
    )
    private val COVER_NAMES = listOf(
        "cover.jpg", "cover.jpeg", "cover.png", "cover.webp",
        "folder.jpg", "folder.jpeg", "folder.png", "folder.webp",
        "poster.jpg", "poster.jpeg", "poster.png", "poster.webp",
        "albumart.jpg", "albumart.jpeg", "front.jpg", "front.png"
    )

    fun classifyMediaType(fileName: String, mimeType: String = ""): String? {
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        if (ext in AUDIO_EXTS) return "audio"
        if (ext in VIDEO_EXTS) return "video"
        val mime = mimeType.lowercase(Locale.ROOT)
        if (mime.startsWith("audio/")) return "audio"
        if (mime.startsWith("video/")) return "video"
        return null
    }

    fun findFolderCoverCandidate(folder: File): File? {
        if (!folder.exists() || !folder.isDirectory) return null
        val files = folder.listFiles() ?: return null
        val byLower = HashMap<String, File>(files.size)
        for (f in files) {
            if (f.isFile && f.length() > 0L) {
                byLower[f.name.lowercase(Locale.ROOT)] = f
            }
        }
        for (candidate in COVER_NAMES) {
            val hit = byLower[candidate]
            if (hit != null) return hit
        }
        return null
    }

    fun computeFolderSignature(
        folderLastModifiedMs: Long,
        items: List<DiscoveredMediaItem>,
        coverCandidate: File?
    ): String {
        val sb = StringBuilder(256)
        sb.append("dir=").append(folderLastModifiedMs).append('\n')
        if (coverCandidate != null) {
            sb.append("cov=")
                .append(coverCandidate.name).append('|')
                .append(coverCandidate.length()).append('|')
                .append(coverCandidate.lastModified()).append('\n')
        }
        val sorted = items.sortedBy { it.fileName }
        for (it in sorted) {
            sb.append(it.fileName).append('|')
                .append(it.mediaType).append('|')
                .append(it.sizeBytes).append('|')
                .append(it.lastModifiedMs).append('\n')
        }
        return sha256Hex(sb.toString().toByteArray(Charsets.UTF_8))
    }

    fun computeTrackSignature(
        file: File?,
        sizeBytes: Long,
        lastModifiedMs: Long,
        fileName: String
    ): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update("$sizeBytes|$lastModifiedMs|$fileName".toByteArray(Charsets.UTF_8))
        if (file != null && file.exists() && file.isFile && file.canRead() && sizeBytes > 0L) {
            try {
                RandomAccessFile(file, "r").use { raf ->
                    val chunkSize = 8192
                    val buf = ByteArray(chunkSize)
                    val headRead = raf.read(buf, 0, minOf(chunkSize, sizeBytes.toInt()))
                    if (headRead > 0) digest.update(buf, 0, headRead)
                    if (sizeBytes > chunkSize) {
                        val tailStart = max(0L, sizeBytes - chunkSize)
                        raf.seek(tailStart)
                        val tailRead = raf.read(buf, 0, chunkSize)
                        if (tailRead > 0) digest.update(buf, 0, tailRead)
                    }
                }
            } catch (_: Exception) {
                // Keep metadata-only digest if scoped storage restricts direct file bytes
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun isFolderIntact(
        existing: FolderSignatureProjection?,
        folderLastModifiedMs: Long,
        newSignature: String,
        existingTracksInDbCount: Int,
        discoveredCount: Int,
        forceFull: Boolean
    ): Boolean {
        if (forceFull || existing == null) return false
        if (existing.lastModifiedMs != folderLastModifiedMs) return false
        if (existing.signature != newSignature) return false
        if (existingTracksInDbCount != discoveredCount || existing.itemCount != discoveredCount) return false
        if (existing.coverPath.isNotBlank() && !File(existing.coverPath).exists()) return false
        return true
    }

    fun isTrackIntact(
        existing: MediaSignatureProjection?,
        sizeBytes: Long,
        lastModifiedMs: Long,
        newSignature: String,
        forceFull: Boolean
    ): Boolean {
        if (forceFull || existing == null) return false
        if (existing.sizeBytes != sizeBytes || existing.lastModifiedMs != lastModifiedMs) return false
        if (existing.signature != newSignature) return false
        if (existing.coverPath.isNotBlank() && !File(existing.coverPath).exists()) return false
        return true
    }

    fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { "%02x".format(it) }
    }
}

class LocalMediaSyncEngine(
    private val context: Context,
    private val repository: LocalMediaRepository
) {
    interface SyncListener {
        fun onProgress(progressJson: String)
        fun onPartialBatch(batchJson: String)
        fun onCompleted(summaryJson: String)
        fun onError(message: String)
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var activeJob: Job? = null
    private val isRunningFlag = AtomicBoolean(false)

    fun isRunning(): Boolean = isRunningFlag.get()

    fun cancelSync() {
        activeJob?.cancel()
        activeJob = null
        isRunningFlag.set(false)
    }

    fun startIncrementalSync(forceFull: Boolean, listener: SyncListener): Boolean {
        if (!isRunningFlag.compareAndSet(false, true)) {
            return false
        }
        activeJob = scope.launch {
            val startedAt = SystemClock.elapsedRealtime()
            val opStart = DiagnosticLogger.logOpStart("LOCAL_INDEX_SYNC", "forceFull=$forceFull")
            try {
                runSyncInternal(forceFull, startedAt, listener)
                DiagnosticLogger.logOpEnd("LOCAL_INDEX_SYNC", opStart, "OK")
            } catch (_: CancellationException) {
                emitProgress(
                    listener = listener,
                    running = false,
                    phase = "Sincronización cancelada",
                    percent = 0,
                    currentFolder = "",
                    processedFolders = 0,
                    totalFolders = 0,
                    processedTracks = 0,
                    skippedFolders = 0,
                    skippedTracks = 0,
                    updatedTracks = 0,
                    removedTracks = 0
                )
            } catch (e: Exception) {
                DiagnosticLogger.logOpError("LOCAL_INDEX_SYNC", opStart, e, "forceFull=$forceFull")
                listener.onError(e.message ?: "Error al sincronizar almacenamiento interno")
            } finally {
                isRunningFlag.set(false)
                activeJob = null
            }
        }
        return true
    }

    private suspend fun runSyncInternal(
        forceFull: Boolean,
        startedAtMs: Long,
        listener: SyncListener
    ) {
        emitProgress(
            listener = listener,
            running = true,
            phase = "Analizando carpetas del almacenamiento interno...",
            percent = 2,
            currentFolder = "",
            processedFolders = 0,
            totalFolders = 0,
            processedTracks = 0,
            skippedFolders = 0,
            skippedTracks = 0,
            updatedTracks = 0,
            removedTracks = 0
        )

        val discoveredMap = discoverInternalMedia()
        coroutineContext.ensureActive()

        val existingFolderSigs = repository.getAllFolderSignatureMap()
        val existingMediaSigs = repository.getAllMediaSignatureMap()
        val existingTrackCountsByFolder = existingMediaSigs.values.groupingBy { it.folderPath }.eachCount()

        val folderEntries = discoveredMap.entries.sortedBy { it.value.firstOrNull()?.folderName?.lowercase(Locale.ROOT) ?: "" }
        val totalFolders = folderEntries.size
        val totalDiscoveredTracks = folderEntries.sumOf { it.value.size }

        var processedFolders = 0
        var processedTracks = 0
        var skippedFolders = 0
        var skippedTracks = 0
        var updatedTracks = 0
        var lastProgressEmitMs = 0L

        val folderUpsertBuffer = ArrayList<LocalFolderEntity>(16)
        val mediaUpsertBuffer = ArrayList<LocalMediaEntity>(32)

        val currentFolderPaths = HashSet<String>(totalFolders)
        val currentTrackPaths = HashSet<String>(totalDiscoveredTracks)

        for ((folderPath, items) in folderEntries) {
            coroutineContext.ensureActive()
            val sample = items.firstOrNull() ?: continue
            val folderFile = File(folderPath)
            val folderExists = folderFile.exists() && folderFile.isDirectory
            val folderMtime = if (folderExists) folderFile.lastModified() else (items.maxOfOrNull { it.lastModifiedMs } ?: 0L)
            val folderCoverCandidate = if (folderExists) LocalMediaSignature.findFolderCoverCandidate(folderFile) else null
            val folderSig = LocalMediaSignature.computeFolderSignature(folderMtime, items, folderCoverCandidate)

            currentFolderPaths.add(folderPath)
            items.forEach { currentTrackPaths.add(it.filePath) }

            val existingFolder = existingFolderSigs[folderPath]
            val existingCountInDb = existingTrackCountsByFolder[folderPath] ?: 0
            val folderUnchanged = LocalMediaSignature.isFolderIntact(
                existing = existingFolder,
                folderLastModifiedMs = folderMtime,
                newSignature = folderSig,
                existingTracksInDbCount = existingCountInDb,
                discoveredCount = items.size,
                forceFull = forceFull
            )

            if (folderUnchanged) {
                skippedFolders++
                skippedTracks += items.size
                processedFolders++
                processedTracks += items.size
            } else {
                val cachedFolderCover = cacheFolderCoverImage(folderCoverCandidate)
                val updatedItemsForFolder = ArrayList<LocalMediaEntity>(items.size)
                var firstExtractedTrackCover = ""

                for (item in items) {
                    coroutineContext.ensureActive()
                    val fileObj = File(item.filePath).takeIf { it.exists() && it.isFile }
                    val trackSig = LocalMediaSignature.computeTrackSignature(
                        file = fileObj,
                        sizeBytes = item.sizeBytes,
                        lastModifiedMs = item.lastModifiedMs,
                        fileName = item.fileName
                    )
                    val existingTrack = existingMediaSigs[item.filePath]
                    if (LocalMediaSignature.isTrackIntact(existingTrack, item.sizeBytes, item.lastModifiedMs, trackSig, forceFull)) {
                        skippedTracks++
                        if (firstExtractedTrackCover.isBlank() && existingTrack != null && existingTrack.coverPath.isNotBlank()) {
                            firstExtractedTrackCover = existingTrack.coverPath
                        }
                    } else {
                        val extracted = extractMetadataAndCover(
                            item = item,
                            fileObj = fileObj,
                            trackSignature = trackSig,
                            fallbackFolderCover = cachedFolderCover
                        )
                        updatedItemsForFolder.add(extracted)
                        updatedTracks++
                        if (firstExtractedTrackCover.isBlank() && extracted.coverPath.isNotBlank()) {
                            firstExtractedTrackCover = extracted.coverPath
                        }
                    }
                    processedTracks++
                }

                val effectiveFolderCover = cachedFolderCover
                    .ifBlank { firstExtractedTrackCover }
                    .ifBlank { existingFolder?.coverPath?.takeIf { File(it).exists() } ?: "" }

                val audioCount = items.count { it.mediaType == "audio" }
                val videoCount = items.size - audioCount
                val totalSize = items.sumOf { it.sizeBytes }
                val folderEntity = LocalFolderEntity(
                    folderPath = folderPath,
                    folderName = sample.folderName,
                    parentPath = sample.parentPath,
                    lastModifiedMs = folderMtime,
                    signature = folderSig,
                    coverPath = effectiveFolderCover,
                    itemCount = items.size,
                    audioCount = audioCount,
                    videoCount = videoCount,
                    totalSizeBytes = totalSize,
                    updatedAtMs = System.currentTimeMillis()
                )
                folderUpsertBuffer.add(folderEntity)
                mediaUpsertBuffer.addAll(updatedItemsForFolder)
                processedFolders++
            }

            val shouldFlushBatch = folderUpsertBuffer.size >= 4 || mediaUpsertBuffer.size >= 24 || processedFolders == totalFolders
            if (shouldFlushBatch && (folderUpsertBuffer.isNotEmpty() || mediaUpsertBuffer.isNotEmpty())) {
                val foldersToFlush = folderUpsertBuffer.toList()
                val tracksToFlush = mediaUpsertBuffer.toList()
                folderUpsertBuffer.clear()
                mediaUpsertBuffer.clear()

                repository.saveFolderBatch(foldersToFlush)
                repository.saveMediaBatch(tracksToFlush)

                emitPartialBatch(
                    listener = listener,
                    folders = foldersToFlush,
                    tracks = tracksToFlush,
                    processedFolders = processedFolders,
                    totalFolders = totalFolders,
                    skippedFolders = skippedFolders,
                    skippedTracks = skippedTracks,
                    updatedTracks = updatedTracks
                )
            }

            val nowMs = SystemClock.elapsedRealtime()
            if (nowMs - lastProgressEmitMs >= 110L || processedFolders == totalFolders) {
                lastProgressEmitMs = nowMs
                val pct = if (totalFolders > 0) {
                    ((processedFolders * 92.0) / totalFolders).roundToInt().coerceIn(5, 95)
                } else {
                    95
                }
                emitProgress(
                    listener = listener,
                    running = true,
                    phase = if (folderUnchanged) "Omitiendo carpeta intacta..." else "Indexando metadatos y carátulas...",
                    percent = pct,
                    currentFolder = sample.folderName,
                    processedFolders = processedFolders,
                    totalFolders = totalFolders,
                    processedTracks = processedTracks,
                    skippedFolders = skippedFolders,
                    skippedTracks = skippedTracks,
                    updatedTracks = updatedTracks,
                    removedTracks = 0
                )
            }
            yield()
        }

        // Remove deleted tracks & folders
        val deletedTrackPaths = existingMediaSigs.keys.filterNot { it in currentTrackPaths }
        val deletedFolderPaths = existingFolderSigs.keys.filterNot { it in currentFolderPaths }
        if (deletedTrackPaths.isNotEmpty()) {
            repository.deleteMissingMedia(deletedTrackPaths)
        }
        if (deletedFolderPaths.isNotEmpty()) {
            repository.deleteMissingFolders(deletedFolderPaths)
        }

        val elapsedMs = SystemClock.elapsedRealtime() - startedAtMs
        val finalCounts = repository.dao.getMediaCounts()
        val finalFolderCount = repository.dao.getFolderCount()
        val syncState = LocalSyncStateEntity(
            id = 1,
            lastSyncAtMs = System.currentTimeMillis(),
            lastDurationMs = elapsedMs,
            totalFolders = finalFolderCount,
            totalTracks = finalCounts.totalTracks,
            totalAudio = finalCounts.totalAudio,
            totalVideo = finalCounts.totalVideo,
            lastSkippedFolders = skippedFolders,
            lastSkippedTracks = skippedTracks,
            lastUpdatedTracks = updatedTracks,
            lastRemovedTracks = deletedTrackPaths.size
        )
        repository.dao.upsertSyncState(syncState)

        emitProgress(
            listener = listener,
            running = false,
            phase = "Sincronización completada",
            percent = 100,
            currentFolder = "",
            processedFolders = totalFolders,
            totalFolders = totalFolders,
            processedTracks = totalDiscoveredTracks,
            skippedFolders = skippedFolders,
            skippedTracks = skippedTracks,
            updatedTracks = updatedTracks,
            removedTracks = deletedTrackPaths.size
        )

        val summary = JSONObject().apply {
            put("durationMs", elapsedMs)
            put("totalFolders", finalFolderCount)
            put("totalTracks", finalCounts.totalTracks)
            put("totalAudio", finalCounts.totalAudio)
            put("totalVideo", finalCounts.totalVideo)
            put("skippedFolders", skippedFolders)
            put("skippedTracks", skippedTracks)
            put("updatedTracks", updatedTracks)
            put("removedTracks", deletedTrackPaths.size)
            put("stats", repository.buildStatsJson(finalFolderCount, finalCounts, syncState))
        }
        listener.onCompleted(summary.toString())
    }

    private suspend fun discoverInternalMedia(): Map<String, MutableList<DiscoveredMediaItem>> {
        val grouped = LinkedHashMap<String, MutableList<DiscoveredMediaItem>>()
        val seenPaths = HashSet<String>()

        // 1) MediaStore pass (Audio & Video) - fills content URIs + system-indexed metadata
        val mediaStoreMetaMap = HashMap<String, DiscoveredMediaItem>()
        queryMediaStore(isVideo = false, outMap = mediaStoreMetaMap)
        queryMediaStore(isVideo = true, outMap = mediaStoreMetaMap)

        // 2) Fast breadth-first filesystem traversal over internal storage
        val rootDir = Environment.getExternalStorageDirectory()
        if (rootDir != null && rootDir.exists() && rootDir.canRead()) {
            val queue = ArrayDeque<File>()
            queue.add(rootDir)
            var visitedDirs = 0

            while (queue.isNotEmpty()) {
                coroutineContext.ensureActive()
                val dir = queue.removeFirst()
                val name = dir.name
                if (dir != rootDir && (name.startsWith(".") || isIgnoredSystemDirectory(dir, rootDir))) {
                    continue
                }
                visitedDirs++
                if (visitedDirs % 25 == 0) yield()

                val children = dir.listFiles() ?: continue
                for (child in children) {
                    if (child.isDirectory) {
                        val cName = child.name
                        if (!cName.startsWith(".") && !isIgnoredSystemDirectory(child, rootDir)) {
                            queue.addLast(child)
                        }
                    } else if (child.isFile) {
                        val fileName = child.name
                        if (fileName.startsWith(".")) continue
                        val fileSize = child.length()
                        if (fileSize <= 0L) continue
                        val mediaType = LocalMediaSignature.classifyMediaType(fileName) ?: continue
                        val absPath = child.absolutePath
                        val msHint = mediaStoreMetaMap[absPath]
                        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
                        val mime = msHint?.mimeType?.takeIf { it.isNotBlank() }
                            ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
                            ?: if (mediaType == "audio") "audio/*" else "video/*"

                        val folderFile = child.parentFile ?: dir
                        val folderPath = folderFile.absolutePath
                        val item = DiscoveredMediaItem(
                            filePath = absPath,
                            contentUri = msHint?.contentUri ?: Uri.fromFile(child).toString(),
                            fileName = fileName,
                            folderPath = folderPath,
                            folderName = folderFile.name.ifBlank { "Almacenamiento Interno" },
                            parentPath = folderFile.parent ?: "",
                            mediaType = mediaType,
                            sizeBytes = fileSize,
                            lastModifiedMs = child.lastModified(),
                            mimeType = mime,
                            mediaStoreTitle = msHint?.mediaStoreTitle ?: "",
                            mediaStoreArtist = msHint?.mediaStoreArtist ?: "",
                            mediaStoreAlbum = msHint?.mediaStoreAlbum ?: "",
                            mediaStoreDurationMs = msHint?.mediaStoreDurationMs ?: 0L
                        )
                        seenPaths.add(absPath)
                        grouped.getOrPut(folderPath) { ArrayList() }.add(item)
                    }
                }
            }
        }

        // 3) Merge any MediaStore items not covered by direct directory traversal (e.g. secondary storage / scoped URIs)
        for ((path, msItem) in mediaStoreMetaMap) {
            if (path !in seenPaths) {
                grouped.getOrPut(msItem.folderPath) { ArrayList() }.add(msItem)
                seenPaths.add(path)
            }
        }

        return grouped
    }

    private fun isIgnoredSystemDirectory(dir: File, rootDir: File): Boolean {
        val rel = dir.absolutePath.removePrefix(rootDir.absolutePath).trimStart('/')
        return rel.equals("Android/data", ignoreCase = true) ||
            rel.equals("Android/obb", ignoreCase = true) ||
            rel.equals("Android/obj", ignoreCase = true) ||
            rel.equals("LOST.DIR", ignoreCase = true) ||
            rel.equals(".Trash", ignoreCase = true)
    }

    private fun queryMediaStore(isVideo: Boolean, outMap: MutableMap<String, DiscoveredMediaItem>) {
        val uri = if (isVideo) {
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        } else {
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        }
        val projection = buildList {
            add(MediaStore.MediaColumns._ID)
            add(MediaStore.MediaColumns.DISPLAY_NAME)
            add(MediaStore.MediaColumns.DATA)
            add(MediaStore.MediaColumns.SIZE)
            add(MediaStore.MediaColumns.DATE_MODIFIED)
            add(MediaStore.MediaColumns.MIME_TYPE)
            add(MediaStore.MediaColumns.DURATION)
            add(MediaStore.MediaColumns.TITLE)
            if (!isVideo) {
                add(MediaStore.Audio.Media.ARTIST)
                add(MediaStore.Audio.Media.ALBUM)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                add(MediaStore.MediaColumns.RELATIVE_PATH)
            }
        }.toTypedArray()

        try {
            context.contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
                val idIdx = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                val nameIdx = cursor.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
                val dataIdx = cursor.getColumnIndex(MediaStore.MediaColumns.DATA)
                val sizeIdx = cursor.getColumnIndex(MediaStore.MediaColumns.SIZE)
                val modIdx = cursor.getColumnIndex(MediaStore.MediaColumns.DATE_MODIFIED)
                val mimeIdx = cursor.getColumnIndex(MediaStore.MediaColumns.MIME_TYPE)
                val durIdx = cursor.getColumnIndex(MediaStore.MediaColumns.DURATION)
                val titleIdx = cursor.getColumnIndex(MediaStore.MediaColumns.TITLE)
                val artistIdx = if (!isVideo) cursor.getColumnIndex(MediaStore.Audio.Media.ARTIST) else -1
                val albumIdx = if (!isVideo) cursor.getColumnIndex(MediaStore.Audio.Media.ALBUM) else -1
                val relIdx = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    cursor.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH)
                } else -1

                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idIdx)
                    val contentUri = ContentUris.withAppendedId(uri, id).toString()
                    val dataPath = if (dataIdx >= 0) cursor.getString(dataIdx).orEmpty() else ""
                    val displayName = if (nameIdx >= 0) cursor.getString(nameIdx).orEmpty() else ""
                    val relPath = if (relIdx >= 0) cursor.getString(relIdx).orEmpty() else ""
                    val mime = if (mimeIdx >= 0) cursor.getString(mimeIdx).orEmpty() else ""

                    val fileObj = dataPath.takeIf { it.isNotBlank() }?.let { File(it) }
                    val fileName = displayName.ifBlank { fileObj?.name ?: "media_$id" }
                    val mediaType = LocalMediaSignature.classifyMediaType(fileName, mime)
                        ?: if (isVideo) "video" else "audio"

                    val canonicalPath = dataPath.ifBlank { contentUri }
                    val folderPath = fileObj?.parent
                        ?: relPath.trimEnd('/').ifBlank { "/Almacenamiento" }
                    val folderName = fileObj?.parentFile?.name?.ifBlank { "Almacenamiento Interno" }
                        ?: folderPath.substringAfterLast('/').ifBlank { "Almacenamiento Interno" }
                    val parentPath = fileObj?.parentFile?.parent ?: ""

                    val sizeBytes = when {
                        fileObj != null && fileObj.exists() -> fileObj.length()
                        sizeIdx >= 0 -> cursor.getLong(sizeIdx)
                        else -> 0L
                    }
                    if (sizeBytes <= 0L) continue

                    val lastModMs = when {
                        fileObj != null && fileObj.exists() -> fileObj.lastModified()
                        modIdx >= 0 -> cursor.getLong(modIdx) * 1000L
                        else -> 0L
                    }

                    val item = DiscoveredMediaItem(
                        filePath = canonicalPath,
                        contentUri = contentUri,
                        fileName = fileName,
                        folderPath = folderPath,
                        folderName = folderName,
                        parentPath = parentPath,
                        mediaType = mediaType,
                        sizeBytes = sizeBytes,
                        lastModifiedMs = lastModMs,
                        mimeType = mime.ifBlank { if (isVideo) "video/*" else "audio/*" },
                        mediaStoreTitle = if (titleIdx >= 0) cursor.getString(titleIdx).orEmpty() else "",
                        mediaStoreArtist = if (artistIdx >= 0) cursor.getString(artistIdx).orEmpty() else "",
                        mediaStoreAlbum = if (albumIdx >= 0) cursor.getString(albumIdx).orEmpty() else "",
                        mediaStoreDurationMs = if (durIdx >= 0) cursor.getLong(durIdx) else 0L
                    )
                    outMap[canonicalPath] = item
                }
            }
        } catch (e: Exception) {
            DiagnosticLogger.logWarn("LOCAL_MEDIASTORE", "Consulta MediaStore ($isVideo): ${e.message}")
        }
    }

    private fun extractMetadataAndCover(
        item: DiscoveredMediaItem,
        fileObj: File?,
        trackSignature: String,
        fallbackFolderCover: String
    ): LocalMediaEntity {
        var title = item.mediaStoreTitle
        var artist = item.mediaStoreArtist
        var album = item.mediaStoreAlbum
        var genre = ""
        var year = ""
        var durationMs = item.mediaStoreDurationMs
        var trackNumber = 0
        var coverPath = ""

        val retriever = MediaMetadataRetriever()
        var opened = false
        try {
            if (fileObj != null && fileObj.canRead()) {
                retriever.setDataSource(fileObj.absolutePath)
                opened = true
            } else if (item.contentUri.startsWith("content://")) {
                retriever.setDataSource(context, Uri.parse(item.contentUri))
                opened = true
            }
            if (opened) {
                title = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)?.trim().takeUnless { it.isNullOrBlank() } ?: title
                artist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)?.trim().takeUnless { it.isNullOrBlank() }
                    ?: retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST)?.trim().takeUnless { it.isNullOrBlank() }
                    ?: artist
                album = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM)?.trim().takeUnless { it.isNullOrBlank() } ?: album
                genre = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_GENRE)?.trim().orEmpty()
                year = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_YEAR)?.trim().orEmpty()
                val rawDur = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                if (rawDur > 0L) durationMs = rawDur
                val rawTrack = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER)?.substringBefore('/')?.trim()?.toIntOrNull()
                if (rawTrack != null && rawTrack > 0) trackNumber = rawTrack

                if (item.mediaType == "audio") {
                    val embedded = retriever.embeddedPicture
                    if (embedded != null && embedded.isNotEmpty()) {
                        coverPath = saveCompressedCoverBytes(embedded, maxDimension = 420)
                    }
                } else {
                    val companionPoster = findCompanionVideoPoster(fileObj)
                    if (companionPoster != null) {
                        coverPath = cacheFolderCoverImage(companionPoster)
                    } else {
                        val targetUs = if (durationMs > 8000L) (durationMs * 150L).coerceAtMost(30_000_000L) else 1_500_000L
                        val frameBmp = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                            retriever.getScaledFrameAtTime(targetUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 480, 320)
                        } else {
                            retriever.getFrameAtTime(targetUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                        }
                        if (frameBmp != null) {
                            coverPath = saveCompressedCoverBitmap(frameBmp, "vid_${item.filePath}_${item.lastModifiedMs}", maxDimension = 480)
                            frameBmp.recycle()
                        }
                    }
                }
            }
        } catch (_: Exception) {
            // Keep resilient defaults from filename / MediaStore
        } finally {
            try { retriever.release() } catch (_: Exception) {}
        }

        if (coverPath.isBlank() && fallbackFolderCover.isNotBlank()) {
            coverPath = fallbackFolderCover
        }

        val cleanTitle = title.ifBlank { item.fileName.substringBeforeLast('.') }
        return LocalMediaEntity(
            filePath = item.filePath,
            contentUri = item.contentUri.ifBlank { if (fileObj != null) Uri.fromFile(fileObj).toString() else "" },
            fileName = item.fileName,
            folderPath = item.folderPath,
            folderName = item.folderName,
            mediaType = item.mediaType,
            title = cleanTitle,
            artist = sanitizeMetaText(artist),
            album = sanitizeMetaText(album),
            genre = genre,
            year = year,
            durationMs = durationMs,
            trackNumber = trackNumber,
            mimeType = item.mimeType,
            sizeBytes = item.sizeBytes,
            lastModifiedMs = item.lastModifiedMs,
            signature = trackSignature,
            coverPath = coverPath,
            updatedAtMs = System.currentTimeMillis()
        )
    }

    private fun sanitizeMetaText(value: String): String {
        val trimmed = value.trim()
        return if (trimmed.equals("<unknown>", ignoreCase = true)) "" else trimmed
    }

    private fun findCompanionVideoPoster(videoFile: File?): File? {
        if (videoFile == null) return null
        val parent = videoFile.parentFile ?: return null
        val base = videoFile.nameWithoutExtension
        val exts = listOf("jpg", "jpeg", "png", "webp")
        for (ext in exts) {
            val direct = File(parent, "$base.$ext")
            if (direct.exists() && direct.isFile && direct.length() > 0L) return direct
        }
        return null
    }

    private fun cacheFolderCoverImage(coverFile: File?): String {
        if (coverFile == null || !coverFile.exists() || !coverFile.canRead()) return ""
        val key = "fld_${coverFile.absolutePath}_${coverFile.length()}_${coverFile.lastModified()}"
        val outFile = File(repository.coversDir, "${LocalMediaSignature.sha256Hex(key.toByteArray())}.jpg")
        if (outFile.exists() && outFile.length() > 0L) return outFile.absolutePath
        return try {
            val bmp = decodeSampledBitmap(coverFile.absolutePath, 480) ?: return ""
            saveBitmapToFile(bmp, outFile, 84)
            bmp.recycle()
            outFile.absolutePath
        } catch (_: Exception) {
            ""
        }
    }

    private fun saveCompressedCoverBytes(bytes: ByteArray, maxDimension: Int): String {
        val hash = LocalMediaSignature.sha256Hex(bytes)
        val outFile = File(repository.coversDir, "art_$hash.jpg")
        if (outFile.exists() && outFile.length() > 0L) return outFile.absolutePath
        return try {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            opts.inSampleSize = calculateInSampleSize(opts.outWidth, opts.outHeight, maxDimension)
            opts.inJustDecodeBounds = false
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return ""
            val scaled = scaleBitmapDown(bmp, maxDimension)
            if (scaled !== bmp) bmp.recycle()
            saveBitmapToFile(scaled, outFile, 82)
            scaled.recycle()
            outFile.absolutePath
        } catch (_: Exception) {
            ""
        }
    }

    private fun saveCompressedCoverBitmap(bitmap: Bitmap, cacheKey: String, maxDimension: Int): String {
        val hash = LocalMediaSignature.sha256Hex(cacheKey.toByteArray())
        val outFile = File(repository.coversDir, "vid_$hash.jpg")
        if (outFile.exists() && outFile.length() > 0L) return outFile.absolutePath
        return try {
            val scaled = scaleBitmapDown(bitmap, maxDimension)
            saveBitmapToFile(scaled, outFile, 80)
            if (scaled !== bitmap) scaled.recycle()
            outFile.absolutePath
        } catch (_: Exception) {
            ""
        }
    }

    private fun decodeSampledBitmap(path: String, maxDimension: Int): Bitmap? {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, opts)
        if (opts.outWidth <= 0 || opts.outHeight <= 0) return null
        opts.inSampleSize = calculateInSampleSize(opts.outWidth, opts.outHeight, maxDimension)
        opts.inJustDecodeBounds = false
        val bmp = BitmapFactory.decodeFile(path, opts) ?: return null
        val scaled = scaleBitmapDown(bmp, maxDimension)
        if (scaled !== bmp) bmp.recycle()
        return scaled
    }

    private fun calculateInSampleSize(width: Int, height: Int, maxDim: Int): Int {
        var inSampleSize = 1
        while ((width / inSampleSize) > maxDim * 2 || (height / inSampleSize) > maxDim * 2) {
            inSampleSize *= 2
        }
        return inSampleSize
    }

    private fun scaleBitmapDown(bitmap: Bitmap, maxDimension: Int): Bitmap {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= maxDimension && h <= maxDimension) return bitmap
        val ratio = maxDimension.toFloat() / max(w, h).toFloat()
        val newW = max(1, (w * ratio).roundToInt())
        val newH = max(1, (h * ratio).roundToInt())
        return Bitmap.createScaledBitmap(bitmap, newW, newH, true)
    }

    private fun saveBitmapToFile(bitmap: Bitmap, dest: File, quality: Int) {
        val tmp = File(dest.parentFile, "${dest.name}.tmp")
        FileOutputStream(tmp).use { fos ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, quality, fos)
            fos.flush()
        }
        if (dest.exists()) dest.delete()
        tmp.renameTo(dest)
    }

    private fun emitProgress(
        listener: SyncListener,
        running: Boolean,
        phase: String,
        percent: Int,
        currentFolder: String,
        processedFolders: Int,
        totalFolders: Int,
        processedTracks: Int,
        skippedFolders: Int,
        skippedTracks: Int,
        updatedTracks: Int,
        removedTracks: Int
    ) {
        val obj = JSONObject().apply {
            put("running", running)
            put("phase", phase)
            put("percent", percent)
            put("currentFolder", currentFolder)
            put("processedFolders", processedFolders)
            put("totalFolders", totalFolders)
            put("processedTracks", processedTracks)
            put("skippedFolders", skippedFolders)
            put("skippedTracks", skippedTracks)
            put("updatedTracks", updatedTracks)
            put("removedTracks", removedTracks)
        }
        listener.onProgress(obj.toString())
    }

    private fun emitPartialBatch(
        listener: SyncListener,
        folders: List<LocalFolderEntity>,
        tracks: List<LocalMediaEntity>,
        processedFolders: Int,
        totalFolders: Int,
        skippedFolders: Int,
        skippedTracks: Int,
        updatedTracks: Int
    ) {
        val obj = JSONObject().apply {
            put("folders", repository.foldersToJsonArray(folders))
            put("tracks", repository.tracksToJsonArray(tracks))
            put("processedFolders", processedFolders)
            put("totalFolders", totalFolders)
            put("skippedFolders", skippedFolders)
            put("skippedTracks", skippedTracks)
            put("updatedTracks", updatedTracks)
        }
        listener.onPartialBatch(obj.toString())
    }
}

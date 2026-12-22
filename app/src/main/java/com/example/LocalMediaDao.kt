package com.example

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

@Dao
interface LocalMediaDao {

    @Query("SELECT * FROM local_folders ORDER BY folderName COLLATE NOCASE ASC LIMIT :limit OFFSET :offset")
    suspend fun getFoldersPaged(limit: Int, offset: Int): List<LocalFolderEntity>

    @Query(
        """
        SELECT * FROM local_folders
        WHERE (:mediaType = 'all')
           OR (:mediaType = 'audio' AND audioCount > 0)
           OR (:mediaType = 'video' AND videoCount > 0)
        ORDER BY folderName COLLATE NOCASE ASC
        LIMIT :limit OFFSET :offset
        """
    )
    suspend fun getFoldersFilteredPaged(mediaType: String, limit: Int, offset: Int): List<LocalFolderEntity>

    @Query("SELECT COUNT(*) FROM local_folders")
    suspend fun getFolderCount(): Int

    @Query("SELECT * FROM local_media WHERE folderPath = :folderPath ORDER BY CASE WHEN trackNumber > 0 THEN trackNumber ELSE 999999 END ASC, fileName COLLATE NOCASE ASC")
    suspend fun getMediaByFolder(folderPath: String): List<LocalMediaEntity>

    @Query(
        """
        SELECT * FROM local_media
        WHERE (:mediaType = 'all' OR mediaType = :mediaType)
        ORDER BY lastModifiedMs DESC, fileName COLLATE NOCASE ASC
        LIMIT :limit OFFSET :offset
        """
    )
    suspend fun getMediaPaged(mediaType: String, limit: Int, offset: Int): List<LocalMediaEntity>

    @Query(
        """
        SELECT * FROM local_folders
        WHERE (:mediaType = 'all' OR (:mediaType = 'audio' AND audioCount > 0) OR (:mediaType = 'video' AND videoCount > 0))
          AND (folderName LIKE '%' || :query || '%' COLLATE NOCASE
               OR folderPath LIKE '%' || :query || '%' COLLATE NOCASE)
        ORDER BY folderName COLLATE NOCASE ASC
        LIMIT :limit
        """
    )
    suspend fun searchFolders(query: String, mediaType: String, limit: Int): List<LocalFolderEntity>

    @Query(
        """
        SELECT * FROM local_media
        WHERE (:mediaType = 'all' OR mediaType = :mediaType)
          AND (
              fileName LIKE '%' || :query || '%' COLLATE NOCASE
              OR title LIKE '%' || :query || '%' COLLATE NOCASE
              OR artist LIKE '%' || :query || '%' COLLATE NOCASE
              OR album LIKE '%' || :query || '%' COLLATE NOCASE
              OR genre LIKE '%' || :query || '%' COLLATE NOCASE
              OR folderName LIKE '%' || :query || '%' COLLATE NOCASE
          )
        ORDER BY
          CASE
            WHEN title LIKE :query || '%' COLLATE NOCASE OR fileName LIKE :query || '%' COLLATE NOCASE THEN 0
            ELSE 1
          END,
          fileName COLLATE NOCASE ASC
        LIMIT :limit
        """
    )
    suspend fun searchMedia(query: String, mediaType: String, limit: Int): List<LocalMediaEntity>

    @Query(
        """
        SELECT
            COUNT(*) AS totalTracks,
            COALESCE(SUM(CASE WHEN mediaType = 'audio' THEN 1 ELSE 0 END), 0) AS totalAudio,
            COALESCE(SUM(CASE WHEN mediaType = 'video' THEN 1 ELSE 0 END), 0) AS totalVideo
        FROM local_media
        """
    )
    suspend fun getMediaCounts(): LocalMediaCounts

    @Query("SELECT folderPath, lastModifiedMs, signature, coverPath, itemCount, audioCount, videoCount, totalSizeBytes FROM local_folders")
    suspend fun getAllFolderSignatures(): List<FolderSignatureProjection>

    @Query("SELECT filePath, folderPath, sizeBytes, lastModifiedMs, signature, coverPath FROM local_media")
    suspend fun getAllMediaSignatures(): List<MediaSignatureProjection>

    @Query("SELECT filePath FROM local_media WHERE folderPath = :folderPath")
    suspend fun getMediaPathsInFolder(folderPath: String): List<String>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertFolders(folders: List<LocalFolderEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMedia(items: List<LocalMediaEntity>)

    @Query("DELETE FROM local_folders WHERE folderPath IN (:paths)")
    suspend fun deleteFoldersByPaths(paths: List<String>)

    @Query("DELETE FROM local_media WHERE filePath IN (:paths)")
    suspend fun deleteMediaByPaths(paths: List<String>)

    @Query("SELECT * FROM local_sync_state WHERE id = 1 LIMIT 1")
    suspend fun getSyncState(): LocalSyncStateEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSyncState(state: LocalSyncStateEntity)
}

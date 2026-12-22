package com.example

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory

class LocalMediaIndexTest {

    private lateinit var tempDir: File

    @Before
    fun setup() {
        tempDir = createTempDirectory("wdmedia_local_test_").toFile()
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    @Test
    fun `classifyMediaType identifies audio and video formats accurately`() {
        assertEquals("audio", LocalMediaSignature.classifyMediaType("song.mp3"))
        assertEquals("audio", LocalMediaSignature.classifyMediaType("track.FLAC"))
        assertEquals("audio", LocalMediaSignature.classifyMediaType("voice.opus"))
        assertEquals("video", LocalMediaSignature.classifyMediaType("movie.mkv"))
        assertEquals("video", LocalMediaSignature.classifyMediaType("clip.MP4"))
        assertEquals("audio", LocalMediaSignature.classifyMediaType("stream.bin", "audio/aac"))
        assertEquals("video", LocalMediaSignature.classifyMediaType("stream.bin", "video/mp4"))
        assertNull(LocalMediaSignature.classifyMediaType("notes.txt"))
        assertNull(LocalMediaSignature.classifyMediaType("cover.jpg"))
    }

    @Test
    fun `findFolderCoverCandidate detects priority folder art`() {
        val albumDir = File(tempDir, "Album").apply { mkdirs() }
        File(albumDir, "song.mp3").writeBytes(ByteArray(32) { 1 })
        assertNull(LocalMediaSignature.findFolderCoverCandidate(albumDir))

        val folderImg = File(albumDir, "folder.png").apply { writeBytes(ByteArray(64) { 2 }) }
        assertEquals(folderImg.name, LocalMediaSignature.findFolderCoverCandidate(albumDir)?.name)

        val coverImg = File(albumDir, "cover.jpg").apply { writeBytes(ByteArray(64) { 3 }) }
        val found = LocalMediaSignature.findFolderCoverCandidate(albumDir)
        assertNotNull(found)
        assertEquals(coverImg.name, found?.name)
    }

    @Test
    fun `folder signature skips intact folders and detects added or modified files`() {
        val folder = File(tempDir, "JazzAlbum").apply { mkdirs() }
        val track1 = File(folder, "01_blue.mp3").apply { writeBytes(ByteArray(128) { 1 }) }
        val cover = File(folder, "cover.jpg").apply { writeBytes(ByteArray(64) { 2 }) }

        val items = listOf(
            DiscoveredMediaItem(
                filePath = track1.absolutePath,
                contentUri = "",
                fileName = track1.name,
                folderPath = folder.absolutePath,
                folderName = folder.name,
                parentPath = tempDir.absolutePath,
                mediaType = "audio",
                sizeBytes = track1.length(),
                lastModifiedMs = track1.lastModified(),
                mimeType = "audio/mpeg"
            )
        )

        val folderMtime = folder.lastModified()
        val sig1 = LocalMediaSignature.computeFolderSignature(folderMtime, items, cover)
        val cachedCover = File(tempDir, "cached_cover.jpg").apply { writeBytes(byteArrayOf(1, 2, 3)) }

        val existingProj = FolderSignatureProjection(
            folderPath = folder.absolutePath,
            lastModifiedMs = folderMtime,
            signature = sig1,
            coverPath = cachedCover.absolutePath,
            itemCount = 1,
            audioCount = 1,
            videoCount = 0,
            totalSizeBytes = track1.length()
        )

        // Intact folder is skipped immediately
        assertTrue(
            LocalMediaSignature.isFolderIntact(
                existing = existingProj,
                folderLastModifiedMs = folderMtime,
                newSignature = sig1,
                existingTracksInDbCount = 1,
                discoveredCount = 1,
                forceFull = false
            )
        )

        // Force full reindex never skips
        assertFalse(
            LocalMediaSignature.isFolderIntact(
                existing = existingProj,
                folderLastModifiedMs = folderMtime,
                newSignature = sig1,
                existingTracksInDbCount = 1,
                discoveredCount = 1,
                forceFull = true
            )
        )

        // Missing cached cover art invalidates intact skip so art is regenerated
        cachedCover.delete()
        assertFalse(
            LocalMediaSignature.isFolderIntact(
                existing = existingProj,
                folderLastModifiedMs = folderMtime,
                newSignature = sig1,
                existingTracksInDbCount = 1,
                discoveredCount = 1,
                forceFull = false
            )
        )
        cachedCover.writeBytes(byteArrayOf(1, 2, 3))

        // Adding a second track invalidates folder signature
        val track2 = File(folder, "02_green.mp3").apply { writeBytes(ByteArray(256) { 3 }) }
        val updatedItems = items + DiscoveredMediaItem(
            filePath = track2.absolutePath,
            contentUri = "",
            fileName = track2.name,
            folderPath = folder.absolutePath,
            folderName = folder.name,
            parentPath = tempDir.absolutePath,
            mediaType = "audio",
            sizeBytes = track2.length(),
            lastModifiedMs = track2.lastModified(),
            mimeType = "audio/mpeg"
        )
        val sig2 = LocalMediaSignature.computeFolderSignature(folderMtime, updatedItems, cover)
        assertNotEquals(sig1, sig2)
        assertFalse(
            LocalMediaSignature.isFolderIntact(
                existing = existingProj,
                folderLastModifiedMs = folderMtime,
                newSignature = sig2,
                existingTracksInDbCount = 1,
                discoveredCount = 2,
                forceFull = false
            )
        )
    }

    @Test
    fun `track signature detects content byte changes even with matching size and mtime`() {
        val f = File(tempDir, "song.flac").apply { writeBytes(ByteArray(1024) { 7 }) }
        val mtime = f.lastModified()
        val sigA = LocalMediaSignature.computeTrackSignature(f, f.length(), mtime, f.name)
        val cachedArt = File(tempDir, "art.jpg").apply { writeBytes(byteArrayOf(9, 8)) }

        val dbProj = MediaSignatureProjection(
            filePath = f.absolutePath,
            folderPath = tempDir.absolutePath,
            sizeBytes = f.length(),
            lastModifiedMs = mtime,
            signature = sigA,
            coverPath = cachedArt.absolutePath
        )

        assertTrue(LocalMediaSignature.isTrackIntact(dbProj, f.length(), mtime, sigA, forceFull = false))

        // Overwrite bytes while keeping exact length and restoring lastModified
        f.writeBytes(ByteArray(1024) { 42 })
        f.setLastModified(mtime)
        val sigB = LocalMediaSignature.computeTrackSignature(f, f.length(), mtime, f.name)

        assertNotEquals(sigA, sigB)
        assertFalse(LocalMediaSignature.isTrackIntact(dbProj, f.length(), mtime, sigB, forceFull = false))
    }
}

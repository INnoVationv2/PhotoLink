package com.sonylink

import com.sonylink.core.settings.AppSettings
import com.sonylink.core.settings.InMemoryKeyValueBacking
import com.sonylink.core.settings.SettingsRepository
import com.sonylink.data.cache.CacheQuotaManager
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class SonyLinkSettingsTest {

    @Test
    fun `settings persist reload and clamp out-of-range values safely`() {
        val backing = InMemoryKeyValueBacking()
        val repo = SettingsRepository(backing)

        // Verify defaults
        assertEquals(2048, repo.current.cacheQuotaMb)
        assertEquals(1_500L, repo.current.usbPollIntervalMs)
        assertEquals(3, repo.current.backgroundHibernateDelayMin)
        assertNull(repo.current.foregroundWaitTimeoutMs)
        assertEquals(180_000L, repo.current.backgroundHibernateDelayMs)

        // Update values including extreme out-of-bounds inputs that must be sanitized
        repo.update {
            it.copy(
                cacheQuotaMb = 4096,
                usbPollIntervalMs = 100L, // below 500ms min -> clamped to 500ms
                foregroundWaitTimeoutMin = 10,
                backgroundHibernateDelayMin = -5, // negative -> normalized to -1 (never hibernate)
                transferTimeoutSec = 60,
                autoStartWifiHotspot = false,
                ftpPort = 80, // privileged port < 1025 -> clamped to 1025
                gridColumns = 9, // > 4 -> clamped to 4
                showFileNameInAlbumGrid = true,
                doubleTapZoomScale = 3.5f
            )
        }

        // Reload from the same backing store to verify full round-trip persistence
        val reloaded = SettingsRepository(backing).current
        assertEquals(4096, reloaded.cacheQuotaMb)
        assertEquals(500L, reloaded.usbPollIntervalMs)
        assertEquals(600_000L, reloaded.foregroundWaitTimeoutMs)
        assertEquals(-1, reloaded.backgroundHibernateDelayMin)
        assertNull(reloaded.backgroundHibernateDelayMs)
        assertEquals(60, reloaded.transferTimeoutSec)
        assertFalse(reloaded.autoStartWifiHotspot)
        assertEquals(1025, reloaded.ftpPort)
        assertEquals(4, reloaded.gridColumns)
        assertTrue(reloaded.showFileNameInAlbumGrid)
        assertEquals(3.5f, reloaded.doubleTapZoomScale, 0.001f)

        // Reset to factory defaults
        val reset = repo.resetToDefaults()
        assertEquals(AppSettings(), reset)
    }

    @Test
    fun `lowering cache quota dynamically evicts excess temp files while preserving favorites`() = runBlocking {
        val tempRoot = Files.createTempDirectory("sonylink_dyn_quota").toFile()
        try {
            val manager = CacheQuotaManager(rootDir = tempRoot, maxQuotaBytes = 50_000L)
            val fav = manager.favoriteFileFor("f1", "DSC0001.JPG", isOriginal = true)
            fav.writeBytes(ByteArray(12_000) { 1 })

            val t1 = manager.originalCacheFileFor("t1", "DSC0002.JPG").apply {
                writeBytes(ByteArray(10_000) { 2 })
                setLastModified(1_000L)
            }
            val t2 = manager.originalCacheFileFor("t2", "DSC0003.JPG").apply {
                writeBytes(ByteArray(10_000) { 3 })
                setLastModified(5_000L)
            }

            // Initially within 50KB quota -> 0 bytes evicted
            assertEquals(0L, manager.enforceQuota())
            assertTrue(t1.exists() && t2.exists())

            // User lowers cache quota dynamically to 12KB
            manager.maxQuotaBytes = 12_000L
            val freed = manager.enforceQuota()
            assertTrue(freed >= 10_000L)
            assertFalse("Oldest temp file should be evicted after quota shrink", t1.exists())
            assertTrue("Newest temp file within 85% target should remain", t2.exists())
            assertTrue("Favorite must never be touched", fav.exists())
        } finally {
            tempRoot.deleteRecursively()
        }
    }
}

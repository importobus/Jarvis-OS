package com.jarvis.os

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class DatabaseRecoveryTest {
    @Test fun uncertainSubmissionIsNotRetried() {
        val db = JarvisDb.getInstance(InstrumentationRegistry.getInstrumentation().targetContext)
        val sql = db.writableDatabase
        sql.beginTransaction()
        try {
            val id = db.createStatusCampaign("PRIMARY", "content://test/media", "image/png", "", listOf("test group"))
            assertTrue(id > 0)
            val chunk = requireNotNull(db.getNextPendingChunk(id))
            db.updateChunkStatus(chunk.id, "SUBMITTING")
            assertTrue(db.recoverSubmittingChunksAsUnknown() >= 1)
            assertNull(db.getNextPendingChunk(id))
            sql.rawQuery("SELECT status FROM status_campaign_chunks WHERE id = ?", arrayOf(chunk.id.toString())).use {
                assertTrue(it.moveToFirst())
                assertEquals("UNKNOWN", it.getString(0))
            }
            assertEquals(0, db.recoverSubmittingChunksAsUnknown())
        } finally {
            sql.endTransaction()
        }
    }

    @Test fun memorySearchReturnsStoredRecordAndRespectsZeroLimit() {
        val db = JarvisDb.getInstance(InstrumentationRegistry.getInstrumentation().targetContext)
        val sql = db.writableDatabase
        sql.beginTransaction()
        try {
            val marker = "regression" + UUID.randomUUID().toString().replace("-", "")
            val id = db.addMemory(marker, "test")
            assertTrue(id > 0)
            assertTrue(db.searchMemories(marker).any { it.id == id })
            assertTrue(db.searchMemories(marker, 0).isEmpty())
        } finally {
            sql.endTransaction()
        }
    }
}

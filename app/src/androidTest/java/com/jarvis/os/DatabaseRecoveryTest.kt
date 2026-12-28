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

    @Test fun combinedSearchHonorsZeroAndNegativeLimitsAndLiteralInboxMatching() {
        val db = JarvisDb.getInstance(InstrumentationRegistry.getInstrumentation().targetContext)
        val sql = db.writableDatabase
        sql.beginTransaction()
        try {
            val marker = "regression" + UUID.randomUUID().toString().replace("-", "")
            val literal = "$marker%_!"
            val decoy = "${marker}XYZ!"
            assertTrue(db.insertInboxMessage("test", "com.jarvis.test", "Fixture sender", literal, 1L))
            assertTrue(db.insertInboxMessage("test", "com.jarvis.test", "Fixture sender", decoy, 2L))
            val result = db.searchMemoriesAndInbox(literal, 10, false)
            assertTrue(result.contains("💬 Fixture sender: $literal"))
            assertFalse(result.contains(decoy))
            assertEquals("", db.searchMemoriesAndInbox(literal, 0, false))
            assertEquals("", db.searchMemoriesAndInbox(literal, -1, false))
            repeat(103) { i ->
                assertTrue(db.insertInboxMessage("test", "com.jarvis.test", "Fixture sender", "$marker sample $i", 3L + i))
            }
            val bounded = db.searchMemoriesAndInbox(marker, Int.MAX_VALUE, false)
            assertEquals(100, bounded.lineSequence().count { it.startsWith("💬 ") })
        } finally {
            sql.endTransaction()
        }
    }

    @Test fun directInboxQueriesRejectInvalidLimitsAndAvoidMatchAllSenderFilters() {
        val db = JarvisDb.getInstance(InstrumentationRegistry.getInstrumentation().targetContext)
        val sql = db.writableDatabase
        sql.beginTransaction()
        try {
            val marker = UUID.randomUUID().toString()
            assertTrue(db.insertInboxMessage("test", "com.jarvis.test", "Normal $marker", "fixture", 100L))
            assertTrue(db.insertInboxMessage("test", "com.jarvis.test", "Special ! $marker", "fixture", 101L))
            assertTrue(db.getUnhandledInbox(limit = 0).isEmpty())
            assertTrue(db.getUnhandledInbox(limit = -1).isEmpty())
            assertTrue(db.getUnhandledInbox(senderFilter = "!").isEmpty())
            assertTrue(db.searchInboxHistory(limit = 0).isEmpty())
            assertTrue(db.searchInboxHistory(limit = -1).isEmpty())
            val results = db.searchInboxHistory(senderFilter = "!", limit = 60)
            assertTrue(results.any { it.senderRaw == "Special ! $marker" })
            assertFalse(results.any { it.senderRaw == "Normal $marker" })
            assertEquals(2, db.getUnhandledInbox(senderFilter = marker).size)
        } finally {
            sql.endTransaction()
        }
    }
}

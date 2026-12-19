package com.docworkspace.app

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.docworkspace.app.data.AppDatabase
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OfflineTextIndexTest {

    private lateinit var db: AppDatabase

    @Before
    fun openDb() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun closeDb() = db.close()

    @Test
    fun indexed_text_matches_with_a_snippet() = runBlocking {
        db.offlineTextDao().replace(
            "file-1",
            "The migration finishes Tuesday. Offline reading keeps working while the PC is away.",
        )
        val hits = db.offlineTextDao().search("migrat*")
        assertEquals(1, hits.size)
        assertEquals("file-1", hits.first().fileId)
        assertTrue(hits.first().snippet.contains("migration"))
    }

    @Test
    fun replacement_does_not_duplicate_rows() = runBlocking {
        db.offlineTextDao().replace("file-1", "first text")
        db.offlineTextDao().replace("file-1", "second text")
        assertEquals(1, db.offlineTextDao().count())
        assertEquals(1, db.offlineTextDao().search("secon*").size)
        assertEquals(0, db.offlineTextDao().search("firs*").size)
    }

    @Test
    fun empty_content_rows_count_as_indexed_but_never_match() = runBlocking {
        db.offlineTextDao().replace("file-bin", "")
        assertTrue(db.offlineTextDao().indexedFileIds().contains("file-bin"))
        assertEquals(0, db.offlineTextDao().search("anythin*").size)
    }

    @Test
    fun absent_text_does_not_match() = runBlocking {
        db.offlineTextDao().replace("file-1", "meeting notes about the budget")
        assertEquals(0, db.offlineTextDao().search("zanziba*").size)
    }
}

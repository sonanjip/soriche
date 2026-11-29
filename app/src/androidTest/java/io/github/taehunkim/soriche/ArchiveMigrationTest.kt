package io.github.taehunkim.soriche

import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.taehunkim.soriche.archive.ArchiveDatabase
import io.github.taehunkim.soriche.archive.archiveMigration1To2
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ArchiveMigrationTest {
    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), ArchiveDatabase::class.java)

    @Test fun v1ArchiveRemainsIntactWhenAddingCategoryCorrections() {
        val file = "archive-migration-test"
        helper.createDatabase(file, 1).use {
            it.execSQL("""
                INSERT INTO snapshots
                (life,revision,`key`,identity,appLabel,postedAt,capturedAt,title,body,conversation,buttons,format,
                progressMax,indeterminate,assetsIncomplete,protected,settingsVersion,exceptionVersion,
                category,result,feedback,reminded,observedFromPost)
                VALUES ('sample',1,'key','0:sample.mail','Mail',1,1,'Kept title','Kept body','[]','[]','text',
                0,0,0,0,0,0,'ads','KEPT',0,0,1)
            """.trimIndent())
        }
        helper.runMigrationsAndValidate(file, 2, true, archiveMigration1To2).use {
            it.query("SELECT title, body, category, correctedCategory, correctedAt FROM snapshots WHERE life = 'sample'").use { row ->
                assertTrue(row.moveToFirst())
                assertEquals("Kept title", row.getString(0))
                assertEquals("Kept body", row.getString(1))
                assertEquals("ads", row.getString(2))
                assertTrue(row.isNull(3))
                assertTrue(row.isNull(4))
            }
        }
    }
}

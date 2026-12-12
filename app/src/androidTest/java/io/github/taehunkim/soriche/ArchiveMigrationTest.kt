package io.github.taehunkim.soriche

import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.taehunkim.soriche.archive.ArchiveDatabase
import io.github.taehunkim.soriche.archive.archiveMigration1To2
import io.github.taehunkim.soriche.archive.archiveMigration2To3
import io.github.taehunkim.soriche.archive.archiveMigration3To4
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

    @Test fun v2ArchiveGainsUnknownConversationKind() {
        val file = "archive-migration-test-3"
        helper.createDatabase(file, 2).use {
            it.execSQL("""
                INSERT INTO snapshots
                (life,revision,`key`,identity,appLabel,postedAt,capturedAt,title,body,conversation,buttons,format,
                progressMax,indeterminate,assetsIncomplete,protected,settingsVersion,exceptionVersion,
                category,result,feedback,reminded,observedFromPost,correctedCategory,correctedAt)
                VALUES ('sample',1,'key','0:sample.chat','Chat',1,1,'Kept title','Kept body','[]','[]','text',
                0,0,0,0,0,0,'personal','KEPT',0,0,1,'groups',5)
            """.trimIndent())
        }
        helper.runMigrationsAndValidate(file, 3, true, archiveMigration2To3).use {
            it.query("SELECT title, correctedCategory, correctedAt, groupConversation FROM snapshots WHERE life = 'sample'").use { row ->
                assertTrue(row.moveToFirst())
                assertEquals("Kept title", row.getString(0))
                assertEquals("groups", row.getString(1))
                assertEquals(5L, row.getLong(2))
                assertTrue(row.isNull(3))
            }
        }
    }
    @Test fun v3ArchiveDefaultsToNoPendingClassification() {
        val file = "archive-migration-test-4"
        helper.createDatabase(file, 3).use {
            it.execSQL("""
                INSERT INTO snapshots
                (life,revision,`key`,identity,appLabel,postedAt,capturedAt,title,body,conversation,buttons,format,
                progressMax,indeterminate,assetsIncomplete,protected,settingsVersion,exceptionVersion,
                result,feedback,reminded,observedFromPost)
                VALUES ('sample',1,'key','0:sample.mail','Mail',1,1,'Title','Body','[]','[]','text',
                0,0,0,0,0,0,'KEPT',0,0,1)
            """.trimIndent())
        }
        helper.runMigrationsAndValidate(file, 4, true, archiveMigration3To4).use {
            it.query("SELECT title, aiPending FROM snapshots WHERE life = 'sample'").use { row ->
                assertTrue(row.moveToFirst())
                assertEquals("Title", row.getString(0))
                assertEquals(0, row.getInt(1))
            }
        }
    }
}

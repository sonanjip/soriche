package io.github.taehunkim.soriche

import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.taehunkim.soriche.archive.ArchiveDatabase
import io.github.taehunkim.soriche.archive.archiveMigration1To2
import io.github.taehunkim.soriche.archive.archiveMigration2To3
import io.github.taehunkim.soriche.archive.archiveMigration3To4
import io.github.taehunkim.soriche.archive.archiveMigration4To5
import io.github.taehunkim.soriche.archive.archiveMigration5To6
import io.github.taehunkim.soriche.archive.archiveMigration6To7
import io.github.taehunkim.soriche.archive.archiveMigration7To8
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

    @Test fun v4HistoryPreservesVersionsAndDefaultsEvidenceToNull() {
        val file = "archive-migration-test-5"
        helper.createDatabase(file, 4).use {
            it.execSQL("""
                INSERT INTO versions (version, time, configuration, reason, affected, unread)
                VALUES (3, 123456, '{}', 'learned', 20, 1)
            """.trimIndent())
        }
        helper.runMigrationsAndValidate(file, 5, true, archiveMigration4To5).use {
            it.query("SELECT version, reason, affected, unread, evidence FROM versions WHERE version = 3").use { row ->
                assertTrue(row.moveToFirst())
                assertEquals(3L, row.getLong(0))
                assertEquals("learned", row.getString(1))
                assertEquals(20, row.getInt(2))
                assertEquals(1, row.getInt(3))
                assertTrue(row.isNull(4))
            }
        }
    }

    @Test fun v5SnapshotsGainNullableChannelNameAndClassificationRule() {
        val file = "archive-migration-test-6"
        helper.createDatabase(file, 5).use {
            it.execSQL("""
                INSERT INTO snapshots
                (life,revision,`key`,identity,appLabel,channel,postedAt,capturedAt,title,body,conversation,buttons,format,
                progressMax,indeterminate,assetsIncomplete,protected,settingsVersion,exceptionVersion,
                result,feedback,reminded,observedFromPost,aiPending)
                VALUES ('sample',1,'key','0:sample.shop','Shop','mkt',1,1,'Title','Body','[]','[]','text',
                0,0,0,0,0,0,'KEPT',0,0,1,0)
            """.trimIndent())
        }
        helper.runMigrationsAndValidate(file, 6, true, archiveMigration5To6).use {
            it.query("SELECT channel, channelName, classificationRule FROM snapshots WHERE life = 'sample'").use { row ->
                assertTrue(row.moveToFirst())
                assertEquals("mkt", row.getString(0))
                assertTrue(row.isNull(1))
                assertTrue(row.isNull(2))
            }
        }
    }

    @Test fun v6ArchiveGainsAnEmptyFailureLog() {
        val file = "archive-migration-test-7"
        helper.createDatabase(file, 6).close()
        helper.runMigrationsAndValidate(file, 7, true, archiveMigration6To7).use {
            it.query("SELECT COUNT(*) FROM failures").use { row ->
                assertTrue(row.moveToFirst())
                assertEquals(0, row.getInt(0))
            }
        }
    }

    @Test fun v7ArchiveGainsAnEmptyLearningLog() {
        val file = "archive-migration-test-8"
        helper.createDatabase(file, 7).close()
        helper.runMigrationsAndValidate(file, 8, true, archiveMigration7To8).use {
            it.query("SELECT COUNT(*) FROM learning_log").use { row ->
                assertTrue(row.moveToFirst())
                assertEquals(0, row.getInt(0))
            }
        }
    }
}

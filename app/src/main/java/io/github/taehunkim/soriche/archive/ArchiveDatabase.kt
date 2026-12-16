package io.github.taehunkim.soriche.archive

import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import io.github.taehunkim.soriche.rules.normalized
import io.github.taehunkim.soriche.rules.AppIdentity
import io.github.taehunkim.soriche.settings.objects
import kotlinx.coroutines.flow.Flow
import org.json.JSONArray

@Entity(tableName = "snapshots", indices = [Index("capturedAt"), Index("key")])
data class Snapshot(
    @PrimaryKey val life: String,
    val revision: Long,
    val key: String,
    val identity: String,
    val appLabel: String,
    val channel: String?,
    val groupKey: String?,
    val postedAt: Long,
    val capturedAt: Long,
    val title: String,
    val body: String,
    val conversation: String,
    val buttons: String,
    val format: String,
    val progress: Int?,
    val progressMax: Int,
    val indeterminate: Boolean,
    val icon: String?,
    val image: String?,
    val assetsIncomplete: Boolean,
    val protected: Boolean,
    val exceptionId: String?,
    val settingsVersion: Long,
    val exceptionVersion: Long,
    val category: String? = null,
    val model: String? = null,
    val rule: String? = null,
    val result: String = "ARCHIVED",
    val feedback: Boolean = false,
    val reminded: Boolean = false,
    val observedFromPost: Boolean,
    val correctedCategory: String? = null,
    val correctedAt: Long? = null,
    /** True for a group chat, false for a one-to-one chat, null when not a conversation (schema 3). */
    val groupConversation: Boolean? = null,
    @ColumnInfo(defaultValue = "0") val aiPending: Boolean = false,
    /** Human-readable notification channel name when available from RankingMap (schema 6). */
    val channelName: String? = null,
    /** Id of the ClassificationRule that assigned [category], if any (schema 6). */
    val classificationRule: String? = null,
) {
    val displayCategory get() = correctedCategory ?: category
    val app get() = AppIdentity.parse(identity)
    val fields get() = listOf(title, body) + JSONArray(conversation).objects().map { it.getString("text") }
    val searchableFields get() = (listOf(title, body) + conversationFields(conversation)).filter(String::isNotBlank)
    val classificationPremise get() = buildPremise(appLabel, channel, channelName, title, body, conversation)
}

@Entity(tableName = "events", foreignKeys = [ForeignKey(
    entity = Snapshot::class, parentColumns = ["life"], childColumns = ["life"], onDelete = ForeignKey.CASCADE
)], indices = [Index("life"), Index("at")])
data class Observation(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val life: String,
    val revision: Long,
    val at: Long,
    val kind: String,
    val reason: Int? = null,
)

@Entity(tableName = "configuration")
data class SettingsRow(@PrimaryKey val id: Int = 0, val document: String)

@Entity(tableName = "versions")
data class RuleVersion(
    @PrimaryKey val version: Long, val time: Long, val configuration: String, val reason: String,
    val affected: Int, val unread: Boolean, val evidence: String? = null,
)

@Entity(tableName = "learning")
data class LearningRun(
    @PrimaryKey val id: Int = 0, val cursor: Long = 0, val boundary: Long = 0,
    val firstCapture: Long = 0, val model: String = "", val status: String = "", val proposal: String = "", val processed: String = "{}",
)

data class Sample(
    val life: String, val identity: String, val category: String, val title: String, val body: String,
    val conversation: String, val model: String, val kind: String, val feedback: Boolean, val id: Long,
    val channel: String? = null, val channelName: String? = null, val appLabel: String = "",
) {
    val searchableFields get() = (listOf(title, body) + conversationFields(conversation)).filter(String::isNotBlank)
    val classificationPremise get() = buildPremise(appLabel, channel, channelName, title, body, conversation)
}

@Dao
interface ArchiveDao {
    @Query("SELECT * FROM snapshots ORDER BY capturedAt DESC") fun observe(): Flow<List<Snapshot>>
    @Query("SELECT * FROM snapshots") suspend fun snapshots(): List<Snapshot>
    @Query("SELECT * FROM snapshots WHERE `key` = :key") suspend fun snapshotsByKey(key: String): List<Snapshot>
    @Query("SELECT * FROM snapshots WHERE life = :life") suspend fun snapshot(life: String): Snapshot?
    /** Notifications Soriche removed (Android confirmed the cancel) after [since], newest first. */
    @Query("""
        SELECT * FROM snapshots WHERE result = 'REMOVED' AND life IN
            (SELECT life FROM events WHERE kind = 'SELF_DISMISSED' AND at > :since)
        ORDER BY capturedAt DESC
    """) suspend fun removedSince(since: Long): List<Snapshot>
    @Upsert suspend fun put(snapshot: Snapshot)
    @Query("DELETE FROM snapshots WHERE life = :life") suspend fun delete(life: String)
    @Query("DELETE FROM snapshots") suspend fun clear()
    @Query("UPDATE snapshots SET result = 'REMOVAL_NOT_CONFIRMED' WHERE result = 'REMOVE_REQUESTED'") suspend fun failPendingRemovals()
    @Query("SELECT * FROM snapshots WHERE capturedAt < :cutoff") suspend fun expired(cutoff: Long): List<Snapshot>
    @Insert suspend fun event(event: Observation)
    @Query("SELECT * FROM events WHERE life = :life ORDER BY id") fun events(life: String): Flow<List<Observation>>
    @Query("DELETE FROM events WHERE at < :cutoff") suspend fun pruneEvents(cutoff: Long)
    @Query("SELECT COALESCE(MAX(id), 0) FROM events") suspend fun lastEvent(): Long
    @Query("""
        SELECT s.life, s.identity, s.category, s.title, s.body, s.conversation, s.model, e.kind, s.feedback, e.id,
            s.channel, s.channelName, s.appLabel
        FROM events e JOIN snapshots s ON e.life = s.life AND e.revision = s.revision
        WHERE e.at >= :cutoff AND s.category IS NOT NULL AND s.model IS NOT NULL AND s.observedFromPost = 1
            AND s.exceptionId IS NULL AND s.protected = 0 AND s.correctedCategory IS NULL AND s.result != 'UNCERTAIN' AND e.kind IN ('USER_DISMISSED', 'CLICK_REMOVED')
        ORDER BY e.id
    """) suspend fun samples(cutoff: Long): List<Sample>
    @Query("""
        SELECT * FROM snapshots WHERE correctedAt >= :cutoff AND correctedCategory IS NOT NULL
            AND identity = :identity AND channel IS :channel AND exceptionId IS NULL AND protected = 0
        ORDER BY correctedAt DESC
    """) suspend fun classificationCorrections(identity: String, channel: String?, cutoff: Long): List<Snapshot>

    @Query("""
        SELECT * FROM snapshots WHERE correctedAt >= :cutoff AND correctedCategory IS NOT NULL
            AND exceptionId IS NULL AND protected = 0
        ORDER BY correctedAt DESC
    """) suspend fun recentClassificationCorrections(cutoff: Long): List<Snapshot>

    @Query("SELECT * FROM configuration WHERE id = 0") suspend fun settings(): SettingsRow?
    @Query("SELECT * FROM configuration WHERE id = 0") fun observeSettings(): Flow<SettingsRow?>
    @Upsert suspend fun settings(row: SettingsRow)
    @Query("SELECT * FROM versions ORDER BY version DESC") fun history(): Flow<List<RuleVersion>>
    @Query("SELECT * FROM versions ORDER BY version DESC LIMIT 1") suspend fun latestVersion(): RuleVersion?
    @Query("SELECT * FROM versions WHERE version = :version") suspend fun version(version: Long): RuleVersion?
    @Insert suspend fun version(version: RuleVersion)
    @Query("UPDATE versions SET unread = 0 WHERE version = :version") suspend fun markRead(version: Long)
    @Query("DELETE FROM versions") suspend fun clearHistory()
    @Query("SELECT * FROM learning WHERE id = 0") suspend fun run(): LearningRun?
    @Query("SELECT * FROM learning WHERE id = 0") fun observeRun(): Flow<LearningRun?>
    @Upsert suspend fun run(run: LearningRun)
    @Insert suspend fun failure(failure: Failure)
    @Update suspend fun updateFailure(failure: Failure)
    @Query("SELECT * FROM failures WHERE task = :task AND kind = :kind ORDER BY at DESC LIMIT 1") suspend fun lastFailure(task: String, kind: String): Failure?
    @Query("SELECT * FROM failures ORDER BY at DESC LIMIT 100") fun observeFailures(): Flow<List<Failure>>
    @Query("""
        SELECT * FROM failures
        WHERE task = 'LEARNING' AND at > COALESCE(
            (SELECT MAX(at) FROM learning_log WHERE status IN ('APPLIED', 'SUGGESTED', 'REJECTED', 'UNCHANGED')), -1
        )
        ORDER BY at DESC, id DESC LIMIT 1
    """)
    fun observeCurrentLearningFailure(): Flow<Failure?>

    @Query("DELETE FROM failures WHERE at < :cutoff") suspend fun pruneFailures(cutoff: Long)
    @Query("DELETE FROM failures") suspend fun clearFailures()
    @Insert suspend fun learningLog(entry: LearningLog)
    @Query("SELECT * FROM learning_log ORDER BY at DESC LIMIT 200") fun observeLearningLog(): Flow<List<LearningLog>>
    @Query("DELETE FROM learning_log WHERE at < :cutoff") suspend fun pruneLearningLog(cutoff: Long)
    @Query("DELETE FROM learning_log WHERE id NOT IN (SELECT id FROM learning_log ORDER BY at DESC LIMIT 200)") suspend fun capLearningLog()
    @Query("DELETE FROM learning_log") suspend fun clearLearningLog()
    @Query("SELECT COUNT(*) FROM snapshots WHERE aiPending = 1") fun observePending(): Flow<Int>
    @Query("SELECT COUNT(*) FROM snapshots WHERE aiPending = 1") suspend fun pending(): Int
}

@Database(entities = [Snapshot::class, Observation::class, SettingsRow::class, RuleVersion::class, LearningRun::class, Failure::class, LearningLog::class],
    version = 8, exportSchema = true)
abstract class ArchiveDatabase : RoomDatabase() {
    abstract fun dao(): ArchiveDao
}

internal val archiveMigration1To2 = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE snapshots ADD COLUMN correctedCategory TEXT")
        db.execSQL("ALTER TABLE snapshots ADD COLUMN correctedAt INTEGER")
    }
}

internal val archiveMigration2To3 = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE snapshots ADD COLUMN groupConversation INTEGER")
    }
}

internal fun Snapshot.sameClassificationInput(other: Snapshot): Boolean =
    identity == other.identity && channel == other.channel && groupConversation == other.groupConversation &&
        fields.map(::normalized).let { values ->
            values.any(String::isNotBlank) && values == other.fields.map(::normalized)
        }

internal val archiveMigration3To4 = object : Migration(3, 4) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE snapshots ADD COLUMN aiPending INTEGER NOT NULL DEFAULT 0")
    }
}

internal val archiveMigration4To5 = object : Migration(4, 5) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE versions ADD COLUMN evidence TEXT")
    }
}

internal val archiveMigration5To6 = object : Migration(5, 6) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE snapshots ADD COLUMN channelName TEXT")
        db.execSQL("ALTER TABLE snapshots ADD COLUMN classificationRule TEXT")
    }
}

internal val archiveMigration6To7 = object : Migration(6, 7) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS `failures` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `at` INTEGER NOT NULL, " +
            "`task` TEXT NOT NULL, `stage` TEXT NOT NULL, `kind` TEXT NOT NULL, `code` INTEGER, `model` TEXT, `message` TEXT NOT NULL, " +
            "`count` INTEGER NOT NULL)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_failures_at` ON `failures` (`at`)")
    }
}

internal val archiveMigration7To8 = object : Migration(7, 8) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS `learning_log` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `at` INTEGER NOT NULL, " +
            "`status` TEXT NOT NULL, `summary` TEXT NOT NULL, `model` TEXT NOT NULL, `manual` INTEGER NOT NULL)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_learning_log_at` ON `learning_log` (`at`)")
    }
}

internal fun conversationFields(conversationJson: String): List<String> =
    JSONArray(conversationJson).objects().flatMap { msg ->
        listOf(msg.optString("sender"), msg.optString("text")).filter(String::isNotBlank)
    }

internal fun meaningfulChannelName(channelId: String?, channelName: String?): String? {
    val label = channelName?.trim()?.takeIf(String::isNotEmpty) ?: return null
    if (label != channelId) return label
    return label.takeIf { it.any { ch -> ch == ' ' || ch in '가'..'힣' || ch in 'ㄱ'..'ㆎ' } }
}

internal fun buildPremise(
    appLabel: String,
    channelId: String?,
    channelName: String?,
    title: String,
    body: String,
    conversationJson: String,
): String = (listOfNotNull(
    appLabel.takeIf(String::isNotBlank),
    meaningfulChannelName(channelId, channelName),
    title,
    body,
) + conversationFields(conversationJson))
    .filter(String::isNotBlank)
    .distinct()
    .joinToString("\n")
    .take(8_000)

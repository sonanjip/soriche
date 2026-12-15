package io.github.taehunkim.soriche.archive

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import io.github.taehunkim.ondolsaem.sdk.HostCallException
import io.github.taehunkim.ondolsaem.sdk.HostUnavailableException
import io.github.taehunkim.ondolsaem.sdk.OndolSaem
import io.github.taehunkim.soriche.R
import io.github.taehunkim.soriche.rules.ModelNotReady
import kotlinx.coroutines.TimeoutCancellationException

/**
 * One failed AI task (learning or classification). Holds the error's class and message only; it never holds a
 * notification's text, a prompt or a model's output. Repeats of the same task and kind within [MERGE_WINDOW] raise [count].
 */
@Entity(tableName = "failures", indices = [Index("at")])
data class Failure(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val at: Long,
    val task: String,
    val stage: String,
    val kind: String,
    val code: Int?,
    val model: String?,
    val message: String,
    val count: Int = 1,
) {
    companion object {
        const val MERGE_WINDOW = 10 * 60_000L
        const val LEARNING = "LEARNING"
        const val CLASSIFY = "CLASSIFY"
        const val DEFERRED = "DEFERRED"
    }
}

/**
 * One finished learning pass, including the ones that changed nothing, so the settings can show that learning ran.
 * [summary] is the validated [io.github.taehunkim.soriche.learning.LearningSummary] JSON (no copied notification text).
 */
@Entity(tableName = "learning_log", indices = [Index("at")])
data class LearningLog(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val at: Long,
    /** APPLIED, SUGGESTED, UNCHANGED, REJECTED, or SKIPPED_DISABLED / SKIPPED_EARLY / SKIPPED_NOT_ENOUGH for a pass you started. */
    val status: String,
    val summary: String,
    val model: String,
    val manual: Boolean,
)

/** Why a task failed. A [permanent] failure repeats on every try until something changes, so it is not retried with backoff. */
enum class FailureKind(val label: Int, val permanent: Boolean) {
    INPUT_TOO_LONG(R.string.failure_input_too_long, true),
    MODEL_NOT_READY(R.string.failure_model_not_ready, true),
    NOT_APPROVED(R.string.failure_not_approved, true),
    HOST_MISSING(R.string.failure_host_missing, true),
    HOST_OLD(R.string.failure_host_old, true),
    REJECTED(R.string.failure_rejected, true),
    BUSY(R.string.failure_busy, false),
    QUOTA(R.string.failure_quota, false),
    FOREGROUND_REQUIRED(R.string.failure_foreground, false),
    CONNECTION(R.string.failure_connection, false),
    TIMEOUT(R.string.failure_timeout, false),
    OTHER(R.string.failure_other, false);

    companion object {
        fun from(e: Throwable): FailureKind = when (e) {
            is TimeoutCancellationException -> TIMEOUT
            is ModelNotReady -> MODEL_NOT_READY
            is HostCallException -> when (e.code) {
                OndolSaem.Errors.INPUT_TOO_LONG, OndolSaem.Errors.BAD_INPUT -> INPUT_TOO_LONG
                OndolSaem.Errors.MODEL_NOT_READY -> MODEL_NOT_READY
                OndolSaem.Errors.NOT_APPROVED -> NOT_APPROVED
                OndolSaem.Errors.CLIENT_TOO_OLD -> HOST_OLD
                OndolSaem.Errors.MODEL_REJECTED, OndolSaem.Errors.MODEL_FAILED -> REJECTED
                OndolSaem.Errors.MODEL_BUSY -> BUSY
                OndolSaem.Errors.MODEL_QUOTA -> QUOTA
                OndolSaem.Errors.MODEL_FOREGROUND_REQUIRED -> FOREGROUND_REQUIRED
                else -> OTHER
            }
            is HostUnavailableException -> when (e.reason) {
                HostUnavailableException.Reason.NOT_INSTALLED -> HOST_MISSING
                HostUnavailableException.Reason.NOT_APPROVED, HostUnavailableException.Reason.NOT_ALLOWED -> NOT_APPROVED
                HostUnavailableException.Reason.HOST_TOO_OLD, HostUnavailableException.Reason.CLIENT_TOO_OLD -> HOST_OLD
                HostUnavailableException.Reason.NO_ANSWER -> CONNECTION
            }
            else -> OTHER
        }
    }
}

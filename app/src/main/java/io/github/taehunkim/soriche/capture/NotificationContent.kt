package io.github.taehunkim.soriche.capture

import android.app.Notification
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.graphics.drawable.Icon
import android.os.Build
import android.os.UserHandle
import android.os.UserManager
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat
import io.github.taehunkim.soriche.rules.AppIdentity
import io.github.taehunkim.soriche.rules.normalized
import org.json.JSONArray
import org.json.JSONObject

internal fun Context.identity(user: UserHandle, pkg: String): AppIdentity? =
    getSystemService(UserManager::class.java).getSerialNumberForUser(user)
        .takeIf { it >= 0 }?.let { AppIdentity(it, pkg) }

internal data class Content(
    val title: String, val body: String, val messages: JSONArray, val buttons: JSONArray,
    val format: String, val progress: Int?, val max: Int, val indeterminate: Boolean,
    val image: Any?, val protected: Boolean,
    /** MessagingStyle's own group flag (legacy: a conversation title); null when it is not a conversation. */
    val groupConversation: Boolean? = null,
) {
    val fields get() = listOf(title, body) + List(messages.length()) { messages.getJSONObject(it).getString("text") }
}

@Suppress("DEPRECATION")
internal fun readContent(context: Context, sbn: StatusBarNotification): Content {
    val n = sbn.notification
    val extras = n.extras
    val standardTitle = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
    val expandedTitle = extras.getCharSequence(Notification.EXTRA_TITLE_BIG)?.toString().orEmpty()
    val title = standardTitle.ifBlank { expandedTitle }
    val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
    val expanded = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString().orEmpty()
    val lines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)?.joinToString("\n").orEmpty()
    val body = listOf(expandedTitle.takeIf { it != title }.orEmpty(), expanded, lines, text)
        .filter { it.isNotBlank() }.distinct().joinToString("\n")
    val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(n)
    val chat = style?.messages.orEmpty()
    val messages = JSONArray(chat.map {
        JSONObject().put("text", it.text?.toString().orEmpty()).put("time", it.timestamp)
            .put("sender", it.person?.name?.toString().orEmpty())
    })
    val buttons = JSONArray(n.actions.orEmpty().map {
        JSONObject().put("title", it.title?.toString().orEmpty()).put("meaning", it.semanticAction)
            .put("input", !it.remoteInputs.isNullOrEmpty())
    })
    val max = extras.getInt(Notification.EXTRA_PROGRESS_MAX)
    val indeterminate = extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE)
    val picture = extras.getParcelable<android.os.Parcelable>(Notification.EXTRA_PICTURE)
        ?: if (Build.VERSION.SDK_INT >= 31) extras.getParcelable<android.os.Parcelable>(Notification.EXTRA_PICTURE_ICON) else null
    val messageImage = chat.lastOrNull { it.dataMimeType?.startsWith("image/") == true && it.dataUri?.scheme == "content" }
    val image = picture ?: messageImage?.dataUri
    val format = when {
        chat.isNotEmpty() -> "conversation"
        max > 0 || indeterminate -> "progress"
        image != null -> "image"
        n.contentView != null || n.bigContentView != null -> "custom"
        extras.containsKey(Notification.EXTRA_BIG_TEXT) -> "long"
        else -> "text"
    }
    val fields = listOf(title, body) + chat.map { it.text?.toString().orEmpty() }
    val blocked = !sbn.isClearable || n.flags and (
        Notification.FLAG_ONGOING_EVENT or Notification.FLAG_NO_CLEAR or Notification.FLAG_FOREGROUND_SERVICE or
            Notification.FLAG_GROUP_SUMMARY or Notification.FLAG_BUBBLE
        ) != 0 || (Build.VERSION.SDK_INT >= 31 && n.category == Notification.CATEGORY_MISSED_CALL) ||
        n.category in setOf(Notification.CATEGORY_CALL,
        Notification.CATEGORY_TRANSPORT, Notification.CATEGORY_ALARM, "sys", "service") ||
        extras.containsKey(Notification.EXTRA_MEDIA_SESSION) ||
        n.visibility == Notification.VISIBILITY_SECRET ||
        // The listener receives full content while the device is locked; real redaction is caught by looksRedacted.
        fields.all { it.isBlank() } || fields.any { looksRedacted(context, it) }
    return Content(title, body, messages, buttons, format,
        extras.getInt(Notification.EXTRA_PROGRESS).takeIf { max > 0 || indeterminate }, max, indeterminate, image, blocked,
        style?.isGroupConversation)
}

@Suppress("DiscouragedApi")
private fun looksRedacted(context: Context, text: String): Boolean {
    val system = context.resources.getIdentifier("redacted_notification_message", "string", "android")
    if (system != 0 && normalized(text) == normalized(context.resources.getString(system))) return true
    val value = normalized(text)
    return value in setOf("content hidden", "sensitive notification", "notification content hidden", "내용 숨김", "민감한 알림") ||
        "sensitive notification content hidden" in value || "민감한 알림 콘텐츠" in value
}

internal fun renderAsset(context: Context, source: Any?, edge: Int): Bitmap? = when (source) {
    is Bitmap -> {
        val scale = minOf(1f, edge.toFloat() / maxOf(source.width, source.height))
        val sized = Bitmap.createScaledBitmap(source, (source.width * scale).toInt().coerceAtLeast(1),
            (source.height * scale).toInt().coerceAtLeast(1), true)
        if (sized.config == Bitmap.Config.HARDWARE) sized.copy(Bitmap.Config.ARGB_8888, false) else sized
    }
    is android.net.Uri -> android.graphics.ImageDecoder.decodeBitmap(
        android.graphics.ImageDecoder.createSource(context.contentResolver, source)
    ) { decoder, info, _ ->
        val w = info.size.width
        val h = info.size.height
        val scale = minOf(1f, edge.toFloat() / maxOf(w, h))
        decoder.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
        decoder.setTargetSize((w * scale).toInt().coerceAtLeast(1), (h * scale).toInt().coerceAtLeast(1))
    }
    is Icon -> renderAsset(context, source.loadDrawable(context), edge)
    is Drawable -> {
        val w = source.intrinsicWidth.takeIf { it > 0 } ?: edge
        val h = source.intrinsicHeight.takeIf { it > 0 } ?: edge
        val scale = edge.toFloat() / maxOf(w, h)
        val bitmap = Bitmap.createBitmap((w * scale).toInt().coerceAtLeast(1),
            (h * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        source.setBounds(0, 0, bitmap.width, bitmap.height)
        source.draw(Canvas(bitmap))
        bitmap
    }
    else -> null
}

package io.github.taehunkim.soriche.demo

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Person
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.TextView

/** Posts one sample notification described by the broadcast extras. */
class PostReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val manager = context.getSystemService(NotificationManager::class.java)
        intent.getIntExtra("cancel", -1).takeIf { it >= 0 }?.let { manager.cancel(it); return }
        val channel = intent.getStringExtra("channel") ?: "messages"
        val channelName = context.getString(when (channel) {
            "promo" -> R.string.channel_promo
            "orders" -> R.string.channel_orders
            else -> R.string.channel_messages
        })
        manager.createNotificationChannel(NotificationChannel(channel, channelName, NotificationManager.IMPORTANCE_HIGH))
        val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val text = intent.getStringExtra("text").orEmpty()
        val id = intent.getIntExtra("id", (System.currentTimeMillis() % 100_000).toInt())
        val notification = Notification.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_sender)
            .setContentTitle(intent.getStringExtra("title").orEmpty())
            .setContentText(text)
            .setStyle(chatStyle(intent, text) ?: Notification.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setAutoCancel(true)
            // One group per notification: Android would otherwise bundle them under a summary of its own.
            .setGroup("sample-$id")
            .build()
        manager.notify(id, notification)
    }
}

/** `--es sender NAME` posts a chat (MessagingStyle); `--ez group true` makes it a group chat titled by `title`. */
private fun chatStyle(intent: Intent, text: String): Notification.Style? {
    val sender = intent.getStringExtra("sender") ?: return null
    val group = intent.getBooleanExtra("group", false)
    return Notification.MessagingStyle(Person.Builder().setName("Me").build())
        .setGroupConversation(group)
        .apply { if (group) conversationTitle = intent.getStringExtra("title") }
        .addMessage(text, System.currentTimeMillis(), Person.Builder().setName(sender).build())
}

class MainActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(TextView(this).apply { setText(R.string.sender_about); setPadding(48, 160, 48, 48); textSize = 18f })
    }
}

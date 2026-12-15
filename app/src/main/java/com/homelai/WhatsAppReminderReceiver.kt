package com.homelai.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import java.net.URLEncoder

class WhatsAppReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val phone = intent.getStringExtra("phone") ?: return
        val message = intent.getStringExtra("message") ?: return
        val channelId = "homelai_whatsapp_reminders"
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(
                NotificationChannel(channelId, "WhatsApp reminders", NotificationManager.IMPORTANCE_HIGH)
            )
        }
        val encoded = URLEncoder.encode(message, "UTF-8")
        val uri = Uri.parse("https://wa.me/$phone?text=$encoded")
        val openChat = Intent(Intent.ACTION_VIEW, uri)
        val pending = PendingIntent.getActivity(
            context, 8041, openChat,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = if (Build.VERSION.SDK_INT >= 26) {
            Notification.Builder(context, channelId)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(context)
        }.setSmallIcon(android.R.drawable.ic_dialog_email)
            .setContentTitle("HomelAI: пора написать в WhatsApp")
            .setContentText("Нажми, чтобы открыть чат с подготовленным сообщением.")
            .setContentIntent(pending)
            .setAutoCancel(true)
            .build()
        manager.notify(8040, notification)
    }
}

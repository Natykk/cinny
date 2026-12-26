package io.github.natykk.cinny;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Intent;
import android.util.Log;

import org.json.JSONException;
import org.json.JSONObject;
import org.unifiedpush.android.connector.FailedReason;
import org.unifiedpush.android.connector.PushService;
import org.unifiedpush.android.connector.data.PushEndpoint;
import org.unifiedpush.android.connector.data.PushMessage;

import java.nio.charset.StandardCharsets;

/** Receives Matrix pushes in the "event_id_only" format: no sender and no content. */
public class CinnyPushService extends PushService {

    static final String EXTRA_ROOM_ID = "io.github.natykk.cinny.ROOM_ID";
    private static final String CHANNEL = "messages";
    private static final String TAG = "CinnyPush";

    @Override
    public void onNewEndpoint(PushEndpoint endpoint, String instance) {
        UnifiedPushPlugin.emitEndpoint(endpoint.getUrl());
    }

    @Override
    public void onMessage(PushMessage message, String instance) {
        NotificationManager manager = getSystemService(NotificationManager.class);
        try {
            JSONObject push = new JSONObject(new String(message.getContent(), StandardCharsets.UTF_8))
                .getJSONObject("notification");
            String roomId = push.optString("room_id");
            if (push.optString("event_id").isEmpty() || roomId.isEmpty()) {
                JSONObject counts = push.optJSONObject("counts");
                if (counts == null || counts.optInt("unread") == 0) manager.cancelAll();
                return;
            }
            if (UnifiedPushPlugin.isForeground()) return;
            show(manager, roomId);
        } catch (JSONException e) {
            Log.w(TAG, "Unreadable push message", e);
        }
    }

    private void show(NotificationManager manager, String roomId) {
        manager.createNotificationChannel(
            new NotificationChannel(CHANNEL, "Messages", NotificationManager.IMPORTANCE_HIGH)
        );
        int id = roomId.hashCode();
        Intent intent = new Intent(this, MainActivity.class)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(EXTRA_ROOM_ID, roomId);
        PendingIntent open = PendingIntent.getActivity(
            this, id, intent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );
        manager.notify(id, new Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_message)
            .setContentTitle("Cinny")
            .setContentText("Nouveau message")
            .setContentIntent(open)
            .setAutoCancel(true)
            .build());
    }

    @Override
    public void onRegistrationFailed(FailedReason reason, String instance) {
        Log.w(TAG, "Registration failed: " + reason);
    }

    @Override
    public void onUnregistered(String instance) {
        Log.i(TAG, "Unregistered");
    }
}

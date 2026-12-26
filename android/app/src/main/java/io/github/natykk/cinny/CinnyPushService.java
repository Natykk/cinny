package io.github.natykk.cinny;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.util.Log;

import org.json.JSONException;
import org.json.JSONObject;
import org.unifiedpush.android.connector.FailedReason;
import org.unifiedpush.android.connector.PushService;
import org.unifiedpush.android.connector.data.PushEndpoint;
import org.unifiedpush.android.connector.data.PushMessage;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Receives Matrix pushes in the "event_id_only" format: the gateway only sees identifiers,
 * the sender and content are fetched from the homeserver.
 */
public class CinnyPushService extends PushService {

    static final String EXTRA_ROOM_ID = "io.github.natykk.cinny.ROOM_ID";
    private static final String CHANNEL = "messages";
    private static final String TAG = "CinnyPush";
    private static final String TEST_EVENT_ID = "$cinny-test";
    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();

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
            String eventId = push.optString("event_id");
            if (eventId.isEmpty() || roomId.isEmpty()) {
                JSONObject counts = push.optJSONObject("counts");
                if (counts == null || counts.optInt("unread") == 0) manager.cancelAll();
                return;
            }
            if (TEST_EVENT_ID.equals(eventId)) {
                show(manager, null, "Cinny", "Notification de test reçue");
                return;
            }
            if (UnifiedPushPlugin.isForeground()) return;
            // Notify right away, then complete the notification once the event is fetched.
            show(manager, roomId, "Cinny", "Nouveau message");
            EXECUTOR.execute(() -> showContent(manager, roomId, eventId));
        } catch (JSONException e) {
            Log.w(TAG, "Unreadable push message", e);
        }
    }

    static SharedPreferences session(Context context) {
        return context.getSharedPreferences("cinny_push", Context.MODE_PRIVATE);
    }

    private void showContent(NotificationManager manager, String roomId, String eventId) {
        try {
            String room = "rooms/" + Uri.encode(roomId);
            JSONObject event = get(room + "/event/" + Uri.encode(eventId));
            String sender = event.getString("sender");
            String name = optGet(room + "/state/m.room.member/" + Uri.encode(sender), "displayname", sender);
            String title = optGet(room + "/state/m.room.name", "name", name);
            String body = "m.room.encrypted".equals(event.getString("type"))
                ? "Message chiffré"
                : event.getJSONObject("content").optString("body", "Nouveau message");
            show(manager, roomId, title, name + " : " + body);
        } catch (IOException | JSONException e) {
            Log.w(TAG, "Could not fetch the event", e);
        }
    }

    private String optGet(String path, String key, String fallback) {
        try {
            String value = get(path).optString(key);
            return value.isEmpty() ? fallback : value;
        } catch (IOException | JSONException e) {
            return fallback;
        }
    }

    private JSONObject get(String path) throws IOException, JSONException {
        SharedPreferences session = session(this);
        String baseUrl = session.getString("baseUrl", null);
        if (baseUrl == null) throw new IOException("No session");
        URL url = new URL(new URL(baseUrl), "/_matrix/client/v3/" + path);
        HttpURLConnection connection = (HttpURLConnection) url.openConnection();
        connection.setRequestProperty("Authorization", "Bearer " + session.getString("accessToken", ""));
        connection.setConnectTimeout(8000);
        connection.setReadTimeout(8000);
        try (InputStream input = connection.getInputStream()) {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            for (int read = input.read(buffer); read != -1; read = input.read(buffer)) {
                output.write(buffer, 0, read);
            }
            return new JSONObject(new String(output.toByteArray(), StandardCharsets.UTF_8));
        } finally {
            connection.disconnect();
        }
    }

    private void show(NotificationManager manager, String roomId, String title, String text) {
        manager.createNotificationChannel(
            new NotificationChannel(CHANNEL, "Messages", NotificationManager.IMPORTANCE_HIGH)
        );
        int id = roomId == null ? 0 : roomId.hashCode();
        Intent intent = new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        if (roomId != null) intent.putExtra(EXTRA_ROOM_ID, roomId);
        PendingIntent open = PendingIntent.getActivity(
            this, id, intent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );
        manager.notify(id, new Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_message)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(new Notification.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .build());
    }

    @Override
    public void onRegistrationFailed(FailedReason reason, String instance) {
        Log.w(TAG, "Registration failed: " + reason);
        UnifiedPushPlugin.emitFailure(reason.name());
    }

    @Override
    public void onUnregistered(String instance) {
        Log.i(TAG, "Unregistered");
    }
}

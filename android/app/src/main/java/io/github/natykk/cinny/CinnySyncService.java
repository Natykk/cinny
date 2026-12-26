package io.github.natykk.cinny;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.net.Uri;
import android.os.IBinder;
import android.os.PowerManager;
import android.util.Log;

import androidx.core.content.ServiceCompat;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.net.URLEncoder;

/**
 * Fallback push path when no UnifiedPush distributor is installed:
 * a foreground service keeps a long-poll /sync with the homeserver and
 * posts notifications itself. Started when the app is paused, stopped
 * when it comes back (the WebView sync takes over).
 */
public class CinnySyncService extends Service {

    private static final String TAG = "CinnySync";
    private static final String STATUS_CHANNEL = "cinny_background";
    private static final String MESSAGES_CHANNEL = "messages";
    private static final int STATUS_ID = 1;
    private static final long SYNC_TIMEOUT_MS = 30000;
    private static final long RETRY_DELAY_MS = 10000;
    /** One event per room is enough: we only need the current sync position. */
    private static final String FILTER =
        "{\"room\":{\"timeline\":{\"limit\":1}},\"account_data\":{},\"presence\":{}}";

    private volatile boolean running;
    private volatile HttpURLConnection currentRequest;
    private String baseUrl;
    private PowerManager.WakeLock wakeLock;
    private Thread loop;

    @Override
    public void onCreate() {
        super.onCreate();
        running = true;
        loop = new Thread(this::runLoop, "CinnySyncLoop");
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        ServiceCompat.startForeground(
            this,
            STATUS_ID,
            buildStatusNotification(),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        );
        if (UnifiedPushPlugin.isForeground()) {
            // The app is visible, the WebView sync handles everything.
            stopSelf();
            return START_NOT_STICKY;
        }
        if (!loop.isAlive()) loop.start();
        return START_STICKY;
    }

    @Override
    public void onTimeout(int startId) {
        // Android 15+ caps dataSync foreground services at a few hours per day.
        Log.w(TAG, "Foreground service time limit reached");
        stopSelf();
    }

    @Override
    public void onDestroy() {
        running = false;
        if (loop != null) loop.interrupt();
        HttpURLConnection request = currentRequest;
        if (request != null) request.disconnect();
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void runLoop() {
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "cinny:sync");
        wakeLock.setReferenceCounted(false);
        wakeLock.acquire();
        while (running) {
            SharedPreferences session = CinnyPushService.session(this);
            baseUrl = session.getString("baseUrl", null);
            if (baseUrl == null) {
                Log.w(TAG, "No session, stopping");
                stopSelf();
                return;
            }
            try {
                String since = session.getString("sync_since", null);
                String query = "timeout=" + (since == null ? 0 : SYNC_TIMEOUT_MS)
                    + "&filter=" + URLEncoder.encode(FILTER, "UTF-8")
                    + (since == null ? "" : "&since=" + URLEncoder.encode(since, "UTF-8"));
                JSONObject body = get("_matrix/client/v3/sync?" + query);
                session.edit().putString("sync_since", body.getString("next_batch")).apply();
                notifyRooms(session, body);
            } catch (IOException | JSONException e) {
                Log.w(TAG, "Sync failed, retrying", e);
                // A stored token can expire after a long offline period: start over.
                session.edit().remove("sync_since").apply();
                sleep(RETRY_DELAY_MS);
            }
        }
    }

    private void notifyRooms(SharedPreferences session, JSONObject body) {
        JSONObject rooms = body.optJSONObject("rooms");
        if (rooms == null) return;
        String me = session.getString("userId", "");

        JSONObject invite = rooms.optJSONObject("invite");
        if (invite != null) {
            for (String roomId : invite.keySet()) {
                show(this, roomId, "Cinny", "Invitation à rejoindre un salon");
            }
        }

        JSONObject join = rooms.optJSONObject("join");
        if (join == null) return;
        for (String roomId : join.keySet()) {
            JSONObject room = join.optJSONObject(roomId);
            JSONObject timeline = room == null ? null : room.optJSONObject("timeline");
            JSONArray events = timeline == null ? null : timeline.optJSONArray("events");
            if (events == null) continue;
            for (int i = 0; i < events.length(); i++) {
                JSONObject event = events.optJSONObject(i);
                if (event == null) continue;
                String sender = event.optString("sender");
                if (sender.isEmpty() || sender.equals(me)) continue;
                String type = event.optString("type");
                if ("m.room.message".equals(type)) {
                    JSONObject content = event.optJSONObject("content");
                    String text = content == null
                        ? "Nouveau message"
                        : content.optString("body", "Nouveau message");
                    notifyMessage(roomId, sender, text);
                } else if ("m.room.encrypted".equals(type)) {
                    notifyMessage(roomId, sender, "Message chiffré");
                }
            }
        }
    }

    private void notifyMessage(String roomId, String sender, String text) {
        String member = "rooms/" + Uri.encode(roomId) + "/state/m.room.member/" + Uri.encode(sender);
        String name = optGet(member, "displayname", sender);
        String title = optGet("rooms/" + Uri.encode(roomId) + "/state/m.room.name", "name", name);
        show(this, roomId, title, name + " : " + text);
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
        URL url = new URL(new URL(baseUrl), path);
        HttpURLConnection connection = (HttpURLConnection) url.openConnection();
        currentRequest = connection;
        connection.setRequestProperty(
            "Authorization",
            "Bearer " + CinnyPushService.session(this).getString("accessToken", ""));
        connection.setConnectTimeout(15000);
        // Must exceed the long-poll timeout, plus some margin.
        connection.setReadTimeout((int) (SYNC_TIMEOUT_MS + 15000));
        try (InputStream input = connection.getInputStream()) {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            for (int read = input.read(buffer); read != -1; read = input.read(buffer)) {
                output.write(buffer, 0, read);
            }
            return new JSONObject(new String(output.toByteArray(), StandardCharsets.UTF_8));
        } finally {
            connection.disconnect();
            currentRequest = null;
        }
    }

    private Notification buildStatusNotification() {
        NotificationManager manager = getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(
            STATUS_CHANNEL, "Connexion en arrière-plan", NotificationManager.IMPORTANCE_MIN));
        PendingIntent open = PendingIntent.getActivity(
            this, 0, new Intent(this, MainActivity.class),
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, STATUS_CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_message)
            .setContentTitle("Cinny")
            .setContentText("Connecté en arrière-plan")
            .setContentIntent(open)
            .setOngoing(true)
            .setShowWhen(false)
            .build();
    }

    /** Posts a message notification. Also used by UnifiedPushPlugin for the embedded test. */
    static void show(Context context, String roomId, String title, String text) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(
            MESSAGES_CHANNEL, "Messages", NotificationManager.IMPORTANCE_HIGH));
        int id = roomId == null ? 0 : roomId.hashCode();
        Intent intent = new Intent(context, MainActivity.class)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        if (roomId != null) intent.putExtra(CinnyPushService.EXTRA_ROOM_ID, roomId);
        PendingIntent open = PendingIntent.getActivity(
            context, id, intent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        manager.notify(id, new Notification.Builder(context, MESSAGES_CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_message)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(new Notification.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .build());
    }

    private void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}

package io.github.natykk.cinny;

import android.Manifest;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;

import androidx.core.content.ContextCompat;

import com.getcapacitor.JSObject;
import com.getcapacitor.PermissionState;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import com.getcapacitor.annotation.Permission;
import com.getcapacitor.annotation.PermissionCallback;

import org.unifiedpush.android.connector.UnifiedPush;

import java.util.List;

@CapacitorPlugin(
    name = "UnifiedPush",
    permissions = @Permission(alias = "notifications", strings = { Manifest.permission.POST_NOTIFICATIONS })
)
public class UnifiedPushPlugin extends Plugin {

    static final String INSTANCE = "default";
    private static final String NTFY = "io.heckel.ntfy";
    /** Push mode, persisted so the service survives an app restart. */
    private static final String MODE_UP = "up";
    private static final String MODE_EMBEDDED = "embedded";

    private static volatile UnifiedPushPlugin current;
    private static volatile boolean foreground;

    static boolean isForeground() {
        return foreground;
    }

    static void emitEndpoint(String url) {
        UnifiedPushPlugin plugin = current;
        if (plugin == null) return;
        plugin.notifyListeners("endpoint", new JSObject().put("url", url), true);
    }

    static void emitFailure(String reason) {
        UnifiedPushPlugin plugin = current;
        if (plugin == null) return;
        plugin.notifyListeners("registrationFailed", new JSObject().put("reason", reason), true);
    }

    @Override
    public void load() {
        current = this;
        openRoomFrom(getActivity().getIntent());
    }

    @Override
    protected void handleOnNewIntent(Intent intent) {
        openRoomFrom(intent);
    }

    @Override
    protected void handleOnResume() {
        foreground = true;
        // The WebView sync takes over while the app is visible.
        if (MODE_EMBEDDED.equals(getMode())) stopSyncService();
    }

    @Override
    protected void handleOnPause() {
        foreground = false;
        // No distributor: keep receiving messages with our own sync service.
        if (MODE_EMBEDDED.equals(getMode())) startSyncService();
    }

    private void openRoomFrom(Intent intent) {
        if (intent == null) return;
        String roomId = intent.getStringExtra(CinnyPushService.EXTRA_ROOM_ID);
        if (roomId == null) return;
        intent.removeExtra(CinnyPushService.EXTRA_ROOM_ID);
        notifyListeners("openRoom", new JSObject().put("roomId", roomId), true);
    }

    @PluginMethod
    public void register(PluginCall call) {
        if (Build.VERSION.SDK_INT >= 33 && getPermissionState("notifications") != PermissionState.GRANTED) {
            requestPermissionForAlias("notifications", call, "onPermission");
            return;
        }
        registerWithDistributor(call);
    }

    @PermissionCallback
    private void onPermission(PluginCall call) {
        if (getPermissionState("notifications") != PermissionState.GRANTED) {
            call.reject("Notification permission denied");
            return;
        }
        registerWithDistributor(call);
    }

    /**
     * Like Element X: pick a distributor explicitly, then register.
     * Without any distributor installed, fall back to the embedded sync service.
     */
    private void registerWithDistributor(PluginCall call) {
        List<String> distributors = UnifiedPush.getDistributors(getContext());
        if (distributors.isEmpty()) {
            setMode(MODE_EMBEDDED);
            // The service starts on pause; only start it now if already in background.
            if (!foreground) startSyncService();
            call.resolve(new JSObject().put("distributor", MODE_EMBEDDED));
            return;
        }
        String distributor = UnifiedPush.getSavedDistributor(getContext());
        if (distributor == null || !distributors.contains(distributor)) {
            distributor = distributors.contains(NTFY) ? NTFY : distributors.get(0);
        }
        UnifiedPush.saveDistributor(getContext(), distributor);
        UnifiedPush.register(getContext(), INSTANCE, null, null);
        setMode(MODE_UP);
        call.resolve(new JSObject().put("distributor", distributor));
    }

    private String getMode() {
        return CinnyPushService.session(getContext()).getString("push_mode", null);
    }

    private void setMode(String mode) {
        SharedPreferences.Editor editor = CinnyPushService.session(getContext()).edit();
        if (mode == null) {
            editor.remove("push_mode");
        } else {
            editor.putString("push_mode", mode);
        }
        editor.apply();
    }

    private void startSyncService() {
        if (CinnyPushService.session(getContext()).getString("baseUrl", null) == null) return;
        ContextCompat.startForegroundService(
            getContext(), new Intent(getContext(), CinnySyncService.class));
    }

    private void stopSyncService() {
        getContext().stopService(new Intent(getContext(), CinnySyncService.class));
    }

    /** Lets the sync service and push service work while the app is closed. */
    @PluginMethod
    public void setSession(PluginCall call) {
        String baseUrl = call.getString("baseUrl");
        String accessToken = call.getString("accessToken");
        String userId = call.getString("userId");
        if (baseUrl == null || accessToken == null) {
            call.reject("baseUrl and accessToken are required");
            return;
        }
        CinnyPushService.session(getContext()).edit()
            .putString("baseUrl", baseUrl)
            .putString("accessToken", accessToken)
            .putString("userId", userId == null ? "" : userId)
            .apply();
        call.resolve();
    }

    /** Posts a local notification, to test the embedded mode without any gateway. */
    @PluginMethod
    public void testNotification(PluginCall call) {
        if (Build.VERSION.SDK_INT >= 33 && getPermissionState("notifications") != PermissionState.GRANTED) {
            call.reject("Notification permission denied");
            return;
        }
        CinnySyncService.show(getContext(), null, "Cinny", "Notification de test reçue");
        call.resolve();
    }

    @PluginMethod
    public void unregister(PluginCall call) {
        UnifiedPush.unregister(getContext(), INSTANCE);
        stopSyncService();
        CinnyPushService.session(getContext()).edit().clear().apply();
        call.resolve();
    }
}

package io.github.natykk.cinny;

import android.Manifest;
import android.content.Intent;
import android.os.Build;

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
    }

    @Override
    protected void handleOnPause() {
        foreground = false;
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

    /** Like Element X: pick a distributor explicitly, then register. */
    private void registerWithDistributor(PluginCall call) {
        List<String> distributors = UnifiedPush.getDistributors(getContext());
        if (distributors.isEmpty()) {
            call.reject("Aucun distributeur UnifiedPush détecté : installez ntfy");
            return;
        }
        String distributor = UnifiedPush.getSavedDistributor(getContext());
        if (distributor == null || !distributors.contains(distributor)) {
            distributor = distributors.contains(NTFY) ? NTFY : distributors.get(0);
        }
        UnifiedPush.saveDistributor(getContext(), distributor);
        UnifiedPush.register(getContext(), INSTANCE, null, null);
        call.resolve(new JSObject().put("distributor", distributor));
    }

    /** Lets the push service fetch the content of an event while the app is closed. */
    @PluginMethod
    public void setSession(PluginCall call) {
        String baseUrl = call.getString("baseUrl");
        String accessToken = call.getString("accessToken");
        if (baseUrl == null || accessToken == null) {
            call.reject("baseUrl and accessToken are required");
            return;
        }
        CinnyPushService.session(getContext()).edit()
            .putString("baseUrl", baseUrl)
            .putString("accessToken", accessToken)
            .apply();
        call.resolve();
    }

    @PluginMethod
    public void unregister(PluginCall call) {
        UnifiedPush.unregister(getContext(), INSTANCE);
        CinnyPushService.session(getContext()).edit().clear().apply();
        call.resolve();
    }
}

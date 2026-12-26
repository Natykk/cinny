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

import kotlin.Unit;

@CapacitorPlugin(
    name = "UnifiedPush",
    permissions = @Permission(alias = "notifications", strings = { Manifest.permission.POST_NOTIFICATIONS })
)
public class UnifiedPushPlugin extends Plugin {

    static final String INSTANCE = "default";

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

    private void registerWithDistributor(PluginCall call) {
        UnifiedPush.tryUseCurrentOrDefaultDistributor(getActivity(), success -> {
            if (!success) {
                List<String> distributors = UnifiedPush.getDistributors(getContext());
                if (distributors.isEmpty()) {
                    call.reject("No UnifiedPush distributor installed (ntfy for example)");
                    return Unit.INSTANCE;
                }
                UnifiedPush.saveDistributor(getContext(), distributors.get(0));
            }
            UnifiedPush.register(getContext(), INSTANCE, null, null);
            call.resolve();
            return Unit.INSTANCE;
        });
    }

    @PluginMethod
    public void unregister(PluginCall call) {
        UnifiedPush.unregister(getContext(), INSTANCE);
        call.resolve();
    }
}

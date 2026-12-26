import { useEffect, useRef } from 'react';
import { Capacitor, PluginListenerHandle, registerPlugin } from '@capacitor/core';
import { postPushersSet } from 'neurone/lib/api/matrix/client/v3/pushers';
import { PusherData } from 'neurone/lib/api/types';
import { useClient } from '../../hooks/useClient';
import { useRoomNavigate } from '../../hooks/useRoomNavigate';
import { useSetting } from '../../state/hooks/settings';

type UnifiedPushPlugin = {
  register(): Promise<void>;
  unregister(): Promise<void>;
  addListener(
    event: 'endpoint',
    listener: (data: { url: string }) => void
  ): Promise<PluginListenerHandle>;
  addListener(
    event: 'openRoom',
    listener: (data: { roomId: string }) => void
  ): Promise<PluginListenerHandle>;
};

const UnifiedPush = registerPlugin<UnifiedPushPlugin>('UnifiedPush');

const APP_ID = 'io.github.natykk.cinny.android';
const PUSHKEY_STORAGE = 'android_pushkey';
const PUBLIC_GATEWAY = 'https://matrix.gateway.unifiedpush.org/_matrix/push/v1/notify';

// A push server such as ntfy can act as its own Matrix gateway.
const findGateway = async (endpoint: string): Promise<string> => {
  const url = new URL('/_matrix/push/v1/notify', endpoint).href;
  try {
    const body = await (await fetch(url)).json();
    if (body?.unifiedpush?.gateway === 'matrix') return url;
  } catch {
    // no gateway on the push server
  }
  return PUBLIC_GATEWAY;
};

export function AndroidPushNotifications() {
  const ct = useClient();
  const [showNotifications] = useSetting('showNotifications');
  const { navigateRoom } = useRoomNavigate();
  const navigateRef = useRef(navigateRoom);
  navigateRef.current = navigateRoom;

  useEffect(() => {
    if (!Capacitor.isNativePlatform()) return undefined;
    const listener = UnifiedPush.addListener('openRoom', ({ roomId }) => {
      navigateRef.current(roomId);
    });
    return () => {
      listener.then((l) => l.remove());
    };
  }, []);

  useEffect(() => {
    if (!Capacitor.isNativePlatform()) return undefined;

    if (!showNotifications) {
      const pushkey = localStorage.getItem(PUSHKEY_STORAGE);
      if (pushkey) {
        ct.requestAuthJSON(postPushersSet({ body: { pushkey, app_id: APP_ID, kind: null } }))
          .then(() => localStorage.removeItem(PUSHKEY_STORAGE))
          .then(() => UnifiedPush.unregister())
          .catch((e) => console.warn('Failed to disable push notifications', e));
      }
      return undefined;
    }

    const listener = UnifiedPush.addListener('endpoint', async ({ url }) => {
      try {
        await ct.requestAuthJSON(
          postPushersSet({
            body: {
              kind: 'http',
              app_id: APP_ID,
              pushkey: url,
              app_display_name: 'Cinny',
              device_display_name: 'Android',
              lang: navigator.language,
              data: {
                url: await findGateway(url),
                format: 'event_id_only',
              } as PusherData,
              append: false,
            },
          })
        );
        localStorage.setItem(PUSHKEY_STORAGE, url);
      } catch (e) {
        console.warn('Failed to set the pusher', e);
      }
    });
    listener
      .then(() => UnifiedPush.register())
      .catch((e) => console.warn('Push notifications unavailable', e));

    return () => {
      listener.then((l) => l.remove());
    };
  }, [ct, showNotifications]);

  return null;
}

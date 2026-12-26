import { useEffect, useRef } from 'react';
import { atom, useAtomValue, useSetAtom } from 'jotai';
import { Capacitor, PluginListenerHandle, registerPlugin } from '@capacitor/core';
import { postPushersSet } from 'neurone/lib/api/matrix/client/v3/pushers';
import { PusherData } from 'neurone/lib/api/types';
import { useClient } from '../../hooks/useClient';
import { useRoomNavigate } from '../../hooks/useRoomNavigate';
import { useSetting } from '../../state/hooks/settings';

type UnifiedPushPlugin = {
  register(): Promise<{ distributor: string }>;
  unregister(): Promise<void>;
  setSession(session: {
    baseUrl: string;
    accessToken: string;
    userId?: string;
  }): Promise<void>;
  testNotification(): Promise<void>;
  addListener(
    event: 'endpoint',
    listener: (data: { url: string }) => void
  ): Promise<PluginListenerHandle>;
  addListener(
    event: 'registrationFailed',
    listener: (data: { reason: string }) => void
  ): Promise<PluginListenerHandle>;
  addListener(
    event: 'openRoom',
    listener: (data: { roomId: string }) => void
  ): Promise<PluginListenerHandle>;
};

const UnifiedPush = registerPlugin<UnifiedPushPlugin>('UnifiedPush');

const APP_ID = 'io.github.natykk.cinny.android';
const PUSHKEY_STORAGE = 'android_pushkey';
const GATEWAY_STORAGE = 'android_push_gateway';
const PUBLIC_GATEWAY = 'https://matrix.gateway.unifiedpush.org/_matrix/push/v1/notify';
const ENDPOINT_TIMEOUT_MS = 30000;

export type PushStatus = { error: boolean; message: string };
export const pushStatusAtom = atom<PushStatus>({ error: false, message: 'En attente' });
export const pushRetryAtom = atom(0);

/** Sends a fake notification through the gateway, as the homeserver would. */
export const sendTestPush = async (): Promise<void> => {
  const pushkey = localStorage.getItem(PUSHKEY_STORAGE);
  const gateway = localStorage.getItem(GATEWAY_STORAGE);
  if (!pushkey || !gateway) {
    // Embedded mode: no gateway involved, ask the native side directly.
    await UnifiedPush.testNotification();
    return;
  }
  const response = await fetch(gateway, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({
      notification: {
        event_id: '$cinny-test',
        room_id: '!cinny-test:invalid',
        counts: { unread: 1 },
        devices: [{ app_id: APP_ID, pushkey }],
      },
    }),
  });
  if (!response.ok) throw new Error(`La passerelle répond ${response.status}`);
  const body = await response.json();
  if (body.rejected?.length) throw new Error('La passerelle rejette cette adresse');
};

const errorMessage = (e: unknown): string => (e instanceof Error ? e.message : String(e));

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
  const setStatus = useSetAtom(pushStatusAtom);
  const retry = useAtomValue(pushRetryAtom);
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
          .catch((e) => console.warn('Failed to remove pusher', e));
      }
      // Also stops the embedded sync service.
      UnifiedPush.unregister()
        .then(() => setStatus({ error: false, message: 'Désactivé' }))
        .catch((e) => console.warn('Failed to disable push notifications', e));
      return undefined;
    }

    let timeout: number | undefined;
    const fail = (message: string) => {
      window.clearTimeout(timeout);
      setStatus({ error: true, message });
    };

    const onEndpoint = UnifiedPush.addListener('endpoint', async ({ url }) => {
      window.clearTimeout(timeout);
      try {
        const gateway = await findGateway(url);
        const response = await ct.requestAuthJSON(
          postPushersSet({
            body: {
              kind: 'http',
              app_id: APP_ID,
              pushkey: url,
              app_display_name: 'Cinny',
              device_display_name: 'Android',
              lang: navigator.language,
              data: { url: gateway, format: 'event_id_only' } as PusherData,
              append: false,
            },
          })
        );
        if (!response.ok) throw new Error(`Le serveur refuse le pusher (${response.status})`);
        localStorage.setItem(PUSHKEY_STORAGE, url);
        localStorage.setItem(GATEWAY_STORAGE, gateway);
        setStatus({ error: false, message: `Actif via ${new URL(url).host}` });
      } catch (e) {
        fail(errorMessage(e));
      }
    });
    const onFailure = UnifiedPush.addListener('registrationFailed', ({ reason }) => {
      fail(`Le distributeur refuse l'enregistrement (${reason})`);
    });

    setStatus({ error: false, message: 'Enregistrement…' });
    Promise.all([onEndpoint, onFailure])
      .then(async () => {
        await UnifiedPush.setSession({
          baseUrl: ct.session.baseUrl,
          accessToken: ct.session.accessToken,
          userId: ct.session.userId,
        });
        const { distributor } = await UnifiedPush.register();
        if (distributor === 'embedded') {
          // No UnifiedPush distributor: the app keeps its own background sync.
          setStatus({ error: false, message: 'Actif (service intégré)' });
          return;
        }
        timeout = window.setTimeout(
          () => fail(`Aucune adresse reçue de ${distributor}`),
          ENDPOINT_TIMEOUT_MS
        );
      })
      .catch((e) => fail(errorMessage(e)));

    return () => {
      window.clearTimeout(timeout);
      onEndpoint.then((l) => l.remove());
      onFailure.then((l) => l.remove());
    };
  }, [ct, showNotifications, retry, setStatus]);

  return null;
}

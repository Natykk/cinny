/*
Cinny Project
Copyright 2021-present Ajay Bura
SPDX-License-Identifier: AGPL-3.0-only
https://cinny.in

Please see LICENSE file in root of repository for full details.
*/

import React, { useCallback } from 'react';
import { Capacitor } from '@capacitor/core';
import { Box, Text, Switch, Button, color, Spinner } from 'folds';
import { postPushersSet } from 'neurone/lib/api/matrix/client/v3/pushers';
import { PusherData } from 'neurone/lib/api/types';
import { useAtomValue, useSetAtom } from 'jotai';
import { SequenceCard } from '../../../components/sequence-card';
import { SequenceCardStyle } from '../styles.css';
import { SettingTile } from '../../../components/setting-tile';
import { useClientConfig } from '../../../hooks/useClientConfig';
import { useSetting } from '../../../state/hooks/settings';
import { getNotificationState, usePermissionState } from '../../../hooks/usePermission';
import { useEmailNotifications } from '../../../hooks/useEmailNotifications';
import { AsyncStatus, useAsyncCallback } from '../../../hooks/useAsyncCallback';
import { useClient } from '../../../hooks/useClient';
import {
  pushRetryAtom,
  pushStatusAtom,
  sendTestPush,
} from '../../../pages/client/AndroidPushNotifications';

function EmailNotification() {
  const ct = useClient();
  const [result, refreshResult] = useEmailNotifications();

  const [setState, setEnable] = useAsyncCallback(
    useCallback(
      async (email: string, enable: boolean) => {
        if (enable) {
          await ct.requestAuthJSON(
            postPushersSet({
              body: {
                kind: 'email',
                app_id: 'm.email',
                pushkey: email,
                app_display_name: 'Email Notifications',
                device_display_name: email,
                lang: 'en',
                data: {
                  brand: 'Cinny', // brand field is not in spec.
                } as PusherData,
                append: true,
              },
            })
          );
          return;
        }
        await ct.requestAuthJSON(
          postPushersSet({
            body: {
              pushkey: email,
              app_id: 'm.email',
              kind: null,
            },
          })
        );
      },
      [ct]
    )
  );

  const handleChange = (value: boolean) => {
    if (result && result.email) {
      setEnable(result.email, value).then(() => {
        refreshResult();
      });
    }
  };

  return (
    <SettingTile
      title="Email Notification"
      description={
        <>
          {result && !result.email && (
            <Text as="span" style={{ color: color.Critical.Main }} size="T200">
              Your account does not have any email attached.
            </Text>
          )}
          {result && result.email && <>Send notification to your email. {`("${result.email}")`}</>}
          {result === null && (
            <Text as="span" style={{ color: color.Critical.Main }} size="T200">
              Unexpected Error!
            </Text>
          )}
          {result === undefined && 'Send notification to your email.'}
        </>
      }
      after={
        <>
          {setState.status !== AsyncStatus.Loading &&
            typeof result === 'object' &&
            result?.email && <Switch value={result.enabled} onChange={handleChange} />}
          {(setState.status === AsyncStatus.Loading || result === undefined) && (
            <Spinner variant="Secondary" />
          )}
        </>
      }
    />
  );
}

function AndroidPushStatus() {
  const status = useAtomValue(pushStatusAtom);
  const setRetry = useSetAtom(pushRetryAtom);
  const [testState, test] = useAsyncCallback(sendTestPush);

  return (
    <SettingTile
      title="Notifications push (UnifiedPush)"
      description={
        <>
          <Text
            as="span"
            size="T200"
            style={status.error ? { color: color.Critical.Main } : undefined}
          >
            {status.message}
          </Text>
          {testState.status === AsyncStatus.Success && ' — test envoyé'}
          {testState.status === AsyncStatus.Error && ` — ${String(testState.error)}`}
        </>
      }
      after={
        <Box gap="200">
          <Button size="300" radii="300" onClick={() => setRetry((n) => n + 1)}>
            <Text size="B300">Réessayer</Text>
          </Button>
          <Button size="300" radii="300" onClick={() => test().catch(() => undefined)}>
            <Text size="B300">Tester</Text>
          </Button>
        </Box>
      }
    />
  );
}

export function SystemNotification() {
  const { features } = useClientConfig();
  const showEmailNotification = features?.emailNotifications !== false;

  const webPermission = usePermissionState('notifications', getNotificationState());
  // The Android WebView has no Notification API, the native plugin asks for the permission.
  const notifPermission = Capacitor.isNativePlatform() ? 'granted' : webPermission;
  const [showNotifications, setShowNotifications] = useSetting('showNotifications');
  const [isNotificationSounds, setIsNotificationSounds] = useSetting('isNotificationSounds');

  const requestNotificationPermission = () => {
    window.Notification.requestPermission();
  };

  return (
    <Box direction="Column" gap="100">
      <Text size="L400">System</Text>
      <SequenceCard
        className={SequenceCardStyle}
        variant="SurfaceVariant"
        direction="Column"
        gap="400"
      >
        <SettingTile
          title="Desktop Notifications"
          description={
            notifPermission === 'denied' ? (
              <Text as="span" style={{ color: color.Critical.Main }} size="T200">
                {'Notification' in window
                  ? 'Notification permission is blocked. Please allow notification permission from browser address bar.'
                  : 'Notifications are not supported by the system.'}
              </Text>
            ) : (
              <span>Show desktop notifications when message arrive.</span>
            )
          }
          after={
            notifPermission === 'prompt' ? (
              <Button size="300" radii="300" onClick={requestNotificationPermission}>
                <Text size="B300">Enable</Text>
              </Button>
            ) : (
              <Switch
                disabled={notifPermission !== 'granted'}
                value={showNotifications}
                onChange={setShowNotifications}
              />
            )
          }
        />
        {Capacitor.isNativePlatform() && <AndroidPushStatus />}
      </SequenceCard>
      <SequenceCard
        className={SequenceCardStyle}
        variant="SurfaceVariant"
        direction="Column"
        gap="400"
      >
        <SettingTile
          title="Notification Sound"
          description="Play sound when new message arrive."
          after={<Switch value={isNotificationSounds} onChange={setIsNotificationSounds} />}
        />
      </SequenceCard>
      {showEmailNotification && (
        <SequenceCard
          className={SequenceCardStyle}
          variant="SurfaceVariant"
          direction="Column"
          gap="400"
        >
          <EmailNotification />
        </SequenceCard>
      )}
    </Box>
  );
}

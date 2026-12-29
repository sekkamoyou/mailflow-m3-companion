# Server setup for MailFlow M3 Companion

[MailFlow M3 Companion](../README.md) is the native Android client for [MailFlow M3](https://github.com/sekkamoyou/mailflow-m3). Your existing MailFlow M3 backend and Material web client can serve the app and the web interface on the same HTTPS origin. Use the same database, server encryption keys and session settings. No extra server process or Android signing key is required.

| Server | Available features |
| --- | --- |
| No server | Offline sample inbox |
| Base 4.8.1 with Material 0.10.0 | Password login where allowed, normal mail APIs, grouped snooze, live events while connected and browser-format Web Push when VAPID is enabled |
| Matching `dev/companion` revision | Browser approval for sign-in and SSO, account-owner checks for Google and Microsoft browser flows, one-time OAuth outcomes, notification avatars, missed-alert recovery, session-bound Android push, private detail lookup and per-device push tests |

A server using SSO alone needs the companion routes to sign in from Android. The version number does not indicate which routes are installed.

## Build the matching revision

The main project maintains the integration on its `dev/companion` branch. The 0.5.0-alpha.2 preview targets commit `7b2905709b47ec0b6753bb9fb7363a38cfa867d6` in that repository. Use the complete checkout, including the web approval screen. The base branch and its prebuilt images do not contain the integration.

When that branch is unavailable, [the compatibility patch](mailflow-m3-companion.patch) reproduces its 46-file change on [the 4.8.1 Material baseline](https://github.com/sekkamoyou/mailflow-m3/tree/651e889b52959a1753897d5fdf0795f12ace7724). Run the commands below from this Android repository with an unused destination directory. Skip them when using the companion branch directly.

```sh
patch="$PWD/server/mailflow-m3-companion.patch"
git clone --no-checkout https://github.com/sekkamoyou/mailflow-m3.git ../mailflow-m3-server-alpha &&
  cd ../mailflow-m3-server-alpha &&
  git switch --create android-alpha 651e889b52959a1753897d5fdf0795f12ace7724 &&
  git apply --check --whitespace=error "$patch" &&
  git apply --index --whitespace=error "$patch" &&
  git diff --cached --stat
```

Review the staged changes. For this revision, `git write-tree` should print `58068ddedefe660710e83d4a46b1f5bd39ef22c0`. Follow the server README to rebuild both the backend and Material frontend from that tree. Keep the same Compose project and persistent volumes on upgrade. The normal 4.8.1 migrations include first-sync alert boundaries, snooze groups and SSO username confirmation. The companion integration adds migration `0088_android_push_subscriptions.sql`. Keep the existing VAPID keys to preserve browser and Android subscriptions.

## Enable Web Push

Use the Web Push settings from your existing MailFlow deployment. If this is a fresh installation, follow the key generation instructions in the main project's `.env.example`. Keep `VAPID_PRIVATE_KEY` on the server. A device needs only the public key and its own registration. No Firebase service account or inbound push callback is required.

1. Confirm that the signed-in endpoint `GET /api/auth/push/vapid-key` returns the public key and `androidPush` set to 1. Missing VAPID configuration returns 503. Older servers returning the key alone use the encrypted browser format and do not support the native test button.
2. Android sends the subscription with `android: true` to `POST /api/auth/push/subscribe`. A hash binds it to the active app session. Test requests to `POST /api/auth/push/test` are limited to five per minute per user and target only an endpoint registered by that session.
3. The app validates push data and fetches up to 50 owned, unread messages at `POST /api/auth/push/android-details`. Keep the API reachable from the device. The server sends read events using the existing per-device notification receipt. Switching servers or disabling notifications removes the local registration and attempts server cleanup.
4. Verify a new message and mark it read in another client. Check that Android dismisses the card without marking another message read. A simultaneous browser subscription is independent and can show its own notification.

## Check the deployment

- Check that the reverse proxy forwards `/api`, `/oauth` and WebSocket upgrades on `/ws`.
- Confirm that `GET /api/auth/android` returns `{"pkce":"S256"}`. Check Android browser login support in the app information screen. Verify that the web client displays the correct signed-in user before approval.
- Use a test mailbox to verify return to the app, account connection, grouped snooze and notification recovery. The result of a browser account connection is single-use and expires after ten minutes or a backend restart.
- If the server refuses the first SSO match because a username is unconfirmed, sign in with the account password and link SSO in Security settings, or ask the administrator to confirm ownership. Do not disable username confirmation.

See [server compatibility and browser authentication](../README.md#server-compatibility-and-browser-authentication) for the detailed request flow.

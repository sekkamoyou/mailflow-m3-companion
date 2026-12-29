# Server setup for MailFlow M3 Companion

[MailFlow M3 Companion](../README.md) is the native Android client for [MailFlow M3](https://github.com/sekkamoyou/mailflow-m3). Your existing MailFlow M3 backend and Material web client can serve the app and the web interface on the same HTTPS origin. Use the same database, server encryption keys and session settings. No extra server process or Android signing key is required.

| Server | Available features |
| --- | --- |
| No server | Offline sample inbox |
| Base 4.8.1 with Material 0.10.0 | Password login where allowed, normal mail APIs, grouped snooze and live events while connected |
| Matching `dev/companion` revision | Browser approval for sign-in and SSO, account-owner checks for Google and Microsoft browser flows, one-time OAuth outcomes, notification avatars and missed-alert recovery |

A server using SSO alone needs the companion routes to sign in from Android. The version number does not indicate which routes are installed.

## Build the matching revision

The main project maintains the integration on its `dev/companion` branch. The 0.5.0-alpha.1 preview and 0.4.0-alpha.2 through 0.4.0-alpha.3 target commit `c1080251dd22c89a90a2ffb64ade4f4d76b2008a` in that repository. Use the complete checkout, including the web approval screen. The base branch and its prebuilt images do not contain the integration.

When that branch is unavailable, [the compatibility patch](mailflow-m3-companion.patch) reproduces its 39-file change on [the 4.8.1 Material baseline](https://github.com/sekkamoyou/mailflow-m3/tree/651e889b52959a1753897d5fdf0795f12ace7724). Run the commands below from this Android repository with an unused destination directory. Skip them when using the companion branch directly.

```sh
patch="$PWD/server/mailflow-m3-companion.patch"
git clone --no-checkout https://github.com/sekkamoyou/mailflow-m3.git ../mailflow-m3-server-alpha &&
  cd ../mailflow-m3-server-alpha &&
  git switch --create android-alpha 651e889b52959a1753897d5fdf0795f12ace7724 &&
  git apply --check --whitespace=error "$patch" &&
  git apply --index --whitespace=error "$patch" &&
  git diff --cached --stat
```

Review the staged changes. For this revision, `git write-tree` should print `a82ee5b68502abe528aec06b11cd68cbff8d70ee`. Follow the server README to rebuild both the backend and Material frontend from that tree. Keep the same Compose project and persistent volumes on upgrade. The normal 4.8.1 migrations include first-sync alert boundaries, snooze groups and SSO username confirmation. The companion integration adds no further schema migration.

## Check the deployment

- Check that the reverse proxy forwards `/api`, `/oauth` and WebSocket upgrades on `/ws`.
- Confirm that `GET /api/auth/android` returns `{"pkce":"S256"}`. Check Android browser login support in the app information screen. Verify that the web client displays the correct signed-in user before approval.
- Use a test mailbox to verify return to the app, account connection, grouped snooze and notification recovery. The result of a browser account connection is single-use and expires after ten minutes or a backend restart.
- If the server refuses the first SSO match because a username is unconfirmed, sign in with the account password and link SSO in Security settings, or ask the administrator to confirm ownership. Do not disable username confirmation.

See [server compatibility and browser authentication](../README.md#server-compatibility-and-browser-authentication) for the detailed request flow.

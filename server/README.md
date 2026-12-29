# MailFlow M3 server compatibility

The sample inbox works without a server. To use browser sign-in, account-linking results and missed-alert recovery with this alpha, run the matching MailFlow M3 backend and web client together.

[mailflow-m3-android.patch](mailflow-m3-android.patch) contains the Android integration changes and tests for [sekkamoyou/mailflow-m3 at c3800ae](https://github.com/sekkamoyou/mailflow-m3/tree/c3800ae3a72f4067106e7e996cd1bc3ce337cde8). It targets the backend and `frontend-material`. The backend version number alone does not identify these changes.

## Prepare the matching sources

Start in the root of this Android repository. Run the following in a shell with Git installed. It creates a separate checkout for review. Choose an unused destination directory.

```sh
patch="$PWD/server/mailflow-m3-android.patch"
git clone --no-checkout https://github.com/sekkamoyou/mailflow-m3.git ../mailflow-m3-server-alpha &&
  cd ../mailflow-m3-server-alpha &&
  git switch --create android-alpha c3800ae3a72f4067106e7e996cd1bc3ce337cde8 &&
  git apply --check --whitespace=error "$patch" &&
  git apply --index --whitespace=error "$patch" &&
  git diff --cached --stat
```

Review the staged changes before deployment. A server that already includes these changes does not need the patch. Rebuild both services using the [MailFlow M3 deployment instructions](https://github.com/sekkamoyou/mailflow-m3/blob/c3800ae3a72f4067106e7e996cd1bc3ce337cde8/README.md#run-mailflow-m3). Keep the existing HTTPS origin, database and server secrets. No Android signing key belongs on the server.

## Check the deployment

- Check that the reverse proxy forwards `/api`, `/oauth` and the `/ws` WebSocket upgrade.
- Verify that `GET /api/auth/android` advertises PKCE S256 and that the web app handles the Android sign-in prompt.
- Use a test mailbox to verify browser approval, return to the app, account connection and live notification recovery. The result of a browser account connection is single-use and expires after ten minutes or a server restart.

See [server compatibility and browser authentication](../README.md#server-compatibility-and-browser-authentication) for the detailed request flow.

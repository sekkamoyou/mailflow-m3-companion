# MailFlow M3 Companion

MailFlow M3 Companion is the native Android client for [MailFlow M3](https://github.com/sekkamoyou/mailflow-m3). Read, search, organize and compose mail on phones and tablets. The interface uses Kotlin, Jetpack Compose and Material 3 Expressive. Only the HTML body of a message uses Android System WebView.

**Android 8.0+** · **0.5.0-alpha.7** · **AGPL-3.0**

[Try the sample inbox](#try-it) · [Server setup](server/README.md) · [Build and test](#build-and-test) · [Release guide in Korean](RELEASE.md)

## Install the alpha

Choose either method to install the app or update it in place.

- **GitHub Releases** — Download [MailFlow-M3-0.5.0-alpha.7.apk](https://github.com/sekkamoyou/mailflow-m3-companion/releases/download/v0.5.0-alpha.7/MailFlow-M3-0.5.0-alpha.7.apk) and open it on your device. The [release page](https://github.com/sekkamoyou/mailflow-m3-companion/releases/tag/v0.5.0-alpha.7) also includes the source archive and SHA-256 checksums.
- **Obtainium** — Add `https://github.com/sekkamoyou/mailflow-m3-companion` as the source, enable **Include prereleases** and refresh the app list. If you already track the app, refresh its entry and tap **Update**.

Look for **MailFlow M3** in the launcher. The package ID is `dev.mailflow.m3`. You can install this APK over 0.5.0-alpha.6 to keep your settings and local data. If you previously installed a debug build under this ID, save unsynced drafts and local files before uninstalling it. Uninstalling removes local app data.

To check the signing certificate, run `apksigner verify --print-certs MailFlow-M3-0.5.0-alpha.7.apk` and compare the signer’s SHA-256 digest with the release certificate below.

```text
26cf88a3301d8453096e01865ad86d5801b2bbbd1d6bab0f5befd64f2a2ccbd1
```

## Connect to MailFlow M3

You can explore the sample inbox offline. For live mail, enter the HTTPS address of your existing MailFlow M3 server. Browser sign-in, browser-based account linking and missed-alert recovery require the main project’s `dev/companion` branch or the [equivalent server patch](server/README.md). Both clients share one backend and database.

This is an alpha. Start with a test mailbox. Complex HTML may look different from webmail, PDF text selection and password entry require Android 15 or newer, and real-time delivery depends on the server and the chosen notification provider.

## Changes in 0.5.0-alpha.7

- **Return to the same mailbox.** Open a message from a notification and go back to your previous folder, search results and scroll position. Replies and conversation actions use the account that received the message.
- **Read wide HTML mail.** The reader fits fixed-width tables inside nested layouts to the available pane and adjusts when the pane changes size or images load.
- **Keep your place while mail refreshes.** Previews and folder labels stay visible while their replacements load. The reader keeps an unchanged message on screen during a refresh.
- **Search mail and contacts.** Previous results stay visible while the new search runs. Actions on those results are disabled until the new list arrives.
- **Switch layouts on foldables.** The reader stays open as the sidebar changes. Opening the keyboard keeps the existing pane layout.

## Changes in 0.5.0-alpha.6

- **Mailbox stability.** Refreshing an unchanged list keeps rows in place. Closing settings or the composer returns to the same scroll position. Range selection survives scrolling.
- **Message actions.** Read, star and archive from a row menu apply to that row or conversation. The combined inbox uses the message's account to decide whether to show category actions. Renaming or reordering favorites preserves disabled accounts' entries.
- **Settings and navigation.** Settings open over the mailbox. Search and tabs share the same panel, and the mobile profile expands inside the drawer.
- **Composing.** On displays at least 840 × 560 dp, the composer opens in a floating window at the bottom right. Templates open over the draft. Changing layout keeps the editor and scheduled edit hold active.

## Changes in 0.5.0-alpha.5

You can update directly from alpha.2. This release includes the changes from the alpha.3 and alpha.4 test builds.

### Reading HTML mail

The reader preserves inline pictures, nested tables and styled links, and fits wide tables to the available space. Pinch to zoom and scroll horizontally to inspect small print. When the server blocks a remote image and supplies its dimensions, the reader reserves that space without contacting the sender. A normal search keeps the HTML layout. **Match case** switches to a simplified text and table view until you clear the search or turn off the option.

### Combined mailboxes and categories

With at least two enabled accounts, open the menu beside **All inboxes** in the navigation drawer or pinned sidebar. Choose a combined view for inboxes, sent mail, drafts or archives. The same row opens the selected view. The unread badge belongs to All inboxes. A single account opens its folder list by default unless you previously collapsed it.

Turn on **Settings → Categories → Auto-categorize inbox** to show category tabs in All inboxes. To show categories for just one account, enable them in that account’s settings. The small number is the total and the filled badge counts unread messages. With GTD enabled, its sections follow the categories in the same strip. Swipe horizontally or use the arrows on larger screens. Search hides the strip until you return to the inbox.

On phones, the profile menu at the bottom of the drawer includes settings and external image controls. The sample mailbox has one account, so it shows individual folders. The combined view menu requires two enabled accounts.

### Managing mail and drafts

Use the sidebar to manage folders, reorder accounts and rename or drag favorites. Search settings to open the matching panel. In the compact composer, tap **+** for templates and more actions. Choose a table preset to insert it immediately. Scheduled messages that come due while you edit them stay paused until you choose what happens next.

## Changes in 0.5.0-alpha.2

The app can receive encrypted Web Push using your server’s existing VAPID configuration. New installations default to automatic selection when you opt in. Existing direct connections stay direct until you select **Automatic** or **Push only**. See [notification settings](#notifications-and-local-data) and [server setup](server/README.md).

## Changes in 0.5.0-alpha.1

The following changes from the local alpha 1 build are included in the 0.5.0-alpha.2 release.

- Search the inbox and act on results while typing. Open GTD tabs without leaving the inbox when GTD is enabled. Confirm changes to external image loading in the drawer.
- Use a navigation rail or pinned folders on wider windows. Supported separating hinges place the list and reader on opposite sides.
- Open the alternate reply action from the reader, edit Cc and Bcc separately and schedule a message from a bottom sheet. On small windows, hold a scheduled row to open its actions.
- Edit custom AI actions in place. Review generated replies before applying them. AI tools require permission from the server.
- Use two panes for contacts, set categorization per account, search administration pages and retry interrupted appearance or notification preference updates.

The [feature comparison](docs/parity/README.ko.md) records the evidence and remaining differences against MailFlow M3 Material 0.10.0. It is written in Korean.

## Changes in 0.4.0-alpha.3

Android 17 can block access to a local mail server even when its address looks like a public domain. The app now checks the addresses returned by DNS before checking sign-in options, starting browser sign-in or restoring a session. When the server resolves to a private or link-local address, Android may ask for **Nearby devices** permission. Allow it to reach the server on your network. If you denied it, use **Open system settings** to change the permission and retry.

Keep using the original HTTPS name on both Wi-Fi and mobile data. The app still verifies the certificate against that name. This update needs no server changes.

## Changes in 0.4.0-alpha.2

- Target MailFlow 4.8.1 and the 0.10.0 Material client. Check browser sign-in support in app information.
- Snooze a grouped conversation in one request. The next-week preset uses the first day of the next week in the device region at 09:00 local time.
- Paste mail links into recipient fields. Copies go to Cc and blind copies to Bcc. Use the composing toolbar to set paragraph direction independently of alignment.
- Read long sender names and addresses on small screens. Administrators can identify refused SSO matches and username confirmations in the security event list.

## Try it

Tap **Explore sample inbox** to try a disposable mailbox without a server. Its messages, attachments, contacts, drafts, rules and AI tools live in memory and no network request is made. A demo delivery stays in the sample mailbox. End the session with **Exit demo**. Server administration, credentials, OAuth and network integrations require a real account.

For a live mailbox, enter the HTTPS origin of a MailFlow M3 instance, such as `https://mail.example.org`. The server address is always user-provided and normalized to a bare origin with no path, query, fragment or userinfo. Release builds require HTTPS and a certificate trusted by Android. Debug builds additionally allow cleartext only for `localhost`, `127.0.0.1` and `10.0.2.2`. On Android 17 (API 37), sign-in requests the `ACCESS_LOCAL_NETWORK` permission for `.local` names and servers that use private or link-local IPv4 or IPv6 addresses, including names resolved by DNS. For full functionality the origin must serve the API under `/api`, the WebSocket at `/ws`, the OAuth routes under `/oauth` and the version endpoint `/api/version`. MailFlow stores IMAP and SMTP credentials on the server.

The app stores one active server origin at a time. Session cookies, remembered-device cookies, AI history slots, notification subscriptions, OAuth owner hints, invite and reset links, mail links and scheduled links are bound to that origin. The app never sends the app session or credentials to another origin. A pasted invite or reset link shows its own origin and never fills the server field automatically. A link for another origin is rejected for the current account. Live notification opt-in is also scoped to the server and signed-in user.

- Hold a row or tap its avatar to select mail. Extended selection supports range and select-all up to the selection budget. Swipe left to archive or right to change read status. Open **Settings** to customize both swipe directions and the quick actions shown on hover. Drag selected rows onto a folder in the sidebar or drawer to move them. Undo an archive, move, spam action or deletion from the snackbar before the change reaches IMAP. The app waits briefly before committing these operations, so terminating the app during the undo window can cancel them.
- Tap the search field to filter messages, use search hints and operators such as `from:` and `has:attachment`, or paste a MailFlow message link from the connected server. The profile photo opens account switching. The drawer lists shortcuts, favorites and other tools. Choose a specific account and folder to switch between searching the current folder and all folders. Closing search restores the previous folder. Paginated mode has previous and next controls. The folder tree uses the server delimiter and saves expanded accounts, collapsed branches, hidden folders, favorites and drag-reordered paths.
- On Android 12 and later, open **Settings** and find **Display**. Turn on **Use wallpaper colors (optional)** to use colors from your wallpaper. This option is off by default. To choose a different theme or palette for your phone, turn on **Separate mobile appearance settings**. Screen scale is adjustable from 80% to 130% and respects the system font size.
- Press `Ctrl+K` on a hardware keyboard to open **Search commands** and find commands, mailboxes or folders. Press `?` for **Show shortcut list**, then choose **Keyboard shortcuts** to change the bindings. The defaults include `C` for compose, `/` for search, `J` and `K` to move between messages and `Ctrl+P` for printing and PDF export. Sequence bindings time out after one second.
- Android 0.4 adds settings search, an encrypted per-user AI action history, assistant results rendered from safe Markdown, AI reply context and AI writing tools, richer composer formatting, spreadsheet paste into editable tables, attachment risk warnings and preview safeguards, an isolated PDF reader with text selection on Android 15 and later, scheduled-message sections and actions, a native error recovery screen, expanded account and contact workflows and a native one-time browser OAuth outcome channel.

## Interface, keyboard and tablet layout

The sign-in page and Settings offer all eleven MailFlow languages. The app uses the system locale initially, then applies the local selection and the signed-in user's saved language preference. The app ships its translations in `app/src/main/assets/i18n`. Korean is the source language. Only interface strings are translated locally. AI translation of a message needs a configured provider and is cached on the server for the selected target language. Dates and template variables follow the selected locale.

**Settings** includes a search field that indexes settings labels, breadcrumbs and keywords and jumps to an anchor or nested page. Appearance changes have their own save state with retry when the server is unreachable. **Mailbox layout** supports Focused (reading focused), Compact, Comfortable, Wide, List first and Vertical split. Side-by-side split starts at 840 dp width. Vertical split requires at least 360 by 640 dp. List-first and narrow windows use a single pane instead of a split. Drag the pane handle to resize and it is remembered per layout. With at least 480 dp of height, widths from 840 to 1199 dp show a navigation rail. At 1200 dp the folder pane becomes a resizable sidebar. Use **More** for extra shortcuts. A separating hinge takes precedence when both panes have enough room. The optional GTD right sidebar is resizable from 200 to 600 dp, collapses into a handle and becomes an overlay when space is tight.

Hardware keyboards are first-class on phones and tablets. Main list shortcuts are editable and include compose, search, message actions, undo, print, GTD actions and mailbox jumps. `Ctrl+K` opens the command palette. Shortcuts also work while the drawer or a reading window has focus. The composer supports `Ctrl/Cmd+Enter` to send, `Ctrl/Cmd+Shift+Enter` to schedule, `Alt+F10` for the formatting toolbar, and editor shortcuts for bold, italic, underline, inline code, code block, headings, justify, strikethrough and list indentation. Attachment preview uses `Esc` to close, `Ctrl/Cmd+P` to print, left and right arrows for attachments and `PageUp` and `PageDown` for PDF pages. Password fields, PIN entries and secret inputs have their own reveal buttons.

Use the message menu to open another reading window. Move or resize windows on large displays and minimize them on any display. Tap a minimized message or draft above the inbox to restore it. The editor retains the draft in memory and attempts a server save on minimize when autosave is enabled and the content can be saved without conversion. Scheduled edits must be finished or cancelled before switching away. After unlock the app can restore the previously selected message only when nothing else changed, and a locked app shows only the PIN screen.

## Features and dependencies

| Area | Android behavior |
| --- | --- |
| Identity | User-provided server origin, password sign-in, registration and invitation links, password reset links, SSO providers, browser PKCE app sign-in, two-factor enrollment and challenges, remembered devices, profile, recovery address, PIN and idle lock, server-enforced screen lock, personal API tokens, session expiry handling, deep-link and shared-text invite/reset flows, local crash recovery screen. |
| Mailboxes | Unified and individual folders, saved sort order, drag-reordered folders, favorites and hidden folders, unread counts and stale-count indicators, categories, contacts and sender images, inline or reading-pane conversations, reply draft indicators, selection and range selection, hover quick actions, drag-to-folder moves, single-message and conversation actions with undo and target revalidation, tags, snooze, unsubscribe, spam controls, backfill progress and folder sync. |
| Reading | Filtered HTML with responsive CSS and tables, selectable text and body find, inline images, blocked-image controls and sender allowlist, body translation, headers, original EML, Android sharing and conversation printing. Save files or ZIP archives with the system picker. Attachment previews support gallery navigation, zoom, printing and risk warnings. PDFs render in an isolated process with Android 15 password entry and text selection. |
| Writing | Android share and mailto intents, recipient suggestions, aliases, account and alias signatures, reply and forwarding, reply-all toggles, rich text with headings, quotes, inline code, code blocks, lists, links, emoji, colors, highlighting, editable inline images with alt text, sizing and GIF preservation where allowed, editable tables with spreadsheet paste, quoted replies, HTML source, file attachments, templates, draft autosave, scheduled delivery edit holds, cancellation and undo, partial-delivery warnings, AI writing assistant and AI reply assistance. |
| Accounts and people | IMAP and optional SMTP, provider auto-detection and chooser, Gmail app-password guidance, Google and Microsoft sign-in, Microsoft device code, shared Microsoft app notice, TLS policy handling, aliases, folder mappings, sync error guidance and reconnect, reindex and backfill progress, account ordering, trusted authentication-results server ID, contacts search and paging, contact detail with photos and fallback avatars, phone dialer and compose actions, contact editing including auto-saved contacts, read-only CardDAV contacts and CardDAV connection management. |
| Automation | Notification settings with live alerts, alert previews, sender photos, missed-alert recovery, custom sounds, channel priorities and app badges. Rules and rule ordering, sender and category overrides, category sources, spam training, block lists, ManageSieve scripts and notification webhooks. |
| Integrations | Plugin settings, GTD folders, actions, triage, right sidebar and pet, Todoist, AI chat, reading and writing tools, custom actions, AI history with encrypted local storage, translation and session history. Server policy, account settings, credentials and provider availability control these features. |
| Administration | Role-gated users, invites, authentication and mail policies, instance settings, OAuth and OIDC configuration, AI providers, backup, restore, diagnostics, app information, license links and build identifiers. |

## Server compatibility and browser authentication

Deploy the backend and `frontend-material` together from the same [dev/companion checkout](server/README.md). The baseline backend version is `4.8.1`. App information reads `GET /api/version` for the server version and build identifier. The Android client uses these server surfaces.

- `GET /api/auth/android` reports PKCE `S256`. `POST /api/auth/android/authorize` and `POST /api/auth/android/exchange` implement browser approval and app-session exchange. `frontend-material` must handle the `#android-signin` and `#android-security` request fragments.
- `GET /oauth/android/google` and `GET /oauth/android/microsoft` verify the owner hint and start the normal provider redirect. Callback state nonces and session user checks are enforced in the browser session.
- `POST /oauth/android/result/start` and `POST /oauth/android/result/consume` carry the native browser OAuth outcome for one app session, user, provider and optional repair account. These routes are optional for older servers and the app falls back gracefully when they are absent.
- `GET /ws` supports the `android_alerts` resume frame, `/api/notification-avatar/android/:id` serves cached notification avatars, `/api/mail/messages/still-new` reconciles pending alerts and `/api/auth/lock`, `/api/auth/unlock` and `/api/auth/me` enforce server screen lock and session expiry.
- With VAPID configured, `GET /api/auth/push/vapid-key` reports `androidPush: 1` for session-bound subscriptions. `POST /api/auth/push/android-details` retrieves current unread mail details and `POST /api/auth/push/test` sends a test to the selected device.
- Backfill progress and account error events arrive over the existing WebSocket. Account reconnect with `wait=1`, spam authserv discovery, push priorities and diagnostics use the existing authenticated API routes.

Migration `0088_android_push_subscriptions.sql` adds a nullable session hash to the current Web Push subscriptions table. The server never needs the APK signing key. If the instance is replaced by a different origin, the old session is not reused. Rebuild both Docker images when using Docker Compose so the web frontend and backend agree on the grant handlers, owner checks and alert replay.

Direct password sign-in does not require the Android grant routes. Browser sign-in works as follows.

1. The app checks `GET /api/auth/android` and opens the server in a browser custom tab at `#android-signin` with a random state, an optional SSO provider and a PKCE S256 challenge.
2. The browser signs in using the server's normal flow, including its OIDC and second-factor policies. The user approves the displayed account on the MailFlow page. `POST /api/auth/android/authorize` issues a single-use code valid for 60 seconds.
3. The app validates the `dev.mailflow.m3:/signin` callback state and code format. `POST /api/auth/android/exchange` checks the PKCE verifier and the source session and creates a separate app session. Browser cookies remain in the browser. If Android evicts the app during sign-in, start a new request. The app stores its own session cookie and remembered-device cookie encrypted with an Android Keystore key.

Provider authorization, SSO identity linking and SSO reauthentication may require signing into the same MailFlow user in the system browser. Microsoft device-code authorization can start in the app. External credentials and service configuration are not bundled. The browser flow refuses to start for a different MailFlow owner because the URL carries only a SHA-256 owner hint and the server compares it with the signed-in browser session. SSO linking and fresh identity checks run in the authenticated web Security panel opened with `#android-security`. These links never forward a session cookie or approve an action.

### Native browser OAuth session outcomes

The app session and system browser session are separate by design. Browser OAuth from Android therefore uses a one-time outcome reference bound to both sessions.

1. `OAuthBrowserLauncher` asks `POST /oauth/android/result/start` with the provider and optional repair account UUID. The authenticated, unlocked app session receives a random opaque `reference` and `expiresIn`. No e-mail address or token enters the URL. If the endpoint is unavailable the app opens the previous browser URL without a flow reference.
2. The app appends only `&flow=<reference>` to that browser URL. After the existing owner check succeeds, the server binds the reference to the browser user, provider and repair target. The browser OAuth state nonce and session user are still validated on the provider callback. Only after those checks does the server record a result such as connected or connecting, `wrong_account` with the expected and signed-in addresses, or a generic `oauth_failed` outcome.
3. On return to the app, `POST /oauth/android/result/consume` sends the reference, provider and optional repair account under the same app session, user and repair target. The server answers `pending`, `done` with the result, or `missing`. A `done` result is deleted on first consumption, so a replay or another session, user, provider or repair target receives `missing`. Other sessions cannot inspect or delete a pending reference.

Outcome references live in a bounded in-process Map on the backend. Each entry expires after 10 minutes, the map is capped at 1000 entries with expired cleanup and oldest-entry eviction, and a server restart loses pending references. That is intentional because the outcome is short-lived and in-memory. The browser may need to complete the sign-in again if the server restarts or the TTL elapses. The app polls `pending` only for a short bounded interval. It falls back to the legacy `/oauth/result` slot and `/accounts` inspection when the result endpoint is unavailable or returns `missing` or expired. A consumed or mismatched reference returns `missing` rather than success. The web-only `/oauth/result` behavior is unchanged.

Provider add-account supports Gmail, Yahoo, iCloud, personal Microsoft and Microsoft work or school choices, either from a typed address with auto-detection or from the chooser. Gmail manual setup shows an app-password guide and link when Google sign-in is not configured, or switches to Google sign-in when it is available. Outlook-family IMAP hosts block new password-account saves and point to Microsoft sign-in when configured. Microsoft device-code flows keep the short-lived code only in memory, open only the allow-listed Microsoft verification page and support stop, restart and copy. Existing accounts can be repaired from the account error callout or edit screen with a provider-specific reauthentication flow.

## Notifications and local data

Open **Settings → Notifications**. Choose a delivery method, turn on **Live mail notifications** and allow notifications in Android. Check the status before closing the app. On the matching server, use **Send test notification** to confirm an encrypted round trip.

| Method | How it works |
| --- | --- |
| Automatic | Tries Web Push first. Uses a direct WebSocket when registration fails. |
| Push only | Receives Web Push without a permanent connection notification. Shows a retry option on registration failure. |
| Direct WebSocket | Maintains a foreground service with a visible connection notification and stop action. No push distributor is required. |

The app includes the [UnifiedPush connector and embedded FCM distributor](https://unifiedpush.org/kdoc/embedded_fcm_distributor/). Automatic provider selection prefers Google Play services when available. You can explicitly select an installed UnifiedPush distributor. The selected provider sees delivery traffic and handles encrypted messages. No separate Firebase project or MailFlow relay is needed. Your MailFlow server must allow outbound HTTPS to the push endpoint. An endpoint resolving to a private address is rejected by the existing server policy.

With native support, the server sends opaque mail references, counts or status signals. The app contacts the signed-in server for unread message details before displaying them. With older servers, encrypted browser notifications can contain sender, subject and folder data. The app reports visible notification IDs to synchronize read state. Sender and subject previews are off by default. Optional photos come from the server's cache. Notification cards are grouped and up to five are shown. Locking MailFlow or signing out clears local actions and stops delivery. Unlocking MailFlow restores an existing opt-in.

- Web Push can wake an app process that is no longer running. Android force-stop is different. Open the app again after a force-stop. Delivery can be delayed by network availability, device power management and the selected provider.
- Direct mode relies on a running service. Reopen the app after reboot to restart direct listening. Android 14 and later use the declared `specialUse` foreground service type.
- Android 13 and later require notification permission. The connector uses a wake lock for delivery. Background jobs request network connectivity. An expired or locked MailFlow session pauses delivery.
- Channel sound, vibration, importance and badge behavior are owned by Android after the channel is first created. Priority changes select another existing channel. Priority is a delivery request, not a guarantee of immediate arrival. A lock-screen public version hides sender, subject and message actions.
- While the app is visible and unlocked, the same new-mail event is delivered once as an in-app snackbar with an optional synthesized or imported sound. The duplicate OS notification is skipped. Locked screens and background processes use notification channels.

With recovery enabled and a compatible server, an authenticated unlocked session can recover the five most recent eligible unread alerts on reconnection. The server keeps up to 100 opaque message references per opted-in session for 24 hours in the existing key-value table. The stored references contain no bodies, subjects or senders. They are joined against live unread rows when returning a replay snapshot. The app keeps a local dedupe ring of opaque message IDs, filters duplicates and clears alerts when the message is read. If recovery is disabled, the app removes its replay opt-in and stale server entries expire automatically. If the server cannot return replay state it sends `android_alerts_unavailable` and the app shows a recovery notice. Review the special-use foreground service declaration before publishing through an app store.

Sign-in records and remembered-device cookies are encrypted with Android Keystore AES-GCM and bound to the origin. AI action history is encrypted at rest with a separate Android Keystore key and bound to the server and user as authenticated additional data. The history stays on the device until the user deletes an entry or all history, and signing out clears memory without exposing it to another account. Imported notification sounds are stored only on this device and are capped at 2 MB. Mail, message bodies, attachments, drafts and account credentials are not persisted in an offline mailbox. Save drafts to the server before leaving if autosave has not completed. Scheduled delivery runs on the server. Diagnostics report generation uses allow-listed server sections and scrubs addresses, tokens and secrets before saving, but review the preview before sharing.

A crash handler stores a local report containing only allow-listed exception class names, method names, file and line frames, app version and Android SDK level. It does not store exception messages, thread names, mail content or account data, and it opens a recovery screen with copy and restart actions.

## Rendering and platform limits

The reader filters HTML before loading it in a separate WebView for the current message. It disables JavaScript, direct network access, file and content access, and DOM storage. It removes forms, frames and active content. Inline raster images can display locally. Remote images require permission and a matching image proxy URL for the current message. The app limits proxy downloads to 10 MiB per image and 48 MiB per document.

Unsupported SVG artwork, external fonts, complex CSS and dark colors may look different. If WebView is unavailable or the HTML exceeds the processing budget, the app falls back to the native reader. That layout limits display to 500,000 text characters, 60 images, 50,000 nodes, 256 KiB of CSS and 256 CSS rules. You can save the original EML for the complete source.

Animated GIF and WebP previews use `ImageDecoder` on Android 9 and later. Android 8 supports bounded GIF animation in the attachment viewer with a still-frame fallback. Save the original file if preview is unavailable. The editor warns before converting unsupported content. The M3 web client ignores arbitrary instance CSS, and the Android client follows that behavior. Browser PWA installation and browser push subscriptions remain browser-specific. Android uses APK installation, notification channels and the opt-in connection service.

Attachment previews are offered for allowed, non-executable file types within the per-kind size budget. Image and PDF previews also verify their content signatures, and text previews reject binary content. Images (PNG, JPEG, GIF, WebP, BMP and AVIF) and PDFs are capped at 30 MiB each and text previews at 1 MiB. Executable, installer, macro-enabled, HTML, SVG and archive files are classified by final extension, MIME and double-extension decoys. Risky files are not previewed and show a warning. Original files can still be saved with the system picker. PDFs render in a non-exported isolated service process through a read-only descriptor and one-way pipe, so the untrusted PDF never enters the main app process. The temporary cache file is unlinked before content is written. Page images are bounded to 1536 pixels on the longest edge for both reading and printing, with a three-page cache, 20,000 page limit, 100,000 point page dimension limit and 0.5 to 5 times zoom. Printing rasterizes pages from the isolated renderer rather than handing the raw PDF to the print provider or an external viewer.

PDF password entry relies on the Android 15 (API 35) `PdfRenderer(input, LoadParams.Builder().setPassword(...))` API. PDF text extraction and text selection rely on the Android 15 `PdfRenderer.Page.textContents` API and are capped at 65,536 characters, 512 text blocks and 64 bounds per block per page. On Android 8 through 14 a password-protected PDF cannot be unlocked in the app and a PDF has no in-app text selection. The file can still be saved or opened in another app. Preview connect timeout is 10 seconds and page read timeout is 15 seconds. The PDF password is held only for the open preview and is not saved.

The composer accepts inline images up to 5 MiB each. GIFs up to 3 MiB keep their exact bytes so animation survives. Larger GIFs and other formats are resized to at most 800 pixels wide and re-encoded. Signature images are capped at 300 KiB. The native cell editor handles simple tables up to 100 rows by 20 columns. A new table dialog offers small presets, while clipboard HTML tables can paste up to 100 by 20 and plain tab-separated cells up to 10 by 10. Large, merged, nested or image-bearing tables can be edited as HTML. The reader also caps headers at 512,000 characters and 1,000 fields. Attachment budgets are 15 MiB for drafts and 25 MiB for outgoing mail. Server limits also apply.

## Build and test

Open the `mailflow-m3-companion` directory in Android Studio, or use JDK 21, Android SDK Platform 37.1, SDK Build Tools and Platform Tools. Set `ANDROID_HOME` or create a local `sdk.dir` entry in `local.properties`. Run commands from the root of this repository.

```sh
./gradlew testDebugUnitTest lintDebug assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Use a dedicated, signed-out phone emulator for `./gradlew connectedDebugAndroidTest`. Device tests cover sample mail, editor and rich-text behavior, message actions, settings, administrator forms, login callback validation, attachment previews, assistant history and other UI flows. For a development server on port 3000, run `adb reverse tcp:3000 tcp:3000` and enter `http://127.0.0.1:3000` in a debug build. The only debug cleartext exceptions are localhost, 127.0.0.1 and 10.0.2.2.

`./gradlew lintRelease assembleRelease` creates an optimized unsigned release APK under `app/build/outputs/apk/release/`. Use a private release key for distribution. Signing is opt-in through the environment variables in [RELEASE.md](RELEASE.md) (in Korean). Release builds never fall back to the debug key. Signing keys, local SDK files, temporary test artifacts and account data are excluded from source archives.

## License and credits

MailFlow M3 Companion is licensed under [AGPL-3.0](LICENSE). This client integrates with [MailFlow M3](https://github.com/sekkamoyou/mailflow-m3), derived from [MailFlow](https://github.com/maathimself/mailflow). The app information screen and Settings link to the project website, license text, source repositories, sponsorship pages and commercial license information.

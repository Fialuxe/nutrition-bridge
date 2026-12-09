# Nutrition Bridge — build notes

## Toolchain (shared with ScreenTime Bridge)

- JDK 17: `~/workspace/tools/jdk-17`
- Android SDK: `~/workspace/tools/android-sdk` (compileSdk 35, build-tools 35.0.0)
- Gradle 8.10.2 via the project wrapper; `GRADLE_USER_HOME=~/workspace/tools/gradle-home`
- Dependencies resolve offline against `~/workspace/tools/local-maven`
  (selected by the `LOCAL_MAVEN_REPO` environment variable in
  `app/settings.gradle.kts`). The sandbox egress proxy breaks Java HTTP
  stacks, so missing artifacts are fetched with curl instead — the build
  script below automates the fetch-and-retry loop.

## Build

```bash
bash ~/workspace/tools/build-nutrition.sh
```

Output: `app/build/outputs/apk/debug/app-debug.apk`. The script exits 0
only when the log says BUILD SUCCESSFUL and the APK exists.

Unit tests (parser/validation): 4 tests in
`app/src/test/.../MealEntryTest.kt`. In this sandbox the Gradle test
worker process crashes before running them (same detached-process
problem as the Kotlin daemon; Kotlin compilation is therefore set to
`kotlin.compiler.execution.strategy=in-process` in
`app/gradle.properties`). The tests were verified passing by running the
compiled test classes directly with JUnitCore against the connect-client
classes.jar, kotlin-stdlib, org.json and junit jars from the local Maven
repo: `OK (4 tests)` on 2026-12-09. On a normal machine,
`./gradlew testDebugUnitTest` should work as-is.

## Signing

Persistent from day one (the ScreenTime Bridge lesson: a regenerated
debug keystore silently breaks overwrite installs).

- Keystore: `.secrets/release.keystore` (alias `nutritionbridge`,
  RSA 2048, validity 10000 days), chmod 600.
- Passwords: `.secrets/signing.properties` (chmod 600) and mirrored as
  `NB_KEYSTORE_PASSWORD` in `.secrets.env`. Never print or commit them
  outside `.secrets*`.
- `app/build.gradle.kts` applies this signing config to both debug and
  release when the properties file exists, so every local build is
  overwrite-installable over the previous one.
- Keystore certificate SHA-256:
  `1D:D7:07:B9:8D:DF:99:D1:33:CC:3A:AD:C9:AD:CC:0C:5E:FA:70:43:F4:F8:71:4D:56:12:8C:5E:F5:0F:05:48`

Verify an APK against it:

```bash
~/workspace/tools/android-sdk/build-tools/35.0.0/apksigner verify --print-certs <apk>
```

## v0.2 (2026-12-09) — Drive sign-in + background import

Implemented per SPEC section 8, replacing the SAF-first flow:

- **Sign-in**: `GoogleSignInClient` (play-services-auth 21.3.0) with the
  basic profile + email, `requestIdToken` set to the Web OAuth client id
  in GOOGLE_CLOUD.md. Chosen over Credential Manager because the token
  path is the deciding factor: Credential Manager returns an ID token and
  would still need this same artifact's AuthorizationClient for the
  Drive scope, while `GoogleAuthUtil.getToken` mints the `drive.file`
  access token directly and surfaces scope consent as a
  `UserRecoverableAuthException` whose intent the UI launches once.
  GoogleSignInClient is deprecated upstream; noted, accepted for v0.2.
- **Drive access**: hand-rolled REST v3 client (`DriveClient.kt`) over
  HttpURLConnection with the bearer token — no Drive SDK dependency.
  A 401 triggers one token invalidate + refetch + full-pass retry (safe:
  imports dedupe by entry UUID, the processed/ move is idempotent).
- **Folders**: on first sign-in the app finds or creates
  `NutritionBridge/` + `inbox/` + `processed/` in the user's Drive and
  uploads `FORMAT.md` (bundled as an asset, copied verbatim from the repo
  root) if absent. Folder ids are cached in SharedPreferences and
  re-validated by metadata read on every pass; an account switch clears
  them.
- **Import**: lists `inbox/` children (see below), downloads each
  `*.json` (64 KB cap), imports through the same `EntryImporter` core the
  SAF path uses, then moves the file to `processed/` via a parents
  PATCH. Files are never deleted. A validation failure leaves the file in
  `inbox/` and is reported once (file ids remembered in prefs), so a
  broken file cannot spam notifications every cycle.
- **Background**: WorkManager periodic work every 3 hours
  (network-connected constraint), enqueued after sign-in and on app start
  for signed-in users. **Listing was chosen over the Drive changes API**
  for v0.2: one request doubles as the import queue and needs no
  startPageToken bookkeeping; no page token is stored. Notifications are
  posted only on problems (invalid files, move failures, missing sign-in
  or Health Connect permission) and the same problem re-notifies at most
  once per 24 hours; success is always silent.
- **UI**: setup is now (1) Health Connect permission, (2) Google sign-in
  with live account state and sign-out, (3) "done" + manual sync button.
  The SAF picker survives as a clearly-labelled fallback section at the
  bottom of the same screen, and sync prefers Drive when signed in.
  All new strings exist in ja + en.
- Version: versionCode 2 / versionName 0.2. Output copied to
  `../NutritionBridge-0.2.apk` (13,456,195 bytes). Signer SHA-256
  verified unchanged:
  `1dd707b98ddf99d133cc3aadc9adcc0c5efa7043f4f8714d56128c5ef50f0548`.
- Unit tests: the Gradle daemon still dies in this sandbox
  (`compileDebugUnitTestKotlin` fails with "Could not receive a message
  from the daemon" after producing classes), so the parser tests were run
  with JUnitCore against the freshly compiled v0.2 classes, as before:
  `OK (4 tests)`.
- Not yet exercised on a device: the actual Google sign-in consent flow,
  folder creation, and the 3-hour worker. The OAuth project is in
  Testing mode, so only the test-user account listed in GOOGLE_CLOUD.md
  can sign in — expected, not a bug.

## v0.3 (2026-12-09) — HC step-1 fix, zero-operation imports, wizard UI, icon

Driven by Takuma's on-device feedback on v0.2: the Health Connect step
itself did not work on his Pixel 9a (so nothing downstream ever ran),
the UI was one crammed screen with clipped text, and needing to open
the app at all was a design error (SPEC 設計原則の訂正).

- **Health Connect step 1 (the #1 bug) — manifest audit.** (a)
  `WRITE_NUTRITION` was already declared. (b) The permissions-rationale
  activity-alias (`androidx.health.ACTION_SHOW_PERMISSIONS_RATIONALE`)
  was already present. (c) **Missing and now added:** the Android 14+
  intent-filter `android.intent.action.VIEW_PERMISSION_USAGE` +
  category `android.intent.category.HEALTH_PERMISSIONS` on
  MainActivity — without it the app is not properly listed in Health
  Connect's permission management on Android 14+, which matches the
  device (Pixel 9a, Android 15 generation). Also added a `<queries>`
  element for `com.google.android.apps.healthdata`: the pinned
  connect-client alpha10 AAR does not declare one itself, so
  `getSdkStatus()` provider detection could be hidden by Android 11+
  package-visibility rules on the APK-provider path.
- **Permission flow.** The request still uses
  `PermissionController.createRequestPermissionResultContract()` (the
  current contract for the pinned client), but the result set is now
  actually checked: a denial is a visible state on the HC screen with
  an explanation and a button that deep-links to Health Connect's own
  permission screen for this app (`android.health.connect.action.
  MANAGE_HEALTH_PERMISSIONS` on Android 14+, falling back to opening
  the HC app) — v0.2 ignored the result, so a denial was a silent
  no-op. Next is disabled until the grant is real.
- **SDK status surfaced, not hidden.** `HealthConnectWriter.sdkStatus`
  exposes AVAILABLE / UNAVAILABLE / UPDATE_REQUIRED
  (`SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED`). The HC screen renders
  each in plain words; UPDATE_REQUIRED offers a button to the
  provider's Play Store page, UNAVAILABLE a button opening the HC app.
  Note: the client's `DEFAULT_PROVIDER_PACKAGE_NAME` constant is
  internal in alpha10's Kotlin API, so the package name
  (`com.google.android.apps.healthdata`, verified against the AAR) is
  spelled out in MainActivity. Also corrected from the v0.2 notes:
  alpha10 has **no** `Metadata.manualEntryWithClientRecordId` factory —
  the named-argument `Metadata(clientRecordId=…, recordingMethod=…)`
  constructor the code already used is the only construction path;
  its defaults are insert-safe (id EMPTY_ID, provider-filled
  dataOrigin, clientRecordVersion 0). Zone offsets were already set
  from the parsed datetime; the 30-minute default span keeps
  end > start.
- **Diagnosability.** `EntryImporter` verifies the write permission
  against the granted set before every insert and never inserts
  blindly. A missing permission and every failed insert are recorded
  in an on-device diagnostics log (newest 50, shown on the home
  screen) — insert failures with the full exception class and message.
  This log is how the exact on-device cause will be identified if HC
  still misbehaves after the manifest fix; the failure is no longer
  invisible either way.
- **Zero user operation.** WorkManager periodic import is now every
  15 minutes (the platform minimum), enqueued with
  `ExistingPeriodicWorkPolicy.UPDATE` so the old 3-hour schedule is
  replaced on upgrade instead of being kept. Notifications remain
  failure/anomaly-only.
- **Wizard UI.** Setup is one step per screen with next/back:
  welcome → Health Connect → Google sign-in → home (status, last
  result, history with undo, diagnostics). The SAF fallback moved
  behind a secondary entry on the home screen. All body text is
  wrap_content in scrollable layouts (no fixed heights, no single-line
  ellipsizing), buttons are ≥56dp, strings complete in ja + en.
- **Icon.** Integrated the provided artwork (teal `#045553`, sampled
  from the image) as an adaptive icon: solid sampled background color,
  foreground = the bridge/sprout art extracted from the teal and
  scaled into the central 62% safe zone, per-density foreground PNGs
  (108–432px) plus legacy `ic_launcher` / `ic_launcher_round` mipmaps
  (48–192px) generated from the full-bleed source. The default Android
  icon is fully replaced (manifest now sets icon/roundIcon).
- Version: versionCode 3 / versionName 0.3. Output copied to
  `../NutritionBridge-0.3.apk` (13,653,718 bytes). Signer SHA-256
  verified unchanged:
  `1dd707b98ddf99d133cc3aadc9adcc0c5efa7043f4f8714d56128c5ef50f0548`.
- Unit tests: same sandbox limitation as before (Gradle test compile
  "fails" on the detached-process problem after producing classes);
  the freshly compiled v0.3 test classes were run with JUnitCore:
  `OK (4 tests)`.
- Not yet exercised on a device: the fixed HC permission flow and the
  15-minute worker. If step 1 still fails on the Pixel 9a, the
  diagnostics log on the home screen will show the recorded exception
  or permission-missing entry verbatim.

## v0.4 (2026-12-09) — full Drive scope: the drive.file invisibility fix

Root cause found on-device with v0.3: setup completed and sign-in
worked, but imports reported "Imported 0 entries" with nothing in the
diagnostics log, even though a meal JSON placed in the Drive inbox by
another client (Mu's Drive connector) was definitely there. Under the
`drive.file` scope an app can only see files it created itself or that
were picked for it — files uploaded by other tools are invisible, and
listing the inbox "succeeded" with an empty result, so nothing failed
loudly. But the relay's whole premise is that other clients (the user's
AI tools) place the files. `drive.file` is therefore unusable for this
app, not merely inconvenient.

- **Scope**: `DriveAuth` now requests the single scope
  `https://www.googleapis.com/auth/drive` (constant `DRIVE_SCOPE`;
  serverClientId unchanged). The OAuth consent screen was updated
  separately to carry the scope; the project stays in Testing mode, so
  no Google verification is needed for the test user. SPEC section 5
  records that a public product release would need verification for
  this restricted scope, while Testing-mode own-project use is
  unaffected.
- **Re-consent handling**: existing installs hold only the old grant.
  `DriveClient.isInsufficientScope` recognizes the resulting HTTP 403
  (insufficientPermissions / ACCESS_TOKEN_SCOPE_INSUFFICIENT in the
  error body — `download()` now includes the body in its exception, like
  `requestJson` always did), and `DriveImporter.withClient` translates
  it to a dedicated `ReauthRequiredException` instead of a generic
  failure (checked before the 401 retry, and again after it — a fresh
  token would carry the same under-scoped grant). Callers then:
  - set the persistent `ImportStore.reauthRequired` flag and add one
    `reauth_required` diagnostics entry (only on the transition into
    the state, so failing passes don't flood the log);
  - the sign-in step requires sign-in again while the flag is set
    (`decideInitialScreen` routes there, and the step's action becomes
    the re-authorize button);
  - the home screen shows a re-authorization status line, disables the
    manual sync button, and the worker skips doomed syncs and just
    re-reminds (throttled, reauth wording) while the flag is set;
  - the worker also enters the same state when the token fetch itself
    raises `UserRecoverableAuthException`, which is how the missing
    consent surfaces in the background.
  The flag clears on the next successful Drive connection or sync.
- **One-tap re-authorize**: a "再認可する / Re-authorize" button on the
  home screen (and as the sign-in step's action while re-authorization
  is pending) signs out and immediately restarts sign-in, so the
  consent screen Google presents includes the full Drive scope.
  Cancelling leaves the flag set and the state untouched.
- Everything else from v0.3 is unchanged: wizard UI, 15-minute
  WorkManager import, diagnostics log, icon.
- Version: versionCode 4 / versionName 0.4. Output copied to
  `../NutritionBridge-0.4.apk` (13,661,970 bytes). Signer SHA-256
  verified unchanged:
  `1dd707b98ddf99d133cc3aadc9adcc0c5efa7043f4f8714d56128c5ef50f0548`.
- Unit tests: the Gradle test-compile task now dies on the sandbox
  daemon problem before producing classes (three attempts), so the
  test source was compiled directly with the embeddable Kotlin compiler
  (2.0.21, from the Gradle cache) against the freshly built v0.4 main
  classes and run with JUnitCore: `OK (4 tests)`.
- Not yet exercised on a device: the re-consent flow itself. Expected
  on-device sequence for the existing install: the first sync after
  the upgrade flags re-authorization (diagnostics + status), one tap
  on "再認可する" re-runs sign-in with the wider consent, and the JSON
  another client placed in the inbox becomes visible and imports.

## v0.5 (2026-12-09) — SAF-only transport: the public-release build

The service-level research (see SPEC section 11) settled it: the full
Drive scope is a restricted scope — unverified it carries the warning
screen plus a 100-new-user lifetime cap, and Drive's approved use cases
do not cleanly include a background importer, so verification refusal
is realistic. The public build therefore drops the Drive path entirely
and returns to SAF, the v0.1 transport, now draining an `inbox/`
subfolder instead of scanning the picked folder flat.

- **Transport**: `SafImporter.kt` (new) replaces both `Importer.kt`
  (v0.1 flat scan) and the Drive trio (`DriveAuth.kt`, `DriveClient.kt`,
  `DriveImporter.kt` — all deleted). The wizard's third step is now the
  folder pick: `ACTION_OPEN_DOCUMENT_TREE`, persisted **read+write**
  URI permission (write is needed to create subfolders and move
  drained files). The picked folder may live in Google Drive via its
  DocumentsProvider or in local storage. The app has no sign-in, no
  OAuth scopes, and no INTERNET permission (verified in the built APK:
  only WRITE_NUTRITION, POST_NOTIFICATIONS, and WorkManager's own
  permissions remain; no `googleapis.com/auth` strings in the dex).
  `play-services-auth` is gone from the dependencies, which is most of
  why the APK shrank from 13,661,970 to 11,956,871 bytes.
- **Structure**: if the picked folder lacks `inbox/` or `processed/`,
  the importer creates them via DocumentFile/`DocumentsContract`
  (setup-time `prepare()` and again on every sync pass). `prepare()`
  also drops the bundled FORMAT.md into the root when absent (best
  effort), keeping the SPEC section 8 self-recovery property the Drive
  path had.
- **Background**: same 15-minute WorkManager cadence and the same
  `EntryImporter` core (same parser, same UUID + clientRecordId
  dedupe). The periodic work is renamed to `saf_import_periodic` and
  `schedule()` cancels the retired `drive_import_periodic` work. The
  network-connected constraint is gone: a local folder must import
  offline too, and an unreachable Drive-backed folder just fails the
  pass — the next pass 15 minutes later is the retry. Rejected files
  stay in the inbox, are reported once (keyed by document id), and are
  now also written to the diagnostics log (new kind
  `validation_failed`), as the release checklist required.
- **Move strategy (the known SAF risk)**: implemented as a three-level
  fallback in `SafImporter.moveToProcessed`, because no single
  mechanism works across providers:
  1. `DocumentsContract.moveDocument` — a true move where supported
     (local storage providers generally support it).
  2. Copy the bytes into `processed/` via `createDocument` +
     stream copy, then `DocumentsContract.deleteDocument` on the
     original.
  3. If the delete is also refused — the expected case for the Drive
     DocumentsProvider, which historically supports neither move nor
     delete through SAF — the file's document id is recorded in
     `ImportStore` (`saf_imported_doc_ids`) and the file is left in
     the inbox; later passes skip it by document id before reading it,
     so it can never double-import. Both leave-behind outcomes surface
     once as a move failure in the result/notification.
  Which level a given device/provider actually lands on can only be
  learned on-device; see the validation risks below.
- **UI**: wizard is welcome → Health Connect → folder pick → home. The
  sign-in screen and the old SAF-fallback screen are deleted (the
  folder pick *is* the flow now); the home screen shows the picked
  folder, keeps history/undo and diagnostics, gains a change-folder
  button, and its existing sync button is the "Sync now" action (runs
  the same SAF import immediately). `ImportStore` lost the Drive
  bookkeeping (account, folder ids, reauth flag); the `reauth_required`
  diagnostics kind is retained only so entries recorded by v0.2–v0.4
  installs still render with a label. Strings are complete in ja + en
  (58 keys each, key sets verified identical).
- **Upgrade note**: a v0.4 install has no SAF folder picked, so after
  upgrading it lands on the folder step; its processed-UUID set and
  history carry over, so re-draining the same inbox cannot
  double-import. Takuma's personal v0.4 Drive build remains usable in
  parallel only until he installs this — same package/signature, so
  installing v0.5 replaces it (by design: one relay per device).
- Version: versionCode 5 / versionName 0.5. Output copied to
  `../NutritionBridge-0.5.apk` (11,956,871 bytes). Signer SHA-256
  verified unchanged:
  `1dd707b98ddf99d133cc3aadc9adcc0c5efa7043f4f8714d56128c5ef50f0548`.
- Unit tests: parser untouched; the test source was compiled with the
  embeddable Kotlin compiler (2.0.21; its own classpath additionally
  needs kotlin-stdlib, kotlinx-coroutines-core-jvm and trove4j from the
  caches) against the freshly built v0.5 main classes and run with
  JUnitCore: `OK (4 tests)`.
- **Not yet exercised on a device — the remaining validation risks**:
  (1) whether the Drive DocumentsProvider lets this app list, read,
  create subfolders in, and copy into a picked Drive tree at all, and
  which move-fallback level it lands on (expected: level 3, dedupe by
  document id — confirm the leftover file is indeed skipped on the
  second pass); (2) whether Drive-backed SAF reads in the background
  worker succeed while the device is idle/Doze (provider reads may be
  deferred until the Drive app syncs); (3) the setup `prepare()` path
  on a folder whose provider refuses directory creation. All three need
  one on-device pass with a real meal JSON before v0.5 replaces v0.4
  for daily use.

## Dependencies of note

- `androidx.health.connect:connect-client:1.1.0-alpha10` — fetched from
  Google Maven (dl.google.com) into the local repo; it was not present
  initially. The 1.1.0 release requires compileSdk 36 but only the
  android-35 platform is installed here; alpha10 declares minCompileSdk
  35 and carries the same 1.1.0 API surface this app uses.
- No analytics, ads, or networking SDKs (SPEC section 5).

# Updates and the path from the earlier Atom app

Atom 4 replaces the earlier Atom app (a separate, older codebase whose last release was `v3.4.5-atom.38`,
published 2026-11-24). Atom 4 starts with a **fresh release signing key** (owner decision, 2026-11-26: the earlier app was never launched publicly). A phone with the earlier app therefore cannot update in place: Android refuses an update signed with a different key, so that phone uninstalls the earlier app once and installs Atom 4. From then on every Atom 4 release updates in place. The importer (docs/IMPORT.md) still runs whenever an earlier app's data is present, e.g. on a phone restored from a backup.

## How an earlier install reaches Atom 4

Android accepts an APK as an update only when three things hold. Atom 4 keeps the id and version rules; the signing key is new:

| Rule | Earlier app | Atom 4 |
|---|---|---|
| Same `applicationId` | `io.github.namanwtf.atom` | `io.github.namanwtf.atom` (release builds) |
| Same signing certificate | earlier key (not reused) | new key, SHA-256 `D2:B8:3B:EC:…:7A:45:78`; the release workflow refuses to publish anything else |
| Higher `versionCode` | below `2026112500` | published releases start at `2026112601` |

The earlier app's updater calls `GET https://api.github.com/repos/namanwtf/atom/releases/latest`, reads
`tag_name` and `html_url`, strips a leading `v`, splits on `.` and compares segment by segment (numbers when both
segments are integers), ignoring its own `-atom.38` suffix. A normal (not draft, not pre-release) release tagged
`v4.0.0` or later is therefore newer than `3.4.5`. The app opens `html_url` in the browser, the user downloads
`atom-<version>.apk` and installs it over the earlier app. This repository now owns the name
`namanwtf/atom`, so every Atom 4 release is what the earlier app finds.

Atom 4's full certificate fingerprint is
`D2:B8:3B:EC:14:AD:2B:0E:E6:A0:18:85:46:1A:0A:9D:BD:78:A4:B3:D3:74:D2:92:71:4D:E8:63:B4:7A:45:78`.

Debug builds use `applicationIdSuffix = ".debug"` (`io.github.namanwtf.atom.debug`), so installing a CI debug
APK never touches a phone's release install. `tools/screenshots/capture.py` drives that id by default.

## Versions

- **Tag and `versionName`**: `4.<minor>.<patch>`. Each release takes the highest existing `v4.*.*` tag and adds
  one to the patch number; the first one is `v4.0.0`. The workflow never raises the minor number itself.
- **`versionCode`**: `yyyyMMdd * 100 + slot`, where `slot` is the 15-minute slot of the UTC day (0..95), the same
  rule the earlier app used. The release workflow takes the maximum of that value, the committed floor in
  `app/build.gradle.kts` plus one, and the previous release's code plus one, so it never decreases. The previous
  code is read from the last line of that release's notes (`versionCode N`, alone on its line), or else from its
  published APK; if a previous release exists and neither works, the run fails and publishes nothing.
- The committed values are `versionName = "4.0.0"` and `versionCode = 2026112600`. Only local and CI builds
  carry them; the workflow stamps the real values into the build file on the runner and never commits them, so
  the first published release has at least `2026112601`.

## Publishing (owner actions)

1. **Add two signing secrets to this repository** (Settings > Secrets and variables > Actions): `KEYSTORE_BASE64`
   (the release keystore, base64) and `KEYSTORE_PASSWORD`. `KEY_ALIAS` (default `atom`) and `KEY_PASSWORD`
   (default: the keystore password) are optional. Keep a private backup of the keystore: if it is lost, installed
   copies can never update again. Never replace the key once releases are out.
2. **Merge to `main`.** Every push to `main` runs `.github/workflows/release.yml`. If pushes landed before the
   secrets existed, run the workflow by hand (Actions > Release > Run workflow): a manual run releases `main`'s
   current tip. Do not re-run old failed runs; they skip anyway (below). The workflow:
   - fails at once, publishing nothing, if either required secret is missing or empty;
   - releases only the current tip of `main`, and only when the previous release tag is an ancestor of it; a
     commit that is already released, a re-run of an older push, or a tip that moved during the build skips with
     a notice, so older code can never become the latest release;
   - computes the tag and `versionCode`, runs the unit tests (`test testDebugUnitTest`), builds
     `:app:assembleRelease` and `:ondevice-pack:assembleRelease` (the optional on-device AI pack, below),
     zipaligns (`-P 16`) and signs both with `apksigner` (the decoded keystore is removed on exit);
   - checks for both APKs with `apksigner verify --print-certs` that there is exactly one signer and its SHA-256 is
     Atom 4's certificate, and with `aapt2` that the package name (`io.github.namanwtf.atom`, and
     `io.github.namanwtf.atom.ondevice` for the pack), `versionCode` and `versionName` are the stamped ones;
     any mismatch fails the run before publishing;
   - attaches `atom-<version>.apk` and `atom-<version>.apk.sha256` to the main release, and
     `atom-ondevice-<version>.apk` with its `atom-ondevice-<version>.apk.sha256` to a separate release
     (`sha256sum` format);
   - writes the release notes: a changelog of the commit subjects since the previous tag, the APK's SHA-256 and
     the `versionCode` line (there is no CHANGELOG file in the repository; the notes are the changelog);
   - publishes the main release with `gh release create` as a normal release marked latest, then checks it is not a
     draft or pre-release and that `releases/latest` now returns it; publishes the pack on a separate prerelease
     tagged `pack-v<version>`, which `releases/latest` and the in-app updater both skip, and checks it carries
     exactly its two files.

   The checkout keeps no credentials; only `gh` gets `GITHUB_TOKEN`, with `contents: write` on this job alone.
   Releases and tags created with that token do not start other workflow runs, so publishing never loops, and
   nothing is committed back to `main`. Pull requests build the unsigned release variant in `ci.yml`, so R8
   problems show before merge.

## The optional on-device AI pack

The app APK carries no on-device AI: no LiteRT-LM, no llama.cpp, no TFLite runtime and no wake-word models. They are
in a separate APK, `atom-ondevice-<version>.apk` (module `:ondevice-pack`, package
`io.github.namanwtf.atom.ondevice`), published on its own prerelease tagged `pack-v<version>` so the app's main
release page shows only the app. It is never installed; it is a signed container of code, native libraries and
models that the app loads into its own process.

- **Asset names.** The updater never treats `atom-ondevice-*` as an app update; the pack is fetched only by its exact
  name for the running version, from `GET /repos/namanwtf/atom/releases/tags/pack-v<versionName>`. That release is a
  prerelease, so the in-app updater (which reads `releases/latest` and filters out pre-releases) never offers it as
  an app update. Releases published before this split keep the pack on their own `v<version>` release; only new
  releases use the `pack-v<version>` tag.
- **Download.** Settings > LLM providers > On-device models shows "On-device AI (optional, about N MB)" with
  **Download** (the size comes from that release). The "Hey Atom" switches point there while the pack is missing.
  The pack is downloaded with the updater's code (`ReleaseFiles`) into `cache/atom4_ondevice_download/`, only from
  `https://github.com/namanwtf/atom/releases/download/`, and must match its published `.sha256`.
- **Checks before use.** `PackageManager.getPackageArchiveInfo(…, GET_SIGNING_CERTIFICATES | GET_META_DATA)` must
  show the pack's package name, exactly the app's signing certificate set (no key rotation for code that runs inside
  the app), and either exactly the running app's `versionCode` or the same pack interface fingerprint as the app
  (`atom.pack.interface` meta-data in both manifests). The file then moves to `files/atom4_ondevice/pack-<time>.apk` and is
  made read-only (Android 14 refuses writable dynamic code).
- **Loading.** A `DexClassLoader` with the app's class loader as parent and the native library path
  `<pack.apk>!/lib/arm64-v8a`: the pack's libraries are stored uncompressed and 16 KB page-aligned, so the linker maps
  them from the APK, and the AARs' own `System.loadLibrary` calls resolve into the pack. Atom's core interfaces,
  Kotlin and kotlinx come from the app (kept unrenamed by `app/proguard-rules.pro`); the pack's other classes are
  looked up in the pack first. The entry class `atom.ondevice.pack.PackEntry` implements
  `atom.core.ondevice.OnDeviceEngines`, and every call goes through that interface.
- **Versions.** The pack interface fingerprint (`packInterface` in the root `build.gradle.kts`) is a SHA-256 of
  what the pack is built from: `ondevice-pack/`, the engines, llama.cpp's pinned commit, `atom.core.llm` and
  `atom.core.ondevice` (the only parts of the app the pack calls; `PackInterfaceInputsTest` keeps it that way) and
  `gradle/libs.versions.toml`. After an app update with the same fingerprint the pack the user has stays in use, with
  nothing to download. When the fingerprint changed, the old pack is not loaded and this version's pack is fetched by
  itself as soon as there is a network (release builds); until then the screen shows "Update the on-device AI pack"
  with **Update pack**. A kept pack that still fails to link is treated the same way. The release workflow refuses
  to publish an app and pack whose fingerprints differ. **Remove pack** deletes it and frees the space; downloaded
  models stay.
- **Without the pack** on-device choices are hidden from the model picker, a saved on-device selection reads
  "Not selected" with a note, and "Hey Atom" explains that it needs the pack.
- **Debug builds** can install a locally built pack through a debug-only receiver (`DebugPackReceiver`, used by the
  Screenshots workflow through `tools/screenshots/install_pack.py`); it skips only the SHA-256 step.

## The in-app updater (About > Check for updates)

Atom 4 checks the same `releases/latest` endpoint, only when About opens or the user taps the row. It compares
versions by semantic-version order, picks the release's `atom-<version>.apk` and its `.sha256`, and only accepts
download links under `https://github.com/namanwtf/atom/releases/download/`. On the release build, tapping
**Update**:

1. asks for Android's "Install unknown apps" permission for Atom the first time (`REQUEST_INSTALL_PACKAGES`);
2. downloads the checksum file, then the APK into the app cache (`cache/atom4_updates`), refusing anything larger
   than the size GitHub published;
3. checks the APK's SHA-256 against the published one;
4. reads the APK with `PackageManager.getPackageArchiveInfo(…, GET_SIGNING_CERTIFICATES)` and requires the same
   package name, the same signing certificate as the running app (or a rotated key whose lineage contains it) and a
   higher `versionCode`;
5. hands it to Android's own installer through a `PackageInstaller` session. Android then asks the user to
   confirm. The confirmation opens from About while it is in front (once on its own, then with
   **Continue update**) and from an "Atom update ready" notification, never from the background. While a session
   waits, Update does not download again.

Installer errors are shown with Android's own message. A release without a usable APK and checksum pair, and every
non-release build (such as `io.github.namanwtf.atom.debug`), get a **Download** button that opens the release page
instead: a release APK cannot install over a different package name. No third-party services, no proxies, no
telemetry and no background checks are involved.

## Data after updating from the earlier app

Installing over the earlier app is a normal Android update, so Android keeps:

- the app's data directory (`/data/data/io.github.namanwtf.atom`) and everything in it;
- runtime permissions already granted (microphone, notifications, and so on) and "Install unknown apps";
- special access that Android records per component, such as an enabled accessibility service or notification
  listener, only when Atom 4 has a component of the same class name. Atom 4's are
  `atom.device.AtomAccessibilityService`, `atom.context.notifications.AtomNotificationListener` and
  `atom.voice.assist.AtomVoiceInteractionService`; if the earlier app used other class names, the user turns these
  on again once in Android's settings. Launcher shortcuts that point at an activity Atom 4 does not have
  disappear.

Atom 4 imports the earlier app's providers, API keys, ChatGPT and Grok sign-ins (when still valid), default model,
conversations and long-term memory once, in the background, on the first start that finds `databases/atom.db`; the user can run it
again from Settings > General > Data backup. The importer only reads: it copies `atom.db` with its `-wal`, `-shm`
and `-journal` files into `cache/atom4_import/`, opens the copy with plain SQLite (never Room), reads
`files/datastore/atom_settings.preferences_pb`, `files/memory/MEMORY.md` and the sign-in files in
`no_backup/provider_credentials/` (decrypted
with the earlier app's Keystore key, which the update keeps), writes through Atom 4's own stores, records what it
brought over in `files/atom4_legacy_import.json` and deletes the copy. MCP servers, skills, scheduled tasks and
other settings are not imported. Details: [IMPORT.md](IMPORT.md). Every file and folder Atom 4's own
code creates in `files/` (apart from the DataStore library's `datastore/` folder), `files/datastore/`,
`databases/` and `shared_prefs/`, and every Android Keystore alias it uses, has a name starting with `atom4`
(table below), a prefix new in Atom 4. Atom 4 never opens or changes any other name there, and it deletes only the
fixed list of the earlier app's files below.

**The earlier app's files are kept for 7 days after a successful import, then removed.** The earlier app stored API
keys unencrypted (`model_providers.api_key` in `databases/atom.db`); Atom 4 keeps the imported keys in its vault,
encrypted with an Android Keystore key, so the plaintext copy should not stay on the phone. Once an import run
finishes with no error and no failed provider, conversation or sign-in, the next start at least 7 days later
deletes `databases/atom.db` with its `-wal`, `-shm` and `-journal` files, the `no_backup/provider_credentials/` folder,
`files/datastore/atom_settings.preferences_pb` (and its `.tmp`), `shared_prefs/atom_mcp_secrets.xml`,
`atom_speech_secrets.xml`, `atom_image_gen_secrets.xml` and `atom_web_tools_secrets.xml` (each with its `.xml.bak`),
`files/memory/MEMORY.md` (with `.bak` and `.new`, and only once the memory was imported: memory never holds the
removal up, is retried at each start, and a file that cannot be merged is kept until the user deletes it separately
in Data backup), and then the earlier
app's Keystore aliases `atom_provider_credentials_v1`, `atom_mcp_credentials_v1`, `atom_speech_credentials_v1`,
`atom_image_gen_credentials_v1` and `atom_web_tools_credentials_v1`. The week leaves time to run the import again. The user can remove them sooner from Settings > General > Data backup > Remove previous
Atom's data. Without a successful import nothing is removed automatically; that row stays, with a warning that
data not imported yet would be lost. The removal is recorded as `legacyCleanedAt` in
`files/atom4_legacy_import.json`. The earlier app's other files (generated pictures, character, terminal and skills
folders, `files/bubble_history.json`) stay in the app's private storage until the user clears it (Android Settings > Apps > Atom >
Storage > Clear storage, which also clears Atom 4's own data).

| Store | Atom 4 names |
|---|---|
| DataStore (`files/datastore/<name>.preferences_pb`) | `atom4_settings`, `atom4_providers`, `atom4_vault`, `atom4_runtime`, `atom4_appearance` |
| SQLite (`databases/`) | `atom4_notification_history.db` |
| SharedPreferences (`shared_prefs/<name>.xml`) | `atom4_overlay`, `atom4_web`, `atom4_speech`, `atom4_litert_backend`, `atom4_root`, `atom4_charge_limit`, `atom4_tool_switches`, `atom4_system`, `atom4_clock`, `atom4_automation_places`, `atom4_extend_secrets` |
| Android Keystore aliases | `atom4.vault`, `atom4_extend_secrets` |
| Folders and files in `files/` | `atom4_ondevice/`, `atom4_conversations/`, `atom4_run-journal/`, `atom4_models/`, `atom4_characters/`, `atom4_linux/`, `atom4_workspace/`, `atom4_extend/`, `atom4_attachments/`, `atom4_shared/`, `atom4_generated_images/`, `atom4_automation/state.json`, `atom4_undo_journal.json`, `atom4_firewall_rules.json`, `atom4_legacy_import.json` |

These distinct names are also why old files cannot crash Atom 4 at startup: a file of another format with the same
name would otherwise be read (a DataStore or SharedPreferences type mismatch throws, an SQLite database with a
higher version cannot be opened, a Keystore key with other parameters cannot encrypt, and some stores clean or
roll back their folders when they open). Atom 4 was never released under this id before, so the names needed no
migration. Keep new stores on the `atom4` prefix.

What the promise does not cover:

- **Libraries' own stores.** WorkManager keeps its database (`databases/androidx.work.workdb`) under the library's
  fixed name, shared with the earlier app if it used WorkManager. Work the earlier app scheduled stays queued; its
  worker classes do not exist in Atom 4, so a one-time job is marked failed when it comes due and a periodic one
  fails again each period, without crashing the app. WebView keeps its profile in its own folders
  (`app_webview/`), and androidx ProfileInstaller writes its `files/profileinstaller_*` markers.
- **`cache/`.** Android may clear it at any time, and Atom 4 and its libraries keep temporary files there (the
  built-in browser also clears the WebView cache). Atom 4's own cache files still use the prefix
  (`atom4_updates/`, `atom4_ondevice_download/`, `atom4_models_dev_catalog.json`, `atom4_import/`), so a cached file the earlier app left is
  never read.
- **Commands the user runs.** The Android shell tool starts in `files/` with `HOME` set to it, so a command the user
  or the agent runs there can read or change any file, including the earlier app's.

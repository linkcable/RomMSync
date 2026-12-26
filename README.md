# RomMSync

Two-way ROM mirroring and safe save syncing between an Android handheld and a self-hosted
[RomM](https://github.com/rommapp/romm) server. It's built for the **AYN Thor**, with a dual-screen
companion and controller-friendly UI, and works on any Android 10+ device.

## What it does

| Area | Behaviour |
|---|---|
| **ROM pull** | Pages through `GET /api/roms?limit=1000` into Room, fetching file lists only for new or changed games (all of them once a week, in the background), then queues a WorkManager download for every ROM missing locally. Downloads stream to `<name>.part`, resume with HTTP `Range`, check the size, then rename atomically. Small files of folder games download eight at a time. |
| **ROM push** | A FileObserver on every platform folder (4 s debounce plus a file-stability check) and a periodic scan. A new file is matched by name+size, then MD5/SHA-1, then Title ID, then `/api/roms/by-hash`. It's uploaded only when nothing matches, using RomM's chunked upload (`/api/roms/upload/start` → `PUT` chunks → `/complete`). A cancelled upload isn't retried until you choose **Force Re-sync**. |
| **Switch updates and DLC** | Recognised by title ID (file name, or the ticket inside an NSP), else by folder or name. Ones on the device are uploaded into their game's `update` / `dlc` folder in RomM (needs RomM 5.3+), never as separate games. Ones on the server are added to games you have: inside the game's folder, or in `updates/<game>/` beside a single-file game. Outdated updates are skipped. With *Only download games I choose*, get them from the game's page. |
| **Saves** | Per-emulator profiles (path or SAF tree, File vs Folder, Filename / Title ID / Manual match). Folder saves are zipped deterministically (STORED, fixed timestamps, sorted entries), so the same content gives the same MD5 on every device. |
| **Conflicts** | Uses `POST /api/sync/negotiate` and checks the result against a local baseline hash. A save is only ever overwritten on a clean fast-forward. In every other case the server copy is staged, a `pending_conflicts` row is written, and a high-priority notification deep-links to the side-by-side review screen: **Keep Local**, **Keep Server** or **Keep Both**. |
| **App updates** | Checks this repo's GitHub releases once a day (can be turned off) and updates from **Settings → App updates** or the Home banner. The APK must match GitHub's SHA-256 and the installed app's signing key, and Android asks you to confirm. No RomM details are sent. |
| **Older RomM** | If `/api/sync` isn't there (RomM < 4.9), a baseline-based planner uses `/api/saves`. The safety rules are the same. |

## Project layout

```
app/src/main/java/com/rommsync/app/
├── data/
│   ├── local/        Room: entities, DAOs, AppDatabase
│   ├── remote/       Retrofit RommApi, tolerant JSON parsers, interceptors, streaming bodies
│   ├── prefs/        EncryptedSharedPreferences (URL + token in Android Keystore)
│   └── repository/   SyncRepository, ServerSetupRepository
├── sync/
│   ├── HashAndTitleIdUtil, DeterministicZipUtil
│   ├── ManifestSync, RomReconciler, AddOnReconciler, SwitchContent, RomDownloader, RomUploader, RomDirectoryWatcher
│   ├── SaveDiscovery, SaveTransfer, SaveSyncEngine, ConflictResolver
│   ├── storage/      StorageNode: File + SAF behind one interface
│   └── worker/       RomMirrorWorker, RomTransferWorker, SaveSyncWorker, ConflictResolutionWorker, SyncScheduler
└── ui/               theme, components (D-pad focus ring), onboarding, dashboard, library,
                      emulators, activity/settings, conflict, dualscreen, navigation
app/src/main/assets/emulator_profiles_seed.json   Seed profiles (Peanuts Native, Eden, Azahar, Cemu, ARMSX2, WatermelonDS, RetroArch)
```

## AYN Thor dual screen

* **Dual** (the default, in Settings → Display): Sync Now, live transfers and conflict alerts sit on the bottom
  touchscreen through an Android `Presentation`. The top screen keeps full navigation with a side rail in landscape.
* **Single**: everything stays on the main screen.
* Controller: the D-pad moves a visible focus ring, and **L1/R1** switch tabs.

## Building

Requires JDK 17 and the Android SDK (compileSdk 35). Open the folder in Android Studio, or:

```bash
gradle wrapper --gradle-version 8.11.1   # once, if you don't use Android Studio
./gradlew assembleDebug
./gradlew testDebugUnitTest
```

## First run

1. Enter your RomM URL (LAN, reverse proxy or Tailscale) and a **Client API Token** (`rmm_…`), then tap **Test Connection**.
2. Grant **All Files Access**.
3. **Choose your ROMs folder (required).** RomMSync scans internal storage and SD cards for ROM libraries and shows
   how each RomM system maps to a sub-folder. It understands common names (`ds` for `nds`, `gc` for `ngc`, any
   capitalization). If a system has two folders (`switch-2` and `Switch2`), games in both count as present. ROM mirroring stays off until you choose a folder, and games already there are matched instead of downloaded.
4. **Choose what to download**: pick games yourself (**Library → Select games**), or mirror the whole library. Change it any
   time with *Only download games I choose* in Settings. If a whole-library sync would transfer more than 20 games or 20 GB, it waits for your OK on Home.
5. **Saves are separate.** In **Emulators**, confirm each profile's folder and switch it on, then tap **Sync Saves**.
   (Turn on *Auto-sync saves after ROMs* in Settings to have saves sync automatically.)

**Stop syncing** (under the ring) cancels the current sync and all queued transfers. Partial downloads resume next time.

## RomM compatibility notes

* Endpoints were checked against RomM 4.9.x backend source. The negotiate schema differs between the
  RomM docs (`type`, `noop`) and client libraries (`action`, `no_op`), so both are accepted.
* Uploaded ROMs show as *Uploading / waiting for index* until RomM's scan picks them up. They are never uploaded twice.
* RomM keeps entries for files that are gone from its library. If the same game is there under another entry (another
  format, or a folder), the old entry is hidden; so are empty 0-byte entries. Otherwise it shows as *Missing on Server*.
* Folder games are downloaded file by file. RomM 5.x reports `has_multiple_files: false` for ones with subfolders, so
  the `files` list decides.
* Adding an update or DLC to a single-file game makes RomM move that game into a folder of the same name. Its entry, saves and metadata stay.
* If RomM lists a system twice (two entries with the same folder), they are synced as one.
* A reverse proxy must allow 32 MiB request bodies (`client_max_body_size 64m;` in nginx).

## Running the demo (no real RomM needed)

`docs/mock_romm.py` is a small stand-in for the RomM API with 12 invented games and generated covers. It also has a
server-side save that conflicts on purpose:

```bash
python3 docs/mock_romm.py 8787            # then use http://10.0.2.2:8787 and token rmm_demo_token in the emulator
```

To mimic the AYN Thor, give the AVD a 1920×1080 main display at 400 dpi plus a second display
(`hw.display1.width=1080`, `hw.display1.height=1240`, `hw.display1.density=320`). The companion panel then
appears on the second display. Screenshots from the emulator run are in `docs/screenshots/`.

# MB Files project memory

Updated December 15, 2026. The workspace is D:\Android\re2\MBFileManagerTV. The Kotlin namespace is com.mbclone.tvfm and the installed package is com.mbclone.tvfilemanager. The application serves TV remotes and phone touch input.

## Build and device

Run build.cmd assembleRelease from the project root. Check build.log for exit=0 and confirm the APK version in app/build/outputs/apk/release/output-metadata.json. Versioned artifacts live in the sibling builds folder. Signing credentials are local and excluded from git.

On December 15 the JAWWY-TV-2.0 reported version 3.1.2 (code 28) after an on-device update. Its address changed from 192.168.3.6 to 192.168.3.19. Use adb mdns services to rediscover it. The normal update route on this TV is to open the APK in Downloads and use Android's package installer. The 3.1.2 update completed and the app opened; an earlier 3.1.0 installer attempt briefly resurfaced showing Installing.

Version 3.1.0 release built successfully. The signed APK is D:\Android\re2\builds\MBFileManagerTV-3.1.0.apk. The TV screenshot is D:\Android\re2\mbfm-ref\mbglass-tv-3.1.0.png. It shows the translucent side panel, toolbar, chips and file cards at 1920x1080. This verifies rendering only; no phone screenshot exists yet.

## Copy engine

Ops.kt handles transfers. Fs.kt handles filesystem operations and the Storage Access Framework fallback. MainActivity.kt owns clipboard, selection, destination and conflict dialogs.

Version 3.0.0 could delete an existing destination before replacement succeeded. Folder merges could also truncate existing files in place. Version 3.0.1 stages replacements in a temporary sibling, checks the staged length, then renames it over the old file. File/folder collisions report an error. Replacement needs space for the temporary file. A provider that blocks direct staging or rename may reject Replace. A multi-file merge commits one file at a time.

## Evidence and outstanding checks

Earlier 2.x TV runs verified normal USB copy with matching checksums for a small text file and a 60 MB file, Keep both, selection and Trash. Those runs did not exercise interrupted Replace.

Regression checks for 3.0.1: use disposable source and destination folders containing the same filename with different contents. Verify successful Replace by checksum. Cancel a larger replacement and verify the old destination and source survive. Repeat inside a merged folder and on USB. Confirm storage-provider failures preserve the destination. A process kill may leave a hidden .mbfm-*.part sibling.

The 3.x browser redesign lives in MainActivity.kt, FileAdapter.kt, Tree.kt and the shared drawable resources. Phone rendering and the full set of editors and network providers still need device coverage.

## Function test status (December 15, 2026)

Version 3.1.2 (code 28) is installed on the JAWWY TV. Signed release build succeeded using the workspace Gradle cache and in-process Kotlin compiler. The long file-action menu uses two columns and shorter labels on TV; screenshot: `D:\Android\re2\mbfm-ref\mbfm-menu-tv-3.1.2.png`. UI bounds showed ten actions in five rows, from y=405 to y=781 on a 1920x1080 screen. D-pad DOWN moved focus to Properties and LEFT moved it to Create ZIP; the dialog was then closed without acting on a file. This confirms layout and navigation, not the underlying file actions. `GPT.md` contains repository-facing build and test notes.

Confirmed in earlier 2.x TV runs: ordinary USB copy with matching checksums (small text and 60 MB file), Keep both, multi-selection, Move to Trash, library counts/views. These do not prove the 3.x replacement fix or all features.

Confirmed for 3.1.0: signed release build completed; TV package version reported 3.1.0; MainActivity rendered at TV resolution with folder tree, breadcrumb, toolbar, filter chips and file cards. A disposable folder /sdcard/Download/MBGlassQA1215 contains notes.txt, table.csv, sample.zip, sample.png, sample.pdf and silent.wav. It is test data, not user data. The TV package installer resurfaced with an Installing modal when test interaction resumed; do not claim a functional test passed while that modal is present.

Still needs hands-on checks on 3.1.0: copy, move, replace, cancel, Keep both, Skip, rename, delete and Trash restore/empty; search, sort, grid/list, favorites, properties, shares, app list, duplicate finder; PDF, image, audio/video and Office viewers; photo/video/text editors; archive browse/extract/create where supported; SMB, FTP, FTPS, SFTP, WebDAV and phone bridge with configured servers; SAF/USB paths; phone touch layout and TV remote focus. Record each result and fix reproducible failures. Keep replacement test data separate from personal files and verify hashes before cleanup.

## Update (December 16, 2026)

Version 3.3.8 (versionCode 40) built successfully as a signed release. The file type text on file icons is smaller (7sp for larger icon tiles, 5sp for compact tiles), with font padding removed. The white TV layout, compact navigation and menu styling from the 3.3.x redesign are included. APK: `app/build/outputs/apk/release/app-release.apk`; it was copied to `/sdcard/Download/MBFileManagerTV-3.3.8.apk`.

Installed the APK on JAWWY_TV_2_0 through MB Files and the system installer. `dumpsys package` reported versionName 3.3.8 / versionCode 40. The app launched back into its Download folder at 1920x1080. Screenshot: `app/build/qa-tv-338-live.png`. This verifies the release build, TV installation, launch, and main-screen rendering; it does not verify all file operations or viewers. The project remote is the private repository `https://github.com/mbnetworku/MBFileManagerTV`.

Disposable TV checks: PDF and TXT type tags rendered at the reduced size. Copied `copy-check.txt` from a temporary Source folder into Destination; source and destination MD5 were both `7223b19dfb84b42a0cff7ecb68403cb1`. Pressing the remote Back key in Source returned to its immediate parent. The uniquely named QA folder was removed afterward. No personal files were used.

## Update (December 17, 2026)

Version 3.3.9 (versionCode 41) built successfully as a signed release. `ApkmInstaller.kt` streams the base APK and split APKs from a ZIP-based APKM into one Android `PackageInstaller` session, then forwards Android's install confirmation. The browser has an Install APKM action and recognizes APKM as an app package. `Appearance.kt` follows the device's light/dark setting by default; a Theme toolbar button and More > Appearance offer Light and Dark overrides. Dark colors, dialogs, file cards and focus states use night resources. Theme recreation saves the current folder, cursor, search/library view, selection and clipboard.

The signed APK is in `/sdcard/Download/MBFileManagerTV-3.3.9.apk` on the TV. A read-only inspection of an existing APKM on the TV found `base.apk`, many `split_config.*.apk` entries and `info.json`, matching the supported ZIP-based structure. The TV was showing the AirPlay receiver, so no install or theme interaction was performed on the TV during this update. Its installed file manager version remained 3.3.8 at that point. Build output: `app/build/outputs/apk/release/app-release.apk` (SHA-256 `F9548BCC744752B107F21447AE1751D7475E7EA46D6709F55AE1318B5DCE6DC1`).

## README, security policy, and download release (December 17, 2026)

The repository was confirmed public through GitHub; older entries describing it as private are historical. Redesigned README.md with a direct APK button, installation steps, TV controls, appearance/APKM guidance, feature limits, permissions, and version-specific test status. SECURITY.md documents private reporting and existing network/credential limitations; these documentation changes do not fix app code. GPT.md and docs/RELEASING.md explain how to keep release asset names and validation accurate.

Published release v3.3.9 from source commit `9e82b7582577ec0cd1e925c2a32c0d49b0bc696b`, with `MBFileManagerTV.apk` (7,406,173 bytes) and `SHA256SUMS.txt`. The APK's v1/v2 signatures, package ID, version 3.3.9/code 41, and ARM64/ARMv7 libraries were verified. An anonymous download through the README's latest-release URL matched the signed local APK and published SHA-256. No APK rebuild or additional device test was performed for this documentation update.

GitHub private vulnerability reporting was enabled and read back as enabled. SECURITY.md notes current SFTP host-key verification, FTPS identity-checking, cleartext transport, and reversible credential-storage fallback limitations. These remain pending implementation review; do not describe the app as security-audited or all functions as tested.

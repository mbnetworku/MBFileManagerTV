# MB File Manager TV: notes for coding assistants

This is the Kotlin Android project for MB Files. It runs on Android TV with a D-pad and on phones with touch. The application ID is `com.mbclone.tvfilemanager`; source is in `app/src/main/java/com/mbclone/tvfm`.

## Build

- Use JDK 17, Android SDK in `D:\Android\re2\tools\sdk`, Gradle 8.7, and `assembleRelease`.
- The release signing settings are local in `keystore.properties`. Never commit that file, a keystore, or `local.properties`.
- Bump `versionCode` and `versionName` for each TV update. Verify the output version in `app/build/outputs/apk/release/output-metadata.json`.
- On this PC, the user profile's `.gradle/native` directory can deny access to a lock file. A workspace Gradle cache at `D:\Android\re2\.gradle-mbfm` works. Kotlin compilation may need `-Pkotlin.compiler.execution.strategy=in-process`.

## UI and navigation

- `MainActivity.kt` builds the browser, folder tree, toolbar, search, selection, clipboard, and action dialogs.
- `Ui.kt` contains `showTv()` and `tvSelector()`, which turn Android dialog lists into focusable remote-friendly rows. Long TV menus use two columns; phone menus use one column.
- Keep menu labels short and the focus outline obvious. Check both 1920x1080 TV and narrow phone layouts after changes.
- Version 3.3.9 includes the white TV layout, compact glass surfaces and navigation restoration fixes. It restores the browser folder, focus item, search or library after returning from viewers and tools. File type tags are reduced to 7sp or 5sp depending on icon size. Shared selectors and gradients live in `app/src/main/res/drawable`; `glass_dialog.xml` is the dialog window background. Keep file thumbnails and editor content in their real colors, since those are user content rather than UI decoration.
- `Appearance.kt` follows the device's light/dark setting by default and saves Light or Dark overrides from the Theme toolbar button. Dark resources are in `values-night` and `drawable-night`. Theme recreation saves the current browser view and clipboard.
- `ApkmInstaller.kt` streams the APK files inside a ZIP-based APKM into one Android package installation session. Android still asks for installation approval. APKM can be opened from the browser or selected through its Install APKM action. Older encrypted APKM files may need a newer download.
- `FileAdapter.kt` draws files and type icons; `Tree.kt` draws the navigation tree. Shared colours and backgrounds live under `app/src/main/res`.

## File safety and tests

- `Ops.kt` performs copy and move; `Fs.kt` handles storage access. Replacements stage a new file before renaming it over the destination. Test Replace, cancel, Keep both, Skip, USB/SAF writes, and folder merges with disposable files and hash checks.
- On the JAWWY TV, ADB-installed apps may be removed. Copy the APK to `/sdcard/Download`, open it inside MB Files, and use the Android package installer. Verify the package version with `dumpsys package` afterward.
- Do not treat a successful build as proof that every feature works. `AI_MEMORY.md` records confirmed TV results and remaining checks. Add dated evidence when testing a feature.
- Only use disposable test files for destructive actions; keep personal files untouched. Do not alter system security settings to make installation work.

## Repository

The project repository is `https://github.com/mbnetworku/MBFileManagerTV`. Push source changes only when the user explicitly asks in the active request. Keep signing material, APK outputs, local machine settings and build caches out of commits.

## Downloads and security documentation

- The README download button expects `MBFileManagerTV.apk` and `SHA256SUMS.txt` on the latest GitHub Release. Keep those names stable; follow `docs/RELEASING.md` when publishing an authorized update.
- `SECURITY.md` describes permissions, private reporting, and existing network/credential limitations. Do not claim these limitations are fixed without code changes and validation.
- Keep README test status tied to the version actually tested. A signature check or build pass does not establish TV functionality.

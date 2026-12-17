<div align="center">

# MB Files

### Your files. Your TV. One place.

A file manager for **Android TV and Android phones**, with remote navigation, compact glass-style panels, and light or dark appearance.

<a href="https://github.com/mbnetworku/MBFileManagerTV/releases/latest/download/MBFileManagerTV.apk">
  <img src="docs/assets/download-apk.svg" alt="Download the latest Android APK" width="280" height="64">
</a>

**Android 5.0+ · ARM 32-bit & 64-bit · Current release: 3.3.9**

[Release notes](https://github.com/mbnetworku/MBFileManagerTV/releases/latest) · [Installation](#install-on-your-tv-or-phone) · [TV controls](#use-your-tv-remote) · [Security](SECURITY.md) · [Report a bug](https://github.com/mbnetworku/MBFileManagerTV/issues)

</div>

---

## Start with your files

Browse internal storage, USB drives, and supported SD cards from a folder tree. Switch between a grid and a list, find a document, open a video, or copy files to another drive without leaving the app.

| Organize | Open & edit | Connect |
| --- | --- | --- |
| Copy, move, rename, and select multiple files | PDF, image, audio, and video viewers | SMB / Windows shares and NAS |
| Search, sort, favorites, and library categories | Office document previews and a text editor | FTP, FTPS, and SFTP servers |
| Trash with restore, plus a duplicate finder | Photo editing and video trim / shrink tools | WebDAV servers |
| ZIP creation and archive extraction | APK and ZIP-based APKM installation | Optional phone keyboard over your local network |

**New in 3.3.9:** install ZIP-based APKM bundles through Android's installer, follow the device's appearance automatically, or choose Light or Dark yourself.

## Install on your TV or phone

1. **[Download MBFileManagerTV.apk](https://github.com/mbnetworku/MBFileManagerTV/releases/latest/download/MBFileManagerTV.apk).** This is the app installer; GitHub's “Source code” ZIP is for developers.
2. Transfer the APK to your TV's **Download** folder or a USB drive. On a phone, open it from Downloads.
3. Open the APK in your existing file manager. If Android asks, allow that file manager to install apps, then choose **Install** or **Update**.
4. Open **MB File Manager TV** from your apps. Grant storage access when prompted so it can show and manage your files.

Install updates over the existing app using the same signing key. If Android rejects an update, check the error before uninstalling: uninstalling removes app settings and saved connections. Device-managed installation restrictions must be handled through the device's supported settings or administrator.

The release includes **ARM64 and ARMv7** native libraries. It does not include x86 emulator libraries. Storage access and USB write support depend on the Android version, device firmware, and drive format.

<details>
<summary><strong>Check your download</strong></summary>

Each release includes [SHA256SUMS.txt](https://github.com/mbnetworku/MBFileManagerTV/releases/latest/download/SHA256SUMS.txt). On Windows, run this in the folder containing the downloaded APK:

```powershell
Get-FileHash .\MBFileManagerTV.apk -Algorithm SHA256
```

Compare the result with the checksum file from the same release. Matching values confirm that the download matches that release asset; they are not a malware scan.

</details>

## Use your TV remote

| Control | Action |
| --- | --- |
| Direction buttons | Move focus between files, folders, and controls |
| OK / Select | Open the highlighted item or activate a button |
| Hold OK, or press Menu / Info on a file | Show its actions |
| Back | Close the current dialog or selection; in normal folder browsing, go up one folder |
| Select in the toolbar | Enter multi-select, then press OK on the files you want |
| More | Find tools such as network connections, apps, duplicate finder, and help |

On a phone, tap to open and hold an item for its actions.

### Copy or move a file

1. Highlight a file and choose **Copy** or **Cut** from its actions. Use **Select** first for several files.
2. Open the destination folder, including a USB drive if needed.
3. Choose **Paste here**. If names clash, choose **Replace**, **Skip**, or **Keep both**.
4. Wait for the transfer to finish before unplugging a drive. Use the progress dialog to cancel a running transfer.

Local moves remove a source only after its copy succeeds. Local replacements stage the new file before replacing the old one, so they need extra free space. Keep backups of important files; **Delete forever** and **Empty Trash** cannot be undone by the app.

### Choose your appearance

Open **Theme** in the TV toolbar, or **More → Appearance**:

| Setting | Result |
| --- | --- |
| Use device setting | Follow Android's light/dark setting; this is the default |
| Light | Keep the light background and glass-style panels |
| Dark | Keep the dark background and glass-style panels |

On a TV that does not expose a system dark-mode setting, choose Light or Dark manually. Glass-style surfaces are part of the app's design; they do not require a system-wide blur effect.

### Install an APKM

Open a `.apkm` file, or choose **Install APKM** from its actions. MB Files sends the base and split APKs to Android as one installation session. Review Android's confirmation to finish.

This supports **ZIP-based APKM files**. Older encrypted APKM formats are not supported. Android checks package signatures and device compatibility; installing a bundle does not make a phone-only app suitable for a TV remote.

## File formats and network connections

| Type | Included support | Limits to know |
| --- | --- | --- |
| Archives | Read / extract ZIP, RAR / RAR5, 7z, TAR, and other libarchive-supported formats; create ZIP | RAR and 7z creation are not included; archive compatibility varies |
| PDF | Built-in PDF viewer | Password-protected PDFs are not supported |
| Office | DOCX, XLSX, PPTX, OpenDocument, and CSV previews | Basic viewing; complex layouts may differ from the original; not a full Office editor |
| Media | Image, music, and video playback; photo and video tools | Playback and export depend on device codecs and resources |
| Network | SMB, FTP, FTPS, SFTP, and WebDAV | Requires your own server, address, and credentials |

Open **Network & Cloud** from the navigation or More menu to add a server. Google Drive, Dropbox, and OneDrive OAuth connections are **not included**. Review the [network and credential limitations](SECURITY.md#network-and-saved-credentials) before using sensitive accounts.

## Permissions and security

| Access | Why the app requests it |
| --- | --- |
| Files / all-files access | Browse and manage shared storage, including supported removable drives |
| Network / Wi-Fi information | Reach configured servers and support local phone input |
| Foreground service / wake lock | Keep long file transfers running |
| Install / delete packages | Hand app installation and removal to Android's system flows |

Read the [security policy](SECURITY.md) for download verification, current limitations, and private vulnerability reporting. For ordinary crashes, layout issues, or failed operations, [open a bug report](https://github.com/mbnetworku/MBFileManagerTV/issues/new) with the app version, Android version, steps, and exact error. Remove personal filenames and credentials from screenshots or logs.

## Release and test status

**3.3.9 builds successfully as a signed release.** Its APKM installer and automatic appearance controls still need hands-on verification on the TV. A successful build is not proof that every function works.

TV checks on **3.3.8** confirmed installation, launch, main-screen rendering, a disposable file copy with matching checksums, and Back returning to the immediate parent folder. Full coverage of viewers, editors, network providers, phone layouts, and interrupted file replacement is still pending. See [AI_MEMORY.md](AI_MEMORY.md) for dated evidence and remaining checks.

## Build from source

The app code is Kotlin with Android Views. Archive handling uses native libarchive; AndroidX, Media3, and networking libraries provide additional functionality.

1. Install **JDK 17**, **Gradle 8.7**, **Android SDK Platform 34**, and **Build Tools 34.0.0**.
2. Clone this repository and configure the SDK location in your local `local.properties` file (`sdk.dir=...`).
3. From the project root, run `gradle assembleDebug`. The output is `app/build/outputs/apk/debug/app-debug.apk`; the debug app uses a separate `.debug` application ID.
4. For a signed release, configure your own `keystore.properties` with `storeFile`, `storePassword`, `keyAlias`, and `keyPassword`, then run `gradle assembleRelease`.

There is no Gradle wrapper in this repository. `build.cmd` contains the maintainer's Windows paths; edit those for your machine or use your installed Gradle directly. The checked-in `gradle.properties` uses the Windows certificate store; on other operating systems, remove its `WINDOWS-ROOT` trust-store overrides in your local checkout.

Release output: `app/build/outputs/apk/release/app-release.apk`. Without `keystore.properties`, the current build uses debug signing, which cannot update an installation signed with the project's release key. Never commit signing keys, passwords, or local SDK settings.

[Contributor notes](GPT.md) · [Test history](AI_MEMORY.md) · [Release publishing guide](docs/RELEASING.md) · [Security policy](SECURITY.md)

# MB File Manager TV

A file manager for Android TV and phones, written in Kotlin (no Java app code).

- Folder tree, library views (images, videos, audio, documents, recent, favorites), grid or list
- Copy / move / delete / rename with progress, conflict choices, size checks and USB/SD fallback
- Zip, RAR/RAR5, 7z, tar and more (native libarchive), PDF, Office (docx/xlsx/pptx/odf/csv), text editor
- Photo editor, video editor (lossless trim, shrink), music/video player, trash, duplicate finder, apps manager
- ZIP-based APKM split-package installation through Android's install confirmation screen
- Appearance follows the device by default; the Theme button lets the user choose Light or Dark
- Network: SMB, FTP, FTPS, SFTP, WebDAV

Build: `build.cmd assembleRelease` (JDK 17, Gradle 8.7). Put your own signing details in `keystore.properties`
(not included in this repository).

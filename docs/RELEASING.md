# Publishing an APK download

The README button targets the asset **`MBFileManagerTV.apk`** on the latest published release. Keep this asset name stable so the button continues to work after an update. The release tag and Android version identify the build.

1. Build from the intended source commit using the release signing key. Check `output-metadata.json`, the package ID, version name/code, and `apksigner verify` output. Do not publish a debug-signed fallback as an official update.
2. Copy the signed APK into an ignored staging directory as `MBFileManagerTV.apk`. Generate `SHA256SUMS.txt` for those exact bytes; never include keystores or local configuration.
3. Write release notes describing changes, device compatibility, completed checks, pending tests, and relevant limitations. A build pass must not be described as a full functional test.
4. Create a draft GitHub Release with a version tag pointing to the source commit that produced the APK. Attach `MBFileManagerTV.apk` and `SHA256SUMS.txt`.
5. Check the draft's tag, notes, asset names, sizes, and checksums before publishing. For the normal download button, publish a non-draft, non-prerelease release and mark it latest. Use prereleases for builds that should not replace the normal download.
6. Download the published APK through the README's `/releases/latest/download/MBFileManagerTV.apk` URL and compare SHA-256 with the signed local artifact. Check the checksum link too.
7. Update the README's current version and test status. Record release evidence in `AI_MEMORY.md`; keep personal device details out of public release notes.

The repository must be public for anonymous downloads. A release in a private repository requires repository access. Do not change visibility as part of publishing unless the owner authorizes it.

GitHub's Security tab reads the root `SECURITY.md`. Private vulnerability reporting must also be enabled in repository settings for the policy's private report link to work. Do not claim that reporting enables automated security scanning.

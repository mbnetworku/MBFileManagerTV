# Security policy

MB Files manages local files, opens documents and archives, connects to servers, and starts Android app installation flows. This page explains how to report a vulnerability and the security limits of the current implementation. It is not a claim that the app has passed a security audit.

## Report a vulnerability privately

Use **[Report a vulnerability](https://github.com/mbnetworku/MBFileManagerTV/security/advisories/new)** in this repository's **Security → Advisories** area. A GitHub account is required. Do not put passwords, personal files, or unpublished exploit details in public issues.

Include:

- The app version, Android version, and affected feature.
- The security impact and the access needed to reproduce it.
- Reproduction steps using disposable data, plus a minimal sample if needed.
- Redacted logs or screenshots and any suggested fix.

If private reporting is unavailable, [open an issue](https://github.com/mbnetworku/MBFileManagerTV/issues/new) titled **Request for private security contact** without technical details, and wait for a private reporting route. Ordinary UI bugs, crashes, and feature requests belong in [Issues](https://github.com/mbnetworku/MBFileManagerTV/issues).

Reports are reviewed on a best-effort basis; no response deadline or bounty is promised. Keep unpatched vulnerability details private while coordinating a fix. Use only devices, servers, and disposable files you own or have permission to test.

## Versions and updates

The [latest published release](https://github.com/mbnetworku/MBFileManagerTV/releases/latest) is the starting point for fixes. There are no separate maintained branches for older releases and no promise of backported patches. Include the affected version even if you cannot reproduce the issue on the newest build.

Download the APK and `SHA256SUMS.txt` from the same release. A matching SHA-256 verifies that your copy matches that asset. Android also checks the package's signing identity during an update; do not uninstall an existing app merely to bypass a signature mismatch without understanding why it differs.

## Network and saved credentials

The following are **current implementation limitations**, not completed security fixes:

- **Plain FTP, HTTP WebDAV, and the phone-input bridge are not encrypted.** The phone bridge uses a random address token, but that does not provide transport encryption. Use it only on a trusted local network and do not expose it to the internet.
- **SFTP does not currently verify the server's host key.** Encryption alone does not establish the server's identity in this implementation. Do not rely on it for sensitive transfers over untrusted networks.
- **FTPS does not explicitly enable hostname verification in the app.** Treat server-identity validation as a limitation pending review; do not assume that the FTPS label guarantees it.
- **Saved passwords use Android Keystore AES-GCM when available.** On Android versions below 6.0, or if key creation/encryption fails, the current fallback stores reversible Base64 in private app storage. Base64 is not encryption, and Keystore hardware backing is not guaranteed on every device.
- Use accounts limited to the folders and permissions you need. Remove saved connections when no longer needed. For WebDAV, choose HTTPS with a valid server certificate when available.

## File and package access

- Storage access lets the app change or delete files in accessible locations. Keep separate backups of valuable data. **Delete forever** and **Empty Trash** are irreversible within the app.
- Opening or extracting a document, archive, image, or media file processes its contents through app code and libraries. Use trusted inputs; do not treat the built-in viewers as an isolated security sandbox.
- APK/APKM installation is passed to Android for confirmation and package validation. This is not a malware scan or an assurance that a downloaded app is safe.
- Android backup is disabled in the manifest. This does not protect data on a compromised or rooted device.

## Maintainer checks

Before publishing, verify the APK signature and version, publish its SHA-256, describe actual testing and known limitations, and keep signing material out of the repository. See [the release guide](docs/RELEASING.md).

This policy appears in GitHub's Security area. Private reporting is a separate repository setting; neither this file nor enabling reporting means that code scanning or a security audit has run. See GitHub's guides to [security policies](https://docs.github.com/en/code-security/how-tos/report-and-fix-vulnerabilities/configure-vulnerability-reporting/add-security-policy) and [private vulnerability reporting](https://docs.github.com/en/code-security/how-tos/report-and-fix-vulnerabilities/configure-vulnerability-reporting/configure-for-a-repository).

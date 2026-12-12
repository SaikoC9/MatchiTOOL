# OTA updates

The device downloads the APK without logging in, so the repo must be **public**.

## One-time setup

In the repo: Settings > Secrets and variables > Actions > secrets `MATCHI_KEYSTORE_B64`, `MATCHI_KEYSTORE_PASSWORD` (see KEYSTORE_README.txt). Settings > Actions > General > Workflow permissions: allow the workflow to write (the file asks for `contents: write`).

## Each release

1. In `version.properties` raise `VERSION_CODE` and `VERSION_NAME` (must be higher than installed). Run `node scripts/build-web.js`. Update the README version line. Add `# MatchiTOOL <version>` to the top of `CHANGELOG.md`: it becomes "What's Changed". Push to `main`.
2. Actions > **Publish APK to public releases repo** > Run workflow.
3. In the device console: Update, paste
   `https://github.com/SaikoC9/MatchiTOOL/releases/latest/download/MatchiTOOL.apk`
   > Check for update > Download & verify > compare the SHA-256 with the release notes > Install update.

## Security

The device accepts only a file signed with your key, and Android checks again. Keep the keystore out of the repo.

## Reinstall and rollback

- Same versionCode, different SHA-256: installs as an update.
- Identical file: reinstalls.
- Lower versionCode: rolls back, app data kept.

To roll back, point the link at an older release, e.g. `.../releases/download/v1.5.0/MatchiTOOL.apk`, then Check > Download & verify > Roll back. The signing key must match.

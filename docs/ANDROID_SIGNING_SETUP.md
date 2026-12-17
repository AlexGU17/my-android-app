# Stable Android APK signing

H-Orchestra debug APKs distributed from CI must be signed with one persistent project key.
A GitHub-hosted runner's default debug keystore is not a project signing identity and must
not be relied on for update compatibility.

## Create the project keystore once

Run locally on a trusted machine. Keep the keystore and passwords in a secure password
manager; do not commit the keystore to the repository.

```bash
keytool -genkeypair -v \
  -keystore horchestra-stable-signing.jks \
  -storetype PKCS12 \
  -alias horchestra \
  -keyalg RSA -keysize 2048 -validity 10000

base64 -w0 horchestra-stable-signing.jks > horchestra-stable-signing.jks.base64
```

Add these repository Actions secrets under **Settings → Secrets and variables → Actions**:

- `HORCHESTRA_KEYSTORE_BASE64`: complete contents of `horchestra-stable-signing.jks.base64`
- `HORCHESTRA_KEYSTORE_PASSWORD`: keystore password
- `HORCHESTRA_KEY_ALIAS`: `horchestra` (or the alias chosen above)
- `HORCHESTRA_KEY_PASSWORD`: private-key password

The CI workflow validates the keystore and signs the debug APK with it. If any secret is
missing, the workflow stops before publishing an APK rather than silently producing an
APK that may not update the installed application.

## Data recovery behavior

Android backup rules include the Room database, encrypted secret records, DataStore
settings, chat attachments and the optional GigaChat CA certificate. Android Keystore
private keys are device-bound and are not backed up. After restoring app data on a new
installation/device, provider metadata remains visible, but credentials may need to be
entered again using the provider recovery screen.

The signing key must remain unchanged for all future APK updates. Losing or rotating it
requires a one-time uninstall/reinstall and breaks in-place updates from APKs signed by
the previous key.

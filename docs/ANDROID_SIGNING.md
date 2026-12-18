# Android release signing — Bubbles O²

This repository uses one long-lived Android release signing identity for every signed release build. The private keystore is never committed. GitHub Actions reads it only from repository Actions secrets.

## Important: choose the identity once

Android permits an in-place update only when the signing certificate matches the installed app. Earlier CI builds used runner-local debug keys, which are not a stable release identity. A new release APK may therefore not update an app installed from an earlier CI debug artifact. Do not uninstall an existing installation until its data is backed up and the migration decision is understood.

If an original production keystore exists, use that exact keystore and alias instead of creating a new one. An APK contains its public certificate, not the private signing key; the private key cannot be recovered from an APK.

## 1. Create the permanent keystore on a trusted device

Run locally in Termux or on a trusted computer with Java keytool. Keep the file in a private, backed-up location:

    mkdir -p "$HOME/.bubbles-signing"
    chmod 700 "$HOME/.bubbles-signing"
    keytool -genkeypair -v \
      -keystore "$HOME/.bubbles-signing/bubbles-release.jks" \
      -alias bubbles-o2-release \
      -keyalg RSA -keysize 4096 -validity 10000
    chmod 600 "$HOME/.bubbles-signing/bubbles-release.jks"

Keytool prompts for the keystore password, key password, and certificate details. Use strong unique passwords and store them in a password manager. Do not put passwords in shell arguments, source files, chat, or Git. Keep at least two secure offline backups of the .jks file. Losing it means future updates signed with this identity cannot be produced.

If keytool is unavailable in Termux, install a supported OpenJDK package first, or run the command on a trusted computer. Do not upload the keystore to a public file-sharing service.

## 2. Add GitHub Actions secrets

Open the repository's Settings → Secrets and variables → Actions → New repository secret. Add these four secrets:

| Secret name | Value |
| --- | --- |
| BUBBLES_KEYSTORE_BASE64 | Base64-encoded contents of bubbles-release.jks |
| BUBBLES_KEY_ALIAS | bubbles-o2-release |
| BUBBLES_KEY_PASSWORD | The key password entered in keytool |
| BUBBLES_STORE_PASSWORD | The keystore password entered in keytool |

Produce the base64 value in Termux with:

    base64 -w 0 "$HOME/.bubbles-signing/bubbles-release.jks"

Copy the complete output directly into the GitHub secret value field. The encoded value is still a private credential: do not commit it, paste it into chat, or share it. If base64 does not support -w 0, use base64 "$HOME/.bubbles-signing/bubbles-release.jks" | tr -d '\n'.

## 3. Build and verify

GitHub Actions keeps the debug APK for pull-request testing. When all four secrets are present, it additionally builds and uploads the artifact named bubbles-o2-manager-native-release-signed, containing app-release.apk. If none of the secrets are configured, the workflow skips the signed release artifact. If only some are configured, the workflow fails rather than silently producing an incorrectly signed release.

After the first signed build, download the release artifact and verify its certificate locally with:

    apksigner verify --verbose --print-certs app-release.apk

Record the SHA-256 certificate digest somewhere secure and compare it with every future release. Keep applicationId unchanged and increment versionCode for each update.

## Scope

These settings apply to the Bubbles- repository's Android GitHub Actions workflow. They do not create a signing identity for every repository in the GitHub account. Other apps need their own package-specific signing setup and secrets.

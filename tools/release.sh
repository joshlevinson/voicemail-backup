#!/bin/sh
# Builds a signed release APK. The key is ~/.android/voicemail-backup-release.jks and its password is in
# the macOS Keychain as "voicemail-backup-release-key". Losing either means users can't install updates.
set -e
cd "$(dirname "$0")/.."
export VMB_KEYSTORE="$HOME/.android/voicemail-backup-release.jks"
VMB_KEYSTORE_PASSWORD=$(security find-generic-password -a "$USER" -s voicemail-backup-release-key -w)
export VMB_KEYSTORE_PASSWORD
./gradlew -q testDebugUnitTest lintRelease assembleRelease
V=$(sed -n 's/.*versionName = "\(.*\)".*/\1/p' app/build.gradle.kts)
mkdir -p dist
cp app/build/outputs/apk/release/app-release.apk "dist/voicemail-backup-$V.apk"
echo "dist/voicemail-backup-$V.apk"

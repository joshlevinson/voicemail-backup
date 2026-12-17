#!/bin/sh
# Runs the tests that need Android on an emulator: MP3 conversion and the no-root backup.
# Usage: tools/test-no-root.sh emulator-5554
# Refuses real phones, because it adds a fake voicemail and changes the phone app.
set -e
export ANDROID_SERIAL=$1
case "$1" in emulator-*) ;; *) echo "Give an emulator serial, such as emulator-5554"; exit 1;; esac
cd "$(dirname "$0")/.."
P=io.github.joshlevinson.voicemailbackup
C=app.voicemailbackup
U="content://com.android.voicemail/voicemail"
OWN="source_package=com.android.shell"
./gradlew -q assembleDebug assembleDebugAndroidTest
adb uninstall $P >/dev/null 2>&1 || true
adb install app/build/outputs/apk/debug/app-debug.apk
adb install -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell pm grant $P android.permission.POST_NOTIFICATIONS
adb shell "content delete --uri '$U?$OWN'"
adb shell "content insert --uri '$U?$OWN' --bind date:l:1700000000000 --bind number:s:5550100 --bind duration:i:12 --bind mime_type:s:audio/amr --bind has_content:i:1"
ID=$(adb shell "content query --uri '$U?$OWN' --projection _id" | sed -n 's/.*_id=\([0-9]*\).*/\1/p' | head -1)
adb push app/src/androidTest/assets/tone.amr /data/local/tmp/tone.amr >/dev/null
adb shell "content write --uri '$U/$ID?$OWN' < /data/local/tmp/tone.amr"
adb shell "content query --uri '$U?$OWN' --projection _id:has_content:mime_type:deleted"
BEFORE=$(adb shell cmd role get-role-holders android.app.role.DIALER)
T=$P.test/androidx.test.runner.AndroidJUnitRunner
adb shell am instrument -w -e class $C.Mp3ConverterTest $T
adb logcat -c
adb shell am instrument -w -e class $C.NoRootFlowTest $T
sleep 2
AFTER=$(adb shell cmd role get-role-holders android.app.role.DIALER)
echo "Phone app before: $BEFORE, after: $AFTER"
if adb logcat -d -s NoRootFlowTest | grep -q PASSED && [ "$BEFORE" = "$AFTER" ]; then
  echo "No-root backup: PASSED (\"Process crashed\" above is expected)"
else
  echo "No-root backup: FAILED"; exit 1
fi

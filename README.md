# Voicemail Backup

Converts voicemails to MP3, saves them in Google Drive, then deletes them from the phone.

- **Rooted phone:** runs by itself on a schedule. Tested on a OnePlus 15, Android 16, KernelSU.
- **No root:** sends a reminder. Each backup makes this app the phone app for a moment, then switches back.
  Tested on the same phone with root turned off, and on an Android 16 emulator.

It only finds voicemails kept in Android's shared voicemail storage, as Google Phone does. Some carrier apps keep their own.

## One-time setup

**Google Cloud** (Drive refuses sign-ins from apps it doesn't know)
1. Create a project at https://console.cloud.google.com and enable the **Google Drive API**.
2. Set up the OAuth consent screen as **External**, then **publish it to production**. In testing mode, sign-in expires after 7 days.
3. Create an OAuth client of type **Android**: package `app.voicemailbackup`, plus the SHA-1 from
   `keytool -list -v -keystore ~/.android/debug.keystore -storepass android`.

**Phone**
1. If rooted: KernelSU > Superuser > turn on Voicemail Backup.
2. Open the app and tap Connect Google Drive.

Keep `~/.android/debug.keystore`. A build signed with another key can't update the app or sign in to Drive.

## Build

    ./gradlew testDebugUnitTest assembleDebug
    adb install -r app/build/outputs/apk/debug/app-debug.apk

The no-root flow and MP3 conversion have tests that need an emulator:

    tools/test-no-root.sh emulator-5554

## How it works

- `BackupEngine`: the rules. Deletes only after Drive reports the same size and MD5 as what was sent.
- `Mp3Converter`: decodes with Android, encodes with jump3r (LAME in Java, LGPL). Checks that the MP3 is full
  length. If conversion fails, the original file is uploaded instead.
- `RootVoicemailStore`: reads as the shell user (2000). `VoicemailDeleter` deletes as the system user (1000).
- `PhoneAppSwitch` and `ProviderVoicemailStore`: the no-root way. Giving the phone app role back makes Android
  close this app, so that happens only after the run is saved.
- `RunLog`: the run history, in `files/runs.jsonl`.
- `DriveArchive`: uses the `drive.file` scope, so it can only see files it created.
- Deleting sets `deleted=1`, as the phone app does. The phone app is then expected to remove it from the carrier.

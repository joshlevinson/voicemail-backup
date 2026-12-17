# Voicemail Backup

An Android app that saves your voicemails to Google Drive as MP3s, and can then delete them from your phone.

- **Rooted phones:** backs up by itself every 6 hours, day or week.
- **Phones without root:** reminds you when it's time. Each backup makes this app your phone app for a few
  seconds, then Android switches back to the built-in one. Calls still ring during that time.

A voicemail is only deleted after Google Drive confirms the upload arrived intact. Every run is listed in the
app, with each file and what happened to it.

## Will it work on my phone?

It needs **Android 12 or later**, and voicemails stored in Android's shared voicemail storage. Google's Phone
app stores them there on carriers that support visual voicemail. Many other apps keep their own copy that this
app can't see, including Samsung's Phone app, Google Voice and some carrier voicemail apps.

Tested on a OnePlus 15 with Android 16, both with root (KernelSU) and without, and on an Android 16 emulator.

## Before you turn on deleting

Deleting a voicemail here works like deleting it in your phone app, so your carrier usually deletes its copy
too. After that, Google Drive has the only copy. Run a backup with deleting off first, and play a few of the
files in Drive.

## Install

Download the APK from [Releases](https://github.com/joshlevinson/voicemail-backup/releases), open it on your
phone, and allow installing it. Then:

1. Open Voicemail Backup and tap **Connect Google Drive**.
2. If your phone is rooted, allow root for Voicemail Backup in your root manager, such as KernelSU or Magisk.
3. Tap **Back up now**, then check the files in the **Voicemail Backup** folder in your Drive.
4. In **Settings**, turn on automatic backups or reminders, and deleting if you want it.

The app can only see files it created in your Drive. Your voicemails go straight from your phone to your
Drive and nowhere else. See the [privacy policy](https://joshlevinson.github.io/voicemail-backup-site/privacy.html).

## Build it yourself

Google Drive only accepts sign-ins from apps registered with Google, so a build of your own needs its own registration:

1. In [Google Cloud](https://console.cloud.google.com), create a project, enable the **Google Drive API**,
   and set up the consent screen. Publish it, because sign-ins expire after 7 days while it's in testing.
2. Change `applicationId` in `app/build.gradle.kts` to an ID of your own.
3. Create an OAuth client of type **Android** with that ID and the SHA-1 of your signing key. For debug
   builds, get it with `keytool -list -v -keystore ~/.android/debug.keystore -storepass android`.
4. Build and install:

       ./gradlew testDebugUnitTest assembleDebug
       adb install -r app/build/outputs/apk/debug/app-debug.apk

Tests that need Android, for MP3 conversion and the no-root flow, run on an emulator and refuse real phones:

    tools/test-no-root.sh emulator-5554

## How it works

- `BackupEngine`: the rules. Deletes only after Drive reports the same size and MD5 as what was sent.
- `Mp3Converter`: decodes with Android, encodes with jump3r. Checks that the MP3 is full length. If conversion
  fails, it uploads the original file instead.
- `RootVoicemailStore`: reads voicemails as the shell user (2000). `VoicemailDeleter` deletes them as the
  system user (1000), because the shell user isn't allowed to.
- `PhoneAppSwitch` and `ProviderVoicemailStore`: the no-root way. Android only gives voicemail access to the
  phone app. `CallService` has no call screen, so Android uses the built-in phone app's during a call. Giving
  the role back makes Android close this app, so that only happens after the run is saved.
- `RunLog`: the run history, kept in `files/runs.jsonl`.
- `DriveArchive`: uses the `drive.file` scope, so it can only see files it created.
- Deleting sets `deleted=1`, as phone apps do. The phone app then removes it from the carrier.

## License

MIT. See [LICENSE](LICENSE).

MP3 encoding uses [jump3r](https://github.com/Sciss/jump3r) 1.0.5, a Java version of LAME, under the
[LGPL 2.1](https://www.gnu.org/licenses/lgpl-2.1.txt). It is included unchanged, as a separate library.

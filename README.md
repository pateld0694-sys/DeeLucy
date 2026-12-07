# DeeLucy – NFC Tester

A small Android app for checking the NFC reader on a phone, such as a Samsung Galaxy.
Hold any NFC card or tag against the phone and the app shows:

- the tag's ID number (UID) in hex, and in decimal with the byte order reversed
- the technologies the tag supports (NfcA/B/F/V, IsoDep, MIFARE, NDEF)
- details for each technology (ATQA/SAK, MIFARE type and size, ISO-DEP historical bytes)
- an APDU test: it sends a SELECT for the payment directory (PPSE) to IsoDep cards to check that two-way communication works
- any NDEF records stored on the tag (URLs, text, MIME data)
- a history of every scan, newest first

## Install on your phone

1. On the phone, open **https://github.com/pateld0694-sys/DeeLucy/releases/latest** in Chrome.
2. Tap **NfcTester.apk** to download it, then open the downloaded file.
3. If Android asks, allow **Install unknown apps** for Chrome, go back, and tap **Install**.
   If Play Protect warns you, tap **More details → Install anyway**.
4. Turn on NFC: **Settings → Connections → NFC and contactless payments**.
5. Open **NFC Tester** and hold a tag against the **middle of the back** of the phone,
   where Samsung puts the NFC antenna. Hold it still for about a second.

Every push to `main` rebuilds the APK through GitHub Actions and replaces the `latest` release.
All builds are signed with the same test key (`app/test-signing.jks`), so a new build installs
over the old one. That key is public, so use it for testing only and never for a Play Store release.

## Build locally (optional)

Open the folder in Android Studio and press **Run**, or run:

```
./gradlew assembleDebug
```

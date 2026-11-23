# Tijori

Personal offline password safe for Android (WebView) and Windows (Electron).

- `web/index.html` is the whole app (setup, lock screen, accounts, settings, encryption). Both apps load it.
  Keep the Content-Security-Policy meta tag: the page must never load or send anything over the network.
- Encryption: PBKDF2-SHA256 600k → KEK wraps a random 256-bit DEK (AES-GCM, AAD `tijori-key`); vault JSON is AES-GCM with the DEK (AAD `tijori-data`).
  Never change the file format without a migration; backups made with older builds must still open.
- `app/` is the Android shell (`Fingerprint.java` = Keystore + BiometricPrompt, `MainActivity.java` = storage, backups, FLAG_SECURE).
  `pc/` is the Windows shell (content protection, vault file, backups).
- `app/tijori.keystore` and the app ID `com.usama.tijori` must never change.
- GitHub Actions builds both on every push to `main` and publishes a release tagged `build-N`.
  **The commit message becomes the "What's new" text** shown in the in-app update notification, so write it for the user:
  a short title line, then `- ` bullet lines of user-facing changes.
- Every version must keep "Check for updates" (Settings) and the update notification with what's new.
- Do not send the user download links for updates; they update from inside the app.
- Never put the user's passwords, vault files or backups in this repository.

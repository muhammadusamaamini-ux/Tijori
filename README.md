# Tijori

A personal password safe for Android and Windows. It works fully offline and has no account and no server.

- **Locked with your master password.** On the phone you can also open it with your fingerprint.
- **Strong encryption:** your master password is stretched with PBKDF2-SHA256 (600,000 rounds) into a key that locks a random 256-bit vault key, and every account is encrypted with AES-256-GCM. Only scrambled data is ever saved.
- **Fingerprint unlock (phone):** the vault key is locked again by a key inside the phone's secure hardware (Android Keystore) that only works right after a fingerprint scan. It is destroyed automatically if a fingerprint is added or removed. Tijori still asks for the master password once a week.
- **Wrong passwords:** after 5 wrong tries Tijori makes you wait (30 s, then 1, 5, 15 and 60 minutes).
- **Privacy:** it locks when you leave it (phone) or minimise it (PC), and after a few minutes without use. Screenshots and screen recording are blocked. Copied passwords are cleared from the clipboard after 30 seconds. The passwords page cannot use the internet at all.
- **Backups and moving between phone and PC:** Settings → Save a backup writes a locked `.tijori` file (choose Google Drive). Settings → Load a backup on the other device adds its accounts. A backup opens only with the master password it was saved with.

## Get the app
Open the **Releases** page of this repository:
- **Phone:** download `Tijori.apk` and open it to install.
- **Windows:** download `Tijori-Setup.exe` and run it.

## Updates
In the app: **Settings → Check for updates**. When a new version is ready, the app also shows a notification that says what's new.
Updates install over the old version, so your passwords are kept. Do not uninstall first. Uninstalling deletes the passwords on that device, so save a backup before uninstalling.

## Important
If you forget your master password, nobody can open your passwords, not even Tijori. Keep it on paper somewhere safe.

## How it is built
`web/index.html` is the whole app page. The phone app shows it in a WebView (`app/`) and the Windows app shows it with Electron (`pc/`).
GitHub Actions builds both on every push to `main` and publishes them to Releases. The text of the commit becomes "What's new".
The app ID `com.usama.tijori` and the signing key `app/tijori.keystore` never change, so updates keep your data.

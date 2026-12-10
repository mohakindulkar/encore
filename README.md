# Encore

A lossless music player for Android that plays your FLAC library straight from Google Drive, with bit-perfect output to USB DACs.

| | | |
|---|---|---|
| ![](docs/01_home.png) | ![](docs/06_now_playing.png) | ![](docs/05_album.png) |

## What it does
- **Sign in with Google, pick a folder.** Everything inside it, subfolders included, becomes your library: albums, artists and songs, with tags and cover art (embedded, or `cover.jpg`/`folder.jpg` in the folder).
- **Lossless from Drive.** Drive sends the original file byte-for-byte. Playback streams while downloading, and seeking jumps the download to that point. Played songs stay in a 2 GB cache for instant replays.
- **Own FLAC decoder.** Pure Kotlin, integer samples exactly as stored. It's tested bit-exact against ffmpeg (16/24-bit, 44.1–192 kHz, mono/stereo/5.1, all stereo modes, wasted bits) and seeks sample-accurately, with or without a seek table. WAV is read directly. MP3/AAC/ALAC/Ogg/Opus use Android's decoders.
- **Bit-perfect USB output (Android 14+).** With a USB DAC, Encore asks Android for a bit-perfect mixer (`AudioManager.setPreferredMixerAttributes`, `MIXER_BEHAVIOR_BIT_PERFECT`) at the file's own rate and depth. The **Signal path** sheet shows the file, stream and output, and says plainly why a track isn't bit-perfect (e.g. "DAC can't take 24-bit / 352.8 kHz"). Volume is then set on the DAC.
- **Gapless** between tracks of the same format.
- **Favourites go offline.** Heart a song and it is downloaded. Un-heart it and the download is released.
- **Auto playlists.** Daily Mix (changes daily, leans on artists you play), Favourites, On Repeat, Jump Back In, Fresh Drops, Hi-Res Lounge, Lost & Found, The Long Haul.
- **Visualizers.** Halo, Spectrum, Waveform, Stardust. They're synced to what the DAC is playing now, not to what was decoded. The cover pulses on the beat.
- **Material 3 Expressive.** Morphing shapes, spring physics everywhere, shared-element transitions (album art flies into its page, and the mini player grows into the full player), a wavy seek bar, and the whole theme re-colouring from the current album art.
- Lock-screen/notification controls, headset and Bluetooth buttons, and auto-pause when headphones or the DAC are unplugged.

## One-time Google setup (about 5 minutes, done once by the app's owner)
Encore reads Drive with your own Google Cloud project. Your friends then just tap **Continue with Google**.

1. Go to <https://console.cloud.google.com/>, create a project (e.g. "Encore").
2. **APIs & Services → Library →** search **Google Drive API → Enable**.
3. **APIs & Services → OAuth consent screen** (Google Auth Platform):
   - User type **External**. App name "Encore", your email as support and developer contact.
   - **Data access / Scopes → Add** `https://www.googleapis.com/auth/drive.readonly`.
   - **Branding:** home page `https://mohakindulkar.github.io/encore/`, privacy policy `https://mohakindulkar.github.io/encore/privacy.html`, terms `https://mohakindulkar.github.io/encore/terms.html`, authorized domain `mohakindulkar.github.io`. No logo (a logo forces verification). These pages live in `docs/` and are served by GitHub Pages (Settings → Pages → branch `main`, folder `/docs`).
   - **Audience → Publish app** (move it from *Testing* to *In production*). It stays "unverified", which is fine for up to 100 users. If you leave it in *Testing*, you must add each friend under **Test users**, and Google signs them out every 7 days.
4. **APIs & Services → Credentials → Create credentials → OAuth client ID**:
   - Application type **Android**
   - Package name: `app.encore`
   - SHA-1: `7E:95:93:30:41:28:88:6B:EB:54:E0:69:EF:65:D1:B2:BD:32:6E:A8`
   
   No client ID needs to go into the app. Google matches the package name and the signing key.
5. Install `dist/Encore.apk`. On first sign-in Google shows "Google hasn't verified this app": tap **Advanced → Go to Encore (unsafe)**, then allow Drive access.

The signing key is `signing/encore.keystore` (password `encore-music`). Keep it: the SHA-1 above belongs to it, and updates must be signed with it to install over the old version.

## Bit-perfect notes
- You need Android 14 or newer and a USB DAC. Whether the phone offers bit-perfect USB output is up to its maker, and Encore tells you if it doesn't.
- While bit-perfect is active, other app sounds are muted and the phone's volume buttons may not change the level. Use the DAC's volume.
- Over Bluetooth or the phone speaker, audio goes through Android's mixer as usual. It's still decoded losslessly.

## Build
```
cd encore
./gradlew assembleRelease        # -> app/build/outputs/apk/release/app-release.apk
ENCORE_TEST_DIR=/path/to/flac-and-raw ./gradlew testDebugUnitTest --tests app.encore.audio.DecoderTest
```
Requires the Android SDK (compileSdk 37.2), JDK 17+. `DecoderTest` compares against `ffmpeg -f s32le -acodec pcm_s32le` reference decodes. `Screenshots` renders the screens with Robolectric.

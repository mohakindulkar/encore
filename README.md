# Encore

A lossless music player for Android that plays your FLAC library straight from Google Drive, with bit-perfect output to USB DACs.

| | | |
|---|---|---|
| ![](docs/01_home.png) | ![](docs/06_now_playing_halo.png) | ![](docs/07c_now_playing_stardust.png) |
| ![](docs/07_now_playing_spectrum.png) | ![](docs/07b_now_playing_waveform.png) | ![](docs/09_equalizer.png) |

## What it does
- **Sign in with Google, pick a folder.** Everything inside it, subfolders included, becomes your library: albums, artists and songs, with tags and cover art (embedded, or `cover.jpg`/`folder.jpg` in the folder).
- **Lossless from Drive.** Drive sends the original file byte-for-byte. Playback streams while downloading, and seeking jumps the download to that point. Played songs stay in a 2 GB cache for instant replays.
- **Own FLAC decoder.** Pure Kotlin, integer samples exactly as stored. It's tested bit-exact against ffmpeg (16/24-bit, 44.1–192 kHz, mono/stereo/5.1, all stereo modes, wasted bits) and seeks sample-accurately, with or without a seek table. WAV is read directly. MP3/AAC/ALAC/Ogg/Opus use Android's decoders.
- **Its own USB audio driver.** Like UAPP and HiBy Music, Encore can drive a USB DAC itself (USB Audio Class 1 and 2): it detaches Android's audio driver and sends isochronous packets straight from its buffer over usbfs, with packet sizes following the DAC's feedback endpoint. No Android mixer, resampler or volume touches the samples, on any Android version, at every rate the DAC supports. Volume uses the DAC's hardware volume control when it has one; otherwise it's digital and bit-perfect at 100%. The phone's volume keys control it.
- **Or Android's bit-perfect mode (Android 14+)**, `AudioManager.setPreferredMixerAttributes` with `MIXER_BEHAVIOR_BIT_PERFECT`, if your phone offers it. The **Signal path** sheet shows the file, stream and output, and says plainly why a track isn't bit-perfect.
- **Speed and Transpose.** Right in the player: speed 0.5–2× (keeps pitch) and transpose ±12 semitones (keeps tempo). Both run inside Encore (Sonic time-stretching on float samples), so they work with every output, Encore's USB driver included.
- **Normalizer (on by default).** Plays every song at -14 LUFS without pushing peaks past -1 dBFS. Uses ReplayGain tags when present; otherwise Encore measures each song (ITU-R BS.1770 gated loudness) as it plays and remembers it. With Encore's USB driver and a DAC that has hardware volume, the DAC's volume does the adjusting, so playback stays bit-perfect.
- **Its own volume panel.** While Encore drives the DAC, the volume keys pop up Encore's volume pill (drag it too).
- **Parametric EQ.** Up to 10 bands (peak, low shelf, high shelf) with frequency, gain and Q. Drag the dots on the response curve, which draws over the live spectrum. 13 built-in presets, and you can save your own (long-press one to delete it). It runs in double precision before every output, Encore's USB driver included, with automatic headroom so boosts never clip and TPDF dither for 16-bit output. Output isn't bit-perfect while the EQ is on; turn it off and it is again. Open it from the player's top bar or Settings.
- **High refresh rate.** Encore asks for the display's fastest mode (120 Hz on most phones), so animations aren't held at 60 Hz.
- **In-app updates.** Settings → About checks this repo (dist/version.json via GitHub's API) and shows "New update dropped!" with an Update button; the APK downloads and installs in place. A red dot on the Home avatar means an update is waiting. To release: bump versionCode/versionName, rebuild, copy the APK to dist/Encore.apk and update dist/version.json.
- **Home plays on tap.** Tap a mix or album on Home to play it; long-press to open it.
- **Gapless** between tracks of the same format.
- **Favourites go offline.** Heart a song and it is downloaded. Un-heart it and the download is released.
- **Auto playlists.** Daily Mix (changes daily, leans on artists you play), Favourites, On Repeat, Jump Back In, Fresh Drops, Hi-Res Lounge, Lost & Found, The Long Haul.
- **Visualizers.** Halo (round spinning cover ringed with bars), Spectrum (full-width bars rising behind the controls), Waveform (liquid bass/mid/treble ribbons around a steadied scope line), and Stardust (a warp-speed starfield that jumps to hyperspace and fires a shockwave on every kick). They auto-gain to the music, detect kicks from bass spectral flux, and stay synced to what the DAC is playing now. The cover punches on the beat over a blurred, grainy mesh-gradient backdrop.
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
- **Settings › Output driver** picks the path: *Encore USB driver* (default), *Android bit-perfect* (Android 14+, if the phone maker enabled it) or *Android mixer*.
- The first time, Android asks to let Encore use the DAC. Tick "always" and it won't ask again. While Encore holds the DAC, other apps' sounds don't go through it; Encore hands it back when it stops.
- If the DAC can't play a file's format (say 352.8 kHz), Encore says so and falls back to Android for that track.
- If Encore is force-closed while driving the DAC, Android may not see the DAC again until you replug it.
- Over Bluetooth or the phone speaker, audio goes through Android's mixer as usual. It's still decoded losslessly.

## Build
```
cd encore
./gradlew assembleRelease        # -> app/build/outputs/apk/release/app-release.apk
ENCORE_TEST_DIR=/path/to/flac-and-raw ./gradlew testDebugUnitTest --tests app.encore.audio.DecoderTest
```
Requires the Android SDK (compileSdk 37.2), NDK 30 and CMake 4.1 (for the USB driver in `app/src/main/cpp`), JDK 17+. `app/src/test/native/run_usb_sim.sh` runs the USB driver against a simulated usbfs on the host (bit-exact delivery, feedback-rate packet sizing, pause, flush, unplug). `DecoderTest` compares against `ffmpeg -f s32le -acodec pcm_s32le` reference decodes. `Screenshots` renders the screens with Robolectric.

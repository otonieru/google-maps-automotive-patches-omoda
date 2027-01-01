# Google Maps Automotive for MicroG-RE on the Chery Omoda

Google Maps Automotive on the Chery Omoda head unit (Android 10, API 29) with [MicroG-RE 7.3.0](https://github.com/MorpheApp/MicroG-RE/releases/tag/7.3.0). The patched app, **Maps**, installs alongside phone Google Maps. This repository publishes `.mpp` bundles only; bring your own original APK.

Forked from [fangkampanat/google-maps-automotive-patches](https://github.com/fangkampanat/google-maps-automotive-patches), which targets BYD DiLink. The BYD-only parts (BYD battery for EV routing, BYD navigation volume, BYD location flicker fix, the Android 9 build and BYD-specific texts) are removed here: Omoda users drive petrol cars on Android 10.

Works best with **MyLauncher**: its *Day & night* setting switches the head unit's night mode from the headlights, so Maps' Color scheme **System** follows the headlights too.

## Features

### Screen

- **UI density**: Fits the car layout to the 160 dpi screen and to split screen.
- **Language**: English, Thai or Bahasa Indonesia for this app, whatever the head unit's language. The patch's own rows, dialogs and report screen are in Bahasa Indonesia when it is chosen (or when the head unit itself is in Indonesian), else in English.
- **Driver side**: Puts Maps' cards on the driver's side (choose Right-hand drive on a right-hand-drive Omoda).
- **Color scheme**: System (default) uses the head unit's day/night mode. Auto (time) uses night colors between two times you set, 18:00 to 06:00 by default. Day and Night are fixed.
- **3D buildings** in the map layer menu.
- **Cluster map**: If Maps also draws a map on the instrument cluster, it gets the same colors and map layers as the main map.

### Omoda fixes

- **Hold heading when stopped**: The head unit has no compass and its GPS gives no course, so the map used to spin at a standstill. Below about 5 km/h the map keeps the last heading. It uses the car's own speed, which reacts faster than GPS speed, so the map stops turning the moment the car stops. While crawling (1–5 km/h) the heading still follows the road you drive. Between 5 and 25 km/h the arrow follows the direction actually driven over the last ~12 m, smoothed, instead of the GPS course, so a GPS position that wobbles a metre or two sideways no longer swings the map; a real turn shows within a few seconds. Above 25 km/h a direction the GPS gives is left alone; when it gives none, the direction driven over the last 2 seconds is filled in, so a sideways GPS jump on a highway is less likely to put the car on the opposite side. With MyLauncher 4.61 or newer it takes the speed from the launcher, which reads the car's own speed signal as a system app. Without it, Maps reads the car itself: on the Omoda the standard speed signal always reads 0, so it reads Chery's own speed signal first (learning its unit from the GPS once), and skips any signal that can't be read or stays at 0 while moving. Maps asks once for permission to read the car's speed; without it, or if no signal works, GPS speed is used as before.
- **Room for MyLauncher's music card**: With MyLauncher 3.36's *Music player and Dock over Maps*, Maps fills the screen and MyLauncher floats its dock and a music card over the map. This patch keeps Maps' buttons and cards clear of them while the map runs underneath. Without MyLauncher, or with that setting off, nothing changes.
- **Low memory mode** (experimental, off by default): The head unit has 3 GB, and with Maps, music and the voice engine open it runs out of memory and starts to stutter. This patch tells Maps it runs on a low-memory device, so Maps keeps smaller caches. Switch it off in Report Maps if Maps misbehaves; safe mode also switches it off after crashes.
- **Offline map downloads**: For offline maps that stay at 0%. Google refuses them when Maps sends no country, which happens in a car without a SIM whose language has no region (such as plain "English"). Maps then gets the country of the car's time zone, so set the right time zone; there is no switch for this. For other causes, Report Maps has, all off at first: a choice to ask Google for the files as the original Maps (car or phone version), a switch to download with Maps' own engine instead of MicroG-RE's, and one to keep a short log of what happens, readable on the same screen (also `logcat -s MorpheOffline`). The log has no place names, addresses or account, only the country's code.
- **MicroG-RE keep-alive**: Starts MicroG-RE with Maps and re-binds it within a minute if the head unit kills it, so location and sign-in survive.

### More

- **Send to car** from phone Google Maps on the same Google account, with a status check. **Send to car in the background** opens the trip at once when Maps may display over other apps.
- **Updates**: A daily check for a new release of this fork, on by default. It sends only the patches version.
- **Report Maps** icon for problem reports, and a safe mode.

UI density, Language, Driver side, Color scheme, Send to car and Updates are in Maps' Settings. All patches are on by default.

## Requirements

- [Morphe Desktop](https://github.com/MorpheApp/morphe-desktop) 2.1.0 or newer, with Java 21
- The original **Google Maps (Android Automotive)** APK: 26.03.020003.E (minSdk 29, tested on the Omoda) or 26.10.120003.E (minSdk 30). With the minSdk 29 APK the Android 11 → 10 rewrites are skipped, and comfort hooks that do not match the older code are skipped with a warning in the patch log.
- ADB access for one command during install

## Install

### 1. MicroG-RE on the head unit

1. Install `microg-7.3.0-icon-arm64-v8a.apk` from [MicroG-RE 7.3.0](https://github.com/MorpheApp/MicroG-RE/releases/tag/7.3.0).
2. Run this once over ADB, so the head unit does not stop MicroG-RE:

   ```bash
   adb shell dumpsys deviceidle whitelist +app.revanced.android.gms
   ```

3. Open MicroG-RE, grant its permissions and sign in.
4. For Send to car, turn on **Cloud messaging** and keep **Device registration** on.
5. For voice guidance, install [Google TTS for MicroG-RE](https://github.com/fangkampanat/google-tts-microg) and download your voices.

### 2. Patch in Morphe Desktop

1. Add this repository as a **Remote** source and turn off other sources for Google Maps:

   ```text
   https://github.com/otonieru/google-maps-automotive-patches-omoda
   ```

2. Turn on **Settings › Advanced › Expert mode**.
3. Drop the original APK onto **Drop APK here** and click **Continue**.
4. Optional: To rename the app, set **App name** under **Configure options** of "Google Maps Automotive for MicroG-RE".
5. Click **Patch**. Leave **Continue on error** off, and don't patch in a synced folder such as Google Drive.

### 3. Maps on the head unit

Install the result and start **Maps**.

## Reporting problems

Open the red **Report Maps** icon to see the app's state and safe mode switches. Crash files are kept in `/sdcard/Documents/Morphe/`; attach one to an [issue](https://github.com/otonieru/google-maps-automotive-patches-omoda/issues).

**Safe mode**: After two crashes within 10 minutes, the app starts with its extra features off. Turn them back on one at a time in Report Maps to find the one that crashes.

## Patches list

<!-- PATCHES_START -->
| Patch | Description | Options |
| --- | --- | --- |
| Google Maps Automotive for MicroG-RE | Runs Google Maps for Android Automotive on Android 10 with MicroG-RE 7.3.0, named "Maps" unless the App name option says otherwise. Adds UI density, language, driver side and color scheme settings, a problem report, an update check and a safe mode. The cluster map uses the main map's colors and satellite layer. | • App name |
| 3D buildings | Adds Maps' own 3D buildings to the map layers. Google hides them in this app. The cluster map shows them only when you turn them on. |  |
| Hold heading when stopped | Keeps the map heading steady when the car is stationary by re-using the last GPS course, for head units with no compass. Below ~5 km/h the heading is held; from 5 to 25 km/h it follows the smoothed driven direction so GPS wobble doesn't swing the map; above 25 km/h it only fills in a direction the GPS didn't give. Uses the car's own speed when Maps may read it (asked once). |  |
| Low memory mode | Experimental. Tells Maps the head unit is a low-memory device, so Maps keeps smaller caches and leaves more memory for music and the system. Can be switched off in Report Maps. |  |
| MicroG-RE keep-alive | Starts MicroG-RE when Maps starts and keeps it bound while Maps runs, re-binding within a minute if the head unit kills it. |  |
| Offline map downloads | For offline maps that stay at 0%. When Maps finds no country (no SIM, a language without a region), it gets the one of the car's time zone. Adds to Report Maps, all off at first: ask Google for the files as the original Maps, download with Maps' own engine instead of MicroG-RE's, and keep a short log of what happens. |  |
| Room for MyLauncher's music card | Keeps Maps' buttons and cards clear of MyLauncher's floating dock and music card when "Music player and Dock over Maps" is on. Without MyLauncher, or with that setting off, nothing changes. |  |
| Send to car | Lets phone Maps send a trip to the head unit through MicroG-RE. Adds a Send to car row in Settings: a status check and the car's name in phone Maps (default "Vehicle 1"). |  |
| Send to car in the background | Opens a trip sent from the phone right away even when Maps is in the background, if Maps may "Display over other apps". Needs Send to car. |  |
<!-- PATCHES_END -->

## Credits and license

Built on [Morphe](https://github.com/MorpheApp) and [MicroG-RE](https://github.com/MorpheApp/MicroG-RE). The project is unofficial and not endorsed by Google, Chery, BYD or Morphe. Source code is licensed under [GPL-3.0](LICENSE); preserve [NOTICE](NOTICE). Build instructions: [docs/build-setup.md](docs/build-setup.md).

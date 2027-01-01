# Google Maps Automotive for MicroG-RE on the Chery Omoda

Google Maps Automotive on the Chery Omoda head unit (Android 10, API 29) with [MicroG-RE 7.3.0](https://github.com/MorpheApp/MicroG-RE/releases/tag/7.3.0). The patched app, **Maps**, installs alongside phone Google Maps. This repository publishes `.mpp` bundles only; bring your own original APK.

Forked from [fangkampanat/google-maps-automotive-patches](https://github.com/fangkampanat/google-maps-automotive-patches), which targets BYD DiLink; this version is based on its 0.3.3. The patches that only work on a BYD (BYD battery, HUD and cluster, motion sensors, navigation volume, location flicker fix, GPS interval, battery icon, charging details, tunnel arrow) are left out, and so is its music card, because MyLauncher has one.

Works best with **MyLauncher**: its *Day & night* setting switches the head unit's night mode from the headlights, so Maps' Color scheme **System** follows the headlights too.

## Features

### Screen

- **Display size**: Makes everything in Maps smaller or larger with − and +, for the 160 dpi screen and for split screen.
- **Language**: English, Bahasa Indonesia, Thai or Spanish for this app, whatever the head unit's language. The patch's own rows, dialogs and report screen use it too.
- **Driver side**: Puts Maps' cards on the driver's side (choose Right-hand drive on a right-hand-drive Omoda).
- **Day/night colors**: System (default) uses the head unit's day/night mode. By time uses night colors between two times you set, 18:00 to 06:00 by default. Day and Night are fixed.
- **3D buildings** in the map layer menu.
- **Cluster map**: If Maps also draws a map on the instrument cluster, it gets the same colors and map layers as the main map.

### Omoda fixes

- **Hold heading when stopped**: The head unit has no compass and its GPS gives no course, so the map used to spin at a standstill. Below about 5 km/h the map keeps the last heading. It uses the car's own speed, which reacts faster than GPS speed, so the map stops turning the moment the car stops. While crawling (1–5 km/h) the heading still follows the road you drive. Between 5 and 25 km/h the arrow follows the direction actually driven over the last ~12 m, smoothed, instead of the GPS course, so a GPS position that wobbles a metre or two sideways no longer swings the map; a real turn shows within a few seconds. Above 25 km/h a direction the GPS gives is left alone; when it gives none, the direction driven over the last 2 seconds is filled in, so a sideways GPS jump on a highway is less likely to put the car on the opposite side. With MyLauncher 4.61 or newer it takes the speed from the launcher, which reads the car's own speed signal as a system app. Without it, Maps reads the car itself: on the Omoda the standard speed signal always reads 0, so it reads Chery's own speed signal first (learning its unit from the GPS once), and skips any signal that can't be read or stays at 0 while moving. Maps asks once for permission to read the car's speed; without it, or if no signal works, GPS speed is used as before.
- **Room for MyLauncher's music card**: With MyLauncher 3.36's *Music player and Dock over Maps*, Maps fills the screen and MyLauncher floats its dock and a music card over the map. This patch keeps Maps' buttons and cards clear of them while the map runs underneath. Without MyLauncher, or with that setting off, nothing changes.
- **Low memory mode** (experimental, off by default): The head unit has 3 GB, and with Maps, music and the voice engine open it runs out of memory and starts to stutter. This patch tells Maps it runs on a low-memory device, so Maps keeps smaller caches. Switch it off in Report Maps if Maps misbehaves; safe mode also switches it off after crashes.
- **Offline map downloads**: For offline maps that stay at 0%. Google refuses them when Maps sends no country, which happens in a car without a SIM whose language has no region (such as plain "English"). Maps then gets the country of the car's time zone, so set the right time zone; there is no switch to turn on.
- **MicroG-RE keep-alive**: Starts MicroG-RE with Maps and re-binds it within a minute if the head unit kills it, so location and sign-in survive.

### From the original project

On by default:

- **Stuck position fix**: Maps starts from the GPS position, not from the place where it was last parked.
- **Location in the background**: On Android 10, GPS keeps working while another app covers Maps during guidance or while Maps is in a launcher's frame. A notification shows meanwhile.
- **Navigation speech**: When Google's online voice has no prompt ready, Maps uses the head unit's voice, so you still hear street names.

Off by default, tick them in Morphe Desktop if you want them: **Smooth arrow**, **Tunnel rhythm**, **Position priority**, **Even map motion**, **Speed limits** (the sign also without guidance), **Home and Work shortcuts**, **Zoom buttons** (hides + and −, keeps your zoom), **Traffic delay and trip bar**, **Floating Maps window**, **Vehicle icon**, **Google account switch**, **Search card starts collapsed**. They were made and tested on a BYD; none has been tried on an Omoda yet.

### More

- **Send to car** from phone Google Maps on the same Google account, with a status check. **Send to car in the background** opens the trip at once when Maps may display over other apps.
- **Updates**: A daily check for a new release of this fork, on by default. It sends only the patches version.
- **Report Maps** icon for problem reports, and a safe mode.

Most features have a row in Maps' Settings.

## Requirements

- [Morphe Desktop](https://github.com/MorpheApp/morphe-desktop) 2.2.0 or newer, with Java 21
- The original **Google Maps (Android Automotive) 26.11.300005.E** APK (version code `1068917791`). Other versions can't be patched. For 26.03.020003.E use [release 1.1.12](https://github.com/otonieru/google-maps-automotive-patches-omoda/releases/tag/v1.1.12) of these patches.
- A 64-bit (ARM64) head unit. Google no longer makes a 32-bit version of 26.11.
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

Coming from 26.03: install over it with the same keystore; your sign-in, settings and offline maps stay. Keep the old patched APK. Android does not install an older Maps over a newer one, so to go back, uninstall Maps first and then install the old APK. That removes its settings and offline maps.

## Reporting problems

Open the red **Report Maps** icon to see the app's state and safe mode switches. Crash files are kept in `/sdcard/Documents/Morphe/`; attach one to an [issue](https://github.com/otonieru/google-maps-automotive-patches-omoda/issues).

**Safe mode**: After two crashes within 10 minutes, the app starts with its extra features off. Turn them back on one at a time in Report Maps to find the one that crashes.

## Patches list

<!-- PATCHES_START -->
| Patch | Description | Options |
| --- | --- | --- |
| 3D buildings | Adds Maps' own 3D buildings to the map layers. Google hides them in this app. The cluster map shows them only when you turn them on. |  |
| Even map motion | Shows the map's frames at even intervals, so the map and the floating window move with fewer small jerks. A frame may come up to 0.03 s later. |  |
| Floating Maps window | Shows the next turn, the map and the arrival time in a small window at the bottom right during guidance, when the camera, another app or Home covers Maps. Tap the window to open Maps; drag it to move it, or drag its top-left corner to resize it. On BYD it shows only in D; after P, R or N it comes back after 30 s in D. It needs "Display over other apps"; its Settings row opens that page, turns the window on or off, keeps it off Home and sets its size and opacity. |  |
| Google Maps Automotive for MicroG-RE | Runs Google Maps for Android Automotive on Android 10 with MicroG-RE 7.3.0, named "Maps" unless the App name option says otherwise. Adds display size, language, driver side and day/night color settings, a problem report, an update check and a safe mode. The cluster map uses the main map's colors and satellite layer. | • App name |
| Google account switch | Choose which MicroG-RE account Maps uses, in a Google account row in Settings. Another app signed with your key, or adb, can switch it with the broadcast app.morphe.mapsautomotive.SWITCH_ACCOUNT or app.morphe.android.apps.maps.automotive.SWITCH_ACCOUNT sent to Maps' package. |  |
| Hold heading when stopped | Keeps the map heading steady when the car is stationary by re-using the last GPS course, for head units with no compass. Above 25 km/h it only fills in a direction the GPS didn't give. Uses the car's own speed when Maps may read it (asked once), so the map stops turning the moment the car stops. |  |
| Home and Work shortcuts | Turns the third and fourth icons under the search box into Home and Work, but keeps a charging or gas station icon there. Tap Home or Work to start the route to the place saved in your Google account. |  |
| Location in the background | On Android 10, keeps Maps' GPS working while another app covers Maps during guidance or with Maps in a launcher's frame, with a notification. A switch in the Position and arrow row in Settings. |  |
| Low memory mode | Experimental. Tells Maps the head unit is a low-memory device, so Maps keeps smaller caches and leaves more memory for music and the system. Can be switched off in Report Maps. |  |
| MicroG-RE keep-alive | Starts MicroG-RE when Maps starts and keeps it bound while Maps runs, re-binding within a minute if the head unit kills it, so location and sign-in survive aggressive app killers (Chery/Omoda and others). |  |
| Navigation speech | Lets Maps use the head unit's text-to-speech voice for spoken directions when Google's online voice has none ready, so you hear street names instead of short canned prompts. |  |
| Offline map downloads | For offline maps that stay at 0%. When Maps finds no country (no SIM, a language without a region), it gets the one of the car's time zone, which Google needs for offline maps. |  |
| Position priority | Starts Maps' position and guidance threads at a higher CPU priority, so the arrow doesn't fall behind while another app keeps the head unit busy. A switch in the Position and arrow row in Settings. |  |
| Room for MyLauncher's music card | Keeps Maps' buttons and cards clear of MyLauncher's floating dock and music card when "Music player and Dock over Maps" is on. Without MyLauncher, or with that setting off, nothing changes. |  |
| Search card starts collapsed | The home screen's search card opens collapsed to the search box; the chevron expands it. |  |
| Send to car | Lets phone Maps send a trip to the head unit through MicroG-RE (push routes, the notification service identity and maps.app.goo.gl links). A sent trip opens on the display Maps is on, so Maps stays in a launcher's map frame, and navigation starts by itself 10 seconds later. Adds a Send to car row in Settings: a status check, the car's name in phone Maps (the Car name option, "Omoda 5" by default) and the switch for that start. | • Car name |
| Send to car in the background | Opens a trip sent from the phone right away even when Maps is in the background, if Maps may "Display over other apps" (Android 10+). Without it such a trip only posts a notification, which some head units never show. Needs Send to car. |  |
| Smooth arrow | Stops the arrow from jumping back while driving or stopping: it aims at where the car is now, not where a late position put it. A switch in the Position and arrow row in Settings. |  |
| Speed limits | Shows Maps' own speed limit sign also without guidance, on every road where Google's map data has a limit. Google turns it on for this app only in some countries. |  |
| Stuck position fix | Keeps Maps from starting at an old place: with a good GPS fix it leaves out the position it saved when the car last stopped. If the arrow still stays more than 200 m from GPS while the car is parked, Maps works out its position again. |  |
| Traffic delay and trip bar | While navigating, shows "(+N min)" after the travel time when traffic adds to it, and a trip progress bar in the trip box or beside the map. Slow stretches and long waits are orange or red on the bar and on the route line. Off by default: turn each part on in the Traffic delay and trip bar row in Settings. Tested on a Dolphin and a Seal. |  |
| Tunnel rhythm | Without GPS (tunnels), Maps places the arrow about every second instead of every 1.5-2 s. A switch in the Position and arrow row in Settings. |  |
| Vehicle icon | Adds a Vehicle icon row to Settings: a BYD car, or Google's 3D car, SUV or truck, on the map instead of the arrow. The arrow stays until you choose one, and whenever Maps can't show the icon. |  |
| Zoom buttons | Hides the + and - buttons beside the map and moves the arrival time card to the edge, so more of the map shows. The Zoom buttons row in Settings brings the buttons back or leaves the card where it was. The zoom you set also stays when you come back to Maps, until you tap the recenter button or start guidance. |  |

<!-- PATCHES_END -->

## Credits and license

Built on [Morphe](https://github.com/MorpheApp) and [MicroG-RE](https://github.com/MorpheApp/MicroG-RE). The project is unofficial and not endorsed by Google, Chery, BYD or Morphe. Source code is licensed under [GPL-3.0](LICENSE); preserve [NOTICE](NOTICE). Build instructions: [docs/build-setup.md](docs/build-setup.md).

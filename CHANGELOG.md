# Changelog

Changes in each release of these patches, newest first. Morphe Manager shows this file as the changelog.

<!-- Add new changes under "Unreleased": the build turns it into the new version's heading. -->

# Unreleased

# [2.0.1](https://github.com/otonieru/google-maps-automotive-patches-omoda/compare/v2.0.0...v2.0.1) (2027-01-02)

### Features

* **Vehicle icon** (new patch, off by default): a 3D car on the map instead of the arrow. Choose it in Maps' Settings, *Vehicle icon*: the Omoda in blue, black, white, red, dark grey or teal green, or Google's Car, SUV or Truck. The arrow stays the default, and comes back when an icon can't be shown.
* **The Omoda comes from your own head unit:** its firmware has a 3D model of the car for the camera view, and Maps makes the icon from that file once for each color. Nothing of it is in this download. A head unit without the file does not list the Omoda colors.
* **Vehicle icon, size:** the Omoda is 18% larger than in the first test. The icon follows Maps' *Display size*, and keeps growing when you zoom in close, where Maps stopped at a fixed size. After the first choice Maps asks for the one restart it needs.
* **Report Maps** has lines about the vehicle icon: whether the file was found, and how far the icon got.

### Bug Fixes

* **Report screen:** it has MyLauncher's look again and keeps clear of its dock, its music card and the factory bar. That was lost in 2.0.0. *Restart Maps* is now always at the top right.

# [2.0.0](https://github.com/otonieru/google-maps-automotive-patches-omoda/compare/v1.1.12...v2.0.0) (2027-01-02)

### Features

* **Google Maps 26.11.300005.E:** these patches now work on this version, and only on it. Use release 1.1.12 for 26.03.020003.E. Google made 26.11 for Android 12L; the changes that let it run on Android 10 come from the original project (0.3.3), which tested them on an Android 10 BYD. Not tested on an Omoda yet.
* **MicroG-RE 7 stays:** the original project moved to Morphe MicroG 8, which is another app. This fork keeps MicroG-RE 7, so nothing else on the head unit has to change.
* **Settings:** display size now has − and +. The cluster map's satellite and 3D layers, which were skipped on 26.03, apply on 26.11.
* **New, on by default:** *Stuck position fix*, *Location in the background* and *Navigation speech*, from the original project.
* **New, off by default:** *Smooth arrow*, *Tunnel rhythm*, *Position priority*, *Speed limits*, *Zoom buttons* and *Traffic delay and trip bar*, from the original project.
* **Language:** Spanish was added, next to English, Bahasa Indonesia and Thai.

### Changes

* **Offline map downloads:** only the fix stays (the country of the car's time zone). The switches and the log that helped to find the cause are gone.
* **Only what an Omoda uses:** the original project's patches for BYD cars are left out, with their code, texts and report lines.

### Bug Fixes

* **Start on the Omoda:** Maps 26.11 closed as it started. It asks the car about each of its sensors with a function from Android 11, which the Omoda's Android 10 does not have. Maps now asks with the function that Android 10 has, and gets the same answer.

# [1.1.12](https://github.com/otonieru/google-maps-automotive-patches-omoda/compare/v1.1.11...v1.1.12) (2027-01-01)

### Bug Fixes

* **Offline map downloads:** offline maps now download in any language. Google refuses the request for an area's files when it names no country. Maps finds none in a car without a SIM whose language has no region, such as plain "English". It now gets the country of the car's time zone (Asia/Jakarta gives Indonesia). A country that Maps finds itself stays as it is, and the language and units do not change.
* **Offline map downloads:** the log in Report Maps now says which country was sent to Google, or that there was none.

# [1.1.11](https://github.com/otonieru/google-maps-automotive-patches-omoda/compare/v1.1.10...v1.1.11) (2027-01-01)

### Features

* **Offline map downloads:** when Google refuses the request for the file list, the log in Report Maps now shows the details Google sends with the refusal, without the long technical text. It also lists what the request says about the app (language, device model, Android and Maps versions, screen density) and the size of its parts. The map area's own values are never logged.

# [1.1.10](https://github.com/otonieru/google-maps-automotive-patches-omoda/compare/v1.1.9...v1.1.10) (2027-01-01)

### Features

* **Offline map downloads:** new choice *Identify as* in Report Maps, off at first (*This app*). Before any file, Maps asks Google which files an area needs, and names itself by package and certificate. *Car version* and *Phone version* name Google's own Maps in that one request, in case Google refuses the patched app there. Search, routes and sign-in don't change.
* **Offline map downloads:** the log in Report Maps now also covers the steps before any file: whether Maps asked Google which files the area needs, what Google answered (the name of the error and its message, or the status), whether Maps accepted the answer, whether your Google account was found, and whether Maps' offline store is damaged.

# [1.1.9](https://github.com/otonieru/google-maps-automotive-patches-omoda/compare/v1.1.8...v1.1.9) (2027-01-01)

### Features

* **Offline map downloads:** new patch, for offline maps that stay at 0%. Report Maps gets two switches, both off at first: *Use Maps' own download engine* downloads offline maps without MicroG-RE's engine, and *Record offline downloads* keeps a short log of what happens to each file, which you can read on the same screen. The log has no place names, addresses or account, and is deleted when you turn it off.
* **Report Maps:** new look that matches MyLauncher's settings, with larger text and switches. The button that restarts Maps is now at the top and shows once you change a switch.

### Bug Fixes

* **Report Maps:** no longer sits under MyLauncher's dock, its music card and the factory bar.

# [1.1.8](https://github.com/otonieru/google-maps-automotive-patches-omoda/compare/v1.1.7...v1.1.8) (2026-12-25)

### Bug Fixes

* **Hold heading when stopped:** the map no longer has to guess the direction above 25 km/h when the GPS gives none. It now gets the direction actually driven, so a sideways GPS jump on a highway is less likely to put you on the opposite side and turn the map around.
* **Hold heading when stopped:** starts fresh when MyLauncher switches between the car's GPS and the phone's location, so the step between the two is not taken for a turn.

# [1.1.7](https://github.com/otonieru/google-maps-automotive-patches-omoda/compare/v1.1.6...v1.1.7) (2026-12-23)

### Features

* **Hold heading when stopped:** steady heading from 5 to 25 km/h. The arrow follows the direction actually driven over the last ~12 m, smoothed, instead of the GPS course, so a GPS position wobbling 1-2 m sideways no longer swings the map. A real turn shows within a few seconds.

### Bug Fixes

* **Hold heading when stopped:** the heading is held again whenever the car is under ~5 km/h, as before 1.1.6 (1.1.6 only held it under ~1 km/h, so crawling in traffic got the noisy GPS course).
* **Hold heading when stopped:** while crawling, the held heading still follows the road you drive, so a slow bend turns the arrow.

# [1.1.6](https://github.com/otonieru/google-maps-automotive-patches-omoda/compare/v1.1.5...v1.1.6) (2026-12-22)

### Features

* **Hold heading when stopped:** takes the car's speed from MyLauncher 4.61 or newer first. Without it, Maps reads Chery's own speed signal itself (the standard signal always reads 0 on the Omoda), learns its unit from the GPS once and skips signals that can't be read or stay at 0 while moving. GPS speed is used as before when none works.

# [1.1.5](https://github.com/otonieru/google-maps-automotive-patches-omoda/compare/v1.1.4...v1.1.5) (2026-12-20)

### Features

* **Low memory mode:** new patch, experimental and off by default. Tells Maps the head unit is a low-memory device, so Maps keeps smaller caches and leaves more memory for music and the system. Can be switched off in Report Maps.

# [1.1.4](https://github.com/otonieru/google-maps-automotive-patches-omoda/compare/v1.1.3...v1.1.4) (2026-12-12)

### Features

* **Room for MyLauncher's music card:** new patch. With MyLauncher's "Music player and Dock over Maps", Maps keeps its buttons and cards clear of the floating dock and music card. Without MyLauncher, or with that setting off, nothing changes.

# [1.1.3](https://github.com/otonieru/google-maps-automotive-patches-omoda/compare/v1.1.2...v1.1.3) (2026-12-09)

### Bug Fixes

* **Hold heading when stopped:** a location fix is never changed while moving. When the GPS gives no course, the direction of travel is worked out from the positions driven.

# [1.1.2](https://github.com/otonieru/google-maps-automotive-patches-omoda/compare/v1.1.1...v1.1.2) (2026-12-09)

### Bug Fixes

* **Hold heading when stopped:** the car's speed can no longer freeze the heading while the car is moving.

# [1.1.1](https://github.com/otonieru/google-maps-automotive-patches-omoda/compare/v1.1.0...v1.1.1) (2026-12-09)

### Bug Fixes

* **3D buildings:** skips the cluster 3D step on Maps 26.03 (Android 10 build), which it doesn't have.

# [1.1.0](https://github.com/otonieru/google-maps-automotive-patches-omoda/compare/v1.0.0...v1.1.0) (2026-12-09)

### Bug Fixes

* **3D buildings:** works with Maps 26.03 (Android 10 build).

# [1.0.0](https://github.com/otonieru/google-maps-automotive-patches-omoda/compare/v0.9.9...v1.0.0) (2026-12-08)

### Features

* **Hold heading when stopped:** uses the car's own speed to know when the car stands still.
* Patch screens are in Bahasa Indonesia instead of Thai.

### Improvements

* Cleaned up for the Chery Omoda: BYD-only patches and the Android 9 build removed.

# [0.9.9](https://github.com/otonieru/google-maps-automotive-patches-omoda/compare/v0.9.8...v0.9.9) (2026-12-07)

### Features

* Support for Maps 26.03.
* Bahasa Indonesia support.

# [0.9.8](https://github.com/otonieru/google-maps-automotive-patches-omoda/compare/v0.9.7...v0.9.8) (2026-12-07)

### Features

* Bahasa Indonesia as a Maps language.

# [0.9.7](https://github.com/otonieru/google-maps-automotive-patches-omoda/compare/v0.9.6...v0.9.7) (2026-12-04)

### Features

* **Send to car:** choose the car name your phone shows.

# [0.9.6](https://github.com/otonieru/google-maps-automotive-patches-omoda/compare/v0.9.5...v0.9.6) (2026-12-04)

### Other

* Fork build (no detailed notes were kept for this version).

# [0.9.5](https://github.com/otonieru/google-maps-automotive-patches-omoda/compare/v0.9.4...v0.9.5) (2026-12-04)

### Other

* Fork build (no detailed notes were kept for this version).

# [0.9.4](https://github.com/otonieru/google-maps-automotive-patches-omoda/compare/v0.9.3...v0.9.4) (2026-12-04)

### Other

* Fork build (no detailed notes were kept for this version).

# [0.9.3](https://github.com/otonieru/google-maps-automotive-patches-omoda/compare/v0.9.2...v0.9.3) (2026-11-30)

### Other

* Fork build (no detailed notes were kept for this version).

# [0.9.2](https://github.com/otonieru/google-maps-automotive-patches-omoda/compare/v0.9.1...v0.9.2) (2026-11-18)

### Features

* **MicroG-RE keep-alive:** starts MicroG-RE with Maps and re-binds it if the head unit kills it, so location and sign-in survive in the background.

# 0.9.1 (2026-11-17)

### Features

* Initial build for the Chery Omoda 5: Google Maps Automotive with MicroG-RE on Android 10.

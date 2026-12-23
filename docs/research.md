# Wi-Fi Heatmap App: Research and Architecture Brief

Researched 2026-12-23. The workspace was empty and is not a git repository, so this is a greenfield project. The attached reference image is a NetSpot survey screenshot.

## 1. Recommendation

Build an Android-first native app in **Kotlin with Jetpack Compose**.

The app's core capability depends on Wi-Fi scan results, which are an Android platform API. Kotlin gives direct access to `WifiManager`, `ScanResult`, `WifiRttManager`, foreground lifecycle, permissions, and Canvas or bitmap rendering. It also keeps the APK small and avoids putting a plugin layer around the one feature that matters most.

Dart and Flutter are reasonable for the UI, but not for the scanning core:

- Flutter still needs an Android plugin or platform channel to scan Wi-Fi. The common `wifi_scan` package is MIT, but it is a wrapper over the same throttled Android APIs, has an iOS stub, and has had reported permission issues on Android 13 and newer.
- iOS does not offer a general-purpose Wi-Fi scanning API to third-party apps. Apple's `NEHotspotNetwork.fetchCurrent` is limited to the currently joined network with an entitlement and conditions, and does not enumerate nearby APs or channels. A Flutter app therefore cannot be a real iPhone heatmap survey app either.
- Flutter desktop has no Wi-Fi scanning plugin. It would still need native code for Windows, macOS, or Linux.
- If cross-platform UI becomes important later, the UI can be shared, but the scanner still needs native implementations per OS. Starting with Flutter does not remove that work; it adds layers around it.

Decision matrix:

| Target | Better choice | Reason |
| --- | --- | --- |
| Android phone or tablet survey tool | Kotlin + Compose | Direct platform APIs, direct rendering, smallest stack |
| Android now, Windows desktop later | Kotlin Multiplatform or shared Kotlin core | Share models, interpolation, and palette; add a desktop UI and native scanner later |
| iOS plus Android with one shared UI | Flutter, with native scanner plugins | Only reason to accept Flutter here, and iOS still cannot scan nearby networks |
| Windows-first desktop app only | Neither is ideal; Tauri or native Rust/TS is simpler | The screenshot is desktop software, but Wi-Fi scanning still needs the Windows WLAN API |

**Working assumption:** the first release is an offline Android app used while walking through a house. If desktop is a requirement, confirm that before scaffolding because it changes the architecture.

## 2. What to take from the reference image

The screenshot shows a measured survey, not a predicted design. The visual elements worth reproducing are:

- A floor plan as the map underlay, with pan and zoom.
- A smooth, semi-transparent heat cloud above the plan: warm red and orange near the AP, then yellow, green, teal, and blue farther away.
- Soft cloud edges that fade to transparent rather than filling the whole plan with a hard rectangle.
- Survey points in walking order, connected by a blue path line with a light halo and round markers.
- An AP badge and label placed at the router location.
- A dBm color legend, floor and sample labels, and export controls.
- Filters for floor, survey run, signal metric, SSID or BSSID, and band.

The screenshot is NetSpot, a closed-source commercial product. We should copy the functional idea and general layout, not the brand, icons, wording, floor plan, or assets. On a phone the layout will need to adapt: full-screen map, a bottom sheet for network and band filters, a compact legend, and a prominent "Measure here" action. Landscape or tablet can look closer to the desktop reference.

## 3. Platform constraints that drive the design

### Android scanning

`ScanResult` gives us what the basic heatmap needs: `BSSID`, `SSID`, `frequency`, `level` in dBm, `channelWidth`, `capabilities` for security, and on API 30+ `getWifiStandard()`. Channel and band can be derived from frequency, with 2.4 GHz, 5 GHz, and 6 GHz kept separate.

Three constraints matter more than the UI:

1. **Scan throttling is real.** On Android 9 and newer, a foreground app can request four scans in a two-minute window. All background apps combined get one scan every 30 minutes. Repeatedly calling `startScan()` in a loop will fail or return stale data. A practical survey cadence is one fresh scan per point, roughly every 30 to 60 seconds.
2. **`startScan()` is deprecated.** It has been deprecated since API 28, with the warning that the ability for apps to trigger scans will be removed in a future release. It still appears in the current scanning guide and still works on recent Android versions. The app should not assume it will exist forever. It should passively observe scan results with `registerScanResultsCallback()` on API 30+ or the `SCAN_RESULTS_AVAILABLE_ACTION` broadcast on older versions, and treat `startScan()` as an optional best-effort trigger. If the trigger is removed, the passive path still works whenever the platform completes a scan.
3. **Location permission and location services are required for scanning.** For the MVP scan flow, the manifest needs `ACCESS_WIFI_STATE`, `CHANGE_WIFI_STATE`, and `ACCESS_FINE_LOCATION`. `startScan()` needs `ACCESS_FINE_LOCATION`, `CHANGE_WIFI_STATE`, and location services enabled. `getScanResults()` needs `ACCESS_WIFI_STATE` and `ACCESS_FINE_LOCATION`. On Android 13 and newer, `NEARBY_WIFI_DEVICES` is required for some Wi-Fi APIs, including RTT, but it does not replace fine location for `startScan()` and `getScanResults()`. Request permissions in context and explain that they are used only to read nearby Wi-Fi signal levels.

Other platform facts:

- `registerScanResultsCallback()` was added in API 30. A `BroadcastReceiver` for `SCAN_RESULTS_AVAILABLE_ACTION` works below that. The Android 10+ broadcast is sent for full scans performed by the platform or other apps, which is what makes passive observation useful.
- `ScanResult.timestamp` is microseconds since boot. Compare it with `SystemClock.elapsedRealtimeNanos() / 1000` to reject stale results before assigning them to the current point.
- Android does not expose a reliable noise floor through the normal scan API. Measured SNR and SINR are therefore not MVP metrics. RSSI, channel, band, channel width, AP count, and channel overlap are available. SNR and SINR belong to a wall and path-loss prediction mode, or to a desktop collector that can read noise.
- Wi-Fi RTT is available from Android 9 on supported hardware and can range to RTT-capable APs. It is not a good default for a home survey: the phone, the APs, and the environment all have to cooperate, and typical consumer routers often do not support it. Manual tap placement on the floor plan is the reliable default.
- Do not scan from the background in the MVP. Scanning while the survey screen is visible avoids foreground service complexity and makes the permission use easier to explain.

### iOS

Apple's TN3111 states that iOS has no general-purpose Wi-Fi scanning API. A third-party app cannot enumerate nearby networks, channels, and signal levels for a heatmap. Any iPhone version would be a report viewer or a manual data entry tool, not a survey collector.

## 4. Open source landscape

Repository data below was read from GitHub on 2026-12-23. Star counts are a rough maturity signal only.

| Project | License | Stack and status | What is useful | Caveats |
| --- | --- | --- | --- | --- |
| [hnykda/wifi-heatmapper](https://github.com/hnykda/wifi-heatmapper) | MIT | TypeScript, Next.js, Tauri; about 320 stars; active; last push 2026-12-21 | Best product reference. Click a spot on a floor plan, measure signal and optionally speed with iperf3, then view an IDW heatmap with a radius slider. Uses a -40 to -100 dBm percentage scale, local JSON surveys, and GPU rendering. | Desktop only and a different stack. Reuse ideas and docs, not code, in an Android app. |
| [auchavez98/ondalux-heatmap](https://github.com/auchavez98/ondalux-heatmap) | MIT or Apache-2.0, dual licensed | Rust and egui; 6 stars; young; last push 2026-11-04 | Closest match for the domain model and algorithms. Has floor plan import from PNG, JPEG, and PDF, calibration, wall drawing, path loss and wall ray casting, IDW and ordinary kriging, measured versus predicted maps, CSV import and export, reports, and a clean core library split. | Desktop only and very new. Its docs are more valuable than its UI code for us. |
| [jantman/python-wifi-survey-heatmap](https://github.com/jantman/python-wifi-survey-heatmap) | AGPL-3.0 | Python, Linux only; about 500 stars; marked inactive | Shows the full survey workflow and useful metrics beyond RSSI: throughput, jitter, channel bitrate, frequency, and 2.4 GHz and 5 GHz channel charts. Heatmap code was based on beaugunderson's MIT project. | AGPL and Linux-only via libnl3. Do not copy code into a non-AGPL app. |
| [Nischay-Pro/wifi-heat-mapper](https://github.com/Nischay-Pro/wifi-heat-mapper) | GPL-3.0 | Python, Linux; about 240 stars | Tkinter-style click-on-floor-plan workflow, iperf3 and speed test options, contour and density plots. | GPL and Linux-only. Reference only for closed-source work. |
| [beaugunderson/wifi-heatmap](https://github.com/beaugunderson/wifi-heatmap) | MIT | Python; 90 stars; created 2011; last push 2023 | Small historical baseline for turning survey points into a floor plan overlay. | Old, macOS and Python oriented. Useful for concepts, not architecture. |
| [VREMSoftwareDevelopment/WiFiAnalyzer](https://github.com/VREMSoftwareDevelopment/WiFiAnalyzer) | GPL-3.0 | Kotlin, Android; about 5,200 stars; very active | The best reference for Android Wi-Fi scanning, permissions, throttling, band and channel handling, AP details, and long-running scanner behavior. | No floor plan or heatmap. GPL, so do not copy code into a non-GPL app. |
| [wiglenet/wigle-wifi-wardriving](https://github.com/wiglenet/wigle-wifi-wardriving) | BSD-3-Clause | Java, Android; about 1,000 stars; active | Real-world Android scanning reliability, Android 7 to 16 support, scan throttling notes, CSV, SQLite, KML, and GPX exports, and per-BSSID surveys. | Outdoor and geolocation focus, older Java codebase, no floor plan heatmap. BSD requires attribution if code is reused. |
| [kismetwireless/kismet](https://github.com/kismetwireless/kismet) | GPL-2.0, with some subcomponents under other licenses | C++, Linux; about 2,300 stars; active | Advanced passive capture with monitor-mode adapters. Could be an import source or a future external collector. | Not an Android phone solution and GPL. Overkill for the MVP. |

Small new Android prototypes exist, such as `Vardhit-08/WIFI-deadzone-mapper` (Kotlin, GPL-3.0, 2 stars, IDW sampling) and `CartonIQ/NetMapper` (Kotlin, MIT, 1 star, Compose and WifiManager). They are too new and too small to treat as proven dependencies, and some similar repositories have no license at all. They confirm the gap: **there is no mature, permissively licensed, native Android app that already does floor-plan survey heatmaps well.**

That gap is good news for the project. The algorithms are not secret, and the two MIT-licensed desktop projects document enough to build an original Android implementation without copying a closed-source product. Smile, the Java statistics library, has Shepard and kriging interpolation classes, but its current license is GPLv3 and it targets Java 25+, so it is a poor fit for a small mobile app. IDW is about a page of Kotlin.

### Closed-source APKs and REA

[REA](https://github.com/morluto/rea) is an MIT-licensed reverse-engineering toolkit for inspecting software you own or are authorized to examine. I will not use it to decompile NetSpot or another closed-source APK and recover its source as inspiration. That creates derivative-work and terms-of-use risk, and it is unnecessary when permissively licensed references and public documentation exist. If we use REA later, it should be on our own debug build or on a target where we have clear authorization.

## 5. Recommended product flow

1. **Create a survey.** Name it and import a floor plan as PNG, JPG, or a page rendered from a PDF.
2. **Calibrate scale, optional but recommended.** Tap two points and enter the real distance between them. Store meters per pixel. The MVP heatmap works without calibration by using normalized coordinates, but calibration makes the radius meaningful in meters and is required for later wall and prediction features.
3. **Choose the network.** Scan once and pick an SSID, a specific BSSID, and a band. For mesh systems, offer "strongest radio on this SSID" as a grouping mode.
4. **Capture points.** Tap or drag a marker to the current location and press "Measure here". The app waits for a fresh scan, stores every observed BSSID and RSSI at that point, and draws the marker and path. The user walks to the next spot and repeats.
5. **View the map.** Switch between capture and heatmap modes. The heatmap is recomputed when points, selected network, band, radius, or palette range change.
6. **Save and export.** Everything is stored locally. Export the current map as PNG, a short PDF report, and the raw survey as CSV or versioned JSON.

Recommended MVP screens: survey list, floor plan setup, live survey map with capture controls, heatmap screen with filters and legend, network picker, export/share sheet.

## 6. Technical design

### Suggested stack

| Concern | Choice | License notes |
| --- | --- | --- |
| Language and UI | Kotlin, Jetpack Compose, Material 3 | Kotlin and AndroidX are Apache-2.0 |
| Architecture | ViewModel, coroutines and Flow, simple layered packages | No extra framework needed |
| Storage | Room with KSP; DataStore for small settings | Apache-2.0 |
| Serialization | kotlinx.serialization JSON with a schema version | Apache-2.0 |
| Floor plan images | Android `Bitmap` decoding, ExifInterface for rotation; Coil 3 for thumbnails if needed | Apache-2.0 |
| PDF input | Platform `PdfRenderer` for page rendering; page picker for multipage PDFs | Platform API, no extra dependency |
| PDF export | Platform `PdfDocument`, or PdfBox-Android if richer layout is needed | Platform API, or Apache-2.0 |
| Charts later | Vico for channel or comparison charts | Apache-2.0 |
| Tests | JUnit, Turbine, MockK, Robolectric, fake scan source, seeded demo survey | Permissive licenses |

Use `minSdk 26` as a starting point, target the current stable Android SDK, and guard API 30+ scan callbacks and Wi-Fi standard fields. Use package boundaries rather than a multi-module build for the first version:

- `wifi`: scanner interface, Android implementation, fake scanner, permission and status checks.
- `survey`: projects, floors, sample points, observations, repositories.
- `heatmap`: IDW, grid generation, color mapping, radius calculation, renderer model.
- `ui`: Compose screens, map gestures, capture flow.
- `export`: PNG, PDF, CSV, JSON.

### Data model

- `Survey`: id, name, created and updated timestamps, notes, selected network settings.
- `FloorPlan`: id, survey id, image path, pixel width and height, optional meters per pixel, calibration points, floor or page label.
- `SamplePoint`: id, floor plan id, normalized x and y, order index, timestamp, optional label, device model and Android version.
- `Observation`: sample point id, BSSID, SSID, frequency MHz, channel, band, RSSI dBm, channel width, Wi-Fi standard, security text, scan timestamp.

The full scan list is stored at each point. That lets the user change the selected SSID, BSSID, or band after the walk without rescanning. Keep the raw observations and derive the displayed value per point.

For a selected network, a point's value is the strongest valid RSSI among the selected BSSIDs, or a configurable "not heard" floor such as -95 dBm when the point was sampled but the AP was not detected. Do not mix 2.4 GHz and 5 GHz or 6 GHz readings in one map by default.

### Capture state machine

1. Register the passive scan observer while the survey screen is active.
2. User places the point marker and presses measure.
3. If the last accepted scan is old enough and throttling permits, call `startScan()` once. Its boolean result only means the request was accepted, not that results exist.
4. Wait for a callback or broadcast. On each event, read `getScanResults()` and check `ScanResult.timestamp` against elapsed realtime. Reject stale data.
5. When fresh data arrives, snapshot the valid results, save the point and observations, play a short confirmation, and return to idle.
6. On timeout after roughly 60 to 90 seconds, show a specific reason: no Wi-Fi, location off, permission missing, throttled, or scan failure.

Average or median two or three fresh scans at the same point if they happen to arrive during the dwell time, but do not block the survey waiting for them. Keep capture one point at a time. The fake scanner should replay deterministic observations so the whole app can be developed and tested without a physical radio.

### Interpolation and rendering

Start with inverse distance weighting (IDW, also called Shepard interpolation):

```
for each grid cell x:
    for each sample point i within radius R:
        w_i = (1 - (d_i / R)^2)^2 / (d_i^2 + eps)
    rssi(x) = sum(w_i * rssi_i) / sum(w_i)
```

- Use meters after calibration, or normalized plan units when uncalibrated.
- If a cell has no point within `R`, leave it transparent.
- Fade alpha near the radius boundary based on the nearest-point distance and total weight. This produces the soft cloud edge in the reference image and prevents a hard cutoff line.
- `p = 2` is the default. The radial window is optional; without it, a point influences every cell and the map loses the "cloud" shape.
- Interpolate RSSI in dBm, then map to color and clamp to the palette ends. This keeps a single extreme reading from being ignored.
- Choose automatic `R` from point density, for example a constant times `sqrt(plan area / point count)`, and expose a slider. hnykda documents the same radius concept; ondalux uses a max distance and nearest-`k` points.

Later, add ordinary kriging with an exponential variogram as a second interpolation mode. Ondalux's own docs note that kriging was not more accurate than IDW in its synthetic validation, and real-building benefit is unproven, so IDW should ship first. It is simpler, exact at the points, bounded by the data, and fast.

Rendering layers in Compose:

1. Floor plan bitmap, transformed by the same pan and zoom matrix.
2. Heat overlay bitmap, generated off the main thread at a capped resolution (for example 512 to 768 pixels on the longest side) and drawn scaled with bilinear filtering at about 55 to 70 percent opacity.
3. Sample path polyline with a light halo, then the blue stroke.
4. Sample markers and numbers.
5. AP badge and label for the router position, if the user has placed one.
6. Compose overlays for the legend, filters, and capture controls.

Cache the overlay and recompute only when points, network, band, radius, or palette change. Use nearest-`k` points or a spatial grid if point counts grow; for a home survey with 20 to 80 points, the simple loop is already fast.

### Color scale and thresholds

Use a warm-to-cool palette that reads like the screenshot: deep red, orange, yellow, lime, teal, blue. Default range around -35 to -80 dBm, with editable endpoints. Keep the legend visible.

Common interpretation thresholds, editable later:

- Better than -50 dBm: excellent, close to the AP.
- -50 to -60 dBm: good for most uses.
- -60 to -70 dBm: fair, video calls may stutter.
- -70 to -80 dBm: weak and unreliable.
- Worse than -80 dBm: poor or dead zone.

These are rules of thumb, not guarantees. Throughput also depends on channel width, interference, band, client hardware, and airtime.

### Privacy

The app does not need the `INTERNET` permission in the MVP. Keep surveys, BSSIDs, and floor plans in app-private storage and export only when the user shares a file. BSSIDs and location-style data are sensitive, so no analytics or cloud sync by default. Show a short permission explanation before requesting fine location.

## 7. Delivery plan

**M0: Scaffold and demo mode.** Android project, Compose shell, fake scanner, bundled original sample floor plan and seeded survey. Verify build and unit tests.

**M1: Floor plan and survey storage.** Image picker, PDF page rendering, rotate or crop if cheap, normalization, calibration, Room persistence, survey list.

**M2: Real scan capture.** Permission and location checks, passive scan observer, best-effort trigger, freshness validation, timeout states, manual point move and delete.

**M3: Heatmap renderer.** IDW grid, auto radius and slider, alpha falloff, palette, legend, network, BSSID and band filters, pan and zoom, path and markers. Add golden or seeded tests for the renderer math.

**M4: Export and report.** PNG export, PDF summary, CSV and JSON export with schema version. Optional CSV import following ondalux's simple format.

**M5: Hardening.** Test on real devices with throttling enabled, Android 13+ permission flows, different OEM skins, low-end devices, rotation, process death, and large images.

Deferred until after the MVP: wall drawing and predictive RF mode, kriging toggle, channel overlap charts, speed testing with iperf3, Wi-Fi RTT positioning, cloud sync, iOS.

## 8. Risks and open questions

- **Deprecated scan trigger.** The passive path must be the foundation, not a fallback added later. If Google removes `startScan()`, survey speed depends on how often the platform scans. An external CSV import and a desktop collector are good long-term hedges.
- **OEM variance.** Permissions, throttling behavior, and background restrictions differ by manufacturer. A real-device test matrix is required.
- **Accuracy expectations.** A smooth map is an interpolation of discrete samples. Sparse points, phone orientation, body blocking, AP roaming, and time of day can all change readings. The app should state the sample count and make the radius visible.
- **Visual similarity.** It is reasonable to match the cloud style, path markers, legend, and layout pattern. Copying NetSpot's logo, icons, wording, or sample plan is not.
- **Local toolchain.** This machine has JDK 25, but no Android Studio, Android SDK, Gradle, `adb`, Flutter, or Dart detected. Building the Android app will require installing the Android SDK toolchain or Android Studio first. The workspace is empty and not a git repository.
- **Clean-room discipline.** Do not read or port decompiled closed-source code into this project. If we port an algorithm or schema idea from ondalux or hnykda, note the source and license in a `THIRD_PARTY_NOTICES.md` file.

Questions to settle before building:

1. Is Android-only acceptable for the first release, or is Windows desktop also required?
2. Is the MVP scope above right, especially manual point mapping instead of RTT or GPS?
3. Is there an Android device available for real scanning tests?

## 9. Sources

- Android Wi-Fi scanning overview: https://developer.android.com/develop/connectivity/wifi/wifi-scan
- Android Wi-Fi permissions: https://developer.android.com/develop/connectivity/wifi/wifi-permissions
- Android `WifiManager` reference, including deprecated `startScan()`: https://developer.android.com/reference/android/net/wifi/WifiManager
- Android `ScanResult` reference: https://developer.android.com/reference/android/net/wifi/ScanResult
- Android `WifiManager.ScanResultsCallback` reference: https://developer.android.com/reference/android/net/wifi/WifiManager.ScanResultsCallback
- Android Wi-Fi RTT guide: https://developer.android.com/develop/connectivity/wifi/wifi-rtt
- Android `PdfRenderer`: https://developer.android.com/reference/android/graphics/pdf/PdfRenderer
- Apple TN3111, iOS Wi-Fi API overview: https://developer.apple.com/documentation/technotes/tn3111-ios-wifi-api-overview
- hnykda/wifi-heatmapper: https://github.com/hnykda/wifi-heatmapper
- hnykda/wifi-heatmapper, "How it works": https://github.com/hnykda/wifi-heatmapper/blob/main/docs/guide/how-it-works.md
- auchavez98/ondalux-heatmap: https://github.com/auchavez98/ondalux-heatmap
- ondalux RF models: https://github.com/auchavez98/ondalux-heatmap/blob/main/docs/rf-models.md
- ondalux survey CSV format: https://github.com/auchavez98/ondalux-heatmap/blob/main/docs/survey-csv.md
- jantman/python-wifi-survey-heatmap: https://github.com/jantman/python-wifi-survey-heatmap
- Nischay-Pro/wifi-heat-mapper: https://github.com/Nischay-Pro/wifi-heat-mapper
- beaugunderson/wifi-heatmap: https://github.com/beaugunderson/wifi-heatmap
- VREMSoftwareDevelopment/WiFiAnalyzer: https://github.com/VREMSoftwareDevelopment/WiFiAnalyzer
- wiglenet/wigle-wifi-wardriving: https://github.com/wiglenet/wigle-wifi-wardriving
- kismetwireless/kismet: https://github.com/kismetwireless/kismet
- morluto/rea: https://github.com/morluto/rea
- Smile interpolation docs and license notes: https://github.com/haifengl/smile
- ITU-R P.1238, indoor propagation models: https://www.itu.int/rec/R-REC-P.1238/en
- ITU-R P.2040, material electrical properties: https://www.itu.int/rec/R-REC-P.2040/en
- Vico Compose chart library: https://github.com/patrykandpatrick/vico
- PdfBox-Android: https://github.com/TomRoush/PdfBox-Android

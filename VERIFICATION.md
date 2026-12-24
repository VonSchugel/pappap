# Verification record

## Version 0.5 review · 24 December 2026

The [final run at `97f1e52`](https://github.com/VonSchugel/pappap/actions/runs/51561898767) passed all 31 device checks on [Android 8](https://github.com/VonSchugel/pappap/actions/runs/51561898767/job/159358920401) and all 31 on [Android 15](https://github.com/VonSchugel/pappap/actions/runs/51561898767/job/159358920369). Both emulators installed and opened the separate preview. Each produced 13 captures, including dark mode with 150% text, forecast playback, a saved research result and focused writing. [Android 8 screenshots](https://github.com/VonSchugel/pappap/actions/runs/51561898767/artifacts/17758298857) · [Android 15 screenshots](https://github.com/VonSchugel/pappap/actions/runs/51561898767/artifacts/17758082239)

The [server job](https://github.com/VonSchugel/pappap/actions/runs/51561898767/job/159358920533) passed all 48 tests on Python 3.12. The n8n clock published one Tech Brief with no Android client running. A clean source archive of the same app and server code passed the same 48 tests locally on Windows with Python 3.9.13 and cached dependencies. The Android XML and JSON files parsed successfully.

The Android 8 keyboard was still visible immediately after saving a reference. In an [earlier capture](https://github.com/VonSchugel/pappap/actions/runs/51558850469/artifacts/17757591554) it covered part of the result. In the final capture the confirmation was visible. The save, duplicate check, return to the query and export checks passed. Verify keyboard dismissal on a physical phone. Live providers were checked separately on the same app and server code before the last two test-only revisions.

### Preview downloads

The preview uses the application ID `ma.marqicci.daybook.preview` and launcher name **Marqicci Activities**. The standard app and its entries remain separate. Both builds can change preferences on a shared server.

| Preview | Verified SHA-256 |
| --- | --- |
| [97f1e52](https://github.com/VonSchugel/pappap/actions/runs/51561898767/artifacts/17758291142) | `18a74b701d721fda34542d6c23eede33a2e799325cdff73fbcf540f1ae38b2d6` |
| [5d9e0e3](https://github.com/VonSchugel/pappap/actions/runs/51560522340/artifacts/17757342746) | `0f80e4d6d9a38a33618c6411990db55b4412d51f0bd0da5f2ac9da5fc49d3c38` |
| [12e4ecb](https://github.com/VonSchugel/pappap/actions/runs/51558850469/artifacts/17757685396) | `caab678b9ef4f03c3ac6630b5b21b8285ec0299370639df741c266a652c4997c` |

All three downloads matched their GitHub digests and passed Android APK Signature Scheme v2 verification. All 181 files inside each APK matched byte for byte. The runners used different debug certificates. If you already installed one of these previews, keep it. Export any preview notebook entries before uninstalling an older version.

### Research and notebook

The connected device check sends a test topic through the Android search screen to FastAPI over an ADB tunnel. The registry adapters use a fixture that returns no works and one dataset. The test checks fallback, the saved DOI and retrieval time, a single result card after saving, an editable query, and the Markdown link. The separate offline check reopens an earlier entry after changing tabs. The weather checks include playback and pause, missing rain beside a true 0%, screen reader state for the selected sample, and recovery of the saved reading. Screen reader output on a physical device still needs review.

New server tests cover incomplete hours, daylight-only responses replacing usable forecasts, short and repeated clock hours in Casablanca, Arabic and French dataset requests, literal search operators, tied titles and socket timeouts.

### DataCite query comparison

For each short English topic, I requested 12 datasets and counted how many of the first six ranked titles contained every query term, using case-insensitive substring checks. DataCite's [query documentation](https://support.datacite.org/docs/queries) explains why the original search could match just one term. The revision requires all short-topic terms in a title or creator name and requests [only the metadata fields the app uses](https://support.datacite.org/docs/api-queries).

| Topic | Original query | Title or creator query |
| --- | ---: | ---: |
| solar energy | 0/6 | 6/6 |
| motor fault detection | 2/6 | 6/6 |
| battery degradation | 2/6 | 6/6 |
| ocean salinity | 1/6 | 6/6 |

The last two topics were additional checks after the first pair. A third approach that boosted the narrower clause while allowing the broad query did no better than the original on this sample. These counts measure literal title overlap on live results before the final tie-break change. A title can still describe the wrong subject, and separate versions can share a title. No human relevance labels were collected. Searching only titles and creator names may miss records described mainly in abstracts. A separate local check of the revised adapter returned 12 live records each for ocean salinity and battery degradation, with six distinct DOIs in each displayed set. Repeating each search returned cached records with their original retrieval time.

### Coverage and recovery

The [Android 15 transport log](https://github.com/VonSchugel/pappap/actions/runs/51558850469/job/159348755877) on `12e4ecb` recorded the emulator's mobile connection coming up at 09:51:56 UTC, three seconds after the harness disabled mobile data. The offline precondition and the cached forecast check both correctly failed. The other 29 checks passed. [The next revision](https://github.com/VonSchugel/pappap/commit/5d9e0e36900ec484cc163c1aeca14fa3b860aa15) changed only the test script. It uses Android's [airplane mode command](https://android.googlesource.com/platform/packages/modules/Connectivity/+/refs/heads/main/service/src/com/android/server/ConnectivityService.java), unregisters the virtual modem and stops if Android still reports a default network.

[Android 15](https://github.com/VonSchugel/pappap/actions/runs/51560522340/job/159354348464) then passed all 31 checks, including offline refresh and a saved research result visible without the keyboard in the [screenshots](https://github.com/VonSchugel/pappap/actions/runs/51560522340/artifacts/17757757212). The [Android 8 job](https://github.com/VonSchugel/pappap/actions/runs/51560522340/job/159354348259) passed 30 checks and missed the **Focus writing** button in the section-resume scenario. The next revision changed only the test. It invokes the existing **All sections** control and waits for the navigation bar and **Focus writing** to return. This removes the timing risk from also dispatching a system Back event. A separate test continues to tap **All sections** directly.

In the [live provider probe](https://github.com/VonSchugel/pappap/actions/runs/51558850469/job/159348755892), DataCite returned 12 DOI records and Crossref timed out. The [preceding probe](https://github.com/VonSchugel/pappap/actions/runs/51483073840/job/159100164569) saw the reverse. A successful probe job means the adapters finished reporting their observations. A registry can still be unavailable. Open-Meteo weather and marine each returned 24 dated readings. The DGM marine bulletin matched, but the general bulletin did not list Mohammedia. SHOM returned four station extrema. The news and events probes found four GitHub records, 17 Hacker News discussions and nine Devpost listings before eligibility checks.

The [first follow-up](https://github.com/VonSchugel/pappap/actions/runs/51481939336) passed all 31 Android 15 checks. Android 8 missed the navigation bar as the keyboard closed. After explicitly hiding the keyboard and waiting for the navigation control, [Android 8 passed](https://github.com/VonSchugel/pappap/actions/runs/51483073840/job/159100165306). The corresponding [Android 15 job](https://github.com/VonSchugel/pappap/actions/runs/51483073840/job/159100165013) passed 30 checks and timed out waiting for an offline refresh error. The app now checks for an active network before a direct weather request, reports offline status immediately and keeps the previous reading. Each ADB call on the Linux runner has a time limit to prevent a disconnected device from stalling the entire suite.

### Earlier runs

The [interrupted Android 15 run](https://github.com/VonSchugel/pappap/actions/runs/51476674142/job/159078960488) stopped making progress after ADB returned exit 255 during the offline restart check. GitHub cancelled the job at the 45-minute limit. The follow-up changed emulator memory and graphics settings and bounded the individual device commands. The logs do not isolate the original cause.

The [first run](https://github.com/VonSchugel/pappap/actions/runs/51418045319) built both APKs. Android 8 passed all 31 checks. Android 15 failed to find the saved-reference confirmation and its emulator then stopped during an agenda check. The next revision added a keyboard Done action, verified the database write and the disabled confirmation button, and moved the moon clear of the lighthouse.

The [second run](https://github.com/VonSchugel/pappap/actions/runs/51474925176) used commit `e41c252`. All 41 server tests passed on Python 3.12. The n8n clock published a Tech Brief while the Android app was closed. Android test compilation failed because the new keyboard action was chained to a method that returns Unit. The follow-up commit split the two actions. [Server log](https://github.com/VonSchugel/pappap/actions/runs/51474925176/job/159073095391)

| Live check | Observation |
| --- | --- |
| Crossref and DataCite | Each returned 12 DOI records for a solar energy query. Counts measure parsing and reachability. They do not measure scientific relevance. |
| Open-Meteo | The first weather request returned HTTP 429. In the second run, weather and marine each returned 24 dated hourly readings. |
| DGM and SHOM | The marine area and date matched, and the harbor table provided four extrema. The general bulletin did not list Mohammedia, leaving general warning coverage unverified. |
| Tech Brief and events | Four GitHub records, 18 Hacker News items with discussion links and nine Devpost listings before eligibility filtering. |

[Live provider log](https://github.com/VonSchugel/pappap/actions/runs/51474925176/job/159073095807)

Additional in-memory checks used controlled registry and forecast responses. Two rate-limited weather refreshes left the original report unchanged. Arabic and French data requests selected DataCite, an English control topic selected Crossref, and a repeat combined search reused the cached Crossref result. None changed the stored preferences or publications. A sequence of 150 topics retained the latest 64 batches. A burst of 128 two-registry searches limited active calls to one per provider, returning explicit busy statuses to other calls. These checks used a Windows in-memory event loop because local loopback sockets were unavailable. The cloud tests used the standard event loop.

## Version 0.3.1 · 26 November 2026

All 23 Android instrumentation checks passed on each of two emulators, Android 8 (API 26) and Android 15 (API 35). All 29 server tests passed. Both APK signatures verified, and the preview launched alongside the standard app. The n8n clock published a Tech Brief with the Android client closed. [Final build and artifacts](https://github.com/VonSchugel/pappap/actions/runs/45808976958) · [Initial run with failing regressions](https://github.com/VonSchugel/pappap/actions/runs/45745673175)

| Area | What the tests exercised |
| --- | --- |
| Journal and unfinished work | With both network transports off, reopen a draft after a force-stop, switch between focused and full-entry editing, and resume a previous date’s session. Rapid edits across two dates stayed with their entries. An essay-only date appeared in archive search. Markdown retained a multiline passage and its follow-up reading link. |
| Agenda and notifications | Pause a recurrence in Schedule and see the change in Today. Repeated delivery produced one notification record. Deadlines with a known time use the configured zone. An incomplete deadline cannot schedule an alarm. A malformed reminder from an earlier version leaves the other alarms and agenda usable. |
| Reading and sync | Reopen a filtered edition at its previous reading position after a process restart. Recover from a rejected server token without losing a pending settings change or cached edition. Coverage of one release merged with its Hacker News discussion, distinct versions stayed separate, and publishing continued when X was unavailable. |
| Publication under load | Sixteen workers made 768 generation attempts for 12 date/report pairs. Each pair ran once and all 12 results survived a database reopen. A slow worker whose lease expired returned the winning publication. Across 1,095 scheduler ticks in 2026, a Monday/Friday schedule published exactly 104 editions. |

The Android and server deadline checks agree on both sides of Morocco’s September clock change. A previous test incorrectly expected 23:30 UTC on November 26 to fall on November 27 in Casablanca. The corrected expectation is November 26 at 23:30. [IANA time-zone rules for Africa](https://data.iana.org/time-zones/tzdb/africa)

### Live integration results for November 26

| Source | Observed result |
| --- | --- |
| Open-Meteo Weather and Marine | 24 hourly temperature readings and 24 offshore swell-height readings for the requested date. |
| SHOM | Four dated high or low tide predictions at the Mohammedia harbor station. A separate Chromium fixture verified that independently delayed rows and UTC labels are read before parsing. These are harbor predictions, and exposure inside the rocks remains unverified. |
| GitHub and Hacker News | Four GitHub project or release records and 20 Hacker News discoveries with discussion links. |
| Devpost | Nine discovery listings before Morocco eligibility checks. |
| DGM weather and marine notices | Both bulletins responded. Neither listed Mohammedia. Local warning coverage remained unknown. |
| X and beach-specific evidence | Live X access was unconfigured. The outage path was exercised with other sources active. No current Mannesmann water-quality sample or beach-specific closure status was verified. |

[Android 8 log](https://github.com/VonSchugel/pappap/actions/runs/45808976958/job/139871532108) · [Android 15 log](https://github.com/VonSchugel/pappap/actions/runs/45808976958/job/139871531670) · [Server and n8n log](https://github.com/VonSchugel/pappap/actions/runs/45808976958/job/139871532000) · [Live source log](https://github.com/VonSchugel/pappap/actions/runs/45808976958/job/139871531881)

## Version 0.3 · 26 November 2026

The signed debug and side-by-side preview APKs installed on an Android 15 emulator. All 13 Android checks and 17 server tests passed. The n8n clock published one Tech Brief while no Android client was running.

The emulator reopened an offline journal draft after a force-stop and edited the same draft in focused and full-entry views. It completed a session on an earlier date and verified that the current date stayed open. It expanded schedule controls and hourly weather, and restored the Robotics edition at the end of its article after tab switching, activity recreation and a force-stop. The screenshot archive includes all four tabs, focused writing, and Today in dark mode at 150% system font size.

[Verified run and downloads](https://github.com/VonSchugel/pappap/actions/runs/45743045946) · [Screen previews](https://github.com/VonSchugel/pappap/actions/runs/45743045946/artifacts/15082242069)

## Reusable activities · 25 November 2026

Version 0.2 passed seven Android 15 instrumentation checks and 17 backend tests. With networking disabled, the emulator created a project from the template picker, selected its repeat days, typed measurements and force-stopped the app. After restart it recovered the measurements. A dated session retained its original prompts after the activity was renamed and paused. Completing the older session removed it from unfinished work and left the other date open. Its Markdown export contained the original measurements.

The backend accepted custom prompts and weekdays, rejected invalid definitions, and published according to the local weekday across a UTC date boundary. The n8n clock also published a Tech Brief without an Android client. Both APK signatures passed verification. The separate preview installed and launched alongside the standard app.

[Build, device checks and downloadable APKs](https://github.com/VonSchugel/pappap/actions/runs/45680148466)

## Executed on 22 November 2026

All 16 server and in-memory FastAPI tests passed. The checks cover authenticated requests, rejected invalid settings, timezone rollover, changing and pausing a schedule, concurrent and repeated generation, failure recovery, two versions of one project staying distinct, canonical-link merging, X outage, expiry and location matching of coastal evidence, closure precedence, tide timezone conversion and explicit Morocco eligibility.

The debug APK installed on an Android 15 (API 35) x86_64 emulator. The four instrumentation checks passed. The first wrote through the Compose journal with both network transports disabled. The test harness then force-stopped the app and the second check read the same draft in a new process. The third edited and paused a schedule, delivered the same reminder twice and found one notification and one delivery record. The fourth imported all 28 Markdown prompts. [Android build and device test log](https://github.com/VonSchugel/pappap/actions/runs/45026454196/job/137220437735)

A separate CI check ran FastAPI, imported the supplied workflow into a fresh n8n instance, configured an ephemeral header credential and published the workflow. The clock trigger generated a dated Tech Brief while no Android client was running. The test disabled external news sources to isolate the scheduled publication. [n8n integration test](https://github.com/VonSchugel/pappap/actions/runs/45026764015/job/137221380511)

The following public endpoints or rendered records were fetched for this build. Their responses were replayed through the production parsing functions. This verifies source reachability and parsing at the time of the check. Continuous operation requires a running deployment.

| Integration | Observed result |
| --- | --- |
| Open-Meteo weather | 24 hourly rows for Mohammedia, including requested planning variables and day bounds. |
| Open-Meteo Marine | Regional swell height, period, direction and sea-surface temperature. The returned grid point was offshore. |
| DGM general vigilance | A dated provincial bulletin matched Mohammadia, the spelling used by the feed. |
| DGM marine vigilance | A dated bulletin matched the Mohammedia–Cap Mazagan coastal stretch. |
| SHOM Mohammedia | The rendered harbor table supplied 27 high/low events over seven days and an explicit UTC offset. The parser produced the phase during the selected window. |
| GitHub Releases | Two LeRobot release records parsed. The llama.cpp release endpoint also returned a dated release with assets. |
| Hacker News | Live top and Show HN IDs and 11 linked item records were retrieved. A filtered edition retained three stories with X disconnected. |
| Devpost | Nine discovery listings retrieved. A reviewed remote event qualified using its organizer rules. |
| X | No bearer credential or followed account configured in this build. Missing-access and source-failure cases passed. |
| Water quality and closures | No current dated Mannesmann sample or automatic beach-closure feed verified. Reviewed-record ingestion and closure priority tested with fixtures. |

Continuous publication on your own host starts after configuring its credential and activating the workflow. The tests used disposable credentials and an emulator. The phone app opens its demo and journal immediately.


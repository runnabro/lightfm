![LightFM tuner screenshot](media/lightfm-tuning.png)

# LightFM

An FM radio for the Light Phone III. Tune stations with the hardware dimmer, set local stations with six memory presets.

## License

LightFM's original source code is licensed under the Apache License, Version 2.0.
See [LICENSE](LICENSE) and [NOTICE](NOTICE). This license does not grant rights to
third-party SDKs, station streams, or third-party data and other content; see
[Data sources](#data-sources-three-layers-joined-by-call-sign) for the bundled station data.

A tool can't be built standalone — the SDK's Gradle plugin generates the manifest and
enforces its API allowlist. Sources live here and are copied into a clone of
[`lightphone/light-sdk`](https://github.com/lightphone/light-sdk)'s `tool/` module to build
(same pattern as L-Message).

## Releasing (Light library)

Feature PRs do **not** bump `versionName` / `versionCode`. Light's library preflight still requires a unique `versionCode` and a tag whose name matches `versionName`.

When you are ready to submit:

1. Run **Actions → Prepare release → Run workflow** (`patch` / `minor` / `major`). That opens a PR which only updates `tool/lighttool.toml`.
2. Merge the PR.
3. Create a GitHub Release tagged `vX.Y.Z` matching that `versionName`.

Locally: `./scripts/prepare-release.sh --bump patch --write`. CI still fails a `v*` tag whose toml does not match, or whose `versionCode` is not above prior tags.

## Layout

- `tool/src/main/kotlin/com/lightfm/radio/` — the Kotlin/Compose tool (one screen).
- `tool/src/test/kotlin/` — JVM unit tests for the region map, HTTPS upgrades, and overlay TSV loader.
  PRs run them via `.github/workflows/unit-tests.yml` (`cd unit-tests && gradle test`). They do **not**
  need a light-sdk clone; `:tool:test` inside the SDK still works after `install-into-sdk.sh`.
- `tool/lighttool.toml` — the tool manifest (`INTERNET` permission + the `detached-audio` capability).
- `install-into-sdk.sh` — copies LightFM into an SDK clone's `:tool` module. It replaces
  `com/lightfm/radio`, removes the stock `com/thelightphone/sample` screens (duplicate
  `@InitialScreen`), overlays bundled assets, overwrites `tool/lighttool.toml`, and applies the
  documented HLS dependency patch below.

## Build & run

Prereqs (one-time):

- A clone of `lightphone/light-sdk` at **v0.4.7** (ICY titles need ≥ 0.4.5). Default path is
  `./.context/light-sdk`, or pass a path. `scripts/build-in-sdk.sh` clones tag `v0.4.7` when that
  directory is missing (`LIGHT_SDK_TAG` overrides).
- JDK 17 + Android SDK (platform 36). The SDK's `./gradlew` wrapper handles Gradle 9.
- A GitHub Packages PAT with `read:packages` in the SDK clone's `local.properties`:
  ```
  gpr.user=<github-username>
  gpr.key=ghp_<token>
  ```
  (the SDK pulls `light-keyboard` from GitHub Packages.)

The SDK's `:tool` module already applies the serialization + KSP plugins and depends on
`:sdk:client`, so Ktor / kotlinx-serialization / DataStore / Media3 come transitively. HLS playback
needs one additional Media3 module, which the installer adds to the local SDK clone's
`tool/build.gradle.kts`.

> **SDK patch — HLS:** the SDK's media3 setup omits the HLS module, so any `.m3u8` stream (many radio streams,
>    incl. ~170 of the bundled ones) crashes ExoPlayer with `ClassNotFoundException`. It adds
>    `androidx.media3:media3-exoplayer-hls` (matching the SDK's media3 version) to `tool/build.gradle.kts`
>    (marker `// LightFM-hls`). The app also guards at runtime, treating DASH/SmoothStreaming/`.pls`/`.m3u`
>    URLs as "no stream" (static) rather than crashing.
>
> Screen-off playback is no longer a patch — it's the SDK's supported **`detached-audio`** capability
> (`capabilities = ["detached-audio"]` in lighttool.toml + a `LightAudioPlayback.Detached` player), which
> runs a foreground `MediaSessionService`. The old `WAKE_LOCK`/wake-mode hack was removed when we bumped the
> SDK to the version that added detached audio.
>
> Re-running the installer is safe (the patch no-ops if already present).

Emulator — temporarily set `serverPackage = "com.thelightphone.sdk.emulator"` in `lighttool.toml`, then:

```sh
./install-into-sdk.sh ~/path/to/light-sdk
cd ~/path/to/light-sdk && ./gradlew :tool:installDebug -DlightSdk.allowAltServerPackage=true
# open "LightFM" in the LightOS emulator (Settings → Allowed Tools → "Built with SDK")
adb logcat | grep -iE "LightFM|ExoPlayer|Media"
```

Real Light Phone III — `lighttool.toml` ships with `serverPackage = "com.lightos"`:

```sh
adb devices        # confirm the LP3 is attached
./install-into-sdk.sh ~/path/to/light-sdk
cd ~/path/to/light-sdk && ./gradlew :tool:installDebug
```

## Controls

- **Dial = the real FM band for that country.** In the US (and CA/MX) that is **88.1–107.9 / 0.2 MHz**;
  in ITU Region 1 (GB, IE, DE, FR, NL, AU, …) **87.5–108.0 / 0.1 MHz**; in Japan **76.0–95.0 / 0.1 MHz**.
  Licensed stations sit at their **true frequency** (bundled FCC/Ofcom/2RN tables in US/GB/IE; Radio Browser
  elsewhere) — e.g. 94.9 = Wild 94.9, 106.1 = KMEL, 88.5 = KQED. Big
  commercial + public/college stations play (● LIVE); a station with no known stream shows its call
  sign and plays **static** ("no stream"); empty frequencies are static too. Stations we can't stream
  are **dimmed** on the dial so the ones that actually play stand out at a glance. Turn the dimmer wheel
  (317/318) or swipe to browse; tapping a channel (or pressing the wheel, 319) plays it. It starts
  **stopped** and stopping fully ends the stream (no data use when you're not listening). The
  **header** (centered, L-Message two-line style) shows the tuned **frequency** big on top and
  **station name** below — flipping as you scroll. Tap it to change location; the city is in the ⋯
  sheet. The live ICY title marquees in the bottom bar, not the header.
- **Play / stop:** a permanent **bottom bar** shows the current status on the left and a play/stop
  button on the right (also the wheel press, 319) that starts or fully stops the stream — so it isn't
  streaming when you're not listening.
- **Volume:** LightFM has no separate media-volume control. The device's hardware volume keys adjust
  ringer volume, not LightFM playback.
- **⋯ (top-right) → options half-sheet:** *Snap to stations* (Light UI toggle, persisted) — a **fling/
  swipe** settles on the nearest station that actually streams, skipping call-sign-only/static channels;
  the **wheel** always steps channel-by-channel (through the empties) so you can glide to any frequency; the first
  detent of a turn is ignored so light bumps don't scroll, then each further detent moves one channel; *Wheel
  tunes the dial* (persisted, on by default) — turn it off and the dimmer wheel's turns fall back to
  LightOS (screen brightness) instead of tuning (the wheel *press* still plays/stops); plus *Set
  location* (shows your current city).
- **Tap the title (location)** → embedded SDK keyboard with **live city/ZIP autocomplete**;
  tap a match or press search to retune that market. City search is worldwide (the Light Phone geocoder
  returns an ISO `country_code` that selects the FM grid). ZIP/postcode search remains **US-only**;
  elsewhere pick a city (e.g. **London, England, United Kingdom**, **Dublin, Leinster, Ireland**,
  **Berlin, Berlin, Germany**).
- **Presets (horizontally-scrolling row of filled tiles)** — L-Message-avatar-style tiles with a subtle
  dark-gray fill, landscape, ~3.5 show at once (the 4th is cropped as the scroll affordance); the playing
  one brightens to white. Tap a saved preset to play it: if that station is on this location's
  dial the needle jumps to it; if it isn't (a London save while you're in SF) the city and scale
  stay put;
  **hold** any slot to save the tuned station into it; **keep holding** (a *"Keep holding to remove."*
  hint appears) to clear it. Starts with 6 blank slots; once all are filled a plain **"+"** (no
  background) appends the tuned station as a new slot (grows past 6). Persisted (DataStore).

## Data sources (three layers, joined by call sign)

1. **Dial — FCC** FM facility database (public domain). Bundled `tool/src/main/assets/fcc_fm.csv`
   (~14.4k licensed US FM + LPFM: `call,freq,lat,lon`). Runtime keeps stations within ~90 km, one per
   channel (nearest wins) → the real frequencies + call signs. Bundled `fcc_am.csv` is the same
   shape for licensed US AM (`call,kHz,lat,lon`; 540–1700 / 10 kHz), nearest licensee per channel
   within 90 km. Hours-of-operation rows are collapsed; CA/MX notifications are not bundled.
2. **Commercial streams — `iheart_streams.txt`** (`CALL\turl\tname`, ~3k entries). Resolved offline
   from broadcaster catalogs; covers the big brands (Wild 94.9, KMEL, KOIT, Live 105, KBLX, 99.7 NOW,
   KFOX…) as their own public HTTPS simulcast URLs (revma/StreamTheWorld/Amperwave). Preferred stream
   when present; shows the brand name. AM-branded rows are keyed `CALL-AM` and match the **AM**
   grid only (`amBrandingWrongForFm` still blocks AM titles from stealing FM ticks). Dual AM+FM
   titles keep the unsuffixed key so a named FM frequency can still match.
2b. **Public radio — `npr_streams.txt`** (`CALL\turl\tname`), resolved offline from NPR's Station
   Finder API (`station.api.npr.org/v3`, enumerate orgIds). All HTTPS, exact call-sign match. FM
   stays `CALL`; `brand.band == "AM"` is keyed `CALL-AM` so it cannot collide with an FM call.
2c. **radio.garden — `radiogarden_streams.txt`** (~1.2k net-new), the **local/community long tail**
   (LPFM, college, ethnic, small-market) our commercial + public-flagship sources miss — e.g. KPOO,
   KALX, KPFA, KDFC. Built offline from radio.garden's place/channel API (`radio.garden/api/ara/…`),
   keeping titles with an FM freq + FCC call sign and resolving each `listen/{id}` 302 to the station's
   **own** direct HTTPS stream (streamguys/berkeley.edu/…). Lowest precedence.
   When several layers list the same call sign (common when AM and FM share letters, or iHeart and
   Audacy disagree), LightFM scores candidates for the FCC **FM MHz or AM kHz** (band in the title,
   direct stream URLs over playlist masters) instead of letting the last catalog win blindly. Manual
   pins still override everything when they fit that band.
2d. **Simulcasts — `simulcast_streams.txt`**. K-Love / Air1 / Family Radio / AFR
   (Talk vs Hybrid) / Relevant Radio (owned-and-operated rows only — affiliates like Mater Dei
   mix other nets) / Bott full-power FM call signs (Wikipedia station lists,
   matched to the FCC table) share each network's public HTTPS mount; commercial **sisters** copy
   a stream we already have when a catalog title names two FM frequencies that include the parent
   (Que Buena 98.9/99.1 → `KSQL`, Latino Mix 105.7/100.7 → `KVVZ`) and Wikipedia describes that
   sister as the same brand — so we do not park iHeart "The Eagle" on a same-channel LPFM;
   **boosters** copy when Wikipedia lists both calls on one dual-station infobox with exactly
   one shared brand (HTML line breaks count as separate brands) or one shared format token, or a
   last-letter sibling redirects there. Stations with their own programming (`KPFB` 89.3
   Berkeley City Council) stay on a manual pin, not a parent copy.
   Only calls missing from the other US catalogs are written. Translator and HD rows are skipped.
   AM sisters and wiki AM network rows copy only onto AM kHz as `CALL-AM` when `fcc_am.csv` is
   present — never onto FM (Family Radio's SF flagship is AM 610; 106.9 `KFRC` is KCBS news and
   must not get the Family Radio mount). Regen: `python3 scripts/generate_us_simulcast.py`.
2e. **Manual pins — `manual_streams.txt`** (`CALL\turl\tname`), hand-verified stream URLs merged at the
   **top** precedence — always win. For the long-tail LPFMs in no directory: find the station's own
   HTTPS stream (its site's player / a directory) and add a row. E.g. `KEXC` (SF 92.7 = a KEXP Bay Area
   relay) → `https://kexp.streamguys1.com/kexp160.aac`.
2f. **AM call remaps — `am_call_remaps.txt`** (`former\tcurrent\tkHz`). Facility call changes
   (KGO→KSFO 810, KFMB→KGB 760, WMAL→WSBN 630). Catalog lookup and Radio Browser complete-token
   match also try the former call **on that kHz only**, so WEPN 1050 cannot take ESPN 880 / WHSQ.
   Does not leftover-pack empty AM ticks.
3. **Everything else — Radio Browser** (public domain), matched to FCC first by **call sign**, then by
   **exact frequency** (nearest RB station on that channel — catches stations RB lists under a brand
   name like "Wild 94.9" rather than a call sign). Still-unmatched channels show the call sign and play
   **static**.

LightFM bundles direct stream URLs from broadcaster and station sources; it does not host the audio.

### Regenerating the bundled data

- `fcc_fm.csv`: FCC FM Query text export (`https://transition.fcc.gov/fcc-bin/fmq?...&list=4`), keep
  `service ∈ {FM,FL}` + `status == LIC`, DMS→decimal, dedupe by facility id, strip `-FM/-LP` suffix.
- `fcc_am.csv`: FCC AM Query text export (`https://transition.fcc.gov/fcc-bin/amq?...&list=4`), keep
  `service == AM` + `status == LIC` + `country == US`, DMS→decimal, one row per facility id (ignore
  hours-of-operation; prefer unlimited then daytime). Strip `-AM` suffix. Regen:
  `python3 scripts/generate_fcc_am.py`. Empty or unrecognized dumps (checked-in snapshots in
  `scripts/testdata/`) abort without rewriting the catalog, so streamless license ticks stay
  explicit. At runtime an empty bundled table keeps the last painted US AM snapshot instead of
  collapsing to Radio Browser-only. Coverage audit: `scripts/us_am_coverage.txt` (also lists
  `am_call_remaps.txt` and counts FCC calls covered only via a former catalog key).
- `ca_am.txt`: ISED broadcasting database `amstatio.dbf` ([baserad.zip](https://www.ic.gc.ca/engineering/BC_DBF_FILES/baserad.zip)), keep Canadian-province `BANNER == O` (operating), DDMMSS→decimal, skip 530 kHz and carrier-current. Regen: `python3 scripts/generate_ca_am.py`. Audit: `scripts/ca_am_coverage.txt`.
- `ofcom_am.txt`: Ofcom TxParams MF (kHz + lat/long). Same 90 km nearest-transmitter logic as `ofcom_fm.txt`. Regen: `python3 scripts/generate_ofcom_am.py`. Audit: `scripts/gb_am_coverage.txt`.
- `jp_am.txt`: MIC 無線局等情報検索 (特定地上基幹放送局 / 中波放送), JO* calls geocoded via GSI. Regen: `python3 scripts/generate_jp_am.py`. Audit: `scripts/jp_am_coverage.txt`.
- `au_am.txt`: ACMA MF AM stations book (frequency order). National / commercial / community with a call; skip HPON. Regen: `python3 scripts/generate_au_am.py --text /path/to/mf-am-frequency-order.txt`. Audit: `scripts/au_am_coverage.txt`.
- `npr_streams.txt`: enumerate `https://station.api.npr.org/v3/stations/{orgId}` (orgId ~1..2300, no
  auth), keep `brand.band == "FM"` as `CALL` and `brand.band == "AM"` as `CALL-AM`, take `brand.call`
  + `brand.name` + a `streamsV2[].urls[].href` (prefer a direct mp3/aac over a `.pls`), dedupe by
  stream key. Regen: `python3 scripts/regenerate_npr_streams.py` (or `--am-only` to add AM rows
  without rewriting FM).
- `simulcast_streams.txt`: Wikipedia `List of K-Love stations`, `List of Air1 stations`,
  `Family Radio`, `American Family Radio`, `Relevant Radio`, and `Bott Radio Network` (skip
  translators, HD, and AM). Keep calls whose FCC frequency matches. EMF uses
  `maestro.emfcdn.com`; Family Radio east/west `ais-sa3` AAC; AFR Talk vs Hybrid MP3;
  Relevant StreamTheWorld; Bott Live365. Then copy dual-frequency brand titles from the other
  US catalogs onto the uncovered sister call within ~160 km when the parent frequency is in
  the title and Wikipedia agrees it is that brand. AM kHz named in a title copy only onto
  `fcc_am.csv` as `CALL-AM`, never onto FM. Then copy Wikipedia dual-infobox siblings
  that share one branding (and last-letter pages that redirect to a covered parent within
  ~40 km). An AM donor is not copied onto remaining FM slots. Does not overwrite existing rows.
- `radiogarden_streams.txt`: fetch `radio.garden/api/ara/content/places` (filter country=US, ~2.1k
  places), then `…/page/{id}/channels` for each; keep `page.title`s with an FM freq + an FCC call sign
  not already covered; resolve each `…/listen/{cid}/channel.mp3` (follow the 302) to the direct HTTPS
  stream. Needs a browser `User-Agent` + `Referer: https://radio.garden/`. ~2.1k + ~1.5k requests → ~1.2k.

### United Kingdom (GB)

LightFM treats **GB** as a second full market alongside the US:

1. **Dial — Ofcom** VHF TxParams (`ofcom_fm.txt`) and MF TxParams (`ofcom_am.txt`), from [Ofcom tech parameters](https://www.ofcom.org.uk/tv-radio-and-on-demand/coverage-and-transmitters/radio-tech-parameters) (Open Government Licence). Same 90 km nearest-transmitter logic as FCC. AM does not leftover-pack empty ticks.
2. **Streams — `bauer_uk_streams.txt`** (Bauer/Rayo), **`global_uk_streams.txt`** (Global Player), **`bbc_uk_streams.txt`** (BBC nationals), and **`community_uk_streams.{pinned,generated}.txt`** (community / indie — pinned rows are never overwritten by regen; generated is filled from Ofcom + Radio Browser). Keys are **brand names** (`HEART`, `CLASSICFM`, `RESONANCEFM`), not call signs.
3. **Radio Browser** (`countrycode=GB`) fills BBC locals, community stations, and gaps. City search now passes **`country_code`** from the Light Phone geocoder (`GB`, not only `US`).

Regenerate UK bundles:

```sh
python3 scripts/regenerate_uk_assets.py   # Ofcom VHF + Bauer + Global + community (RB) + audit
# or: python3 scripts/regenerate_uk_assets.py --ofcom /path/to/txparamsvhf.csv
python3 scripts/regenerate_uk_assets.py --community-only   # refresh generated community + audit only
python3 scripts/generate_ofcom_am.py      # Ofcom MF → ofcom_am.txt
```

After community regen, review `scripts/uk_community_coverage.txt` for ambiguous / still-offline services and add fixes to `community_uk_streams.pinned.txt` when needed.

**UK assumptions (explicit):**

- The UI dial follows a **region map**, not a per-country pack: US/CA/MX (and US territories) stay **88.1–107.9 / 0.2 MHz**; **GB**, **IE**, and every other ISO2 default to ITU Region 1 **87.5–108.0 / 0.1 MHz**; **JP** is **76.0–95.0 / 0.1 MHz**. The header shows each station’s **licensed MHz** when known.
- One **national simulcast** per brand when Ofcom lists many transmitters (e.g. regional **Heart** → Heart UK stream unless Radio Browser matches a closer local stream on that frequency).
- **BBC** nationals use bundled `bbc_uk_streams.txt` (public HLS/Akamai simulcast URLs); regional BBC and gaps still use Radio Browser.
- **ZIP/postcode** search remains US-only; other countries pick a **city** from autocomplete.
- Other countries use **Radio Browser** on that region grid (no bundled license table unless you add an overlay): stations with a parseable FM frequency in the name get true channels; remaining streamable stations fill empty slots by distance. HTTP Icecast on known CDNs is upgraded to HTTPS. AM Radio Browser also upgrades HTTP Icecast on MW CDNs (leanstream, musicradio, SecureNet, streamon) and keeps HTTP-only Icecast (no TLS) for AM attach only — still no leftover pack onto empty kHz.

### Overlays (optional)

US, GB, and IE are **overlays** on the generic path: a transmitter TSV/CSV plus `KEY\url\tname` stream pins. A later market does not need `buildDialXx` — drop in `{cc}_fm.txt` (name/freq MHz/lat/lon) and/or `{cc}_am.txt` (name/freq kHz/lat/lon) plus `{cc}_streams.{pinned,generated}.txt` using the same formats as Ofcom/IE. Sparse-but-correct is enough; do not clone the US/UK/IE catalogs country by country.

AM reuses that overlay + Radio Browser fill, with two differences: Radio Browser only lands on a tick when the title parses to a region-valid AM kHz, and leftover stream packing (`fillEmptySlots`) is FM-only. Empty AM carriers stay empty/static — packing internet streams onto real kHz recreates the wrong-station-on-real-channel bug. HTTPS-first AM attach still uses HTTP Icecast when the host is a known MW CDN (upgrade to HTTPS) or an HTTP-only Icecast allowlist. US AM licensees come from bundled `fcc_am.csv`; GB from Ofcom MF (`ofcom_am.txt`, else `gb_am.txt`); Canada / Japan / Australia from ISED / MIC / ACMA (`ca_am.txt`, `jp_am.txt`, `au_am.txt` on the generic `{cc}_am.txt` path). Do not clone US stream catalogs onto CA/GB/JP/AU AM. BBC/RTÉ extra Radio Browser name queries still run on AM.

### Canada (CA)

Sparse AM overlay only — no bundled FM table and no US-style stream catalog:

1. **Dial — ISED / CRTC-style AM** (`ca_am.txt`). Operating medium-wave licenses from ISED `amstatio.dbf`, nearest transmitter per 10 kHz channel within 90 km (ITU Region 2: 540–1700).
2. **Streams** — Radio Browser (`countrycode=CA`) attaches when the title parses onto a licensed kHz. Empty AM ticks stay empty/static.

### Japan (JP)

Sparse AM overlay only — no bundled FM table and no US-style stream catalog:

1. **Dial — MIC AM** (`jp_am.txt`). Licensed 特定地上基幹放送局 / 中波放送 with a JO* call, nearest transmitter per 9 kHz channel within 90 km (ITU Region 3: 531–1602). Relays published without a call stay off the table.
2. **Streams** — Radio Browser (`countrycode=JP`) attaches when the title parses onto a licensed kHz. Empty AM ticks stay empty/static.

### Australia (AU)

Sparse AM overlay only — no bundled FM table and no US-style stream catalog:

1. **Dial — ACMA MF AM** (`au_am.txt`). National / commercial / community transmitters from the stations book, nearest transmitter per 9 kHz channel within 90 km (ITU Region 3: 531–1602). HPON and call-less rows are omitted.
2. **Streams** — Radio Browser (`countrycode=AU`) attaches when the title parses onto a licensed kHz. Empty AM ticks stay empty/static.

### Ireland (IE)

LightFM treats **IE** as a full market alongside the US and UK:

1. **Dial — 2RN / licensed FM** (`ie_fm.txt`). National RTÉ frequencies from [2RN’s FM table](https://2rn.ie/wp-content/uploads/2023/11/2RN_FM_table_Nov_2023_web.pdf) plus Dublin locals and independents at transmitter or city coordinates. Same 90 km nearest-transmitter logic as Ofcom/FCC.
2. **Streams — `rte_ie_streams.txt`** (RTÉ’s published HTTPS manifests), **`ie_streams.pinned.txt`** (Bauer/audioxi, Onic, and other hand-checked HTTPS), and **`ie_streams.generated.txt`** (Radio Browser fills for local brands).
3. **Radio Browser** (`countrycode=IE`) fills community stations and gaps. HTTP `icecast.rte.ie` / `audioxi.com` URLs are upgraded to HTTPS like BBC.

Regenerate Ireland bundles:

```sh
python3 scripts/regenerate_ie_assets.py
```

Pinned rows in `ie_streams.pinned.txt` are never overwritten. Review `scripts/ie_coverage.txt` for remaining offline services.

## Notes / gotchas

- **Privacy:** When LightFM needs an initial location, it uses IP geolocation via `ipwho.is`, with
  `ipapi.co` as a fallback; those services receive the device's network IP address. City searches
  send the typed city name to Light Phone Cloud's geocoding endpoint, while five-digit ZIP searches
  go to Zippopotam.us. Radio Browser receives the selected country/state to find stations. Playing
  a station connects directly to that station's stream host, which can observe the device's IP and
  stream request.
  LightFM saves the chosen location and station cache locally in the app's DataStore. Avoid entering
  location details you do not want sent to these providers; their own privacy and retention policies
  apply.
- Location: the LP3 sandbox blocks device GPS, so stations are seeded via IP-geolocation over
  HTTPS (`ipwho.is`, then `ipapi.co`), mapped to Radio Browser's `state` filter. Manual entry
  is the fallback. Once you set a location by hand it's **remembered** (persisted to DataStore) and
  preferred over IP-geo on every relaunch — so a VPN or travel won't reset your market.
- **Offline:** the whole **dial builds offline** — the FCC table + all the stream URLs are bundled, so with
  a remembered/cached location the app shows the full local band (names, frequencies, which stations
  stream) with **no network** (Radio Browser + IP-geo are online-only bonuses). Empty channels even play
  their **static** loop offline (bundled `static.bin`). Only the live streams themselves need internet — a
  streamable station tapped offline just reports "Station unavailable." First-ever launch with no network
  *and* no prior location can't seed the dial (needs one online session or a hand-set location).
- **Screen-off / background audio: works, via the SDK's `detached-audio` capability.** `lighttool.toml`
  declares `capabilities = ["detached-audio"]`, and the player is created with `LightAudioPlayback.Detached`
  and `LightAudioUsage.Speech` (`HomeViewModel`). Speech (vs Music) is the SDK's audio-focus
  policy that **pauses for talk-to-text / other duckable interruptions and resumes after**, the same
  as the stock podcast tool. The SDK then injects a foreground `MediaSessionService` and grants the foreground-service
  permissions, so the stream keeps playing with the screen off / the tool backgrounded. Verified on the LP3:
  the media session stays `PLAYING` through screen-off (it died in seconds before). Two caveats: the tool
  loses focus on screen-off (LightOS shows its launcher) so audio continues from the detached service, not the
  screen; and under prolonged *deep* Doze (~30 min stationary) even the foreground service's network gets cut,
  so the stream would stall then. This landed in the official SDK as `feat: detached audio playback` — earlier
  we'd (correctly, at the time) documented it as impossible in the stock sandbox; the SDK bump changed that.
- Live streams report `durationMs == 0`, so there's no seek bar — status shows `● LIVE`
  with the play/stop control pinned on the right. When the station sends an ICY title
  (`StreamTitle`) it marquees in the gap between those two. Machine fields
  stuffed into the same string (`iTunesTrackId`, `StreamUrl`, Triton `song_spot`, …)
  are stripped first; a title that is only that junk is treated as missing. A
  sibling `artist=` / ID3 artist is kept and joined as `Artist - Track`.
  Lock/home stay the **station name** (`LightStreamDisplay.Off`): stock SDK
  would otherwise project raw `StreamTitle` onto now-playing, and a tool cannot
  sanitize that path. `player.streamMetadata` still feeds the in-app bar
  (SDK ≥ 0.4.5; build against **v0.4.7**). The player exposes no error/buffering flow, so a ~7s watchdog
  treats "still not playing" as a dead stream and auto-skips.
- Location search uses `LightEmbeddedLp3Keyboard` + `TextFieldKeyboardCallback` (SDK ≥ 0.2.14) so geocode
  suggestions update as you type; SEARCH / wheel-return pick the top match.

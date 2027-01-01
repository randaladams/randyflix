# RandyFlix — Handoff Notes

Last updated: 2026-12-19. This document covers where the project stands, why it is built the way it is, and how to pick it up on a new machine.

## 1. Current status

| Item | State |
|---|---|
| Code | In active use and development, on `main` at https://github.com/randaladams/randyflix |
| Build | GitHub Actions passes. Latest is build 48 (`0.1.48`), 2026-11-30. |
| APK | Published to the `latest` release: https://github.com/randaladams/randyflix/releases/download/latest/randyflix.apk |
| Phone app | Merged into `main` (2026-12-02): an Android phone build from the same code, plus remote access through Tailscale (§7, item 13). Published to `mobile-latest`: https://github.com/randaladams/randyflix/releases/download/mobile-latest/randyflix-mobile.apk. Installed and working on the phone, at home and away through Tailscale. |
| On the Firestick | Installed and in use. Testing is ongoing as features land; the crash recorder reports problems (§7, item 11). |
| Against the NAS shares | Working with `movies` and `tv`. Music is not tested yet: there's no music folder on the NAS. |

Each item in §7 says whether that feature has been tried on the Firestick.

## 2. What the app is

A sideloaded Fire TV app for browsing and playing my own movie and TV library, stored on a Raspberry Pi 3 that shares it over Samba. It's like Kodi, but trimmed down to only what this collection needs.

**Features in this version**
- **Top bar on every menu screen:** tabs for Home, Movies, TV Shows, Music, Live TV, Search, Movie Finder and Settings, plus a large clock. Back goes to the top bar first; Back on Home asks "Exit RandyFlix?".
- **Home screen:** Continue Watching (in-progress items plus the next episode of each show I'm watching), Live TV (favorites, My channels, Channel guide), Recently Added Movies, and Recently Updated Shows.
- **Movies:** an A–Z poster grid. Each movie page has fanart, poster, plot, rating, runtime, codec info, the subtitle list, Play/Resume, Start over, Bookmarks, Mark watched, and a link to its collection. Multi-disc movies play every disc in order.
- **TV:** season tabs and an episode list with thumbnails and progress bars. It opens on the next unwatched episode. Holding Select marks an episode or a whole season watched.
- **Player:** streams over SMB. Supports sidecar and embedded subtitles, audio-track choice, Left/Right for back 10 s / forward 30 s, resume saved every 10 s, and auto-play of the next episode (can be turned off). ☰ opens a side panel with bookmarks, captions, audio language, Picture size and IMDb info.
- **Live TV:** channels from `.m3u` playlists in the RandyFlix folder on the share, with a channel guide that shows a muted live preview, favorites, My channels, and Up/Down to change channel.
- **Music:** a Music tab with Artists, Albums, Genres, Songs, playlists and Now Playing. Music keeps playing while you browse, and the screen saver shows the album cover.
- **IMDb info:** ☰ on any movie or show shows the rating, credits and cast, plus a QR code that opens the IMDb page on a phone. The data comes from `imdb.json`, which a weekly job on the Pi builds.
- **Look and feel:** daily menu backgrounds, a screen saver slideshow, and optional key clicks.
- **Intro:** `res/raw/intro.mp4` (now a 4 s clip) plays once at startup. Any button skips it, and Settings can turn it off.
- **Crash recorder:** crashes are saved on the stick, copied to `crash-log.txt` in the RandyFlix folder on the next start, and the latest one is shown in Settings → About.
- **Settings:** a section list (About, Clock, Connection, Library, Live TV, Playback, Screen saver, Sound). Connection is guest access only, with no credentials.

## 3. Environment facts

| Thing | Value |
|---|---|
| Firestick | Fire OS 6.7.1.1 = Android 7.1, API 25. Sideloading allowed. |
| Media server | Raspberry Pi 3 running Samba, hostname `adamsnas`. Guest access. It also runs two weekly cron jobs (§4, decision 1). |
| Movies | Share `movies` (`\\adamsnas\MOVIES`) = `/media/storage` on the Pi. One folder per movie: `<Title (Year)>/`. |
| TV | Share `tv` = `/media/storage2` on the Pi. `<Show (Year)>/Season N/`. |
| Music | Optional share or folder set in Settings → Connection. None exists on the NAS yet. |
| RandyFlix folder | `movies/_randyflix` (`\\adamsnas\MOVIES\_randyflix`): `channels.m3u`, `catalog.m3u`, `backgrounds/`, `imdb.json`, `crash-log.txt`, `tools/` (the Pi scripts). The `_` keeps the library scan out of it. |
| Phones | Android. Hostnames like `adamsnas` don't resolve on a phone, so the phone app uses the Pi's Tailscale address (`100.x.y.z`), which works at home and away. |
| Metadata | tinyMediaManager v3 (last free version) writes Kodi `.nfo` files and local artwork. Coverage is partial: some titles have no `.nfo` or no subtitles, and file formats are mixed. |
| GitHub | `randaladams/randyflix`, **public**. Default branch `main`. |
| Dev PC (old) | Windows 11, no Android Studio. Git for Windows was installed at user scope with winget. |

## 4. Key decisions and why

1. **The app is self-contained, and the Pi only runs light weekly jobs.** Kodi works this way, and the Pi 3 is old. The app indexes the shares itself, and later scans are incremental (see 5). Since then the Pi has picked up two cron jobs from `pi/`, set up with `install.sh`. On Sundays at 3:00 AM, `imdb_update.py` builds `imdb.json`. On Sundays at 4:30 AM, `check_catalog.py` removes dead Live TV channels. Both only write files into the RandyFlix folder, so the app still works if they never run. There's still no Pi-side library indexer; add one only if scans become painfully slow.
2. **Native Android TV app in Kotlin, using Leanback for the UI and Media3/ExoPlayer for playback.** Leanback runs well on low-memory sticks with Fire OS 6 and fits the D-pad remote. ExoPlayer is the standard Android player.
3. **SMB access through `smbj` (SMB2/3) with BouncyCastle.** The player gets a custom `SmbDataSource` that keeps a 1 MB read-ahead buffer and reads in 64 KB chunks. 64 KB is the largest read every SMB2 dialect accepts.
4. **No online scraping in the app.** tinyMediaManager already writes `.nfo` files and artwork, so the app only reads local files. When there's no `.nfo`, it takes the title and year from the folder name, e.g. `Aliens (1986)`. If the `.nfo` holds online image URLs, those are used only when no local image exists.
5. **Incremental scanning based on folder modified times.** A movie folder, a show folder or a season folder whose modified time hasn't changed is reused from the saved index. Known gap: editing a file *inside* a folder doesn't always change the folder's time. Use **Full rescan** in Settings after a big tinyMediaManager re-scrape.
6. **Builds run on GitHub Actions, not locally.** No Android Studio is needed. Every push to `main` builds a release APK and replaces the `latest` release, which gives a stable download URL for the Downloader app. This depends on the repo staying **public**: private release assets can't be downloaded without signing in.
7. **One fixed signing key is committed to the repo** (`app/randyflix.keystore`, password `randyflix`). It lets each new build install over the old one, which keeps resume points and watched history. That's acceptable for a personal sideloaded app. The downside is that anyone could sign an "update", but they'd still need access to the stick to install it. **Never use this key for a store release.**
8. **minSdk is 22 and targetSdk is 34.** That covers Fire OS 5 and later. Java 17, with core library desugaring.
9. **The library index is a plain JSON file.** It lives at `filesDir/library.json` on the stick. Playback state (resume points, watched marks) is kept in SharedPreferences, keyed by the video's path. There's no Room or database library because it isn't needed at this size and means fewer dependencies.
10. **Artwork has a custom loader** with a memory cache and a disk cache of downscaled JPEGs. Glide and Coil were skipped because neither reads SMB without extra adapters.
11. **The intro is a bundled MP4.** It plays in ExoPlayer, which is already in the app, so it needs no extra library and stays in sync with its audio. `IntroActivity` is the app's launch screen, so the intro only plays on a fresh start. The current clip (build 46) is 4 s and about 230 KB. To replace it, drop in a new `intro.mp4` (H.264 + AAC, 720p or 1080p, 30 fps).
12. **Commit identity is `randaladams <randaladams@users.noreply.github.com>`**, set per repo so a personal email address doesn't appear in public history.
13. **The app connects as guest only.** The username, password and domain settings were removed (commit `8a2ee1e`). This keeps setup to a server name and share names, and no credentials are stored on the stick.
14. **The app records its own crashes.** Fire TV shows nothing when a sideloaded app crashes, so the app writes each crash (with the screen that was open and the app version) to the stick. On the next start it appends the crash to `crash-log.txt` on the share. That log is how crashes get reported and fixed. Build 48's TV show page fix came from it.
15. **IMDb data is prepared offline on the Pi, not looked up by the app.** This follows decision 4 (no online scraping in the app). `imdb_update.py` streams IMDb's free non-commercial datasets (personal use) and keeps only titles in the library. It matches titles by the `.nfo` IMDb ID, falling back to the folder's "Title (Year)". The app reads the resulting `imdb.json` and caches it. A QR code stands in for a web link, because the stick has no practical browser. Unmatched titles get a QR code to an IMDb search instead.
16. **Each tab screen manages its own focus and Back behavior.** The highlight must never get lost on a D-pad-only device. Several builds fixed "invisible focus" (see §7, items 9 and 11). Lesson learned: don't change a list from inside a focus listener while that list is being laid out. Post the change to run just after the layout pass instead, as the Music and Show screens now do.
17. **The phone app is a product flavor, not a separate fork.** `app/build.gradle.kts` has a `device` dimension with `tv` and `phone` flavors; code checks `BuildConfig.PHONE` through `Device.isPhone`. One codebase means TV fixes reach the phone for free. The phone build has its own package (`com.randyflix.mobile`), so both can sit on one Android device and it never replaces the TV app.
18. **The phone reuses the TV screens, sideways and scaled** rather than getting new layouts. `Device.wrap` sets the density so the phone's short side is 540dp, the same as a 1080p TV, so every screen fits as designed. Touch stands in for the remote: tap = Select, long-press = ☰ (it focuses the touched item and sends a Menu key, so all the existing ☰ menus work unchanged), ☰ buttons where a menu is about the whole screen, swipe up/down to change channel. The screen saver is off on the phone.
19. **Remote access is Tailscale**, not port forwarding or a VPN server on the router. Nothing is exposed to the internet, the Pi 3 runs it easily, and the guest-only shares stay safe because only the tailnet can reach them. The phone build asks for reads up to the server's limit (capped at 1 MB) instead of 64 KB, because each read waits a full round trip on a mobile connection; if the server refuses, it falls back to 64 KB for the rest of the session. The TV build still reads 64 KB at a time.
20. **Pluto TV on demand is fetched by the app**, an exception to decision 4. Pluto's episode streams need a session token tied to the device that asked for it, so the app must call Pluto at play time anyway; it also fetches the episode lists (on start and Refresh library) so there's nothing to install on the Pi. Pluto's ad breaks are left on (streams are requested the way Pluto's web player does), which is Pluto's deal for free shows and the setup most likely to keep working.
21. **TMDB lookups are by hand, in the app** (2026-12-23), a second exception to decision 4. ☰ on a movie → Look up on TMDB; nothing is looked up automatically. The key is in `_randyflix/tmdb.txt` on the share (the repo is public and an APK can be unpacked, so never put a key in code). Results are written as files next to the movie, Kodi/tinyMediaManager style, so the scanner stays local-files-only.

## 5. How scanning works (quick reference)

- **Movies root:** each subfolder is one movie, and the largest video file in it wins. Files with sample/trailer in the name are skipped when other videos are present. A folder with no video is treated as a collection folder and scanned one level deeper. A video sitting directly in the root counts as a movie too.
- **Multi-disc movies:** videos in one folder named `<same name> Disc 1/Disc1/CD1/Part 1/pt1/...` become one movie with `parts`, played in order. The resume point stores which disc (`Resume.part`); the movie counts as watched only after the last disc. Two videos with no disc marker (e.g. an .m4v and an .mp4 of the same film): the largest wins.
- **Movie artwork lookup order** (`<base>` = video name, `<folder>` = folder name):
  - Poster: `<base>-poster.jpg` → `<folder>-poster.jpg` → `poster.jpg` → `folder.jpg` → `cover.jpg` → any `*-poster.jpg`
  - Fanart: `<base>-fanart.jpg` → `<folder>-fanart.jpg` → `fanart.jpg` → `backdrop.jpg` → any `*-fanart.jpg`
  - NFO: `<base>.nfo` → `<folder>.nfo` → `movie.nfo` → any `.nfo`
- **Index format:** `LibraryJson.VERSION` (in `Models.kt`). Bump it when the scanner learns something new; existing installs then do one full rescan automatically.
- **TV:** season folders are matched by name: `Season N`, `SN`, `Specials`, or a bare number. Episode numbers come from `S01E02` or `1x02` in the file name, and the episode `.nfo` overrides them. Episode thumbnails: `<base>-thumb.jpg`, otherwise the `.nfo`'s `<thumb>` URL. Season posters: `seasonNN-poster.jpg`.
- **Subtitles:** `.srt`, `.ass`, `.ssa` and `.vtt` files whose name starts with the video's name. The language comes from tags like `.en.` or `.eng.`, and `forced` and `sdh` are recognized. A `Subs/` or `Subtitles/` subfolder is also checked. `.sub/.idx` subtitles aren't supported.
- **Ignored folders:** names starting with `.`, `@`, `$`, `#` or `_` (e.g. `_work`), plus `Extras`, `Featurettes`, `VIDEO_TS` and `BDMV`.

## 6. Code map

```
.github/workflows/build.yml      CI: build TV + phone APKs; "latest" (TV, main only) and "mobile-latest" (phone, main and phone)
app/build.gradle.kts             versions, signing, dependencies, tv/phone flavors
app/src/phone/                   phone-only manifest (sideways) and app name
app/randyflix.keystore           fixed sideload signing key (see decision 7)
app/src/main/AndroidManifest.xml IntroActivity is the launcher
app/src/main/res/raw/intro.mp4   startup clip
pi/                              Pi scripts (copied to _randyflix/tools/): install.sh (cron), check_catalog.py, imdb_update.py
com/randyflix/
  Device.kt                      phone vs TV: screen scaling, full screen, long-press = ☰, ☰ buttons
  App.kt, Settings.kt            app start-up; settings (SharedPreferences)
  CrashLog.kt                    saves uncaught crashes; copies them to crash-log.txt on the share at next start
  smb/Smb.kt                     shared SMB connection: list/open/read, reconnect-and-retry
  smb/SmbDataSource.kt           ExoPlayer DataSource for smb:// URIs
  smb/StreamDataSource.kt        routes smb:// to the share and http(s) to the web (live TV)
  data/Models.kt                 Movie / Show / Episode / Subtitle + JSON
  data/Nfo.kt                    tolerant .nfo XML parser
  data/Scanner.kt                library scan (incremental), name/episode parsing
  data/Library.kt                in-memory index, scan job, queries (continue watching, next up, search)
  data/Playback.kt               resume positions and watched marks
  data/Live.kt                   Channel, M3U parser (#SECTION), LiveTv (playlist + guide catalog, My channels, favorites, watch counts)
  data/Backgrounds.kt            daily menu background from <app folder>/backgrounds
  data/Music.kt, MusicScan.kt    music index (music.json), playlists, tag reader / folder fallbacks, cover art
  data/Imdb.kt                   loads and caches imdb.json from the RandyFlix folder
  data/Tmdb.kt                   TMDB lookup (☰ on a movie): key from tmdb.txt, search, details, writing .nfo/poster/fanart
  ui/LetterBar.kt                the alphabet down the left of the Movies grid
  data/MovieFinder.kt            Movie Finder's questions and matching
  ui/FinderActivity.kt           the Movie Finder tab
  ui/TouchGrid.kt                phone: keeps Leanback's grids and rows still under a finger
  ui/TmdbLookup.kt               its dialogs: matches, search another title, what to save
  data/Pluto.kt                  Pluto TV on demand: pluto.txt, episode lists, session + stream addresses
  ui/IntroActivity.kt            startup clip
  ui/MainActivity + MainFragment home rows
  ui/GridFragment (+GridActivity) poster grids: movies, shows, collections, search results
  ui/MovieActivity, ShowActivity  details pages
  ui/PlayerActivity              playback, queueing, resume, error dialog
  ui/LiveActivity                live TV: Up/Down channel change, channel banner
  ui/SettingsActivity            settings + connection test
  ui/Screen.kt                   ClockView, pause-screen time, daily background
  ui/TopBar.kt                   tab bar + time on every menu screen; tabs route through MainActivity (EXTRA_TAB)
  ui/PlayerMenu.kt               ☰ side panel for both players; TrackChoice = CC on/off, caption/audio language
  ui/GuideActivity.kt            channel guide: categories, channel rows, muted live preview
  ui/ScreenSaver.kt              screen saver slideshow + TvActivity (base for menu screens and the player)
  ui/PictureSize.kt              ☰ → Picture: Normal / Stretch 16:9 / Wide zoom / Zoom
  ui/MusicActivity, NowPlayingActivity, MusicPlayer   Music tab, Now playing, app-wide music player
  ui/ImdbPanel.kt                ☰ → IMDb info panel with QR code (zxing)
  ui/CardPresenter, ImageLoader, Nav, Format   shared UI helpers
```

## 7. Next steps / open items

1. ~~First real test.~~ Done: the app runs on the Firestick against `adamsnas` (`movies` / `tv`). If a connection ever fails, run `testparm -s` on the Pi to check the share names and guest access.
2. The app has been in use on the real collection since mid-November. How long a full scan takes was never written down; time one if scan speed ever becomes a question.
3. Check playback of the different formats in the library. Expected trouble: **DTS or TrueHD audio** and old **DivX/Xvid AVI** files. If that's an issue, options are the Media3 FFmpeg audio extension (needs a native build step in CI) or an "Open in VLC" fallback.
4. Possible later features (none started): genre rows or filters, sort options, the Pi-side indexer (only if needed), a "next episode" countdown, and a Live TV program guide (Now/Next from XMLTV).
5. **Live TV** (added 2026-11-06): playlist at `\\adamsnas\MOVIES\_randyflix\channels.m3u` with 6 Brazilian channels (novelas, SBT, CNN Brasil) picked from https://iptv-org.github.io/iptv/countries/br.m3u. Globo, Record and Band returned 403 from this network (likely Brazil-only). Not yet tested on the Firestick.
6. **Added 2026-11-07** (not yet tested on the Firestick): clock on menu screens and the pause screen; daily backgrounds from `_randyflix\backgrounds`; Live TV Favorites (`#SECTION:Favorites`, max 5, editable with ☰, stored in the `live` prefs) and an All channels grid (by name or most watched); ☰ player menu with bookmarks (`b:<id>` in the playback prefs), subtitle and audio choice; exit confirmation on the home screen. The old `_live` folder was renamed to `_randyflix`.
7. **Top bar** (not yet tested on the Firestick): tabs Home / Movies / TV Shows / Live TV (channel guide) / Search / Settings and a large time-only clock, replacing the date-and-time pill and the home Browse row. Leanback titles are turned off (null title on Browse, an empty `NoTitle` on grids) and `browseRowsMarginTop` is 128dp. Up from a screen lands on the current tab (`TopBar.addFocusables`).
8. **Hang fixes** (not yet tested on the Firestick): `Smb` now hard-closes a failed connection (`close(true)`, no logoff/tree-disconnect round trips under the lock) and only drops the connection a request actually failed on (`generation`), with 20 s / 25 s timeouts. Before, a stale connection (after the stick slept) could stall every SMB request for minutes. `ImageLoader` uses separate threads for share pictures and web logos; the guide computes ★/✓ once per list.
9. **Builds 21–35** (2026-11-08; Firestick testing ongoing):
   - ☰ on a Continue Watching tile: remove it (`h:<movie or show id>` in the playback prefs; it returns when played again) or mark watched.
   - Back: on Home, rows → top bar → "Exit RandyFlix?" → exit (`MainActivity.dispatchKeyEvent`). On tab roots (Movies, TV Shows, Live TV, Search, Settings) Back goes to the top bar first, then Home (`TvActivity.backToTopBar`). If the bar can't take focus (touchscreen) Back does the normal thing.
   - Top bar: moving onto another tab opens it after 450 ms (`TopBar.openFocused`, new screen gets `EXTRA_FOCUS_BAR` so the highlight stays on the bar); Select or a tap opens it at once.
   - Settings → Sound → Key clicks. Off = theme overlay `QuietOverlay` (Select clicks) plus `KeyClicks.dispatch`, which moves D-pad focus itself so Android never plays the navigation click.
   - Invisible-focus fixes: `Screen.noFocusOnScrollers` (ScrollViews make themselves focusable in code), About text not focusable, Settings fields: Left returns to the section list, keyboard only on Select; guide/search empty lists can't take focus. Search: Down from the bar goes to the field, keyboard opens on highlight, `flagNoExtractUi|flagNoFullscreen`.
   - Player clock only while paused. ☰ → Picture (`PictureSize.kt`): Normal / Stretch 16:9 / Wide zoom / Zoom, remembered per movie, show or channel (`picture:<key>` in settings prefs). Screen-shaped (16:9) video is treated as 4:3 with built-in bars. After a change the video surface is rebuilt (hardware layer may keep its first size). Nonlinear stretch not done.
   - App icon (`mipmap-*/ic_launcher.png`) and banner (`drawable-xhdpi|xxhdpi/banner.png`) from Randy's R tile.
   - GitHub Actions on v5/v6 (Node 24).
   - Pi: `pi/check_catalog.py` + `pi/install.sh`, copied to `\\adamsnas\MOVIES\_randyflix\tools\`, cron Sundays 4:30 AM as user randy (share path on the Pi: `/media/storage`). Removes a channel after 2 failed weekly checks (each with one retry), skips everything if half fail; writes `_randyflix/catalog-report.txt` and `tools/check_catalog.log`.
   - Phone: shelved. Works on a phone with the Pi's IP as the server (phones can't resolve `adamsnas`); ☰ menus and layout are still TV-only.
10. **Music** (build 38, 2026-11-22; not tested — no music folder on the NAS yet): `data/Music.kt` (Track/Album/Artist/Genre/MusicPlaylist, `MusicLibrary` index in `music.json`, `MusicScanner`: tags via MediaMetadataRetriever + `SmbMediaSource` (API 23+), folder fallbacks, folders reused when names+sizes match, covers from folder images or embedded art saved to `filesDir/music_art`, .m3u playlists resolved relative or by path tail; custom playlists in the `music` prefs). `ui/MusicPlayer.kt` app-wide ExoPlayer (audio focus → pauses for video; paused when the app leaves the foreground, stopped on exit). `ui/MusicActivity.kt` (Music tab, page stack, ☰ dialogs), `ui/NowPlayingActivity.kt`. Settings → Connection `musicPath` (blank = off). Screen saver shows the cover while music plays (`ScreenSaver.update`). Media keys handled in `TvActivity` (`musicKeys`, off in PlayerActivity). Top bar now has 7 tabs (Music between TV Shows and Live TV).

11. **Builds 39–48** (2026-11-22 to 11-30):
    - **Music fixes (39–45):** the scanner now has its own mp3 tag reader, skips `_` folders, saves progress and never crashes the app. Music loads in the background at startup, and sorting is fast on big libraries. Fixed a crash when opening an artist, album or song. Added a ⏹ Stop button in Now Playing and Pause/Next/Previous/Stop at the top of ☰ menus on the Music tab. Settings → About lists the music counts and what's playing. **Still untested**, because there's no music folder on the NAS.
    - **Crash recorder:** `CrashLog.kt` (decision 14). Check `\\adamsnas\MOVIES\_randyflix\crash-log.txt` or Settings → About after anything goes wrong.
    - **New intro (46):** a 4 s clip, about 230 KB.
    - **IMDb info (47):** decision 15. `pi/imdb_update.py` and the updated `install.sh` must be copied to `_randyflix/tools/`, then run `install.sh` again on the Pi to add the Sunday 3:00 AM job. Settings → About shows how many titles have IMDb info and when it was built. **Check on the stick** that `imdb.json` exists and that ☰ → IMDb info appears on movies, shows, Continue Watching and in the player.
    - **Build 48:** fixed a crash on a TV show's page, found through the crash log from 0.1.46. When the episode list was redrawn mid-layout, the highlight jumped to a season button, whose focus listener then redrew the list again. Season buttons now act just after the redraw.

12. **Live TV guide** (build 50, 2026-12-01; not yet tested on the Firestick): `GuideActivity` rewritten cable-box style — info and a live preview with sound on top (`preview_box` drawn over `preview_slot`, resized to full screen on Select without reloading the stream), Now/Next rows below (`item_guide_row.xml`), category chooser from the top button or Left (All channels = `LiveTv.LIST_EVERY`, Favorites, My channels, catalog categories). Opens on `Settings.lastChannel` / `lastChannelList`. Schedules come from `_randyflix/guide.json` (`data/Schedule.kt`), made every 6 hours by `pi/guide_update.py` from free XMLTV listings (i.mjh.nz Pluto US/BR, Samsung TV Plus, Roku; epgshare01 Plex, US2, BR1/BR2), matched by `guide-id`, tvg-id, an ID in the stream address, then name; 155 of 190 channels matched on 2026-12-01 (`guide-report.txt` lists the rest). install.sh schedules it (re-run on the Pi).
13. **Phone app** (2026-12-02, merged into `main`; working on the phone, including over Tailscale):
    - Flavors and CI as in decisions 17–19. Pushes to `phone` publish only `mobile-latest`; the TV `latest` release is updated only from `main`.
    - Touch: `Device.LongPressMenu` (hooked into `TvActivity.dispatchTouchEvent`), ☰ buttons in `TopBar` (movie/show pages, Music, Now Playing), `PlayerActivity` (top left) and `LiveActivity` (top right, plus swipe to change channel). `IntroActivity`: a tap skips.
    - Remote: Tailscale on the Pi and phone; README "Watching away from home" has the steps. `Smb.maxReadSize` + `SmbDataSource` use large reads on the phone only.
    - Tailscale is installed on the Pi (Raspbian Buster) and runs at boot; key expiry should stay disabled. Buster's packages moved to `legacy.raspbian.org`, so `/etc/apt/sources.list` was pointed there, and `127.0.1.1 adamsnas` was added to `/etc/hosts`.
    - Phone players (2026-12-03): `Device.PlayerButtons` puts ☰, pause/play and stop in a top corner while the controls show (4 s on the phone); Live TV's play jumps back to live.
    - Home/away (2026-12-03): Settings → Connection on the phone has a Home server (LAN address) and an Away address (Tailscale). `Smb.connect` tries the home address with a 1.5 s check of port 445, then the away one, on every reconnect; `Smb.connectedVia` is shown by the connection test. The TV ignores the away address.
    - Development continues on `main`; both APKs build from it. The `phone` branch is no longer needed.

14. **Sections, people search, delete** (build 65, 2026-12-05; not yet tested on the Firestick): `Settings.sectionShown(key)` ("movies", "tv", "music", "live"; prefs `hidden_sections`), honored by `Tab.shown`, home rows, `Library.search`/`continueWatching`, `Scanner.run` (hidden = keep old index) and `Library.scan` (live/IMDb/music refresh); TvActivity recreates when `Settings.hiddenSections` changes. People: `Movie.people`/`Show.people` from `Nfo.people` (actor names, director, credits); `LibraryJson.VERSION` 3 forces one full rescan; `Library.peopleIndex()` adds IMDb directors/writers/cast. Search results can include music `Artist`/`Album` cards (CardPresenter) that open MusicActivity via `EXTRA_ARTIST`/`EXTRA_ALBUM`. Delete: `ui/Deleter.kt` + `ui/Pin.kt`, PIN hash in settings prefs (`delete_pin`), `Smb.moveToDeleted` renames into `<share>/_deleted/<same path>`, then `Library.forget*` / `MusicLibrary.forgetTracks` update the index. Needs write access to each share (MOVIES has it: crash-log.txt is written there; TV and MUSIC unverified).

15. **Search speed, ratings, sorting, date added** (build 67, 2026-12-06; not yet tested on the Firestick): `Library.normalize` is cached with a precompiled regex (it compiled a Regex per name: ~100k per first search), `Library.warmSearch()` builds the people index in the background after `publish` and after IMDb loads, and SearchActivity runs `Library.search` on `Dispatchers.Default`; `Settings.searchPeople` (Names button). Ratings: `Playback.rating/setRating` (`r:<id>`), `Nav.itemMenu` now always shows a menu (IMDb, rate, sort in the Movies grid, delete) with `changed` / `deleted` / `sort` callbacks. `MovieSort` enum + `Library.sortedMovies()`, `Settings.movieSort`. Date added = `Movie.added` / earliest episode `added` (`Format.date`).

16. **Pluto TV on demand** (2026-12-19; **first try on the Firestick pending**): `data/Pluto.kt` reads `_randyflix/pluto.txt` (series IDs or show links; written with Cheers `6362d618bc198f0013349589` if missing), fetches episodes from `api.pluto.tv/v3/vod/series/<id>/seasons` (falls back to `service-vod…/v4` with a Bearer token), caches `filesDir/pluto.json`; refreshed from `LiveTv.refresh`. Guide categories `pluto:<show id>` (`GuideActivity`: episode rows via `bindEpisode`, `preview_art` instead of a live preview, ☰ `episodeMenu`). Playback ids are `pluto:<episode id>` in `Playback`; `PlayerActivity.startPluto` calls `boot.pluto.tv/v4/start` for `servers.stitcher`, `stitcherParams` and `sessionToken`, then tries `<stitcher>/v2/stitch/hls/episode/<id>/master.m3u8?<params>&jwt=<token>&masterJWTPassthrough=true`, then without `/v2`, then on `service-stitcher.clusters.pluto.tv`. A stream under half the episode's length counts as Pluto's "not available on this device" clip and the next address is tried. All failures go to `CrashLog.note` (non-crash entries in crash-log.txt and Settings → About). **The stream address format is a guess**: if the first test fails, crash-log.txt has each address tried and Pluto's reply. Resume points include ad time, so a resume can land a little off when Pluto places ads differently. **Newer catalog** (2026-12-19): pluto.tv now runs on a new website, and shows added there (pages like `/us/shows/3120169/`, e.g. Sanford and Son, Married... With Children) 404 on both the v3 and v4 VOD APIs, by slug or by series ID. `Pluto.fetchFromWebsite` reads the show page's `__NEXT_DATA__` (queries `show-home` and `full-episodes-pagination`: whole season per page, `availableSeasonNums`), then `/us/shows/<slug>/season/<n>/` for the other seasons (the numeric address doesn't work for season pages). Their `contentId`s are normal Pluto episode IDs and play through the same boot + stitcher path (checked: full ~32 min streams with ads). Episode numbers like 101 become 1. Only for link/slug lines, not hex IDs.

17. **Look up on TMDB** (2026-12-23; **first try on the Firestick pending**): `Nav.itemMenu` → `TmdbLookup.start` (movies only). Key: first non-# line of `_randyflix/tmdb.txt`, v3 key as `api_key=` or v4 token (starts `eyJ`) as Bearer. Matches: TMDB ID from the .nfo's `uniqueid type="tmdb"`/`tmdbid`, then `/find/<tt>` (IMDb ID from the .nfo or imdb.json), then `/search/movie` with title+year (retried without the year). Details from `/movie/<id>?append_to_response=credits,release_dates` (US theatrical certification). Saving (`Tmdb.save`): the .nfo the scanner would read (same order as `Scanner.buildMovie`) is parsed with DOM, the fields in `Tmdb.REPLACED` are removed and rewritten, everything else (fileinfo/streamdetails, dateadded…) stays; a new one is `<video base>.nfo`. Pictures go to `<video base>-poster.jpg` / `-fanart.jpg` (first in the scanner's order). Then `ImageLoader.forget` (disk cache files are now named `md5(source)_width.jpg`, so one picture's sizes can be dropped; the old cache names are simply never read again) and `Library.rescanMovie` (marks the movie's stamp -1 so the incremental scan rebuilds it, since overwriting a file may not change the folder's modified time). Save failures go to `CrashLog.note`.

18. **Touch scrolling on the phone** (2026-12-25; build 75 stopped the sideways drag but Home still jumped, as a screen recording showed; fixed in build 76, confirmed on the phone): `ui/TouchGrid.kt`, phone only. Leanback 1.0.0's `GridLayoutManager` (a) lets any grid with 2+ columns scroll sideways without limits (`canScrollHorizontally`, `scrollDirectionSecondary`), so Movies / TV Shows could be dragged off the screen, and (b) scrolls back to the selected position on every layout (`focusToViewInLayout` with `FOCUS_SCROLL_ALIGNED`), so Home jumped back whenever a poster loaded, because dragging doesn't change the selection. Fix: `SidewaysLock` feeds the grid single-finger events with x held; `FollowFinger` switches to `FOCUS_SCROLL_ITEM` (a hidden but public API) on the first drag and moves the selection to a tile in view when scrolling stops. Don't call `setSelectedPosition` while a layout is pending: it forces a full layout, which jumps. `TouchGrid.reset` goes back to the normal mode before scrolling to the top or replacing a list, because Home's rows get their distance from the top bar from that mode. Second cause: `ListRowPresenter.setVerticalPadding` makes the selected row taller; when the first laid-out item changes size, `fastRelayout` empties the grid and rebuilds it from the padding edge, which only `FOCUS_SCROLL_ALIGNED` then corrects. `TouchRowPresenter.evenPadding` keeps all rows the same height, and `HoldPlace` scrolls the first visible item back if any layout moves it.

19. **Faster tiles** (2026-12-25; **not tried on a device yet**): `ImageLoader` reads saved pictures (`cacheDir/img`) on their own threads (`savedDispatcher`) before going to the share or web, so a slow fetch over the VPN no longer holds up pictures already on the device. `CardPresenter.preloadHome` (from `App.onCreate`) reads the first home tiles' saved pictures into memory during start-up; it never fetches. Its widths must match the tiles' (hence `Device.wrap`). Saved copies are written to a temporary file and renamed. Not done: fetching the whole library's posters in the background on Wi-Fi (about 2,100 movies; offered, not asked for).

20. **Last grid row, Search, IMDb page, letters** (2026-12-27; **not tried on a device yet**): (a) `GridFragment.onGridKey`: Down with no tile straight below (partly filled last row) goes to the last tile; Leanback itself stays put. All poster and channel grids. (b) Search: the Names switch sits above the field and gets the highlight first (on opening, and Down from the top bar); Down from it goes to the field, which opens the keyboard. (c) `ImdbPanel` is a full-screen `Dialog`: poster + QR left, text in a focusable ScrollView right, plot from the library, cast in two columns; Back or Select closes. (d) `LetterBar`, Movies only and only in title order: built from `sortTitle`, so "The Matrix" is under M. Like `TopBar`, it hides itself from focus searches unless it has the highlight; `onGridKey` sends Left from the first column to it. `jumpTo` calls `TouchGrid.reset` first so the phone lands on the right row.

21. **Names on the IMDb page are links** (2026-12-27; **not tried on a device yet**): each director, writer and actor opens `SearchActivity.personIntent`, which uses `Library.withPerson` (whole-name match on cast, directors and writers; ignores the Names switch and titles). The dialog stays open underneath so Back returns to it, except over the player, which restarts playback when it returns.

22. **Movie Finder** (2026-12-27; **not tried on a device yet**): top-bar tab `Tab.FINDER` between Search and Settings, hidden with the Movies section. Movies only, five questions (genre, length, era, IMDb rating, seen before); Randy left out who's watching and cast. `data/MovieFinder.kt` holds the questions and the matching: choices are counted against the *earlier* answers only, and picked choices that no longer fit anything are dropped when a question is shown again, so the results are never empty. `FinderActivity` shows one question at a time in `activity_finder.xml`, results in a `GridFragment` (MODE_SEARCH). To add a question, add it to `MovieFinder.questions`. Genres go through `MovieFinder.GENRES` (known names only, synonyms merged), because some .nfo files have tags in their genre fields ("1968", "NBC"); each movie has its .nfo's and IMDb's genres together (TMDB has no Sport or Biography). The Movies grid's ☰ → Show genres… still lists everything as it is in the files, which is how to find those movies. With 8 tabs (Music shown) the top bar uses smaller spacing to leave room for the clock.

23. **Empty Movies grid fixed, Reset lists** (2026-12-27; **not tried on a device yet**): the genre filter was kept by name, so when the last movie with a chosen genre got new genres (Look up on TMDB), Movies was empty with no tile to press ☰ on. `Library.activeGenres` ignores chosen genres no movie has; use it, not `Settings.movieGenres`, when filtering or showing the filter. Settings → Library → Reset lists (`Settings.resetLists`) clears the genre filter, sort, Names and Live TV category.

24. **Check for updates** (2026-12-27; **not tried on a device yet**): Settings → About. `Updates.kt` reads the `latest` (TV) or `mobile-latest` (phone) release from GitHub's API and takes the build number from the release's **title** ("RandyFlix build 81"), so keep `build N` in the titles in `build.yml`. It compares that with versionCode, checks size and SHA-256, and opens the installer through a FileProvider (`<package>.files`, `res/xml/update_files.xml`). The repo address is hard-coded on purpose. If the repo is renamed, moved or made private, installed copies can't update themselves: ship a build with the new address first.

25. **Wrapping** (2027-01-01; **not tried on a device yet**): Right from a grid's last column goes to the start of the next row (`GridFragment.onGridKey`). The top bar wraps at both ends (`TopBar.wrap`), on a new press only; holding the button stops at the end.

26. **Movie Finder redesigned** (2027-01-01; **not tried on a device yet**; replaces the flow in 22): Randy wanted the fewest presses. Four single-answer questions (genre, era, rating, seen), no Next, Doesn't matter or length question. The first choice of each question is the default and gets the highlight; Select answers and moves on. "Surprise me" = any genre, results shuffled. Check for updates (24) is confirmed working.

## 8. Moving to a new machine

The workspace backup has two folders:
- **`application/`**: the git repo. Everything in it is on GitHub, so a fresh clone works too.
- **`media/`**: sample movies and shows used for development only. It is **not** in git, and should never be committed.

**Setup on the new machine**
1. Install Git: `winget install --id Git.Git -e --scope user`, or install it from git-scm.com.
2. Get the code:
   - **Clone it fresh:** `git clone https://github.com/randaladams/randyflix.git`
   - **Or use the backup:** run `git pull` in `application/` to make sure it's current.
3. Set the commit identity in the repo:
   ```
   git config user.name "randaladams"
   git config user.email "randaladams@users.noreply.github.com"
   ```
4. The first `git push` opens a GitHub sign-in window through Git Credential Manager. Sign in once.
5. Optional, only if you want to build locally: install JDK 17, the Android SDK (platform 35) and Gradle 8.9+, then run `gradle assembleRelease`. Normally you don't need this, because a push to `main` builds the APK.

**Claude Code on the new machine**
- Claude's memory notes are stored per machine, under `%USERPROFILE%\.claude\projects\`, and don't travel with the backup. This document is meant to replace them.
- At the start of a new session, ask Claude to read `HANDOFF.md` and `README.md`.
- On the old machine, a `git push` from Claude was blocked by auto mode the first time, and worked once the GitHub sign-in was saved. Expect the same on the new machine.

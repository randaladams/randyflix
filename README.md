# RandyFlix

A small, self-contained Fire TV app for browsing and playing my own movie and TV library straight from the Raspberry Pi's Samba shares. Think Kodi, minus everything I don't use.

- Reads the shares directly over SMB2/3. Nothing needs to run on the Pi.
- Uses tinyMediaManager / Kodi `.nfo` files and local artwork when present. Otherwise it falls back to folder names, such as `Aliens (1986)`.
- Keeps the library index on the Firestick and refreshes it once a day or on demand. Refreshes are incremental, so only folders that changed get rescanned.
- Plays with ExoPlayer (Media3): mp4, m4v, mkv, webm, ts and most avi files. It picks up `.srt`, `.ass` and `.vtt` subtitles next to the video, or in a `Subs` folder, plus subtitles embedded in mkv files.
- Plays a short intro clip (`app/src/main/res/raw/intro.mp4`) on startup. Any button skips it, and Settings can turn it off.
- Remembers where you stopped, marks things watched, shows Continue Watching and Next Up, and plays the next episode automatically (Settings can turn this off).
- Bookmarks: ☰ in the player saves a spot; jump back from the same menu, the movie page, or the episode's play prompt.
- Captions start off for every video and channel; CC in the ☰ panel turns them on until you leave the player. Live channels show captions only when the stream announces them.
- A bar across the top of every menu screen: Home · Movies · TV Shows · Live TV · Search · Movie Finder · Settings on the left, the time (large) on the right. It stays put while the screen scrolls. Left and Right wrap around at the ends. Press Up from the top of any screen to reach it; Back from any tab returns Home. The pause screen shows the time in the upper right; the screen saver shows the date and time. 12- or 24-hour in Settings.
- Screen saver: a slideshow of the background pictures with a drifting clock, on the menus or when a movie or show is paused (Settings → Screen saver: 3, 10 or 30 minutes, or Never). Any button wakes it.
- Settings is a list of sections on the left (About, Clock, Connection, Library, Live TV, Playback, Screen saver, Sound); moving onto one shows it on the right. Sound turns the key clicks on or off.
- ☰ on a Continue Watching tile: remove it from the row (it comes back when you play it again) or mark it watched.

## Expected library layout

```
<movies share>/                     e.g. share "movies"  (/media/storage on the Pi)
  Aliens (1986)/
    Aliens (1986).m4v
    Aliens (1986).nfo               optional
    Aliens (1986)-poster.jpg        optional (also poster.jpg, folder.jpg)
    Aliens (1986)-fanart.jpg        optional (also fanart.jpg)
    Aliens (1986).en.srt            optional

<tv share>/                         e.g. share "tv"      (/media/storage2 on the Pi)
  Dexter (2006)/
    tvshow.nfo, poster.jpg, fanart.jpg, season01-poster.jpg   all optional
    Season 1/
      Dexter - S01E01 - Dexter.mkv
      Dexter - S01E01 - Dexter.nfo          optional
      Dexter - S01E01 - Dexter-thumb.jpg    optional
```

## Getting the APK

Every push to `main` triggers GitHub Actions, which builds the APK and attaches it to the **latest** release:

```
https://github.com/randaladams/randyflix/releases/download/latest/randyflix.apk
```

The Android phone version (see [Phone app](#phone-app)) is built from `main` too and goes to the **mobile-latest** release:

```
https://github.com/randaladams/randyflix/releases/download/mobile-latest/randyflix-mobile.apk
```

## Installing on the Firestick (Fire OS 6)

1. **Settings → My Fire TV → Developer Options**: turn on **ADB debugging** and **Apps from Unknown Sources**. On newer menus the second one is per-app, under "Install unknown apps".
2. Choose one of these:
   - **Downloader app** (from the Amazon Appstore): enter the URL above, then install. Allow Downloader to install unknown apps when it asks.
   - **ADB from a PC**: find the stick's IP under **Settings → My Fire TV → About → Network**, then:
     ```
     adb connect <firestick-ip>:5555
     adb install -r randyflix.apk
     ```
3. Open RandyFlix. On first launch it opens **Settings**:
   - **Server**: the Pi's IP address. Its hostname (e.g. `raspberrypi`) only works if your network resolves it.
   - **Movies folder** / **TV folder**: the Samba share names, e.g. `storage` and `storage2`. If the share is higher up, add the subfolder, e.g. `media/storage`.
   - No username or password: the app connects as a guest, so the shares must allow guest access.
   - Choose **Save and test connection**. The first scan starts automatically.

Updates install over the old version with no uninstall needed, so resume points and watched marks are kept. Every build is signed with the same key, `app/randyflix.keystore`. That key exists only so personal sideloaded builds can update in place.

## The RandyFlix folder

The app keeps its own files in one folder on the share (default `movies/_randyflix`, i.e. `\\adamsnas\MOVIES\_randyflix`; set in Settings, blank turns both features off). The `_` keeps the library scan out of it.

```
_randyflix/
  channels.m3u       Live TV playlist (your channels)
  catalog.m3u        channel guide catalog (category = group-title)
  backgrounds/       menu background pictures (.jpg/.png/.webp)
```

Both are re-read on every app start and library refresh.

### Backgrounds

One picture a day, stepping through `backgrounds/` in name order, shown dimmed behind the home screen, grids, search and Settings. Movie and show pages keep their own fanart. An empty or missing folder gives the plain dark background.

### Live TV

The channels in `channels.m3u` appear in a **Live TV** row on the home screen: your favorites (up to 5), then an **All channels** tile that opens every channel, sorted by name or by most watched (Settings).

- Each channel is the usual two lines: `#EXTINF:-1 tvg-logo="…" group-title="…",Name` then the stream URL.
- `#SECTION:Favorites` starts the favorites; `#SECTION:Full list` (or any other name) ends them. Every channel is in All channels either way. Other players ignore `#SECTION`, so the file still works in VLC.
- Favorites can also be changed with the remote (☰ on a channel tile, or while watching). Once you do, the Firestick keeps its own list; Settings → **Reset Live TV favorites to the playlist** goes back to the file's section.
- Up/Down while watching steps through the list you started from (favorites from the home row, everything from All channels).
- "Most watched" counts a channel once it's been on for a minute.
- Streams can be `http(s)` (HLS `.m3u8` or MPEG-TS) or a file path relative to the playlist's folder.
- `#EXTVLCOPT:http-user-agent=…` / `http-referrer=…` (or the same `http-*` attributes on `#EXTINF`) are sent with that channel's requests.
- No program guide yet.

### Channel guide

**Live TV → Channel guide** lists categories on the left (My channels, then the catalog's categories), the channels in the middle, and a muted live preview of the highlighted channel on the right (it starts after a second on a channel). Select watches full screen, and Up/Down then flip through that category. ☰ on a channel adds it to or removes it from **My channels** (no limit, kept on the Firestick) or **Favorites** (the 5 on the home screen).

`catalog.m3u` (about 180 English and Brazilian channels) was built from the iptv-org lists, keeping only streams from free ad-supported services (Pluto, Samsung TV Plus, Plex, Roku, Tubi, Xumo, Amagi/Wurl playout) and networks' own free feeds, and testing each one. Free channels come and go: run `Test-Catalog.ps1` (in the RandyFlix folder on the PC) every month or so to drop the ones that stopped working (`-WhatIf` to only report).

## Remote controls

| Where | Button | Action |
|---|---|---|
| Player | Left / Right (controls hidden) | Back 10 s / forward 30 s |
| Player | Select | Show controls |
| Player | ☰ Menu | Pause and open the side panel: add bookmark, bookmarks (go to / delete), CC on/off, caption language, audio language. ☰ or Back closes it and playback continues |
| Player | Play/Pause, Rewind, Fast-forward | As labeled |
| Live TV | Up / Down (controls hidden) | Previous / next channel in the list you started from |
| Live TV | ☰ Menu | Side panel (channel keeps playing): favorite, My channels, CC on/off, caption language, audio language |
| Channel tile / guide row | ☰ Menu | Watch, add / remove My channels, add / remove Favorites |
| Home screen | Back | "Exit RandyFlix?" (Yes is selected; Back again exits) |
| Episode list | Hold Select | Mark watched / unwatched, or a whole season |

## Phone app

The same code also builds **RandyFlix Mobile**, an Android phone version. It installs next to the Fire TV app (its package is `com.randyflix.mobile`) and keeps its own settings, index and watched marks.

### Installing

1. On the phone, open the mobile-latest link above in the browser and download `randyflix-mobile.apk`.
2. Open the download. Android asks to allow your browser to **install unknown apps**: allow it, go back, and install.
3. Updates install over the old version the same way.

### How it looks and works

- It runs sideways (landscape) and full screen, using the TV screens scaled to fit the phone, so everything the TV shows fits on the screen. Swipe in from an edge to see the phone's own bars.
- **Tap** anything to open or play it. Tap a tab on the top bar to switch tabs. Back is the phone's Back gesture or button.
- **Long-press** a poster, tile, episode or channel to get its ☰ menu (the TV remote's Menu button).
- A round **☰ button** opens the menu where there is no single item to press: on movie and show pages, Music and Now Playing (top bar).
- **While watching** (movies, shows, Live TV): tap the screen to show the controls and three round buttons in the top corner: **☰** menu, **❚❚ / ▶** pause and play, and **■ stop**, which leaves the player (a movie or show remembers where you stopped). Play on Live TV jumps back to live. In the Live TV guide's full-screen picture, stop goes back to the guide, and swiping up or down changes channel.
- **Live TV:** swipe up for the next channel, down for the previous one.
- Tapping the intro skips it. There is no screen saver on the phone.

## Watching away from home (Tailscale)

The phone reaches the NAS from anywhere through [Tailscale](https://tailscale.com), a free private network (WireGuard) between your own devices. Nothing on the router changes, no ports are opened, and the shares are never on the internet: only devices signed in to your Tailscale account can reach the Pi.

### 1. On the Pi (once)

```
curl -fsSL https://tailscale.com/install.sh | sh
sudo tailscale up
```

On Raspbian **Buster**, `apt-get update` fails with "no longer has a Release file" because Buster's packages moved. Point apt at the new server, then run the install line again:

```
sudo sed -i 's|raspbian.raspberrypi.org|legacy.raspbian.org|g' /etc/apt/sources.list /etc/apt/sources.list.d/*.list
```

(`sudo: unable to resolve host adamsnas` is harmless; `echo "127.0.1.1 adamsnas" | sudo tee -a /etc/hosts` stops it.)

`tailscale up` prints a link: open it on any computer and sign in (Google, Microsoft, GitHub or Apple account). Then:

- In the [Tailscale admin console](https://login.tailscale.com/admin/machines), open the Pi's **…** menu and choose **Disable key expiry**, so the Pi never drops off after 180 days.
- Note the Pi's Tailscale address: `tailscale ip -4` on the Pi (it starts with `100.`).
- Tailscale starts by itself after a reboot.

Samba normally answers on every network the Pi has, including Tailscale. If `/etc/samba/smb.conf` has `bind interfaces only = yes`, add `tailscale0` to its `interfaces =` line and restart Samba (`sudo systemctl restart smbd`).

Optional extra lock: let only the home network and Tailscale reach the shares. In the `[global]` section of `smb.conf` (use your home network's range):

```
hosts allow = 127.0.0.1 192.168.1.0/24 100.64.0.0/10
```

### 2. On the phone

1. Install **Tailscale** from the Play Store and sign in with the same account. Turn it on (it shows as a VPN, with a key icon in the status bar).
2. In RandyFlix Mobile, **Settings → Connection**:
   - **Home server**: the Pi's address on the home Wi-Fi (e.g. `192.168.1.20`; `hostname -I` on the Pi shows it).
   - **Away from home**: the Pi's `100.x.y.z` Tailscale address.
   - Share names are the same as on the TV (`movies`, `tv`).

On each connection the app tries the home address first. If the Pi answers there (you're home), it connects directly and Tailscale doesn't need to be on. If not, it uses the Tailscale address, so turn Tailscale on before watching away from home. **Save and test connection** says which one it used. Moving between Wi-Fi and mobile data switches over by itself (a video may pause for a few seconds while it reconnects). Android allows one VPN at a time, so another VPN app can't run with Tailscale.

Hostnames like `adamsnas` don't work on the phone; use the address. Tailscale's MagicDNS name for the Pi usually works too, but the address is the sure thing.

### Mobile data

The app plays the original file with no shrinking, so a movie uses what the file is: roughly 1–2 GB an hour for a 720p or small 1080p file, 4–8 GB an hour for a full-quality 1080p one. Watch over Wi-Fi when you can. The phone app asks the Pi for large reads (up to 1 MB at a time) so streaming keeps up over slower connections; the Pi's upload speed is usually the limit away from home. Live TV channels come from the internet, not the Pi, so they don't go through Tailscale.

## Building locally (optional)

Requires JDK 17, the Android SDK (platform 35) and Gradle 8.9+:

```
gradle assembleTvRelease assemblePhoneRelease
```

The APKs land in `app/build/outputs/apk/tv/release/` and `app/build/outputs/apk/phone/release/`.

## Weekly channel guide check on the Pi

`pi/check_catalog.py` (copied to `_randyflix/tools/` on the share) re-tests every channel in
`catalog.m3u` and removes any that fail two weekly checks in a row; if most fail at once it
assumes the internet was down and changes nothing. It writes `_randyflix/catalog-report.txt`
and keeps `catalog.bak.m3u` when it removes channels. Set it up once on the Pi with
`sh <share path>/_randyflix/tools/install.sh` (Sundays 4:30 AM via cron; `--remove` undoes it).

## Music

Set **Settings → Connection → Music folder** (share name, optionally /subfolder, e.g. `music`); blank
turns music off. It's scanned with Refresh library: song details come from the files' tags, or
from the folders when a file has none (`Artist\Album\01 Title.mp3`). Album covers come from a
`cover`/`folder`/`front` .jpg or .png in the album folder, otherwise from the picture inside the
music files. Formats: mp3, m4a/aac, flac, ogg/opus, wav (and wma/alac where the Firestick can).

- **Music tab:** Now playing, Search, Playlists, Artists, Albums, Genres, Songs (sort by title,
  artist, album or genre). Select plays or opens; Back goes up a level. ☰ on a row: Play next,
  Add to queue, Add to playlist…, Go to album / artist; on your playlists also Rename / Delete.
- **Playlists:** .m3u/.m3u8 files anywhere in the music folder (read-only), plus your own, made
  with the remote and stored on the Firestick.
- **Playing:** music keeps going while you browse, pauses when a movie, show or live channel
  starts and when you leave RandyFlix. The remote's play/pause, rewind and fast-forward control it
  on every menu screen. While music plays, the screen saver shows the song's cover.

## IMDb info

☰ on a movie or show (home tiles, Movies/TV Shows grids, search results, the movie and show pages,
Continue Watching, and the player's ☰ panel) shows **IMDb info** on a full screen: the poster, plot, rating and votes, type, genres,
runtime, director, writers and cast. **Select any name** to search for everything in your library with that
person (Back returns to the page). There's a QR code to the IMDb page to open on a phone. It comes
from `_randyflix/imdb.json`, made weekly on the Pi by `pi/imdb_update.py` from IMDb's free
non-commercial datasets (personal use): titles are matched by the IMDb ID in the .nfo, otherwise
by the folder's "Title (Year)". Titles it can't match get a QR code to an IMDb search instead.
`install.sh` schedules it Sundays 3:00 AM (re-run install.sh to add it).

## Live TV guide

Live TV opens on the last channel you watched, playing with sound. The top shows the highlighted
channel and what's on (from the schedule), with a live preview on the right; below, one row per
channel with what's on now (and how far through it is) and next. Moving through the rows switches
the preview after half a second. **Select** makes the picture full screen (Up/Down change channel,
☰ for favorites, captions and picture size, Back to return to the guide). **Left**, or the button
at the top, picks the category.

Schedules come from `_randyflix/guide.json`, made every 6 hours on the Pi by `pi/guide_update.py`
from free program listings (Pluto TV, Samsung TV Plus, Roku, Plex and others). It matches whatever
is in `channels.m3u` and `catalog.m3u` at the time, so added channels get a schedule on the next
run when one exists; `guide-report.txt` lists the channels without one. To point a channel at a
listing by hand, add `guide-id="<listing id>"` to its `#EXTINF` line.

## Sections, people search and deleting

- **Settings → Sections** hides Movies, TV Shows, Music or Live TV: no tab or home rows, not searched,
  and Refresh library skips it (what was found before is kept). Settings and Search always show.
- **Search** matches titles, then people (cast, directors, writers from the .nfo files and the IMDb
  data), then music artists and albums (selecting one opens it in the Music tab).
- **Deleting** is off until a 4-digit PIN is set in **Settings → Deleting**. Then ☰ on a movie, show,
  episode, song or album has Delete: it asks for the PIN, lists what will go with Cancel
  highlighted, and moves it into a `_deleted` folder at the top of the same share (RandyFlix skips
  folders starting with `_`). Nothing is erased: move things back from a computer to undo, or empty
  `_deleted` when you're sure.

## Ratings, sorting, date added

- **☰ on a movie or show** (tile or page): IMDb info, **Rate it** (1 to 5 stars, kept on the
  Firestick), **Sort movies by…** (in the Movies grid), and Delete when deleting is on. Your stars show
  on movie tiles and on the movie and show pages.
- **Movies grid order:** title, year, genre, your rating or date watched, each ascending or
  descending (☰ → Sort movies by…); remembered. **☰ → Show genres…** ticks which genres to show
  (or All genres). **Settings → Library → Reset lists** puts the genres and order back to normal, turns
  Search's Names on and starts Live TV on every channel; watched marks, ratings and favorites are kept.
- **Movie and show pages** show when they were added (and a show's newest episode).
- **Letters down the left of the Movies grid** (Left from the first column) jump to movies starting
  with that letter, `#` for numbers: move Up/Down along them, then Select or Right to go to the movies.
  On the phone, tap a letter or slide along them. They show when movies are sorted by title.
- **Search** has a **Names: On/Off** button above the field. It's highlighted first; Down goes to the field: Off searches
  titles and music only.


## Updating from inside the app

**Settings → About → Check for updates** looks for a newer build on GitHub, downloads it, and opens
Android's installer; choose Install (or Update). It works in the Fire TV and phone apps, each getting its
own version. Settings and watched marks are kept. On Android 8 and later you're asked once to allow
RandyFlix to install apps. The address is built into the app, and Android only accepts an update
signed with RandyFlix's own key.

## Movie Finder

**Movie Finder** in the top bar helps you pick a movie. It asks what you're in the mood for, how much
time you have, from what era, how good it has to be (IMDb rating) and whether you've seen it before.
For mood and era, pick as many as you like, then **Next**. **Doesn't matter** skips a question, and Back
goes to the one before. The number on each choice is how many movies it would leave; choices that
would leave none are dimmed. At the end you get the movies that fit, best rated first, with
**Surprise me** (opens one at random), **Change answers** and **Start over**. Genres come from
both your files and IMDb. A movie whose length, year or rating isn't known is left out when you answer that question.

## Pluto TV on demand

Free on-demand shows from [Pluto TV](https://pluto.tv) appear as categories in the **Live TV** guide's category
list (Left, or the button at the top), marked ▶ … · on demand. A show lists one row per episode with
how far you got; the picture at the top is the episode's, and nothing plays until you choose one.
**Select** plays it in the regular player: resume, bookmarks, captions and auto-play of the next
episode work as for your own shows. **☰** on an episode: play, mark watched or unwatched, mark
everything up to here watched, or mark the whole show unwatched. Pluto's own ad breaks play, as on
Pluto's website.

The shows are listed in `pluto.txt` in the RandyFlix folder, one per line: the show's Pluto page link
(e.g. `https://pluto.tv/us/shows/cheers-ptv2/`) or its series ID. Lines starting with `#` are
ignored. Use the link for shows from Pluto's newer catalog, whose pages have a number in the address
(e.g. `https://pluto.tv/us/shows/3120169/` for Sanford and Son): their episodes are read from the
show's pages on pluto.tv. RandyFlix writes the file with Cheers in it the first time; edit it from a computer, then
restart or Refresh library. Episode lists come from Pluto on each start and refresh, and are kept on
the Firestick in case Pluto can't be reached.

If an episode won't play or a list can't be fetched, the details (what was tried, Pluto's reply)
go in `crash-log.txt` and **Settings → About** shows it as the last problem. About also lists the
Pluto shows and their episode counts.

## Look up a movie on TMDB

For a movie with missing or wrong details or pictures: **☰ → Look up on TMDB**. RandyFlix lists the
matches from [TMDB](https://www.themoviedb.org), the one with the same IMDb ID first, plus **Search
for another title…** (add the year at the end to narrow it, e.g. `Aliens 1986`). Pick the right
one, then tick what to save: **Details** (plot, cast, genres, rating, runtime, rating certificate,
collection), **Poster**, **Fan art**. Each says whether it replaces what's there or fills a gap.

The files are saved next to the movie on the share, like tinyMediaManager does, so every device
sees them: the movie's `.nfo` (an existing one is updated and keeps its video and audio info),
`<video name>-poster.jpg` and `<video name>-fanart.jpg`. The movie is re-read right away.

It needs your TMDB key: put your **API Key** (or the longer **API Read Access Token**) from
themoviedb.org → Settings → API on the first line of `tmdb.txt` in the RandyFlix folder. Settings →
About shows whether it was found. The key stays on your share; it isn't in the app or on GitHub.

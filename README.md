# Reel

An all-in-one Fire TV / Android TV app with two halves:

- **Live TV** that works like UHF, for your IPTV provider (Xtream Codes or M3U)
- **Films and shows** that work like DebridStream, streamed from Premiumize

## Live TV features

- Xtream Codes logins and M3U playlists, and more than one at a time
- Channel groups from your provider, plus ★ Favourites, Recently watched and All channels
- A live preview window that plays the highlighted channel, with now/next programme info
- **TV guide (EPG)** grid. Move left/right to page through time.
- **Catch-up** on Xtream channels that support it: press OK on a past programme in the guide.
- Full-screen player:
  - ▲▼ or CH+/CH− change channel
  - OK opens the channel list overlay
  - ◀▶ shows the info banner
  - ☰ jumps back to the last channel
- Automatic reconnect when a stream drops, and automatic HLS/TS detection
- Favourite channels row on the Home screen, and an option to open straight into Live TV
- The guide is cached on the TV, so it's instant on launch. It refreshes in the background every 12 hours.

## Accounts

- **Debrid:** pick Premiumize, Real-Debrid or TorBox in Settings and add its API key. Links from addons play directly. Bare torrent hashes are resolved through your service, and only cached ones are used.
- **Trakt:** create a free API app at trakt.tv/oauth/applications with redirect URI `urn:ietf:wg:oauth:2.0:oob`. Paste its Client ID and Secret into Settings (or the phone page), press **Connect Trakt** and enter the code at trakt.tv/activate.
  - Reel scrobbles everything you watch (start, pause, stop; 80% or more marks it watched).
  - It syncs your watchlist both ways and pulls Continue Watching and watched episodes from your other devices.
  - It uses Trakt Trending for the home screen.

## Updates

Reel checks your GitHub repo's latest release every time it starts. If a newer build exists, it shows **Update available** with the release notes. **Update now** downloads the APK and opens Android's installer. The first time, Fire TV asks you to allow Reel to install apps.

Settings → App → Updates checks again on demand. Every push to `main` makes a new release, so an update reaches your TV within minutes of a change.

## Search & browse

- **Movies** and **TV Shows** tabs: categories down the left (Trakt Trending, Popular, Most Anticipated, then TMDB lists and genres) and an Infuse-style poster grid on the right. More posters load as you scroll.
- **Search** (the magnifier): type with the remote or your phone keyboard. Results appear above the categories.

## IPTV films & series ("Other sources")

Your provider's VOD (Xtream films and series, and M3U `/movie/` and `/series/` lines) is kept out of the Movies and TV Shows tabs. When you **hold OK** to choose a source, matching VOD appears under **Other sources · IPTV VOD**, after your debrid links. If no debrid link plays, autoplay falls back to it too.

Reel matches by TMDB id when your provider includes one, and otherwise by title (plus year for films). You can turn this off in Settings → Live TV.

## EPG sources

Every playlist's own guide is used automatically: Xtream's `xmltv.php` or the M3U's `url-tvg`. You can add any number of extra XMLTV guides (`.xml` or `.xml.gz`) in Settings → Live TV or on the phone page. Extra guides are matched against channels from all your playlists.

## Appearance

Six built-in colour schemes in Settings → Appearance: Cinema (default), Ocean, Emerald, Amber, Violet and Mono.

## Films and shows features

- The home hero rotates through Trakt's trending films and shows. Hovering a title plays its trailer there. Hovering a live channel plays the channel in a box with its guide; press OK to go full screen.
- Home rows: Continue Watching, Live TV (last 5 channels), Trending Movies, Trending TV Shows
- On the info page:
  - The bookmark button adds or removes the title from your watchlist.
  - The main button follows the episode you're on ("Resume S2:E4" or "Play S2:E5").
  - Each episode has a scene still, and there's a full Cast & Crew row.
- **OK plays the best link** based on your preferences: video quality, HDR, source type, audio quality and max file size. **Hold OK to choose the source yourself.**

- Netflix-style home: Continue Watching, Watchlist, Trending, Popular, New Releases, Top Rated
- Trailers that auto-play behind the title you're hovering over (muted by default), plus a full-screen trailer button
- Title logos, ratings, certificates, runtimes and genres from TMDB
- Seasons and episodes with stills, watched ticks and progress bars
- **Autoplay**: picks the best cached source for you (quality cap, size cap, REMUX vs WEB preference, avoids Dolby Vision-only files on non-DV TVs)
- **Source fallback**: if a link fails it moves on to the next one automatically
- **Skip Intro / Skip Recap / Skip Credits** using community timestamps (TheIntroDB, IntroDB)
- **Up Next** countdown and **autoplay next episode**, keeping the same release group when it can
- **Continue Watching** and resume, per episode
- Player: Dolby Vision, HDR10/HDR10+, 4K REMUX with large buffers, Atmos/TrueHD/DTS-HD passthrough with an FFmpeg fallback, embedded and OpenSubtitles subtitles, frame-rate matching
- Set-up from your phone: the app shows a web address on your Wi-Fi for pasting keys and addon URLs

## What you need

1. **Premiumize API key**: premiumize.me → Account → API key
2. **TMDB API key** (free): themoviedb.org → Settings → API. The v3 key or the read access token both work.
3. **A stream addon URL** configured with your Premiumize key. This is the same kind of URL you paste into DebridStream or Stremio.
4. For Live TV: your IPTV provider's **Xtream Codes details** (server URL, username, password) or **M3U link**. An EPG link is optional because Xtream provides one.

You can use either half on its own.

## Install on Fire TV

1. On the Fire TV, install **Downloader** and allow it to install unknown apps.
2. In Downloader, enter:
   `https://github.com/<your-username>/<repo-name>/releases/latest/download/reel.apk`
   (Tip: make a short link to it with a URL shortener, or use an AFTVnews Downloader code.)
3. Open Reel. On your phone, go to the address it shows (e.g. `http://192.168.1.50:8642`) and paste in your keys, addon URL and IPTV details.

To update, run the same Downloader link again. Every build is signed with the same key, so it installs over the old version and keeps your settings.

## How builds work

Every push to `main` builds the APK on GitHub Actions and publishes it as the latest release. There's nothing to install on your computer. You can also build it locally in Android Studio.

## Notes

- `app/reel.keystore` is a signing key that's only used for this personal sideloaded app. If you'd rather not keep it in the repo, move it to a GitHub secret.
- Dolby Vision profile 7 (most UHD BluRay REMUXes) plays as HDR10 on the Fire TV's decoders. Profiles 5 and 8 play as full DV on DV-capable TVs.

## Player controls (films & TV)

Press OK (or any arrow) while watching:

- **Top left:** title, `S2:E5 - name`, badges (4K · HDR10/Dolby Vision · size · bitrate) and the provider (hide it in Player Options).
- **Top right:** clock and "Ends at".
- **Seek bar:** ◀ ▶ scrub (hold to go faster), jumps when you stop pressing; OK pauses. Remaining time or total, your choice.
- **▲ from the seek bar:** Next episode.
- **▼ to the buttons:** Subtitles · Audio (shows e.g. "English 5.1") · Episodes · Links · Aspect · Options.
  - *Subtitles:* None / English / English SDH, OpenSubtitles results, size and background box.
  - *Audio:* every track with its codec (Dolby Digital+, TrueHD, DTS-HD, AAC…) and channels.
  - *Episodes:* season tabs (◀ ▶) with stills; pick one to jump straight to it.
  - *Links:* every debrid link, then IPTV VOD; switch mid-film and carry on from the same spot.
  - *Aspect:* Fit → Zoom → Stretch.
  - *Player Options:* show time left, hide provider name, show video bitrate, rewind after pause, stop auto play next episode, skip intros, force software audio, downmix surround to stereo.
- ☰ jumps straight to Subtitles. Back closes a panel, then the controls, then exits.

## Live TV controls

- ▲ ▼ / CH+ CH− — change channel
- ◀ (or Last) — back to the previous channel
- ▶ — channel list (☰ there toggles a favourite)
- ☰ (or Guide) — full TV Guide
- OK — info banner with Last channel · Channels · TV Guide · Favourite buttons

## Managing channels & categories (UHF-style)

In Live TV, **hold OK** (or press ☰) on:

- **A channel:** Edit channel · Add to/remove from favourites · Categories… · Move up/down and Remove (inside your own categories) · Hide channel.
- **A category:** your own ones can be renamed, moved up/down or deleted. Provider categories can be copied into an editable category of your own, or hidden.
- **+** (next to Guide) makes a new category.

**Edit channel** works like UHF:
- **Name**: shown everywhere instead of the provider's name.
- **Thumbnail**: suggestions straight away. Type a search term, or paste an image link. The search covers the logos your playlists already use plus the open tv-logo/tv-logos collection, with UK logos first.
- **EPG offset**: moves that channel's guide earlier or later in 15-minute steps.
- **EPG source**: Automatic, or pick a guide and then the exact channel in it (e.g. Strong 8k › RacingUK.uk). Filter by name.
- **Reset**: goes back to the provider's version.

Your edits sit on top of the playlist, so they survive refreshes. Hidden channels and categories can be brought back in Settings › Live TV.

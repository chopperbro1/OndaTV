# OndaTV

![OndaTV](docs/assets/banner.png)

An IPTV player for Android TV and Google TV.

OndaTV turns the TV you already own into an IPTV set-top box. It is a
**player only**: it does not include any channels, playlists or subscriptions,
and there is nothing to buy or sign up for here. You bring your own IPTV
service, OndaTV plays it.

## What it does

- **Live TV** with a proper programme guide (EPG) — see what's on now and
  next, with sections like News, Sports, Movies and Kids built from your
  provider's own categories
- **Movies and Series** browsing by category, with episode lists for series
- **Pick up where you left off** — playback resumes, and Continue Watching
  keeps track
- **Dialogue boost** (Settings → Audio) makes voices easier to follow over
  music and sound effects. While it's on, the TV decodes the audio itself
  instead of passing surround audio through to a soundbar or receiver;
  passthrough works again when it's off
- **Search** across everything in one place
- Works with the two things most IPTV providers give you: an **Xtream Codes
  login** (server URL, username, password) or an **M3U/M3U8 playlist link**.
  A guide (EPG) is picked up automatically from Xtream, or from an XMLTV file
  if your provider gives you one.
- Optional: movie plots, scores and posters filled in automatically
  (see [Descriptions and artwork](#descriptions-and-artwork-optional))

## Requirements

- An Android TV or Google TV device (Onn 4K boxes, Chromecast with Google
  TV, Sony, TCL, Nvidia Shield, and most "Google TV" sticks and boxes)
  running Android 6.0 or newer
- A playlist from an IPTV provider — that's the server URL / username /
  password, or the M3U link, they gave you

> Not supported: Stalker Portal, Jellyfin, Plex or Dispatcharr as playlist
> sources. If your provider only offers one of those, OndaTV can't read it yet.

## Installing

### Option 1 — Install the APK directly

1. On your computer or phone, open the
   [Releases page](https://github.com/chopperbro1/OndaTV/releases) and
   download the latest `OndaTV-x.x.x.apk`.
2. Get the APK onto your TV — any of these works:
   - put it on a USB stick and open it with a file manager app on the TV
   - upload it to Google Drive / Dropbox and open it from there
   - `adb install -r OndaTV-x.x.x.apk` from a computer, if you use adb
3. The first time Android asks, allow "Install unknown apps" for the app
   you're installing from (file manager, browser, etc.), then confirm.

### Option 2 — Automatic updates with Obtainium (recommended)

[Obtainium](https://obtainium.imranr.dev/) is a free app that installs apps
straight from GitHub and keeps them up to date. Once you're set up, every new
OndaTV release shows up on your TV and updates with one click.

1. On your TV, install Obtainium from
   [obtainium.imranr.dev](https://obtainium.imranr.dev/) (same APK sideload
   steps as above).
2. Open Obtainium → **Add App**.
3. In the **App Source URL** box, paste:
   `https://github.com/chopperbro1/OndaTV`
4. Leave the settings at their defaults and tap **Add**.
5. Open OndaTV from Obtainium's list and tap **Install** (first time) or
   **Update** (whenever a new release appears).

That's the whole maintenance story: when a new version is released here,
Obtainium tells you and updates the app — no settings, no re-downloading.

### Upgrading from an older install

New versions install straight over the old one (same signature), keeping your
playlists, favourites and watch progress. If you installed a copy of OndaTV
from somewhere other than this repo, uninstall it first — Android refuses to
update between different signatures.

## Getting started

1. **Open OndaTV** on your TV. The first screen is playlist setup.
2. **Enter your provider's details**, choosing whichever your provider gave you:
   - **Xtream Codes** — the server URL, username and password. This is the
     login form most providers send in an email titled "your subscription".
   - **M3U / M3U8** — just the playlist link (a URL ending in `.m3u` or
     `.m3u8`, or any link your provider calls "playlist").
3. Wait for the **first sync**. Large playlists take a few minutes the first
   time — the app is writing tens of thousands of entries into a local copy so
   everything is instant afterwards. Everything is stored on the TV itself.
4. Start watching: **Home** for the main sections, **Guide** for the live TV
   grid, **Search** to find anything.

### Typing on a TV is painful — use your phone

On the playlist setup screen the app can show a web page on your phone or
laptop: both the TV and the phone need to be on the same Wi-Fi network, and
the address shown on the TV screen is typed into the phone's browser. You can
enter (and later change) your playlist login and app settings there instead of
picking letters out with the remote.

## Descriptions and artwork (optional)

Most providers send a title and nothing else. OndaTV can fill in plots, scores
and posters for movies and series from two services. Both give out free API
keys that you request yourself — none is bundled:

- **Films** — [The Movie Database](https://www.themoviedb.org/settings/api)
  (use the "API Key (v3 auth)" value)
- **Series** — [TheTVDB](https://thetvdb.com/dashboard/account/apikeys)

You can enter them during first-time setup (on the TV or its phone page), or
later under **Settings → Descriptions and artwork**. Without keys, nothing
changes and nothing is requested. The provider's own description always wins
where it has one.

## Troubleshooting

- **"Wrong credentials" or the playlist fails to load** — retype the login
  exactly as your provider sent it (Xtream logins are case-sensitive, and the
  server URL usually does *not* include `http://` twice or a trailing slash).
  If the provider's own app also fails, it's the provider, not OndaTV.
- **"Too many connections" or everything after the first stream fails** — most
  IPTV accounts allow **one device at a time**. OndaTV limits itself to one
  connection for this reason; check whether another device (or another app on
  the same TV) is still streaming.
- **Guide is empty** — if you connected by M3U link, your provider also needs
  to give you an XMLTV/EPG link for the guide; without it there are no
  programme times to show.
- **Channel plays a clip or an error page instead of the channel** — some
  providers only serve their streams to apps they recognise. OndaTV identifies
  itself as a standard player, but a few providers whitelist only their own
  apps.
- **App seems frozen during first sync** — it isn't. Big playlists take a
  while the first time. Subsequent syncs are much faster.

## Licence and content

OndaTV is free software under the **AGPL-3.0** — see
[LICENSE](LICENSE) and [NOTICE](NOTICE). It ships no content: no channels, no
playlists, no provider credentials and no way to find any. You supply your
own, and you're responsible for having the right to use it.

## Contributors

- **chopperbro1** — creator and maintainer
- **Hermes Agent** ([Nous Research](https://nousresearch.com)) — app
  development, packaging and release automation
- **GLM-5.3 Flash** ([Z.ai](https://z.ai)) — the model that drove the Hermes
  Agent work on this repository
- **Claude Code** ([Anthropic](https://www.anthropic.com)) — feature
  development, including the dialogue boost
- **Antigravity** (Gemini Neon, Google —
  [google-antigravity](https://github.com/google-antigravity)) — coding,
  including the onboarding API-key inputs and the audit fixes
- **DeepSeek V4.1 Flash** ([DeepSeek](https://github.com/deepseek-ai)) — the
  model behind the Hermes Agent work on the releases, audit and fixes

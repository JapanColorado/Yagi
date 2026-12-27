# Privacy policy

Yagi does not collect, store or send any personal data to its developer. It has no accounts, no analytics, no crash reporting, no advertising and no server of its own.

## What stays on your device

Your subscriptions, queue, playback history, bookmarks, downloads, ad-detection results and settings are stored only on your device. Database and OPML exports are written only where you choose to save them.

## Who the app talks to

Yagi only connects to other services to do what you ask it to:

- **Podcast publishers and their hosts:** fetching feeds, episodes, cover images, chapters and transcripts. These requests come from your device, so those servers see your IP address, as with any download.
- **Podcast search:** what you type in the search box goes to the directories that answer it: Apple's iTunes Search API, Podcast Index and fyyd. Browsing top lists also uses Apple's iTunes API.
- **Synchronisation, only if you set it up:** gpodder.net or your own Nextcloud server, with the credentials you enter.
- **Hugging Face (huggingface.co), once, for ad skipping's speech model:** with "Listen for ads the hosts read" on (Settings > Ad skipping, the default), the app downloads a 74 MB speech-recognition model from huggingface.co, which hands the download to its delivery network (hf.co), the first time it needs it (on Wi-Fi, unless you switch the setting on yourself), and again if an update of the app changes the model. Recognition then runs on your device; no audio leaves it.
- **Anthropic, only if you enter your own API key** (Settings > Ad skipping > Claude API key): to find ads, the podcast's title, the episode's title, its show notes and the text of the episode's transcript (the published one, or the one your phone made) are sent to Anthropic's Claude API, under your Anthropic account and its terms. Nothing else is sent, and nothing at all for episodes without a transcript. Without a key, transcripts are read on your device. The key is kept out of the app's settings export and device backups.
- **Your own Claude sync server, only if you set it up** (Settings > Sync & backup > Claude sync, off until you enter a server URL and a token): Yagi uploads a summary of your library to that server so that Claude can read it there, and fetches changes Claude queued (subscribe, unsubscribe, playlists and what is in them, played state, favorites, hiding, ratings, bookmarks) to apply them. The summary lists your podcasts (title, author, feed and web address, a short plain-text excerpt of the description, tags), every episode of the podcasts you subscribe to and the episodes of other podcasts that you played, saved, bookmarked or downloaded (title, addresses, dates, duration, played state and position, whether you hid it, your thumbs up or down, a short plain-text excerpt of the show notes for recent episodes and those you used, and the address of the episode's published transcript, if any), your playlists (their names and episodes), your bookmarks with their notes, and a log of your listening sessions (when, which part of the episode, for how long, and whether you finished it). It never includes transcript text, downloaded files, your settings or any other credentials. It is sent with the token you entered, to the server you entered, on app start, a few minutes after changes, about every six hours, and when you tap Sync now. The token is kept out of the app's settings export and device backups. Clearing the token turns this off; what was already uploaded stays on your server until you delete it there.

## Bug reports

Settings > About & support > Report bug writes the app's log to a file and opens your device's share sheet, so you can decide where (if anywhere) it goes, then opens a new issue on GitHub. Nothing is sent automatically. Web addresses in the log are cut down to the site name before it is shared, so private feed links and their access tokens stay out of it, but GitHub issues are public: read the log before attaching it.

## Contact

Questions about this policy go in the [issue tracker](https://github.com/JapanColorado/Yagi/issues).

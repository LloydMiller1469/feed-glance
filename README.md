# Feed Glance

A calm, simple feed reader for Android: follow the sites you like, find new ones, and read their stories in one clean list, without an algorithm deciding what you see. Built in the same Material You style as Solar Glance.

## Download

**[Download the latest APK](https://github.com/LloydMiller1469/feed-glance/releases/latest/download/FeedGlance.apk)**

1. Open the link on your Android phone (Android 8 or newer) and download the file.
2. Open it. Android will ask you to allow installs from your browser or Files app: allow it. You may also see a Play Protect warning about an unknown developer; that's normal for apps installed outside the Play Store.
3. Open **Feed Glance**, go to **Discover** and follow a few sites.

Settings, About and updates tells you when a newer build is out.

## What it does

- **Today:** new stories from all your feeds, newest first, with the top story as a large card. Switch between Unread and All.
- **Discover:** paste any website's address and Feed Glance finds its feed, search for sites by name, or browse topics. You can also share a page from your browser to Feed Glance to follow that site.
- **Your feeds:** everything you follow, in folders, with unread counts. Hold a feed to rename it, move it to a folder, mark it all read, choose when its stories are marked read, or unfollow.
- **Saved:** stories you've kept for later.
- **Reading:** a clean page with pictures, captions and videos. Tap a picture to see it full screen (pinch to zoom, swipe between pictures). If a feed only sends a summary, Feed Glance fetches the full article from the site.
- **Marking as read:** stories are marked read when you open them, or as you scroll past (optional). Swipe right to mark read or unread, swipe left to save. "Mark all read" can be undone. Old unread stories can be marked read automatically after a day, a week or a month.
- **Pictures and video:** load pictures always, only on Wi‑Fi, or never; play videos in the article or in their own app.
- **Your list, your phone:** no account. Everything stays on your phone, and you can import or export your feeds as an OPML file to move to or from another reader.

Supports RSS, Atom and JSON Feed, including YouTube channels, Reddit communities, Substack and Medium.

## How it's built

Kotlin with Android views and Material Components, like Solar Glance. Every push to `main` is built by GitHub Actions, opened on an Android emulator with sample stories (a crash stops the release), and published as the `latest` release.

Builds are signed with the key in `app/release.jks.enc`, which only the `SIGNING_PASSPHRASE` repository secret can unlock. Without the secret, builds still run but aren't published.

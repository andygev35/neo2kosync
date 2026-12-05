# Neo2KOSync

Pushes NeoReader (Boox) reading progress to a KOSync server.

## How it works
- Reads the Onyx library through the exported provider
  `content://com.onyx.content.database.ContentProvider/Metadata`
  (`nativeAbsolutePath`, `progress` as "465/10000").
- NeoReader only writes progress when the book pauses (screen lock, leaving the book), so the
  service syncs a few seconds after screen off / unlock, plus on provider change notifications.
- Document id: KOReader's partial MD5 of the file (or md5 of the filename, optional).
- Percentage is exact. The `progress` string is a paragraph-level xpointer for EPUBs
  (e.g. `/body/DocFragment[14]/body/div[3]/p[25].0`, chapters weighted by text length;
  see `tools/xpointer_ref.py`) and a page number for other formats.
- First run records a baseline only; it never uploads your whole library.

## Live push (accessibility service)
Boox turns Wi-Fi off the instant the screen sleeps, so a push at screen-off cannot reach the
server. The page watcher reads NeoReader's footer ("26/629") and pushes ~6 s after you stop
turning pages, while Wi-Fi is still up. Enable it under Settings > Accessibility > Neo2KOSync
page watcher. The screen-off / reconnect push stays as a fallback.

## Build
Push to GitHub; the `build` workflow uploads `neo2kosync-debug-apk`. Sideload it:
`adb install -r app-debug.apk`

## Setup on the device
1. Open the app, enter server URL, username, password, tap Save and start.
2. Tap Grant all-files access and allow it (needed to hash book files).
3. Tap Test login.
4. Exempt the app from battery optimisation so the service is not killed.
5. Read, lock the screen, wait a few seconds, check the status line.

## Verify the hash before trusting it
`python3 tools/partial_md5.py book.epub` and compare with the document hash KOReader stored
on your server for the same file.

## Not done yet
- Pull (server -> NeoReader): NeoReader's real position is not in the library row.
- Exact position in KOReader: paragraph-level at best, since NeoReader and KOReader paginate differently.

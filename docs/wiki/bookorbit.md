# Optional bookOrbit sync

[User guide]([README.md](https://github.com/juev/perigee/wiki)) · [Custom CSS](custom-css.md)

Connect Perigee to a [bookOrbit](https://github.com/bookorbit/bookorbit) server you or someone you trust runs. Perigee does not provide a hosted account. You can skip setup and keep reading local books, taking notes and using bookmarks normally. OPDS catalogues can be used independently.

## Connect a device

1. In the library menu open **⋮ → bookOrbit server** (**Сервер bookOrbit**).
2. Enter the base address you use to open bookOrbit in a browser, for example `https://books.example.com`. Do not enter an OPDS feed URL. Prefer HTTPS; plain HTTP does not protect passwords or reading data in transit.
3. Choose **Sign in** with your bookOrbit account or **Sign in with SSO** if the server offers it. Finish SSO in the browser and allow it to return to Perigee if Android asks which app should open the callback.
4. Look in **Account and syncing**. Browsing the server and syncing reading are separate: bookOrbit uses its KOReader device integration for sync. Enable device syncing in the server's KOReader settings if asked, and enter the separate **KOReader sync password** if required. If the app reports missing permissions, ask your server administrator to allow reading-device sync for your account.
5. Download a book from the server or use a local copy of the exact same file. On the other device, connect to the same account and open the same file. Read a little, then open the book on the other device to check for a position offer. If it already shows the same position, no offer is needed.

## What goes where

| Item | Behaviour |
| --- | --- |
| Reading position | Sent and received. A position found on another device is offered, not applied automatically. Choose **Go there** or **Stay here**. If you go there, the reader's return control takes you back to your old place. |
| Highlights with notes and bookmarks | Exchanged for matched books. EPUB has the best correspondence with the bookOrbit web reader. Do not rely on an exact web position or mark exchange for other formats; for example, FB2 web progress can be approximate and an FB2 bookmark can remain local if the server refuses it. |
| Status, rating and review | Synced for matched books. Perigee's local shelves have fewer statuses than bookOrbit; the server view can show statuses that have no local shelf. |
| Reading activity | Timed page reads go to bookOrbit's reading statistics when confirmed; they are also kept on the device. |
| Book files | Browse **Home**, **Catalogue** and **Collections** on the server and download titles you want offline. Local book files are not uploaded automatically. Use **Send to the server** from a book's menu (or select multiple books to send them together) if desired and permitted. |
| Appearance and local library organization | Not synced. Use the [local library backup](README.md#back-up-or-move-your-library) to move CSS and other supported reading settings. |

## If syncing does not work

- **You can browse, but reading does not sync:** check the message in **Account and syncing**. Being signed in is not the same as having permission for device sync. Resolve a disabled integration, missing or incorrect KOReader password, or a version the app says it does not support.
- **The book is similar but not matched:** a title or cover match is not enough. Different formats, conversions or editions may have different files. Download the server copy or explicitly send your edition if you want it there.
- **The progress line shows a pending sync icon:** open the reader menu to see whether changes are waiting or the app needs a new sign-in. Perigee retries when the server is reachable. In the bookOrbit area you can pull down to sync; check the account screen for the last successful sync. Android can defer background work.
- **No position offer:** make a real page turn on the other device, let it sync and reopen the matched book. The same position is not offered twice just because its page number changed under a different font or layout. If you have a pending offer, choose what to do with it. Check both devices' clocks if ordering seems wrong.
- **Going offline or signing out:** downloaded books stay on the device and remain readable. Signing out removes the connection, not the books. Sync is not a substitute for a backup; before clearing storage, uninstalling or deleting a book, check that unsent local changes and the actual files are safe.

See the [bookOrbit specification](../specs/sync-bookorbit.md) for the implementation details and [Privacy](../privacy.md) for what Perigee sends to a connected server.

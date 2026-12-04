# Perigee user guide

Perigee is a paginated e-book reader for Android 11 and later. It uses crengine, the layout engine used by KOReader, for features such as book-language hyphenation, justified text and footnotes at the bottom of the page. It opens local books without a network connection or sign-in. [bookOrbit sync](bookorbit.md) is optional.

- [Getting started](#getting-started)
- [Library and OPDS](#library-and-opds)
- [Reading and navigation](#reading-and-navigation)
- [Appearance and reading aloud](#appearance-and-reading-aloud)
- [Back up or move your library](#back-up-or-move-your-library)
- [Connect and sync with bookOrbit](bookorbit.md)
- [Customize book pages with CSS](custom-css.md)

This guide uses the newer menu layout. If you don't see a command, check for an update. Some features reach stable releases after they first appear in a release candidate. The CSS guide also gives the older path to the editor.

## Getting started

1. Install from [Google Play](https://play.google.com/store/apps/details?id=org.evsyukov.perigee) or use the signed APK from [GitHub Releases](https://github.com/juev/perigee/releases). See [installation options](../../README.md#installing) for Obtainium and manual installation.
2. In the library, tap **Open a book** and select a file in Android's file picker. To add a folder instead, use the library menu **⋮ → Folders with books → Add a folder** and grant access to that folder. Perigee scans its subfolders too.
3. Tap a book to read it. Swipe to turn the page, or tap the centre to show the reading controls. Your place is saved locally when you leave.

Perigee reads DRM-free EPUB, FB2 (including `.fb2.zip`), FB3, older MOBI (not KF8/AZW3), TXT, RTF, DOC, DOCX, ODT, HTML and CHM. It is not a PDF or DjVu reader. EPUB and FB2 have the broadest test coverage.

## Library and OPDS

- **Files from other apps:** use Android's **Share → Perigee** or **Open with → Perigee** when offered. Single-file import opens the book and keeps a private reading copy without changing the source. If Perigee isn't offered by the file manager, use **Open a book** in Perigee instead.
- **Organize:** select a shelf (such as **Reading**, **To read**, **Favourites**, or **All books**) or browse by author, series or collection. Search by title, author or series, sort the list, or switch to a grid of covers. Use a book's menu to see its details, set its status or add it to collections. In newer versions **Correct book details** edits library metadata without modifying the file.
- **Missing books:** switch to **All books**, leave the current author, series or collection, and clear search. For a book stored in a folder, check the folder is still accessible and use **Look for new books**. For a single book, try **Open a book** to see any import error. Different paths to the same file don't create separate reading records.
- **OPDS:** open **⋮ → Catalogs (OPDS)**, open the suggested catalogue or add a catalogue's OPDS feed URL. Perigee supports OPDS 1.x and 2.0. Search when the feed offers search; otherwise browse its categories. Download a book to the library. Use **Choose a folder for downloads** if you want to keep downloads in a folder you manage. OPDS is for finding and downloading books, not for syncing reading progress.
- **Reading statistics:** in versions with this command, open **Reading statistics** from the library menu for local reading time, page views, finished books and a per-book breakdown. It works without bookOrbit.
- **Delete carefully:** **Delete from the device** removes the local record and file in the selected folder or app storage, not just its listing. It doesn't delete the book from bookOrbit, but local marks not already backed up or synced can be lost. Read the confirmation before proceeding.

## Reading and navigation

| To do this | Use this control |
| --- | --- |
| Turn pages | Swipe, tap a configured page-turn zone, or use volume keys if enabled. Settings can change which gestures and buttons turn pages. |
| Open the controls | Tap the centre of the page. The bars show Settings, Search, Contents, the position slider and the bookmark button. |
| Jump to a chapter, bookmark or highlight | Open **Contents**, then select the **Contents**, **Bookmarks** or **Quotes** tab. Select an entry. Use the return arrow to go back to the last place you jumped from. |
| Find words in the book | Tap **Search** on the reader's top bar, enter the words, and choose a result. |
| Highlight or add a note | Hold a word, adjust the selection handles, then pick a colour or **Note**. Tap an existing highlight for its actions. The selection can also be copied, shared or sent to an installed translation or dictionary app. |
| Mark a page | Use the bookmark button in the bottom bar. The top-right corner is a shortcut when enabled. |
| Export highlights | In newer versions, open **Contents → Quotes → Export quotes** to save the book's quotes and bookmarks as Markdown. |

## Appearance and reading aloud

Tap the centre, then the gear (**Settings**). Start with the built-in controls before reaching for CSS:

- Choose a day, night, OLED or sepia palette. Adjust font family, size and weight, line spacing, alignment, paragraph spacing, indent and hyphenation where available. Try left alignment or enable hyphenation if justified lines have conspicuous gaps.
- **Reading setup** previews page size, spacing and appearance on the actual book; **Appearance profiles** lets you save and switch between named combinations. Profiles do not include custom CSS. Use **Book formatting** to override only the book properties you want to ignore, rather than disabling all its formatting.
- **Book formatting → Show footnotes at the bottom of the page** is on by default. Turn it off to read a marked footnote in a popup when you tap its reference. Close the popup without losing your place.
- **Screen and controls** gathers tap zones, landscape page count, progress line and day/night options. Turn **Two pages in landscape** off for one full-width page. Try the optional reading ruler if it helps you keep your place on a line.
- **Read aloud** uses your device's Android TTS by default. Choose an installed voice in the speech settings and use the playback controls. It can continue with the screen off and optionally highlight the spoken sentence. The optional **External TTS (OpenAI format)** sends text to the speech server you configure; use device TTS if you don't want text sent to that server.
- Use [Custom CSS](custom-css.md) for a narrower change such as larger chapter titles, smaller code, centred verse, or different link formatting.

## Back up or move your library

In versions with **Export library** and **Restore library**, use these commands in the library menu. Keep both the exported ZIP and a separate copy of your actual book files. The ZIP stores library records, positions, marks, covers and reading settings including custom CSS; it does **not** include book files, folder permissions or server credentials.

On the receiving device, export anything you need to keep first: **Restore library** replaces existing records, catalogues and reading settings and signs out of bookOrbit there. Add the same book files or folders again so Perigee can match them to the restored records. Re-enter any catalogue passwords and reconnect to bookOrbit or an external speech server only if you use them.

For implementation details see the [reader](../specs/reader.md), [library](../specs/library.md) and [OPDS](../specs/opds.md) specifications. For network and data use, see [Privacy](../privacy.md).

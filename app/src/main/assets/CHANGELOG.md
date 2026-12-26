## 1.0.8

- Fixed: pages in AVIF and JPEG XL were not translated, and the app said that they had no text
- One message per selection, and it says so when a page could not be read
- Drawn cries such as "AAAAA" are left as they are more often

## 1.0.7

- Translations are lettered in a comic font, fitted to the shape of the bubble, and larger
- More of the drawing stays: mostly only the original's letters go, and fewer texts get a white box
- Far fewer missed or mixed-up lines, above all in long strips and stylised lettering
- Faster: pages are read on the phone's graphics chip, which makes the download larger
- Better wording with your own free Gemini key (Settings → Translation)
- A reader button that keeps a misread page, so that you can report it
- Fixed: the app closed when you left it from the translation settings

## 1.0.6

**Back up first** (Settings → Data and storage): the first start converts your library, and that can't be undone.

- Built on Mihon's newest code: an experimental high quality reader, auto scroll, chapter thumbnails, faster page loading
- Translation works in the high quality reader, with results in the bottom panel
- Manga no longer turns into a webtoon by mistake; fix a series that already did under Reading mode → Revert to default
- A Cloudflare error has an "Open in WebView" button
- An optional debug log for reporting problems (Settings → Advanced)
- Extensions built for the old library 1.4 no longer load: update them

## 1.0.5

**Back up first** (Settings → Data and storage): the first start converts your library, and that can't be undone.

- Built on Mihon 0.21: much faster with big libraries, pages load ahead
- Extensions from a repo you removed can be swapped for the same one from your repos, so they update again
- Translation: a re-translated bubble replaces its box, letters at the edges aren't cut off, watermarks don't show up as boxes
- Choose which buttons the reader's bottom bar shows
- What's new in About, Check for updates on the More screen

## 1.0.4

- About → What's new shows these notes in the app
- Check for updates is on the More screen
- From Mihon 0.20.3 and 0.20.4: category filters on Updates and Upcoming, and the reader no longer loads forever

## 1.0.3

- A new recognition engine, PaddleOCR, for every language except Japanese: it reads stylised lettering much better
- Fix a bad reading yourself: edit or dictate the text in the bottom panel
- Retry a bad block on Google Vision, Azure or Gemini, with your own keys and a monthly cap
- Smaller download: one build per processor, about 65 MB instead of 94 MB

## 1.0.2

The first releases under the MangaLens name: its own icon, its own updater, and
selective import of backups from Mihon-family apps.

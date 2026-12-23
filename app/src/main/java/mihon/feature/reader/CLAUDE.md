# mihon/feature/reader — reader additions outside translation (AI context)

> 🔁 **Changed files here? Update this doc in the SAME change**: the self-update rule in [`AGENTS.md`](../../../../../../../AGENTS.md). Non-obvious "why" → [`decisions.md`](../../../../../../../.agent/context/decisions.md). Map of everything: [`.agent/INDEX.md`](../../../../../../../.agent/INDEX.md).

Fork-only: edit freely. The reader itself is upstream's
([`features/reader.md`](../../../../../../../.agent/context/features/reader.md));
translation has its own folder, [`../translate/`](../translate/CLAUDE.md).

| File | Main pieces | Responsibility |
|------|-------------|----------------|
| `WebtoonDetection.kt` | `WebtoonDetection.isStripSource`, `opensAsStrip`, `voters`, `decide`, `describe`, `log`; `switchedBySource`; `PageSize`, `WebtoonVerdict`; `announceWebtoonSwitch` | Whether a series with no reading mode of its own is a webtoon. One from webtoons.com is, by its source's host, before a page is seen (`switchedBySource`, called in `ReaderViewModel.init`). Else pages 1–5 vote, two tall ones (≥ `TALL_RATIO` 2.5) switch, one wide one vetoes. Pure; `ReaderViewModel.maybeAutoDetectWebtoon` measures the voters, logs through `log` (INFO, tag `WebtoonDetection`) and calls `announceWebtoonSwitch` (a toast) after switching. Tests: `app/src/test/java/mihon/feature/reader/WebtoonDetectionTest.kt`. |
| `LongStripFlash.kt` | `LongStripFlashPreferences`, `LongStripFlashGraph`, `shouldFlashOnPageChange`, `LongStripFlashCheckbox`, `longStripFlashPreference` | The e-ink "flash on page change" is skipped in a long strip (`WebtoonViewer`, or a `WebGpuViewer` with `isContinuous`), where the page number changes at every image seam, unless the user turns "flash in long strip" on. `ReaderActivity` asks `shouldFlashOnPageChange` on each page change; the checkbox sits in the reader dialog's General tab, the switch in Settings → Reader → E-Ink. |

## Rules here

- **The upstream files get one call each**: `ReaderActivity` (the flash check),
  `GeneralSettingsPage`, `SettingsReaderScreen`. Logic stays here.
  `ReaderViewModel` keeps only the page measuring of `maybeAutoDetectWebtoon` and
  the call to `switchedBySource`.
- **Webtoon detection never switches on one page** and never on a page with
  index 0. A switch is saved for the series, so a false one costs every later
  chapter; a missed one costs one tap in Reading mode
  ([`decisions.md`](../../../../../../../.agent/context/decisions.md)).
- The preference key `pref_reader_flash_long_strip` is persisted; never rename it.
- **A new long-strip viewer must be added to `isLongStrip`.** It goes by viewer
  type, and the WebGPU strip shares no type with `WebtoonViewer`: missing it is
  how that strip flashed at every seam
  ([`defects.md`](../../../../../../../.agent/context/defects.md) → DEF-9).

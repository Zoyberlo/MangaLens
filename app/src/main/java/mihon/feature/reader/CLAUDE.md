# mihon/feature/reader — reader additions outside translation (AI context)

> 🔁 **Changed files here? Update this doc in the SAME change**: the self-update rule in [`AGENTS.md`](../../../../../../../AGENTS.md). Non-obvious "why" → [`decisions.md`](../../../../../../../.agent/context/decisions.md). Map of everything: [`.agent/INDEX.md`](../../../../../../../.agent/INDEX.md).

Fork-only: edit freely. The reader itself is upstream's
([`features/reader.md`](../../../../../../../.agent/context/features/reader.md));
translation has its own folder, [`../translate/`](../translate/CLAUDE.md).

| File | Main pieces | Responsibility |
|------|-------------|----------------|
| `LongStripFlash.kt` | `LongStripFlashPreferences`, `LongStripFlashGraph`, `shouldFlashOnPageChange`, `LongStripFlashCheckbox`, `longStripFlashPreference` | The e-ink "flash on page change" is skipped in a long strip (`WebtoonViewer`, or a `WebGpuViewer` with `isContinuous`), where the page number changes at every image seam, unless the user turns "flash in long strip" on. `ReaderActivity` asks `shouldFlashOnPageChange` on each page change; the checkbox sits in the reader dialog's General tab, the switch in Settings → Reader → E-Ink. |

## Rules here

- **The upstream files get one call each**: `ReaderActivity` (the flash check),
  `GeneralSettingsPage`, `SettingsReaderScreen`. Logic stays here.
- The preference key `pref_reader_flash_long_strip` is persisted; never rename it.
- **A new long-strip viewer must be added to `isLongStrip`.** It goes by viewer
  type, and the WebGPU strip shares no type with `WebtoonViewer`: missing it is
  how that strip flashed at every seam
  ([`defects.md`](../../../../../../../.agent/context/defects.md) → DEF-9).

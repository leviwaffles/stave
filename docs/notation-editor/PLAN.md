# Stave Compose — Notation Editor Plan

Status: **draft for review** (step 0). Nothing below is built yet.
Owner decisions needed are collected in [§10](#10-decisions-needed-before-phase-1).

---

## 1. What exists today (and what this plan reuses)

Stave is a single-module Android app (`:app`, package `com.stave`):

| Area | Today | Reused for the editor |
|---|---|---|
| Language / UI | Kotlin 2.4, Jetpack Compose (BOM 2026.09), Material 3 heavily customised | Same. No second UI stack. |
| Build | AGP 9.4 with built-in Kotlin, KSP, Gradle 9.8, JDK 21 toolchain, minSdk 26, target 37 | New modules follow the same toolchain. |
| Architecture | MVVM, Hilt, coroutines + Flow, repositories over Room | Editor ViewModel + repositories; the music model itself is a pure-Kotlin module. |
| Navigation | Navigation-Compose 2.10, type-safe `@Serializable` routes, `SharedTransitionLayout` | New `EditorRoute(scoreId, mode)`. |
| Design system | `StaveTheme` (cream `#FCFBF4` / ink, dark mode, user accent from 13 choices, launcher accent sync), IBM Plex Mono everywhere, 8dp corners, spring-only motion (`StaveMotion.calm/snappy/lively`), `rememberHaptics()` | The Input Deck, pickers and top bar use these tokens. Music glyphs use Bravura; text stays Plex Mono. |
| Persistence | Room v5 (`ScoreEntity`, pages, setlists, collections, annotations, practice, recordings), files under `files/scores/<uuid>/`, DataStore settings | A composed score is a normal `ScoreEntity` (`sourceType = COMPOSED`) whose folder holds the notation document. Setlists, folders, tags, search, backups, the widget and shortcuts all work unchanged. |
| Archive | `.stave` zip (manifest + files) used for backups and sharing setlists/scores | **Conflict:** the prompt proposes `.stave` for the notation format. See §6 and decision D3. |
| Audio | `MetronomeEngine` (AudioTrack, PCM float, low latency, drift-free `ClickSchedule`), `ToneEngine`, `TunerEngine` with YIN | Metronome click and count-in reuse `ClickSchedule`; microphone entry reuses the YIN detector. Note playback is new (§5). |
| Tests | ~120 JVM/Robolectric tests, Compose UI tests with screenshots, a semantic accessibility checker (`ui/A11y.kt`) | Extended with model/engraving unit tests and Roborazzi goldens. |
| Not present | No NDK or CMake installed; the project is **not under git** | Decisions D1 and D7. |

---

## 2. Module layout

```
:app                      existing app; gains ui/notation/** (editor screens, Input Deck, renderer)
:notation:model           pure Kotlin/JVM. Score model, rational time, pitch & spelling, commands,
                          undo/redo, document (JSON) schema + migrations. No Android imports.
:notation:engrave         pure Kotlin/JVM. SMuFL metadata, layout (spacing, beaming, line breaking,
                          collisions) -> a device-independent display list. No Android imports.
:notation:io              pure Kotlin/JVM. MusicXML 4.0 (.musicxml/.mxl) and Standard MIDI File
                          import/export. Uses the XmlPullParser interface (platform on Android,
                          kxml2 in JVM tests).
:notation:playback        Android library. Event scheduling + interpretation in Kotlin;
                          SoundFont synth in C++ via the NDK (Phase 6; see D1/D2).
```

Why split: the model, layout and I/O are the bulk of the logic and must be fast to test on the JVM
(no Robolectric). The app only turns the display list into pixels and handles input.

Dependency direction: `app → playback → model`, `app → engrave → model`, `app → io → model`.

---

## 3. Data model (`:notation:model`)

### 3.1 Shape

```
NotationDocument (schemaVersion, meta, style, score)
└─ Score (id, info: title/subtitle/composer/arranger/lyricist/copyright, parts, measures timeline)
   ├─ GlobalTimeline: MeasureInfo[] (time sig, key sig*, barlines, repeats/voltas, tempo,
   │                  rehearsal marks, system/page breaks, pickup length)
   └─ Part (instrument def, name/abbr, transposition, sound)
      └─ Staff (clef changes, key-sig override for transposing parts, line count, tab/percussion kind)
         └─ MeasureContent[i] (aligned with the global timeline)
            └─ Voice[1..4] → Event[]
               Event = Chord(notes[], duration, tuplet ref, grace, stem/beam overrides,
                             articulations, ornaments, lyrics[verse], chord symbol, fingering…)
                     | Rest(duration, visible, offset)
Spanners (score-level, anchored by event ids): Tie (note→note), Slur, Hairpin, Ottava, Pedal,
          TrillLine, Glissando, Volta, TupletGroup.
```

*Key signature is global (with per-staff override for transposing instruments and atonal staves).

### 3.2 Time

- `Fraction` (Long numerator/denominator, always reduced) for all musical time: durations,
  positions, tuplet ratios. No `Float`/`Double` for musical time anywhere.
- `Ticks` at **1920 PPQ** are derived only at the edges (MIDI, playback scheduling) and checked
  to be exact (1920 is divisible by 2…128 notes and by 3, 5 tuplets; 7-tuplets and nested tuplets
  stay exact as `Fraction` and are rounded only when exported to MIDI).
- Durations: `DurationType` (breve … 128th) + dots (0–2) + tuplet context. Actual length =
  base × dot factor × tuplet ratio, all as `Fraction`.

### 3.3 Pitch

- `Pitch(step: C..B, alter: -2..+2, octave)`; `midi` is derived. Spelling is never discarded.
- `Spelling` utilities: spell a MIDI number for a key (sharps in sharp keys and C, flats in flat
  keys), enharmonic cycle (`G♯ → A♭ → F𝄪`), diatonic/chromatic transposition by `Interval`.
- Concert vs written pitch: stored at **concert pitch**; written pitch is derived per part
  from its transposition interval (keeps one source of truth; MusicXML export writes written
  pitch + `<transpose>`).

### 3.4 Identity and edits

- Every element (event, note, spanner, measure) has a stable `ElementId` (random 64-bit) so
  spanners, selection, comments and future collaboration survive edits.
- The model is immutable data classes with persistent collections; a `Command` maps
  `Document → Document` and returns its inverse (or a snapshot diff), so undo is exact.
- `UndoStack` with coalescing (e.g. consecutive Oct± on one note merge; typing text merges).
- `Cursor` (part, staff, voice, position: `Fraction`, input duration) and `Selection`
  (single element | range: start/end measure+position, staves) live in the editor state,
  not the document.

### 3.5 OMR hook (not built)

The model is independent of how notes were produced; an `origin` field on `Score` and on events
(`entered`, `imported:musicxml`, later `omr:<page,bbox>`) leaves room for camera/PDF recognition.

---

## 4. Engraving (`:notation:engrave`) and rendering (`:app`)

### 4.1 Glyphs

- **Bravura** (SIL OFL 1.1, Steinberg) — `Bravura.otf` (~0.5 MB) bundled in `app/src/main/res/font`,
  `bravura_metadata.json` reduced at build time to the glyphs we use (anchors such as
  `stemUpSE`, `stemDownNW`, bounding boxes, engraving defaults like `stemThickness`).
- Licence text added to `licenses/OFL-Bravura.txt` and the About screen.
- Rendering: Android `Typeface` + `Paint.getTextPath` per codepoint, cached as `android.graphics.Path`
  keyed by (glyph, size). Drawn through Compose `Canvas` (`drawIntoCanvas`). Input Deck buttons draw
  the same glyphs, so buttons and score match.

### 4.2 Layout pipeline

1. **Horizontal**: per measure, a segment list (clef/key/time/barline/chord-rest segments) across
   all staves; duration-proportional spacing (Gourlay-style: `space ∝ log2(duration) ratio`,
   spacing ratio from style), minimum distances, accidental/dot/arpeggio/grace widths, lyric
   stretching.
2. **Beams**: grouping from the time signature (beat groups for compound/irregular meters),
   manual break/join, slant quantised to staff positions, stem lengths ≥ 3.5 spaces.
3. **Stems & voices**: voice 1/3 up, 2/4 down when multiple voices; otherwise by middle line;
   rest offsets between voices.
4. **Accidental stacking**: standard column ordering (outermost-first zig-zag).
5. **Line breaking**: Knuth–Plass-style dynamic programme over measure widths with a
   stretch/shrink cost, respecting manual system/page breaks. Continuous view = one system.
6. **Vertical**: staff/system distances, skyline-based to avoid collisions of
   articulations, dynamics, lyrics, slurs.
7. **Curves**: ties and slurs as cubic Béziers with skyline avoidance of noteheads/articulations.
8. **Output**: a `DisplayList` per system (glyph runs, lines, Béziers, text) in staff spaces, plus
   a hit-test index (element id → bounds) used by selection and TalkBack.

### 4.3 Views and performance

- **Continuous view** (Phase 1) and **Page view** (Phase 4), switching keeps the selection.
- Incremental layout: measures carry a content hash; only changed measures re-run horizontal
  layout, and only affected systems re-break. Rendering draws visible systems only.
- Targets (checked in Phase 8 on the Galaxy S20): 200-measure orchestral score scrolls/zooms at
  60 fps; a tapped note appears in < 50 ms; audio preview < 30 ms.

### 4.4 Verovio

Not used (LGPL-3.0). Not even as a reference without your approval.

---

## 5. Playback (`:notation:playback`, Phase 6)

- **Interpretation (Kotlin)**: unroll repeats/jumps, tempo map (tempo marks, rit./accel.),
  dynamics → velocity with hairpin ramps, articulation → duration/attack, fermatas, trills/
  tremolos realised, swing. Produces a timed event list (ticks @1920 PPQ → frames).
- **Synth (C++)**: **TinySoundFont** (MIT, single header) for SF2, plus **stb_vorbis** (public
  domain / MIT) to decode SF3 samples at load. Output through **Oboe** (Apache 2.0) on AAudio for
  low latency. Built with the NDK + CMake (not installed yet — D1).
  - sfizz is **not** suitable: it plays SFZ only (not SF2/SF3) and its repository was archived in
    June 2026. FluidSynth is LGPL and would need your approval.
  - Users can import their own SF2/SF3 (SFZ import is dropped unless we revisit sfizz/FluidSynth).
- **Bundled sounds** (D2): MuseScore's `FluidR3Mono_GM.sf3` (13.8 MB; FluidR3 is MIT — licence
  file to be verified before bundling) or `MuseScore_General.sf3` (35.9 MB, MIT — over the 30 MB
  limit, so it needs your OK).
- Metronome click/count-in reuse the existing `ClickSchedule` (drift-free) inside the same audio
  callback so clicks and notes share one clock.
- Mixer: per part volume/pan/mute/solo/program.

---

## 6. Files, autosave, interchange (Phases 1 and 7)

- **Document**: `score.json` (kotlinx.serialization, `schemaVersion`, ordered migrations
  `vN → vN+1` tested with fixtures from day one) inside the score's folder
  `files/scores/<uuid>/notation/`.
- **Autosave**: the command log is appended to `journal.jsonl` on every command (cheap); a full
  snapshot is written after N commands or 5 s idle. On launch, snapshot + journal replay recovers
  after a crash. Snapshots older than the last few are thinned into a **version history**
  (time-stamped) the user can roll back to.
- **Sharing/backup**: composed scores travel inside Stave's existing `.stave` archive (a score entry
  gains a `notation/` folder). So backups, setlist bundles and restore already cover them (D3).
- **MusicXML 4.0** import/export (`.musicxml`, `.mxl`), round-trip tested on a corpus (D6).
- **MIDI** import (quantisation, voice separation) and export.
- **Exports**: vector PDF per score/part (Android `PdfDocument` with glyph paths), PNG/SVG per
  page, WAV and AAC/M4A (offline render through the synth + `MediaCodec`).
- **Library**: `SourceType.COMPOSED`; thumbnail = first system rendered off-screen after edits
  (debounced); "Composed" badge; title/composer kept in sync with score info; page text search
  indexes lyrics/text directly (no OCR needed). Opening a composed score goes to the editor in
  Read mode. "Export PDF to library" adds a normal PDF score.

---

## 7. The Input Deck (Phases 2–3)

### 7.1 Layout maths (portrait phone, 411 × 914 dp — the Galaxy S20 at default display size)

| Item | Height |
|---|---|
| Top bar | 48 dp |
| Deck: 6 rows × 36 dp + 5 gaps × 2 dp + 8 dp padding | 234 dp (25.6% of 914) |
| Score | 632 dp (69%) minus system bars |

- Row height = `clamp((0.26 × screenH − gaps − padding) / rows, 32dp, 36dp)` (48 dp max on tablets).
- Widest rows have 12 cells: `(411 − 11 × 2) / 12 = 32.4 dp` → meets the 32 dp minimum on this phone.
- The deck is a custom `Layout` that measures cells exactly (no `Row` weights rounding into
  overflow), so rows can never wrap or scroll; a golden test asserts it for every size class.
- Cells: full-cell touch area, Bravura glyph centred, text only where no glyph exists (e.g.
  "Oct−", "+bar"). Long-press accelerators (extended dynamics, after-grace) are announced to
  TalkBack as custom actions.

### 7.2 Behaviour

- Step-time entry, chromatic row spelled by the key at the cursor, in-key emphasis, last pitch
  highlight, nearest-octave rule (within a tritone), chord mode, rests, dots, barline splitting
  into tied notes, rest padding with correct grouping, Insert vs Overwrite.
- Select mode: same buttons, acting on the selection.
- Pickers (key, time, tempo, text, tuplet custom, extended dynamics) replace the deck in place,
  same height, score updates live.
- Landscape: chromatic strip along the bottom (44 dp); R1+R3 left rail, R4–R6 right rail.
- Expanded width (`WindowSizeClass`): R1+R3 and R4+R5 merged, buttons up to 48 dp; foldables
  reflow without losing the cursor (cursor lives in the ViewModel).
- Read/Edit toggle animates the deck height with `StaveMotion` springs; the score viewport
  resizes, and auto-scroll keeps the cursor above the deck.

---

## 8. Phases and acceptance criteria

Each phase ends with: builds, all tests pass, installed and checked on the S20, short summary,
pause for review. **No control appears before it works end to end.**

### Phase 1 — Foundation
- `:notation:model`: Fraction, durations/dots/tuplets, Pitch & spelling, Score/Part/Staff/
  Measure/Voice/Event, ElementIds, command framework + undo/redo + coalescing, JSON schema v1
  with migration harness, autosave journal + snapshot + crash recovery.
- Bravura pipeline: font + reduced metadata, glyph path cache, metrics in `:notation:engrave`.
- Single-staff Continuous view rendering: clefs, key & time signatures, notes (stems, flags,
  ledger lines, accidentals, dots), rests, barlines; pinch-zoom and scroll.
- Library: "New score" (single staff, choose clef/key/time/tempo) creates a COMPOSED score that
  opens in a **Read-mode** viewer; rename/delete/backup via the existing library.
- **Accept**: unit tests for Fraction, durations/tuplets, spelling/respelling, every command + undo;
  golden tests of the engraved samples; a created score survives app kill (crash-recovery test).
- Note: Phase 1 has no input UI yet (that's Phase 2), so the visible feature is "create a score
  and view it". To make the viewer worth checking, Phase 1 includes a small built-in sample.

### Phase 2 — The Input Deck (R1–R3)
- Adaptive deck (portrait, landscape, tablet, short screen), top bar items that work in this
  phase only (back, title, undo, redo, mode, Insert/Overwrite, Read/Edit).
- R1 durations (+ dots, rest, tuplet 3/5/6/7/custom), R2 chromatic keys with key-aware spelling
  and audio preview (simple preview synth in Kotlin until Phase 6), R3 octave, respell,
  accidentals, chord, tie, slur, grace.
- Step-time entry, nearest-octave rule, chord mode, barline splitting, rest padding, Select mode,
  direct staff tap with loupe, drag-to-repitch.
- **Accept**: goldens prove the 26% budget and no wrap/scroll at 360, 411, 600, 840 dp widths and
  short screens; TalkBack names/state for every button; entry latency measured < 50 ms on the S20.
- **Done 2026-10-23.** Deck goldens at 360/411/600/840 dp, a short screen and landscape assert the
  budget, row count and cell sizes; the accessibility checker passes on the editor; entry measured
  5–28 ms (median ~7) from tap to new layout on the S20 in an optimised build. How each control
  behaves in Note input and Select mode is specified by `EditorSessionTest`.

### Phase 3 — Notation breadth (R4–R6)
- Articulations/ornaments, dynamics + hairpins (+ extended picker), voices 1–4, clef/key/time
  (pickup, irregular, additive), barlines, repeats/voltas/jumps, tempo, text, lyrics (verses,
  hyphens, extenders), chord symbols (parse/validate/transpose), rehearsal marks, insert/delete
  measures; cut/copy/paste, transpose, swap voices, flip, reset layout.
- **Done 2026-10-23.** R4–R6 on the deck (portrait 6 rows, tablet 4, landscape second rail), pickers
  in the deck's place, a selection toolbar in Select mode. Rebarring on meter/pickup changes, paste-to-fit
  (×½, ×2, ×¼, ×4), transpose chromatic/diatonic/with keys. Not yet: ottava, pedal, glissando,
  phrasing slurs, two-note tremolo, manual beam break/join, mid-bar clef changes (later phases).

### Phase 4 — Engraving quality
- Page view, Knuth–Plass line breaking, manual breaks, collision avoidance, beam slants, slur/tie
  shaping, style settings; incremental layout; performance pass on the S20.
- **Done 2026-10-27.** Page view with justified lines, title frame, bar and page numbers; manual
  line/page breaks; score setup (details + page style). Bars and whole lines are cached, and
  Overwrite rebuilds only the bars it touches. On the S20 (optimised build, 256 busy bars) a note
  appears in 24–42 ms in continuous view and ~38 ms median in page view (a few reflows up to ~85 ms).
  Not yet: dragging staves or per-line spacing by hand, parts (Phase 5).

### Phase 5 — Multi-instrument
- Instrument library (ranges, transpositions, clefs, sounds), templates (solo … orchestra),
  concert pitch toggle, out-of-range colouring, grand staff, cross-staff, percussion + drum map,
  linked tab, parts with independent layout.
- **Done 2026-10-27.** Library of ~42 instruments (ranges, transpositions, clefs, General MIDI
  sounds) and 12 templates from solo to orchestra; New score picks a template or one instrument.
  Staves stack with names, brackets, braces and joined bar lines; transposing parts show written
  pitch unless concert pitch is on; notes outside the comfortable range turn amber, outside the
  professional range red. Notes can cross to the next or previous staff of a part. The drum kit uses
  a 12-sound map with its own deck keys and noteheads. Guitar and bass can show tab under the staff.
  Score setup lists the instruments (reorder, rename, change, remove, add); the ⋮ menu shows any
  part on its own, with its own page style and breaks. Not yet: drum map editing, tab entry by fret,
  linked parts that differ from the score (cue notes, multi-rests), staff hiding in empty systems.
  Checked on the S20 2026-10-27: rock band template with guitar and bass tab, drum entry, a clarinet
  in written and concert pitch, a cross-staff piano note, instrument editing and part views. Concert
  pitch keeps octave transpositions (guitar, bass, piccolo), as printed scores do.

### Phase 6 — Playback
- NDK synth (D1/D2), playback cursor + follow, play from selection, loop, tempo %, count-in,
  metronome, repeats unrolled, dynamics/articulation interpretation, mixer, < 30 ms preview.
- **Done 2026-10-28** (checked and approved on the S20). `:notation:playback` (pure JVM) interprets the score
  (repeats/voltas/D.C./D.S. unrolled, tempo marks, rit./accel., fermatas, dynamics and hairpins,
  articulations, slurs, ties, grace notes, trills, mordents, turns, tremolo, arpeggio) and schedules
  it to sample frames (start point, loop, tempo %, count-in, metronome, mute/solo). `:notation:synth`
  plays it: TinySoundFont + stb_vorbis in C++ through Oboe 1.11, with MuseScore's FluidR3Mono_GM.sf3
  (now 23.7 MB, MIT; notices under Settings). The editor has Play/Stop, a strip with tempo, loop,
  metronome, count-in and the mixer (saved with the score), a playback cursor that follows, and note
  preview in each part's own sound. Interpretation and scheduling run in a separate JVM module rather
  than inside the Android one, so they test on the PC. On the S20: exclusive MMAP output with 1 ms bursts (8 ms output delay
  on the speaker; the cursor uses the device's timestamps, which include Bluetooth delay). Each
  instrument is decoded on its own (TinySoundFont patched to skip unused samples and keep 16-bit), so
  a five-part band takes ~150 MB and ~3 s to load, and switching an instrument mid-play takes ~25 ms.
  Not yet: a cache of decoded sounds for instant reopening, swing, MIDI/WAV export (Phase 7).

### Phase 7 — Interchange and library
- MusicXML (round-trip corpus), MIDI, PDF (score/parts), PNG/SVG, WAV/M4A, full library
  integration, export-to-library.
- **Done 2026-10-28** (checked on the S20: PDF export and share, Add PDF to library, M4A in ~11 s for a 74 s piece, WAV, MIDI, importing MusicXML and MIDI through the picker, lyrics search). New pure-JVM `:notation:io` with its own small
  XML reader/writer (no parser library): MusicXML 4.0 export (.musicxml, .mxl) and import (partwise,
  timewise, .mxl). A full-feature score round-trips exactly, and all 183 files of the MIT MusicXML test
  suite (w3c-cg/musicxmlTestSuite, forked from LilyPond's; D6) import, lay out, play, round-trip and go
  through MIDI. MIDI export plays the score (repeats unrolled, dynamics as velocity); MIDI import snaps
  to sixteenths or, beat by beat, triplets, holds notes released early, splits chords and voices and
  pianos, and reads drums, tempo, meter and key. Exports from the editor: PDF, PNG (300 dpi), SVG
  (glyph outlines, no fonts needed), MusicXML, .mxl, MIDI, WAV and M4A (offline through the playback
  synth), full score or one part; "Add PDF to library". The library imports MusicXML, .mxl and MIDI
  (picker, share, open-with) as composed scores, and search finds composed scores' lyrics and text.
  Not yet: chord-symbol kinds beyond the common ones, MusicXML layout/beam/colour details, SMPTE MIDI.

### Phase 8 — Advanced input and polish
- USB/Bluetooth MIDI step-time and real-time recording, hardware keyboard shortcuts,
  microphone pitch entry (reusing YIN), accessibility pass (spoken score navigation:
  "Measure 4, beat 2, quarter note, F sharp 4"), performance against targets, complete goldens.
- **Done 2026-10-29** (checked on the S20 with a 200-bar, 23-staff orchestral score). Hardware
  keyboard shortcuts; USB and Bluetooth MIDI keyboards for step entry (chords from keys played
  together) and real-time recording against playback; singing or playing notes in through the
  microphone; TalkBack announces what was written and where the cursor is, and exposes each note in
  view. Performance: big scores open in ~100 MB (engraver caches budgeted by size), page view shrinks
  the staff size when a system is taller than the page, continuous view is laid out in segments of
  about 8 bars (split only where nothing crosses the bar line, staves level across them), and cache
  keys compare bars by identity. On the S20 with that score: scrolling at 60 fps (1–3% late frames)
  in both views; a tapped note is laid out and shown in ~27 ms (median) in continuous view and ~40 ms
  in page view (occasional 400–500 ms when line breaks or staff extents change); note preview on a
  fast audio track with 21 ms output latency. Goldens re-recorded for music symbols drawn as text.
  Not yet: pinch zoom measured by hand only.

**Honest scale note**: this is a large program (the engraving engine and MusicXML alone are
substantial). Phases 3, 4 and 7 will each take several sessions. I'll keep phases shippable and
won't show controls early, so some phases will feel narrower on screen than the list suggests.

---

## 9. Third-party components

| Component | Use | Licence | Size | Status |
|---|---|---|---|---|
| Bravura font + metadata | Score and deck glyphs | SIL OFL 1.1 | ~0.5 MB font, metadata trimmed | Planned (permissive) |
| kotlinx.serialization | Document JSON | Apache 2.0 | — | Already used |
| kxml2 | XmlPullParser for JVM tests of `:notation:io` | BSD/MIT | small, test-only | Planned |
| Roborazzi | Golden screenshot tests (works with our Robolectric setup; Paparazzi doesn't mix with Robolectric) | Apache 2.0 | test-only | Planned |
| TinySoundFont | SF2 synth (C header) | MIT | small | Phase 6, needs D1 |
| stb_vorbis | SF3 sample decoding | Public domain / MIT | small | Phase 6, needs D1 |
| Oboe | Low-latency audio | Apache 2.0 | small | Phase 6, needs D1 |
| FluidR3Mono_GM.sf3 | Bundled GM sounds | FluidR3 is MIT; licence file to verify | 13.8 MB | D2 |
| MuseScore_General.sf3 | Bundled GM sounds (better) | MIT | 35.9 MB (> 30 MB) | D2, needs approval |
| FluidSynth | Alternative synth with SF3 + SFZ-ish features | **LGPL-2.1** | — | Not planned unless you approve |
| sfizz | — | BSD-2 | — | Rejected: SFZ only, archived 2026 |
| Verovio | — | **LGPL-3.0** | — | Not used |

No copyleft dependency is added without your approval.

---

## 10. Decisions needed before Phase 1

- **D1 — NDK + CMake.** Phase 6 needs the Android NDK and CMake (about 1–1.5 GB via the SDK
  manager). OK to install them when we get there? (Not needed for Phases 1–5.)
- **D2 — Bundled soundfont.** FluidR3Mono_GM.sf3 (13.8 MB, under the limit) or
  MuseScore_General.sf3 (35.9 MB, better sound, over the limit)?
- **D3 — File format name.** `.stave` is already Stave's backup/sharing archive. I recommend
  keeping one format: a composed score is stored as `notation/score.json` (versioned, with
  migrations) inside the score's folder, and travels inside the existing `.stave` archive.
  The alternative is a separate extension (e.g. `.stavescore`).
- **D4 — Smallest phones.** On a 360 dp-wide phone, 12 equal cells come to ~28 dp, below the
  32 dp minimum. Options: allow 28 dp cells below 400 dp widths (my recommendation), or let the
  chromatic row and the 12-button rows take a slightly taller two-line form on those phones
  (breaks "never wraps"). Your S20 (411 dp) meets 32 dp either way.
- **D5 — Top bar density.** 12 icons + title don't fit in 412 dp at 48 dp targets (needs
  ~600 dp). Proposal: 40 dp icon cells; the title collapses to a tappable name chip; the less
  frequent items (score setup, export, mixer) still visible as icons — no overflow menu, per the
  brief — at 34 dp minimum. Accessibility guidance prefers 48 dp; this is a deliberate trade-off
  that the brief asks for. OK?
- **D6 — MusicXML corpus.** Round-trip tests need real files. I can use public-domain/CC0 MusicXML
  (e.g. from the W3C MusicXML test suite / Lilypond test suite, permissive licences); or do you have
  files of your own you want covered?
- **D7 — Version control.** The project isn't in git. I'd like to `git init` and commit the current
  state before starting, so every phase can be reviewed and rolled back. OK?

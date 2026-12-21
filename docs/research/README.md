# Research

Research notes for questions that may or may not lead to changes in Perigee. Nothing here is a specification or a commitment to build a feature: decisions are taken separately, by the owner, and recorded in issues and in [docs/specs](../specs).

## EPUB engine migration

[Integrated Foliate trial](integrated-foliate/README.md) — isolated Perigee experiment, not a production migration (#337).

[Desktop layout comparison: KitePDF, Rito, StaticLayout and crengine](layout-trial/README.md) — Russian text, page images, footnotes and FB2 (#335).

[Choosing a reader engine](web-trial/selection.md) · [Initial foliate-js replay](web-trial/README.md) (#329).

## CI reliability

[Robolectric SDK download fallback and cache](robolectric-ci.md) for [#283](https://github.com/juev/perigee/issues/283).

## Interface languages

[Google Play market comparison and first translation batch](play-locales.md) for [#279](https://github.com/juev/perigee/issues/279).

## Chinese and vertical EPUB

[System font coverage, download links, and a renderer comparison](vertical-writing.md) for [#260](https://github.com/juev/perigee/issues/260).

## Typefaces for sustained reading

[Cyrillic text-font audit and phone shortlist](long-reading-typefaces.md) for [#273](https://github.com/juev/perigee/issues/273).

## Justification

[Word-space scaling](word-space-scaling.md) measures how a narrower nominal space changes justified OpenDyslexic and PT Serif across two languages and widths ([#261](https://github.com/juev/perigee/issues/261)).

[Earlier rebreaking in Andika](andika-justification.md) tests whether a lower local repair trigger tightens word gaps without changing alignment or nominal space width ([#269](https://github.com/juev/perigee/issues/269)).

## Reading with low vision

Issue [#144](https://github.com/juev/perigee/issues/144), 2026-11-02, at commit `6bce6fa` (v0.1.0-rc11).

| File | What it is |
|---|---|
| [low-vision-reading.md](low-vision-reading.md) | The review: why size alone is not enough on a small screen, what the evidence supports and does not, Android and W3C criteria, gaps, and decisions left open |
| [low-vision-baseline.md](low-vision-baseline.md) | What Perigee already does, read from the source at the baseline commit |
| [low-vision-source-notes.md](low-vision-source-notes.md) | The 28 works read: title, link, date where verified, population and task, quotes, limits |
| [low-vision-candidates.csv](low-vision-candidates.csv) | URLs found while searching; a discovery log, not a list of read or validated studies |

Two kinds of evidence are kept apart. **Source evidence** is what the code and the specs say, linked to lines at a pinned commit. **Device evidence** would be what the app does on a phone, with TalkBack, magnification or a reader; none has been collected for these notes. Clinical and platform sources are external evidence, each with the limits given in the source notes. None of these files diagnoses anyone or selects a prototype or a trial.

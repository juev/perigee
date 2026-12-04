---
title: "Open typefaces for sustained reading in Perigee"
date: 2026-12-04T06:14:40+03:00
---

# Open typefaces for sustained reading in Perigee

## Abstract

**Recommendation for [#273](https://github.com/juev/perigee/issues/273):** compare **Piaro Serif**, **Lora**, **Source Serif 4** and **Charis SIL** on a phone before keeping any of them. They cover Russian and English in native roman and italic at regular and bold weights. Keep bundled Literata and PT Serif as controls, and Andika as an existing sans-serif control. Nothing here justifies changing the default.

## Introduction

The useful comparison is not “open font versus built-in font.” Literata itself was commissioned for continuous reading in Google Play Books, and the independent question for this task is whether a different design is worth offering to readers who already have it. We screened exact downloadable files for Cyrillic, independent italic styles and a practical weight at **Font default**, and compared what they draw on the same page. [^9]

## What each option adds

| Family and tested version | Files | Russian / English letters per file | Default weight | Space / Latin x-height (em) | Bytes | Decision |
| --- | ---: | ---: | ---: | ---: | ---: | --- |
| **Piaro Serif 0.230** [^1] | 2 | 66 / 52 | 400 | 0.220 / 0.493 | 603,072 | Trial: new text face designed for long screen passages, explicitly including phones. Early upstream revision, not a long-established release. |
| **Lora 3.008** [^3] | 2 | 66 / 52 | 400 | 0.263 / 0.500 | 433,428 | Trial: body serif with calligraphic roots, optimized by Cyreal for screens. Smallest download on the shortlist. |
| **Source Serif 4 4.004** [^4] | 2 | 66 / 52 | 400 | 0.233 / 0.475 | 2,064,940 | Trial: Adobe text family with a separate optical-size axis, alongside the existing optical-size Literata baseline. |
| **Charis SIL 6.101** [^5] | 4 | 66 / 52 | 400 | 0.293 / 0.482 | 3,069,644 | Trial: SIL designed it for long text in less-than-ideal display conditions. Four static files; widest nominal word space on the shortlist and largest download. This is the pinned Google Fonts cut, not a claim about the newest Charis. |
| Bitter 3.021 [^2] | 2 | 66 / 52 | 100 | 0.220 / 0.522 | 646,288 | Reserve: screen-reading slab serif, but the tested variable cuts default to Thin (100). A native 400 release could be evaluated separately. |
| Source Sans 3 3.052 [^8] | 2 | 66 / 52 | 200 | 0.200 / 0.478 | 1,041,712 | Reserve: designed for interfaces; these cuts default to ExtraLight (200). Not a clean default-weight book comparison. |
| Libertinus Serif 7.051 [^6] | 4 | 66 / 52 | 400 | 0.250 / 0.429 | 2,226,536 | Reserve: viable static book-serif alternative; a second static serif adds less to this phone trial than the other picks. |
| Golos Text 2.005 [^7] | 1 | 66 / 52 | 400 | 0.250 / 0.530 | 180,364 | Reserve: the authors target continuous screen reading, but the tested distribution has no native italic. |
| Atkinson Hyperlegible Next 2.001 | 2 | 0 / 52 | 400 | 0.280 / 0.496 | 238,468 | Not a Russian candidate: both files would need Cyrillic fallback. This does not rule it out for English. |

Counts cover both cases, including Ё/ё. Space is the default U+0020 advance from `hmtx`; Latin x-height is `OS/2.sxHeight`. Neither measures visual size after hinting or word gaps after justification. Variable metrics are for the file's default instance, not whichever optical-size coordinate the reader chooses. The exact 21 audited files, their SHA-256 values and direct URLs are in [the audit table](long-reading-typefaces.tsv). All nine license files were checked for OFL 1.1; the candidate license texts are copied with only whitespace normalized. The trial's ten font files total 6,171,084 bytes of opt-in downloads, not bundled font payload. [^12]

The three variable candidates use separate roman and italic files. Their weight axes cover 400 and 700; static Charis has four separately styled files instead. This lets the trial compare authored emphasis without adding a preference or making synthetic italic a requirement. The list can include distinctive alternatives without adding every valid serif: for example, Libertinus supplies static bold and italic, but it overlaps with the role of static Charis in this trial. [^1][^4][^6]

The out-of-scope options illustrate why measuring the file matters. Bitter is explicitly aimed at screen reading and Golos Text at continuous text, but the former's pinned variable files start at weight 100 by default, while the latter has only a roman file. Neither fact argues that the family's design is poor. They mean this particular download does not line up with the small phone trial's acceptance criteria unless the tester changes the weight or concedes a synthetic style. [^2][^7][^8]

## Evidence and its limits

Design intent is useful for selecting candidates, not for ranking comfort. For example, SIL describes Charis as “specially designed to make long texts pleasant and easy to read,” and TypeTogether says Literata's brief was to “excel in continuous reading across a wide range of screens and pixel densities.” That makes bundled Literata a meaningful comparison, not a placeholder to beat. [^5][^9]

The authors of the adult digital interlude study report substantial individual variation in fastest fonts, with perceptual size normalization; their short tasks answer a different question from spending an evening with a Russian novel. The Cyrillic LexiaD study used printed passages and eye-tracking glasses on adolescents without dyslexia; Roboto beat LexiaD on speed measures, but Times New Roman did not. Neither abstract ranks the shortlist, establishes a general serif advantage or predicts sustained comfort on a phone. [^10][^11]

## Desktop verification and replay

The app baseline is `0087d734d37acb57f82ea6655c2dbf6f62a0edbd`, crengine `ab1981c22e4e67cf9d98be3c301736941d2d271c`. Run from the repository root with a new output directory (omit `--gaps` to replay only the file audit):

```sh
BUILD=/path/to/desktop-build engine/tools/desktop/build.sh
uv run --with fonttools==4.59.0 engine/tools/desktop/text-typefaces.py /path/to/new-output \
  --gaps /path/to/desktop-build/cmake/gaps
```

The script fetches each pinned file without redirects, requires HTTP 200, verifies the candidate families' cmap, native italic flags and static/variable weight settings, and writes the file metrics and proposed catalog rows. The trial uses the ordinary picker download and existing per-file size/digest validation; OFL notices stay in-app with the files. [^12]

The patched engine registered and resolved all four candidates and both bundled controls. The run used 36 px em, 320 render DPI, 680 px text width, 1600 px height and 120% line spacing as a fixed comparison setting, with hyphenation and local gap repair on. Each sample fit on one page at Font default, 400 and 700, and each font's Font default bitmap matched 400 exactly and differed from 700. A preliminary 1100 px run put the Charis 700 case on two pages, so it was not used for the comparison. These checks show a resolved base family and a real rendering change, not an exhaustive audit of every mixed-style run or proof of phone comfort.

![Six same-scale desktop specimens: Piaro Serif, Lora, Source Serif 4, Charis SIL, and the Literata and PT Serif controls. Each contains Russian and English prose with italic and bold excerpts.](long-reading-typefaces.png)

The specimen crops use the same pixel rectangle on all six pages (x 0–679, y 3–1070) with labels outside the page. The engine reported an x-height of 18 px for Piaro Serif, Lora, Charis and PT Serif and 19 px for Source Serif 4 and Literata. That is a hinted Latin metric, not matched Cyrillic size. Perceived size and how far apart the lines feel must be checked on the phone even when all font sliders show the same value. [^9][^10]

## Phone comparison

1. Install the side-by-side **Perigee Diagnostics** APK; leave the ordinary reader installed. Use the same book and starting passage. If the book's own font masks the switch, use the existing reader font override.
2. In **Reading settings → Font**, download the four options; if the phone's language filter hides one, use **Show all fonts**. Keep the palette, weight, alignment, margins and line spacing constant. Compare the candidates at similar visible letter height, not blindly at one slider number. Use the same brightness.
3. Check Ё/ё, punctuation, real book italics and bold, and narrow justified lines. Read a few pages to shortlist, then use the best one or two for a longer session and reverse the order on a second passage. Record comfort, whether you lose your place, distracting gaps, and which face you would keep. This is a preference check, not a speed or medical assessment.

## Conclusion

Start with Piaro Serif against bundled Literata to test the most direct screen-reading alternative, then use Lora to check a lighter download and a different text design. Source Serif 4 and Charis add different optical-size and static-style choices. Keep any favorite as an optional download and keep the previous default unless separately decided. Their authors' design briefs support shortlisting, not an adoption ranking. [^1][^3][^4]

## Quality Metrics

| Metric | Value |
| --- | ---: |
| Sources found | 12 |
| Sources read | 12 |
| Sources cited | 12 |
| Scope | Curated sources cited here; both studies read at abstract level. Candidate binaries counted separately. |

[^1]: Nikolai Kushner. “Piaro Serif.” [Upstream README at the audited commit](https://github.com/nikolaikushner/piaro-serif/blob/df07a8975f02ea0f841ce32b1798571ea6927771/README.md).
[^2]: Huerta Tipográfica. [“Bitter ht.”](https://www.huertatipografica.com/en/fonts/bitter-ht)
[^3]: Cyreal. [“Lora.”](https://www.cyreal.org/fonts/lora/)
[^4]: Adobe. [“Source Serif.”](https://github.com/adobe-fonts/source-serif)
[^5]: SIL Global. [“Charis.”](https://software.sil.org/charis/)
[^6]: Libertinus project. [“The Libertinus font family.”](https://github.com/alerque/libertinus)
[^7]: Golos Text project. [“Golos.”](https://github.com/googlefonts/golos-text)
[^8]: Adobe. [“Source Sans.”](https://github.com/adobe-fonts/source-sans)
[^9]: TypeTogether. [“Literata 3.0.”](https://www.typetogether.com/custom-fonts/literata-3-0)
[^10]: Wallace et al. [“Towards Individuated Reading Experiences: Different Fonts Increase Reading Speed for Different Individuals.”](https://research.adobe.com/publication/towards-individuated-reading-experiences-different-fonts-increase-reading-speed-for-different-individuals/) 2022, authors' abstract, DOI `10.1145/3502222`.
[^11]: Alexeeva et al. [“Adolescents Reading Texts in LexiaD, a Dyslexia-Specific Cyrillic Font: A Mobile Eye-Tracking Study.”](https://publications.hse.ru/en/view/1221641511) 2022, abstract.
[^12]: SIL Global. [“OFL-FAQ.”](https://openfontlicense.org/ofl-faq/) 1.1-update8, November 2026.

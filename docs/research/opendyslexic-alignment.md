# OpenDyslexic word gaps under left alignment and justification (#302)

OpenDyslexic already leaves a median 45–46 px between words in left-aligned prose, compared with 14 px for Literata. Justification adds little to the median but can quadruple a particular gap. On the first line of paragraph 9 at 900 px, both layouts end after “— Можно дать ему”. The gap after “Можно” grows from 44 to 178 px and the one after “дать” from 47 to 181 px. The right margin shrinks from 275 to 7 px. The two gaps absorb exactly those 268 px.

## Measurements

All distances are pixels. Gap columns give the minimum, median, 99th percentile and maximum across individual expandable word boundaries. The right edge is the blank strip after the last visible word (median / maximum). Both measures exclude paragraph endings. Hyphens count lines ending in an engine-added hyphen.

| Face | Width | Alignment | Gaps | Min / median / p99 / max | Right edge | Hyphens / breaks |
|---|---:|---|---:|---|---|---|
| OpenDyslexic | 900 | Left | 3870 | 32 / 46 / 53 / 56 | 21 / 275 | 332 / 986 |
| OpenDyslexic | 900 | Justify | 4022 | 33 / 50 / 90 / 181 | 4 / 9 | 487 / 990 |
| OpenDyslexic | 1300 | Left | 3930 | 32 / 45 / 53 / 56 | 11 / 200 | 181 / 655 |
| OpenDyslexic | 1300 | Justify | 4048 | 33 / 47 / 70 / 88 | 4 / 9 | 281 / 656 |
| Literata | 900 | Left | 4055 | 9 / 14 / 17 / 18 | 31 / 166 | 303 / 755 |
| Literata | 900 | Justify | 4056 | 9 / 19 / 38 / 70 | 2 / 3 | 305 / 755 |
| Literata | 1300 | Left | 4047 | 9 / 14 / 17 / 18 | 28 / 233 | 193 / 497 |
| Literata | 1300 | Justify | 4044 | 9 / 17 / 32 / 51 | 2 / 4 | 190 / 497 |

Similar line counts hide changes in where the lines end. At 900 and 1300 px, respectively, OpenDyslexic keeps 552 of 986 and 404 of 655 left-aligned breaks. Literata keeps 713 of 755 and 489 of 497. Matching expandable boundaries by paragraph and source offset gives a median change of +4 and 0 px for OpenDyslexic (3712 and 3854 pairs), +5 and +3 px for Literata (4034 and 4042 pairs). A boundary may move to another line.

## Method and limits

Desktop `gaps`, Perigee `5ba9ce8`, crengine `ab1981c`, [the same 77 Russian paragraphs and local OpenDyslexic 0.990 file as #261](word-space-scaling.md#reproduce), bundled Literata Variable. The generated FB2 and OpenDyslexic hashes matched #261. Each run used 43 px em, 1900 px height, 336 DPI, weight 0, Light shaping, fractional mode 3, Russian hyphenation (`ru-US`), repair on, 100% space scale and 75% condensation floor. Only `text-align` changed within each pair. The engine reported 36 and 10 px nominal spaces respectively. Visible gaps also include side bearings and any line fitting.

A temporary desktop probe compared the 8-bit line buffer before and after each word draw. It counted newly dark pixels (gray below 128), then subtracted the previous word's rightmost column plus one from the next word's leftmost column where `LTEXT_WORD_CAN_ADD_SPACE_AFTER` was set. The p99 uses nearest rank. Breaks use the source offset just past the final fragment of each non-final line. All eight runs resolved the requested face and covered all 77 paragraphs with contiguous fragment offsets ending at the source lengths. These results describe one desktop corpus. The probe was temporary; the standard CSV alone cannot reproduce pixel distances.

[#261](word-space-scaling.md) found that reducing nominal space width can change which words fit. It measured mean advances per line, so its maxima cannot be compared directly with individual ink gaps here. [#269](andika-justification.md) found no consistent benefit from starting repair earlier for Andika. OpenDyslexic's natural space already exceeds the 0.75 em trigger. Keep the current defaults.

## Why the 181 px gap survives repair

The search ran. In paragraph 9 (node 176), `perigeeRepairParagraph` estimated 124.67 px against a 32.25 px trigger. The estimate counts three spaces, but the formatter locks the space after the opening dash. Only two spaces share the extra 268 px.

In “ему кость? — И когда…”, U+00A0 joins the question mark to the next dash. The search found no hyphenation point in “кость” and no break after the question mark. Replacing just U+00A0 with U+0020 in a control copy let the line end after “кость?” at 900 px, leaving 51 px to distribute over three gaps.

With the original text, the next candidate ends after the second dash (offset 25, zero-based). The search requires 938 px including indentation, less 36 px of permitted compression. At 900 and 901 px the line ends after “ему”; at 902 and 903 px it includes the dash.

The formatter can fit more than the search predicts here. In a temporary desktop build, forcing offset 25 for just this line at 900 px preserved U+00A0. Hanging punctuation moved the start from x=51 to 48 and reduced the measured width by another 2 px at the right. The formatter needed 33 px of compression, within the 36 px allowance. The four visible gaps after “Можно”, “дать”, “ему” and “кость?” measured 36, 39, 41 and 33 px. The last dark pixel was at x=891.

## Testing punctuation allowances across the corpus

The second experiment removed the forced break. A temporary desktop build used the formatter's left and right shifts for non-final alternative breaks that exceeded the compression limit. It used the current font bearings, language rules and available margins. The search kept its original trigger and costs. Before accepting a break beyond `lastFit`, the formatter checked the required compression again with those shifts. The control disabled both adjustments in the same binary and reproduced the justified measurements above.

| Face | Width | p99 (px) | Maximum (px) | Breaks moved | Matched gaps: narrower / wider / total |
|---|---:|---|---|---:|---|
| OpenDyslexic | 900 | 90 → 88 | 181 → 120 | 13 | 30 / 17 / 4015 |
| OpenDyslexic | 1300 | 70 → 70 | 88 → 88 | 1 | 7 / 0 / 4048 |
| Literata | 900 | 38 → 38 | 70 → 70 | 4 | 14 / 11 / 4054 |
| Literata | 1300 | 32 → 32 | 51 → 51 | 0 | 0 / 0 / 4044 |

At 900 px, the search chose the same break after the dash in paragraph 9 on its own. The widest gap on that line fell to 41 px. The paragraph maximum fell to 76 px, but a gap on the next line grew from 43 to 71 px. Literata's largest increase was 16 to 31 px. No paragraph maximum grew. Medians, page counts, line counts and maximum right-edge shortfalls stayed the same in all four comparisons.

All eight runs covered the source with contiguous fragment offsets. Every formatted line fit its column. Redrawing the first and last word of each line with 64 px of padding on each side found no new dark pixels outside the column. Literata already had one affected word at 900 px and two at 1300 px, each with two or three pixels outside. The same words lost the same counts in both runs. OpenDyslexic had none.

The benefit concentrates in one paragraph at one width. Keep the current defaults pending a broader test. This desktop probe covered plain Russian text with zero page margins and the repair search enabled. It did not test Android, mixed styles, or paragraphs that never trigger repair.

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

[#261](word-space-scaling.md) found that reducing nominal space width can change which words fit. It measured mean advances per line, so its maxima cannot be compared directly with individual ink gaps here. [#269](andika-justification.md) found no consistent benefit from starting repair earlier for Andika. OpenDyslexic's natural space already exceeds the 0.75 em trigger. Keep the current defaults. For a follow-up, inspect which alternative breaks the repair considered for paragraph 9 before changing the trigger.

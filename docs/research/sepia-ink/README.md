# Sepia ink by family (#316)

The app looks up one ink by effective family name, not by size, weight, script or individual glyph. It never measures a font. The paper stays `#F0DEC7`. The [table](inks.csv) includes the two bundled families, Roboto and Noto Serif (desktop proxies for system files), and all 23 catalog families including three retired Roboto variants for existing installations. An unlisted family keeps `#644D32`. A file with the same family name cannot be distinguished by name alone.

## Reproduce the table

```sh
uv run --with pillow==13.0.0 --with numpy==2.5.4 --with fonttools==4.59.0 python docs/research/sepia-ink/calibrate.py "$TMPDIR/ink"
diff -u docs/research/sepia-ink/inks.csv "$TMPDIR/ink/inks.csv"
```

For a new family, verify the regular file and sample coverage, rerun the script, and copy its `rgb` into `SepiaInk.kt`. Use weight 400 even for variable files whose default is 100 or 300. Noto Sans regional faces use probes in their own scripts, not missing-glyph boxes. These estimates are script-dependent and not a cross-language readability score.

Use the pilot formula below at 63 px only, keeping the original ink if the estimate would lower contrast. Five families retain that baseline. In the 49 and 84 px controls, normalized density differed by at most 5.8% relative to 63 px (Piaro Serif). This checks sensitivity, not an optimal size-independent colour. System files and Android rasterization can differ from these probes.

## Blind pilot

The reader reported no visible difference between the three previous edge profiles on a phone. The first comparison picked the bottom row for all six faces, so it could not separate preferences from position. For OpenDyslexic at the same screen position, the calibrated and fixed dark inks were preferred to the original, with no clear winner between them. Other families have not had that control. This pilot changes ink only. Run from the repository root with a writable scratch directory:

```sh
uv run --with pillow==13.0.0 --with numpy==2.5.4 --with fonttools==4.59.0 python docs/research/sepia-ink/compare.py "$TMPDIR/ink"
```

Three fonts are checked in; the first catalog entry for each optional family is fetched and checked for size and SHA-256. Default axes, Regular 400, explicit pixel ems, Pillow rasterization, no reader optical sizing or device display simulation. A separate short Russian probe estimates ink area divided by advance times em, not stem thickness. The candidate scales the RGB distance from paper to the midpoint of C and F by the inverse relative probe density (reference: median at 63 px) times (63/px)^0.15, clamped to 0.85–1.23. This exponent and the limits are hypotheses, not fitted preferences.

View 01–06 first, then 07–12 and 13–18 at fixed width and brightness. Record 1/2/3 or tie before opening results.csv. Top to bottom: C current #644D32, F fixed #2B1F13, A adaptive as ordered by the key column `order`. Paper #F0DEC7 throughout. Each permutation occurs once per size.

Across-face coefficient of variation (%) of mean paper minus text-block luma (encoded RGB, 0.299/0.587/0.114) on the second passage:

px | current | fixed | adaptive
---|---:|---:|---:
49 | 7.90 | 7.91 | 8.39
63 | 7.40 | 7.40 | 4.73
84 | 8.54 | 8.54 | 3.28

Includes white space and ragged last lines but no labels. This measures uniformity, not readability. At 49 px density compensation made this proxy worse. Different wrapping can dominate one short paragraph. No case for a global default based on this alone.

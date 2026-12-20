# Matched Foliate build comparison (#337, stage 4)

Same runner, same tasks, same variants and exact same ABIs.

## Configuration

- Source SHA: `1d46b0a4e025c14e15587d65cb9024c07c419b20`
- Workflow run: `50567634941`
- ABIs: `arm64-v8a, x86_64`
- Tasks: `:app:assembleFdroidDebug`
- Repeats: 2
- Alternating order: control/trial → trial/control
- Pinned assets: `78914aef4466eb960965702401634c2cb348e9b1` (11 files, manifest `371120f1fee1ad50ff70e971f557f89ecc8e872339dde4764ca9cfb898805b23`)
- Signing: Android debug key only; production signing variables refused.

## Cache and clean policy

- Dependencies are warmed explicitly before timed builds: Gradle cache and
  `engine/.deps` are kept; timed builds run with `--offline`.
- Build cache and configuration cache are disabled.
- Before every cold build, project `build/` outputs, `.gradle`, `.kotlin`
  and native `.cxx` caches are removed; pinned assets and `engine/.deps` stay.
- Warm engine archives: 10 files in `engine/.deps`.
- Untimed prewarm control build: 261.294 s (`logs/prewarm-control.log`).

## Cold builds (clean outputs, native caches reset)

| Repeat | Order | Variant | Seconds | APK bytes | Native present | Configure tasks | Build ABIs | Fresh native | SHA-256 |
|---:|---|---|---:|---:|---|---:|---|---|---|
| 1 | control → trial | control | 253.022 | 58230339 | yes | 2 | arm64-v8a, x86_64 | yes | `94530b83e98a` |
| 1 | control → trial | trial | 251.669 | 58323038 | yes | 2 | arm64-v8a, x86_64 | yes | `327247655204` |
| 2 | trial → control | trial | 248.325 | 58323038 | yes | 2 | arm64-v8a, x86_64 | yes | `327247655204` |
| 2 | trial → control | control | 245.623 | 58230339 | yes | 2 | arm64-v8a, x86_64 | yes | `94530b83e98a` |

## Incremental builds (same real source edit, then restored)

| Repeat | Order | Variant | Seconds | APK bytes | Compile task | Native build ABIs | APK SHA differs | Probe restored | SHA-256 |
|---:|---|---|---:|---:|---|---|---|---|---|
| 1 | control → trial | control | 22.239 | 59278420 | yes | arm64-v8a, x86_64 | yes | yes | `c66bb40eb579` |
| 1 | control → trial | trial | 22.817 | 59372307 | yes | arm64-v8a, x86_64 | yes | yes | `170e05c1346e` |
| 2 | trial → control | trial | 23.095 | 59372307 | yes | arm64-v8a, x86_64 | yes | yes | `170e05c1346e` |
| 2 | trial → control | control | 22.487 | 59278420 | yes | arm64-v8a, x86_64 | yes | yes | `c66bb40eb579` |

- Repeat 1 control: `compileFdroidDebugKotlin` executed: yes; native `buildCMake` executed ABIs: arm64-v8a, x86_64; probe edit restored: yes; APK SHA differs from cold: yes. This is not a cold native build.
- Repeat 1 trial: `compileFdroidDebugKotlin` executed: yes; native `buildCMake` executed ABIs: arm64-v8a, x86_64; probe edit restored: yes; APK SHA differs from cold: yes. This is not a cold native build.
- Repeat 2 trial: `compileFdroidDebugKotlin` executed: yes; native `buildCMake` executed ABIs: arm64-v8a, x86_64; probe edit restored: yes; APK SHA differs from cold: yes. This is not a cold native build.
- Repeat 2 control: `compileFdroidDebugKotlin` executed: yes; native `buildCMake` executed ABIs: arm64-v8a, x86_64; probe edit restored: yes; APK SHA differs from cold: yes. This is not a cold native build.

## Summary

| Metric | Control | Trial | Trial − Control |
|---|---:|---:|---:|
| Cold median seconds | 249.322 | 249.997 | 0.675 |
| Incremental median seconds | 22.363 | 22.956 | 0.593 |
| Cold APK median bytes | 58230339 | 58323038 | 92699 |

## Native code

- Native code still built in every clean build: **yes** (per-ABI `buildCMake` executed and fresh `libperigee_engine.so` outputs verified).
- Control `libperigee_engine.so`: arm64-v8a: 7561960 bytes, x86_64: 7908440 bytes.
- Trial `libperigee_engine.so`: arm64-v8a: 7561960 bytes, x86_64: 7908440 bytes.
- CMake configure tasks executed in clean builds: `:engine:configureCMakeDebug[arm64-v8a]`, `:engine:configureCMakeDebug[x86_64]`.
- CMake build tasks executed in clean builds: `:engine:buildCMakeDebug[arm64-v8a]`, `:engine:buildCMakeDebug[x86_64]`.
- Fresh `.so` paths observed: 10.

## Artifacts

- `control-debug-NOT-FOR-INSTALL.apk` — **CONTROL, NOT FOR INSTALL**. Ordinary Perigee debug control saved for size and native checks only.
- `trial-debug.apk` — isolated Foliate trial debug build with the same tasks and ABIs.

## Interpretation and replay

**No demonstrated build speedup.** These are two paired observations on one
four-CPU x86_64 Actions runner, not independent samples across machines.
Trial minus control was −1.353 s then +2.702 s cold (direction reverses),
+0.578 s then +0.608 s incremental. Median changes: +0.27% and +2.65%.
With two repeats, neither a stable penalty nor equivalence is established.
Both builds include the trial host code on the same branch. Neither is a
WebView-only build. Incremental task execution does not prove a full C++
recompile. Nothing here measures reading speed, installed size or battery.

[Run and logs](https://github.com/juev/perigee/actions/runs/50567634941/job/156032003968) ·
[JSON and task logs](https://github.com/juev/perigee/actions/runs/50567634941/artifacts/17342358713) ·
[Matched binaries, not for installation](https://github.com/juev/perigee/actions/runs/50567634941/artifacts/17342264927).
The comparisons below refer to the measured source, before the additional
legacy-note work in `360a62a`. The APK used for phone tests has a separate
provenance and signer. No Builder or phone timing was used.

Both downloaded APK checksums matched the sidecars and both corresponding
cold runs in `results.json`. The two engine libraries and all six font files
were byte-identical across the pair. Signed APK delta +92,699 bytes (+0.159%):
web entries +91,106, DEX +700, other entries −179, packaging +1,072.

```text
94530b83e98ab8985cacf695c42ad4b9ba106646b9b7e0ae4f0178c59dd31ed2  control-debug-NOT-FOR-INSTALL.apk
3272476552041d0562b3692332c3543edc9f9f3a2bf8354bc3860c41fb07d280  trial-debug.apk
```

Use a disposable checkout with the submodule initialized and the environment
in the [workflow](../../../.github/workflows/foliate-comparison.yml), NDK
28.2.13676358 and CMake 3.31.6. The harness cleans build outputs and temporarily
edits `PlainHttp.kt`. Use an empty output path outside the checkout, with no
release credentials. From the repository root:

```sh
python3 tools/foliate/fetch.py && python3 tools/foliate/fetch.py --check
D=docs/research/integrated-foliate
python3 -m unittest discover -s "$D/comparison"
python3 "$D/comparison/benchmark.py" --out "$RUNNER_TEMP/comparison" --gradlew ./gradlew --abis arm64-v8a,x86_64 --repeats 2
python3 "$D/apk_size.py" "$RUNNER_TEMP/comparison/apks/control-debug-NOT-FOR-INSTALL.apk" "$RUNNER_TEMP/comparison/apks/trial-debug.apk"
```

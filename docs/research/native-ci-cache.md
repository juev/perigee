# Native compiler cache in Android CI

The build job already cached engine dependency source archives. This trial adds CMake's C and C++ `ccache` launchers to that job and persists compiled objects across fresh runners. It does not change the device matrix, release workflow or F-Droid build instructions.

| CI run | Candidate | Gradle build, lint and unit-test step | Whole build job | Hits / cacheable calls |
|---|---|---:|---:|---:|
| [Cold](https://github.com/juev/perigee/actions/runs/51327560529) | `ac9aa53` | 16:12 | 17:40 | 324 / 3,180 |
| [Warm](https://github.com/juev/perigee/actions/runs/51331364923) | `6cad92b`, Kotlin comment only | 7:43 | 9:02 | 2,912 / 3,180 |
| [Native edit](https://github.com/juev/perigee/actions/runs/51334918681) | `5f7c2a3`, temporary `static_assert` in JNI | 10:37 | 12:19 | 2,906 / 3,180 |

All four jobs passed in each run. The cold runner created a 131,950,666-byte archive and saved it in about four seconds. The warm runner restored the exact key in about one second. The Gradle step was 8:29 shorter (52%). A separate [pre-trial main run](https://github.com/juev/perigee/actions/runs/50794891757) took 13:21 for the same step; that is context, not a matched control. These are single runs, not an estimate of typical savings or of end-to-end CI, which can still wait for emulator tests.

For the native edit, the runner restored the prior snapshot using the key prefix. The changed `engine_jni.cpp` missed six times and unchanged `lvrend.cpp` hit six times, spanning three ABIs and two configurations. Total misses rose from 268 to 274. All three runs reported another 132 non-cacheable calls. An exact archive hit does not save new entries back under the same key; changed native inputs get a new key and can save an updated snapshot. Configure and link work still run.

Replay the recorded measurements (requires GitHub CLI and unexpired Actions logs):

```sh
python3 docs/research/native-ci-cache.py 51327560529 51331364923 51334918681
```

## Reuse in the release workflow

The release job restores the compiler cache without saving it. Both manual runs below used `f9c691e`; the warm run restored the exact archive saved on `main` by [CI 51346317421](https://github.com/juev/perigee/actions/runs/51346317421). No tag was created and the publish step was skipped in each run.

| Manual run | Play AAB build | F-Droid APK build | Whole release job |
|---|---:|---:|---:|
| [Without ccache](https://github.com/juev/perigee/actions/runs/51347999667) | 6:17 | 1:53 | 9:07 |
| [With warm ccache](https://github.com/juev/perigee/actions/runs/51350021814) | 3:28 | 1:42 | 6:38 |

The job saved 2:29 in this pair; most of the gain was in the AAB build. Cache setup and restore together took 12 seconds; 1,456 of 1,587 cacheable compiler calls hit (91.75%). This is a single pair on different runners, not a guaranteed saving.

Both signer checks passed in both jobs. The downloaded APK checksums matched each run's manifest. All native archive members matched byte for byte: six in the two-ABI APK and nine in the three-ABI AAB. This checks the packaged native libraries, not equality of whole signed packages.

```sh
gh run download 51347999667 -R juev/perigee -D release-cold
gh run download 51350021814 -R juev/perigee -D release-warm
python3 docs/research/compare-native-release.py release-cold release-warm
```

## Reuse in the device matrix

The fresh runners in [PR CI 51350022969](https://github.com/juev/perigee/actions/runs/51350022969) each restored the exact archive from `main`. For `:engine:assembleDebug` on x86_64, all three reported 480 hits out of 526 cacheable calls (91.25%). The uncached comparison is the corresponding step in [main CI 51346317421](https://github.com/juev/perigee/actions/runs/51346317421).

| Job | Engine without ccache | Engine with cache | Cache setup and restore | Net time saved before tests |
|---|---:|---:|---:|---:|
| App | 1:36 | 0:31 | 0:11 | 0:54 |
| Modules / bookOrbit 3.3.0 | 1:36 | 0:25 | 0:18 | 0:53 |
| bookOrbit latest | 1:38 | 0:34 | 0:08 | 0:56 |

All four PR jobs passed. The emulator/test step took 14:08 in the app job, 7:27 in modules and 4:42 against bookOrbit latest. Cache reuse does not shorten that work. Job-level times also vary with test runs and runner performance, so the estimated saving compares only engine assembly plus cache setup in each job, not full CI duration.

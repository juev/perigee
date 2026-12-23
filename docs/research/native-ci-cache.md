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

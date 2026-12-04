# Robolectric's Android SDK downloads in CI

[#283](https://github.com/juev/perigee/issues/283) is about `android-all-instrumented` downloads, not Gradle's own dependency downloads. On [CI attempt 1 for #278](https://github.com/juev/perigee/actions/runs/47289611295/attempts/1), the F-Droid debug XML reported 138 cases and 16 failures. All 16 traces ended in HTTP 429 from `repo1.maven.org` while fetching the POM or its SHA-512 sidecar for `16-robolectric-13921718-i7`. The three emulator jobs passed. The retry does not exercise a deliberate outage.

## What to change

Use Robolectric 4.18.1. Its [resolver](https://github.com/robolectric/robolectric/blob/robolectric-4.18.1/plugins/maven-dependency-resolver/src/main/java/org/robolectric/internal/dependency/MavenDependencyResolver.java) keeps the default Maven Central URL first and falls back to [Google's Central mirror](https://github.com/robolectric/robolectric/pull/11768) when a fetch fails. This only applies to the default unauthenticated repository and keeps SHA-512 validation on a fresh download. The JVM build job caches just the pre-instrumented SDK subtree in the local Maven repository; Gradle's action still handles Gradle's own cache. The key includes the app build file (Robolectric pin, compile and target SDK) and any test `robolectric.properties` files. This is intentionally conservative: a change elsewhere in the app build file also invalidates the key. If a new test introduces a different SDK via `@Config`, reflect that input in the key so the immutable cache can be rebuilt.

A PR cache is scoped to that PR's merge ref. It can serve subsequent runs of that PR, but not `main` or another PR. The first successful `main` job can create the cache that subsequent PRs share. There are no fallback keys that could restore a different version's SDK set. See the [GitHub cache access rules](https://docs.github.com/en/actions/reference/workflows-and-actions/dependency-caching#restrictions-for-accessing-a-cache).

Caching is not a test prerequisite. An empty cache must work with either endpoint reachable; a cold miss with both endpoints down can still fail. On a cache hit Robolectric trusts the existence of the JAR instead of downloading and revalidating it. Explicit pre-provisioning via [`robolectric.dependency.dir`](https://robolectric.org/blog/2023/11/11/improving-android-all-downloading/) would let us verify and reject unusable files once before any test, but adds an SDK inventory and a provisioning step. Do not add that step unless the observed outage warrants it. No SDK jars are checked in.

## Replay

From the repository root with JDK 21, the Android toolchain and `openssl` available, run `replay.py` with an unused output directory per invocation. The baseline is the same app and test sources on Robolectric 4.17; only the test dependency differs. `baseline` directs unmodified Robolectric 4.17 to the real Google mirror for a successful reference. `cold` leaves the actual Robolectric repository URL at its default, injects HTTP 429 for SDK requests to the primary and forwards mirror requests to Google over HTTPS. `warm` reuses the installed Maven SDK directory and fails the experiment if either SDK endpoint is contacted; the fixture would answer 503. `blocked` starts with no SDK and also answers 503 at both endpoints, for proving a selected test does not need either one.

The fixture listens only on loopback, scopes the truststore and proxy to test workers, and cannot change the Gradle dependency repository. Test results are written to a new directory; neither Gradle result caching nor an up-to-date task can substitute for test execution. Other dependencies and SDK packages may still be fetched by Gradle or SDK Manager. Keep output directories outside the checkout and do not publish the generated truststore or SDK jars.

```bash
runner=docs/research/robolectric-ci/replay.py
tasks=(:app:testFdroidDebugUnitTest :app:testPlayDebugUnitTest)
# In a disposable checkout, run baseline with Robolectric 4.17, then restore the tested pin.
python3 "$runner" baseline "$out/baseline" -- "${tasks[@]}"
python3 "$runner" cold "$out/cold" -- "${tasks[@]}"
python3 "$runner" warm "$out/warm" --m2 "$out/cold/m2" -- "${tasks[@]}"
python3 docs/research/robolectric-ci/compare.py "$out"/{baseline,cold,warm}
```

These are the two app JVM variants registered by `:app:tasks --all` at the tested revision. Release packaging remains in normal CI; it does not register a separate app JVM task. The first hosted experiment tried to name those nonexistent release test tasks and stopped before executing tests.

The focused negative control uses the same `cold` command with Robolectric 4.17 and `:app:testFdroidDebugUnitTest --tests org.evsyukov.perigee.InterfaceLocaleTest`. It must fail on HTTP 429 in class setup, not on Gradle dependency resolution or fixture TLS. Do not use `--offline` until Gradle's dependencies are present; Gradle's `--offline` does not itself disable Robolectric SDK requests.

## Measured results

[Hosted experiment](https://github.com/juev/perigee/actions/runs/47296770078), on the app/test sources from `df10a08`; [raw logs and XML](https://github.com/juev/perigee/actions/runs/47296770078/artifacts/15823352087). Both JVM test tasks ran afresh in each of the three phases. For each flavor, the same 313 `(class, method)` identities passed in all three phases with no failures or skips.

| Phase | Gradle wall time | F-Droid summed suite time | Play summed suite time | SDK observation |
| --- | ---: | ---: | ---: | --- |
| 4.17, baseline | 222.5 s | 47.07 s | 43.98 s | Google mirror by explicit SDK URL; 213,431,622-byte jar |
| 4.18.1, cold | 122.6 s | 44.75 s | 41.08 s | 429 for JAR, POM, and both sidecars from the default URL; real mirror returned 200 for all four; SHA-512 validated before install |
| 4.18.1, warm | 88.1 s | 41.59 s | 41.09 s | Same 219,890,011-byte jar, local Maven hit and no SDK HTTP requests |

The wall times are one ordered run, not steady-state benchmarks. The baseline also compiled the app from scratch and changing the pin made part of the cold phase recompile. Warm ran later with incremental compilation. The cold–warm difference is not an isolated SDK-download timing. A real HTTP 429 on Gradle's own 4.17 POM had stopped [an earlier replay](https://github.com/juev/perigee/actions/runs/47296323976) before tests, so this experiment used Google's mirror for Gradle's normal libraries through a temporary init script. That did not change the SDK resolver's primary or change ordinary CI.

The [ordinary PR CI run](https://github.com/juev/perigee/actions/runs/47296780051) executed both JVM tasks and passed all four jobs, including the three emulator jobs. Its initial SDK-cache lookup missed and the successful build saved a 206,590,258-byte compressed archive to the PR merge ref (about 1.7 s from the archive command to the save confirmation on that runner). The [next PR run](https://github.com/juev/perigee/actions/runs/47299384896) restored the same archive (about 2.5 s from cache hit to restore confirmation). It later hit the existing intermittent server-ID assertion tracked in [#286](https://github.com/juev/perigee/issues/286); that same assertion failed on 4.17. The restore does not imply the workflow passed, and the PR ref's cache is not a default-branch cache.

## Which tests need Robolectric?

| Boundary | Current examples | Prefer |
| --- | --- | --- |
| Localized Android resources and Compose | `InterfaceLocaleTest`, `StylesScreenTest` | Keep the Android resource/semantics assertions. Moving these needs real device equivalents, not mocks. |
| Android storage, file routing, or model projections that use them | `BookImportTest`, `LibraryScanTest`, `SharedFilesTest`, `LibraryViewModelTest`, `OpdsViewModelTest`, `ReadingOutboxTest`, `PositionChoiceTest`, `ServerViewModelTest`, `ServerAreaViewModelTest`, `AppearanceProfileTest`, `UserCssPreferenceTest` | Split out independently testable pure decisions if useful; keep the storage, resources, and Android intent tests on the real boundary. |
| Speech | `ReadAloudEngineTest`, `ReadAloudTimingTest`, `ExternalTtsDetectTest` | Keep platform TTS/Looper assertions. The HTTP client is mixed: it uses real loopback HTTP but also Android Base64/logging and JSON. A JVM conversion must preserve those results, not stub the decoding being asserted. |
| Pure resource-free logic | `DiagnosticTraceTest` already uses ordinary JUnit; the draft-preview calculation is mixed into `AppearanceProfileTest` | The [opt-in patch](robolectric-ci/appearance-probe.patch) moves just the calculation test and its unchanged assertions into ordinary JUnit. The storage tests stay where they are. |

The diagnostic workflow runs only `DiagnosticTraceTest` on the JVM, not the app-wide suite. All 10 diagnostic JVM tests passed on the hosted runner with an empty SDK cache and both SDK endpoints blocked; there were no SDK requests. The release workflow builds packages; the device, bookOrbit and sharing workflows run instrumentation, not Robolectric.

The hosted experiment exited red after all of the above checks: the optional extraction probe was missing a `ReaderPrefs` import. With that import fixed, the original method passed on a local warm SDK cache, and the extracted method passed with an empty cache and no SDK requests. Its XML case time went from 2.463 s under Robolectric to 0.023 s in ordinary JUnit (one selected case in separate fresh JVM runs on the same host). This comparison includes first-test sandbox startup: moving one case out of a suite that still uses Robolectric does not save that startup for the suite. The patch is for replay only; no existing test was moved in the delivery.

**Recommendation:** retain Robolectric for now. [#29](https://github.com/juev/perigee/issues/29) moved platform-backed JVM tests off the emulator deliberately. Extract cleanly separable pure logic when it improves a test, but removing a few cases from the sandbox will not remove the SDK download from the remaining suite.

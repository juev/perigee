# A delayed match miss after a book download

[juev/perigee#286](https://github.com/juev/perigee/issues/286) tracks the intermittent Play Debug assertion. Both the [Robolectric 4.17 report](https://github.com/juev/perigee/actions/runs/47264777378/artifacts/15808848972) and the [4.18.1 report](https://github.com/juev/perigee/actions/runs/47299384896/artifacts/15824625680) show `expected:<70> but was:<null>` in `bookIsDownloadedIntoTheLibrary`. The F-Droid case passed in both reports. Neither report records what wrote the row or the exact ordering.

## Controlled reproduction

`ServerViewModelTest.lateMatchMissDoesNotUnlinkTheDownloadedBook` gives the startup match request two locally known, unlinked files and holds its response. The first row stands for a file visible after import but before its IDs are linked. A real download using the same file content saves book ID `7` and file ID `70` in Room; the test reads them back before releasing the empty match response. The other row's check timestamp proves the negative batch committed before the test reads the downloaded row again. On `dd1f41485fe1bee5dbd5ead36abfce24757ebaf2` with only the regression test added, that read hits the same missing-file-ID assertion; the original test passed in that invocation.

Before the fix, `matchLibrary` passed misses from its old snapshot to the same write that unlinks books when the server says a previously linked file is gone. The fix gives a hash miss its own conditional Room update: record the check only while the row still has no server file ID. The sync paths that explicitly invalidate a link are unchanged. This demonstrates a store-level race, not just a stale screen projection; it does not identify the actual ordering in the old CI runs or establish phone behavior.

Run the original and regression cases using the pinned SDK from the project:

```sh
git submodule update --init --recursive
./gradlew :app:testPlayDebugUnitTest \
  --tests 'org.evsyukov.perigee.server.ServerViewModelTest.bookIsDownloadedIntoTheLibrary' \
  --tests 'org.evsyukov.perigee.server.ServerViewModelTest.lateMatchMissDoesNotUnlinkTheDownloadedBook' \
  --no-build-cache --no-configuration-cache
```

To replay RED in an isolated checkout, apply only the `ServerViewModelTest.kt` diff to the baseline SHA above and run the same command. Run the unfiltered suites on the fixed tree with `./gradlew :app:testFdroidDebugUnitTest :app:testPlayDebugUnitTest --no-build-cache --no-configuration-cache`. No SDK pin, cache change, timeout change or test retry is needed to reproduce the ordering.

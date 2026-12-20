# Foliate trial — bookOrbit round trips, conflicts and rollback (#337, stage 3)

Isolated experiment on the disposable bookOrbit contract server. No live account,
production sync write, private book or phone is involved. Stage 1/2 evidence is in
[the trial report](../README.md).

## Scope and files

- `contract/src/androidTest/kotlin/org/evsyukov/perigee/contract/FoliateSyncContractTest.kt`
  — new real-client contract tests (`BookOrbit` + `Library` + `Accounts`) and raw endpoint pins.
- `contract/src/androidTest/kotlin/org/evsyukov/perigee/contract/{BookOrbitServer,ContractServer,ContractDevice}.kt`
  — shared contract test client: credential-bearing calls accept only the disposable
  loopback/emulator origin (`http://127.0.0.1:3070`, `localhost`, `[::1]` or `10.0.2.2`),
  disable redirects and proxies, and reject other origins before login.
- `contract/make_corpus.py` — adds `Contract Foliate` (`foliate/foliate.epub`), the same
  XHTML DOM as `plain.epub` with a separate title/author, so these tests have their own
  progress, bookmark and quote book. Existing books are unchanged.
- `contract/up.py` — waits for six seeded books; refuses redirects and ignores environment proxies.
- `docs/research/integrated-foliate/sync/verify.py` — offline fixture/locator verifier and
  optional disposable-origin HTTP probe mirroring the contract checks. The offline verifier
  parses and resolves EPUB CFIs and KOReader xpointers independently against the generated
  XHTML; server mode enforces `http://<loopback>:3070` before credentials, refuses redirects
  and ignores environment proxies.

## Locators under test

The trial reader writes foliate's `epubcfi(...)` strings into the existing xpointer-shaped
library columns (`Book.xpointer`, `Bookmark.xpointer`, `Quote.start`/`Quote.end`). bookOrbit
instead speaks KOReader xpointers on the devices' channel and keeps its own server CFI for
the web reader. The fixture passage (`Contract Foliate`, chapter 4, paragraph 16, text node
4, offsets 45–56) is:

| Locator | Value |
|---|---|
| Local trial CFI (point / end) | `epubcfi(/6/8!/4/2/36/7:45)` / `epubcfi(/6/8!/4/2/36/7:56)` |
| Documented engine xpointer | `/body/DocFragment[4]/body/div[1]/p[16]/text()[4].45` … `.56` |
| Exact passage | `keeps going` |

The CFI value is also a server CFI **when the server produces it**; what differs is the
role and conversion direction. A string that happens to be valid CFI syntax is not thereby
a KOReader xpointer. These strings come from the documented server replay for `Contract
Plain`; `Contract Foliate` has the identical XHTML/spine shape. The offline verifier parses
both grammars independently (package/spine steps, element steps, text-node step, offset;
`DocFragment[N]` and same-name element steps) and resolves them against the generated EPUB.
Both resolve to the exact anchor
`DocFragment[4]/body[1]/div[1]/p[16]/text()[4].45` … `.56`, not merely to the phrase
`keeps going` (which the fixture repeats in every paragraph). Wrong chapter
(`DocFragment[3]`, CFI `/6/6`), wrong paragraph (`p[15]`, CFI `/34`) and wrong offset
(`.44`) are asserted as negatives. In the Android tests, returned server xpointers are
compared by canonical structural anchor as well, not only by `textBetween` text. The
contract module does not load foliate-js; reader-side CFI resolution is covered separately
by the stage 2 packaged WebView tests.

## What the contract tests pin

`FoliateSyncContractTest` uses the disposable server from `contract/up.py`:

| Test | Real client / endpoint behaviour checked |
|---|---|
| `localCfiProgressIsKeptByTheDeviceChannelWhileTheServerKeepsItsOwnCfi` | `BookOrbit` pushes a local Foliate CFI as progress; devices get the same string back, `GET books/files/:id/progress` has `cfi: null` and raw `koreaderProgress`; a web save with a server CFI is converted to a KOReader `/body/...` xpointer; `syncPlace` offers that xpointer without overwriting the local CFI. Returned progress/offer xpointers must match the documented exact anchor. |
| `localCfiBookmarkIsRejectedWhileAServerCfiBookmarkArrivesAsXPointer` | `BookOrbit.syncMarks` bookmark exchange refuses a local CFI (`rejected: 1`, server list has none) while the local bookmark anchor stays exact; a web bookmark at a server CFI arrives as a `/body/...` xpointer at the documented exact anchor; posting the same web CFI twice returns the same bookmark id. Both the creation response and the duplicate response must carry the unique creation title before cleanup deletes that id. |
| `localCfiQuoteEndpointsRoundTripButTheWebEndpointHasNoCfi` | A local quote with two CFI endpoints is accepted by `annotations/exchange`, keeps both endpoints/text locally, is idempotent when re-sent with the same key, reaches another device as the same raw fields, and on the web endpoint has `cfi: null` / `positionStatus: failed`; a real xpointer probe produces a server CFI whose web-created quote comes back to each device as xpointers at the exact documented start/end anchors selecting the same words. |
| `staleProgressIsDroppedAndQuoteEditsFollowTheDeviceClock` | Two progress pushes answer 200; version 3.4+ keeps the newer push, 3.3 accepts the older one (the test branches on `GET /app-info`). A stale quote edit (`datetimeUpdated` older than creation) sent with the same key from a different device is `unchanged`; a later edit from that device is applied. |
| `trialCfiCanBeRolledBackToTheOriginalXPointer` | The engine xpointer produces a server CFI; replacing the copied book's place with a trial CFI leaves `cfi: null`; restoring the preserved original xpointer re-pushes it and restores the identical server CFI and page in the engine. The fixture file hash is unchanged. |

## Reproducible commands

From the repository root:

```sh
# Offline: deterministic fixtures, hashes and structural CFI/xpointer resolution (no network)
python3 docs/research/integrated-foliate/sync/verify.py

# Disposable server checks through the Android contract patterns (CI runs this class)
python3 contract/up.py --reset
./gradlew :contract:connectedDebugAndroidTest \
    -Pandroid.testInstrumentationRunnerArguments.bookorbitUrl=http://10.0.2.2:3070 \
    -Pandroid.testInstrumentationRunnerArguments.class=org.evsyukov.perigee.contract.FoliateSyncContractTest

# Optional raw-endpoint mirror against the same local disposable server
python3 docs/research/integrated-foliate/sync/verify.py --server http://127.0.0.1:3070
```

The Python probe refuses any non-disposable origin (`plain http` on port 3070 at
`127.0.0.1`, `localhost` or `::1`), refuses redirects and ignores environment proxies; the
Android test client allows the same loopback origins plus the emulator alias `10.0.2.2` on
port 3070, also without redirects or proxies. Both enforce this before sending the fixed
contract test credentials. The Python probe cleans up the bookmarks/annotations it creates
only after matching the unique creation title; it leaves progress rows on the disposable
`Contract Foliate` book.

## Results actually obtained locally (2026-12-20)

- `python3 docs/research/integrated-foliate/sync/verify.py` exited 0:
  - `foliate/foliate.epub` SHA-256 `253dbab3920e24762f22e9237f0c6575a7c05890e4c9f6e849f707794234539b`
  - `plain/plain.epub` SHA-256 `43063b57c095fa414bf6c87b5b1a74d5a0b0d5c8b6374da8af4e892c5c84d7c6`
  - Two independent corpus generations were byte-identical. Independent CFI and xpointer
    parsers resolved both books to `DocFragment[4]/body[1]/div[1]/p[16]/text()[4].45` …
    `.56` and `keeps going`; wrong-chapter (`DocFragment[3]`), wrong-paragraph (`p[15]`)
    and wrong-offset (`.44`) negatives were asserted; the wrong chapter/paragraph still
    contained the repeated phrase, so the verifier compares exact anchors. A server-style
    xpointer without optional `[1]` indices resolved to the same anchor.
- The local container has Docker CLI 26.1.5 but no running daemon:
  `docker info` → `Cannot connect to the Docker daemon at unix:///var/run/docker.sock`.
  The disposable bookOrbit server was therefore **not** started or exercised locally.
- `python3 -m py_compile contract/make_corpus.py contract/up.py docs/research/integrated-foliate/sync/verify.py`
  exited 0. Origin validation accepted `http://127.0.0.1:3070`,
  `http://localhost:3070/api/v1`, `http://[::1]:3070` and a trailing slash; it rejected
  `http://192.0.2.1:3070`, port `3071`, `https://`, URL userinfo, another path and a query
  before any connection attempt. The redirect handler refused a synthetic 302 (`HTTPError
  302 redirects are refused`). Environment proxies are disabled by an empty `ProxyHandler`.
- No local Gradle, APK, emulator or physical phone run was performed (task policy excludes
  local heavy builds). The Kotlin contract-test edits were reviewed but not compiled or
  executed locally. The production `:sync` HTTP client was not changed (its redirects are
  already disabled; the proxy/redirect hardening above is in the contract test client and
  Python probes). No live account, remote bookOrbit server or network write was used.

## Source-inspected server behaviour (not an execution result)

Read-only inspection of upstream tags `v3.3.0` (`e767358443419253eeed782518d6fc4f675d69fd`)
and `v3.13.0` (`c79c0a58346e229905ce894886e9cfe1333302fc`) explains the assertions:

- `koreader/syncs/progress` stores the device's `progress` string verbatim and only converts
  it to the shared `cfi` through `xpointerPointToCfi`; an `epubcfi(...)` string fails
  `parseXPointer`, leaving the web `cfi` null. A web save of a real CFI is converted back
  with `cfiPointToXpointer` for devices.
- `annotations/exchange` stores a device `posFormat: "xpointer"` position raw; the lazy web
  CFI backfill fails on the CFI string and records `positionStatus: failed`. The exchange
  still pushes the raw xpointer endpoints to other devices.
- `bookmarks/exchange` resolves each new `pos` with `xpointerPointToCfi` and counts a parse
  failure as `rejected`; the bookmark is not created. The current `BookOrbit` client still
  calls `bookmarkSent` for every change in the batch, so a rejected local bookmark is marked
  sent locally while remaining only on the device. That is a silent **sync** loss to flag,
  although the local anchor itself is preserved.
- Version 3.4+ drops a late lower progress push silently while answering 200; 3.3.0 accepts
  it. Quote content edits are compared with the device's last edit time via
  `datetimeUpdated`/`datetime`, so an older echo is ignored and a newer edit replaces it.
  In `v3.13.0`, a device that already has a confirmed state view (`deviceContent`) takes a
  note-only field change as its own even with an older clock; the stale-edit pin therefore
  sends the same key from a **different** device, whose cross-device path has no confirmed
  view and judges the edit time. `v3.3.0` also judges the cross-device edit time.
- `POST` routes are NestJS defaults and answer 201 as well as 200; `verify.py` accepts
  `200/201` for `POST books/query` and `200/201/204` for `POST books/files/:id/progress`.
- A web bookmark at the same CFI returns the existing bookmark rather than creating a
  duplicate. Because that id may be a pre-existing bookmark, both the Python probe and the
  Kotlin test require the unique creation title on the creation response and the duplicate
  response before cleanup deletes the id.

## CI and remaining gates

- No workflow edit is required for PR CI: `.github/workflows/ci.yml` already runs
  `:contract:connectedDebugAndroidTest` on the emulator in both the pinned `bookOrbit 3.3.0`
  and `bookOrbit latest` matrix legs, and the new test class is discovered automatically.
- The trial build does not start bookOrbit. Both PR matrix legs retain device reports for per-method verification.
- Still unexecuted: the Android contract test on the emulator (3.3.0 and latest), and any
  physical-phone or live-server verification. Those are the gates to read back before
  treating the compatibility claim as verified.

## Verdict (local evidence; contract execution pending)

A local Foliate CFI can travel through selected bookOrbit endpoints only as an opaque raw
string: progress and quotes preserve it for same-shape readers but produce no server CFI;
bookmarks are rejected outright. The server's own CFI is a distinct locator produced
from KOReader xpointers and converted back to xpointers, not to local Foliate CFIs. Rollback
works by restoring the preserved engine xpointer and re-pushing it (expected server CFI is
reproduced); production migration therefore needs a local CFI ↔ xpointer mapping layer and
must keep originals, not reuse the server as a converter. Verify with the CI contract XML
before any cutover. Next action: run PR CI, record its contract XML here, and link this
report from the trial index and #337.

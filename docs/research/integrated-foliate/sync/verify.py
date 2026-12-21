#!/usr/bin/env python3
"""Verify the public Foliate/bookOrbit locator fixtures, and optionally probe a local contract server.

Offline mode (default) regenerates the synthetic contract corpus, checks the deterministic
fixture hashes, and resolves the documented KOReader xpointer and EPUB CFI against the same
text node in the generated books.  It performs no network or account access.

Server mode (--server http://127.0.0.1:3070) only accepts the disposable contract origin:
plain HTTP on port 3070 at a loopback host.  It refuses any other origin, follows no
redirects, ignores environment proxies, and writes only to the disposable `contract/up.py`
test server with its fixed test account.  It pins the same progress, bookmark, quote,
stale-write and rollback behaviour as `FoliateSyncContractTest`, using the raw endpoints
rather than the Android client.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import posixpath
import re
import sys
import tempfile
import time
import urllib.error
import urllib.parse
import urllib.request
import xml.etree.ElementTree as ET
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[4]
CORPUS = ROOT / "contract" / "make_corpus.py"
EXPECTED_HASHES = {
    "foliate/foliate.epub": "253dbab3920e24762f22e9237f0c6575a7c05890e4c9f6e849f707794234539b",
    "plain/plain.epub": "43063b57c095fa414bf6c87b5b1a74d5a0b0d5c8b6374da8af4e892c5c84d7c6",
}
TRIAL_POINT_CFI = "epubcfi(/6/8!/4/2/36/7:45)"
TRIAL_END_CFI = "epubcfi(/6/8!/4/2/36/7:56)"
TRIAL_XPOINTER_START = "/body/DocFragment[4]/body/div[1]/p[16]/text()[4].45"
TRIAL_XPOINTER_END = "/body/DocFragment[4]/body/div[1]/p[16]/text()[4].56"
QUOTE_TEXT = "keeps going"
XHTML = "{http://www.w3.org/1999/xhtml}"
USERNAME = "reader"
PASSWORD = "Contract-Test-1"
KO_USERNAME = "reader-ko"
KO_PASSWORD = "ko-secret-1"
DISPOSABLE_PORT = 3070
LOOPBACK_HOSTS = {"127.0.0.1", "localhost", "::1"}
EXPECTED_ANCHOR_START = {"spine": 4, "path": (("body", 1), ("div", 1), ("p", 16)), "text": 4, "offset": 45}
EXPECTED_ANCHOR_END = {"spine": 4, "path": (("body", 1), ("div", 1), ("p", 16)), "text": 4, "offset": 56}


class NoRedirectHandler(urllib.request.HTTPRedirectHandler):
    """Refuse redirects so credentials and tokens never follow them to another origin."""

    def redirect_request(self, req, fp, code, msg, headers, newurl):
        raise urllib.error.HTTPError(req.full_url, code, "redirects are refused", headers, fp)


def open_without_redirect_or_proxy(request: urllib.request.Request, timeout: int):
    """Open a request with environment proxies disabled and redirects refused."""
    opener = urllib.request.build_opener(urllib.request.ProxyHandler({}), NoRedirectHandler())
    return opener.open(request, timeout=timeout)


def generate_corpus(target: Path) -> None:
    import subprocess

    subprocess.run([sys.executable, str(CORPUS), str(target)], check=True, cwd=ROOT)


def sha256(path: Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


def local_name(tag: str) -> str:
    return tag.rsplit("}", 1)[-1]


def element_children(element: ET.Element) -> list[ET.Element]:
    return [child for child in element if isinstance(child.tag, str)]


def direct_text_nodes(element: ET.Element) -> list[str]:
    """Text-node children of an element, in order (p.text then each child's tail)."""
    nodes: list[str] = []
    if element.text is not None:
        nodes.append(element.text)
    for child in element:
        if child.tail is not None:
            nodes.append(child.tail)
    return nodes


def element_anchor_path(root: ET.Element, target: ET.Element) -> tuple[tuple[str, int], ...]:
    parents = {child: parent for parent in root.iter() for child in parent}
    path: list[tuple[str, int]] = []
    current = target
    while current is not root:
        parent = parents[current]
        tag = local_name(current.tag).lower()
        same_tag = [child for child in element_children(parent) if local_name(child.tag).lower() == tag]
        path.append((tag, same_tag.index(current) + 1))
        current = parent
    return tuple(reversed(path))


def read_epub(epub: Path) -> dict:
    with zipfile.ZipFile(epub) as archive:
        container = ET.fromstring(archive.read("META-INF/container.xml"))
        rootfiles = [node for node in container.iter() if local_name(node.tag) == "rootfile"]
        assert len(rootfiles) == 1, rootfiles
        opf_path = rootfiles[0].attrib["full-path"]
        opf_dir = posixpath.dirname(opf_path)
        opf = ET.fromstring(archive.read(opf_path))
        manifest: dict[str, str] = {}
        spine_ids: list[str] = []
        for node in opf.iter():
            name = local_name(node.tag)
            if name == "item" and "id" in node.attrib and "href" in node.attrib:
                manifest[node.attrib["id"]] = node.attrib["href"]
            elif name == "itemref" and "idref" in node.attrib:
                spine_ids.append(node.attrib["idref"])
        assert len(spine_ids) == 4, spine_ids
        spine_hrefs: list[str] = []
        documents: dict[str, ET.Element] = {}
        for idref in spine_ids:
            full = posixpath.normpath(posixpath.join(opf_dir, manifest[idref]))
            spine_hrefs.append(full)
            documents[full] = ET.fromstring(archive.read(full))
        return {
            "opf": opf,
            "opf_dir": opf_dir,
            "manifest": manifest,
            "spine_ids": spine_ids,
            "spine_hrefs": spine_hrefs,
            "documents": documents,
        }


def parse_cfi_steps(part: str) -> list[tuple[int, int | None]]:
    steps: list[tuple[int, int | None]] = []
    for segment in part.strip("/").split("/"):
        match = re.fullmatch(r"(\d+)(?:\[[^\]]*\])?(?::(\d+))?", segment)
        assert match, f"bad CFI step {segment!r}"
        steps.append((int(match.group(1)), int(match.group(2)) if match.group(2) is not None else None))
    return steps


def resolve_cfi(epub: dict, cfi: str) -> dict:
    assert cfi.startswith("epubcfi(") and cfi.endswith(")"), cfi
    body = cfi[len("epubcfi(") : -1]
    assert "," not in body, "range CFI is not a point"
    package_part, separator, content_part = body.partition("!")
    assert separator, cfi
    current = epub["opf"]
    itemref_id = None
    for index, offset in parse_cfi_steps(package_part):
        assert offset is None and index % 2 == 0, (cfi, index)
        children = element_children(current)
        position = index // 2 - 1
        assert 0 <= position < len(children), (cfi, index, len(children))
        current = children[position]
        if local_name(current.tag) == "itemref":
            itemref_id = current.attrib["idref"]
    assert itemref_id is not None, cfi
    href = posixpath.normpath(posixpath.join(epub["opf_dir"], epub["manifest"][itemref_id]))
    spine_index = epub["spine_ids"].index(itemref_id) + 1
    root = epub["documents"][href]
    element = root
    text_index = None
    offset = None
    content_steps = parse_cfi_steps(content_part)
    for position, (index, step_offset) in enumerate(content_steps):
        if index % 2 == 0:
            children = element_children(element)
            child_position = index // 2 - 1
            assert 0 <= child_position < len(children), (cfi, index, len(children))
            element = children[child_position]
        else:
            assert position == len(content_steps) - 1, cfi
            nodes = direct_text_nodes(element)
            text_index = (index + 1) // 2
            assert 1 <= text_index <= len(nodes), (cfi, text_index, len(nodes))
            offset = step_offset if step_offset is not None else 0
    if text_index is None:
        raise AssertionError(f"CFI {cfi} does not end in a text point")
    assert offset is not None, cfi
    return make_anchor(epub, spine_index, root, element, text_index, offset)


def resolve_xpointer(epub: dict, xpointer: str) -> dict:
    match = re.fullmatch(r"/body(?:\[\d+\])?/DocFragment(?:\[(\d+)\])?(/.*)", xpointer.strip())
    assert match, xpointer
    spine_index = int(match.group(1) or 1)
    rest = match.group(2)
    offset = None
    offset_match = re.search(r"\.(\d+)$", rest)
    if offset_match:
        offset = int(offset_match.group(1))
        rest = rest[: offset_match.start()]
    href = epub["spine_hrefs"][spine_index - 1]
    root = epub["documents"][href]
    element = root
    text_index = None
    for segment in [part for part in rest.split("/") if part]:
        text_match = re.fullmatch(r"text\(\)(?:\[(\d+)\])?", segment)
        if text_match:
            assert text_index is None, xpointer
            text_index = int(text_match.group(1) or 1)
            nodes = direct_text_nodes(element)
            assert 1 <= text_index <= len(nodes), (xpointer, text_index, len(nodes))
            continue
        assert text_index is None, f"element step after text() in {xpointer}"
        step = re.fullmatch(r"([A-Za-z][\w:-]*)(?:\[(\d+)\])?", segment)
        assert step, (xpointer, segment)
        tag = step.group(1).lower()
        index = int(step.group(2) or 1)
        matches = [child for child in element_children(element) if local_name(child.tag).lower() == tag]
        assert 1 <= index <= len(matches), (xpointer, segment, len(matches))
        element = matches[index - 1]
    assert text_index is not None, f"xpointer {xpointer} has no text() step"
    return make_anchor(epub, spine_index, root, element, text_index, offset if offset is not None else 0)


def make_anchor(epub: dict, spine_index: int, root: ET.Element, element: ET.Element, text_index: int, offset: int) -> dict:
    nodes = direct_text_nodes(element)
    return {
        "spine": spine_index,
        "href": epub["spine_hrefs"][spine_index - 1],
        "path": element_anchor_path(root, element),
        "text": text_index,
        "offset": offset,
        "text_node": nodes[text_index - 1],
    }


def anchor_key(anchor: dict) -> dict:
    return {key: anchor[key] for key in ("spine", "path", "text", "offset")}


def anchor_label(anchor: dict) -> str:
    path = "".join(f"/{tag}[{index}]" for tag, index in anchor["path"])
    return f"DocFragment[{anchor['spine']}]{path}/text()[{anchor['text']}].{anchor['offset']}"


def verify_offline() -> dict:
    with tempfile.TemporaryDirectory(prefix="perigee-sync-fixture-") as tmp:
        first = Path(tmp) / "first"
        second = Path(tmp) / "second"
        generate_corpus(first)
        generate_corpus(second)
        actual_hashes = {}
        for relative, expected in EXPECTED_HASHES.items():
            a = first / relative
            b = second / relative
            assert a.read_bytes() == b.read_bytes(), f"{relative} is not deterministic"
            digest = sha256(a)
            actual_hashes[relative] = digest
            assert digest == expected, f"{relative}: {digest} != {expected}"

        details = {}
        for name in ("plain", "foliate"):
            epub = first / name / f"{name}.epub"
            model = read_epub(epub)
            cfi_start = resolve_cfi(model, TRIAL_POINT_CFI)
            cfi_end = resolve_cfi(model, TRIAL_END_CFI)
            xp_start = resolve_xpointer(model, TRIAL_XPOINTER_START)
            xp_end = resolve_xpointer(model, TRIAL_XPOINTER_END)

            for label, anchor, expected in (
                ("cfi start", cfi_start, EXPECTED_ANCHOR_START),
                ("cfi end", cfi_end, EXPECTED_ANCHOR_END),
                ("xpointer start", xp_start, EXPECTED_ANCHOR_START),
                ("xpointer end", xp_end, EXPECTED_ANCHOR_END),
            ):
                for field, value in expected.items():
                    assert anchor[field] == value, (name, label, field, anchor[field], value)
            assert cfi_start["href"].endswith("/c4.xhtml"), (name, cfi_start["href"])
            assert cfi_start["text_node"] == cfi_end["text_node"]
            assert xp_start["text_node"] == xp_end["text_node"]
            assert anchor_key(cfi_start) == anchor_key(xp_start)
            assert anchor_key(cfi_end) == anchor_key(xp_end)

            cfi_passage = cfi_start["text_node"][cfi_start["offset"] : cfi_end["offset"]]
            xp_passage = xp_start["text_node"][xp_start["offset"] : xp_end["offset"]]
            assert cfi_passage == QUOTE_TEXT == xp_passage, (name, repr(cfi_passage), repr(xp_passage))

            # Negative anchors: the fixture repeats "keeps going" in every paragraph,
            # so resolution must be judged by its exact structural anchor.
            wrong_chapter = resolve_cfi(model, "epubcfi(/6/6!/4/2/36/7:45)")
            wrong_paragraph = resolve_cfi(model, "epubcfi(/6/8!/4/2/34/7:45)")
            wrong_offset = resolve_cfi(model, "epubcfi(/6/8!/4/2/36/7:44)")
            wrong_chapter_xp = resolve_xpointer(model, "/body/DocFragment[3]/body/div[1]/p[16]/text()[4].45")
            wrong_paragraph_xp = resolve_xpointer(model, "/body/DocFragment[4]/body/div[1]/p[15]/text()[4].45")
            wrong_offset_xp = resolve_xpointer(model, "/body/DocFragment[4]/body/div[1]/p[16]/text()[4].44")
            expected_start_key = anchor_key(cfi_start)
            for label, anchor, field, wrong in (
                ("cfi wrong chapter", wrong_chapter, "spine", 3),
                ("cfi wrong paragraph", wrong_paragraph, "path", (("body", 1), ("div", 1), ("p", 15))),
                ("cfi wrong offset", wrong_offset, "offset", 44),
                ("xpointer wrong chapter", wrong_chapter_xp, "spine", 3),
                ("xpointer wrong paragraph", wrong_paragraph_xp, "path", (("body", 1), ("div", 1), ("p", 15))),
                ("xpointer wrong offset", wrong_offset_xp, "offset", 44),
            ):
                assert anchor_key(anchor) != expected_start_key, (name, label, anchor)
                assert anchor[field] == wrong, (name, label, anchor[field], wrong)
            assert wrong_chapter_xp["text_node"][wrong_chapter_xp["offset"] : wrong_chapter_xp["offset"] + len(QUOTE_TEXT)] == QUOTE_TEXT
            assert wrong_paragraph_xp["text_node"][wrong_paragraph_xp["offset"] : wrong_paragraph_xp["offset"] + len(QUOTE_TEXT)] == QUOTE_TEXT
            assert wrong_offset_xp["text_node"][wrong_offset_xp["offset"] : wrong_offset_xp["offset"] + len(QUOTE_TEXT)] != QUOTE_TEXT

            details[name] = {
                "chapter4": cfi_start["href"],
                "anchor_start": anchor_label(cfi_start),
                "anchor_end": anchor_label(cfi_end),
                "cfi_passage": cfi_passage,
                "xpointer_passage": xp_passage,
                "negatives": {
                    "cfi_wrong_chapter": anchor_label(wrong_chapter),
                    "cfi_wrong_paragraph": anchor_label(wrong_paragraph),
                    "cfi_wrong_offset": anchor_label(wrong_offset),
                    "xpointer_wrong_chapter": anchor_label(wrong_chapter_xp),
                    "xpointer_wrong_paragraph": anchor_label(wrong_paragraph_xp),
                    "xpointer_wrong_offset": anchor_label(wrong_offset_xp),
                },
            }
        return {"hashes": actual_hashes, "locators": details}


def partial_md5(path: Path) -> str:
    """KOReader's document fingerprint (identical to contract/BookOrbitServer.kt)."""
    digest = hashlib.md5()
    with path.open("rb") as handle:
        for index in range(-1, 11):
            offset = 0 if index < 0 else 1024 << (2 * index)
            handle.seek(offset)
            sample = handle.read(1024)
            if not sample:
                break
            digest.update(sample)
    return digest.hexdigest()


class Server:
    def __init__(self, url: str, timeout: int = 30):
        try:
            parsed = urllib.parse.urlparse(url)
            port = parsed.port
        except ValueError as error:
            raise SystemExit(f"--server is not a valid disposable contract origin: {error}") from error
        path = parsed.path.rstrip("/")
        if (
            parsed.scheme != "http"
            or parsed.hostname not in LOOPBACK_HOSTS
            or port != DISPOSABLE_PORT
            or parsed.username is not None
            or parsed.password is not None
            or parsed.query
            or parsed.fragment
            or path not in ("", "/api/v1")
        ):
            raise SystemExit(
                "--server only accepts the disposable contract origin "
                f"http://127.0.0.1:{DISPOSABLE_PORT} (localhost or [::1] allowed)"
            )
        self.base = url.rstrip("/")
        if not self.base.endswith("/api/v1"):
            self.base += "/api/v1"
        self.timeout = timeout
        self.token = ""

    def call(self, method: str, path: str, body: dict | None = None, headers: dict | None = None):
        data = json.dumps(body).encode() if body is not None else None
        request = urllib.request.Request(self.base + path, data=data, method=method)
        request.add_header("content-type", "application/json")
        for key, value in (headers or {}).items():
            request.add_header(key, value)
        try:
            with open_without_redirect_or_proxy(request, self.timeout) as response:
                raw = response.read().decode()
                return response.status, json.loads(raw) if raw else None
        except urllib.error.HTTPError as error:
            raw = error.read().decode()
            return error.code, json.loads(raw) if raw else None

    def jwt(self, method: str, path: str, body: dict | None = None):
        return self.call(method, path, body, {"authorization": f"Bearer {self.token}"})

    def koreader(self, method: str, path: str, body: dict | None = None):
        key = hashlib.md5(KO_PASSWORD.encode()).hexdigest()
        return self.call(method, path, body, {"x-auth-user": KO_USERNAME, "x-auth-key": key})

    def login(self):
        status, body = self.call(
            "POST", "/auth/login", {"username": USERNAME, "password": PASSWORD, "clientKind": "native"}
        )
        assert status in (200, 201), (status, body)
        self.token = body["accessToken"]
        status, body = self.jwt("POST", "/koreader/credentials", {"username": KO_USERNAME, "password": KO_PASSWORD})
        assert status in (200, 201, 409), (status, body)

    def book(self, title: str):
        status, body = self.jwt("POST", "/books/query", {"pagination": {"page": 0, "size": 50}})
        assert status in (200, 201), (status, body)
        for item in body["items"]:
            if item["title"] == title:
                return item["id"], item["files"][0]["id"]
        raise AssertionError(f"book {title!r} is not on the contract server")


def md5_text(text: str) -> str:
    return hashlib.md5(text.encode()).hexdigest()


def dt(millis: int) -> str:
    import datetime

    return datetime.datetime.fromtimestamp(millis / 1000, datetime.timezone.utc).strftime("%Y-%m-%d %H:%M:%S")


def exchange(server: Server, path: str, book_hash: str, device_id: str, keys: list, changes: list, complete: bool):
    body = {
        "deviceId": device_id,
        "deviceModel": "Perigee",
        "pluginVersion": "0.2.0",
        "books": [{"hash": book_hash, "keys": keys, "keysComplete": complete, "changes": changes}],
    }
    status, response = server.koreader("POST", path, body)
    assert status in (200, 201), (path, status, response)
    assert not response["unmatched"], response
    return response["results"][0]


def probe_server(url: str) -> dict:
    server = Server(url)
    server.login()
    with tempfile.TemporaryDirectory(prefix="perigee-sync-probe-") as tmp:
        generated = Path(tmp)
        generate_corpus(generated)
        book_hash = partial_md5(generated / "foliate" / "foliate.epub")
        model = read_epub(generated / "foliate" / "foliate.epub")
    book_id, file_id = server.book("Contract Foliate")
    status, info = server.jwt("GET", "/app-info")
    assert status == 200 and info.get("version"), (status, info)
    version = info["version"]
    now = int(time.time())
    results = {}

    # 1. Local Foliate CFI progress: the device channel keeps it, the web progress has no server CFI.
    status, body = server.koreader(
        "PUT", "/koreader/syncs/progress",
        {"document": book_hash, "percentage": 0.42, "progress": TRIAL_POINT_CFI,
         "device": "Probe", "device_id": "sync-probe-local-cfi", "timestamp": now},
    )
    assert status == 200, (status, body)
    status, latest = server.koreader("GET", f"/koreader/syncs/progress/{book_hash}")
    assert status == 200 and latest["progress"] == TRIAL_POINT_CFI, latest
    status, stored = server.jwt("GET", f"/books/files/{file_id}/progress")
    assert status == 200 and stored.get("cfi") is None, stored
    assert stored.get("koreaderProgress") == TRIAL_POINT_CFI, stored
    results["local_cfi_progress"] = {"cfi": stored.get("cfi"), "koreaderProgress": stored.get("koreaderProgress")}

    # 2. Server CFI saved by the web reader returns a converted KOReader xpointer.
    time.sleep(1.1)
    status, save = server.jwt(
        "POST", f"/books/files/{file_id}/progress", {"percentage": 65.0, "cfi": TRIAL_POINT_CFI}
    )
    assert status in (200, 201, 204), (status, save)
    status, pulled = server.koreader("GET", f"/koreader/syncs/progress/{book_hash}")
    assert status == 200 and pulled["progress"].startswith("/body/"), pulled
    assert pulled["progress"] != TRIAL_POINT_CFI and pulled["device"] == "web", pulled
    assert anchor_key(resolve_xpointer(model, pulled["progress"])) == anchor_key(resolve_xpointer(model, TRIAL_XPOINTER_START)), pulled
    results["server_cfi_progress"] = {"device": pulled["device"], "progress_prefix": pulled["progress"][:24]}

    # 3. Bookmark: a local CFI is rejected; a web bookmark CFI is converted to an xpointer.
    raw_title = f"probe bookmark {time.time_ns()}"
    stamp = dt(int((time.time() - 120) * 1000))
    result = exchange(
        server, "/koreader/plugin/bookmarks/exchange", book_hash, f"probe-bookmark-{time.time_ns()}",
        [], [{"datetime": stamp, "pos": TRIAL_POINT_CFI, "note": raw_title}], False,
    )
    assert result["accepted"] == 0 and result["rejected"] == 1, result
    status, bookmarks = server.jwt("GET", f"/books/{book_id}/bookmarks")
    assert status == 200 and not any(b.get("title") == raw_title for b in bookmarks), bookmarks
    results["cfi_bookmark"] = {"accepted": result["accepted"], "rejected": result["rejected"]}

    web_title = f"probe web bookmark {time.time_ns()}"
    status, made = server.jwt("POST", f"/books/{book_id}/bookmarks", {"cfi": TRIAL_POINT_CFI, "title": web_title})
    assert status in (200, 201) and made.get("title") == web_title and isinstance(made.get("id"), int), (
        status, made, web_title,
    )
    web_bookmark_id = made["id"]
    try:
        status, duplicate = server.jwt(
            "POST", f"/books/{book_id}/bookmarks", {"cfi": TRIAL_POINT_CFI, "title": f"duplicate {time.time_ns()}"}
        )
        assert (
            status in (200, 201)
            and duplicate.get("id") == web_bookmark_id
            and duplicate.get("title") == web_title
        ), duplicate
        device_id = f"probe-web-bookmark-{time.time_ns()}"
        result = exchange(server, "/koreader/plugin/bookmarks/exchange", book_hash, device_id, [], [], False)
        add = next((entry for entry in result["toApply"]["add"] if entry["serverId"] == web_bookmark_id), None)
        assert add is not None and add["pos"].startswith("/body/"), result
        assert anchor_key(resolve_xpointer(model, add["pos"])) == anchor_key(resolve_xpointer(model, TRIAL_XPOINTER_START)), add
        results["web_cfi_bookmark"] = {"pos_prefix": add["pos"][:24], "duplicate_id": duplicate["id"]}
    finally:
        server.jwt("DELETE", f"/books/{book_id}/bookmarks/{web_bookmark_id}")

    # 4. Quote: local CFI endpoints round-trip raw, but the web endpoint has no CFI.
    note = f"probe quote {time.time_ns()}"
    quote_stamp = dt(int((time.time() - 300) * 1000))
    text = QUOTE_TEXT
    change = {
        "datetime": quote_stamp, "drawer": "lighten", "color": "#FFE066", "text": text, "note": note,
        "chapter": "Chapter 4", "posFormat": "xpointer", "pos0": TRIAL_POINT_CFI, "pos1": TRIAL_END_CFI,
    }
    result = exchange(
        server, "/koreader/plugin/annotations/exchange", book_hash, f"probe-quote-{time.time_ns()}",
        [], [change], False,
    )
    assert result["applied"]["created"] == 1, result
    status, annotations = server.jwt("GET", f"/books/{book_id}/annotations")
    assert status == 200, (status, annotations)
    row = next(a for a in annotations if a.get("note") == note)
    annotation_id = row["id"]
    try:
        assert row.get("cfi") is None and row.get("positionStatus") == "failed", row
        other = exchange(
            server, "/koreader/plugin/annotations/exchange", book_hash, f"probe-other-{time.time_ns()}",
            [], [], False,
        )
        add = next((entry for entry in other["toApply"]["add"] if entry["serverId"] == annotation_id), None)
        assert add is not None and add["pos0"] == TRIAL_POINT_CFI and add["pos1"] == TRIAL_END_CFI, other
        results["cfi_quote"] = {"cfi": row.get("cfi"), "positionStatus": row.get("positionStatus"), "pos0": add["pos0"]}
    finally:
        server.jwt("DELETE", f"/books/{book_id}/annotations/{annotation_id}")

    # 5. Stale progress: both pushes answer 200; bookOrbit 3.4+ keeps the newer place.
    time.sleep(1.1)
    newer = int(time.time())
    older = newer - 60
    stale_device = f"probe-stale-{time.time_ns()}"
    status, body = server.koreader(
        "PUT", "/koreader/syncs/progress",
        {"document": book_hash, "percentage": 0.60, "progress": TRIAL_POINT_CFI,
         "device": "Probe", "device_id": stale_device, "timestamp": newer},
    )
    assert status == 200, body
    status, body = server.koreader(
        "PUT", "/koreader/syncs/progress",
        {"document": book_hash, "percentage": 0.20, "progress": TRIAL_END_CFI,
         "device": "Old Probe", "device_id": stale_device + "-old", "timestamp": older},
    )
    assert status == 200, body
    status, pulled = server.koreader("GET", f"/koreader/syncs/progress/{book_hash}")
    assert status == 200
    major_minor = re.match(r"^v?(\d+)\.(\d+)", version)
    modern = bool(major_minor) and (int(major_minor.group(1)), int(major_minor.group(2))) >= (3, 4)
    if modern:
        assert pulled["progress"] == TRIAL_POINT_CFI, pulled
    else:
        assert pulled["progress"] == TRIAL_END_CFI, pulled
    results["stale_progress"] = {"version": version, "modern": modern, "kept": pulled["progress"]}

    # 6. Quote stale edit conflict follows the device edit time. The edit arrives from a
    # different device with the same key: bookOrbit 3.13 keeps a per-device confirmed view,
    # so a same-device note-only edit is applied as that device's change regardless of the
    # older clock. The cross-device path has no confirmed view and judges the edit time.
    edit_stamp = dt(int((time.time() - 300) * 1000))
    probe_device = f"probe-conflict-{time.time_ns()}"
    edit_device = f"probe-conflict-edit-{time.time_ns()}"
    first_note = f"probe first {time.time_ns()}"
    stale_note = f"probe stale {time.time_ns()}"
    fresh_note = f"probe fresh {time.time_ns()}"
    base = {
        "datetime": edit_stamp, "drawer": "lighten", "color": "#FFE066", "text": f"conflict {first_note}",
        "note": first_note, "posFormat": "xpointer", "pos0": TRIAL_POINT_CFI, "pos1": TRIAL_END_CFI,
    }
    result = exchange(server, "/koreader/plugin/annotations/exchange", book_hash, probe_device, [], [base], False)
    assert result["applied"]["created"] == 1, result
    key = md5_text(f"{edit_stamp}|{TRIAL_POINT_CFI}")
    status, rows = server.jwt("GET", f"/books/{book_id}/annotations")
    conflict_row = next(a for a in rows if a.get("note") == first_note)
    conflict_id = conflict_row["id"]
    try:
        keys = [{"k": key, "dt": edit_stamp}]
        stale = dict(base, note=stale_note, datetimeUpdated=dt(int((time.time() - 600) * 1000)))
        result = exchange(server, "/koreader/plugin/annotations/exchange", book_hash, edit_device, keys, [stale], True)
        assert result["applied"]["updated"] == 0 and result["applied"]["unchanged"] == 1, result
        status, rows = server.jwt("GET", f"/books/{book_id}/annotations")
        assert next(a for a in rows if a["id"] == conflict_id)["note"] == first_note
        fresh = dict(base, note=fresh_note, datetimeUpdated=dt(int((time.time() - 60) * 1000)))
        result = exchange(server, "/koreader/plugin/annotations/exchange", book_hash, edit_device, keys, [fresh], True)
        assert result["applied"]["updated"] == 1, result
        status, rows = server.jwt("GET", f"/books/{book_id}/annotations")
        assert next(a for a in rows if a["id"] == conflict_id)["note"] == fresh_note
        results["quote_conflict"] = {"stale": "unchanged", "fresh": "updated", "edit_device": "distinct"}
    finally:
        server.jwt("DELETE", f"/books/{book_id}/annotations/{conflict_id}")

    # 7. Rollback: an original xpointer -> server CFI, then local CFI (no CFI), then restore.
    time.sleep(1.1)
    status, body = server.koreader(
        "PUT", "/koreader/syncs/progress",
        {"document": book_hash, "percentage": 0.35, "progress": TRIAL_XPOINTER_START,
         "device": "Probe", "device_id": "probe-rollback-a", "timestamp": int(time.time())},
    )
    assert status == 200, body
    status, original = server.jwt("GET", f"/books/files/{file_id}/progress")
    assert status == 200 and original.get("cfi"), original
    original_cfi = original["cfi"]
    time.sleep(1.1)
    status, body = server.koreader(
        "PUT", "/koreader/syncs/progress",
        {"document": book_hash, "percentage": 0.42, "progress": TRIAL_POINT_CFI,
         "device": "Probe", "device_id": "probe-rollback-b", "timestamp": int(time.time())},
    )
    assert status == 200, body
    status, trial = server.jwt("GET", f"/books/files/{file_id}/progress")
    assert status == 200 and trial.get("cfi") is None, trial
    time.sleep(1.1)
    status, body = server.koreader(
        "PUT", "/koreader/syncs/progress",
        {"document": book_hash, "percentage": 0.35, "progress": TRIAL_XPOINTER_START,
         "device": "Probe", "device_id": "probe-rollback-c", "timestamp": int(time.time())},
    )
    assert status == 200, body
    status, restored = server.jwt("GET", f"/books/files/{file_id}/progress")
    assert status == 200 and restored.get("cfi") == original_cfi, (original_cfi, restored)
    results["rollback"] = {"original_cfi": original_cfi, "trial_cfi": trial.get("cfi"), "restored_cfi": restored.get("cfi")}

    return results


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--server", help="loopback disposable contract server, e.g. http://127.0.0.1:3070")
    args = parser.parse_args()
    if args.server:
        result = probe_server(args.server)
        print(json.dumps(result, indent=2, sort_keys=True))
    else:
        result = verify_offline()
        print(json.dumps(result, indent=2, sort_keys=True))
    print("ok")
    return 0


if __name__ == "__main__":
    sys.exit(main())

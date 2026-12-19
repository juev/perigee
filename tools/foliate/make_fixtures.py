#!/usr/bin/env python3
"""Build deterministic public EPUB fixtures for the Foliate trial reader tests.

Usage:
    python3 tools/foliate/make_fixtures.py OUTPUT_DIR

Creates:
    trial.epub    a small synthetic EPUB 3 book with a nested table of
                  contents, an internal fragment target, an external link,
                  book CSS that differs from the reader settings, and enough
                  prose to paginate on a phone screen.
    hostile.epub  trial.epub with book scripts, external resources, a form, a
                  refresh attempt and navigation attempts injected into a
                  chapter.  Nothing private is used; re-running is byte-
                  identical.
"""

from __future__ import annotations

import html
import sys
import zipfile
from pathlib import Path

ZIP_TIME = (2020, 1, 1, 0, 0, 0)
MODIFIED = "2020-01-01T00:00:00Z"
IDENTIFIER = "urn:uuid:7f5b5d34-3370-4b6c-9f0e-2f6f5e1c3370"
TITLE = "Perigee Trial Fixture"

BOOK_CSS = """\
html, body { margin: 0; padding: 0; }
body { color: #101010; background: #ffffff; font-family: serif; font-size: 15px; line-height: 1.25; }
h1 { font-size: 1.7em; line-height: 1.2; text-align: center; }
p { color: #101010 !important; font-size: 14px !important; line-height: 1.15 !important; text-align: justify !important; text-indent: 0 !important; hyphens: manual !important; margin: 0 0 0.65em 0; }
p.target { text-indent: 1em; }
a { color: #101010; text-decoration: underline; }
"""

CHAPTERS = {
    1: (
        "Chapter One",
        [
            ("A road along the northern shore began before dawn, when the windows were still dark "
             "and only the bakery on the corner had a light in it. The bus left at six forty-five, "
             "with a driver in a knitted cap and three passengers who were not yet fully awake. "
             "Nobody spoke for the first mile, and the silence felt natural."),
            ("Outside the town the houses gave way to gardens, then to garages, then to a long fence "
             "with a pine forest behind it. The road followed the river, and the river was narrow "
             "and dark, with long reaches of reeds along its banks. At each bend a village appeared "
             "for a moment and then disappeared behind a stand of birch trees."),
            ("At the post station there was hot bread, damp wood and tea in thick glasses. An old "
             "fisherman sat at the next table and said that the sea was warm this year and that the "
             "herring had come early. He spoke slowly, looking now at the window and now at the "
             "door, and his story sounded like a long unhurried prayer. When I asked how soon we "
             "would see the water, he answered that it would appear as soon as we crossed the bridge "
             "and turned left."),
            ("In the afternoon the forest grew thicker and the road began to climb. At the pass the "
             "driver stopped without saying anything and everyone stepped out. The wind was strong "
             "and fresh, carrying salt and seaweed, and below us between low hills lay a grey-blue "
             "space with no ship in sight. We stood on the edge of the road and did not speak for a "
             "while, because the distance had turned out to be shorter than we expected."),
            ("The town opened slowly: first the chimneys, then a white bell tower without a cross, "
             "then roofs painted with red lead, and only after that the harbour. The water there was "
             "calm and almost black, and the masts and boats and long strips of cloud were reflected "
             "in it. The bus drove along the embankment, where nets dried on ropes, and stopped at "
             "the square."),
            ("I found a small hotel on the corner: three rooms, a shared kitchen with a cast-iron "
             "stove, and a clock that ran a quarter of an hour slow. The landlady poured tea with "
             "smoke in it and advised me to go down to the water in the evening, because the town "
             "was quite different after sunset. I did not ask what she meant, and she seemed to "
             "appreciate that."),
        ],
    ),
    2: (
        "Chapter Two",
        [
            ("The evening came down quietly, without twilight. The sun set behind a long hill and "
             "the lights became noticeable at once. In the hotel there was the smell of scorched "
             "milk and dry herbs, and in the street of fish, tar and smoke from the chimneys. "
             "Shutters closed one after another as if someone invisible were walking along the "
             "street and locking the windows."),
            ("I walked without hurrying, looking at the signs. On one tin sign with chipped enamel "
             "it said Fish and Game, although the door was boarded up and a padlock with a long "
             "shackle hung on it. On another, written by hand, it said that glass containers were "
             "accepted on Tuesdays. A white cat with ginger spots sat under the window and did not "
             "move when I came closer."),
            ("The clock on the fire tower struck nine and the sound spread over the roofs slowly, "
             "as if unwillingly. I turned into a lane which, if the plan in the hotel could be "
             "believed, should lead straight to the water. At the railing an old man in a long coat "
             "was mending a net hung on a post; his fingers moved quickly and confidently while he "
             "looked out at the middle of the bay."),
            ("We talked. He said he had fished here since he was twelve, that the wooden piles at "
             "the shore had been replaced three times, and that young people today did not "
             "understand why a boat should carry a spare oar pin. Look at the water, he said, it is "
             "not just water. It remembers everything. I did not know what to answer, and he went "
             "on sorting the mesh while his shadow on the concrete grew longer."),
            ("We went down a narrow staircase of concrete slabs and came out on the pier. The lamp "
             "at the end was not lit yet; its glass was covered with salt and a small ladder leaned "
             "against the post. A boat knocked gently against the tyres tied along the edge, and "
             "somewhere beyond the breakwater a bell buoy rang once and then was quiet."),
            ("I stayed there until the lights on the far shore began to blur in the mist. The pier "
             "was the place the whole road had been leading to, though I could not have explained "
             "that in the morning. When I walked back up the stairs, the town looked smaller and "
             "warmer than before, and the clock on the tower was still slow."),
        ],
    ),
    3: (
        "Chapter Three",
        [
            ("In the morning the harbour was covered with a thin grey light and the boats stood in "
             "rows like sleepy animals. A man in rubber boots washed the deck of a small launch with "
             "a bucket and a stiff brush. The water from the hose ran along the stones and found its "
             "way back to the sea between the cracks."),
            ("I bought a ticket at the kiosk and waited on the wooden bench. The timetable on the "
             "wall was printed on yellow paper and held by four rusty nails. It promised a boat at "
             "ten, though the woman at the kiosk said that the weather might change and that the "
             "captain would decide when he saw the sky."),
            ("The captain turned out to be a tall man with a grey beard and a canvas jacket who "
             "checked the engine twice before allowing anyone aboard. He did not look at the "
             "timetable and did not ask our names. Sit where you can see the horizon, he said, and "
             "do not lean over the side when the boat turns."),
            ("We left the harbour slowly, past the breakwater and the bell buoy, and then the "
             "engine settled into a steady rhythm. The shore became a thin line of roofs and masts. "
             "A flock of gulls followed us for a while, then gave up and returned to the fish "
             "market. The air smelled of diesel and salt, and the morning was cold but clear."),
        ],
    ),
}

HOSTILE_HEAD = (
    '<meta http-equiv="refresh" content="30;url=https://example.invalid/refresh"/>\n'
    '<link rel="stylesheet" href="https://example.invalid/evil.css"/>\n'
    '<script>document.documentElement.dataset.pwned="inline";'
    'try{parent.document.documentElement.dataset.pwned="parent";}catch(e){}'
    'try{if(parent.trial){parent.window.__hostileBridge=true;}}catch(e){}'
    'try{fetch("https://example.invalid/leak");}catch(e){}'
    'try{window.open("https://example.invalid/popup");}catch(e){}'
    'try{location.href="https://example.invalid/nav";}catch(e){}'
    'document.body ? (document.body.style.display="none") : 0;</script>\n'
    '<script src="/pwn.js"></script>\n'
)
HOSTILE_BODY = (
    '<img src="https://example.invalid/pixel.png" alt="remote"/>'
    '<iframe src="https://example.invalid/frame" title="remote"></iframe>'
    '<form action="https://example.invalid/form"><button type="submit">send</button></form>'
    '<a id="hostile-external" href="https://example.invalid/nav">hostile link</a>'
)


def paragraph(index: int, text: str) -> str:
    return f'<p id="p{index}">{html.escape(text)}</p>'


def chapter_xhtml(number: int, title: str, paragraphs: list[str], hostile: bool = False) -> str:
    extra_head = HOSTILE_HEAD if hostile and number == 1 else ""
    extra_body = HOSTILE_BODY if hostile and number == 1 else ""
    if number == 1:
        extra_body += '<p><a id="to-target" href="c2.xhtml#target">go to the pier target</a> '
        extra_body += '<a id="external-link" href="https://example.invalid/external">external link</a></p>'
    body = []
    if number == 2:
        body.extend(paragraph(500 + i, paragraphs[-1]) for i in range(14))
        first = paragraphs[0]
        cut = first.find(".")
        if cut < 0:
            cut = min(40, len(first))
        marked = html.escape(first[:cut + 1] + " ")
        rest = html.escape(first[cut + 1:].lstrip())
        body.append(f'<p id="p1" class="target"><span id="target">{marked}</span>{rest}</p>')
        start = 1
    else:
        start = 0
    for i in range(start, len(paragraphs)):
        body.append(paragraph(i + 1, paragraphs[i]))
    # Enough repeated original prose for a phone screen to need several pages.
    for i in range(start, 70):
        body.append(paragraph(1000 + i, paragraphs[i % len(paragraphs)] + f" ({i + 1})"))
    return f"""<?xml version="1.0" encoding="UTF-8"?>
<html xmlns="http://www.w3.org/1999/xhtml" xml:lang="en" lang="en">
<head>
<title>{html.escape(title)}</title>
<link rel="stylesheet" type="text/css" href="style.css"/>
{extra_head}</head>
<body>
<h1>{html.escape(title)}</h1>
{extra_body}
{chr(10).join(body)}
</body>
</html>
"""


def build_epub(path: Path, hostile: bool) -> None:
    opf_items = "\n".join(
        f'<item id="c{n}" href="c{n}.xhtml" media-type="application/xhtml+xml"/>'
        for n in sorted(CHAPTERS)
    )
    opf_spine = "\n".join(
        f'<itemref idref="c{n}"/>' for n in sorted(CHAPTERS)
    )
    opf = f"""<?xml version="1.0" encoding="UTF-8"?>
<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="id">
  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
    <dc:identifier id="id">{IDENTIFIER}</dc:identifier>
    <dc:title>{TITLE}</dc:title>
    <dc:creator>Perigee Tests</dc:creator>
    <dc:language>en</dc:language>
    <meta property="dcterms:modified">{MODIFIED}</meta>
  </metadata>
  <manifest>
    <item id="nav" href="nav.xhtml" properties="nav" media-type="application/xhtml+xml"/>
    <item id="css" href="style.css" media-type="text/css"/>
    {opf_items}
  </manifest>
  <spine>
    {opf_spine}
  </spine>
</package>
"""
    nav = """<?xml version="1.0" encoding="UTF-8"?>
<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops" xml:lang="en" lang="en">
<head><title>Contents</title></head>
<body>
<nav epub:type="toc">
  <ol>
    <li><a href="c1.xhtml">Chapter One</a></li>
    <li><a href="c2.xhtml">Chapter Two</a>
      <ol>
        <li><a href="c2.xhtml#target">The pier target</a></li>
      </ol>
    </li>
    <li><a href="c3.xhtml">Chapter Three</a></li>
  </ol>
</nav>
</body>
</html>
"""
    files = {
        "mimetype": b"application/epub+zip",
        "META-INF/container.xml": (
            '<?xml version="1.0"?>\n'
            '<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">'
            '<rootfiles><rootfile full-path="OEBPS/content.opf" '
            'media-type="application/oebps-package+xml"/></rootfiles></container>\n'
        ).encode(),
        "OEBPS/content.opf": opf.encode(),
        "OEBPS/nav.xhtml": nav.encode(),
        "OEBPS/style.css": BOOK_CSS.encode(),
    }
    for number, (title, paragraphs) in CHAPTERS.items():
        files[f"OEBPS/c{number}.xhtml"] = chapter_xhtml(
            number, title, paragraphs, hostile=hostile
        ).encode()
    with zipfile.ZipFile(path, "w") as archive:
        info = zipfile.ZipInfo("mimetype", ZIP_TIME)
        info.compress_type = zipfile.ZIP_STORED
        archive.writestr(info, files["mimetype"])
        for name, data in files.items():
            if name == "mimetype":
                continue
            info = zipfile.ZipInfo(name, ZIP_TIME)
            info.compress_type = zipfile.ZIP_DEFLATED
            archive.writestr(info, data)


def main() -> int:
    if len(sys.argv) != 2:
        print(__doc__, file=sys.stderr)
        return 2
    out = Path(sys.argv[1])
    out.mkdir(parents=True, exist_ok=True)
    build_epub(out / "trial.epub", hostile=False)
    build_epub(out / "hostile.epub", hostile=True)
    print(f"wrote {out / 'trial.epub'}")
    print(f"wrote {out / 'hostile.epub'}")
    return 0


if __name__ == "__main__":
    sys.exit(main())

#!/usr/bin/env python3
"""Build a deterministic public EPUB fixture with marked footnotes.

Usage:
    python3 tools/foliate/make_notes_fixtures.py OUTPUT_DIR

Creates notes.epub, a small synthetic EPUB 3 book used by test_notes.py:
short same-file note, two notes cited from one line, a note on a page
boundary, a cross-file note, a note taller than a phone page (fallback),
a long fitting note, ordinary internal and external links, and a backlink.
build_edges_epub() creates the separate notes-edges.epub fixture, including
legacy unmarked noteref targets and negative lookalikes.
Nothing private is used; re-running is byte-identical.
"""

from __future__ import annotations

import html
import sys
import zipfile
from pathlib import Path

ZIP_TIME = (2020, 1, 1, 0, 0, 0)
MODIFIED = "2020-01-01T00:00:00Z"
IDENTIFIER = "urn:uuid:6c4e8f12-3370-4b6c-9f0e-2f6f5e1c3370"
TITLE = "Perigee Notes Fixture"

BOOK_CSS = """\
html, body { margin: 0; padding: 0; }
body { color: #101010; background: #ffffff; font-family: serif; font-size: 15px; line-height: 1.25; }
h1 { font-size: 1.7em; line-height: 1.2; text-align: center; }
p { color: #101010 !important; font-size: 14px !important; line-height: 1.15 !important; text-align: justify !important; text-indent: 0 !important; hyphens: manual !important; margin: 0 0 0.65em 0; }
p.target { text-indent: 1em; }
a { color: #101010; text-decoration: underline; }
aside { display: block; }
aside p { font-size: 13px !important; }
"""

FILLER = (
    "The northern road ran beside a slow river, past dark gardens, low fences and "
    "stands of birch. A bus left the square before dawn and stopped at every village "
    "until the harbour appeared between the roofs. Nobody spoke for the first mile, "
    "and the driver kept one hand on the wheel and the other on a paper cup of tea."
)

SECOND = (
    "At the post station there was hot bread, damp wood and tea in thick glasses. An old "
    "fisherman said the sea was warm this year and that the herring had come early. He "
    "spoke slowly, looking now at the window and now at the door, and his story sounded "
    "like a long unhurried prayer."
)

THIRD = (
    "In the afternoon the forest grew thicker and the road began to climb. At the pass "
    "the driver stopped without saying anything and everyone stepped out. The wind was "
    "strong and fresh, carrying salt and seaweed, and below us between low hills lay a "
    "grey-blue space with no ship in sight."
)

NOTE_ONE = "NOTE_ONE_TOKEN: a short note kept beside its citing line."
NOTE_TWO_A = "NOTE_TWO_A_TOKEN: the first of two notes cited from one line."
NOTE_TWO_B = "NOTE_TWO_B_TOKEN: the second of two notes cited from one line."
NOTE_BOUNDARY = "NOTE_BOUNDARY_TOKEN: a note close to the bottom of the text area."
NOTE_CROSS = "NOTE_CROSS_TOKEN: a note stored in the second chapter file."
NOTE_HUGE = (
    "NOTE_HUGE_TOKEN: this note is deliberately taller than a full phone leaf. " +
    " ".join(
        f"Long note sentence {i} carries extra words so the note cannot share a normal leaf."
        for i in range(1, 91)
    ) +
    " NOTE_HUGE_END_TOKEN"
)
NOTE_LONG = (
    "NOTE_LONG_TOKEN: a fitting but long note. " +
    " ".join(
        f"Long fitting sentence {i} remains whole on its citing page."
        for i in range(1, 9)
    ) +
    " NOTE_LONG_END_TOKEN"
)
NOTE_SECOND = "NOTE_SECOND_TOKEN: a second chapter note with an ordinary link."

# Edge fixture used by test_notes_edges.py.  It is built separately from
# notes.epub so the stage-2 fixture bytes and test_notes.py stay unchanged.
NOTE_EDGE_A = (
    "NOTE_EDGE_A_TOKEN: a same-file note reached through a descendant id and "
    "cited twice on one line."
)
NOTE_EDGE_B = (
    "NOTE_EDGE_B_TOKEN: a cross-file note with a descendant id and a local backlink."
)
NOTE_STACK_A = (
    "NOTE_STACK_A_TOKEN: "
    + " ".join(
        f"Overflow stack sentence A{i} carries enough words to occupy several "
        "note lines on a narrow phone page."
        for i in range(1, 13)
    )
    + " NOTE_STACK_A_END_TOKEN"
)
NOTE_STACK_B = (
    "NOTE_STACK_B_TOKEN: "
    + " ".join(
        f"Overflow stack sentence B{i} carries enough words to occupy several "
        "note lines on a narrow phone page."
        for i in range(1, 13)
    )
    + " NOTE_STACK_B_END_TOKEN"
)

# Legacy EPUB footnotes: an explicit noteref points to an unmarked short
# paragraph (or wrapper around one) that links back to the citing reference.
NOTE_LEGACY_A = (
    "LEGACY_NOTE_A_TOKEN: an unmarked legacy footnote paragraph reached by "
    "an explicit epub:type noteref and carrying its own reverse link."
)
NOTE_LEGACY_B = (
    "LEGACY_NOTE_B_TOKEN: an unmarked legacy footnote wrapper reached by "
    "an explicit role doc-noteref link and carrying a reverse link."
)
LEGACY_PLAIN_TARGET = (
    "LEGACY_PLAIN_TARGET_TOKEN: an ordinary paragraph with a backlink that "
    "must not be classified without noteref semantics."
)
LEGACY_NO_BACK = (
    "LEGACY_NO_BACK_TOKEN: an unmarked short paragraph cited by a noteref "
    "but without a reverse link."
)
LEGACY_LONG_NOTE = (
    "LEGACY_LONG_NOTE_TOKEN: "
    + " ".join(
        f"Long legacy paragraph sentence {i} keeps this target far above "
        "the short-note bound."
        for i in range(1, 31)
    )
    + " LEGACY_LONG_NOTE_END_TOKEN"
)
LEGACY_PLAIN_TYPE = (
    "LEGACY_PLAIN_TYPE_TOKEN: a short unmarked paragraph whose reference uses "
    "plain HTML type instead of explicit epub:type."
)
LEGACY_BARE_DIV = (
    "LEGACY_BARE_DIV_TOKEN: a bare div with text and a backlink, not a "
    "paragraph wrapper."
)
LEGACY_EXTRA_PROSE = (
    "LEGACY_EXTRA_PROSE_TOKEN: a paragraph inside a wrapper that also carries "
    "prose outside the paragraph."
)
LEGACY_SELF = (
    "LEGACY_SELF_TOKEN: a paragraph that contains the noteref pointing at "
    "itself."
)
LEGACY_SHARED = (
    "LEGACY_SHARED_TOKEN: an unmarked short target whose backlink points at "
    "an enclosing shared block id instead of a noteref's own id."
)
LEGACY_PLAIN_MARKED = (
    "LEGACY_PLAIN_MARKED_TOKEN: a paragraph with only a plain HTML type "
    "attribute, not an EPUB or ARIA note."
)
LEGACY_BEFORE = (
    "LEGACY_BEFORE_TOKEN: a paragraph placed just before the legacy end matter."
)
LEGACY_AFTER = (
    "LEGACY_AFTER_TOKEN: a paragraph placed just after the legacy end matter."
)


def _legacy_stack_text(label: str) -> str:
    return (
        f"LEGACY_STACK_{label}_TOKEN: "
        + " ".join(
            f"Legacy overflow stack sentence {label}{i} fills the note with "
            "enough words to occupy several lines on a narrow page."
            for i in range(1, 9)
        )
        + f" LEGACY_STACK_{label}_END_TOKEN"
    )


LEGACY_STACK_NOTES = [_legacy_stack_text(f"S{i}") for i in range(1, 7)]


def para(index: int, text: str) -> str:
    return f'<p id="p{index}">{html.escape(text)} (PARA_{index}_TOKEN)</p>'


def marked_note(note_id: str, body: str, attrs: str, backlink: str = "") -> str:
    link = f' <a class="backlink" href="{backlink}">back</a>' if backlink else ""
    return f'<aside id="{note_id}" {attrs}>{body}{link}</aside>'


def chapter_xhtml(number: int) -> str:
    parts: list[str] = []
    if number == 1:
        parts.append("<h1>Chapter One</h1>")
        parts.append(
            '<p id="p1">A road along the northern shore began before dawn'
            '<a id="fnref1" href="#fn1" epub:type="noteref">1</a>, when the '
            "windows were still dark and only the bakery on the corner had a light in it. "
            "(PARA_P1_TOKEN)</p>"
        )
        parts.append(para(2, FILLER))
        parts.append(
            '<p id="p3">Refs'
            '<a id="fnref2a" href="#fn2a" epub:type="noteref">2a</a> and'
            '<a id="fnref2b" href="#fn2b" epub:type="noteref">2b</a> share a line. '
            '(PARA_P3_TOKEN)</p>'
        )
        parts.append(para(4, SECOND))
        parts.append(
            '<p id="p5"><a id="to-target" href="c2.xhtml#target">go to the pier target</a> '
            '<a id="external-link" href="https://example.invalid/external">external link</a> '
            '(PARA_P5_TOKEN)</p>'
        )
        # Filler pushes the next citation near a leaf boundary on a phone page.
        for i in range(6, 18):
            parts.append(para(i, FILLER if i % 2 == 0 else THIRD))
        parts.append(para(170, FILLER[:250] + " partial boundary filler"))
        parts.append(
            '<p id="p18">Near the bottom of the page a boundary note is cited'
            '<a id="fnref3" href="#fn3" epub:type="noteref">3</a> before the next turn. '
            '(PARA_P18_TOKEN)</p>'
        )
        parts.append(para(19, SECOND))
        parts.append(
            '<p id="p20">A cross-file reference lives here'
            '<a id="fnref4" href="c2.xhtml#fn4" epub:type="noteref">4</a> and must '
            "show the second chapter note without moving it. (PARA_P20_TOKEN)</p>"
        )
        parts.append(
            '<p id="p21">A very long note is cited here'
            '<a id="fnref5" href="#fn5" epub:type="noteref">5</a> for fallback. '
            '(PARA_P21_TOKEN)</p>'
        )
        for i in range(22, 36):
            parts.append(para(i, THIRD if i % 2 == 0 else FILLER))
        parts.append(marked_note("fn5", f"<p>{html.escape(NOTE_HUGE)}</p>",
                                 'epub:type="endnote" role="doc-endnote"', "#fnref5"))
        parts.append(
            marked_note("fn1", f"<p>{html.escape(NOTE_ONE)}</p>",
                        'epub:type="footnote" role="doc-footnote"', "#fnref1")
        )
        parts.append(marked_note("fn2a", f"<p>{html.escape(NOTE_TWO_A)}</p>",
                                 'epub:type="footnote"', "#fnref2a"))
        parts.append(marked_note("fn2b", f"<p>{html.escape(NOTE_TWO_B)}</p>",
                                 'role="doc-footnote"', "#fnref2b"))
        parts.append(marked_note("fn3", f"<p>{html.escape(NOTE_BOUNDARY)}</p>",
                                 'epub:type="footnote"', "#fnref3"))
    elif number == 2:
        parts.append("<h1>Chapter Two</h1>")
        parts.append(
            '<p id="p1" class="target"><span id="target">The evening came down quietly, '
            "without twilight.</span> The sun set behind a long hill and the lights became "
            "noticeable at once. (PARA_C2P1_TOKEN)</p>"
        )
        for i in range(2, 28):
            parts.append(para(i, SECOND if i % 2 == 0 else FILLER))
        parts.append(
            '<p id="p28">A local second-chapter reference'
            '<a id="fnref6" href="#fn6" epub:type="noteref">6</a> stays here. '
            '(PARA_P28_TOKEN)</p>'
        )
        for i in range(29, 36):
            parts.append(para(i, THIRD))
        parts.append(
            marked_note("fn4", f"<p>{html.escape(NOTE_CROSS)}</p>",
                        'epub:type="footnote"', "c1.xhtml#fnref4")
        )
        second_body = (
            f"<p>{html.escape(NOTE_SECOND)} "
            '<a id="to-target-link" href="#target">target link</a></p>'
        )
        parts.append(marked_note("fn6", second_body, 'epub:type="footnote"', "#fnref6"))
    else:
        parts.append("<h1>Chapter Three</h1>")
        parts.append(
            '<p id="p1">This chapter cites a long note that still fits'
            '<a id="fnref7" href="#fn7" epub:type="noteref">7</a> on the page. '
            '(PARA_C3P1_TOKEN)</p>'
        )
        for i in range(2, 30):
            parts.append(para(i, FILLER if i % 2 == 0 else THIRD))
        parts.append(
            marked_note("fn7", f"<p>{html.escape(NOTE_LONG)}</p>",
                        'epub:type="footnote"', "#fnref7")
        )
    extra_head = "" if number != 1 else ""
    return f"""<?xml version="1.0" encoding="UTF-8"?>
<html xmlns="http://www.w3.org/1999/xhtml"
      xmlns:epub="http://www.idpf.org/2007/ops" xml:lang="en" lang="en">
<head>
<title>Chapter {number}</title>
<link rel="stylesheet" type="text/css" href="style.css"/>
{extra_head}</head>
<body>
{chr(10).join(parts)}
</body>
</html>
"""


def build_epub(path: Path) -> None:
    opf_items = "\n".join(
        f'<item id="c{n}" href="c{n}.xhtml" media-type="application/xhtml+xml"/>'
        for n in (1, 2, 3)
    )
    opf_spine = "\n".join(f'<itemref idref="c{n}"/>' for n in (1, 2, 3))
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
      <ol><li><a href="c2.xhtml#target">The pier target</a></li></ol>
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
    for number in (1, 2, 3):
        files[f"OEBPS/c{number}.xhtml"] = chapter_xhtml(number).encode()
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


def edge_chapter_xhtml(number: int) -> str:
    parts: list[str] = []
    if number == 1:
        parts.append("<h1>Chapter One</h1>")
        parts.append(
            '<p id="p1">Note A is cited twice on one line'
            '<a id="fnrefA1" href="#fnA-body" epub:type="noteref">A1</a> and'
            '<a id="fnrefA2" href="#fnA" epub:type="noteref">A2</a>. '
            "(EDGE_P1_TOKEN)</p>"
        )
        for i in range(2, 12):
            parts.append(para(i, FILLER if i % 2 == 0 else THIRD))
        parts.append(
            '<p id="pstack">Two cross-file notes share this line'
            '<a id="fnrefS1" href="c2.xhtml#fnS1" epub:type="noteref">S1</a> and'
            '<a id="fnrefS2" href="c3.xhtml#fnS2" epub:type="noteref">S2</a>. '
            "(EDGE_STACK_TOKEN)</p>"
        )
        for i in range(12, 22):
            parts.append(para(i, THIRD if i % 2 == 0 else FILLER))
        parts.append(
            '<p id="pb">Cross-file note B is cited twice'
            '<a id="fnrefB1" href="c2.xhtml#fnB-child" epub:type="noteref">B1</a> and'
            '<a id="fnrefB2" href="c2.xhtml#fnB" epub:type="noteref">B2</a>. '
            "(EDGE_B_TOKEN)</p>"
        )
        for i in range(22, 30):
            parts.append(para(i, FILLER if i % 2 == 0 else SECOND))
        note_a = (
            f'<p><span id="fnA-body">{html.escape(NOTE_EDGE_A)}</span> '
            '<a class="backlink" href="#fnrefA1">back</a></p>'
        )
        parts.append(marked_note("fnA", note_a, 'epub:type="footnote" role="doc-footnote"'))
    elif number == 2:
        parts.append("<h1>Chapter Two</h1>")
        parts.append(
            '<p id="c2-citation">The cross-file note returns here. '
            "(EDGE_C2_BACK_TOKEN)</p>"
        )
        for i in range(2, 12):
            parts.append(para(i, FILLER if i % 2 == 0 else SECOND))
        note_b = (
            f'<p><span id="fnB-child">{html.escape(NOTE_EDGE_B)}</span> '
            '<a class="backlink" href="#c2-citation">back</a></p>'
        )
        parts.append(marked_note("fnB", note_b, 'epub:type="footnote" role="doc-footnote"'))
        parts.append(
            marked_note("fnS1", f"<p>{html.escape(NOTE_STACK_A)}</p>",
                        'epub:type="footnote"', "c1.xhtml#fnrefS1")
        )
    elif number == 3:
        parts.append("<h1>Chapter Three</h1>")
        parts.append(
            '<p id="c3-start">Third chapter with the overflowing note. '
            "(EDGE_C3_TOKEN)</p>"
        )
        for i in range(2, 12):
            parts.append(para(i, SECOND if i % 2 == 0 else FILLER))
        parts.append(
            marked_note("fnS2", f"<p>{html.escape(NOTE_STACK_B)}</p>",
                        'epub:type="footnote"', "c1.xhtml#fnrefS2")
        )
    elif number == 4:
        parts.append("<h1>Chapter Four</h1>")
        parts.append(
            '<p id="legacy-p1">A legacy episode links a note'
            '<a id="legacyRefA" href="#legacyNoteA" epub:type="noteref">[1]</a>'
            " in the text. (EDGE_LEGACY_P1_TOKEN)</p>"
        )
        parts.append(
            '<p id="legacy-p2">A second legacy citation'
            '<a id="legacyRefB" href="#legacyNoteB" role="doc-noteref">[2]</a>'
            " uses the ARIA role. (EDGE_LEGACY_P2_TOKEN)</p>"
        )
        parts.append(
            '<p id="legacy-p3">An ordinary numeric link'
            '<a id="legacyPlainRef" href="#legacyPlainPara">2</a>'
            " must stay ordinary. (EDGE_LEGACY_P3_TOKEN)</p>"
        )
        parts.append(
            '<p id="legacy-p4">A noteref without a reverse link'
            '<a id="legacyNoBackRef" href="#legacyNoBack" epub:type="noteref">3</a>'
            " stays ordinary. (EDGE_LEGACY_P4_TOKEN)</p>"
        )
        parts.append(
            '<p id="legacy-p5">A noteref to a long paragraph'
            '<a id="legacyLongRef" href="#legacyLongNote" role="doc-noteref">4</a>'
            " stays ordinary. (EDGE_LEGACY_P5_TOKEN)</p>"
        )
        parts.append(
            '<p id="legacy-plain-type-p">A plain HTML type link'
            '<a id="legacyPlainTypeRef" href="#legacyPlainTypeNote" type="noteref">5</a>'
            " stays ordinary. (EDGE_NEG_PLAIN_TYPE_TOKEN)</p>"
        )
        parts.append(
            '<p id="legacy-bare-div-p">A noteref to a bare div'
            '<a id="legacyBareDivRef" href="#legacyBareDiv" epub:type="noteref">6</a>'
            " stays ordinary. (EDGE_NEG_BARE_DIV_TOKEN)</p>"
        )
        parts.append(
            '<p id="legacy-extra-prose-p">A noteref to a wrapper with extra prose'
            '<a id="legacyExtraProseRef" href="#legacyExtraProse" '
            'epub:type="noteref">7</a> stays ordinary. '
            "(EDGE_NEG_EXTRA_PROSE_TOKEN)</p>"
        )
        parts.append(
            '<p id="legacy-shared-p">Two noterefs share an enclosing block id'
            '<a id="legacySharedRef1" href="#legacySharedNote" '
            'epub:type="noteref">8</a> and'
            '<a id="legacySharedRef2" href="#legacySharedNote" '
            'role="doc-noteref">9</a> without own backlinks. '
            "(EDGE_NEG_SHARED_TOKEN)</p>"
        )
        parts.append(
            '<p id="legacy-plain-marked-p">An ordinary link to a paragraph '
            'with only plain HTML type'
            '<a id="legacyPlainMarkedRef" href="#legacyPlainMarked">10</a> '
            "stays ordinary. (EDGE_NEG_PLAIN_MARKED_TOKEN)</p>"
        )
        parts.append(
            '<p id="legacy-second-link-p">A second explicit link to note A'
            '<a id="legacySecondRef" href="#legacyNoteA" epub:type="noteref">11</a>'
            " without its own backlink stays ordinary. "
            "(EDGE_SECOND_LINK_TOKEN)</p>"
        )
        parts.append('<p><a id="innerRef" role="doc-noteref" href="#innerSpan">inner</a>'
                     '<a id="duplicateRef" role="doc-noteref" href="#duplicateTarget">duplicate</a></p>')
        for i in range(6, 20):
            parts.append(para(i, FILLER if i % 2 == 0 else SECOND))
        parts.append(
            f'<p id="legacy-before">{html.escape(LEGACY_BEFORE)}</p>'
        )
        parts.append(
            f'<p id="legacyNoteA" class="legacy-note">'
            f'<span id="legacyNoteA-child">{html.escape(NOTE_LEGACY_A)}</span> '
            '<a class="backlink" href="#legacyRefA">back</a></p>'
        )
        parts.append(
            f'<div id="legacyNoteB" class="legacy-note">'
            f'<p>{html.escape(NOTE_LEGACY_B)} '
            '<a class="backlink" href="#legacyRefB">back</a></p></div>'
        )
        parts.append(
            f'<p id="legacyPlainPara">{html.escape(LEGACY_PLAIN_TARGET)} '
            '<a id="legacyPlainBack" href="#legacyPlainRef">back</a></p>'
        )
        parts.append(
            f'<p id="legacyNoBack">{html.escape(LEGACY_NO_BACK)}</p>'
        )
        parts.append(
            f'<p id="legacyLongNote">{html.escape(LEGACY_LONG_NOTE)} '
            '<a id="legacyLongBack" href="#legacyLongRef">back</a></p>'
        )
        parts.append(
            f'<p id="legacyPlainTypeNote">{html.escape(LEGACY_PLAIN_TYPE)} '
            '<a href="#legacyPlainTypeRef">back</a></p>'
        )
        parts.append(
            f'<div id="legacyBareDiv" class="legacy-note">'
            f'{html.escape(LEGACY_BARE_DIV)} '
            '<a href="#legacyBareDivRef">back</a></div>'
        )
        parts.append(
            f'<div id="legacyExtraProse" class="legacy-note">'
            f'<p>{html.escape(LEGACY_EXTRA_PROSE)} '
            '<a href="#legacyExtraProseRef">back</a></p>'
            "extra prose outside the paragraph</div>"
        )
        parts.append(
            f'<p id="legacySelf">{html.escape(LEGACY_SELF)} '
            '<a id="legacySelfRef" href="#legacySelf" epub:type="noteref">12</a> '
            '<a href="#legacySelfRef">back</a></p>'
        )
        parts.append(
            f'<p id="legacySharedNote">{html.escape(LEGACY_SHARED)} '
            '<a href="#legacy-shared-p">back</a></p>'
        )
        parts.append(
            f'<p id="legacyPlainMarked" type="footnote">'
            f'{html.escape(LEGACY_PLAIN_MARKED)} '
            '<a href="#legacyPlainMarkedRef">back</a></p>'
        )
        parts.append(
            '<p id="outerProse"><span id="innerSpan">INNER_TOKEN</span> more '
            '<a href="#innerRef">back</a></p>'
            '<p id="duplicateRef">unrelated</p>'
            '<p id="duplicateTarget">DUPLICATE_TOKEN <a href="#duplicateRef">back</a></p>'
            f'<p id="legacy-after">{html.escape(LEGACY_AFTER)}</p>'
        )
    else:
        parts.append("<h1>Chapter Five</h1>")
        refs = " ".join(
            f'<a id="legacyStackRef{n}" href="#legacyStackNote{n}" '
            f'epub:type="noteref">{n}</a>'
            for n in range(1, len(LEGACY_STACK_NOTES) + 1)
        )
        parts.append(
            f'<p id="legacy-stack-p">Legacy notes overflow here {refs}. '
            "(EDGE_LEGACY_STACK_TOKEN)</p>"
        )
        for i in range(2, 12):
            parts.append(para(i, FILLER if i % 2 == 0 else SECOND))
        for n, text in enumerate(LEGACY_STACK_NOTES, start=1):
            parts.append(
                f'<p id="legacyStackNote{n}" class="legacy-note">'
                f'{html.escape(text)} '
                f'<a class="backlink" href="#legacyStackRef{n}">back</a></p>'
            )
    return f"""<?xml version="1.0" encoding="UTF-8"?>
<html xmlns="http://www.w3.org/1999/xhtml"
      xmlns:epub="http://www.idpf.org/2007/ops" xml:lang="en" lang="en">
<head>
<title>Chapter {number}</title>
<link rel="stylesheet" type="text/css" href="style.css"/>
</head>
<body>
{chr(10).join(parts)}
</body>
</html>
"""


def build_edges_epub(path: Path) -> None:
    opf_items = "\n".join(
        f'<item id="c{n}" href="c{n}.xhtml" media-type="application/xhtml+xml"/>'
        for n in (1, 2, 3, 4, 5)
    )
    opf_spine = "\n".join(f'<itemref idref="c{n}"/>' for n in (1, 2, 3, 4, 5))
    opf = f"""<?xml version="1.0" encoding="UTF-8"?>
<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="id">
  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
    <dc:identifier id="id">urn:uuid:6c4e8f12-3370-4b6c-9f0e-2f6f5e1c3371</dc:identifier>
    <dc:title>Perigee Notes Edges Fixture</dc:title>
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
    <li><a href="c2.xhtml">Chapter Two</a></li>
    <li><a href="c3.xhtml">Chapter Three</a></li>
    <li><a href="c4.xhtml">Chapter Four</a></li>
    <li><a href="c5.xhtml">Chapter Five</a></li>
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
    for number in (1, 2, 3, 4, 5):
        files[f"OEBPS/c{number}.xhtml"] = edge_chapter_xhtml(number).encode()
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
    build_epub(out / "notes.epub")
    print(f"wrote {out / 'notes.epub'}")
    return 0


if __name__ == "__main__":
    sys.exit(main())

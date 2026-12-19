// Perigee patched-crengine desktop probe for the perigee-three trial.
// Built against the cached libcrengine.a from perigee-epub-fill (no rebuild).
// Sets up LVDocView exactly as engine/tools/desktop/gaps.cpp does, then adds:
//   --lines FILE      page text reconstructed from per-character rects (visual lines)
//   --coords FILE     page/line coordinates for each visual line
//   --blocks FILE     perigee::pageReadingBlocks (main flow + relocated footnotes)
//   --search Q        repeatable; locates text via ldomXRange::findText + selection
//   --search-out FILE search report (flow rects, pages, resolved color, selection)
//   --color-ppm DIR   render pages into 32-bit color PPM files
#include <algorithm>
#include <chrono>
#include <climits>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <map>
#include <set>
#include <string>
#include <tuple>
#include <utility>
#include <vector>

#include "hyphman.h"
#include "lvdocview.h"
#include "lvdocviewprops.h"
#include "lvdrawbuf.h"
#include "lvfntman.h"
#include "lvrend.h"
#include "lvstring.h"
#include "lvstsheet.h"
#include "lvtinydom.h"

#include "../../../engine/src/main/cpp/jni/font_metrics.h"
#include "../../../engine/src/main/cpp/jni/owner_css.h"
#include "../../../engine/src/main/cpp/jni/page_reading_blocks.h"

namespace {

const int KERNING_LIGHT = 2;

const char* EXTRA_CSS =
    "body, p, li { text-align: justify !important; }\n"
    "body[name=\"notes\"] section, body[name=\"comments\"] section, *[type~=\"footnote\"], *[type~=\"note\"], "
    "*[type~=\"endnote\"], *[type~=\"rearnote\"], *[role~=\"doc-footnote\"], *[role~=\"doc-endnote\"]"
    " { -cr-hint: footnote-inpage; margin: 0 !important; -cr-only-if: not-inline; font-size: 80% !important; }\n"
    "body[name=\"notes\"] section p, body[name=\"comments\"] section p, *[type~=\"footnote\"] p, *[type~=\"note\"] p, "
    "*[type~=\"endnote\"] p, *[type~=\"rearnote\"] p, *[role~=\"doc-footnote\"] p, *[role~=\"doc-endnote\"] p"
    " { margin-top: 0 !important; margin-bottom: 0 !important; }\n"
    "section title + section title { page-break-before: auto !important; }\n";

[[noreturn]] void fail(const char* msg) {
    std::fprintf(stderr, "cr_probe: %s\n", msg);
    std::exit(2);
}

std::string jsonEscape(const std::string& s) {
    std::string o;
    for (unsigned char c : s) {
        switch (c) {
            case '\\': o += "\\\\"; break;
            case '"': o += "\\\""; break;
            case '\n': o += "\\n"; break;
            case '\r': o += "\\r"; break;
            case '\t': o += "\\t"; break;
            default:
                if (c < 0x20) { char b[8]; std::snprintf(b, sizeof b, "\\u%04x", c); o += b; }
                else o += static_cast<char>(c);
        }
    }
    return o;
}

struct VisChar {
    int page;
    int y;
    int x;
    int right;
    lChar32 ch;
    int order;
    ldomNode* node;
    int offset;
};

struct VisLine {
    int page;
    int y;
    int x0;
    int x1;
    std::string text;
    ldomNode* firstNode = nullptr;
    int firstOffset = -1;
    ldomNode* lastNode = nullptr;
    int lastOffset = -1;
    lChar32 firstCh = 0;
    lChar32 lastCh = 0;
};

std::string stripSoftHyphensAndSpaces(const std::string& s) {
    // Remove soft hyphens; keep ordinary characters.
    std::string out;
    for (size_t i = 0; i < s.size();) {
        unsigned char c = static_cast<unsigned char>(s[i]);
        if (c == 0xC2 && i + 1 < s.size() && static_cast<unsigned char>(s[i + 1]) == 0xAD) { i += 2; continue; }
        out += s[i++];
    }
    return out;
}

class CharCollector : public ldomNodeCallback {
public:
    CharCollector(int page, int leafStart, int leafEnd, std::vector<VisChar>& out, int& order)
        : page(page), leafStart(leafStart), leafEnd(leafEnd), out(out), order(order) {}
    bool onElement(ldomXPointerEx* at) override {
        return at->getNode()->getRendMethod() != erm_invisible;
    }
    void onText(ldomXRange* range) override {
        auto& start = range->getStart();
        auto& end = range->getEnd();
        ldomNode* node = start.getNode();
        if (!node || !node->isText()) return;
        int begin = start.getOffset();
        int finish = end.getOffset();
        lString32 txt = node->getText();
        if (finish > txt.length()) finish = txt.length();
        for (int off = begin; off < finish; ++off) {
            lChar32 ch = txt[off];
            if (ch == 0x00AD) continue; // soft hyphen is rendered by the hyphenator, not text
            ldomXPointer p(node, off);
            lvRect rc;
            if (!p.getRectEx(rc, true)) continue;
            if (rc.isEmpty() && ch != U' ') continue;
            int pointY = p.toPoint(true).y;
            if (pointY < leafStart || pointY >= leafEnd) continue;
            VisChar vc;
            vc.page = page;
            vc.y = pointY;
            vc.x = rc.left;
            vc.right = rc.right;
            vc.ch = ch;
            vc.order = order++;
            vc.node = node;
            vc.offset = off;
            out.push_back(vc);
        }
    }
private:
    int page;
    int leafStart;
    int leafEnd;
    std::vector<VisChar>& out;
    int& order;
};

class NodeColorCollector : public ldomNodeCallback {
public:
    explicit NodeColorCollector(ldomNode* start) : start(start) {}
    bool found = false;
    int color = -1;
    std::string tag;
    bool onElement(ldomXPointerEx*) override { return true; }
    void onText(ldomXRange*) override {}
private:
    ldomNode* start;
};

} // namespace

int main(int argc, char** argv) {
    std::string book, face, css = "fb2.css", data = "../../../third_party/crengine/cr3gui/data";
    std::string outCsv, linesFile, coordsFile, blocksFile, searchOut, colorDir, userCssFile;
    std::string hyphenation = "on";
    std::vector<std::pair<std::string, std::string>> fonts;
    std::vector<std::string> searches;
    int size = 0, width = 0, height = 0, dpi = 96, lineSpacing = 100, weight = 400;
    int condensing = 75, hinting = 2, kerning = KERNING_LIGHT, fractional = 0, monospaceScale = 100;
    for (int i = 1; i < argc; i++) {
        std::string flag = argv[i];
        if (i + 1 >= argc) fail((flag + " wants a value").c_str());
        std::string value = argv[++i];
        if (flag == "--book") book = value;
        else if (flag == "--face") face = value;
        else if (flag == "--css") css = value;
        else if (flag == "--data") data = value;
        else if (flag == "--size-px") size = std::atoi(value.c_str());
        else if (flag == "--width-px") width = std::atoi(value.c_str());
        else if (flag == "--height-px") height = std::atoi(value.c_str());
        else if (flag == "--render-dpi") dpi = std::atoi(value.c_str());
        else if (flag == "--line-spacing") lineSpacing = std::atoi(value.c_str());
        else if (flag == "--hyphenation") hyphenation = value;
        else if (flag == "--out") outCsv = value;
        else if (flag == "--lines") linesFile = value;
        else if (flag == "--coords") coordsFile = value;
        else if (flag == "--blocks") blocksFile = value;
        else if (flag == "--search") searches.push_back(value);
        else if (flag == "--search-out") searchOut = value;
        else if (flag == "--color-ppm") colorDir = value;
        else if (flag == "--user-css") userCssFile = value;
        else if (flag == "--weight") weight = std::atoi(value.c_str());
        else if (flag == "--font") {
            auto eq = value.find('=');
            if (eq == std::string::npos || eq == 0) fail("--font wants NAME=PATH");
            fonts.emplace_back(value.substr(0, eq), value.substr(eq + 1));
        } else fail(("unknown flag " + flag).c_str());
    }
    if (book.empty() || face.empty() || fonts.empty() || !size || !width || !height)
        fail("--book --font --face --size-px --width-px --height-px required");
    if (!outCsv.empty()) {
        if (FILE* f = std::fopen(outCsv.c_str(), "w")) std::fclose(f);
        setenv("PERIGEE_GAPS_CSV", outCsv.c_str(), 1);
    } else unsetenv("PERIGEE_GAPS_CSV");

    InitFontManager(lString8());
    HyphMan::initDictionaries(Utf8ToUnicode((data + "/hyph/").c_str()));
    for (const auto& font : fonts) {
        if (!fontMan->RegisterFont(lString8(font.second.c_str()))) {
            std::fprintf(stderr, "cr_probe: cannot register %s\n", font.second.c_str());
            return 1;
        }
    }

    LVDocView view(-1, true);
    view.setViewMode(DVM_PAGES, -1);
    view.Resize(width, height);
    view.setPageHeaderInfo(0);
    view.setMaxFontSize(perigee::MAX_FONT_PX);
    CRPropRef props = LVCreatePropsContainer();
    props->setInt(PROP_REQUESTED_DOM_VERSION, gDOMVersionCurrent);
    props->setInt(PROP_RENDER_BLOCK_RENDERING_FLAGS, BLOCK_RENDERING_FULL_FEATURED);
    props->setInt(PROP_FONT_HINTING, hinting);
    props->setInt(PROP_FONT_KERNING, kerning);
    props->setInt(PROP_TEXTLANG_EMBEDDED_LANGS_ENABLED, 1);
    props->setInt(PROP_FORMAT_MIN_SPACE_CONDENSING_PERCENT, condensing);
    props->setInt(PROP_MIN_FILE_SIZE_TO_CACHE, INT_MAX);
    view.propsApply(props);

    props = LVCreatePropsContainer();
    props->setString(PROP_FONT_FACE, face.c_str());
    props->setInt(PROP_FONT_BASE_WEIGHT, weight);
    props->setInt(PROP_INTERLINE_SPACE, lineSpacing);
    props->setInt(PROP_FOOTNOTES, 1);
    props->setInt(PROP_TEXTLANG_HYPHENATION_ENABLED, hyphenation == "on" ? 1 : 0);
    props->setInt(PROP_FLOATING_PUNCTUATION, 1);
    props->setInt(PROP_LANDSCAPE_PAGES, 1);
    props->setInt(PROP_RENDER_DPI, dpi);
    props->setInt(PROP_FONT_FRACTIONAL_POSITIONING, fractional);
    props->setInt(PROP_FONT_MONOSPACE_SCALE, monospaceScale);
    view.propsApply(props);
    view.setPageMargins(lvRect(0, 0, 0, 0));
    view.setVisiblePageCount(1, false);

    lString8 base;
    if (!LVLoadStylesheetFile(Utf8ToUnicode((data + "/" + css).c_str()), base)) {
        std::fprintf(stderr, "cr_probe: cannot read %s/%s\n", data.c_str(), css.c_str());
        return 1;
    }
    base << "\r\n" << EXTRA_CSS;
    std::string userCss;
    if (!userCssFile.empty()) {
        FILE* uf = std::fopen(userCssFile.c_str(), "rb");
        if (!uf) fail("cannot read --user-css");
        char buf[4096];
        for (size_t n; (n = std::fread(buf, 1, sizeof buf, uf)) > 0;) userCss.append(buf, n);
        std::fclose(uf);
        if (userCss.find_first_not_of(" \t\r\n") == std::string::npos) userCss.clear();
    }
    view.setFontSize(size);
    view.setStyleSheet(perigee::composeStylesheet(base, perigee::landscapeProse(width, height), lString8(userCss.c_str())), false);
    view.Resize(width, height);
    if (!view.LoadDocument(book.c_str(), false) || !view.getDocument()) {
        std::fprintf(stderr, "cr_probe: cannot load %s\n", book.c_str());
        return 1;
    }
    lString32 language = view.getLanguage();
    props = LVCreatePropsContainer();
    if (!language.empty()) props->setString(PROP_TEXTLANG_MAIN_LANG, UnicodeToUtf8(language).c_str());
    props->setInt(PROP_FONT_KERNING, kerning);
    view.propsApply(props);
    view.Render();
    int pages = view.getPageCount();

    // Visual lines for main flow from character rects.
    std::vector<VisLine> allLines;
    if (!linesFile.empty() || !coordsFile.empty()) {
        for (int page = 0; page < pages; ++page) {
            auto range = view.getPageDocumentRange(page);
            std::vector<VisChar> chars;
            int order = 0;
            if (!range.isNull()) {
                const auto& leaf = *(*view.getPageList())[page];
                CharCollector cc(page, leaf.start, leaf.start + leaf.height, chars, order);
                range->forEach(&cc);
            }
            std::sort(chars.begin(), chars.end(), [](const VisChar& a, const VisChar& b) {
                if (a.page != b.page) return a.page < b.page;
                if (std::abs(a.y - b.y) > 2) return a.y < b.y;
                if (a.x != b.x) return a.x < b.x;
                return a.order < b.order;
            });
            // Group by baseline y within +/-2px.
            size_t i = 0;
            while (i < chars.size()) {
                int y = chars[i].y;
                size_t j = i;
                int x0 = INT_MAX, x1 = INT_MIN;
                std::string text;
                VisLine line;
                line.page = page;
                line.y = y;
                while (j < chars.size() && std::abs(chars[j].y - y) <= 2) {
                    x0 = std::min(x0, chars[j].x);
                    if (chars[j].ch != U' ' && chars[j].ch != U'\t') x1 = std::max(x1, chars[j].right);
                    lChar32 tmp[2] = { chars[j].ch, 0 }; text += UnicodeToUtf8(lString32(tmp)).c_str();
                    if (j == i) { line.firstNode = chars[j].node; line.firstOffset = chars[j].offset; line.firstCh = chars[j].ch; }
                    line.lastNode = chars[j].node; line.lastOffset = chars[j].offset; line.lastCh = chars[j].ch;
                    ++j;
                }
                // Trim trailing whitespace of the line.
                while (!text.empty() && (text.back() == ' ' || text.back() == '\t')) text.pop_back();
                if (x1 == INT_MIN) x1 = x0;
                line.x0 = x0; line.x1 = x1; line.text = text;
                allLines.push_back(line);
                i = j;
            }
        }
        auto isWordChar = [](lChar32 c) {
            return (c >= U'0' && c <= U'9') || (c >= U'A' && c <= U'Z') || (c >= U'a' && c <= U'z') ||
                   (c >= 0x0400 && c <= 0x04FF);
        };
        // A line break inside one DOM text node between consecutive characters is a
        // hyphenated word break (crengine draws the '-' itself, not in the text).
        for (size_t li = 0; li + 1 < allLines.size(); ++li) {
            VisLine& a = allLines[li];
            VisLine& b = allLines[li + 1];
            if (a.lastNode && a.lastNode == b.firstNode && b.firstOffset == a.lastOffset + 1 &&
                isWordChar(a.lastCh) && isWordChar(b.firstCh)) {
                a.text.push_back('-');
            }
        }
        // Page-local y in coords for readability: subtract the page start.
        std::vector<int> pageStart(pages, 0);
        for (int p = 0; p < pages; ++p) pageStart[p] = (*view.getPageList())[p]->start;
        if (!linesFile.empty()) {
            FILE* f = std::fopen(linesFile.c_str(), "w");
            if (!f) fail("cannot write --lines");
            for (int page = 0; page < pages; ++page) {
                std::fprintf(f, "#page,%d\n", page + 1);
                for (const auto& l : allLines) if (l.page == page) std::fprintf(f, "%s\n", l.text.c_str());
            }
            std::fclose(f);
        }
        if (!coordsFile.empty()) {
            FILE* f = std::fopen(coordsFile.c_str(), "w");
            if (!f) fail("cannot write --coords");
            std::fprintf(f, "page\ty\tx0\tx1\ttext\n");
            for (const auto& l : allLines)
                std::fprintf(f, "%d\t%d\t%d\t%d\t%s\n", l.page + 1, l.y - pageStart[l.page], l.x0, l.x1, l.text.c_str());
            std::fclose(f);
        }
    }

    // Reading blocks including relocated footers, as the app's read-aloud helper does.
    if (!blocksFile.empty()) {
        FILE* f = std::fopen(blocksFile.c_str(), "w");
        if (!f) fail("cannot write --blocks");
        std::fprintf(f, "page\tanchor\tx0\ty0\tx1\ty1\theading\ttext\n");
        for (int page = 0; page < pages; ++page) {
            view.goToPage(page, false, true, false);
            auto blocks = perigee::pageReadingBlocks(view);
            for (const auto& b : blocks) {
                std::fprintf(f, "%d\t%s\t%d\t%d\t%d\t%d\t%d\t%s\n", page + 1,
                    UnicodeToUtf8(b.anchor).c_str(), b.bounds.left, b.bounds.top, b.bounds.right, b.bounds.bottom,
                    b.heading ? 1 : 0, UnicodeToUtf8(b.text).c_str());
            }
        }
        std::fclose(f);
    }

    // Search + selection + document-flow coordinates, plus resolved style color at the match.
    if (!searches.empty() || !searchOut.empty()) {
        FILE* f = searchOut.empty() ? stdout : std::fopen(searchOut.c_str(), "w");
        if (!f) fail("cannot write --search-out");
        std::fprintf(f, "query\tindex\tpage\trect\tsegments\tcolor\tselection\ttext\n");
        ldomDocument* doc = view.getDocument();
        for (const auto& q : searches) {
            ldomXRange full(doc->getRootNode());
            ldomXRangeList ranges;
            full.findText(Utf8ToUnicode(q.c_str()), false, false, ranges, 100, -1);
            for (int k = 0; k < ranges.length(); ++k) {
                ldomXRange* r = ranges[k];
                lvRect rect;
                bool single = false;
                r->getRectEx(rect, single);
                LVArray<lvRect> segs;
                r->getSegmentRects(segs, false);
                int page = -1;
                for (int p = 0; p < pages; ++p) {
                    auto& pi = *(*view.getPageList())[p];
                    if (rect.top >= pi.start && rect.top < pi.start + pi.height) { page = p; break; }
                }
                if (page < 0) page = view.getBookmarkPage(r->getStart(), true);
                // Resolve color from nearest styled element at start.
                ldomNode* n = r->getStart().getNode();
                int color = -1;
                std::string tag;
                while (n) {
                    if (n->isElement()) {
                        auto style = n->getStyle();
                        if (!style.isNull()) {
                            tag = UnicodeToUtf8(n->getNodeName()).c_str();
                            color = style->color.type == css_val_color ? (style->color.value & 0xFFFFFF) : -1;
                            break;
                        }
                    }
                    n = n->getParentNode();
                }
                view.goToPage(std::max(page, 0), false, true, false);
                view.selectRange(*r);
                int sels = doc->getSelections().length();
                int marked = view.getMarkedRanges() ? view.getMarkedRanges()->length() : 0;
                view.clearSelection();
                std::string segtext;
                for (int s = 0; s < segs.length(); ++s) {
                    char b[128];
                    std::snprintf(b, sizeof b, "%s%d,%d,%d,%d", s ? ";" : "", segs[s].left, segs[s].top, segs[s].right, segs[s].bottom);
                    segtext += b;
                }
                char rb[128];
                std::snprintf(rb, sizeof rb, "%d,%d,%d,%d", rect.left, rect.top, rect.right, rect.bottom);
                std::string txt = UnicodeToUtf8(r->getRangeText()).c_str();
                char colbuf[16];
                if (color >= 0) std::snprintf(colbuf, sizeof colbuf, "#%06x", color);
                else std::snprintf(colbuf, sizeof colbuf, "none");
                std::fprintf(f, "%s\t%d\t%d\t%s\t%s\t%s\t%d/%d\t%s\n", q.c_str(), k + 1, page + 1,
                    rb, segtext.c_str(), colbuf, sels, marked, txt.c_str());
            }
        }
        if (!searchOut.empty()) std::fclose(f);
    }

    // Color page rasterization (LVColorDrawBuf, 32bpp RGB) to PPM.
    if (!colorDir.empty()) {
        for (int page = 0; page < pages; ++page) {
            LVColorDrawBuf buf(width, height, 32);
            view.goToPage(page, false, true, false);
            buf.Clear(0xFFFFFF);
            view.Draw(buf, false);
            std::string path = colorDir + "/page-" + std::to_string(page + 1) + ".ppm";
            FILE* f = std::fopen(path.c_str(), "wb");
            if (!f) fail("cannot write color ppm");
            std::fprintf(f, "P6\n%d %d\n255\n", width, height);
            std::vector<unsigned char> row(width * 3);
            for (int y = 0; y < height; ++y) {
                lUInt8* scan = buf.GetScanLine(y);
                for (int x = 0; x < width; ++x) {
                    lUInt32 px = reinterpret_cast<lUInt32*>(scan)[x];
                    row[x * 3 + 0] = (px >> 16) & 0xFF;
                    row[x * 3 + 1] = (px >> 8) & 0xFF;
                    row[x * 3 + 2] = px & 0xFF;
                }
                std::fwrite(row.data(), 1, row.size(), f);
            }
            std::fclose(f);
        }
    }

    std::string dict = "none";
    if (HyphDictionary* d = HyphMan::getSelectedDictionary()) {
        dict = UnicodeToUtf8(d->getId()).c_str();
        if (dict.empty()) dict = UnicodeToUtf8(d->getTitle()).c_str();
    }
    std::printf("cr_probe: %d pages, em %d, width %d, height %d, dpi %d, line-spacing %d, hyph-dict %s\n",
                pages, size, width, height, dpi, lineSpacing, dict.c_str());
    return 0;
}

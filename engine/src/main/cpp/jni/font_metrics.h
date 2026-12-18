// Facts about the faces the engine draws. Shared by engine_jni.cpp and the desktop tools.
#ifndef PERIGEE_FONT_METRICS_H
#define PERIGEE_FONT_METRICS_H

#include <algorithm>
#include <cstdint>
#include <utility>
#include <vector>

#include "fb2def.h"
#include "lvfntman.h"
#include "lvrend.h"
#include "lvstring.h"
#include "lvtinydom.h"

namespace perigee {

/// Above the engine's own limit of 72 px, which a 560 dpi phone reaches at 20 dp. At 48 dp, the largest size
/// offered (issue #154), every shipped face measured at 640 dpi stays below it, 203 px at most; a book's face
/// with smaller letters, or a denser screen, may reach it and is then drawn smaller than asked. The size of an
/// element, as of a heading, has a limit of its own in lvrend.cpp, 340 px.
constexpr int MAX_FONT_PX = 256;

/// The regular text of the book as lvrend.cpp asks for it: a face with an optical size axis gets the one of
/// [drawnPx], the em the text is drawn at, whatever [px] the font is opened at. A font a book carries is
/// registered for its document and the fragment that declares it, and is reached only with both.
inline LVFontRef regularFont(const lString8& face, int px, int weight, int drawnPx, int documentId = -1,
                             int docFragmentIdx = -1) {
    LVFontVariations variations;
    if (gRenderDPI >= 100) variations.set(LVFONT_TAG_OPSZ, drawnPx * 72.0f / static_cast<float>(gRenderDPI));
    return fontMan->GetFont(px, weight, false, css_ff_sans_serif, face, 0, documentId, true,
                            variations.empty() ? nullptr : &variations, docFragmentIdx);
}

/// The face the book's own text is drawn in, with what the font manager needs to reach it again.
struct DrawnFace {
    lString8 face{};        // empty when the document has no block of text yet
    int documentId = -1;
    int docFragmentIdx = -1;
};

// Target x-height is 52.8% (66/125) of the reader's size, independent of the device's system fonts.
// Measure at a large em to reduce hinting error, keeping the optical axis at the size used on the page.
inline int readingEm(const DrawnFace& face, int size, int weight) {
    if (face.face.empty()) return size;
    constexpr int probe = 1024;
    int em = size;
    for (int pass = 0; pass < 2; ++pass) {
        LVFontRef font = regularFont(face.face, probe, weight, em, face.documentId, face.docFragmentIdx);
        if (font.isNull() || font->getTypeFace() != face.face) return size;
        const int height = font->getExtraMetric(font_metric_x_height, false); // 26.6 fixed point
        if (height <= 0) return size;
        const int64_t numerator = int64_t(size) * 66 * probe * 64;
        const int64_t denominator = int64_t(height) * 125;
        const int next = std::clamp<int64_t>((numerator + denominator / 2) / denominator, 6, MAX_FONT_PX);
        if (next == em) break;
        em = next; // A variable face's x-height may change with opsz.
    }
    return em;
}

/// The commonest face among the first blocks of text in [doc]'s bodies, so that a title page or an
/// epigraph in another face does not decide it. Read from the styles the elements have: the ones
/// LoadDocument resolves, before the first layout, and those of the last layout after it.
inline DrawnFace drawnFace(ldomDocument* doc) {
    struct Tally {
        lString8 face;
        int count;
        ldomNode* first;
    };
    std::vector<Tally> tallies;
    ldomNode* root = doc ? doc->getRootNode() : nullptr;
    // Plain text, and HTML without a body, have their text under the root.
    for (bool everywhere : {false, true}) {
        if (!root) break;
        bool sawBody = false;
        int blocks = 0;
        std::vector<std::pair<ldomNode*, bool>> stack{{root, everywhere}};
        while (!stack.empty() && blocks < 40) {
            ldomNode* node = stack.back().first;
            bool inBody = stack.back().second;
            stack.pop_back();
            const lUInt16 id = node->getNodeId();
            if (id == el_stylesheet || id == el_style || id == el_script) continue;
            css_style_ref_t style = node->getStyle();
            if (!style.isNull() && style->display == css_d_none) continue;
            if (id == el_body) sawBody = inBody = true;
            bool holdsText = false;
            const int count = node->getChildCount();
            for (int i = count - 1; i >= 0; i--) {
                ldomNode* child = node->getChildNode(i);
                if (child->isElement()) stack.emplace_back(child, inBody);
                else if (inBody && child->isText() && !holdsText) holdsText = !child->getText().trim().empty();
            }
            if (!holdsText) continue;
            LVFontRef font = node->getFont();
            if (font.isNull()) continue;
            blocks++;
            const lString8 face = font->getTypeFace();
            auto tally = std::find_if(tallies.begin(), tallies.end(), [&face](const Tally& t) { return t.face == face; });
            if (tally == tallies.end()) tallies.push_back(Tally{face, 1, node});
            else tally->count++;
        }
        if (sawBody) break;
    }
    DrawnFace drawn;
    if (tallies.empty()) return drawn;
    // The first seen wins a tie: max_element keeps the first of equal ones.
    const Tally& commonest =
        *std::max_element(tallies.begin(), tallies.end(), [](const Tally& a, const Tally& b) { return a.count < b.count; });
    drawn.face = commonest.face;
    // As lvrend.cpp asks for the font of an element: the fragment counts only with the document's own fonts on.
    drawn.documentId = doc->getFontContextDocIndex();
    drawn.docFragmentIdx = drawn.documentId != -1 ? commonest.first->getDocFragmentIdx() : -1;
    return drawn;
}

}  // namespace perigee

#endif  // PERIGEE_FONT_METRICS_H

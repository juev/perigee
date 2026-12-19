// The stylesheet a view is given: the format's, the app's rules and, last and apart, the CSS the owner wrote.
// engine_jni.cpp, the desktop gaps tool and its owner-css check build it here alike.
#pragma once

#include "lvstring.h"

namespace perigee {

/// Where the owner's CSS starts in the stylesheet text. patches/0003-owner-css-layer.patch splits the text
/// here: what comes before is the user-agent sheet, what follows is the owner's sheet, which the engine
/// applies to every element after the book's styles and style= (issue #150). It is a comment, so an engine
/// without the patch reads the whole text as one sheet, as before.
constexpr const char* OWNER_CSS_MARKER = "/*perigee:owner-css*/";

// Use the whole viewport: the individual leaves of a landscape spread can be portrait.
inline lString8 landscapeProse(int width, int height) {
    return width > height ? lString8("DocFragment p { -cr-only-if: epub-document; page-break-inside: auto !important; "
                                     "widows: 1 !important; orphans: 1 !important; }") : lString8();
}

/// [base] is the format stylesheet and the app's rules, [extraCss] rules added before the owner's layer.
/// The owner's [ownerCss] is put after the marker as it was written; without any, the text has no marker
/// and the engine no owner's sheet.
inline lString8 composeStylesheet(const lString8& base, const lString8& extraCss, const lString8& ownerCss) {
    lString8 css = base;
    if (!extraCss.empty()) css << "\r\n" << extraCss;
    if (!ownerCss.empty()) css << "\r\n" << OWNER_CSS_MARKER << ownerCss;
    return css;
}

}  // namespace perigee

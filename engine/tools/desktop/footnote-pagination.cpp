#include "lvpagesplitter.h"
#include <cstdio>
#include <cstdlib>
#include <initializer_list>
#include <vector>

namespace {
constexpr int leaf = 100;
constexpr int em = 10;

void require(bool condition, const char* message) {
    if (!condition) {
        std::fprintf(stderr, "FAIL: %s\n", message);
        std::exit(1);
    }
}

void note(LVRendPageContext& context, const char32_t* id, int top, std::initializer_list<int> heights) {
    context.enterFootNote(lString32(id));
    for (int height : heights) {
        context.AddLine(top, top + height, RN_SPLIT_BOTH_AUTO);
        top += height;
    }
    context.leaveFootNote();
}

std::vector<int> footerPages(const LVRendPageList& pages, int start, int height) {
    std::vector<int> result;
    int covered = start;
    for (int p = 0; p < pages.length(); ++p) {
        const auto& page = *pages[p];
        for (int n = 0; n < page.footnotes.length(); ++n) {
            const auto part = page.footnotes[n];
            if (part.start < start || part.start >= start + height) continue;
            std::printf("footer %d on leaf %d: text %d+%d, note %d+%d\n",
                start, p, page.start, page.height, part.start, part.height);
            require(part.start == covered, "footnote is continuous and never duplicated");
            covered += part.height;
            if (result.empty() || result.back() != p) result.push_back(p);
        }
    }
    require(covered == start + height, "footnote is rendered in its entirety");
    return result;
}

void footersFit(const LVRendPageList& pages) {
    for (int p = 0; p < pages.length(); ++p) {
        const auto& page = *pages[p];
        if (!page.footnotes.length()) continue;
        int used = page.height > 0 ? page.height + em : 0;
        for (int n = 0; n < page.footnotes.length(); ++n) used += page.footnotes[n].height;
        require(used <= leaf, "main text and footer fit inside the leaf");
    }
}

void shortNoteMovesWithItsCitation() {
    LVRendPageList pages;
    LVRendPageContext context(&pages, leaf, em, true);
    for (int y = 0; y < 80; y += 20) context.AddLine(y, y + 20, RN_SPLIT_BOTH_AUTO);
    context.addLink(U"short");
    context.AddLine(80, 100, RN_SPLIT_BOTH_AUTO);
    note(context, U"short", 100, {10, 10});
    context.Finalize();

    const auto seen = footerPages(pages, 100, 20);
    require(seen.size() == 1, "a 20px note on a 100px leaf must not split");
    require(seen.front() == pages.FindNearestPage(65, 0), "the note and its citation are on the same leaf");
    require(pages.FindNearestPage(45, 0) != seen.front(), "only the citing line moves across the break");
    footersFit(pages);
}

void noteAndKeepTogetherGroup(int firstHeight, bool groupFits) {
    LVRendPageList pages;
    LVRendPageContext context(&pages, leaf, em, true);
    context.AddLine(0, 50, RN_SPLIT_BOTH_AUTO);
    context.AddLine(50, 50 + firstHeight, RN_SPLIT_AFTER_AVOID);
    context.AddLine(50 + firstHeight, 70 + firstHeight, RN_SPLIT_BOTH_AUTO);
    context.addLink(U"group");
    note(context, U"group", 70 + firstHeight, {15, 15});
    context.Finalize();

    const int citing = pages.FindNearestPage(55 + firstHeight, 0);
    require(footerPages(pages, 70 + firstHeight, 30) == std::vector<int>{citing},
        "the whole note follows its citation even inside a keep-together group");
    require((pages.FindNearestPage(55, 0) == citing) == groupFits,
        "keep-together is relaxed only when the group and note cannot share a leaf");
    footersFit(pages);
}

void multipleNotesStayWhole() {
    LVRendPageList pages;
    LVRendPageContext context(&pages, leaf, em, true);
    context.AddLine(0, 60, RN_SPLIT_BOTH_AUTO);
    context.AddLine(60, 80, RN_SPLIT_BOTH_AUTO);
    context.addLink(U"first");
    context.addLink(U"alias");
    context.addLink(U"second");
    lString32Collection ids;
    ids.add(U"first");
    ids.add(U"alias");
    context.enterFootNote(ids, false);
    context.AddLine(100, 150, RN_SPLIT_BOTH_AUTO);
    context.leaveFootNote();
    note(context, U"second", 150, {20, 20});
    context.Finalize();

    const int citing = pages.FindNearestPage(65, 0);
    require(footerPages(pages, 100, 50) == std::vector<int>{citing}, "duplicate anchors share one whole note");
    require(footerPages(pages, 150, 40) == std::vector<int>{citing + 1},
        "a second note that cannot share the citing leaf stays whole on the next one");
    footersFit(pages);
}

void noteHeightAtAndAboveLimit() {
    for (const int height : {leaf, leaf + 1, leaf * 2 + 1}) {
        LVRendPageList pages;
        LVRendPageContext context(&pages, leaf, em, true);
        context.AddLine(0, 20, RN_SPLIT_BOTH_AUTO);
        context.addLink(U"tall");
        note(context, U"tall", 20, {height});
        context.Finalize();

        auto seen = footerPages(pages, 20, height);
        require(seen.size() == (height + leaf - 1) / leaf, "only notes exceeding the whole leaf split");
        const int citing = pages.FindNearestPage(5, 0);
        require(seen.front() == citing + 1, "if the citation and first slice cannot fit, the note starts on the next leaf");
        footersFit(pages);
    }
}

void longNoteStartsOnItsCitingLeaf() {
    LVRendPageList pages;
    LVRendPageContext context(&pages, leaf, em, true);
    context.AddLine(0, 50, RN_SPLIT_BOTH_AUTO);
    context.AddLine(50, 80, RN_SPLIT_BOTH_AUTO);
    context.addLink(U"long");
    note(context, U"long", 80, {30, 30, 30, 30, 30, 30});
    context.Finalize();

    auto seen = footerPages(pages, 80, 180);
    require(seen.size() > 1, "a genuinely long note continues");
    require(seen.front() == pages.FindNearestPage(55, 0), "the long note begins on its citing leaf when the first line fits");
    footersFit(pages);
}
} // namespace

int main() {
    shortNoteMovesWithItsCitation();
    noteAndKeepTogetherGroup(30, true);
    noteAndKeepTogetherGroup(60, false);
    multipleNotesStayWhole();
    noteHeightAtAndAboveLimit();
    longNoteStartsOnItsCitingLeaf();
    std::puts("PASS: footnote pagination");
}

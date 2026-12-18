// JNI surface of the engine module. crengine is not thread-safe and keeps
// process-wide state (string allocator, font manager, document cache), so
// callers serialize every call, across all documents.

#include <jni.h>
#include <android/bitmap.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <ft2build.h>
#include FT_FREETYPE_H

#include <algorithm>
#include <atomic>
#include <climits>
#include <cstring>
#include <string>
#include <vector>

#include "epubfmt.h"
#include "hyphman.h"
#include <cctype>
#include <unordered_map>
#include "lvdocview.h"
#include "lvdocviewprops.h"
#include "lvdrawbuf.h"
#include "lvfntman.h"
#include "lvmemman.h"
#include "lvrend.h"
#include "lvstring.h"
#include "lvstsheet.h"
#include "lvtinydom.h"

#include "font_metrics.h"
#include "glyph_coverage.h"
#include "owner_css.h"
#include "page_reading_blocks.h"
#include "read_aloud_span.h"

void perigeeChangeFontFiles(const lString8Collection&, const lString8Collection&,
                           const lString8Collection&, lString32Collection&);
void lvDefFatalErrorHandler(int, const char*);

namespace {

std::string toStd(JNIEnv* env, jstring s) {
    if (!s) return {};
    const char* chars = env->GetStringUTFChars(s, nullptr);
    std::string out(chars);
    env->ReleaseStringUTFChars(s, chars);
    return out;
}

jstring toJava(JNIEnv* env, const lString32& s) {
    // NewStringUTF wants modified UTF-8, which differs for code points above
    // U+FFFF; building UTF-16 directly avoids the mismatch.
    std::u16string utf16;
    utf16.reserve(s.length());
    for (int i = 0; i < s.length(); i++) {
        lUInt32 c = static_cast<lUInt32>(s[i]);
        if (c >= 0x10000) {
            c -= 0x10000;
            utf16.push_back(static_cast<char16_t>(0xD800 + (c >> 10)));
            utf16.push_back(static_cast<char16_t>(0xDC00 + (c & 0x3FF)));
        } else {
            utf16.push_back(static_cast<char16_t>(c));
        }
    }
    return env->NewString(reinterpret_cast<const jchar*>(utf16.data()), static_cast<jsize>(utf16.size()));
}

/// A cover larger than this is not worth a thumbnail.
const lvsize_t MAX_COVER_BYTES = 16 * 1024 * 1024;

LVDocView* viewOf(jlong handle) {
    return reinterpret_cast<LVDocView*>(handle);
}

void throwState(JNIEnv* env, const char* message) {
    env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), message);
}

lString32 toCre(JNIEnv* env, jstring s) {
    return Utf8ToUnicode(toStd(env, s).c_str());
}

jobjectArray toJava(JNIEnv* env, const std::vector<lString32>& strings) {
    jobjectArray out = env->NewObjectArray(
            static_cast<jsize>(strings.size()), env->FindClass("java/lang/String"), nullptr);
    for (size_t i = 0; i < strings.size(); i++) {
        jstring item = toJava(env, strings[i]);
        env->SetObjectArrayElement(out, static_cast<jsize>(i), item);
        env->DeleteLocalRef(item);
    }
    return out;
}

/// Range between two xpointers in document order; null when either does not resolve.
bool rangeOf(JNIEnv* env, LVDocView* view, jstring start, jstring end, ldomXRange& range) {
    ldomDocument* doc = view->getDocument();
    ldomXPointer from = doc->createXPointer(toCre(env, start));
    ldomXPointer to = doc->createXPointer(toCre(env, end));
    if (from.isNull() || to.isNull()) return false;
    range = ldomXRange(from, to);
    range.sort();
    return true;
}

void collectToc(LVTocItem* parent, std::vector<lString32>& out) {
    for (int i = 0; i < parent->getChildCount(); i++) {
        LVTocItem* item = parent->getChild(i);
        out.push_back(item->getName());
        // The path is there even when the item came from the cache and its
        // xpointer has not been rebuilt yet.
        out.push_back(item->getPath());
        out.push_back(lString32::itoa(item->getLevel()));
        out.push_back(lString32::itoa(item->getPage()));
        collectToc(item, out);
    }
}

/// Up to `words` words next to a search hit, within its paragraph.
lString32 contextBefore(const ldomXPointerEx& hitStart, int words) {
    ldomXPointerEx from = hitStart;
    for (int i = 0; i < words; i++) {
        if (!from.prevVisibleWordStart(true)) break;
    }
    return ldomXRange(from, hitStart).getRangeText();
}

lString32 contextAfter(const ldomXPointerEx& hitEnd, int words) {
    ldomXPointerEx to = hitEnd;
    for (int i = 0; i < words; i++) {
        ldomXPointerEx next = to;
        // At the end of the book the walk lands on the root node; stop before it.
        if (!next.nextVisibleWordEnd(true) || next.getNode()->isRoot()) break;
        to = next;
    }
    return ldomXRange(hitEnd, to).getRangeText();
}

/// Authors one to a line. FB2 names come in parts and the engine joins the
/// people with a comma by default, which a name may contain itself.
lString32 authorsOf(LVDocView* view) {
    if (view->getDocFormat() == doc_format_fb2) return extractDocAuthors(view->getDocument(), cs32("\n"), false);
    return view->getAuthors();
}

lString32 withoutHash(lString32 id) {
    return id.startsWith("#") ? id.substr(1) : id;
}

/// The series of a book and its number in it. For EPUB 3 the engine takes the
/// first collection the book belongs to, while a collection typed "set" is a
/// list it is on (a hundred best novels), not a series: one typed "series" is
/// taken first, then an untyped one, and sets never.
void seriesOf(LVDocView* view, lString32& name, lString32& number) {
    CRPropRef props = view->getDocProps();
    name = props->getStringDef(DOC_PROP_SERIES_NAME, "");
    number = props->getStringDef(DOC_PROP_SERIES_NUMBER, "");
    if (view->getDocFormat() != doc_format_epub || name.empty()) return;
    LVContainerRef container = view->getDocument()->getContainer();
    if (container.isNull()) return;
    lString32 opfPath = EpubGetRootFilePath(container);
    if (opfPath.empty()) return;
    LVStreamRef opf = container->OpenStream(opfPath.c_str(), LVOM_READ);
    if (opf.isNull()) return;
    ldomDocument* opfDoc = LVParseXMLStream(opf);
    if (opfDoc == nullptr) return;
    ldomNode* package = opfDoc->nodeFromXPath(cs32("package"));
    ldomNode* metadata = opfDoc->nodeFromXPath(cs32("package/metadata"));
    lString32 version = package == nullptr ? lString32() : package->getAttributeValue("version");
    if (metadata == nullptr || version.empty() || version[0] < '3') {
        delete opfDoc;
        return;
    }
    struct Collection {
        lString32 id, name, type, position;
    };
    std::vector<Collection> collections;
    bool calibre = false;
    const lUInt16 metaId = opfDoc->getElementNameIndex(U"meta");
    for (int pass = 0; pass < 2; pass++) {
        for (int i = 0; i < metadata->getChildCount(); i++) {
            ldomNode* item = metadata->getChildNode(i);
            if (item->getNodeId() != metaId) continue;
            if (item->getAttributeValue("name") == "calibre:series") calibre = true;
            lString32 property = item->getAttributeValue("property");
            lString32 text = item->getText().trim();
            if (pass == 0) {
                if (property == "belongs-to-collection") {
                    Collection c;
                    c.id = item->getAttributeValue("id");
                    c.name = text;
                    collections.push_back(c);
                }
                continue;
            }
            lString32 refines = withoutHash(item->getAttributeValue("refines"));
            for (Collection& c : collections) {
                if (c.id.empty() || c.id != refines) continue;
                if (property == "collection-type") c.type = text;
                if (property == "group-position") c.position = text;
            }
        }
    }
    delete opfDoc;
    // Calibre's own series comes before any collection, as in the engine.
    if (calibre || collections.empty()) return;
    const Collection* chosen = nullptr;
    for (const Collection& c : collections) {
        if (c.type == "series") {
            chosen = &c;
            break;
        }
    }
    for (const Collection& c : collections) {
        if (chosen == nullptr && c.type.empty()) chosen = &c;
    }
    name = chosen == nullptr ? lString32() : chosen->name;
    number = chosen == nullptr ? lString32() : chosen->position;
}

// The diagnostic build's trace of the stages of laying out and drawing (EngineTrace): each stage calls
// NativeEngine.stage while tracing is on. Off, a stage costs one load. The order is that of EngineTrace's stages.
enum class Stage : jint {
    ApplyBegin, ApplyProps, ApplyLaidOut, ApplyEnd,
    RenderLocked, RenderLaidOut, RenderDrawn, RenderUnlocked,
    Fatal, FatalTextNode, FatalCacheWrite, FatalCacheRead,
};

jclass gTraceClass = nullptr;
std::atomic<jmethodID> gTraceStage{nullptr};

void traceStage(JNIEnv* env, Stage stage, jint a = 0, jint b = 0) {
    jmethodID method = gTraceStage.load(std::memory_order_acquire);
    // An exception pending is the caller's to see: the trace stays out of its way.
    if (method == nullptr || env->ExceptionCheck()) return;
    env->CallStaticVoidMethod(gTraceClass, method, static_cast<jint>(stage), a, b);
    // One raised by the trace is its own, and must not reach the call being traced.
    if (env->ExceptionCheck()) env->ExceptionClear();
}

JavaVM* gTraceVm = nullptr;

// crengine exits rather than throwing. Record only known categories, never arbitrary error text.
void traceFatal(int code, const char* text) {
    JNIEnv* env = nullptr;
    if (gTraceVm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) == JNI_OK) {
        Stage stage = Stage::Fatal;
        if (code == 111 && text) {
            if (std::strcmp(text, "Attempting to render Text node") == 0) stage = Stage::FatalTextNode;
            else if (std::strcmp(text, "Swap file writing error!") == 0) stage = Stage::FatalCacheWrite;
            else if (std::strcmp(text, "restoreFromCache() failed for chunk") == 0) stage = Stage::FatalCacheRead;
        }
        traceStage(env, stage, code);
    }
    lvDefFatalErrorHandler(code, text);
}

}  // namespace

extern "C" {

JNIEXPORT void JNICALL
Java_org_evsyukov_perigee_engine_NativeEngine_setTracing(JNIEnv* env, jobject self, jboolean on) {
    if (!on) {
        gTraceStage.store(nullptr, std::memory_order_release);
        return;
    }
    // An exception pending is the caller's to see, and JNI takes no lookups under it: tracing stays off.
    if (env->ExceptionCheck()) return;
    // Every failure below leaves tracing off. Its exception, if any, is the trace's own: none was pending.
    if (gTraceClass == nullptr) {
        jclass local = env->GetObjectClass(self);
        if (local == nullptr) {
            if (env->ExceptionCheck()) env->ExceptionClear();
            return;
        }
        // The class reference is made once and kept for the life of the process.
        gTraceClass = static_cast<jclass>(env->NewGlobalRef(local));
        env->DeleteLocalRef(local);
        if (gTraceClass == nullptr) {
            if (env->ExceptionCheck()) env->ExceptionClear();
            return;
        }
    }
    jmethodID method = env->GetStaticMethodID(gTraceClass, "stage", "(III)V");
    if (method == nullptr) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        return;
    }
    gTraceStage.store(method, std::memory_order_release);
}

JNIEXPORT jint JNICALL
Java_org_evsyukov_perigee_engine_NativeEngine_domVersion(JNIEnv*, jobject) {
    return gDOMVersionCurrent;
}

JNIEXPORT void JNICALL
Java_org_evsyukov_perigee_engine_NativeEngine_init(
        JNIEnv* env, jobject, jstring hyphDir, jstring cacheDir, jlong cacheBytes) {
    if (gTraceStage.load(std::memory_order_acquire) && env->GetJavaVM(&gTraceVm) == JNI_OK) {
        crSetFatalErrorHandler(traceFatal);
    }
    InitFontManager(lString8());
    HyphMan::initDictionaries(Utf8ToUnicode(toStd(env, hyphDir).c_str()));
    ldomDocCache::init(Utf8ToUnicode(toStd(env, cacheDir).c_str()), static_cast<lvsize_t>(cacheBytes));
}

JNIEXPORT void JNICALL
Java_org_evsyukov_perigee_engine_NativeEngine_registerFonts(JNIEnv* env, jobject, jobjectArray fontFiles) {
    const jsize count = env->GetArrayLength(fontFiles);
    for (jsize i = 0; i < count; i++) {
        auto file = static_cast<jstring>(env->GetObjectArrayElement(fontFiles, i));
        // A font the engine cannot read is skipped; the rest still register.
        fontMan->RegisterFont(lString8(toStd(env, file).c_str()));
        env->DeleteLocalRef(file);
    }
}

JNIEXPORT jboolean JNICALL
Java_org_evsyukov_perigee_engine_NativeEngine_setFallbackFontFaces(JNIEnv* env, jobject, jstring faces) {
    // Faces that are not registered are passed by; false when none of them is.
    return fontMan->SetFallbackFontFaces(lString8(toStd(env, faces).c_str())) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jstring JNICALL
Java_org_evsyukov_perigee_engine_NativeEngine_fallbackFontFaces(JNIEnv* env, jobject) {
    return env->NewStringUTF(fontMan->GetFallbackFontFaces().c_str());
}

static jobjectArray fontNames(JNIEnv* env, const lString32Collection& faces) {
    jobjectArray out = env->NewObjectArray(faces.length(), env->FindClass("java/lang/String"), nullptr);
    for (int i = 0; i < faces.length(); i++) {
        jstring face = toJava(env, faces[i]);
        env->SetObjectArrayElement(out, i, face);
        env->DeleteLocalRef(face);
    }
    return out;
}

JNIEXPORT jobjectArray JNICALL
Java_org_evsyukov_perigee_engine_NativeEngine_fontFaces(JNIEnv* env, jobject) {
    lString32Collection faces;
    fontMan->getFaceList(faces);
    return fontNames(env, faces);
}

JNIEXPORT jobjectArray JNICALL
Java_org_evsyukov_perigee_engine_NativeEngine_fontFacesCovering(JNIEnv* env, jobject, jobjectArray names, jintArray alphabet) {
    std::vector<jint> letters(env->GetArrayLength(alphabet));
    env->GetIntArrayRegion(alphabet, 0, static_cast<jsize>(letters.size()), letters.data());
    lString32Collection matches;
    FT_Library library;
    if (FT_Init_FreeType(&library)) return fontNames(env, matches);
    for (jsize i = 0; i < env->GetArrayLength(names); ++i) {
        auto value = static_cast<jstring>(env->GetObjectArrayElement(names, i));
        lString32 name = toCre(env, value);
        env->DeleteLocalRef(value);
        lString8 path;
        int index, family;
        bool math, emojis;
        if (!fontMan->getFontFileNameAndFaceIndex(name, false, false, path, index, family, math, emojis))
            continue;
        FT_Face face;
        if (FT_New_Face(library, path.c_str(), index, &face)) continue;
        // Check the face's character map; the renderer's glyph lookup can use fallback faces.
        if (!FT_Select_Charmap(face, FT_ENCODING_UNICODE) &&
                std::all_of(letters.begin(), letters.end(), [face](jint letter) { return FT_Get_Char_Index(face, letter) != 0; }))
            matches.add(name);
        FT_Done_Face(face);
    }
    FT_Done_FreeType(library);
    return fontNames(env, matches);
}

static unsigned fontFilesRevision = 0;

JNIEXPORT jobjectArray JNICALL
Java_org_evsyukov_perigee_engine_NativeEngine_changeFontFiles(
        JNIEnv* env, jobject, jobjectArray removed, jobjectArray added, jobjectArray active) {
    const auto paths = [env](jobjectArray input) {
        lString8Collection out;
        const auto count = env->GetArrayLength(input);
        for (jsize i = 0; i < count; i++) {
            auto path = static_cast<jstring>(env->GetObjectArrayElement(input, i));
            out.add(toStd(env, path).c_str());
            env->DeleteLocalRef(path);
        }
        return out;
    };
    lString32Collection faces;
    perigeeChangeFontFiles(paths(removed), paths(added), paths(active), faces);
    ++fontFilesRevision;
    return fontNames(env, faces);
}

// The view property patches/0004-overhang-limit.patch reads in LVDocView::Render: px of the side margins hanging
// punctuation and the hyphen of a broken word may use, -1 or absent for all of them. The patch spells it the same.
static const char* const PERIGEE_OVERHANG_LIMIT = "perigee.overhang.limit";

// Kerning modes of the engine: HarfBuzz without ligatures, and HarfBuzz with everything.
static const int KERNING_LIGHT = 2;
static const int KERNING_FULL = 3;

// Scripts whose letters change shape or order with their neighbours: light shaping draws them wrong.
// Arabic, Persian, Urdu, Pashto, Sindhi, Kurdish (Sorani), Uyghur, Hebrew, Yiddish, Syriac, Thaana, the
// scripts of India and Sri Lanka, Thai, Lao, Khmer, Burmese, Tibetan, Dzongkha.
// The hyphenation dictionary of a book's language. The plain Russian one has no Latin patterns, so a
// Latin word in a Russian book could not be hyphenated and left a wide gap before it. Russian_EnUS has both.
static std::string hyphenationLanguage(const std::string& language) {
    if (language == "ru" || language.rfind("ru-", 0) == 0 || language.rfind("ru_", 0) == 0) return "ru-US";
    return language;
}

static bool needsFullShaping(const std::string& language) {
    static const char* const complex[] = {
        "ar", "fa", "ur", "ps", "sd", "ckb", "ug", "he", "iw", "yi", "syr", "dv",
        "hi", "mr", "ne", "sa", "bn", "as", "pa", "gu", "or", "ta", "te", "kn", "ml", "si",
        "th", "lo", "km", "my", "bo", "dz",
    };
    std::string primary;
    for (char c : language) {
        if (c == '-' || c == '_') break;
        primary += static_cast<char>(std::tolower(static_cast<unsigned char>(c)));
    }
    for (const char* code : complex) if (primary == code) return true;
    return false;
}

// Full shaping when the script needs it, whatever the reader chose: without it those letters are drawn wrong.
// Otherwise the reader's ligatures switch decides; off is light shaping, as before the switch existed.
static int kerningFor(const std::string& language, bool ligatures) {
    return needsFullShaping(language) || ligatures ? KERNING_FULL : KERNING_LIGHT;
}

// The stylesheet each view was last given, to tell a change of it.
static std::unordered_map<LVDocView*, lString8> gStylesheets;

// Keep the request separate from the applied em: reflow must never scale an already scaled size.
struct ReadingSize {
    lString8 face;
    int requested = 0;
    int weight = 0;
    int applied = 0;
    unsigned fontRevision = 0;

    bool apply(LVDocView* view, const perigee::DrawnFace& drawn) {
        const int em = perigee::readingEm(drawn.face.empty() ? perigee::DrawnFace{face} : drawn, requested, weight);
        if (em == applied) return false;
        view->setFontSize(em);
        applied = em;
        return true;
    }
};
static std::unordered_map<LVDocView*, ReadingSize> gReadingSizes;

// The ligatures switch, per view: load picks the kerning mode by the book's language and needs it then.
static std::unordered_map<LVDocView*, bool> gLigatures;

/// The colours a book's pages are painted in. The engine always draws black on
/// white: in crengine the text colour is part of the styles, and a new one has
/// the whole book styled and laid out again. The page drawn is mapped onto the
/// reader's colours instead, which takes no layout at all: each pixel takes the
/// lightness the scheme gives its grey and keeps its own hue, so a blue link
/// turns light blue at night, readable on the dark page. Pictures are left as
/// they were drawn.
struct Palette {
    lUInt32 text = 0x000000;
    lUInt32 background = 0xFFFFFF;
    bool plain() const { return text == 0x000000 && background == 0xFFFFFF; }
};
static std::unordered_map<LVDocView*, Palette> gPalettes;

/// A page that remembers where the book's pictures were drawn on it: the scheme
/// is for the text and the page, and a picture keeps the colours it was drawn in.
class PageDrawBuf : public LVColorDrawBuf {
public:
    PageDrawBuf(int dx, int dy, lUInt8* pixels, int coverage)
        : LVColorDrawBuf(dx, dy, pixels, 32), coverage(coverage) {}

    const int coverage;
    std::vector<lUInt8> glyph;

    std::vector<lvRect> pictures;

    using LVColorDrawBuf::Draw;

    void Draw(LVImageSourceRef img, int x, int y, int width, int height, bool dither) override {
        LVColorDrawBuf::Draw(img, x, y, width, height, dither);
        lvRect drawn(x, y, x + width, y + height);
        lvRect clip;
        GetClipRect(&clip);
        if (drawn.intersect(clip) && drawn.intersect(lvRect(0, 0, GetWidth(), GetHeight()))) pictures.push_back(drawn);
    }
};

// Called only for monochrome text masks, never images, borders or color glyphs.
const lUInt8* perigeeGlyphMask(LVDrawBuf* buf, const lUInt8* mask, int width, int height) {
    auto* page = dynamic_cast<PageDrawBuf*>(buf);
    if (!page || !page->coverage || !mask || width <= 0 || height <= 0 || buf->GetTextColor() != 0) return mask;
    const auto& lut = page->coverage == 1 ? sample4 : sample7;
    page->glyph.resize(static_cast<size_t>(width) * height);
    for (size_t i = 0; i < page->glyph.size(); ++i) page->glyph[i] = lut[mask[i]];
    return page->glyph.data();
}

JNIEXPORT jlong JNICALL
Java_org_evsyukov_perigee_engine_NativeEngine_create(JNIEnv*, jobject, jint width, jint height, jboolean cacheable) {
    auto* view = new LVDocView(-1, true);  // bitsPerPixel=-1, noDefaultDocument=true
    view->setViewMode(DVM_PAGES, -1);
    view->Resize(width, height);
    view->setPageHeaderInfo(0);
    view->setMaxFontSize(perigee::MAX_FONT_PX);

    CRPropRef props = LVCreatePropsContainer();
    // New books get the newest DOM and "web" block rendering, as in KOReader:
    // xpointers exchanged with bookOrbit are only comparable under the same pair.
    props->setInt(PROP_REQUESTED_DOM_VERSION, gDOMVersionCurrent);
    props->setInt(PROP_RENDER_BLOCK_RENDERING_FLAGS, BLOCK_RENDERING_FULL_FEATURED);
    // Hinting and kerning are written again by applySettings, which comes after create in the app's flow
    // and overrides both; these stay for a view used without it.
    props->setInt(PROP_FONT_HINTING, 2);
    // Light HarfBuzz shaping: kerning as with full shaping, no ligatures. Full shaping lays a long
    // book out five times slower (4 s against 0.8 s for a 2.8 MB FB2 on a 2025 phone), and a rotation
    // waits for that; books in scripts that need it get it when they are loaded.
    props->setInt(PROP_FONT_KERNING, KERNING_LIGHT);
    props->setInt(PROP_TEXTLANG_EMBEDDED_LANGS_ENABLED, 1);
    // A justified line may shrink its spaces to three quarters at most. The
    // engine's own floor of one half lets words run together before it hyphenates.
    props->setInt(PROP_FORMAT_MIN_SPACE_CONDENSING_PERCENT, 75);
    // Books from 30 KB up are worth caching: parsing and laying out a novel
    // takes seconds, reading it back from the cache does not.
    // The rotation copy skips automatic saves. Patch 0012 isolates reads, swaps and explicit saves.
    props->setInt(PROP_MIN_FILE_SIZE_TO_CACHE, cacheable ? 30000 : INT_MAX);
    view->propsApply(props);
    return reinterpret_cast<jlong>(view);
}

JNIEXPORT void JNICALL
Java_org_evsyukov_perigee_engine_NativeEngine_applySettings(
        JNIEnv* env, jobject, jlong handle, jstring cssFile, jstring extraCss, jstring ownerCss, jstring fontFace,
        jint fontSize, jint fontWeight, jint lineSpacingPercent, jint marginHorizontal, jint marginTop, jint marginBottom,
        jboolean hyphenation, jboolean footnotes, jboolean twoPages, jint textColor, jint backgroundColor,
        jint renderDpi, jint width, jint height,
        jboolean antialiasing, jint hinting, jboolean ligatures, jint fractionalPositioning,
        jint monospaceSizePercent, jint overhangLimit, jint bookStyleOverrides) {
    traceStage(env, Stage::ApplyBegin, antialiasing ? 1 : 0, hinting);
    LVDocView* view = viewOf(handle);
    // A new layout moves page boundaries; the reader stays where they were.
    const bool loaded = view->getDocument() != nullptr;
    ldomXPointer position = loaded ? view->getBookmark() : ldomXPointer();

    CRPropRef props = LVCreatePropsContainer();
    const lString8 face(toStd(env, fontFace).c_str());
    props->setString(PROP_FONT_FACE, face.c_str());
    props->setInt(PROP_FONT_BASE_WEIGHT, fontWeight);
    const bool compact = lineSpacingPercent == 0;
    props->setBool("perigee.compact.spacing", compact);
    props->setInt(PROP_INTERLINE_SPACE, compact ? 100 : lineSpacingPercent);
    props->setInt(PROP_FOOTNOTES, footnotes ? 1 : 0);
    props->setInt(PROP_TEXTLANG_HYPHENATION_ENABLED, hyphenation ? 1 : 0);
    props->setInt(PROP_FLOATING_PUNCTUATION, 1);
    props->setInt(PROP_LANDSCAPE_PAGES, twoPages ? 2 : 1);
    props->setInt(PROP_RENDER_DPI, renderDpi);
    // How the glyphs are drawn. Smoothing, hinting, kerning, sub-pixel placement and the monospace scale are
    // kept by the font manager, one for every book. They come here rather than in a call of their own because
    // most of them re-break lines, and this is the path that lays the book out again and returns to the place.
    const int antialiasMode = antialiasing ? 2 : 0;
    // Setting the mode empties the glyph cache even when it is the one in use.
    if (fontMan->GetAntialiasMode() != antialiasMode) props->setInt(PROP_FONT_ANTIALIASING, antialiasMode);
    props->setInt(PROP_FONT_HINTING, hinting);
    gLigatures[view] = ligatures;
    const std::string language = loaded ? std::string(UnicodeToUtf8(view->getLanguage()).c_str()) : std::string();
    props->setInt(PROP_FONT_KERNING, kerningFor(language, ligatures));
    props->setInt(PROP_FONT_FRACTIONAL_POSITIONING, fractionalPositioning);
    props->setInt(PROP_FONT_MONOSPACE_SCALE, monospaceSizePercent);
    // The fonts a book carries are always there for its CSS to pick (issue #149); whether the reader's face is
    // drawn over them is the override rule of the stylesheet. A flag of the document, taken when it is loaded.
    props->setInt(PROP_EMBEDDED_FONTS, 1);
    props->setInt("perigee.book.style.overrides", bookStyleOverrides);
    // How far into the side margins a line may overhang, set on every call so that -1 takes a limit away again
    // (patches/0004-overhang-limit.patch). A property of the view: each book open has its own.
    props->setInt(PERIGEE_OVERHANG_LIMIT, overhangLimit);
    view->propsApply(props);
    traceStage(env, Stage::ApplyProps, fontMan->GetAntialiasMode(), static_cast<jint>(fontMan->GetHintingMode()));
    view->setTextColor(0x000000);
    view->setBackgroundColor(0xFFFFFF);
    gPalettes[view] = Palette{static_cast<lUInt32>(textColor) & 0xFFFFFF, static_cast<lUInt32>(backgroundColor) & 0xFFFFFF};
    view->setPageMargins(lvRect(marginHorizontal, marginTop, marginHorizontal, marginBottom));
    view->setVisiblePageCount(twoPages ? 2 : 1, false);

    lString8 base;
    LVLoadStylesheetFile(Utf8ToUnicode(toStd(env, cssFile).c_str()), base);
    base << "\r\n" << lString8(toStd(env, extraCss).c_str());
    auto& size = gReadingSizes[view];
    const bool fontsChanged = size.fontRevision != fontFilesRevision;
    // The previous layout may use the book's own face. Keep it until new styles resolve the override.
    auto drawn = loaded && !fontsChanged ? perigee::drawnFace(view->getDocument()) : perigee::DrawnFace{};
    if (drawn.face == size.face) drawn = {};
    size = ReadingSize{face, fontSize, fontWeight, size.applied, fontFilesRevision};
    size.apply(view, drawn);
    const lString8 css = perigee::composeStylesheet(base, lString8(), lString8(toStd(env, ownerCss).c_str()));
    auto& applied = gStylesheets[view];
    if (css != applied) {
        view->setStyleSheet(css, false);
        applied = css;
    }
    // Apply a rotation's page dimensions before laying out the book.
    if (width > 0 && height > 0) view->Resize(width, height);

    if (loaded) {
        if (fontsChanged) {
            view->getDocument()->forceReinitStyles();
            view->requestRender();
        }
        view->Render();
        if (size.apply(view, perigee::drawnFace(view->getDocument()))) view->Render();
        if (!position.isNull()) view->goToBookmark(position);
        traceStage(env, Stage::ApplyLaidOut);
    }
    traceStage(env, Stage::ApplyEnd);
}

JNIEXPORT void JNICALL
Java_org_evsyukov_perigee_engine_NativeEngine_setColors(JNIEnv*, jobject, jlong handle, jint textColor, jint backgroundColor) {
    // Only the next pages drawn change: the book stays laid out as it is.
    gPalettes[viewOf(handle)] = Palette{static_cast<lUInt32>(textColor) & 0xFFFFFF, static_cast<lUInt32>(backgroundColor) & 0xFFFFFF};
}

JNIEXPORT jboolean JNICALL
Java_org_evsyukov_perigee_engine_NativeEngine_load(JNIEnv* env, jobject, jlong handle, jstring path) {
    LVDocView* view = viewOf(handle);
    if (!view->LoadDocument(toStd(env, path).c_str(), false) || !view->getDocument()) return JNI_FALSE;
    // Hyphenation and line breaking follow the book's language unless a
    // fragment declares its own.
    lString32 language = view->getLanguage();
    CRPropRef props = LVCreatePropsContainer();
    if (!language.empty()) props->setString(PROP_TEXTLANG_MAIN_LANG, hyphenationLanguage(UnicodeToUtf8(language).c_str()).c_str());
    props->setInt(PROP_FONT_KERNING, kerningFor(UnicodeToUtf8(language).c_str(), gLigatures[view]));
    view->propsApply(props);
    auto size = gReadingSizes.find(view);
    if (size != gReadingSizes.end()) size->second.apply(view, perigee::drawnFace(view->getDocument()));
    view->Render();
    // A cached layout can still carry styles from a different choice of font.
    if (size != gReadingSizes.end() && size->second.apply(view, perigee::drawnFace(view->getDocument())))
        view->Render();
    return JNI_TRUE;
}

JNIEXPORT jint JNICALL
Java_org_evsyukov_perigee_engine_NativeEngine_fontSize(JNIEnv*, jobject, jlong handle) {
    return viewOf(handle)->getFontSize();
}

JNIEXPORT jint JNICALL
Java_org_evsyukov_perigee_engine_NativeEngine_kerningMode(JNIEnv*, jobject, jlong handle) {
    return viewOf(handle)->propsGetCurrent()->getIntDef(PROP_FONT_KERNING, -1);
}

JNIEXPORT jint JNICALL
Java_org_evsyukov_perigee_engine_NativeEngine_hintingMode(JNIEnv*, jobject) {
    // The font manager's, not a view's: the mode the glyphs are drawn with.
    return static_cast<jint>(fontMan->GetHintingMode());
}

JNIEXPORT jstring JNICALL
Java_org_evsyukov_perigee_engine_NativeEngine_drawnFace(JNIEnv* env, jobject, jlong handle) {
    // The face the book's text is drawn in, read from the styles of the last layout. A book may name its fonts
    // in any script, so the name goes through toJava rather than as modified UTF-8.
    return toJava(env, Utf8ToUnicode(perigee::drawnFace(viewOf(handle)->getDocument()).face));
}

JNIEXPORT void JNICALL
Java_org_evsyukov_perigee_engine_NativeEngine_saveCache(JNIEnv*, jobject, jlong handle) {
    LVDocView* view = viewOf(handle);
    if (view->getDocument()) view->updateCache();
}

JNIEXPORT void JNICALL
Java_org_evsyukov_perigee_engine_NativeEngine_close(JNIEnv*, jobject, jlong handle) {
    LVDocView* view = viewOf(handle);
    if (view->getDocument()) view->close();
    gStylesheets.erase(view);
    gReadingSizes.erase(view);
    gPalettes.erase(view);
    gLigatures.erase(view);
    delete view;
}

JNIEXPORT jint JNICALL
Java_org_evsyukov_perigee_engine_NativeEngine_pageCount(JNIEnv*, jobject, jlong handle) {
    return viewOf(handle)->getPageCount();
}

JNIEXPORT jint JNICALL
Java_org_evsyukov_perigee_engine_NativeEngine_currentPage(JNIEnv*, jobject, jlong handle) {
    return viewOf(handle)->getCurPage();
}

JNIEXPORT jboolean JNICALL
Java_org_evsyukov_perigee_engine_NativeEngine_goToPage(JNIEnv*, jobject, jlong handle, jint page) {
    LVDocView* view = viewOf(handle);
    // A place set by goToBookmark (goToXPointer, and applySettings returning to the place) is taken only when the
    // page is next read, and goToPage reads it after setting the page: the earlier place would win and the page
    // asked for be lost. Reading the page first takes that place, and the page asked for then comes after it.
    view->getCurPage();
    return view->goToPage(page, false, true, false);
}

JNIEXPORT jstring JNICALL
Java_org_evsyukov_perigee_engine_NativeEngine_xpointer(JNIEnv* env, jobject, jlong handle) {
    return toJava(env, viewOf(handle)->getBookmark().toString());
}

JNIEXPORT jboolean JNICALL
Java_org_evsyukov_perigee_engine_NativeEngine_goToXPointer(JNIEnv* env, jobject, jlong handle, jstring xpointer) {
    LVDocView* view = viewOf(handle);
    ldomXPointer xp = view->getDocument()->createXPointer(Utf8ToUnicode(toStd(env, xpointer).c_str()));
    if (xp.isNull()) return JNI_FALSE;
    view->goToBookmark(xp);
    return JNI_TRUE;
}

JNIEXPORT jstring JNICALL
Java_org_evsyukov_perigee_engine_NativeEngine_textBetween(
        JNIEnv* env, jobject, jlong handle, jstring start, jstring end) {
    ldomDocument* doc = viewOf(handle)->getDocument();
    ldomXPointer from = doc->createXPointer(Utf8ToUnicode(toStd(env, start).c_str()));
    ldomXPointer to = doc->createXPointer(Utf8ToUnicode(toStd(env, end).c_str()));
    if (from.isNull() || to.isNull()) return nullptr;
    ldomXRange range(from, to);
    return toJava(env, range.getRangeText());
}

JNIEXPORT jobjectArray JNICALL
Java_org_evsyukov_perigee_engine_NativeEngine_readAloudSpan(
        JNIEnv* env, jobject, jlong handle, jstring start, jint maxUtf16) {
    auto* doc = viewOf(handle)->getDocument();
    if (!doc) return nullptr;
    auto span = perigee::readAloudSpan(doc->createXPointer(toCre(env, start)), std::min(maxUtf16, 4000));
    if (span.text.empty()) return nullptr;
    return toJava(env, {span.start.toString(), span.end.toString(), span.text,
                       span.next.isNull() ? lString32() : span.next.toString()});
}

JNIEXPORT jobjectArray JNICALL
Java_org_evsyukov_perigee_engine_NativeEngine_speechRange(
        JNIEnv* env, jobject, jlong handle, jstring start, jint length, jint from, jint to) {
    if (length > 4000 || from < 0 || from >= to || to > length) return nullptr;
    auto* doc = viewOf(handle)->getDocument();
    if (!doc) return nullptr;
    const auto anchor = toCre(env, start);
    perigee::SpeechSlice slice{from, to, {}, {}};
    auto span = perigee::readAloudSpan(doc->createXPointer(anchor), std::max(length, 2), &slice);
    if (slice.start.isNull() || slice.end.isNull() || span.start.toString() != anchor) return nullptr;
    // Compare replayed text in Kotlin: toCre uses JNI modified UTF-8 on input, which
    // cannot be passed to crengine's standard UTF-8 decoder for supplementary text.
    return toJava(env, {slice.start.toString(), slice.end.toString(), span.text});
}

JNIEXPORT jstring JNICALL
Java_org_evsyukov_perigee_engine_NativeEngine_previousReadAloudStart(
        JNIEnv* env, jobject, jlong handle, jstring start) {
    auto* doc = viewOf(handle)->getDocument();
    if (!doc) return nullptr;
    auto at = perigee::previousReadAloudStart(doc->createXPointer(toCre(env, start)));
    return at.isNull() ? nullptr : toJava(env, at.toString());
}

JNIEXPORT jint JNICALL
Java_org_evsyukov_perigee_engine_NativeEngine_positionPermyriad(JNIEnv*, jobject, jlong handle) {
    return viewOf(handle)->getPosPercent();
}

JNIEXPORT jobjectArray JNICALL
Java_org_evsyukov_perigee_engine_NativeEngine_metadata(JNIEnv* env, jobject, jlong handle) {
    LVDocView* view = viewOf(handle);
    return toJava(env, {view->getTitle(), authorsOf(view), view->getLanguage(), view->getSeries()});
}

JNIEXPORT jobjectArray JNICALL
Java_org_evsyukov_perigee_engine_NativeEngine_describe(JNIEnv* env, jobject, jint fd, jstring name) {
    struct stat st {};
    if (fstat(fd, &st) != 0 || st.st_size <= 0 || st.st_size > INT_MAX) return nullptr;
    const auto size = static_cast<size_t>(st.st_size);
    // The file is read where it lies: a document picked through the system has
    // a descriptor but no path the engine could open.
    void* bytes = mmap(nullptr, size, PROT_READ, MAP_PRIVATE, fd, 0);
    if (bytes == MAP_FAILED) return nullptr;
    jobjectArray out = nullptr;
    {
        // The view and all its streams go before the mapping does.
        LVDocView view(-1, true);
        CRPropRef props = LVCreatePropsContainer();
        props->setInt(PROP_MIN_FILE_SIZE_TO_CACHE, INT_MAX);
        view.propsApply(props);
        const lString32 fileName = toCre(env, name);
        view.getDocProps()->setString(DOC_PROP_FILE_NAME, fileName);
        view.getDocProps()->setString(DOC_PROP_FILE_SIZE, lString32::itoa(static_cast<int>(size)));
        LVStreamRef stream = LVCreateMemoryStream(bytes, static_cast<int>(size), false, LVOM_READ);
        stream->SetName(fileName.c_str());
        if (view.LoadDocument(stream, true) && view.getDocument()) {
            out = env->NewObjectArray(2, env->FindClass("java/lang/Object"), nullptr);
            // For FB2 the engine runs the paragraphs of the annotation together and adds the
            // translators and the publisher's data to them: the annotation is taken as it is, a line a paragraph.
            lString32 about = view.getDescription();
            ldomNode* annotation =
                    view.getDocument()->createXPointer(U"/FictionBook/description/title-info/annotation").getNode();
            if (annotation != nullptr) about = annotation->getText(U'\n').trim();
            lString32 series, seriesNumber;
            seriesOf(&view, series, seriesNumber);
            jobjectArray texts =
                    toJava(env, {view.getTitle(), authorsOf(&view), view.getLanguage(), series, seriesNumber, about});
            env->SetObjectArrayElement(out, 0, texts);
            LVStreamRef cover = view.getCoverPageImageStream();
            const lvsize_t coverSize = cover.isNull() ? 0 : cover->GetSize();
            if (coverSize > 0 && coverSize <= MAX_COVER_BYTES) {
                std::vector<lUInt8> image(coverSize);
                lvsize_t read = 0;
                cover->SetPos(0);
                if (cover->Read(image.data(), coverSize, &read) == LVERR_OK && read == coverSize) {
                    jbyteArray data = env->NewByteArray(static_cast<jsize>(coverSize));
                    env->SetByteArrayRegion(
                            data, 0, static_cast<jsize>(coverSize), reinterpret_cast<const jbyte*>(image.data()));
                    env->SetObjectArrayElement(out, 1, data);
                }
            }
        }
    }
    munmap(bytes, size);
    return out;
}

JNIEXPORT jint JNICALL
Java_org_evsyukov_perigee_engine_NativeEngine_pageOf(JNIEnv* env, jobject, jlong handle, jstring xpointer) {
    LVDocView* view = viewOf(handle);
    ldomXPointer xp = view->getDocument()->createXPointer(toCre(env, xpointer));
    return xp.isNull() ? -1 : view->getBookmarkPage(xp);
}

JNIEXPORT jstring JNICALL
Java_org_evsyukov_perigee_engine_NativeEngine_xpointerOfPage(JNIEnv* env, jobject, jlong handle, jint page) {
    LVDocView* view = viewOf(handle);
    if (page < 0 || page >= view->getPageCount()) return nullptr;
    return toJava(env, view->getPageBookmark(page).toString());
}

JNIEXPORT jintArray JNICALL
Java_org_evsyukov_perigee_engine_NativeEngine_positionOrder(JNIEnv* env, jobject, jlong handle, jobjectArray xPointers) {
    ldomDocument* doc = viewOf(handle)->getDocument();
    const jsize count = env->GetArrayLength(xPointers);
    std::vector<std::pair<ldomXPointerEx, jint>> positions;
    positions.reserve(count);
    for (jsize i = 0; i < count; ++i) {
        auto xPointer = static_cast<jstring>(env->GetObjectArrayElement(xPointers, i));
        ldomXPointer position = doc->createXPointer(toCre(env, xPointer));
        env->DeleteLocalRef(xPointer);
        if (!position.isNull()) positions.emplace_back(ldomXPointerEx(position), i);
    }
    std::stable_sort(positions.begin(), positions.end(), [](const auto& a, const auto& b) {
        return a.first.compare(b.first) < 0;
    });
    std::vector<jint> order;
    order.reserve(positions.size());
    for (const auto& entry : positions) order.push_back(entry.second);
    const auto size = static_cast<jsize>(order.size());
    jintArray result = env->NewIntArray(size);
    if (result != nullptr && size > 0) env->SetIntArrayRegion(result, 0, size, order.data());
    return result;
}

JNIEXPORT jint JNICALL
Java_org_evsyukov_perigee_engine_NativeEngine_charsPerLine(JNIEnv*, jobject, jlong handle) {
    LVDocView* view = viewOf(handle);
    if (view->getDocument() == nullptr || view->getPageCount() == 0) return 0;
    // The sample is the book's own text from the page shown on, with runs of white space as one space:
    // its letters are those of the book's language, in their own proportions.
    const int wanted = 1000;
    lString32 sample;
    bool space = true;
    for (int page = view->getCurPage(); page < view->getPageCount() && page < view->getCurPage() + 4; page++) {
        lString32 text = view->getPageText(false, page);
        for (int i = 0; i < text.length() && sample.length() < wanted; i++) {
            lChar32 c = text[i];
            const bool blank = c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == 0xA0;
            if (blank && space) continue;
            sample << (blank ? lChar32(' ') : c);
            space = blank;
        }
        if (sample.length() >= wanted) break;
    }
    if (sample.length() < 100) return 0;
    // The regular text of the book, as the view takes it for the body (its default family is sans serif).
    LVFontRef font = fontMan->GetFont(view->getFontSize(), LVRendGetBaseFontWeight(), false, css_ff_sans_serif,
            view->getDefaultFontFace());
    if (font.isNull()) return 0;
    // The font measures at most 2048 px at a time: the sample goes in pieces.
    static lUInt16 widths[256];
    static lUInt8 flags[256];
    long long width = 0;
    int measured = 0;
    while (measured < sample.length()) {
        const int piece = std::min(256, sample.length() - measured);
        const int fitted = font->measureText(sample.c_str() + measured, piece, widths, flags, 2048, U' ');
        if (fitted <= 0) break;
        width += widths[fitted - 1];
        measured += fitted;
    }
    if (width <= 0) return 0;
    lvRect page;
    view->getPageRectangle(0, page);
    const lvRect margins = view->getPageMargins();
    const int line = page.width() - margins.left - margins.right;
    return line <= 0 ? 0 : static_cast<jint>(line * static_cast<long long>(measured) / width);
}

JNIEXPORT jobjectArray JNICALL
Java_org_evsyukov_perigee_engine_NativeEngine_toc(JNIEnv* env, jobject, jlong handle) {
    std::vector<lString32> out;
    LVTocItem* root = viewOf(handle)->getToc();
    if (root) collectToc(root, out);
    return toJava(env, out);
}

JNIEXPORT jobjectArray JNICALL
Java_org_evsyukov_perigee_engine_NativeEngine_selectText(
        JNIEnv* env, jobject, jlong handle, jint x0, jint y0, jint x1, jint y1) {
    LVDocView* view = viewOf(handle);
    ldomXPointer from = view->getNodeByPoint(lvPoint(x0, y0), false, true);
    ldomXPointer to = view->getNodeByPoint(lvPoint(x1, y1), false, true);
    if (from.isNull() || to.isNull()) return nullptr;
    ldomXRange range(from, to);
    range.sort();
    if (range.getStart() == range.getEnd()) {
        // One point selects the word under it; between two words, the one before.
        if (!range.getStart().isVisibleWordStart()) range.getStart().prevVisibleWordStart(true);
        range.getEnd() = range.getStart();
        range.getEnd().nextVisibleWordEnd(true);
    } else {
        // An xpointer names the glyph it stands before, so the end of a selection
        // is the glyph after the last one taken. A space under the finger is not taken.
        const lChar32 last = range.getEnd().getChar();
        if (last != 0 && last != ' ' && last != 0x00A0) {
            range.getEnd().setOffset(range.getEnd().getOffset() + 1);
        }
        // A touch lands inside a word; the selection takes the word whole.
        if (range.getStart().isVisibleWordChar() && !range.getStart().isVisibleWordStart()) {
            range.getStart().prevVisibleWordStart(true);
        }
        if (range.getEnd().isVisibleWordChar() && !range.getEnd().isVisibleWordStart()) {
            range.getEnd().nextVisibleWordEnd(true);
        }
    }
    if (range.isNull()) return nullptr;
    // The server drops white space at the ends of a quote; a selection drops it too,
    // or the two disagree on where the quote ends by a character.
    auto blank = [](lChar32 c) { return c == ' ' || c == 0x00A0 || c == '\t' || c == '\n' || c == '\r'; };
    while (range.getStart().compare(range.getEnd()) < 0 && blank(range.getStart().getChar())) {
        range.getStart().setOffset(range.getStart().getOffset() + 1);
    }
    while (range.getEnd().getOffset() > 0 && range.getStart().compare(range.getEnd()) < 0) {
        ldomXPointerEx last(range.getEnd());
        last.setOffset(last.getOffset() - 1);
        if (!blank(last.getChar())) break;
        range.getEnd() = last;
    }
    lString32 text = range.getRangeText();
    if (lString32(text).trim().empty()) return nullptr;
    return toJava(env, {range.getStart().toString(), range.getEnd().toString(), text});
}

JNIEXPORT jintArray JNICALL
Java_org_evsyukov_perigee_engine_NativeEngine_rangeRects(
        JNIEnv* env, jobject, jlong handle, jstring start, jstring end) {
    LVDocView* view = viewOf(handle);
    std::vector<jint> out;
    ldomXRange range;
    if (rangeOf(env, view, start, end, range)) {
        LVArray<lvRect> rects;
        range.getSegmentRects(rects);
        for (int i = 0; i < rects.length(); i++) {
            if (rects[i].isEmpty()) continue;
            // One rect is one text line, and a line never straddles two pages:
            // it is on the page shown with both corners or not at all.
            lvPoint topLeft = rects[i].topLeft();
            lvPoint bottomRight = rects[i].bottomRight();
            if (!view->docToWindowPoint(topLeft) || !view->docToWindowPoint(bottomRight, true)) continue;
            out.insert(out.end(), {topLeft.x, topLeft.y, bottomRight.x, bottomRight.y});
        }
    }
    jintArray result = env->NewIntArray(static_cast<jsize>(out.size()));
    env->SetIntArrayRegion(result, 0, static_cast<jsize>(out.size()), out.data());
    return result;
}

JNIEXPORT jobjectArray JNICALL
Java_org_evsyukov_perigee_engine_NativeEngine_search(
        JNIEnv* env, jobject, jlong handle, jstring pattern, jboolean caseInsensitive, jint maxHits,
        jint contextWords) {
    LVDocView* view = viewOf(handle);
    std::vector<lString32> out;
    lString32 needle = toCre(env, pattern);
    if (needle.empty()) return toJava(env, out);
    // A phrase is found even when the book splits it with markup, writes it
    // with typographic spaces and apostrophes, or with soft hyphens inside.
    const lUInt32 flags = LDOM_FIND_TEXT_MATCH_ACROSS_TEXT_NODES | LDOM_FIND_TEXT_NORMALIZE_CANONICAL |
                          LDOM_FIND_TEXT_IGNORE_FORMAT_CONTROL_CHARS | LDOM_FIND_TEXT_FOLD_SPACES |
                          LDOM_FIND_TEXT_FOLD_APOSTROPHES;
    ldomXRangeList hits;
    view->getDocument()->findText(needle, caseInsensitive, false, -1, -1, hits, maxHits, -1, -1, false, flags);
    for (int i = 0; i < hits.length(); i++) {
        ldomXRange* hit = hits[i];
        out.push_back(hit->getStart().toString());
        out.push_back(hit->getEnd().toString());
        out.push_back(contextBefore(hit->getStart(), contextWords));
        out.push_back(hit->getRangeText());
        out.push_back(contextAfter(hit->getEnd(), contextWords));
        out.push_back(lString32::itoa(view->getBookmarkPage(hit->getStart())));
    }
    return toJava(env, out);
}

JNIEXPORT jobjectArray JNICALL
Java_org_evsyukov_perigee_engine_NativeEngine_linkAt(JNIEnv* env, jobject, jlong handle, jint x, jint y) {
    LVDocView* view = viewOf(handle);
    ldomXPointer at = view->getNodeByPoint(lvPoint(x, y), true);
    if (at.isNull()) return nullptr;
    ldomXPointer anchor;
    lString32 href = at.getHRef(anchor);
    if (href.empty()) return nullptr;
    lString32 target;
    lString32 footnote;
    if (href[0] == '#' && href.length() > 1) {
        auto* doc = view->getDocument();
        if (auto* node = doc->getElementById(href.c_str() + 1)) {
            target = ldomXPointer(node, 0).toString();
            if (!doc->getDocFlag(DOC_FLAG_ENABLE_FOOTNOTES)) {
                for (auto* block = node; block; block = block->getParentNode()) {
                    const auto style = block->getStyle();
                    if (!style.isNull() && STYLE_HAS_CR_HINT(style, FOOTNOTE_INPAGE)) {
                        footnote = block->getText(U'\n').trim();
                        break;
                    }
                }
            }
        }
    }
    return toJava(env, {href, anchor.isNull() ? lString32() : anchor.toString(), target, footnote});
}

JNIEXPORT jobjectArray JNICALL
Java_org_evsyukov_perigee_engine_NativeEngine_pageReadingBlocks(JNIEnv* env, jobject, jlong handle) {
    std::vector<lString32> out;
    for (const auto& block : perigee::pageReadingBlocks(*viewOf(handle))) {
        out.insert(out.end(), {
            block.anchor, block.text, lString32::itoa(block.heading ? 1 : 0),
            lString32::itoa(block.bounds.left), lString32::itoa(block.bounds.top),
            lString32::itoa(block.bounds.right), lString32::itoa(block.bounds.bottom),
        });
    }
    return toJava(env, out);
}

JNIEXPORT void JNICALL
Java_org_evsyukov_perigee_engine_NativeEngine_renderPage(
        JNIEnv* env, jobject, jlong handle, jobject bitmap, jint coverage) {
    AndroidBitmapInfo info;
    if (AndroidBitmap_getInfo(env, bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS ||
        info.format != ANDROID_BITMAP_FORMAT_RGBA_8888 || info.stride != info.width * 4) {
        throwState(env, "renderPage needs an ARGB_8888 bitmap without row padding");
        return;
    }
    void* pixels = nullptr;
    if (AndroidBitmap_lockPixels(env, bitmap, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS) {
        throwState(env, "cannot lock bitmap pixels");
        return;
    }
    LVDocView* view = viewOf(handle);
    const int w = static_cast<int>(info.width);
    const int h = static_cast<int>(info.height);
    traceStage(env, Stage::RenderLocked, w, h);
    view->Resize(w, h);
    view->Render();
    traceStage(env, Stage::RenderLaidOut);
    const Palette palette = gPalettes[view];
    const bool plain = palette.plain();
    const int glyphCoverage = (coverage == 1 || coverage == 2) ? static_cast<int>(coverage) : 0;
    // The pixels of the page that belong to a picture: they are only converted, never mapped.
    std::vector<bool> picture;
    {
        PageDrawBuf buf(w, h, static_cast<lUInt8*>(pixels), glyphCoverage);
        view->Draw(buf, false);
        if (!plain && !buf.pictures.empty()) {
            picture.assign(static_cast<size_t>(w) * h, false);
            for (const lvRect& rc : buf.pictures) {
                for (int y = rc.top; y < rc.bottom; y++) {
                    std::fill_n(picture.begin() + static_cast<ptrdiff_t>(y) * w + rc.left, rc.width(), true);
                }
            }
        }
    }
    traceStage(env, Stage::RenderDrawn);
    // crengine writes BGRA with inverted alpha; Android expects RGBA (bytes R, G, B, A: 0xAABBGGRR as a word).
    // Grey level -> the reader's colour, per channel (R, G, B): 0 is the text, 255 the page.
    int mapped[256][3];
    for (int v = 0; v < 256; v++) {
        for (int c = 0; c < 3; c++) {
            const int shift = 16 - 8 * c;
            const int ink = static_cast<int>((palette.text >> shift) & 0xFF);
            const int paper = static_cast<int>((palette.background >> shift) & 0xFF);
            mapped[v][c] = ink + (paper - ink) * v / 255;
        }
    }
    auto clamp = [](int v) { return static_cast<uint32_t>(v < 0 ? 0 : (v > 255 ? 255 : v)); };
    auto* word = static_cast<uint32_t*>(pixels);
    const size_t count = static_cast<size_t>(w) * h;
    for (size_t n = 0; n < count; n++, word++) {
        const uint32_t bgra = *word;
        const uint32_t b = bgra & 0xFF, g = (bgra >> 8) & 0xFF, r = (bgra >> 16) & 0xFF;
        const uint32_t rgba = (r | (g << 8) | (b << 16)) | ((bgra & 0xFF000000u) ^ 0xFF000000u);
        if (plain || (!picture.empty() && picture[n])) {
            *word = rgba;
            continue;
        }
        // The grey the pixel is as light as goes where the scheme puts it; how far each channel is off that grey stays.
        const int grey = static_cast<int>(r + g + b) / 3;
        const int* to = mapped[grey];
        *word = 0xFF000000u | clamp(to[0] + static_cast<int>(r) - grey) | (clamp(to[1] + static_cast<int>(g) - grey) << 8) |
                (clamp(to[2] + static_cast<int>(b) - grey) << 16);
    }
    AndroidBitmap_unlockPixels(env, bitmap);
    traceStage(env, Stage::RenderUnlocked);
}

}  // extern "C"

// Perigee foliate-js trial reader.
//
// The Android host serves this file and the pinned vendored modules from
// https://trial.invalid/ together with /book.epub and /fonts/<key>.  It calls
// the plain-JS API on window.trial and reads window.trial.state().
//
// The book DOM is left alone: no chapter rewriting, no footnote moving and no
// script removal.  Book scripts are blocked by index.html's CSP plus the
// sandbox (allow-same-origin, deliberately without allow-scripts) applied to
// the book iframes by the patched vendored paginator and fixed-layout renderer.
// Network and navigation stay inside the host's allow-list and CSP.  Reflowable
// EPUBs use the paginator and reader settings; fixed-layout (pre-paginated)
// EPUBs use foliate's fixed-layout renderer and keep their authored layout.

const DEFAULT_SETTINGS = Object.freeze({
    font: '',
    size: 18,
    fg: '#222222',
    bg: '#ffffff',
    indent: 1.2,
    line: 1.5,
    spacing: 0.2,
    margin: 16,
    align: 'justify',
    hyphenate: true,
    spread: false,
    footnotes: true,
    css: '',
})

const ALIGN = new Set(['justify', 'left', 'right', 'center', 'start', 'end'])
const FONT_FAMILY = 'PerigeeTrialFont'

const state = {
    ready: false,
    error: null,
    cfi: '',
    title: '',
    toc: [],
    fraction: 0,
    menu: 0,
}

let view = null
let passage = null
let preservePassage = 0
let notes = null
let settings = { ...DEFAULT_SETTINGS }
let ownerCss = ''
let readerCss = ''
const fallbackStyles = new WeakMap()
let opening = null
let chain = Promise.resolve()
let activeGesture = null
let lastTouchTime = 0
let visibleIndex = null
let navigationSerial = 0
const gestureDocs = new WeakSet()
const fontUrls = new Map()

const XLINK_NS = 'http://www.w3.org/1999/xlink'

function sectionIsFixed(index) {
    if (!view) return false
    if (Number.isInteger(index)) {
        const section = view.book?.sections?.[index]
        if (typeof section?.layout === 'string') return section.layout === 'pre-paginated'
    }
    return view.isFixedLayout === true
        || view.book?.rendition?.layout === 'pre-paginated'
}

function isFixedLayout(index) {
    if (Number.isInteger(index)) return sectionIsFixed(index)
    const sections = view?.book?.sections
    if (Array.isArray(sections) && sections.length
            && sections.some(section => typeof section?.layout === 'string')) {
        return sections.every(section => section.layout === 'pre-paginated')
    }
    return !!view && (view.isFixedLayout === true
        || view.book?.rendition?.layout === 'pre-paginated')
}

function activeLayoutIsFixed() {
    const renderer = view?.renderer
    if (renderer?.localName === 'foliate-mixed')
        return renderer.activeLayout === 'pre-paginated'
    if (renderer?.localName === 'foliate-paginator') return false
    return isFixedLayout()
}

function cfiSectionIndex(cfi) {
    if (!view || typeof cfi !== 'string' || !cfi.startsWith('epubcfi(')) return null
    try {
        const resolved = view.resolveNavigation(cfi)
        return Number.isInteger(resolved?.index) ? resolved.index : null
    } catch (_) {
        return null
    }
}

function messageOf(error) {
    if (!error) return 'Unknown reader error'
    if (typeof error === 'string') return error
    if (error.message) return String(error.message)
    return String(error)
}

function fail(error) {
    state.error = messageOf(error)
    state.ready = false
    return false
}

function clamp(value, low, high) {
    return Math.min(high, Math.max(low, value))
}

function numberSetting(value, fallback, low, high) {
    const n = typeof value === 'number' ? value : Number(value)
    if (!Number.isFinite(n)) return fallback
    return clamp(n, low, high)
}

function colorSetting(value, fallback) {
    if (typeof value !== 'string') return fallback
    const text = value.trim()
    if (!text || /[;{}]/.test(text)) return fallback
    try {
        if (typeof CSS !== 'undefined' && CSS.supports && CSS.supports('color', text)) return text
    } catch (_) {
        // fall through to the default
    }
    return fallback
}

function fontPath(value) {
    if (typeof value !== 'string') return ''
    const text = value.trim()
    if (!text) return ''
    if (!text.startsWith('/fonts/') || text.length <= '/fonts/'.length) return ''
    if (/[\s"'()\\]/.test(text) || text.includes('..') || text.includes('//')) return ''
    try {
        const url = new URL(text, location.href)
        if (url.origin !== location.origin) return ''
        if (!url.pathname.startsWith('/fonts/')) return ''
        return url.pathname + url.search
    } catch (_) {
        return ''
    }
}

function normalizeSettings(input, base = DEFAULT_SETTINGS) {
    const source = input && typeof input === 'object' ? input : {}
    const has = name => Object.prototype.hasOwnProperty.call(source, name)
    return {
        font: has('font') ? fontPath(source.font) : base.font,
        size: numberSetting(has('size') ? source.size : base.size, base.size, 6, 200),
        fg: colorSetting(has('fg') ? source.fg : base.fg, base.fg),
        bg: colorSetting(has('bg') ? source.bg : base.bg, base.bg),
        indent: numberSetting(has('indent') ? source.indent : base.indent, base.indent, 0, 20),
        line: numberSetting(has('line') ? source.line : base.line, base.line, 0.5, 5),
        linePercent: has('linePercent') ? numberSetting(source.linePercent, 100, 0, 200)
            : has('line') ? undefined : base.linePercent,
        spacing: numberSetting(has('spacing') ? source.spacing : base.spacing, base.spacing, 0, 5),
        margin: numberSetting(has('margin') ? source.margin : base.margin, base.margin, 0, 200),
        align: has('align') && typeof source.align === 'string' && ALIGN.has(source.align)
            ? source.align : base.align,
        hyphenate: has('hyphenate') ? source.hyphenate === true : base.hyphenate,
        footnotes: has('footnotes') ? source.footnotes === true : base.footnotes,
        spread: has('spread') ? source.spread === true : base.spread,
        css: has('css') && typeof source.css === 'string' ? source.css : base.css,
    }
}

function textOf(value) {
    if (typeof value === 'string') return value
    if (value && typeof value === 'object') {
        for (const key of Object.keys(value)) {
            if (typeof value[key] === 'string' && value[key]) return value[key]
        }
    }
    return ''
}

function flattenToc(items, out = []) {
    if (!Array.isArray(items)) return out
    for (const item of items) {
        if (!item || typeof item !== 'object') continue
        const href = typeof item.href === 'string' ? item.href : ''
        if (href) out.push({ label: textOf(item.label), href })
        if (Array.isArray(item.subitems)) flattenToc(item.subitems, out)
    }
    return out
}

function currentDoc() {
    try {
        return view?.renderer?.getContents?.()[0]?.doc ?? null
    } catch (_) {
        return null
    }
}

function nextFrame() {
    return new Promise(resolve => requestAnimationFrame(() => resolve()))
}

async function settle(frames = 6) {
    for (let i = 0; i < frames; i++) await nextFrame()
    const doc = currentDoc()
    if (doc?.fonts?.ready) {
        try { await doc.fonts.ready } catch (_) { /* ignore */ }
    }
    for (let i = 0; i < 2; i++) await nextFrame()
}

function enqueue(task) {
    const run = chain.then(task, task)
    chain = run.catch(() => {})
    return run
}

function updateStateFromLocation() {
    const location = view?.lastLocation
    if (!location) return
    if (typeof location.cfi === 'string') state.cfi = location.cfi
    if (typeof location.fraction === 'number' && Number.isFinite(location.fraction)) {
        state.fraction = clamp(location.fraction, 0, 1)
    }
}

function inferMime(buffer) {
    const b = new Uint8Array(buffer, 0, Math.min(4, buffer.byteLength))
    if (b.length >= 4) {
        if (b[0] === 0x77 && b[1] === 0x4f && b[2] === 0x46 && b[3] === 0x32) return 'font/woff2'
        if (b[0] === 0x77 && b[1] === 0x4f && b[2] === 0x46 && b[3] === 0x46) return 'font/woff'
        if (b[0] === 0x4f && b[1] === 0x54 && b[2] === 0x54 && b[3] === 0x4f) return 'font/otf'
        if (b[0] === 0x74 && b[1] === 0x72 && b[2] === 0x75 && b[3] === 0x65) return 'font/ttf'
        if (b[0] === 0x74 && b[1] === 0x74 && b[2] === 0x63 && b[3] === 0x66) return 'font/collection'
        if (b[0] === 0 && b[1] === 1 && b[2] === 0 && b[3] === 0) return 'font/ttf'
    }
    return 'font/ttf'
}

async function resolveFontUrl(path) {
    if (!path) return null
    if (fontUrls.has(path)) return fontUrls.get(path)
    const response = await fetch(path, { credentials: 'same-origin' })
    if (!response.ok) throw new Error(`Font request failed: ${response.status}`)
    const buffer = await response.arrayBuffer()
    if (!buffer.byteLength || buffer.byteLength > 32 * 1024 * 1024) {
        throw new Error('Font is empty or too large')
    }
    const blob = new Blob([buffer], { type: inferMime(buffer) })
    const url = URL.createObjectURL(blob)
    fontUrls.set(path, url)
    return url
}

// Measure outside the book so the probe cannot change its CFI or pagination.
async function lineMultiplier(s, fontUrl) {
    if (s.linePercent === undefined) return s.line
    let face
    if (fontUrl) {
        try { face = await new FontFace('TrialMeasure', `url("${fontUrl}")`).load() }
        catch { /* Measure the same serif fallback used when the book font cannot decode. */ }
    }
    const probe = document.createElement('span')
    probe.style.cssText = `position:absolute;visibility:hidden;font:${s.size}px ${face ? 'TrialMeasure' : 'serif'};line-height:normal`
    probe.textContent = 'Hg'
    if (face) document.fonts.add(face)
    try {
        document.body.append(probe)
        const natural = probe.getBoundingClientRect().height / s.size
        return s.linePercent === 0 ? Math.min(natural, 1.3) : natural * s.linePercent / 100
    } finally {
        probe.remove()
        if (face) document.fonts.delete(face)
    }
}

async function buildSettingsCss(s, fontUrl) {
    const pieces = []
    if (fontUrl) {
        pieces.push(`@font-face{font-family:"${FONT_FAMILY}";src:url("${fontUrl}");font-display:block;}`)
    }
    const fg = s.fg
    const bg = s.bg
    const hyphens = s.hyphenate ? 'auto' : 'none'
    const font = fontUrl
        ? `font-family:"${FONT_FAMILY}",serif!important;`
        : ''
    const text = `color:${fg}!important;`
    const line = `line-height:${await lineMultiplier(s, fontUrl)}!important;`
    const align = `text-align:${s.align}!important;`
    const hyphen = `hyphens:${hyphens}!important;-webkit-hyphens:${hyphens}!important;`
    pieces.push(`html,body{background:${bg}!important;}`)
    pieces.push(`html{color:${fg}!important;}`)
    pieces.push(`:where(body){${text}font-size:${s.size}px!important;${line}${align}${hyphen}${font}}`)
    pieces.push(`:where(body *){${text}font-size:${s.size}px!important;${line}background-color:transparent!important;${font}}`)
    pieces.push(`:where(h1){font-size:1.8em!important}:where(h2){font-size:1.5em!important}:where(h3){font-size:1.3em!important}:where(h4){font-size:1.15em!important}:where(h5,h6){font-size:1em!important}`)
    pieces.push(`:where(sup,sub){font-size:0.75em!important}`)
    pieces.push(`:where(p){margin-block:0 ${s.spacing}em!important;text-indent:${s.indent}em!important;${align}${hyphen}}`)
    pieces.push(`:where(div,li,blockquote,td,th,h1,h2,h3,h4,h5,h6){${align}${hyphen}}`)
    // Reader settings live in the later of two layers.  Important layered
    // declarations beat unlayered (book) !important declarations, while the
    // owner's CSS, promoted to important in the earlier `owner` layer, still
    // wins over the reader settings.
    return `@layer owner, trial;\n@layer trial {\n${pieces.join('\n')}\n}`
}

function promoteOwnerRules(rules) {
    if (!rules) return
    for (const rule of Array.from(rules)) {
        if (rule.selectorText && rule.style) {
            const properties = Array.from({ length: rule.style.length }, (_, i) => rule.style[i])
            for (const property of properties) {
                const value = rule.style.getPropertyValue(property)
                const priority = rule.style.getPropertyPriority(property)
                if (value) rule.style.setProperty(property, value, priority || 'important')
            }
        }
        if (rule.cssRules) promoteOwnerRules(rule.cssRules)
    }
}

function applyChapterCss(doc, index) {
    if (!doc?.body || isFixedLayout(index)) return
    // Foliate skips its stylesheet slots on headless XHTML. Append after
    // body so the original body index (and every existing CFI) stays put.
    if (!doc.head) {
        const head = doc.createElementNS('http://www.w3.org/1999/xhtml', 'head')
        const style = doc.createElementNS(head.namespaceURI, 'style')
        head.append(style)
        doc.documentElement.append(head)
        fallbackStyles.set(doc, style)
    }
    const fallback = fallbackStyles.get(doc)
    if (fallback) fallback.textContent = readerCss
    let element = doc.querySelector('style[data-trial-owner]')
    if (!element) {
        element = doc.createElement('style')
        element.setAttribute('data-trial-owner', '')
        doc.head.append(element)
    }
    element.textContent = ownerCss.trim() ? `@layer owner {\n${ownerCss}\n}` : ''
    if (ownerCss.trim()) {
        try { promoteOwnerRules(element.sheet?.cssRules) } catch (_) { /* leave as written */ }
    }
}

function updateLayout(s, rerender = true) {
    if (!view?.renderer || isFixedLayout()) return
    const width = Math.max(1, window.innerWidth)
    const columns = s.spread && width > window.innerHeight ? 2 : 1
    const gap = clamp((s.margin / width) * 100, 0, 45)
    const renderer = view.renderer
    renderer.setAttribute('max-column-count', s.spread ? '2' : '1')
    renderer.setAttribute('max-inline-size', `${Math.floor(width / columns)}px`)
    renderer.setAttribute('gap', `${gap.toFixed(4)}%`)
    renderer.setAttribute('margin', `${s.margin}px`)
    if (rerender && typeof renderer.render === 'function') renderer.render()
}

function applyHostColors(s) {
    document.documentElement.style.background = s.bg
    document.documentElement.style.color = s.fg
    document.body.style.background = s.bg
    document.body.style.color = s.fg
}

async function applySettings(s, rerender = true, restoreCfi = '') {
    const navigationAtStart = navigationSerial
    settings = s
    ownerCss = s.css
    applyHostColors(s)
    if (!view) return
    if (isFixedLayout()) {
        updateStateFromLocation()
        return
    }
    const fontUrl = await resolveFontUrl(s.font)
    updateLayout(s, rerender)
    readerCss = await buildSettingsCss(s, fontUrl)
    view.renderer.setStyles(readerCss)
    for (const content of view.renderer.getContents?.() ?? []) {
        if (content?.doc && Number.isInteger(content.index) && content.index >= 0)
            applyChapterCss(content.doc, content.index)
    }
    await settle()
    let target = restoreCfi
    if (navigationSerial !== navigationAtStart) {
        const current = passage || state.cfi
        if (typeof current === 'string' && current.startsWith('epubcfi('))
            target = current
    }
    if (target) {
        try { await view.goTo(target) } catch (_) { /* position stays if invalid */ }
        await settle(1)
    }
    await notes.refresh()
    updateStateFromLocation()
}

function updateFromLoad(doc, index) {
    if (!doc) return
    if (!isFixedLayout(index)) {
        // Inline !important outranks even the reader and owner layers. Keep the
        // book values as fallbacks, without flattening emphasis or changing CFIs.
        for (const el of doc.querySelectorAll('html[style], body[style], body [style]')) {
            for (const prop of ['background-color', 'color', 'font-family']) {
                if (el.style?.getPropertyPriority(prop) === 'important')
                    el.style.setProperty(prop, el.style.getPropertyValue(prop))
            }
        }
        applyChapterCss(doc, index)
    }
    attachGestures(doc)
}

function eventPoint(event) {
    // Coordinates inside the book iframe are relative to the iframe's own
    // (often much wider) viewport. Map them back to the visible reader window
    // so tap zones use the phone/window width, not the expanded columns.
    // Fixed-layout pages also apply a CSS scale to the iframe, which does not
    // change the iframe's client coordinates, so scale them back explicitly.
    const current = event.currentTarget
    const doc = current?.nodeType === 9 ? current : (current?.ownerDocument ?? document)
    try {
        const view = doc?.defaultView
        if (view && view !== window) {
            const frame = view.frameElement
            const rect = frame?.getBoundingClientRect?.()
            if (rect) {
                const scaleX = view.innerWidth > 0 ? rect.width / view.innerWidth : 1
                const scaleY = view.innerHeight > 0 ? rect.height / view.innerHeight : 1
                return {
                    x: rect.left + event.clientX * scaleX,
                    y: rect.top + event.clientY * scaleY,
                }
            }
        }
    } catch (_) { /* fall back to frame-local coordinates */ }
    return { x: event.clientX, y: event.clientY }
}

function isInteractive(target) {
    if (!target || typeof target.closest !== 'function') return false
    if (target.closest('a[href],button,input,textarea,select,label,summary,[role="button"],[contenteditable="true"]'))
        return true
    const anchor = target.closest('a')
    return !!(anchor && (anchor.hasAttribute('href')
        || anchor.hasAttributeNS(XLINK_NS, 'href')))
}

function selectionNonEmpty(doc) {
    try {
        const selection = doc?.getSelection?.() ?? window.getSelection?.()
        return !!selection && String(selection).length > 0
    } catch (_) {
        return false
    }
}

function onPointerDown(event) {
    if (notes?.popupOpen || event.isPrimary === false) return
    if (event.pointerType === 'mouse' && event.button !== 0) return
    if (activeGesture) return
    const { x, y } = eventPoint(event)
    const doc = event.currentTarget?.ownerDocument
        ?? (event.currentTarget?.nodeType === 9 ? event.currentTarget : null)
        ?? document
    // Cancelling mouse pointerdown stops Chromium from starting a text
    // selection drag across the expanded book iframe.  Link and form targets
    // keep their default action so internal/external links still click.
    if ((event.pointerType === 'mouse' || !event.pointerType) && !isInteractive(event.target)) {
        event.preventDefault?.()
    }
    activeGesture = {
        id: event.pointerId,
        pointerType: event.pointerType || 'mouse',
        x, y, time: performance.now(),
        target: event.target,
        doc,
    }
}

function onPointerUp(event) {
    const gesture = activeGesture
    if (!gesture || (event.pointerId != null && gesture.id != null && event.pointerId !== gesture.id)) return
    activeGesture = null
    const { x, y } = eventPoint(event)
    const dx = x - gesture.x
    const dy = y - gesture.y
    const distance = Math.hypot(dx, dy)
    const elapsed = performance.now() - gesture.time
    const doc = gesture.doc
    if (isInteractive(gesture.target) || selectionNonEmpty(doc)) return
    if (distance > 12) {
        // Real touch swipes on reflowable pages are handled by foliate-js's
        // paginator. Fixed-layout pages (including a mixed book's active
        // fixed leaf) have no paginator touch handler, so handle them here.
        if (gesture.pointerType === 'touch' && lastTouchTime
                && performance.now() - lastTouchTime < 400
                && !activeLayoutIsFixed()) return
        if (elapsed > 1500) return
        if (activeLayoutIsFixed()) {
            // Fixed-layout pages only turn on a genuinely horizontal gesture;
            // vertical and near-vertical touches must not page-turn.
            if (Math.abs(dx) > Math.abs(dy) && Math.abs(dx) > 40) {
                if (dx < 0) void api.next()
                else void api.prev()
            }
        } else if (Math.abs(dx) >= Math.abs(dy)) {
            if (Math.abs(dx) > 40) {
                if (dx < 0) void api.next()
                else void api.prev()
            }
        } else if (Math.abs(dy) > 40) {
            if (dy < 0) void api.next()
            else void api.prev()
        }
        try { doc?.getSelection?.()?.removeAllRanges?.() } catch (_) { /* ignore */ }
        event.preventDefault?.()
        return
    }
    if (elapsed > 700) return
    const width = window.innerWidth || document.documentElement.clientWidth || 1
    if (x < width / 3) void api.prev()
    else if (x > width * 2 / 3) void api.next()
    else state.menu += 1
}

function onPointerCancel() {
    activeGesture = null
}

function markTouch() {
    lastTouchTime = performance.now()
}

function attachGestures(doc) {
    if (!doc || gestureDocs.has(doc)) return
    gestureDocs.add(doc)
    const options = { capture: true }
    let touchStart = null
    let touchPinched = false
    const onTouchStart = event => {
        markTouch()
        const touch = event.changedTouches?.[0]
        touchStart = touch ? {
            x: touch.screenX ?? touch.clientX,
            y: touch.screenY ?? touch.clientY,
        } : null
        touchPinched = (globalThis.visualViewport?.scale ?? 1) > 1
    }
    const onTouchMove = event => {
        markTouch()
        if (!activeLayoutIsFixed() || event.touches?.length !== 1 || touchPinched) return
        if ((globalThis.visualViewport?.scale ?? 1) > 1) {
            touchPinched = true
            return
        }
        if (activeGesture && isInteractive(activeGesture.target)) return
        const touch = event.changedTouches?.[0]
        if (!touchStart || !touch) return
        const dx = (touch.screenX ?? touch.clientX) - touchStart.x
        const dy = (touch.screenY ?? touch.clientY) - touchStart.y
        // Keep fixed-layout pointer events alive for horizontal swipes; without
        // this Chromium cancels the pointer as soon as it recognizes a pan.
        if (Math.hypot(dx, dy) > 8) event.preventDefault?.()
    }
    doc.addEventListener('pointerdown', onPointerDown, options)
    doc.addEventListener('pointerup', onPointerUp, options)
    doc.addEventListener('pointercancel', onPointerCancel, options)
    doc.addEventListener('touchstart', onTouchStart, options)
    doc.addEventListener('touchmove', onTouchMove, { capture: true, passive: false })
    doc.addEventListener('touchend', markTouch, options)
    doc.addEventListener('touchcancel', markTouch, options)
}

function attachHostGestures() {
    if (gestureDocs.has(document)) return
    gestureDocs.add(document)
    const options = { capture: true }
    document.addEventListener('pointerdown', onPointerDown, options)
    document.addEventListener('pointerup', onPointerUp, options)
    document.addEventListener('pointercancel', onPointerCancel, options)
    document.addEventListener('touchstart', markTouch, options)
    document.addEventListener('touchmove', markTouch, options)
    document.addEventListener('touchend', markTouch, options)
    document.addEventListener('touchcancel', markTouch, options)
    window.addEventListener('resize', () => {
        if (!view || !state.ready) return
        requestAnimationFrame(() => {
            if (!view) return
            if (!passage) {
                updateLayout(settings, true)
                return
            }
            preservePassage++
            try {
                updateLayout(settings, true)
            } catch (error) {
                preservePassage--
                throw error
            }
            void enqueue(async () => {
                try {
                    await settle()
                    if (passage) await view.goTo(passage)
                } finally {
                    preservePassage--
                }
            }).catch(() => { /* keep the previous layout if restore failed */ })
        })
    })
}

async function open(settingsArg, cfi) {
    if (opening) return opening
    if (view) return true
    opening = (async () => {
        try {
            state.ready = false
            state.error = null
            settings = normalizeSettings(settingsArg)
            ownerCss = settings.css
            applyHostColors(settings)
            const target = typeof cfi === 'string' && cfi.trim() ? cfi.trim() : ''
            attachHostGestures()
            await import(new URL('./view.js', import.meta.url).href)
            view = document.getElementById('view') || document.querySelector('foliate-view')
            if (!view) throw new Error('Reader view missing')
            view.addEventListener('external-link', event => event.preventDefault())
            view.addEventListener('link', event => {
                const href = event.detail?.href
                if (typeof href !== 'string' || !href) return
                if (view.book?.isExternal?.(href)) {
                    event.preventDefault()
                    return
                }
                // Internal links must share the reader queue with next/prev/
                // go/seek/configure; view.js would otherwise start renderer
                // navigation immediately and race slower in-flight loads.
                event.preventDefault()
                void followLink(href)
            })
            view.addEventListener('relocate', event => {
                const detail = event.detail
                if (typeof detail?.cfi === 'string') state.cfi = detail.cfi
                if (typeof detail?.fraction === 'number' && Number.isFinite(detail.fraction)) {
                    state.fraction = clamp(detail.fraction, 0, 1)
                }
                let index = Number.isInteger(detail?.index) ? detail.index : null
                if (index == null && view) {
                    const renderer = view.renderer
                    if (Number.isInteger(renderer?.index)) index = renderer.index
                    else {
                        const content = renderer?.getContents?.()[0]
                        if (Number.isInteger(content?.index)) index = content.index
                    }
                }
                const reason = detail?.reason
                const userMove = reason === 'snap' || reason === 'page'
                    || reason === 'scroll'
                const sectionChanged = index != null && visibleIndex != null
                    && index !== visibleIndex
                // A relocation outside a reader-preserved anchor, or any user
                // move/cross-section movement, invalidates the old passage.
                if (passage) {
                    const passageSection = cfiSectionIndex(passage)
                    const passageChanged = index != null && passageSection != null
                        && index !== passageSection
                    if (preservePassage === 0 || userMove || sectionChanged
                            || passageChanged)
                        passage = null
                }
                if (userMove || sectionChanged) navigationSerial++
                if (index != null) visibleIndex = index
            })
            view.addEventListener('load', event => {
                updateFromLoad(event.detail?.doc, event.detail?.index)
            })
            await view.open('/book.epub')
            const fixedLayout = isFixedLayout()
            // The pinned paginator can receive a resize before the iframe has
            // a body. Its load handler performs the initial layout itself.
            if (!fixedLayout) {
                const renderer = view.renderer
                if (typeof renderer.render === 'function') {
                    const render = renderer.render.bind(renderer)
                    renderer.render = () => {
                        if (renderer.getContents()[0]?.doc?.body) render()
                    }
                }
            }
            const { installFeatures } = await import('./features.js')
            if (fixedLayout) {
                // Fixed-layout pages keep their authored DOM, typography and
                // page boxes; notes must not inject overlays or change padding.
                notes = { refresh: async () => {}, closePopup() {}, popupOpen: false, mode: 'none' }
            } else if (view.isMixedLayout) {
                const { installNotes } = await import('./notes.js')
                const notesRenderer = {
                    getContents: () => (view.renderer?.getContents?.() ?? [])
                        .filter(content => !isFixedLayout(content?.index)),
                    setStyles: styles => view.renderer?.setStyles?.(styles),
                    scrollToAnchor: (anchor, select) =>
                        view.renderer?.scrollToAnchor?.(anchor, select),
                }
                const notesView = {
                    get book() { return view.book },
                    get lastLocation() { return view.lastLocation },
                    get renderer() { return notesRenderer },
                    addEventListener: (...args) => view.addEventListener(...args),
                    removeEventListener: (...args) => view.removeEventListener(...args),
                }
                notes = installNotes(notesView, () => settings)
            } else {
                const { installNotes } = await import('./notes.js')
                notes = installNotes(view, () => settings)
            }
            api.features = installFeatures(view, go)
            // Deny manifest script resources before any section is loaded.
            view.book?.transformTarget?.addEventListener('load', event => {
                if (event.detail?.isScript) event.detail.allow = false
            })
            state.title = textOf(view.book?.metadata?.title)
            state.toc = flattenToc(view.book?.toc)
            if (!fixedLayout) {
                const fontUrl = await resolveFontUrl(settings.font)
                updateLayout(settings, true)
                readerCss = await buildSettingsCss(settings, fontUrl)
                view.renderer.setStyles(readerCss)
            }
            let startLocation = target || undefined
            let startIndex = null
            if (startLocation) {
                try {
                    const resolved = view.resolveNavigation(startLocation)
                    if (!resolved || !Number.isInteger(resolved.index)
                            || resolved.index < 0
                            || resolved.index >= view.book.sections.length) {
                        startLocation = undefined
                    } else startIndex = resolved.index
                } catch (_) {
                    startLocation = undefined
                }
            }
            await view.init({ lastLocation: startLocation, showTextStart: true })
            for (const content of view.renderer.getContents?.() ?? []) {
                if (content?.doc && Number.isInteger(content.index) && content.index >= 0)
                    updateFromLoad(content.doc, content.index)
            }
            // A restored CFI may fail to render; fall back to text start.
            await settle()
            updateStateFromLocation()
            if (!state.cfi) {
                await view.goToTextStart()
                await settle()
                for (const content of view.renderer.getContents?.() ?? []) {
                    if (content?.doc && Number.isInteger(content.index) && content.index >= 0)
                        updateFromLoad(content.doc, content.index)
                }
                updateStateFromLocation()
            }
            await notes.refresh()
            const renderedIndex = Number.isInteger(view.renderer?.index)
                ? view.renderer.index
                : view.renderer?.getContents?.()[0]?.index
            passage = startLocation && (startIndex == null || renderedIndex === startIndex)
                ? startLocation : null
            state.ready = true
            return true
        } catch (error) {
            return fail(error)
        }
    })()
    return opening
}

function configure(settingsArg) {
    return enqueue(async () => {
        const previous = settings
        const next = normalizeSettings(settingsArg, previous)
        const savedCfi = passage || state.cfi
        preservePassage++
        try {
            state.error = null
            await applySettings(next, true, savedCfi)
            state.ready = !!view && !state.error
            return true
        } catch (error) {
            state.error = messageOf(error)
            // Keep the previous settings if a font or style could not apply.
            const retryCfi = passage || state.cfi || savedCfi
            try { await applySettings(previous, true, retryCfi) } catch (_) { /* ignore */ }
            return false
        } finally {
            preservePassage--
        }
    })
}

function go(href) {
    return enqueue(async () => {
        if (!view || !state.ready) return false
        if (typeof href !== 'string' || !href) return false
        try {
            state.error = null
            let target = href
            if (!href.startsWith('epubcfi(')) {
                const paths = new Set([...state.toc.map(item => item.href),
                    ...view.book.sections.map(item => item.id)])
                if (!paths.has(href) && !href.includes('/')) {
                    const matches = [...paths].filter(path => path?.endsWith('/' + href))
                    if (matches.length > 1) return false
                    if (matches.length === 1) target = matches[0]
                }
            }
            const previousPassage = passage
            // Clear the old anchor before navigation starts so a relocation
            // during the commit/settle window cannot be masked by it.
            passage = null
            let resolved
            try {
                resolved = await view.goTo(target)
            } catch (error) {
                passage = previousPassage
                throw error
            }
            if (!resolved) {
                passage = previousPassage
                return false
            }
            await settle()
            if (!isFixedLayout(resolved.index)) {
                const doc = view.renderer.getContents().find(x => x.index === resolved.index)?.doc
                const element = doc && resolved.anchor?.(doc)
                if (element?.nodeType === 1) {
                    const range = doc.createRange()
                    range.selectNodeContents(element)
                    range.collapse(true)
                    passage = view.getCFI(resolved.index, range)
                } else if (target.startsWith('epubcfi(')) passage = target
            }
            updateStateFromLocation()
            return true
        } catch (error) {
            state.error = messageOf(error)
            return false
        }
    })
}

// Follow an in-book link through the same queue as reader actions.  This keeps
// view.js's direct-link semantics (no collapsed passage override in reflowable
// books) while serializing fixed-layout navigation.
function followLink(href) {
    return enqueue(async () => {
        if (!view || !state.ready) return false
        if (typeof href !== 'string' || !href) return false
        try {
            state.error = null
            const originCfi = passage || state.cfi || view.lastLocation?.cfi || ''
            const previousPassage = passage
            passage = null
            let resolved
            try { resolved = await view.goTo(href) } catch (error) {
                passage = previousPassage
                throw error
            }
            if (!resolved) {
                passage = previousPassage
                return false
            }
            await settle(1)
            updateStateFromLocation()
            view.dispatchEvent(new CustomEvent('trial-link-commit',
                { detail: { origin: originCfi } }))
            return true
        } catch (error) {
            state.error = messageOf(error)
            return false
        }
    })
}

function turn(direction) {
    return enqueue(async () => {
        if (!view || !state.ready) return false
        try {
            state.error = null
            passage = null
            await view[direction]()
            await settle(1)
            updateStateFromLocation()
            return true
        } catch (error) {
            state.error = messageOf(error)
            return false
        }
    })
}

function seek(fraction) {
    return enqueue(async () => {
        if (!view || !state.ready) return false
        const value = Number(fraction)
        if (!Number.isFinite(value)) return false
        try {
            state.error = null
            passage = null
            await view.goToFraction(clamp(value, 0, 1))
            await settle()
            updateStateFromLocation()
            return true
        } catch (error) {
            state.error = messageOf(error)
            return false
        }
    })
}

const api = {
    state() {
        return {
            ready: !!state.ready,
            error: state.error,
            cfi: passage || state.cfi,
            title: state.title,
            toc: state.toc.map(item => ({ label: item.label, href: item.href })),
            fraction: state.fraction,
            menu: state.menu,
            popupOpen: !!notes?.popupOpen,
            ...api.features?.state(),
        }
    },
    open,
    configure,
    go,
    closePopup() { notes?.closePopup() },
    next() { return turn('next') },
    prev() { return turn('prev') },
    seek,
}

window.trial = api

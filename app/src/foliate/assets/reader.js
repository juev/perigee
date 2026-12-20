// Perigee foliate-js trial reader, stage 1.
//
// The Android host serves this file and the pinned vendored modules from
// https://trial.invalid/ together with /book.epub and /fonts/<key>.  It calls
// the plain-JS API on window.trial and reads window.trial.state().
//
// The book DOM is left alone: no chapter rewriting, no footnote moving and no
// script removal.  Book scripts are blocked by index.html's CSP plus the
// sandbox (allow-same-origin, deliberately without allow-scripts) applied to
// the book iframe by the patched vendored paginator.  Network and navigation
// stay inside the host's allow-list and CSP.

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
let notes = null
let settings = { ...DEFAULT_SETTINGS }
let ownerCss = ''
let readerCss = ''
const fallbackStyles = new WeakMap()
let opening = null
let chain = Promise.resolve()
let activeGesture = null
let lastTouchTime = 0
const gestureDocs = new WeakSet()
const fontUrls = new Map()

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

function applyChapterCss(doc) {
    if (!doc?.body) return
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
    if (!view?.renderer) return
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
    settings = s
    ownerCss = s.css
    applyHostColors(s)
    if (!view) return
    const fontUrl = await resolveFontUrl(s.font)
    updateLayout(s, rerender)
    readerCss = await buildSettingsCss(s, fontUrl)
    view.renderer.setStyles(readerCss)
    for (const content of view.renderer.getContents?.() ?? []) {
        if (content?.doc) applyChapterCss(content.doc)
    }
    await settle()
    if (restoreCfi) {
        try { await view.goTo(restoreCfi) } catch (_) { /* position stays if invalid */ }
        await settle(1)
    }
    await notes.refresh()
    updateStateFromLocation()
}

function updateFromLoad(doc) {
    if (!doc) return
    // Inline !important outranks even the reader and owner layers. Keep the
    // book values as fallbacks, without flattening emphasis or changing CFIs.
    for (const el of doc.querySelectorAll('html[style], body[style], body [style]')) {
        for (const prop of ['background-color', 'color', 'font-family']) {
            if (el.style?.getPropertyPriority(prop) === 'important')
                el.style.setProperty(prop, el.style.getPropertyValue(prop))
        }
    }
    attachGestures(doc)
    applyChapterCss(doc)
}

function eventPoint(event) {
    // Coordinates inside the book iframe are relative to the iframe's own
    // (often much wider) viewport. Map them back to the visible reader window
    // so tap zones use the phone/window width, not the expanded columns.
    const current = event.currentTarget
    const doc = current?.nodeType === 9 ? current : (current?.ownerDocument ?? document)
    try {
        if (doc?.defaultView && doc.defaultView !== window) {
            const frame = doc.defaultView.frameElement
            const rect = frame?.getBoundingClientRect?.()
            if (rect) return { x: rect.left + event.clientX, y: rect.top + event.clientY }
        }
    } catch (_) { /* fall back to frame-local coordinates */ }
    return { x: event.clientX, y: event.clientY }
}

function isInteractive(target) {
    return !!(target && typeof target.closest === 'function'
        && target.closest('a[href],button,input,textarea,select,label,summary,[role="button"],[contenteditable="true"]'))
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
        // Real touch swipes are already handled by foliate-js's paginator;
        // pointer-only (synthetic/pen) drags are supplied here.
        if (gesture.pointerType === 'touch' && lastTouchTime
                && performance.now() - lastTouchTime < 400) return
        if (elapsed > 1500) return
        if (Math.abs(dx) >= Math.abs(dy)) {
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
    doc.addEventListener('pointerdown', onPointerDown, options)
    doc.addEventListener('pointerup', onPointerUp, options)
    doc.addEventListener('pointercancel', onPointerCancel, options)
    doc.addEventListener('touchstart', markTouch, options)
    doc.addEventListener('touchmove', markTouch, options)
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
            updateLayout(settings, true)
            if (passage) void enqueue(async () => { await settle(); if (passage) await view.goTo(passage) })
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
                if (typeof href === 'string') {
                    if (view.book?.isExternal?.(href)) event.preventDefault()
                    else passage = null
                }
            })
            view.addEventListener('relocate', event => {
                const detail = event.detail
                if (typeof detail?.cfi === 'string') state.cfi = detail.cfi
                if (typeof detail?.fraction === 'number' && Number.isFinite(detail.fraction)) {
                    state.fraction = clamp(detail.fraction, 0, 1)
                }
            })
            view.addEventListener('load', event => {
                updateFromLoad(event.detail?.doc)
            })
            await view.open('/book.epub')
            // The pinned paginator can receive a resize before the iframe has
            // a body. Its load handler performs the initial layout itself.
            const renderer = view.renderer
            const render = renderer.render.bind(renderer)
            renderer.render = () => {
                if (renderer.getContents()[0]?.doc?.body) render()
            }
            const { installFeatures } = await import('./features.js')
            const { installNotes } = await import('./notes.js')
            notes = installNotes(view, () => settings)
            api.features = installFeatures(view, go)
            // Deny manifest script resources before any section is loaded.
            view.book?.transformTarget?.addEventListener('load', event => {
                if (event.detail?.isScript) event.detail.allow = false
            })
            state.title = textOf(view.book?.metadata?.title)
            state.toc = flattenToc(view.book?.toc)
            const fontUrl = await resolveFontUrl(settings.font)
            updateLayout(settings, true)
            readerCss = await buildSettingsCss(settings, fontUrl)
            view.renderer.setStyles(readerCss)
            let startLocation = target || undefined
            if (startLocation) {
                try {
                    const resolved = view.resolveNavigation(startLocation)
                    if (!resolved || !Number.isInteger(resolved.index)
                            || resolved.index < 0
                            || resolved.index >= view.book.sections.length) {
                        startLocation = undefined
                    }
                } catch (_) {
                    startLocation = undefined
                }
            }
            await view.init({ lastLocation: startLocation, showTextStart: true })
            for (const content of view.renderer.getContents?.() ?? []) {
                if (content?.doc) updateFromLoad(content.doc)
            }
            // A restored CFI may fail to render; fall back to text start.
            await settle()
            updateStateFromLocation()
            if (!state.cfi) {
                await view.goToTextStart()
                await settle()
                for (const content of view.renderer.getContents?.() ?? []) {
                    if (content?.doc) updateFromLoad(content.doc)
                }
                updateStateFromLocation()
            }
            await notes.refresh()
            passage = startLocation || null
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
        try {
            state.error = null
            await applySettings(next, true, savedCfi)
            state.ready = !!view && !state.error
            return true
        } catch (error) {
            state.error = messageOf(error)
            // Keep the previous settings if a font or style could not apply.
            try { await applySettings(previous, true, savedCfi) } catch (_) { /* ignore */ }
            return false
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
            const resolved = await view.goTo(target)
            if (!resolved) return false
            await settle()
            passage = null
            const doc = view.renderer.getContents().find(x => x.index === resolved.index)?.doc
            const element = doc && resolved.anchor?.(doc)
            if (element?.nodeType === 1) {
                const range = doc.createRange()
                range.selectNodeContents(element)
                range.collapse(true)
                passage = view.getCFI(resolved.index, range)
            } else if (target.startsWith('epubcfi(')) passage = target
            updateStateFromLocation()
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

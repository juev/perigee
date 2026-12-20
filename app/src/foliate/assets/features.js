// Perigee foliate-js trial reader, stage 2 features.
//
// installFeatures(view, go) is called by reader.js right after
// await view.open('/book.epub') and before view.init().  It adds search,
// selection quotation, internal-link return history, external-link handoff,
// visible-page speech text and basic accessibility attributes without
// rewriting the book DOM.
//
// External URLs are only recorded after a trusted click gesture and only for
// http:/https: URLs; the view's own external-link event is always cancelled so
// the WebView never opens a URL automatically.  Search runs on detached
// section documents and never touches the rendered book document.

const MAX_RESULTS = 100
const MAX_QUERY = 128
const EXCERPT_CONTEXT = 50
const GESTURE_WINDOW_MS = 1500
const MAX_SEARCH_SECTIONS = 256
const MAX_SEARCH_NODES = 100000
const MAX_SEARCH_CHARS = 2000000
const NOTE_TYPES = new Set(['footnote', 'note', 'endnote', 'rearnote'])
const NOTE_ROLES = new Set(['doc-footnote', 'doc-endnote'])

function normalizeText(value) {
    return typeof value === 'string' ? value.replace(/\s+/g, ' ').trim() : ''
}

function isMarkedNote(el) {
    if (!el || el.nodeType !== 1) return false
    const name = el.localName?.toLowerCase()
    if (!name || ['script', 'style', 'link', 'meta', 'a'].includes(name)) return false
    const type = el.getAttribute?.('epub:type')
        || el.getAttributeNS?.('http://www.idpf.org/2007/ops', 'type')
        || el.getAttribute?.('type')
        || ''
    if (String(type).split(/\s+/).some(token => NOTE_TYPES.has(token))) return true
    const role = el.getAttribute?.('role') || ''
    return String(role).split(/\s+/).some(token => NOTE_ROLES.has(token))
}

function isHiddenOrOverlay(el) {
    for (let node = el; node && node.nodeType === 1; node = node.parentElement) {
        const name = node.localName?.toLowerCase()
        if (name === 'script' || name === 'style' || name === 'noscript') return true
        if (node.hasAttribute?.('data-notes-hidden')
            || node.hasAttribute?.('data-notes-slot')
            || node.hasAttribute?.('data-notes-measure')) return true
    }
    return false
}

function isSearchExcluded(el) {
    for (let node = el; node && node.nodeType === 1; node = node.parentElement) {
        const name = node.localName?.toLowerCase()
        if (name === 'script' || name === 'style' || name === 'noscript') return true
        if (node.hasAttribute?.('data-notes-hidden')
            || node.hasAttribute?.('data-notes-slot')
            || node.hasAttribute?.('data-notes-measure')) return true
        // Footnotes/endnotes are deliberately excluded from search: compact
        // notes are hidden in the body and their visible copy is a temporary
        // overlay outside the authored page/CFI flow.  Returning a CFI into
        // either would be unviewable or temporary, so no hidden note match is
        // surfaced.  Note text stays reachable through citations/popups.
        if (isMarkedNote(node)) return true
    }
    return false
}

function visibleRangeText(range, doc) {
    if (!range || !doc?.body) return ''
    const parts = []
    const walker = doc.createTreeWalker(doc.body, NodeFilter.SHOW_TEXT)
    for (let node = walker.nextNode(); node; node = walker.nextNode()) {
        if (!node.nodeValue) continue
        const parent = node.parentElement
        if (!parent || isHiddenOrOverlay(parent)) continue
        try {
            if (!range.intersectsNode(node)) continue
            const piece = doc.createRange()
            piece.selectNodeContents(node)
            if (range.compareBoundaryPoints(Range.START_TO_START, piece) > 0) {
                piece.setStart(range.startContainer, range.startOffset)
            }
            if (range.compareBoundaryPoints(Range.END_TO_END, piece) < 0) {
                piece.setEnd(range.endContainer, range.endOffset)
            }
            const text = piece.toString()
            if (text) parts.push(text)
        } catch (_) { /* skip nodes outside the range boundary */ }
    }
    return parts.join('')
}

function titleOf(value) {
    if (typeof value === 'string') return value
    if (value && typeof value === 'object') {
        for (const key of Object.keys(value)) {
            if (typeof value[key] === 'string' && value[key]) return value[key]
        }
    }
    return ''
}

function safeExternalUrl(raw) {
    if (typeof raw !== 'string') return null
    const text = raw.trim()
    if (!text) return null
    try {
        const url = new URL(text, location.href)
        if (url.protocol !== 'http:' && url.protocol !== 'https:') return null
        return url.href
    } catch (_) {
        return null
    }
}

export function installFeatures(view, go) {
    const attachedDocs = new WeakSet()
    const history = []
    const state = {
        selection: null,
        external: null,
        results: [],
        searching: false,
    }
    let lastGesture = null
    let searchToken = 0
    let searchFn = null

    function bookTitle() {
        return titleOf(view?.book?.metadata?.title) || 'Book'
    }

    function contents() {
        try {
            return (view?.renderer?.getContents?.() ?? []).filter(content => content?.doc)
        } catch (_) {
            return []
        }
    }

    function applyHostAccessibility() {
        if (!view) return
        if (!view.hasAttribute('role')) view.setAttribute('role', 'region')
        if (!view.hasAttribute('aria-label')) view.setAttribute('aria-label', bookTitle())
    }

    function applyFrameAccessibility(doc) {
        let frame = null
        try { frame = doc?.defaultView?.frameElement ?? null } catch (_) { frame = null }
        if (!frame) return
        const heading = doc.querySelector?.('h1,h2,h3,h4,h5,h6')
        const label = normalizeText(heading?.textContent)
            || normalizeText(doc.title)
            || bookTitle()
        frame.setAttribute('title', label)
        frame.setAttribute('aria-label', label)
    }

    function insideAuthoredBody(node, doc) {
        if (!node || !doc?.body) return false
        const element = node.nodeType === 1 ? node : node.parentElement
        return !!element && (element === doc.body || doc.body.contains(element))
    }

    function selectionFrom(content) {
        const { doc, index } = content
        let selection = null
        try { selection = doc.defaultView?.getSelection?.() ?? doc.getSelection?.() } catch (_) { return null }
        if (!selection || !selection.rangeCount) return null
        let range = null
        try { range = selection.getRangeAt(0) } catch (_) { return null }
        if (!range || range.collapsed) return null
        const raw = range.toString()
        if (!raw) return null
        // Overlay slots/measure nodes are temporary and live outside <body>;
        // hidden compact notes stay in body order but are not visible text.
        // Reject any selection whose text would differ from the authored
        // visible text instead of storing a temporary or leaking quote.
        if (!insideAuthoredBody(range.startContainer, doc)
            || !insideAuthoredBody(range.endContainer, doc)) return null
        const visible = visibleRangeText(range, doc)
        if (!visible || visible !== raw) return null
        const startRange = range.cloneRange()
        startRange.collapse(true)
        const endRange = range.cloneRange()
        endRange.collapse(false)
        let start, end
        try {
            start = view.getCFI(index, startRange)
            end = view.getCFI(index, endRange)
        } catch (_) {
            return null
        }
        if (typeof start !== 'string' || typeof end !== 'string') return null
        return { start, end, text: visible }
    }

    function readSelection() {
        for (const content of contents()) {
            const selection = selectionFrom(content)
            if (selection) return selection
        }
        return null
    }

    function refreshSelection() {
        state.selection = readSelection()
        return state.selection
    }

    function clearSelection() {
        for (const content of contents()) {
            try { content.doc.defaultView?.getSelection?.()?.removeAllRanges?.() } catch (_) { /* ignore */ }
            try { content.doc.getSelection?.()?.removeAllRanges?.() } catch (_) { /* ignore */ }
        }
        state.selection = null
        return null
    }

    function onExternalLink(event) {
        // Never let foliate's view open an external URL by itself.
        event.preventDefault?.()
        const detail = event.detail
        const anchor = detail?.a
        const gesture = lastGesture
        lastGesture = null
        const explicit = !!anchor && !!gesture && gesture.anchor === anchor
            && performance.now() - gesture.time <= GESTURE_WINDOW_MS
        if (!explicit) return
        state.external = safeExternalUrl(detail?.href_)
    }

    function onLink(event) {
        const href = event.detail?.href
        if (typeof href !== 'string' || !href) return
        if (view.book?.isExternal?.(href)) return
        try {
            if (!view.resolveNavigation(href)) return
        } catch (_) {
            return
        }
        const current = view.lastLocation?.cfi
        if (typeof current !== 'string' || !current.startsWith('epubcfi(')) return
        if (history[history.length - 1] === current) return
        history.push(current)
    }

    function attachDoc(doc) {
        if (!doc) return
        applyFrameAccessibility(doc)
        if (attachedDocs.has(doc)) return
        attachedDocs.add(doc)
        try { doc.addEventListener('selectionchange', refreshSelection) } catch (_) { /* ignore */ }
        doc.addEventListener('click', event => {
            if (!event.isTrusted) return
            const anchor = event.target?.closest?.('a[href]')
            if (anchor) lastGesture = { anchor, time: performance.now() }
        }, true)
    }

    function attachExistingContents() {
        for (const content of contents()) attachDoc(content.doc)
    }

    view.addEventListener('external-link', onExternalLink)
    view.addEventListener('link', onLink)
    view.addEventListener('load', event => {
        attachDoc(event.detail?.doc)
        applyHostAccessibility()
        refreshSelection()
    })
    applyHostAccessibility()
    attachExistingContents()

    async function loadSearch() {
        if (searchFn) return searchFn
        const module = await import(new URL('./search.js', import.meta.url).href)
        searchFn = module.search
        return searchFn
    }

    function textNodesOf(doc) {
        const nodes = []
        if (!doc?.body) return nodes
        const walker = doc.createTreeWalker(doc.body, NodeFilter.SHOW_TEXT, {
            acceptNode(node) {
                const parent = node.parentElement
                if (!parent) return NodeFilter.FILTER_REJECT
                if (isSearchExcluded(parent)) return NodeFilter.FILTER_REJECT
                return NodeFilter.FILTER_ACCEPT
            },
        })
        for (let node = walker.nextNode(); node; node = walker.nextNode()) nodes.push(node)
        return nodes
    }

    function excerptAround(text, start, end) {
        const collapse = value => value.replace(/\s+/g, ' ')
        const from = Math.max(0, start - EXCERPT_CONTEXT)
        const to = Math.min(text.length, end + EXCERPT_CONTEXT)
        const pre = collapse(text.slice(from, start)).trimStart()
        const match = text.slice(start, end)
        const post = collapse(text.slice(end, to)).trimEnd()
        return `${from > 0 ? '…' : ''}${pre}${match}${post}${to < text.length ? '…' : ''}`
    }

    function searchSection(search, doc, index, query, limit, budget) {
        if (budget.nodes <= 0 || budget.chars <= 0) return []
        const nodes = textNodesOf(doc)
        if (!nodes.length) return []
        const entries = []
        let total = 0
        for (const node of nodes) {
            if (budget.nodes <= 0 || budget.chars <= 0) break
            budget.nodes -= 1
            const raw = node.nodeValue ?? ''
            const value = raw.length > budget.chars ? raw.slice(0, budget.chars) : raw
            budget.chars -= value.length
            entries.push({ node, start: total, text: value })
            total += value.length
            if (value.length < raw.length) break
        }
        if (!entries.length) return []
        const strings = entries.map(entry => entry.text)
        const text = strings.join('')
        if (!text) return []
        const locales = doc.documentElement?.getAttribute('lang')
            || doc.body?.getAttribute('lang')
            || view.language?.canonical
            || 'en'
        const found = []
        for (const { range: offset } of search(strings, query, {
            locales,
            granularity: 'grapheme',
            sensitivity: 'base',
        })) {
            if (found.length >= limit) break
            const range = doc.createRange()
            try {
                range.setStart(entries[offset.startIndex].node, offset.startOffset)
                range.setEnd(entries[offset.endIndex].node, offset.endOffset)
            } catch (_) {
                continue
            }
            let cfi
            try { cfi = view.getCFI(index, range) } catch (_) { continue }
            if (typeof cfi !== 'string') continue
            const start = entries[offset.startIndex].start + offset.startOffset
            const end = entries[offset.endIndex].start + offset.endOffset
            found.push({
                cfi,
                text: excerptAround(text, start, end),
            })
        }
        return found
    }

    async function search(rawQuery) {
        const token = ++searchToken
        const query = typeof rawQuery === 'string'
            ? rawQuery.trim().slice(0, MAX_QUERY)
            : ''
        state.results = []
        if (!query) {
            state.searching = false
            return []
        }
        state.searching = true
        const found = []
        try {
            const matcher = await loadSearch()
            if (token !== searchToken) return []
            const sections = view.book?.sections ?? []
            const seenSections = new Set()
            const budget = {
                sections: MAX_SEARCH_SECTIONS,
                nodes: MAX_SEARCH_NODES,
                chars: MAX_SEARCH_CHARS,
            }
            for (let index = 0; index < sections.length && found.length < MAX_RESULTS; index++) {
                if (token !== searchToken) return []
                if (budget.sections <= 0 || budget.nodes <= 0 || budget.chars <= 0) break
                const section = sections[index]
                if (typeof section?.createDocument !== 'function') continue
                const sectionKey = typeof section?.id === 'string' && section.id
                    ? section.id
                    : null
                if (sectionKey) {
                    if (seenSections.has(sectionKey)) continue
                    seenSections.add(sectionKey)
                }
                budget.sections -= 1
                let doc = null
                try { doc = await section.createDocument() } catch (_) { continue }
                if (token !== searchToken) return []
                if (!doc?.body) continue
                found.push(...searchSection(
                    matcher, doc, index, query, MAX_RESULTS - found.length, budget
                ))
                await new Promise(resolve => setTimeout(resolve, 0))
            }
            if (token !== searchToken) return []
            state.results = found
            state.searching = false
            return state.results.map(item => ({ ...item }))
        } catch (error) {
            if (token === searchToken) {
                state.results = []
                state.searching = false
            }
            console.warn(error)
            return []
        }
    }

    async function back() {
        if (!history.length) return false
        const target = history.pop()
        let ok = false
        try { ok = await go(target) } catch (_) { ok = false }
        if (!ok) {
            history.push(target)
            return false
        }
        clearSelection()
        return true
    }

    function clearExternal() {
        state.external = null
        return null
    }

    function speechText() {
        const range = view?.lastLocation?.range
        if (!range) return ''
        try {
            const node = range.startContainer
            const doc = node?.nodeType === 9 ? node : node?.ownerDocument
                ?? range.commonAncestorContainer?.ownerDocument
            // The paginator's range can span hidden sibling notes in DOM
            // order even though they are off-screen; read only authored,
            // non-hidden body text.
            return normalizeText(visibleRangeText(range, doc))
        } catch (_) {
            return ''
        }
    }

    function snapshot() {
        refreshSelection()
        return {
            selection: state.selection ? { ...state.selection } : null,
            canGoBack: history.length > 0,
            external: state.external,
            results: state.results.map(item => ({ ...item })),
            searching: state.searching,
        }
    }

    return {
        state: snapshot,
        search,
        back,
        clearSelection,
        clearExternal,
        speechText,
    }
}

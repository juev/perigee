// Perigee foliate-js trial reader, stage 2 footnotes.
//
// installNotes(view, getSettings) is called once right after view.open() and
// before view.init().  getSettings() returns the current reader settings;
// settings.footnotes true means compact notes at the bottom of the citing
// page, false means a popup on tapping a note reference.
//
// The book DOM is not rewritten: no note is moved, cloned into or extracted
// from the chapter flow, and no page wrappers are created.  Original note
// elements keep their place and children; compact notes are hidden with one
// attribute and cloned into an absolutely positioned overlay outside <body>.
// The overlay lives in the document's horizontal page strip, aligned with the
// citing leaf.  Space is reserved by reducing the multicol content box with
// root padding-bottom, so the existing paginator lays the text out again.
// That reservation is document-wide (the largest note stack on any leaf);
// it is not a per-leaf height, which CSS multicol without DOM restructuring
// cannot express.  A note taller than the usable text leaf, or a stack that
// cannot share a leaf with a few main-text lines, stays in the authored end
// matter and its reference keeps the ordinary link behaviour.
//
// No script from the book is executed or copied.  Cloned note markup strips
// scripts, styles, frames, objects and links' ids before insertion.

const MARKED_TYPES = new Set(['footnote', 'note', 'endnote', 'rearnote'])
const MARKED_ROLES = new Set(['doc-footnote', 'doc-endnote'])

// Legacy EPUB footnotes are unmarked short paragraphs (or a wrapper around
// one paragraph) that are targeted by an explicit noteref and carry a backlink
// to that reference's own id.  They are recognized only after both sides are
// verified.  Original legacy elements are never hidden: they stay visible in
// the authored end matter (so search and ordinary navigation remain safe) and
// a compact clone repeats the text next to its citation.
const LEGACY_NOTE_TAGS = new Set(['p', 'li', 'div', 'blockquote', 'section', 'aside'])
const LEGACY_WRAPPER_TAGS = new Set(['div', 'blockquote', 'section', 'aside'])
const LEGACY_NOTE_MAX_TEXT = 1000
const LEGACY_BLOCK_TAGS = new Set([
    'address', 'article', 'aside', 'blockquote', 'div', 'dl', 'fieldset',
    'figure', 'footer', 'form', 'h1', 'h2', 'h3', 'h4', 'h5', 'h6', 'header',
    'hr', 'li', 'main', 'nav', 'ol', 'p', 'pre', 'section', 'table', 'ul',
])

// Bounded section indexing: each unique section document is parsed at most
// once per install, up to a fixed number of sections and cumulative element
// work budget.  Sections beyond either bound are left unindexed and keep the
// ordinary authored link behaviour.  Parsed section documents are never
// retained after their note metadata is extracted.
const MAX_INDEX_SECTIONS = 256
const MAX_INDEX_WORK = 200000

function nextFrame() {
    return new Promise(resolve => requestAnimationFrame(() => resolve()))
}

function escapeCssValue(value) {
    return typeof value === 'string' ? value.replace(/[{};]/g, '') : ''
}

function createBudget(limit) {
    let used = 0
    const max = Math.max(0, Number(limit) || 0)
    return {
        spend(amount = 1) {
            const cost = Math.max(0, Number(amount) || 0)
            if (used + cost > max) {
                used = max + 1
                return false
            }
            used += cost
            return true
        },
        get exhausted() {
            return used > max
        },
    }
}

function epubTypeValue(el) {
    if (!el?.getAttribute) return ''
    const direct = el.getAttribute('epub:type')
    if (direct) return direct
    return el.getAttributeNS?.('http://www.idpf.org/2007/ops', 'type') || ''
}

function isMarkedNote(el) {
    if (!el || el.nodeType !== 1) return false
    const name = el.localName?.toLowerCase()
    if (!name || ['script', 'style', 'link', 'meta', 'a'].includes(name)) return false
    const type = epubTypeValue(el)
    if (String(type).split(/\s+/).some(token => MARKED_TYPES.has(token))) return true
    const role = el.getAttribute('role') || ''
    return String(role).split(/\s+/).some(token => MARKED_ROLES.has(token))
}

function isExplicitNoteref(el) {
    if (!el || el.nodeType !== 1 || el.localName?.toLowerCase() !== 'a') return false
    const type = epubTypeValue(el)
    if (String(type).split(/\s+/).some(token => token === 'noteref')) return true
    const role = el.getAttribute('role') || ''
    return String(role).split(/\s+/).some(token => token === 'doc-noteref')
}

function singleParagraphChild(el, budget) {
    let paragraph = null
    const children = el.childNodes
    for (let i = 0; i < children.length; i++) {
        if (!budget.spend(1)) return null
        const node = children[i]
        if (node.nodeType === 1) {
            if (paragraph) return null
            if (node.localName?.toLowerCase() !== 'p') return null
            paragraph = node
        } else if (node.nodeType === 3) {
            if (String(node.nodeValue || '').trim()) return null
        } else if (node.nodeType !== 8) {
            return null
        }
    }
    return paragraph
}

function appendLegacyText(state, raw) {
    if (!raw) return true
    let collapsed = String(raw).replace(/\s+/g, ' ')
    if (!state.text) collapsed = collapsed.replace(/^ /, '')
    else if (state.text.endsWith(' ') && collapsed.startsWith(' ')) {
        collapsed = collapsed.slice(1)
    }
    state.text += collapsed
    return state.text.length <= LEGACY_NOTE_MAX_TEXT + 1
}

// Validate and snapshot one legacy candidate with a single bounded traversal.
// Work is charged before each node, text chunk and serialization; any overrun
// leaves the element as ordinary authored prose.
function scanLegacyCandidate(el, id, sourceIndex, resolveFrom, budget) {
    if (!el || el.nodeType !== 1) return null
    const name = el.localName?.toLowerCase()
    if (!name || !LEGACY_NOTE_TAGS.has(name)) return null
    if (isMarkedNote(el)) return null
    let ancestor = el.parentElement
    while (ancestor && ancestor.nodeType === 1) {
        if (!budget.spend(1)) return null
        if (isMarkedNote(ancestor)) return null
        ancestor = ancestor.parentElement
    }
    let root = el
    if (LEGACY_WRAPPER_TAGS.has(name)) {
        root = singleParagraphChild(el, budget)
        if (!root) return null
    } else if (name === 'li') {
        const paragraph = singleParagraphChild(el, budget)
        if (paragraph) root = paragraph
    }
    const state = {
        text: '',
        reverseKeys: new Set(),
        nodeCount: 0,
    }
    const stack = [root]
    while (stack.length) {
        if (!budget.spend(1)) return null
        const node = stack.pop()
        state.nodeCount++
        if (node.nodeType === 1) {
            if (isMarkedNote(node)) return null
            const local = node.localName?.toLowerCase() || ''
            if (node !== root && LEGACY_BLOCK_TAGS.has(local)) return null
            if (local === 'a') {
                const href = node.getAttribute('href')
                if (typeof href === 'string' && href) {
                    const raw = resolveFrom(href)
                    if (raw) state.reverseKeys.add(`${raw.index}#${raw.id}`)
                }
                if (isExplicitNoteref(node)) return null
            }
            const children = node.childNodes
            for (let i = children.length - 1; i >= 0; i--) stack.push(children[i])
        } else if (node.nodeType === 3) {
            const raw = node.nodeValue || ''
            if (raw) {
                if (!budget.spend(raw.length)) return null
                if (!appendLegacyText(state, raw)) return null
            }
        } else if (node.nodeType !== 8) {
            return null
        }
    }
    state.text = state.text.trim()
    if (!state.text || state.text.length > LEGACY_NOTE_MAX_TEXT) return null
    if (!state.reverseKeys.size) return null
    const htmlCost = Math.max(1,
        state.nodeCount * 4 + state.text.length + state.reverseKeys.size + 8)
    if (!budget.spend(htmlCost)) return null
    let html = ''
    try {
        const clone = el.cloneNode(true)
        stripClone(clone, el.ownerDocument)
        html = new XMLSerializer().serializeToString(clone)
    } catch (_) {
        html = ''
    }
    return {
        id,
        sourceIndex,
        text: state.text,
        html,
        reverseKeys: state.reverseKeys,
    }
}

function markedCandidates(doc) {
    try {
        return Array.from(doc.querySelectorAll('[epub\\:type], [role], aside, section'))
    } catch (_) {
        return Array.from(doc.querySelectorAll('aside, section, div, p, li'))
    }
}

function noteElements(doc) {
    const out = new Map()
    for (const el of markedCandidates(doc)) {
        if (!isMarkedNote(el)) continue
        const id = el.getAttribute('id')
        if (id) out.set(id, el)
    }
    return out
}

function stripClone(el, doc) {
    if (!el) return
    if (el.nodeType === 1) {
        for (const bad of Array.from(el.querySelectorAll('script,style,link,iframe,object,embed,meta'))) {
            bad.remove()
        }
        if (el.matches('script,style,link,iframe,object,embed,meta')) {
            el.remove()
            return
        }
        el.removeAttribute?.('id')
        el.removeAttribute?.('data-notes-hidden')
        el.removeAttribute?.('data-notes-note')
        el.removeAttribute?.('data-notes-slot')
        for (const child of Array.from(el.querySelectorAll('[id]'))) child.removeAttribute('id')
        for (const child of Array.from(el.querySelectorAll('[data-notes-hidden],[data-notes-note],[data-notes-slot]'))) {
            child.removeAttribute('data-notes-hidden')
            child.removeAttribute('data-notes-note')
            child.removeAttribute('data-notes-slot')
        }
    }
    // Keep the clone self-contained: no relative resources from another file.
    for (const img of Array.from(el.querySelectorAll?.('img') ?? [])) {
        img.removeAttribute('src')
        img.removeAttribute('srcset')
    }
}

function liveNoteId(doc, id) {
    if (!doc || !id) return null
    let el = null
    try { el = doc.getElementById(id) } catch (_) { el = null }
    if (!el) return null
    let node = el
    while (node && node.nodeType === 1) {
        if (isMarkedNote(node)) {
            const rootId = node.getAttribute('id')
            if (rootId) return rootId
        }
        node = node.parentElement
    }
    return null
}

function indexedNoteId(index, targetIndex, id) {
    const data = index?.sections?.get(targetIndex)
    if (!data) return null
    const root = data.idToNote.get(id)
    if (root && data.notes.has(root)) return root
    return data.notes.has(id) ? id : null
}

function legacyCitationVerified(index, fromIndex, explicit, refId, targetIndex, noteId) {
    if (!explicit || !refId) return false
    return index?.legacyCitations?.get(`${fromIndex}#${refId}`)
        === `${targetIndex}#${noteId}`
}

function indexedCitationId(index, targetIndex, id, explicit = false, fromIndex = -1, refId = '') {
    const noteId = indexedNoteId(index, targetIndex, id)
    if (!noteId) return null
    const record = index?.sections?.get(targetIndex)?.notes?.get(noteId)
    if (record?.legacy
        && !legacyCitationVerified(index, fromIndex, explicit, refId, targetIndex, noteId)) {
        return null
    }
    return noteId
}

function liveCitationId(doc, curIndex, id, explicit, refId, index) {
    const marked = liveNoteId(doc, id)
    if (marked) return marked
    const noteId = indexedNoteId(index, curIndex, id)
    if (!noteId) return null
    const record = index?.sections?.get(curIndex)?.notes?.get(noteId)
    if (!record?.legacy) return noteId
    return legacyCitationVerified(index, curIndex, explicit, refId, curIndex, noteId)
        ? noteId
        : null
}

function noteDataFromDocument(doc, sourceIndex) {
    const notes = new Map()
    let candidates = []
    try { candidates = markedCandidates(doc) } catch (_) { candidates = [] }
    for (const el of candidates) {
        if (!isMarkedNote(el)) continue
        const id = el.getAttribute('id')
        if (!id || notes.has(id)) continue
        let html = ''
        try {
            const clone = el.cloneNode(true)
            stripClone(clone, doc)
            html = new XMLSerializer().serializeToString(clone)
        } catch (_) {
            html = ''
        }
        notes.set(id, {
            id,
            sourceIndex,
            text: el.textContent || '',
            html,
        })
    }
    const idToNote = new Map()
    let ids = []
    try { ids = Array.from(doc.querySelectorAll('[id]')) } catch (_) { ids = [] }
    for (const el of ids) {
        const id = el.getAttribute('id')
        if (!id || idToNote.has(id)) continue
        let node = el
        while (node && node.nodeType === 1) {
            if (isMarkedNote(node)) {
                const rootId = node.getAttribute('id')
                if (rootId && notes.has(rootId)) {
                    idToNote.set(id, rootId)
                    break
                }
            }
            node = node.parentElement
        }
    }
    return { notes, idToNote }
}

function collectLegacyCandidates(doc, sourceIndex, idToNote, resolveFrom, budget, scanCost) {
    const out = new Map()
    if (!budget.spend(scanCost)) return out
    const ids = doc.querySelectorAll('[id]')
    const unique = new Map()
    for (const el of ids) {
        const id = el.getAttribute('id')
        unique.set(id, unique.has(id) ? null : el)
    }
    for (const el of ids) {
        if (budget.exhausted) break
        const id = el.getAttribute('id')
        if (!id || unique.get(id) !== el || idToNote.has(id)) continue
        if (isExplicitNoteref(el)) {
            out.set(id, { reference: true })
            continue
        }
        const candidate = scanLegacyCandidate(el, id, sourceIndex, resolveFrom, budget)
        if (candidate) out.set(id, candidate)
    }
    return out
}

function parseStoredNote(doc, html) {
    if (!html) return null
    try {
        const parsed = new DOMParser().parseFromString(
            `<div xmlns="http://www.w3.org/1999/xhtml" `
            + `xmlns:epub="http://www.idpf.org/2007/ops">${html}</div>`,
            'application/xhtml+xml',
        )
        if (parsed.querySelector('parsererror')) return null
        const root = parsed.documentElement?.firstElementChild
        if (!root) return null
        return doc.importNode(root, true)
    } catch (_) {
        return null
    }
}

function relativePath(fromFile, toPath) {
    const fromDirs = String(fromFile).split('/').slice(0, -1)
    const toParts = String(toPath).split('/')
    const toDirs = toParts.slice(0, -1)
    const toName = toParts[toParts.length - 1] || ''
    let common = 0
    while (common < fromDirs.length && common < toDirs.length
            && fromDirs[common] === toDirs[common]) {
        common++
    }
    const parts = []
    for (let i = common; i < fromDirs.length; i++) parts.push('..')
    for (let i = common; i < toDirs.length; i++) parts.push(toDirs[i])
    if (toName) parts.push(toName)
    return parts.join('/')
}

export function installNotes(view, getSettings) {
    const book = view.book
    let currentIndex = -1
    let currentDocRef = null
    let cachedIndex = null
    let indexPromise = null
    let chain = Promise.resolve()
    let scheduled = 0
    let attachedDocs = new WeakSet()
    let compactShown = new Map()
    let fallbackByFrom = new Map()
    let fallbackByKey = new Map()
    let lastObservedDoc = null
    let popup = null
    let popupOpen = false
    let lastPopupFocus = null
    let popupKeyHandler = null

    const settings = () => {
        const value = getSettings?.() ?? {}
        return {
            ...value,
            footnotes: value.footnotes !== false,
        }
    }
    const compactMode = () => settings().footnotes

    function keyHasFallback(key, excludeFrom = null) {
        const set = fallbackByKey.get(key)
        if (!set) return false
        for (const from of set) {
            if (from !== excludeFrom) return true
        }
        return false
    }

    function updateSectionFallbacks(fromIndex, keys) {
        const previous = fallbackByFrom.get(fromIndex)
        if (previous) {
            for (const key of previous) {
                const set = fallbackByKey.get(key)
                if (!set) continue
                set.delete(fromIndex)
                if (!set.size) fallbackByKey.delete(key)
            }
        }
        if (keys && keys.size) {
            fallbackByFrom.set(fromIndex, new Set(keys))
            for (const key of keys) {
                let set = fallbackByKey.get(key)
                if (!set) fallbackByKey.set(key, set = new Set())
                set.add(fromIndex)
            }
        } else {
            fallbackByFrom.delete(fromIndex)
        }
    }

    function currentContent() {
        try {
            return view.renderer?.getContents?.()[0] ?? null
        } catch (_) {
            return null
        }
    }

    function currentDoc() {
        return currentContent()?.doc ?? null
    }

    function resolveLink(fromIndex, href) {
        if (typeof href !== 'string' || !href) return null
        const section = book?.sections?.[fromIndex]
        let resolved = href
        try {
            if (section?.resolveHref) resolved = section.resolveHref(href)
        } catch (_) {
            resolved = href
        }
        if (typeof resolved !== 'string' || !resolved) return null
        if (book?.isExternal?.(resolved)) return null
        let index = null
        let id = ''
        const hash = resolved.indexOf('#')
        if (hash >= 0) {
            try { id = decodeURIComponent(resolved.slice(hash + 1)) } catch (_) { id = resolved.slice(hash + 1) }
        }
        try {
            const target = book?.resolveHref?.(resolved)
            if (target && Number.isInteger(target.index)) index = target.index
        } catch (_) { /* fall through */ }
        if (index == null && href.startsWith('#')) {
            index = fromIndex
            try { id = decodeURIComponent(href.slice(1)) } catch (_) { id = href.slice(1) }
        }
        if (index == null || index < 0 || !id) return null
        return { index, id }
    }

    async function buildIndex() {
        const bookSections = book?.sections ?? []
        const sections = new Map()
        const citationsByKey = new Map()
        const legacyCitations = new Map()
        const indexRef = { sections, legacyCitations }
        const legacyLookupBySection = new Map()
        const explicitNoterefs = []
        const budget = createBudget(MAX_INDEX_WORK)
        const legacyBudget = createBudget(MAX_INDEX_WORK)
        const seen = new Set()
        let attempted = 0
        for (let i = 0; i < bookSections.length && attempted < MAX_INDEX_SECTIONS; i++) {
            const section = bookSections[i]
            if (!section || typeof section.createDocument !== 'function') continue
            // Foliate uses the resource href as section.id, even on repeated spine entries.
            if (section.id && seen.has(section.id)) continue
            if (section.id) seen.add(section.id)
            attempted++
            let doc = null
            try {
                doc = await section.createDocument()
            } catch (_) {
                doc = null
            }
            if (!doc) {
                if (!budget.spend(1)) break
                continue
            }
            let elements = 0
            try {
                const all = doc.getElementsByTagName?.('*')
                elements = typeof all?.length === 'number' ? all.length : 0
            } catch (_) {
                elements = 0
            }
            const cost = Math.max(1, elements + 1)
            if (!budget.spend(cost)) break
            const scanCost = Math.max(1, elements)
            let notes = new Map()
            let idToNote = new Map()
            try {
                const data = noteDataFromDocument(doc, i)
                notes = data.notes
                idToNote = data.idToNote
            } catch (_) {
                notes = new Map()
                idToNote = new Map()
            }
            const anchors = []
            let anchorList = []
            try { anchorList = Array.from(doc.querySelectorAll('a[href]')) } catch (_) { anchorList = [] }
            try {
                for (const a of anchorList) {
                    const href = a.getAttribute('href')
                    if (typeof href !== 'string' || !href) continue
                    const explicit = isExplicitNoteref(a)
                    const refId = a.getAttribute('id') || ''
                    anchors.push({ href, explicit, refId })
                    if (!explicit || !refId) continue
                    const raw = resolveLink(i, href)
                    if (!raw) continue
                    explicitNoterefs.push({
                        from: i,
                        refId,
                        targetIndex: raw.index,
                        targetId: raw.id,
                    })
                }
            } catch (_) { /* no anchors from this section */ }
            // Optional inference must not starve the marked-note index.
            try {
                legacyLookupBySection.set(i, collectLegacyCandidates(
                    doc, i, idToNote, href => resolveLink(i, href), legacyBudget, scanCost,
                ))
            } catch (_) { /* keep authored navigation */ }
            sections.set(i, { notes, idToNote, anchors })
            // Drop the detached section document: only metadata strings above
            // remain in the index.
            doc = null
        }
        // A legacy target is accepted only for an explicit noteref with its
        // own id matched by that target's own backlink.  Other explicit links
        // to the same target keep ordinary navigation.
        for (const ref of explicitNoterefs) {
            if (!ref.refId) continue
            if (ref.targetId === ref.refId) continue
            const target = sections.get(ref.targetIndex)
            if (!target) continue
            const existing = indexedNoteId(indexRef, ref.targetIndex, ref.targetId)
            if (existing) {
                const record = target.notes.get(existing)
                if (!record?.legacy) continue
            }
            const candidate = legacyLookupBySection.get(ref.targetIndex)?.get(ref.targetId)
            if (!candidate?.reverseKeys) continue
            if (!legacyLookupBySection.get(ref.from)?.get(ref.refId)?.reference) continue
            const refKey = `${ref.from}#${ref.refId}`
            if (!candidate.reverseKeys.has(refKey)) continue
            const targetKey = `${ref.targetIndex}#${candidate.id}`
            legacyCitations.set(refKey, targetKey)
            if (!target.notes.has(candidate.id)) {
                target.notes.set(candidate.id, {
                    id: candidate.id,
                    sourceIndex: ref.targetIndex,
                    text: candidate.text,
                    html: candidate.html,
                    legacy: true,
                })
            }
            if (!target.idToNote.has(candidate.id)) {
                target.idToNote.set(candidate.id, candidate.id)
            }
        }
        for (const [from, data] of sections) {
            for (const anchor of data.anchors) {
                const raw = resolveLink(from, anchor.href)
                if (!raw) continue
                const noteId = indexedNoteId(indexRef, raw.index, raw.id)
                if (!noteId) continue
                const record = sections.get(raw.index)?.notes.get(noteId)
                if (record?.legacy) {
                    if (!anchor.explicit || !anchor.refId) continue
                    if (legacyCitations.get(`${from}#${anchor.refId}`)
                        !== `${raw.index}#${noteId}`) continue
                }
                const key = `${raw.index}#${noteId}`
                const item = {
                    from,
                    targetIndex: raw.index,
                    targetId: noteId,
                    key,
                }
                if (!citationsByKey.has(key)) citationsByKey.set(key, [])
                citationsByKey.get(key).push(item)
            }
        }
        return { sections, citationsByKey, legacyCitations }
    }

    function getIndex() {
        if (!indexPromise) {
            indexPromise = buildIndex().then(index => {
                cachedIndex = index
                return index
            }).catch(() => {
                indexPromise = null
                return null
            })
        }
        return indexPromise
    }

    function readerCss(doc) {
        if (!doc?.head) return ''
        const styles = Array.from(doc.head.children)
            .filter(el => el.localName === 'style'
                && !el.hasAttribute('data-trial-owner')
                && !el.hasAttribute('data-notes-style'))
        const nonEmpty = styles.filter(el => (el.textContent || '').trim())
        const reader = nonEmpty.find(el => el.textContent.includes('@layer owner, trial'))
            || nonEmpty[nonEmpty.length - 1]
        return reader?.textContent ?? ''
    }

    function captureAnchor(doc) {
        const range = view.lastLocation?.range
        if (!range?.startContainer || range.startContainer.ownerDocument !== doc) return null
        try {
            const copy = doc.createRange()
            copy.setStart(range.startContainer, range.startOffset)
            copy.setEnd(range.endContainer, range.endOffset)
            return copy
        } catch (_) {
            return null
        }
    }

    async function restoreAnchor(range) {
        if (!range) return
        try {
            await view.renderer?.scrollToAnchor?.(range)
        } catch (_) { /* the passage stays where the layout left it */ }
    }

    async function waitLayout(doc, frames = 3) {
        await nextFrame()
        await nextFrame()
        if (doc?.fonts?.ready) {
            try { await doc.fonts.ready } catch (_) { /* ignore */ }
        }
        for (let i = 0; i < frames; i++) await nextFrame()
    }

    async function relayout(doc) {
        if (!doc?.body || currentDoc() !== doc) return
        const css = readerCss(doc)
        if (typeof view.renderer?.setStyles === 'function') view.renderer.setStyles(css)
        await waitLayout(doc)
    }

    function setReserve(doc, px) {
        const root = doc?.documentElement
        if (!root) return false
        const current = parseFloat(root.style.paddingBottom || '0') || 0
        if (Math.abs(current - px) < 0.5) return false
        if (px <= 0.5) root.style.removeProperty('padding-bottom')
        else root.style.setProperty('padding-bottom', `${px}px`, 'important')
        return true
    }

    function metricsFor(doc) {
        const win = doc.defaultView
        const sample = doc.querySelector('body p') || doc.body || doc.documentElement
        const ps = win.getComputedStyle(sample)
        const bodyS = win.getComputedStyle(doc.body)
        const rootS = win.getComputedStyle(doc.documentElement)
        const fontSize = parseFloat(ps.fontSize) || 16
        const lineHeight = parseFloat(ps.lineHeight) || fontSize * 1.2
        const H = doc.documentElement.clientHeight || win.innerHeight || 0
        let colWidth = parseFloat(rootS.columnWidth)
        if (!Number.isFinite(colWidth) || colWidth <= 0) {
            colWidth = doc.documentElement.clientWidth || win.innerWidth
        }
        const gap = parseFloat(rootS.columnGap) || 0
        const padLeft = parseFloat(rootS.paddingLeft) || 0
        const bodyBg = bodyS.backgroundColor
        const rootBg = rootS.backgroundColor
        const bg = bodyBg && bodyBg !== 'rgba(0, 0, 0, 0)' ? bodyBg
            : (rootBg && rootBg !== 'rgba(0, 0, 0, 0)' ? rootBg : (settings().bg || '#ffffff'))
        const fg = ps.color || bodyS.color || settings().fg || '#222222'
        const fontFamily = ps.fontFamily || bodyS.fontFamily || 'serif'
        const align = ps.textAlign || 'left'
        const hyphens = ps.hyphens || 'auto'
        const noteSize = fontSize * 0.8
        const noteLineHeight = lineHeight * 0.8
        const gapAbove = Math.max(6, lineHeight * 0.4)
        const gapBetween = 4
        const minTextHeight = Math.max(lineHeight * 2.5, 48)
        const maxNoteStack = Math.max(0, H - minTextHeight - gapAbove)
        return {
            H, colWidth, gap, padLeft, fontSize, lineHeight,
            bg, fg, fontFamily, align, hyphens,
            noteSize, noteLineHeight, gapAbove, gapBetween,
            minTextHeight, maxNoteStack,
            step: colWidth + gap,
        }
    }

    function ensureStyle(doc, m) {
        if (!doc?.head) return
        let style = doc.head.querySelector('style[data-notes-style]')
        if (!style) {
            style = doc.createElement('style')
            style.setAttribute('data-notes-style', '')
            doc.head.append(style)
        }
        const fontFamily = escapeCssValue(m.fontFamily)
        const fg = escapeCssValue(m.fg)
        const bg = escapeCssValue(m.bg)
        style.textContent = `
[data-notes-hidden]{position:absolute!important;left:-100000px!important;top:0!important;width:1px!important;height:1px!important;margin:0!important;padding:0!important;border:0!important;overflow:hidden!important;visibility:hidden!important;pointer-events:none!important;clip-path:inset(50%)!important;display:block!important}
[data-notes-slot]{position:absolute!important;box-sizing:border-box!important;margin:0!important;padding:0!important;z-index:20!important;display:flex!important;flex-direction:column!important;gap:${m.gapBetween}px!important;pointer-events:auto!important;overflow:visible!important;background:${bg}!important;color:${fg}!important}
[data-notes-note]{box-sizing:border-box!important;margin:0!important;padding:0.35em 0 0 0!important;border-top:1px solid ${fg}!important;font-family:${fontFamily}!important;font-size:${m.noteSize}px!important;line-height:${m.noteLineHeight}px!important;color:${fg}!important;background:${bg}!important;text-align:${escapeCssValue(m.align)}!important;overflow-wrap:break-word!important}
[data-notes-note] *{font-family:inherit!important;font-size:${m.noteSize}px!important;line-height:${m.noteLineHeight}px!important;color:inherit!important;background-color:transparent!important;text-align:inherit!important;hyphens:${escapeCssValue(m.hyphens)}!important}
[data-notes-note] p{margin:0 0 0.35em!important;text-indent:0!important;padding:0!important}
[data-notes-note] p:last-child{margin-bottom:0!important}
[data-notes-note] a{color:inherit!important;text-decoration:underline!important}
[data-notes-measure]{position:fixed!important;left:-100000px!important;top:0!important;visibility:hidden!important;pointer-events:none!important;z-index:-1!important;margin:0!important;padding:0!important;box-sizing:border-box!important;display:block!important}
`
    }

    function rebaseCloneLinks(clone, destIndex, sourceIndex) {
        const book = view.book
        const source = book?.sections?.[sourceIndex]
        const dest = book?.sections?.[destIndex]
        if (!clone || !source?.resolveHref || typeof dest?.id !== 'string' || !dest.id) return
        const anchors = []
        if (clone.localName?.toLowerCase() === 'a' && clone.hasAttribute?.('href')) anchors.push(clone)
        try {
            anchors.push(...Array.from(clone.querySelectorAll?.('a[href]') ?? []))
        } catch (_) { /* no anchors in the clone */ }
        for (const a of anchors) {
            const raw = a.getAttribute('href')
            if (typeof raw !== 'string' || !raw) continue
            let resolved = raw
            try { resolved = source.resolveHref(raw) || raw } catch (_) { resolved = raw }
            if (typeof resolved !== 'string' || !resolved) continue
            if (book?.isExternal?.(resolved)) continue
            const hashAt = resolved.indexOf('#')
            const path = hashAt >= 0 ? resolved.slice(0, hashAt) : resolved
            const hash = hashAt >= 0 ? resolved.slice(hashAt + 1) : ''
            let next = ''
            if (path === dest.id) next = hash ? `#${hash}` : ''
            else next = relativePath(dest.id, path) + (hash ? `#${hash}` : '')
            if (next) a.setAttribute('href', next)
        }
    }

    function makeWrapper(doc, source, noteId, destIndex) {
        const wrapper = doc.createElement('div')
        wrapper.setAttribute('data-notes-note', '')
        wrapper.setAttribute('data-notes-for', noteId)
        let clone = null
        if (source?.liveEl) {
            try {
                clone = doc.importNode(source.liveEl, true)
                if (clone) stripClone(clone, doc)
            } catch (_) {
                clone = null
            }
        } else if (source?.html) {
            clone = parseStoredNote(doc, source.html)
            if (clone) {
                try { stripClone(clone, doc) } catch (_) { /* already sanitized */ }
            }
        }
        if (clone) {
            rebaseCloneLinks(clone, destIndex, source.sourceIndex)
            wrapper.append(clone)
        } else {
            wrapper.textContent = source?.text || ''
        }
        return wrapper
    }

    function measureNote(doc, source, noteId, m, destIndex) {
        let measure = doc.querySelector('[data-notes-measure]')
        if (!measure) {
            measure = doc.createElement('div')
            measure.setAttribute('data-notes-measure', '')
            doc.documentElement.append(measure)
        }
        measure.style.setProperty('width', `${m.colWidth}px`, 'important')
        measure.replaceChildren()
        const wrapper = makeWrapper(doc, source, noteId, destIndex)
        measure.append(wrapper)
        const height = wrapper.getBoundingClientRect().height
        measure.replaceChildren()
        return Number.isFinite(height) ? height : 0
    }

    function removeMeasure(doc) {
        for (const el of Array.from(doc.querySelectorAll('[data-notes-measure]'))) el.remove()
    }

    function removeSlots(doc) {
        for (const el of Array.from(doc.querySelectorAll('[data-notes-slot]'))) el.remove()
    }

    function liveCitations(doc, index, curIndex) {
        const out = []
        let order = 0
        for (const a of Array.from(doc.querySelectorAll('a[href]'))) {
            if (a.closest('[data-notes-slot]')) continue
            const link = resolveLink(curIndex, a.getAttribute('href'))
            if (!link) continue
            const explicit = isExplicitNoteref(a)
            const refId = a.getAttribute('id') || ''
            const noteId = link.index === curIndex
                ? liveCitationId(doc, curIndex, link.id, explicit, refId, index)
                : indexedCitationId(index, link.index, link.id, explicit, curIndex, refId)
            if (!noteId) continue
            out.push({
                refEl: a,
                targetIndex: link.index,
                targetId: noteId,
                key: `${link.index}#${noteId}`,
                order: order++,
            })
        }
        return out
    }

    function sourceNoteFor(index, curIndex, doc, targetIndex, targetId) {
        if (targetIndex === curIndex) {
            const record = index?.sections?.get(curIndex)?.notes?.get(targetId)
            let live = null
            try { live = doc.getElementById(targetId) } catch (_) { live = null }
            if (live && (isMarkedNote(live) || record?.legacy)) {
                return {
                    id: targetId,
                    sourceIndex: curIndex,
                    liveEl: live,
                    text: live.textContent || '',
                    html: '',
                }
            }
            const rootId = liveNoteId(doc, targetId)
            if (rootId) {
                try { live = doc.getElementById(rootId) } catch (_) { live = null }
                if (live && isMarkedNote(live)) {
                    return {
                        id: rootId,
                        sourceIndex: curIndex,
                        liveEl: live,
                        text: live.textContent || '',
                        html: '',
                    }
                }
            }
        }
        const record = index?.sections?.get(targetIndex)?.notes?.get(targetId)
        return record ?? null
    }

    function leafIndexFor(rect, m) {
        if (!m.step) return 0
        return Math.max(0, Math.floor((rect.left - m.padLeft) / m.step + 0.0001))
    }

    function placeSlots(doc, groups, m, destIndex) {
        removeSlots(doc)
        for (const [leaf, items] of Array.from(groups.entries()).sort((a, b) => a[0] - b[0])) {
            const slot = doc.createElement('div')
            slot.setAttribute('data-notes-slot', '')
            slot.setAttribute('data-notes-leaf', String(leaf))
            slot.style.setProperty('left', `${m.padLeft + leaf * m.step}px`, 'important')
            slot.style.setProperty('width', `${m.colWidth}px`, 'important')
            slot.style.setProperty('bottom', '0px', 'important')
            for (const item of items) {
                slot.append(makeWrapper(doc, item.sourceNote, item.noteId, destIndex))
            }
            doc.documentElement.append(slot)
        }
    }

    function applyHidden(doc, noteMap, hiddenIds) {
        let changed = false
        for (const [id, el] of noteMap) {
            const hide = hiddenIds.has(id)
            if (hide && !el.hasAttribute('data-notes-hidden')) {
                el.setAttribute('data-notes-hidden', '')
                changed = true
            } else if (!hide && el.hasAttribute('data-notes-hidden')) {
                el.removeAttribute('data-notes-hidden')
                changed = true
            }
        }
        return changed
    }

    async function refreshCompact(doc, curIndex, index, preferredAnchor = null) {
        const m = metricsFor(doc)
        if (!(m.H > 0) || !(m.colWidth > 0)) return
        const saved = preferredAnchor || captureAnchor(doc)
        ensureStyle(doc, m)
        const noteMap = noteElements(doc)
        // Every marked note in this file that is cited anywhere in the book is
        // a candidate for the compact treatment; others stay authored.  Legacy
        // targets are never in noteMap, so they are never hidden.
        const citations = liveCitations(doc, index, curIndex)
        const measurements = new Map()
        const measureKey = (targetIndex, targetId, key) => {
            if (measurements.has(key)) return measurements.get(key)
            const source = sourceNoteFor(index, curIndex, doc, targetIndex, targetId)
            if (!source) {
                measurements.set(key, null)
                return null
            }
            const height = measureNote(doc, source, targetId, m, curIndex)
            const fits = height > 0 && height <= m.maxNoteStack
            const result = { height, fits, sourceNote: source, noteId: targetId }
            measurements.set(key, result)
            return result
        }
        for (const c of citations) measureKey(c.targetIndex, c.targetId, c.key)

        // A current-file note is hidden when it is cited globally and fits,
        // unless some citing leaf had to fall back to authored end matter.
        const localCited = new Set(citations.map(c => c.key))
        const hiddenIds = new Set()
        for (const [id, el] of noteMap) {
            const key = `${curIndex}#${id}`
            if (!index.citationsByKey.has(key) && !localCited.has(key)) continue
            if (keyHasFallback(key, curIndex)) continue
            const measured = measureKey(curIndex, id, key)
            if (measured?.fits) hiddenIds.add(id)
        }
        let hiddenChanged = applyHidden(doc, noteMap, hiddenIds)

        let active = citations
            .filter(c => measurements.get(c.key)?.fits)
            .map(c => {
                const measured = measurements.get(c.key)
                return {
                    ...c,
                    sourceNote: measured.sourceNote,
                    noteId: measured.noteId,
                    height: measured.height,
                }
            })
        let layoutChanged = false
        let applied = parseFloat(doc.documentElement.style.paddingBottom || '0') || 0
        if (setReserve(doc, 0)) {
            applied = 0
            hiddenChanged = true
        }
        if (hiddenChanged) {
            layoutChanged = true
            await relayout(doc)
            await restoreAnchor(saved)
        }

        let groups = new Map()
        let final = false
        for (let iteration = 0; iteration < 12; iteration++) {
            const byLeaf = new Map()
            for (const item of active) {
                const rect = item.refEl.getBoundingClientRect()
                const leaf = leafIndexFor(rect, m)
                if (!byLeaf.has(leaf)) byLeaf.set(leaf, [])
                byLeaf.get(leaf).push(item)
            }
            groups = new Map()
            for (const [leaf, items] of byLeaf) {
                items.sort((a, b) => a.order - b.order)
                const seen = new Set()
                const unique = []
                for (const item of items) {
                    // Same-leaf citations of one target share one wrapper.
                    if (seen.has(item.key)) continue
                    seen.add(item.key)
                    unique.push(item)
                }
                groups.set(leaf, unique)
            }

            let overflow = false
            for (const [leaf, items] of Array.from(groups.entries())) {
                let total = 0
                const keep = []
                for (const item of items) {
                    const h = item.height || 0
                    const next = total + h + (keep.length ? m.gapBetween : 0)
                    if (next > m.maxNoteStack) break
                    total = next
                    keep.push(item)
                }
                if (keep.length < items.length) {
                    overflow = true
                    const dropped = new Set(items.slice(keep.length).map(x => x.key))
                    active = active.filter(x => !dropped.has(x.key))
                    // A dropped same-file note returns to the authored flow.
                    let unhide = false
                    for (const [id, el] of noteMap) {
                        if (dropped.has(`${curIndex}#${id}`) && el.hasAttribute('data-notes-hidden')) {
                            el.removeAttribute('data-notes-hidden')
                            unhide = true
                        }
                    }
                    if (unhide) hiddenChanged = true
                    groups.set(leaf, keep)
                }
            }
            if (overflow) {
                if (hiddenChanged) {
                    layoutChanged = true
                    await relayout(doc)
                    await restoreAnchor(saved)
                    hiddenChanged = false
                }
                continue
            }

            let desired = 0
            for (const [, items] of groups) {
                let stack = 0
                for (const item of items) stack += item.height || 0
                stack += Math.max(0, items.length - 1) * m.gapBetween
                desired = Math.max(desired, stack + m.gapAbove)
            }
            desired = Math.min(desired, Math.max(0, m.H - m.minTextHeight))
            if (desired < 0.5) desired = 0
            if (desired > applied + 0.5) {
                const next = Math.min(desired, Math.max(0, m.H - m.minTextHeight))
                setReserve(doc, next)
                applied = next
                layoutChanged = true
                await relayout(doc)
                await restoreAnchor(saved)
                continue
            }
            placeSlots(doc, groups, m, curIndex)
            final = true
            break
        }
        if (!final) {
            // Non-convergent edge: keep the authored end matter.
            removeSlots(doc)
            applyHidden(doc, noteMap, new Set())
            if (setReserve(doc, 0)) {
                layoutChanged = true
                await relayout(doc)
                await restoreAnchor(saved)
            }
            compactShown = new Map()
            updateSectionFallbacks(curIndex, new Set(citations.map(c => c.key)))
        } else {
            const covered = new Map()
            for (const [leaf, items] of groups) {
                for (const item of items) {
                    let leaves = covered.get(item.key)
                    if (!leaves) covered.set(item.key, leaves = new Set())
                    leaves.add(leaf)
                }
            }
            compactShown = covered
            const uncovered = new Set()
            for (const c of citations) {
                const measured = measurements.get(c.key)
                if (!measured?.fits) {
                    uncovered.add(c.key)
                    continue
                }
                let leaf = 0
                try { leaf = leafIndexFor(c.refEl.getBoundingClientRect(), m) } catch (_) { /* keep 0 */ }
                if (!covered.get(c.key)?.has(leaf)) uncovered.add(c.key)
            }
            updateSectionFallbacks(curIndex, uncovered)
        }
        removeMeasure(doc)
        if (layoutChanged) await restoreAnchor(saved)
    }

    async function refreshPopup(doc, preferredAnchor = null) {
        const saved = preferredAnchor || captureAnchor(doc)
        removeSlots(doc)
        let changed = false
        for (const el of Array.from(doc.querySelectorAll('[data-notes-hidden]'))) {
            el.removeAttribute('data-notes-hidden')
            changed = true
        }
        if (setReserve(doc, 0)) changed = true
        if (changed) {
            await relayout(doc)
            await restoreAnchor(saved)
        }
        removeMeasure(doc)
        compactShown = new Map()
    }

    async function refreshInternal() {
        const content = currentContent()
        const doc = content?.doc ?? null
        if (!doc?.body) return
        const curIndex = content.index
        currentIndex = curIndex
        currentDocRef = doc
        lastObservedDoc = doc
        attachDoc(doc)
        await getIndex()
        if (!cachedIndex) return
        let preferredAnchor = null
        if (resizeAnchor && resizeAnchorDoc === doc) {
            preferredAnchor = resizeAnchor
            resizeAnchor = null
            resizeAnchorDoc = null
        }
        if (compactMode()) await refreshCompact(doc, curIndex, cachedIndex, preferredAnchor)
        else await refreshPopup(doc, preferredAnchor)
        // The note mode is re-read on every refresh because configure() can
        // change it without reloading the section.
        if (!compactMode()) compactShown = new Map()
    }

    function queueRefresh() {
        const run = chain.then(() => refreshInternal())
        chain = run.catch(() => {})
        return run
    }

    function scheduleRefresh() {
        if (scheduled) return
        scheduled = requestAnimationFrame(() => {
            scheduled = 0
            queueRefresh().catch(() => {})
        })
    }

    function targetNoteId(link, curIndex, doc, explicit = false, refId = '') {
        if (!link) return null
        if (link.index === curIndex) {
            const marked = liveNoteId(doc, link.id)
            if (marked) return marked
            return indexedCitationId(cachedIndex, curIndex, link.id, explicit, curIndex, refId)
        }
        if (cachedIndex) {
            return indexedCitationId(cachedIndex, link.index, link.id, explicit, curIndex, refId)
        }
        return null
    }

    function onClickCapture(event) {
        const target = event.target
        if (!target || typeof target.closest !== 'function') return
        const anchor = target.closest('a[href]')
        if (!anchor) return
        if (anchor.closest('[data-notes-slot]')) return
        const doc = anchor.ownerDocument
        const content = currentContent()
        if (!doc || !content || content.doc !== doc) return
        const link = resolveLink(content.index, anchor.getAttribute('href'))
        const explicit = isExplicitNoteref(anchor)
        const refId = anchor.getAttribute('id') || ''
        const noteId = targetNoteId(link, content.index, doc, explicit, refId)
        if (!noteId) return
        if (!compactMode()) {
            event.preventDefault()
            event.stopPropagation()
            event.stopImmediatePropagation()
            void openPopupFor(link, noteId).catch(() => {})
            return
        }
        const key = `${link.index}#${noteId}`
        const leaves = compactShown.get(key)
        let covered = false
        if (leaves && leaves.size) {
            const m = metricsFor(doc)
            const leaf = leafIndexFor(anchor.getBoundingClientRect(), m)
            covered = leaves.has(leaf)
        }
        if (covered) {
            event.preventDefault()
            event.stopPropagation()
            event.stopImmediatePropagation()
        }
        // A fallback (non-fitting or overflowing) note keeps the ordinary
        // link behaviour and its authored endnote remains accessible.
    }

    function attachDoc(doc) {
        if (!doc || attachedDocs.has(doc)) return
        attachedDocs.add(doc)
        doc.addEventListener('click', onClickCapture, true)
    }

    function ensurePopup() {
        if (popup) return popup
        const style = document.createElement('style')
        style.setAttribute('data-notes-popup-style', '')
        style.textContent = `
[data-notes-popup]{position:fixed;inset:0;z-index:1000;display:flex;align-items:center;justify-content:center;padding:24px;box-sizing:border-box;background:rgba(0,0,0,.35);font-family:serif}
[data-notes-popup][hidden]{display:none!important}
[data-notes-popup-panel]{position:relative;box-sizing:border-box;width:min(520px,100%);max-height:min(75vh,640px);overflow:auto;padding:44px 20px 20px;background:var(--notes-popup-bg,#fff);color:var(--notes-popup-fg,#222);font-size:var(--notes-popup-size,18px);line-height:1.45;border-radius:6px;box-shadow:0 8px 40px rgba(0,0,0,.35)}
[data-notes-popup-close]{position:absolute;top:8px;right:8px;width:36px;height:36px;border:0;background:transparent;color:inherit;font-size:24px;line-height:1;cursor:pointer}
[data-notes-popup-body] p{margin:0 0 .6em}
[data-notes-popup-body] p:last-child{margin-bottom:0}
`
        document.head.append(style)
        const overlay = document.createElement('div')
        overlay.setAttribute('data-notes-popup', '')
        overlay.setAttribute('role', 'dialog')
        overlay.setAttribute('aria-modal', 'true')
        overlay.setAttribute('aria-label', 'Footnote')
        overlay.hidden = true
        const panel = document.createElement('div')
        panel.setAttribute('data-notes-popup-panel', '')
        const close = document.createElement('button')
        close.type = 'button'
        close.setAttribute('data-notes-popup-close', '')
        close.setAttribute('aria-label', 'Close footnote')
        close.textContent = '×'
        const body = document.createElement('div')
        body.setAttribute('data-notes-popup-body', '')
        panel.append(close, body)
        overlay.append(panel)
        document.body.append(overlay)
        overlay.addEventListener('click', event => {
            if (event.target === overlay) closePopup()
        })
        close.addEventListener('click', event => {
            event.preventDefault()
            event.stopPropagation()
            closePopup()
        })
        popupKeyHandler = event => {
            if (event.key === 'Escape' && popupOpen) {
                event.preventDefault()
                closePopup()
            }
        }
        document.addEventListener('keydown', popupKeyHandler)
        popup = { overlay, panel, close, body, style }
        return popup
    }

    function closePopup() {
        if (!popup || !popupOpen) return
        popupOpen = false
        popup.overlay.hidden = true
        popup.body.replaceChildren()
        const focus = lastPopupFocus
        lastPopupFocus = null
        if (focus && focus.isConnected) {
            try { focus.focus() } catch (_) { /* ignore */ }
        }
    }

    async function openPopupFor(link, noteId = null) {
        if (!cachedIndex) await getIndex()
        if (!cachedIndex) return
        const doc = currentDoc()
        const curIndex = currentIndex
        let targetId = noteId
        if (!targetId) {
            targetId = link.index === curIndex
                ? liveNoteId(doc, link.id)
                : indexedNoteId(cachedIndex, link.index, link.id)
        }
        if (!targetId) return
        const source = sourceNoteFor(cachedIndex, curIndex, doc, link.index, targetId)
        if (!source) return
        const ui = ensurePopup()
        const s = settings()
        if (s.size) ui.overlay.style.setProperty('--notes-popup-size', `${Number(s.size) || 18}px`)
        if (s.fg) ui.overlay.style.setProperty('--notes-popup-fg', String(s.fg))
        if (s.bg) ui.overlay.style.setProperty('--notes-popup-bg', String(s.bg))
        // Never import publisher markup into the privileged host document.
        ui.body.textContent = source.text ?? source.textContent ?? ''
        lastPopupFocus = document.activeElement
        ui.overlay.hidden = false
        popupOpen = true
        try { ui.close.focus() } catch (_) { /* ignore */ }
    }

    view.addEventListener('load', event => {
        const doc = event.detail?.doc
        if (doc) {
            attachDoc(doc)
            lastObservedDoc = doc
        }
        scheduleRefresh()
    })
    view.addEventListener('relocate', () => {
        const doc = currentDoc()
        if (!doc) return
        attachDoc(doc)
        if (doc !== lastObservedDoc) {
            lastObservedDoc = doc
            scheduleRefresh()
        }
        // Overlay slots live in the horizontal page strip, so turning pages
        // does not move them.  No relayout is needed for a plain relocate.
    })
    let resizeTimer = 0
    let resizeAnchor = null
    let resizeAnchorDoc = null
    window.addEventListener('resize', () => {
        const doc = currentDoc()
        if (doc) {
            const range = captureAnchor(doc)
            if (range) {
                resizeAnchor = range
                resizeAnchorDoc = doc
            }
        }
        // The reader applies its own layout and restores the CFI passage on a
        // resize, after a short settle.  Wait for that pass before measuring
        // notes; the anchor captured here is the position before the interim
        // columnization, not the layout that happens before notes are measured.
        if (resizeTimer) clearTimeout(resizeTimer)
        resizeTimer = setTimeout(() => {
            resizeTimer = 0
            scheduleRefresh()
        }, 220)
    })

    return {
        refresh() {
            return queueRefresh()
        },
        closePopup,
        get popupOpen() {
            return popupOpen
        },
        get mode() {
            return compactMode() ? 'compact' : 'popup'
        },
    }
}

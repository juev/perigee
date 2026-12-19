// Fixture-only bottom-note experiment for the offline Foliate probe (#334).
//
// This is deliberately limited to the bundled EPUB's single note: it moves
// aside#fn1 to the bottom of the page holding #fnref1, shortens that page's
// text flow by the note height, and leaves the rest of the chapter alone.
// It is a probe layout, not a general footnote engine.

const MODE_KEY = 'notesMode'
const INLINE = 'inline'
const ORIGINAL = 'original'

const setImportant = (el, prop, value) =>
    el.style.setProperty(prop, value, 'important')

const rectOf = el => el.getBoundingClientRect()

function textNodes(root, doc) {
    const walker = doc.createTreeWalker(root, NodeFilter.SHOW_TEXT, {
        acceptNode(node) {
            if (!node.nodeValue || !node.nodeValue.trim()) return NodeFilter.FILTER_REJECT
            const parent = node.parentElement
            if (!parent || parent.closest('script,style,[hidden]')) return NodeFilter.FILTER_REJECT
            return NodeFilter.FILTER_ACCEPT
        },
    })
    const nodes = []
    for (let node = walker.nextNode(); node; node = walker.nextNode()) nodes.push(node)
    return nodes
}

// Find the first text position on a line whose bottom would pass `limit`
// (measured from y0). Splitting happens on a line boundary.
function findBreak(doc, stage, y0, limit) {
    const maxY = y0 + limit + 0.25
    for (const node of textNodes(stage, doc)) {
        const whole = doc.createRange()
        whole.selectNodeContents(node)
        const rects = Array.from(whole.getClientRects())
            .filter(r => r.width > 0 && r.height > 0)
        if (!rects.length || !rects.some(r => r.bottom > maxY)) continue
        let lo = 1
        let hi = node.length
        while (lo < hi) {
            const mid = (lo + hi) >> 1
            const range = doc.createRange()
            range.setStart(node, 0)
            range.setEnd(node, mid)
            if (range.getBoundingClientRect().bottom > maxY) hi = mid
            else lo = mid + 1
        }
        let offset = Math.max(0, Math.min(lo - 1, node.length - 1))
        // Do not leave a leading word fragment from the previous line when the
        // first non-space character of the new line has a zero rect.
        while (offset < node.length && !node.nodeValue[offset].trim()) {
            const next = doc.createRange()
            next.setStart(node, offset)
            next.setEnd(node, offset + 1)
            const r = next.getBoundingClientRect()
            if (r.height > 0 && r.bottom <= maxY) return { node, offset }
            offset += 1
        }
        return { node, offset }
    }
    return null
}

// First text position of the visual line containing `ref`.
function lineStart(doc, ref, stage) {
    const refRect = rectOf(ref)
    const center = (refRect.top + refRect.bottom) / 2
    const block = ref.closest('p,li,h1,blockquote,div') || stage
    for (const node of textNodes(block, doc)) {
        for (let i = 0; i < node.length; i++) {
            const range = doc.createRange()
            range.setStart(node, i)
            range.setEnd(node, i + 1)
            const rects = Array.from(range.getClientRects())
                .filter(r => r.width > 0 && r.height > 0)
            if (rects.some(r => r.top <= center && r.bottom >= center))
                return { node, offset: i }
        }
    }
    const first = textNodes(block, doc)[0]
    return first ? { node: first, offset: 0 } : null
}

function lineBottom(doc, ref) {
    const refRect = rectOf(ref)
    const center = (refRect.top + refRect.bottom) / 2
    const block = ref.closest('p,li,h1,blockquote,div')
    if (!block) return refRect.bottom
    let bottom = refRect.bottom
    for (const node of textNodes(block, doc)) {
        for (let i = 0; i < node.length; i++) {
            const range = doc.createRange()
            range.setStart(node, i)
            range.setEnd(node, i + 1)
            const rects = Array.from(range.getClientRects())
                .filter(r => r.width > 0 && r.height > 0)
            for (const r of rects) {
                if (r.top <= center && r.bottom >= center) bottom = Math.max(bottom, r.bottom)
            }
        }
    }
    return bottom
}

function rangeBefore(doc, stage, boundary) {
    const range = doc.createRange()
    range.setStart(stage, 0)
    if (boundary) range.setEnd(boundary.node, boundary.offset)
    else range.setEnd(stage, stage.childNodes.length)
    return range
}

function hasContent(fragment) {
    if (fragment.textContent.trim()) return true
    return !!fragment.querySelector?.('img,svg,video,br')
}

export function createNotes(view) {
    const renderer = view.renderer
    const docs = new WeakMap()
    let mode = localStorage.getItem(MODE_KEY) === ORIGINAL ? ORIGINAL : INLINE
    let scheduler = 0
    let busy = false
    let pendingForce = false
    let lastInfo = { mode, fallback: null, pages: 0 }

    const recordFor = doc => {
        let rec = docs.get(doc)
        if (rec) return rec
        const section = doc.querySelector('#fn1')?.closest('section.chapter')
            || doc.querySelector('section.chapter')
            || doc.body.firstElementChild
        if (!section) return null
        rec = {
            section,
            sourceHTML: section.innerHTML,
            transformed: false,
        }
        docs.set(doc, rec)
        return rec
    }

    const clearRootOverrides = root => {
        for (const prop of ['column-width', 'column-gap', 'column-count', 'column-fill', 'overflow'])
            root.style.removeProperty(prop)
    }

    const restoreStock = (doc, rec) => {
        if (!rec) return
        rec.section.removeAttribute('style')
        rec.section.innerHTML = rec.sourceHTML
        rec.transformed = false
        clearRootOverrides(doc.documentElement)
    }

    const currentFraction = () => {
        const pages = renderer.pages
        if (!(pages > 3)) return 0
        return Math.max(0, Math.min(1, (renderer.page - 1) / (pages - 3)))
    }

    const noteGapFor = aside => {
        const gap = parseFloat(aside.ownerDocument.defaultView
            .getComputedStyle(aside).marginTop)
        return Number.isFinite(gap) && gap > 0 ? gap : 24
    }

    function buildInline(doc, rec, geometry) {
        const { H, columnWidth, gap } = geometry
        const docView = doc.defaultView

        // A fresh clone is the source for both measurement and slicing.
        const measure = doc.createElement('div')
        measure.setAttribute('data-notes-measure', '')
        Object.assign(measure.style, {
            position: 'fixed', left: '-100000px', top: '0',
            width: `${columnWidth}px`, height: 'auto',
            display: 'flow-root', boxSizing: 'border-box',
            visibility: 'hidden', pointerEvents: 'none',
            margin: '0', padding: '0', zIndex: '-1',
        })
        const stage = doc.createElement('section')
        stage.className = rec.section.className
        stage.innerHTML = rec.sourceHTML
        measure.appendChild(stage)
        doc.body.appendChild(measure)

        const aside = stage.querySelector('#fn1')
        if (!aside) {
            doc.body.removeChild(measure)
            return null
        }
        const noteGap = noteGapFor(aside)
        aside.remove()

        const noteMeasure = doc.createElement('div')
        Object.assign(noteMeasure.style, {
            position: 'fixed', left: '-100000px', top: '0',
            width: `${columnWidth}px`, height: 'auto',
            display: 'flow-root', boxSizing: 'border-box',
            visibility: 'hidden', pointerEvents: 'none',
            margin: '0', padding: '0', zIndex: '-1',
        })
        // Keep the authored note styling, drop only its flow margin.
        aside.style.margin = '0'
        noteMeasure.appendChild(aside)
        doc.body.appendChild(noteMeasure)
        const noteH = rectOf(aside).height
        doc.body.removeChild(noteMeasure)

        // A note longer than one complete leaf cannot be kept whole in this
        // probe: fall back to the original authored end matter.
        if (noteH > H + 0.5) {
            doc.body.removeChild(measure)
            return { fallback: 'endnote' }
        }

        const reserve = Math.min(noteH + noteGap, H)
        const noteLimit = Math.max(0, H - reserve)
        const firstPara = stage.querySelector('p')
        const lineHeight = parseFloat(docView.getComputedStyle(firstPara || stage).lineHeight) || 20
        const pages = []
        let notePlaced = false
        let pendingNote = false
        let guard = 0

        const makePage = () => {
            const page = doc.createElement('div')
            page.className = 'note-page'
            Object.assign(page.style, {
                position: 'relative', flex: '0 0 auto',
                width: `${columnWidth}px`, height: `${H}px`,
                boxSizing: 'border-box', margin: '0', padding: '0',
            })
            return page
        }

        const placeNote = (page, asideEl) => {
            Object.assign(asideEl.style, {
                position: 'absolute', left: '0', right: '0', bottom: '0',
                top: 'auto', margin: '0', width: 'auto',
            })
            page.style.paddingBottom = `${reserve}px`
            page.appendChild(asideEl)
            notePlaced = true
        }

        while ((stage.children.length || stage.textContent.trim()) && guard++ < 120) {
            const measureTop = rectOf(measure).top
            const bodyTop = measureTop
            const page = makePage()
            let limit = H
            let noteForPage = null
            let boundary = null

            if (pendingNote) {
                // The citing leaf could not hold the whole note with its
                // citation line: keep the note whole on this following leaf.
                pendingNote = false
                if (noteLimit < lineHeight) {
                    const page = makePage()
                    placeNote(page, aside)
                    pages.push(page)
                    continue
                }
                limit = noteLimit
                noteForPage = aside
            }

            const ref = stage.querySelector('#fnref1')
            if (ref && !noteForPage) {
                const refRect = rectOf(ref)
                const refTop = refRect.top - bodyTop
                const bottomRect = lineBottom(doc, ref)
                const lineBottomRel = bottomRect - bodyTop
                if (refTop < H) {
                    if (lineBottomRel <= noteLimit) {
                        limit = noteLimit
                        noteForPage = aside
                    } else {
                        // Move the citing line with its note to a fresh leaf.
                        const start = lineStart(doc, ref, stage)
                        const before = start ? rangeBefore(doc, stage, start) : null
                        if (before && before.toString().trim()) {
                            boundary = start
                            limit = lineBottomRel > H ? Math.min(H, refTop) : H
                            noteForPage = null
                        } else {
                            // The citing line is already on a fresh leaf and
                            // the note cannot share it: keep the note whole
                            // on the following leaf.
                            pendingNote = true
                            noteForPage = null
                            limit = H
                        }
                    }
                }
            }

            if (!boundary) boundary = findBreak(doc, stage, bodyTop, limit)
            const range = rangeBefore(doc, stage, boundary)
            const fragment = range.extractContents()
            if (!hasContent(fragment)) {
                // Guard against a zero-progress break at a whitespace node.
                if (stage.firstChild) {
                    const fallbackRange = doc.createRange()
                    fallbackRange.setStart(stage, 0)
                    const first = stage.firstChild
                    if (first.nodeType === 1) fallbackRange.setEndAfter(first)
                    else fallbackRange.setEnd(stage, 1)
                    const extra = fallbackRange.extractContents()
                    fragment.appendChild(extra)
                }
            }
            page.appendChild(fragment)
            if (noteForPage && !notePlaced) placeNote(page, noteForPage)
            pages.push(page)
        }

        if (!notePlaced && pendingNote) {
            const page = makePage()
            placeNote(page, aside)
            pages.push(page)
        }
        if (!notePlaced) {
            // Could not place the note on any content page; safe fallback.
            doc.body.removeChild(measure)
            return { fallback: 'endnote' }
        }

        doc.body.removeChild(measure)

        // Replace the authored section children with the page row.
        rec.section.innerHTML = ''
        for (const page of pages) rec.section.appendChild(page)
        Object.assign(rec.section.style, {
            display: 'flex', flexDirection: 'row', alignItems: 'flex-start',
            gap: `${gap}px`, width: 'max-content', height: `${H}px`,
            margin: '0', padding: '0', position: 'relative',
        })
        const root = doc.documentElement
        setImportant(root, 'column-width', 'auto')
        setImportant(root, 'column-gap', '0px')
        setImportant(root, 'column-count', 'auto')
        setImportant(root, 'column-fill', 'auto')
        rec.transformed = true
        return { fallback: null, pages: pages.length, noteH, reserve }
    }

    async function refresh({ force = false } = {}) {
        if (busy) {
            pendingForce = pendingForce || force
            return
        }
        const contents = renderer.getContents()
        if (!contents.length) return
        const doc = contents[0].doc
        if (!doc?.body || !doc.querySelector('#fnref1')) return
        const rec = recordFor(doc)
        if (!rec) return
        busy = true
        try {
            const fraction = currentFraction()
            restoreStock(doc, rec)
            // Re-run stock columnization to obtain current geometry/styles.
            renderer.render()
            const root = doc.documentElement
            const style = doc.defaultView.getComputedStyle(root)
            const geometry = {
                H: root.clientHeight,
                columnWidth: parseFloat(style.columnWidth),
                gap: parseFloat(style.columnGap),
            }
            const styleEl = doc.head.lastElementChild
            const readerStyles = styleEl?.localName === 'style' ? styleEl.textContent : ''
            if (!(geometry.H > 0) || !(geometry.columnWidth > 0)) {
                rec.transformed = false
                return
            }
            if (mode === ORIGINAL) {
                rec.transformed = false
                lastInfo = { mode, fallback: null, pages: 0 }
                renderer.scrollToAnchor(fraction)
                return
            }
            const result = buildInline(doc, rec, geometry)
            if (!result || result.fallback) {
                // Leave stock pagination and the authored endnote in place.
                restoreStock(doc, rec)
                renderer.render()
                lastInfo = { mode, fallback: result?.fallback ?? 'endnote', pages: 0 }
            } else {
                lastInfo = { mode, fallback: null, pages: result.pages }
            }
            // Trigger View.expand() through the public setStyles path, then
            // restore the relative location within the rebuilt page row.
            renderer.setStyles(readerStyles)
            await Promise.resolve()
            await new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve)))
            renderer.scrollToAnchor(fraction)
        } finally {
            busy = false
            if (pendingForce) {
                pendingForce = false
                schedule(true)
            }
        }
    }

    function schedule(force = false) {
        if (scheduler) cancelAnimationFrame(scheduler)
        scheduler = requestAnimationFrame(() => {
            scheduler = 0
            refresh({ force })
        })
    }

    view.addEventListener('load', e => {
        if (e.detail.index === 0) schedule(true)
    })
    window.addEventListener('resize', () => schedule(true))

    return {
        get mode() { return mode },
        get info() { return lastInfo },
        toggle() {
            mode = mode === INLINE ? ORIGINAL : INLINE
            localStorage.setItem(MODE_KEY, mode)
            schedule(true)
            return mode
        },
        reflow() { schedule(true) },
        refresh,
        label() {
            return mode === INLINE ? 'Сноска на странице' : 'Сноска в конце'
        },
    }
}

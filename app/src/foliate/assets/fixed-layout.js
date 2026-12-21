const parseViewport = str => {
    if (typeof str !== 'string') return null
    const entries = Array.from(
        str.matchAll(/([^=,;\s]+)\s*=\s*([^,;\s]+)/g),
        match => [match[1], match[2]])
    return entries.length ? entries : null
}

// Positive finite dimensions only: malformed authored metadata must fall back
// instead of becoming NaNpx layout sizes. SVG numbers also allow signs,
// trailing decimal points and exponents (for example `1.6e3`).
const parseDimension = value => {
    if (typeof value === 'number') return Number.isFinite(value) && value > 0 ? value : null
    if (typeof value !== 'string') return null
    const text = value.trim()
    if (!/^[+-]?(?:\d+(?:\.\d*)?|\.\d+)(?:[eE][+-]?\d+)?$/.test(text)) return null
    const number = Number(text)
    return Number.isFinite(number) && number > 0 ? number : null
}

const normalizeViewport = value => {
    const width = parseDimension(value?.width)
    const height = parseDimension(value?.height)
    return width && height ? { ...value, width, height } : null
}

const getViewport = (doc, viewport) => {
    // use `viewBox` for SVG (whitespace and/or comma delimited)
    if (doc?.documentElement?.localName === 'svg') {
        const raw = doc.documentElement.getAttribute('viewBox')
        const parts = typeof raw === 'string'
            ? raw.trim().split(/[\s,]+/).filter(Boolean) : []
        if (parts.length === 4) {
            const width = parseDimension(parts[2])
            const height = parseDimension(parts[3])
            if (width && height) return { width, height }
        }
    }

    // get `viewport` `meta` element
    const meta = parseViewport(doc?.querySelector?.('meta[name="viewport"]')
        ?.getAttribute('content'))
    if (meta) {
        const parsed = normalizeViewport(Object.fromEntries(meta))
        if (parsed) return parsed
    }

    // fallback to book's viewport
    if (typeof viewport === 'string') {
        const parsed = parseViewport(viewport)
        if (parsed) {
            const normalized = normalizeViewport(Object.fromEntries(parsed))
            if (normalized) return normalized
        }
    }
    if (viewport) {
        const normalized = normalizeViewport(viewport)
        if (normalized) return normalized
    }

    // if no viewport (possibly with image directly in spine), get image size
    const img = doc?.querySelector?.('img')
    if (img) {
        const width = parseDimension(img.naturalWidth)
        const height = parseDimension(img.naturalHeight)
        if (width && height) return { width, height }
    }

    // just show *something*, i guess...
    console.warn(new Error('Missing viewport properties'))
    return { width: 1000, height: 2000 }
}

export class FixedLayout extends HTMLElement {
    static observedAttributes = ['zoom']
    #root = this.attachShadow({ mode: 'closed' })
    #observer = new ResizeObserver(() => this.#render())
    #spreads
    #index = -1
    defaultViewport
    spread
    #portrait = false
    #left
    #right
    #center
    #side
    #zoom
    #destroyed = false
    #pendingFrames = new Set()
    #renderQueue = Promise.resolve()
    constructor() {
        super()

        const sheet = new CSSStyleSheet()
        this.#root.adoptedStyleSheets = [sheet]
        sheet.replaceSync(`:host {
            width: 100%;
            height: 100%;
            display: flex;
            justify-content: center;
            align-items: center;
            overflow: auto;
        }`)

        this.#observer.observe(this)
    }
    attributeChangedCallback(name, _, value) {
        switch (name) {
            case 'zoom':
                this.#zoom = value !== 'fit-width' && value !== 'fit-page'
                    ? parseFloat(value) : value
                this.#render()
                break
        }
    }
    async #createFrame({ index, src: srcOption }) {
        const srcOptionIsString = typeof srcOption === 'string'
        const src = srcOptionIsString ? srcOption : srcOption?.src
        const onZoom = srcOptionIsString ? null : srcOption?.onZoom
        // A missing source for a real spine item is a required-page load
        // failure, not an intentionally blank spread half (`index < 0`).
        if (index != null && index >= 0 && !src)
            throw new Error(`Failed to load section ${index}`)
        const element = document.createElement('div')
        element.setAttribute('dir', 'ltr')
        element.style.display = 'none'
        const iframe = document.createElement('iframe')
        element.append(iframe)
        Object.assign(iframe.style, {
            border: '0',
            display: 'none',
            overflow: 'hidden',
        })
        // Perigee trial: book content is untrusted; block all book scripts.
        // Chromium WebView does not need `allow-scripts` for parent listeners.
        iframe.setAttribute('sandbox', 'allow-same-origin')
        iframe.setAttribute('scrolling', 'no')
        iframe.setAttribute('part', 'filter')
        this.#root.append(element)
        if (!src) return { blank: true, element, iframe, index }
        if (this.#destroyed) {
            element.remove()
            return { blank: true, element, iframe, width: 0, height: 0,
                onZoom, index }
        }
        return new Promise(resolve => {
            let settled = false
            let onLoad
            const finish = frame => {
                if (settled) return
                settled = true
                this.#pendingFrames.delete(cancel)
                iframe.removeEventListener('load', onLoad)
                resolve(frame)
            }
            const cancel = () => {
                element.remove()
                finish({ element, iframe, width: 0, height: 0,
                    onZoom, index, blank: true })
            }
            onLoad = () => {
                if (this.#destroyed)
                    return finish({ element, iframe, width: 0, height: 0,
                        onZoom, index, blank: true })
                const doc = iframe.contentDocument
                this.dispatchEvent(new CustomEvent('load', { detail: { doc, index } }))
                const { width, height } = getViewport(doc, this.defaultViewport)
                finish({ element, iframe, width, height, onZoom, index })
            }
            this.#pendingFrames.add(cancel)
            iframe.addEventListener('load', onLoad, { once: true })
            iframe.src = src
        })
    }
    #render() {
        if (this.#destroyed) return
        const side = this.#side
        if (!side) return
        const left = this.#left ?? {}
        const right = this.#center ?? this.#right ?? {}
        const target = side === 'left' ? left : right
        const { width, height } = this.getBoundingClientRect()
        const currentSpread = this.#spreads?.[this.#index]
        const itemSpread = [currentSpread?.left, currentSpread?.right,
            currentSpread?.center]
            .find(section => typeof section?.spread === 'string')?.spread
        const spread = itemSpread ?? this.spread
        const portrait = spread !== 'both' && spread !== 'portrait'
            && height > width
        this.#portrait = portrait
        const blankWidth = left.width ?? right.width ?? 0
        const blankHeight = left.height ?? right.height ?? 0

        const requestedScale = typeof this.#zoom === 'number' && Number.isFinite(this.#zoom)
            ? this.#zoom
            : (this.#zoom === 'fit-width'
                ? (portrait || this.#center
                    ? width / (target.width ?? blankWidth)
                    : width / ((left.width ?? blankWidth) + (right.width ?? blankWidth)))
                : (portrait || this.#center
                    ? Math.min(
                        width / (target.width ?? blankWidth),
                        height / (target.height ?? blankHeight))
                    : Math.min(
                        width / ((left.width ?? blankWidth) + (right.width ?? blankWidth)),
                        height / Math.max(
                            left.height ?? blankHeight,
                            right.height ?? blankHeight)))
            )
        const scale = Number.isFinite(requestedScale) && requestedScale > 0
            ? requestedScale : 1

        const transform = frame => {
            let { element, iframe, width, height, blank, onZoom } = frame
            if (!iframe) return
            if (onZoom) onZoom({ doc: frame.iframe.contentDocument, scale })
            const iframeScale = onZoom ? scale : 1
            const frameWidth = Number.isFinite(width) ? width : 0
            const frameHeight = Number.isFinite(height) ? height : 0
            Object.assign(iframe.style, {
                width: `${frameWidth * iframeScale}px`,
                height: `${frameHeight * iframeScale}px`,
                transform: onZoom ? 'none' : `scale(${scale})`,
                transformOrigin: 'top left',
                display: blank ? 'none' : 'block',
            })
            Object.assign(element.style, {
                width: `${(width ?? blankWidth) * scale}px`,
                height: `${(height ?? blankHeight) * scale}px`,
                overflow: 'hidden',
                display: 'block',
                flexShrink: '0',
                marginBlock: 'auto',
            })
            if (portrait && frame !== target) {
                element.style.display = 'none'
            }
        }
        if (this.#center) {
            transform(this.#center)
        } else {
            transform(left)
            transform(right)
        }
    }
    #spreadSide(spread, side, left, right) {
        if (spread.center) return 'center'
        if (left?.blank) return 'right'
        if (right?.blank) return 'left'
        return side === 'left' || side === 'right' ? side : 'right'
    }
    #enqueueRender(task) {
        const run = this.#renderQueue.then(task, task)
        this.#renderQueue = run.catch(() => {})
        return run
    }
    async #goToSpread(index, side, reason) {
        if (this.#destroyed) return false
        if (!Number.isInteger(index) || index < 0 || index > this.#spreads.length - 1) return false
        const spread = this.#spreads[index]
        if (index === this.#index) {
            const nextSide = this.#spreadSide(spread, side, this.#left, this.#right)
            if (nextSide !== this.#side) {
                this.#side = nextSide
                this.#render()
                this.#reportLocation(reason)
            } else {
                this.#render()
            }
            return true
        }
        const created = []
        const previous = [this.#center, this.#left, this.#right].filter(Boolean)
        try {
            let center = null
            let left = null
            let right = null
            if (spread.center) {
                const sectionIndex = this.book.sections.indexOf(spread.center)
                const src = await spread.center?.load?.()
                if (this.#destroyed) return false
                center = await this.#createFrame({ index: sectionIndex, src })
                created.push(center)
            } else {
                const indexL = this.book.sections.indexOf(spread.left)
                const indexR = this.book.sections.indexOf(spread.right)
                const srcL = await spread.left?.load?.()
                if (this.#destroyed) return false
                const srcR = await spread.right?.load?.()
                if (this.#destroyed) return false
                left = await this.#createFrame({ index: indexL, src: srcL })
                created.push(left)
                right = await this.#createFrame({ index: indexR, src: srcR })
                created.push(right)
            }
            if (this.#destroyed) {
                for (const frame of created) frame.element.remove()
                return false
            }
            const nextSide = this.#spreadSide(spread, side, left, right)
            // New frames were appended hidden by #createFrame.  Remove only the
            // previous frames so the new iframes are never detached/reloaded
            // after their load listeners have run.
            for (const frame of previous) frame.element.remove()
            this.#center = center
            this.#left = left
            this.#right = right
            this.#side = nextSide
            this.#index = index
            this.#render()
            this.#reportLocation(reason)
            return true
        } catch (error) {
            for (const frame of created) frame.element.remove()
            if (this.#destroyed) return false
            throw error
        }
    }
    #goLeft() {
        if (this.#center || this.#left?.blank) return
        if (this.#portrait && this.#left?.element?.style?.display === 'none') {
            this.#side = 'left'
            this.#render()
            this.#reportLocation('page')
            return true
        }
    }
    #goRight() {
        if (this.#center || this.#right?.blank) return
        if (this.#portrait && this.#right?.element?.style?.display === 'none') {
            this.#side = 'right'
            this.#render()
            this.#reportLocation('page')
            return true
        }
    }
    open(book) {
        this.book = book
        const { rendition } = book
        this.spread = rendition?.spread
        this.defaultViewport = rendition?.viewport

        const rtl = book.dir === 'rtl'
        const ltr = !rtl
        this.rtl = rtl

        const isReflowable = section => section?.layout === 'reflowable'
        const bookSpread = rendition?.spread
        const spreadOf = section => typeof section?.spread === 'string'
            ? section.spread : bookSpread
        const spreads = []
        let current = {}
        let runIndex = 0
        const newSpread = () => {
            if (current.center || current.left || current.right) spreads.push(current)
            current = {}
            return current
        }
        const breakRun = () => {
            if (current.center || current.left || current.right) spreads.push(current)
            current = {}
            runIndex = 0
        }
        for (const section of book.sections) {
            if (isReflowable(section)) {
                // Mixed-layout books keep reflowable items outside fixed
                // spreads and start a fresh fixed run after them.
                breakRun()
                continue
            }
            const { pageSpread } = section
            // Itemref rendition:spread-* overrides the book default in both
            // directions: spread-none isolates a page even when the book asks
            // for spreads, while spread-both/portrait keeps spreads possible
            // even when the book default is none.
            if (spreadOf(section) === 'none') {
                newSpread()
                spreads.push({ center: section })
                runIndex = 0
                continue
            }
            const i = runIndex
            if (pageSpread === 'center') {
                const spread = current.left || current.right || current.center
                    ? newSpread() : current
                spread.center = section
            }
            else if (pageSpread === 'left') {
                const spread = current.center || current.left || ltr && i
                    ? newSpread() : current
                spread.left = section
            }
            else if (pageSpread === 'right') {
                const spread = current.center || current.right || rtl && i
                    ? newSpread() : current
                spread.right = section
            }
            else if (ltr) {
                if (current.center || current.right) newSpread().left = section
                else if (current.left || !i) current.right = section
                else current.left = section
            }
            else {
                if (current.center || current.left) newSpread().right = section
                else if (current.right || !i) current.left = section
                else current.right = section
            }
            runIndex++
        }
        newSpread()
        this.#spreads = spreads
    }
    get index() {
        const spread = this.#spreads[this.#index]
        const section = spread?.center ?? (this.#side === 'left'
            ? spread.left ?? spread.right : spread.right ?? spread.left)
        return this.book.sections.indexOf(section)
    }
    #reportLocation(reason) {
        this.dispatchEvent(new CustomEvent('relocate', { detail:
            { reason, range: null, index: this.index, fraction: 0, size: 1 } }))
    }
    getSpreadOf(section) {
        const spreads = this.#spreads
        for (let index = 0; index < spreads.length; index++) {
            const { left, right, center } = spreads[index]
            if (left === section) return { index, side: 'left' }
            if (right === section) return { index, side: 'right' }
            if (center === section) return { index, side: 'center' }
        }
    }
    goToSpread(index, side, reason) {
        return this.#enqueueRender(() => this.#goToSpread(index, side, reason))
    }
    select(target) {
        return this.goTo(target)
    }
    goTo(target) {
        return this.#enqueueRender(async () => {
            if (this.#destroyed) return false
            const { book } = this
            const resolved = await target
            if (this.#destroyed) return false
            const section = book.sections[resolved?.index]
            if (!section) return false
            const spread = this.getSpreadOf(section)
            if (!spread) return false
            return this.#goToSpread(spread.index, spread.side)
        })
    }
    #spreadSectionIndices() {
        const spread = this.#spreads[this.#index]
        if (!spread) return []
        return [spread.center, spread.left, spread.right]
            .filter(Boolean)
            .map(section => this.book.sections.indexOf(section))
            .filter(index => index >= 0)
    }
    #canAdvance(direction) {
        if (this.#index < 0) return direction > 0
        if (this.#index + direction < 0
            || this.#index + direction > this.#spreads.length - 1) return false
        const indices = this.#spreadSectionIndices()
        if (!indices.length) return false
        const edge = direction > 0
            ? Math.max(...indices) : Math.min(...indices)
        const neighbor = this.book.sections[edge + direction]
        if (!neighbor) return false
        // Stop at a reflowable neighbor so a mixed-layout coordinator can
        // hand navigation over without skipping its content.
        return neighbor.layout !== 'reflowable'
    }
    next() {
        return this.#enqueueRender(async () => {
            if (this.#destroyed) return false
            const s = this.rtl ? this.#goLeft() : this.#goRight()
            if (s) return true
            if (!this.#canAdvance(1)) return false
            return this.#goToSpread(
                this.#index + 1, this.rtl ? 'right' : 'left', 'page')
        })
    }
    prev() {
        return this.#enqueueRender(async () => {
            if (this.#destroyed) return false
            const s = this.rtl ? this.#goRight() : this.#goLeft()
            if (s) return true
            if (!this.#canAdvance(-1)) return false
            return this.#goToSpread(
                this.#index - 1, this.rtl ? 'left' : 'right', 'page')
        })
    }
    getContents() {
        const frames = [this.#center, this.#left, this.#right]
            .filter(Boolean)
        const byIframe = new Map(frames.map(frame => [frame.iframe, frame]))
        return Array.from(this.#root.querySelectorAll('iframe'), iframe => {
            const frame = byIframe.get(iframe)
            return {
                doc: iframe.contentDocument,
                index: frame?.index,
                overlayer: null,
            }
        })
    }
    destroy() {
        if (this.#destroyed) return
        this.#destroyed = true
        this.#observer.unobserve(this)
        for (const cancel of Array.from(this.#pendingFrames)) cancel()
        this.#pendingFrames.clear()
        for (const frame of [this.#center, this.#left, this.#right])
            frame?.element?.remove?.()
        this.#root.replaceChildren()
        this.#center = null
        this.#left = null
        this.#right = null
    }
}

customElements.define('foliate-fxl', FixedLayout)

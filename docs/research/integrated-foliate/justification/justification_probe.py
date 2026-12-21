#!/usr/bin/env python3
"""Synthetic narrow-column justification probe for bundled Literata.

Desktop-only experiment for issue #337.  It loads the actual bundled
Literata variable font, renders original synthetic Russian paragraphs at
narrow CSS column widths, and compares CSS justification with CSS-only,
DOM-preserving alternatives plus a left-aligned control.

Run from the repository root:

    CHROME=/path/to/chrome \
      uv run --with playwright==1.66.0 python \
      docs/research/integrated-foliate/justification/justification_probe.py

Optional: --json prints the full per-paragraph measurements as JSON.

The script does not modify production files, the DOM text, or git.  It uses
no private text.  Measurements are desktop Chromium geometry, not phone or
Android WebView results.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import math
import os
import statistics
from pathlib import Path

from playwright.sync_api import sync_playwright

ROOT = Path(__file__).resolve().parents[4]
FONT_PATH = ROOT / "engine/src/main/assets/crengine/fonts/Literata-Variable.ttf"
ORIGIN = "https://justification.invalid/"
FONT_SIZE = 18
WIDTHS = (240, 300, 360)

# Original synthetic Russian prose.  The three "short" paragraphs are short
# enough for Chromium's text-wrap:balance line limit at the wider columns;
# the "long" ones are normal multi-line book paragraphs.  No private text.
PARAGRAPHS = (
    (
        "short",
        "Типографика начинается с уважения к строке. В узкой колонке каждое слово "
        "получает вес, а случайная дыра между словами разрушает ритм чтения.",
    ),
    (
        "long",
        "В небольшой мастерской на окраине города старый переплётчик каждый день "
        "раскладывал на столе бумагу, картон и обрезки кожи. Он говорил, что хорошая "
        "книга должна удобно лежать в руках, а строки не должны разбегаться в стороны. "
        "Посетители приносили ему потрёпанные тома, школьные дневники и семейные "
        "альбомы, и для каждого находилась подходящая обложка. Особенно трудно "
        "приходилось с достопримечательностями местной архитектуры: длинные слова не "
        "помещались в узкую полосу набора, и мастер подолгу подбирал переносы.",
    ),
    (
        "long",
        "Утром над рекой стоял туман, и лодки у причала казались неподвижными. "
        "Рыбаки проверяли сети, складывали удочки и негромко обсуждали вчерашнюю "
        "погоду. В такие часы вода становится гладкой, как тёмное стекло, и даже "
        "случайный всплеск слышен далеко от берега. Потом ветер менял направление, "
        "туман поднимался выше, и на противоположном берегу постепенно проступали "
        "дома, сараи и высокая водонапорная башня.",
    ),
    (
        "short",
        "Электрооборудование проверили заранее, поэтому вечерняя лекция прошла "
        "спокойно. Слушатели задавали вопросы, записывали примеры и просили повторить "
        "трудные места.",
    ),
    (
        "long",
        "Сельскохозяйственный сезон в этом году начался поздно. Поля долго оставались "
        "сырыми после затяжных дождей, и техника выходила на участки только к середине "
        "мая. Агрономы внимательно следили за прогнозом, сравнивали показатели "
        "влажности и составляли новый график работ. Высококвалифицированные "
        "механизаторы проверяли каждый узел машин, чтобы не терять время посреди "
        "короткого рабочего дня. К концу недели погода установилась, и на дальних "
        "полях появились первые ровные полосы посева.",
    ),
    (
        "long",
        "В библиотеке было тихо. На верхних полках стояли старые справочники в "
        "тяжёлых переплётах, ниже — подшивки журналов и тонкие брошюры. Читательница "
        "искала сведения о путешествиях по северным морям и постепенно перешла от "
        "каталога к картам. Она выписывала названия островов, отмечала маршруты "
        "экспедиций и удивлялась тому, как много подробностей сохранилось в забытых "
        "отчётах. К вечеру на столе выросла стопка заметок, а нужная глава всё ещё "
        "оставалась где-то в конце толстого тома.",
    ),
    (
        "long",
        "Программист открыл редактор и посмотрел на длинную функцию, которую "
        "предстояло разделить на части. Сначала он выписал входные данные, затем "
        "проверил побочные эффекты и только после этого принялся за преобразование. "
        "Небольшие вспомогательные методы получились понятнее исходного варианта, а "
        "тесты подтвердили, что поведение не изменилось. В конце дня он оставил "
        "короткую запись о решении, чтобы коллеги понимали причины выбора и могли "
        "безопасно продолжить работу.",
    ),
    (
        "long",
        "Осенний рынок занимал всю площадь. Продавцы раскладывали яблоки, груши, "
        "тыквы и связки сушёных трав; покупатели неспешно переходили от прилавка к "
        "прилавку и сравнивали цены. Возле входа играл небольшой оркестр, а дети "
        "запускали бумажные кораблики в луже у тротуара. К полудню дождь усилился, "
        "торговцы натянули над рядами разноцветные тенты, и под ними стало тепло и "
        "уютно. Домой люди уходили с полными сумками, радуясь последним погожим дням "
        "перед холодами.",
    ),
    (
        "short",
        "Длинное слово «высококвалифицированный» иногда занимает почти целую строку. "
        "В такой ситуации особенно заметно, насколько ровно распределены пробелы между "
        "короткими соседними словами.",
    ),
)

# CSS-only, DOM-preserving candidates.  "justify" is the trial reader's
# default combination: justify + hyphens:auto.  The left control keeps the same
# wrapping and hyphenation settings and changes only text-align.
VARIANTS = {
    "left": {
        "text-align": "left",
        "text-wrap": "wrap",
        "hyphens": "auto",
    },
    "justify": {
        "text-align": "justify",
        "text-wrap": "wrap",
        "hyphens": "auto",
    },
    "justify-pretty": {
        "text-align": "justify",
        "text-wrap": "pretty",
        "hyphens": "auto",
    },
    "justify-balance": {
        "text-align": "justify",
        "text-wrap": "balance",
        "hyphens": "auto",
    },
    "justify-hyph4": {
        "text-align": "justify",
        "text-wrap": "wrap",
        "hyphens": "auto",
        "hyphenate-limit-chars": "4 2 2",
    },
    "justify-hyph6": {
        "text-align": "justify",
        "text-wrap": "wrap",
        "hyphens": "auto",
        "hyphenate-limit-chars": "6 3 3",
    },
    "justify-inter-word": {
        "text-align": "justify",
        "text-wrap": "wrap",
        "hyphens": "auto",
        "text-justify": "inter-word",
    },
    "justify-no-hyphens": {
        "text-align": "justify",
        "text-wrap": "wrap",
        "hyphens": "none",
    },
}


def css_for(variant: str) -> str:
    return " ".join(f"{prop}: {value} !important;" for prop, value in VARIANTS[variant].items())


def html_page() -> str:
    paragraphs = "".join(
        f'<p data-kind="{kind}">{text}</p>' for kind, text in PARAGRAPHS
    )
    return f"""<!doctype html>
<html lang="ru"><meta charset="utf-8"><style>
@font-face {{
  font-family: "ProbeLiterata";
  src: url("/literata.ttf");
  font-display: block;
}}
html, body {{ margin: 0; padding: 0; }}
p {{
  margin: 0;
  padding: 0;
  font-family: "ProbeLiterata";
  font-weight: 400;
  font-style: normal;
  font-size: {FONT_SIZE}px;
  line-height: 1.5;
  text-align: justify;
  text-wrap: wrap;
  hyphens: auto;
  -webkit-hyphens: auto;
  text-indent: 1.2em;
  word-break: normal;
  overflow-wrap: normal;
}}
</style><body>{paragraphs}</body></html>"""


# All geometry is measured on the unmodified DOM.  A word Range supplies the
# line boxes; per-character Ranges independently verify that every visible
# character is present once, in reading order, and on exactly one line.
MEASURE_JS = r"""
async ({ width, css, fontCheckText }) => {
  for (const p of document.querySelectorAll('p')) {
    p.style.cssText = `width:${width}px; ${css}`;
  }
  await document.fonts.ready;
  await new Promise(r => requestAnimationFrame(() => requestAnimationFrame(r)));

  const sample = document.querySelector('p');
  const fontSize = parseFloat(getComputedStyle(sample).fontSize);
  const supports = {};
  for (const prop of [
    'text-wrap: pretty', 'text-wrap: balance',
    'hyphenate-limit-chars: 4 2 2', 'hyphenate-limit-chars: 6 3 3',
    'text-justify: inter-word', 'overflow-wrap: normal', 'hyphens: auto'
  ]) supports[prop] = CSS.supports(prop);

  function clusterLines(boxes) {
    boxes = boxes.filter(b => b.width > 0.01 && b.height > 0.01);
    boxes.sort((a, b) => (a.top + a.bottom) - (b.top + b.bottom));
    const lines = [];
    const threshold = fontSize * 0.55;
    for (const b of boxes) {
      const c = (b.top + b.bottom) / 2;
      let found = lines.find(l => Math.abs(l.center - c) <= threshold);
      if (!found) {
        found = { center: c, boxes: [], tops: [], bottoms: [] };
        lines.push(found);
      }
      found.boxes.push(b);
      found.tops.push(b.top);
      found.bottoms.push(b.bottom);
      found.center = (
        found.tops.reduce((a, x) => a + x, 0) / found.tops.length +
        found.bottoms.reduce((a, x) => a + x, 0) / found.bottoms.length
      ) / 2;
    }
    lines.sort((a, b) => a.center - b.center);
    return lines;
  }

  function analyzeParagraph(p) {
    const source = p.textContent;
    const initialHtml = p.innerHTML;
    const pRect = p.getBoundingClientRect();
    const contentRight = pRect.right;
    const node = p.firstChild;
    if (!node || node.nodeType !== Node.TEXT_NODE) {
      throw new Error('Unexpected paragraph node structure');
    }

    const tokenRe = /\S+/g;
    const tokens = [];
    let match;
    while ((match = tokenRe.exec(source)) !== null) {
      tokens.push({
        index: tokens.length,
        text: match[0],
        start: match.index,
        end: match.index + match[0].length,
      });
    }

    // Word-box fragments, one rect per line fragment of a word.
    const wordRects = [];
    for (const token of tokens) {
      const range = document.createRange();
      range.setStart(node, token.start);
      range.setEnd(node, token.end);
      for (const rect of range.getClientRects()) {
        if (rect.width > 0.01 && rect.height > 0.01) {
          wordRects.push({
            token: token.index,
            left: rect.left,
            right: rect.right,
            top: rect.top,
            bottom: rect.bottom,
            width: rect.width,
            height: rect.height,
          });
        }
      }
    }

    const hyphenated = tokens.filter(token =>
      wordRects.filter(rect => rect.token === token.index).length > 1
    ).length;

    const lineClusters = clusterLines(wordRects);

    // Per-character assignment gives independent coverage/order verification.
    const charBoxes = [];
    for (let i = 0; i < source.length; i++) {
      if (/\s/.test(source[i])) continue;
      const range = document.createRange();
      range.setStart(node, i);
      range.setEnd(node, i + 1);
      const rects = [...range.getClientRects()].filter(
        r => r.width > 0.01 && r.height > 0.01
      );
      if (!rects.length) continue;
      const rect = rects[0];
      charBoxes.push({
        index: i,
        ch: source[i],
        top: rect.top,
        bottom: rect.bottom,
        center: (rect.top + rect.bottom) / 2,
      });
    }
    for (const charBox of charBoxes) {
      let best = null;
      let bestDistance = Infinity;
      for (const line of lineClusters) {
        const distance = Math.abs(line.center - charBox.center);
        if (distance < bestDistance) {
          bestDistance = distance;
          best = line;
        }
      }
      if (!best || bestDistance > fontSize * 0.75) {
        throw new Error('Unassigned character at ' + charBox.index);
      }
      if (!best.chars) best.chars = [];
      best.chars.push(charBox);
    }

    const lines = [];
    let visibleChars = '';
    for (const cluster of lineClusters) {
      const byToken = new Map();
      for (const rect of cluster.boxes) {
        if (!byToken.has(rect.token)) {
          byToken.set(rect.token, { ...rect });
        } else {
          const fragment = byToken.get(rect.token);
          fragment.left = Math.min(fragment.left, rect.left);
          fragment.right = Math.max(fragment.right, rect.right);
          fragment.top = Math.min(fragment.top, rect.top);
          fragment.bottom = Math.max(fragment.bottom, rect.bottom);
        }
      }
      const fragments = [...byToken.values()]
        .sort((a, b) => a.left - b.left || a.token - b.token);
      const gaps = [];
      for (let i = 0; i + 1 < fragments.length; i++) {
        if (fragments[i].token === fragments[i + 1].token) continue;
        gaps.push((fragments[i + 1].left - fragments[i].right) / fontSize);
      }
      const chars = (cluster.chars || [])
        .sort((a, b) => a.index - b.index)
        .map(c => c.ch);
      visibleChars += chars.join('');
      const lineRight = Math.max(...fragments.map(f => f.right));
      const tail = (contentRight - lineRight) / fontSize;
      lines.push({
        tokens: fragments.map(f => f.token),
        gaps,
        maxGap: gaps.length ? Math.max(...gaps) : null,
        tail,
      });
    }

    const flatTokens = lines.flatMap(line => line.tokens);
    const monotonic = flatTokens.every((token, i) => i === 0 || token >= flatTokens[i - 1]);
    const allTokens = tokens.every(token => flatTokens.includes(token.index));
    const sourceNoSpace = source.replace(/\s/g, '');
    const selection = (() => {
      const range = document.createRange();
      range.selectNodeContents(p);
      const sel = window.getSelection();
      sel.removeAllRanges();
      sel.addRange(range);
      const text = sel.toString();
      sel.removeAllRanges();
      return text;
    })();
    const domSame = p.innerHTML === initialHtml && p.textContent === source;
    const charsSame = visibleChars === sourceNoSpace;
    const selectionSame = selection === source;
    const gapValues = lines.flatMap(line => line.gaps);
    const nonFinalTails = lines.slice(0, -1).map(line => line.tail);
    return {
      kind: p.dataset.kind,
      lines: lines.length,
      hyphenated,
      gaps: gapValues,
      gapCount: gapValues.length,
      maxGap: gapValues.length ? Math.max(...gapValues) : null,
      linesWithGap075: lines.filter(l => l.maxGap !== null && l.maxGap > 0.75).length,
      linesWithGap100: lines.filter(l => l.maxGap !== null && l.maxGap > 1.0).length,
      lastTail: lines.length ? lines[lines.length - 1].tail : null,
      nonfinalTailMax: nonFinalTails.length ? Math.max(...nonFinalTails) : null,
      integrity: {
        domSame,
        charsSame,
        selectionSame,
        monotonic,
        allTokens,
      },
    };
  }

  const paragraphs = [...document.querySelectorAll('p')].map(analyzeParagraph);
  const computed = {};
  for (const prop of [
    'text-align', 'text-wrap', 'hyphens', 'hyphenate-limit-chars',
    'text-justify', 'font-family', 'font-size', 'line-height'
  ]) computed[prop] = getComputedStyle(sample).getPropertyValue(prop);

  const fontLoaded = document.fonts.check(
    `${fontSize}px "ProbeLiterata"`, fontCheckText
  );
  const fontStatuses = [...document.fonts].map(face => ({
    family: face.family, status: face.status,
  }));
  const firstChar = (() => {
    const range = document.createRange();
    range.setStart(sample.firstChild, 0);
    range.setEnd(sample.firstChild, 1);
    const rects = [...range.getClientRects()];
    return rects.length ? rects[0].width : 0;
  })();
  return {
    width, fontSize, supports, computed, fontLoaded, fontStatuses,
    firstCharWidth: firstChar, paragraphs,
  };
}
"""


def percentile(values: list[float], fraction: float) -> float | None:
    if not values:
        return None
    ordered = sorted(values)
    index = min(len(ordered) - 1, max(0, math.ceil(fraction * len(ordered)) - 1))
    return ordered[index]


def summarize(result: dict) -> dict:
    paragraphs = result["paragraphs"]
    gaps = [gap for paragraph in paragraphs for gap in paragraph["gaps"]]
    lines = sum(paragraph["lines"] for paragraph in paragraphs)
    last_tails = [paragraph["lastTail"] for paragraph in paragraphs]
    integrity = all(
        all(paragraph["integrity"].values()) for paragraph in paragraphs
    )
    return {
        "width": result["width"],
        "lines": lines,
        "hyphenated": sum(p["hyphenated"] for p in paragraphs),
        "gap_count": len(gaps),
        "p50": percentile(gaps, 0.50),
        "p95": percentile(gaps, 0.95),
        "p99": percentile(gaps, 0.99),
        "max": max(gaps) if gaps else None,
        "over_075": sum(1 for gap in gaps if gap > 0.75),
        "over_100": sum(1 for gap in gaps if gap > 1.0),
        "over_150": sum(1 for gap in gaps if gap > 1.5),
        "lines_over_100": sum(p["linesWithGap100"] for p in paragraphs),
        "last_tail_avg": statistics.fmean(last_tails),
        "last_tail_max": max(last_tails),
        "nonfinal_tail_max": max(p["nonfinalTailMax"] for p in paragraphs),
        "integrity": integrity,
        "font_loaded": result["fontLoaded"],
        "first_char_width": result["firstCharWidth"],
        "computed": result["computed"],
    }


def fmt(value: float | None, digits: int = 3) -> str:
    return "—" if value is None else f"{value:.{digits}f}"


def print_table(width: int, rows: dict[str, dict]) -> None:
    print(f"\n=== {width} px content width ===")
    print(
        "| variant | lines | hyph | gaps | p50 em | p95 em | p99 em | max em "
        "| >0.75 em | >1.0 em | >1.5 em | lines >1 em | last tail avg em "
        "| last tail max em | non-final tail max em | integrity |"
    )
    print("|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---|")
    for variant, row in rows.items():
        count075 = f"{row['over_075']} ({100 * row['over_075'] / row['gap_count']:.1f}%)"
        count100 = f"{row['over_100']} ({100 * row['over_100'] / row['gap_count']:.1f}%)"
        count150 = f"{row['over_150']} ({100 * row['over_150'] / row['gap_count']:.1f}%)"
        print(
            f"| {variant} | {row['lines']} | {row['hyphenated']} | {row['gap_count']} "
            f"| {fmt(row['p50'])} | {fmt(row['p95'])} | {fmt(row['p99'])} | {fmt(row['max'])} "
            f"| {count075} | {count100} | {count150} | {row['lines_over_100']} "
            f"| {fmt(row['last_tail_avg'], 2)} | {fmt(row['last_tail_max'], 2)} "
            f"| {fmt(row['nonfinal_tail_max'], 2)} | {'ok' if row['integrity'] else 'FAIL'} |"
        )
    # Keep the compact computed-style evidence near the table without
    # duplicating every variant's full CSS declaration.
    for variant in ("justify", "justify-pretty", "justify-balance", "justify-hyph4", "justify-hyph6", "justify-inter-word"):
        c = rows[variant]["computed"]
        print(
            f"computed {variant}: text-align={c['text-align']}, text-wrap={c['text-wrap']}, "
            f"hyphens={c['hyphens']}, hyphenate-limit-chars={c['hyphenate-limit-chars']}, "
            f"text-justify={c['text-justify']}"
        )


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--json", action="store_true", help="print full JSON measurements")
    args = parser.parse_args()

    if not FONT_PATH.is_file():
        raise SystemExit(f"Missing bundled Literata: {FONT_PATH}")
    font_sha = hashlib.sha256(FONT_PATH.read_bytes()).hexdigest()

    with sync_playwright() as playwright:
        candidates = [
            os.getenv("CHROME"),
            "/usr/bin/chromium",
            "/usr/bin/google-chrome",
        ]
        executable = next((c for c in candidates if c and Path(c).is_file()), None)
        browser = playwright.chromium.launch(
            executable_path=executable or None
        ) if executable else playwright.chromium.launch()
        context = browser.new_context(
            viewport={"width": 500, "height": 1200},
            device_scale_factor=1,
        )
        page = context.new_page()
        page_errors: list[str] = []
        page.on("pageerror", lambda error: page_errors.append(str(error)))

        def route_handler(route):
            url = route.request.url
            if url == ORIGIN + "page.html":
                return route.fulfill(content_type="text/html", body=html_page())
            if url == ORIGIN + "literata.ttf":
                return route.fulfill(
                    path=FONT_PATH, content_type="application/octet-stream"
                )
            return route.abort()

        page.route("**/*", route_handler)
        page.goto(ORIGIN + "page.html")

        full_results: dict[int, dict[str, dict]] = {}
        summaries: dict[int, dict[str, dict]] = {}
        for width in WIDTHS:
            full_results[width] = {}
            summaries[width] = {}
            for variant in VARIANTS:
                result = page.evaluate(
                    MEASURE_JS,
                    {
                        "width": width,
                        "css": css_for(variant),
                        "fontCheckText": "Проверка кириллицы",
                    },
                )
                full_results[width][variant] = result
                summaries[width][variant] = summarize(result)

        browser_version = browser.version
        browser.close()

    print(f"Chromium: {browser_version}")
    print(f"Font: {FONT_PATH.relative_to(ROOT)} sha256={font_sha}")
    print(f"Font size: {FONT_SIZE}px; line-height: 1.5; widths: {WIDTHS} px")
    print(
        "CSS supports: "
        + ", ".join(
            f"{key}={value}"
            for key, value in next(iter(full_results.values()))["justify"]["supports"].items()
        )
    )
    print(f"Page errors: {page_errors}")
    for width in WIDTHS:
        print_table(width, summaries[width])

    all_good = all(
        summary["integrity"] and summary["font_loaded"]
        for by_variant in summaries.values()
        for summary in by_variant.values()
    ) and not page_errors
    print(
        "\nOverall: "
        + ("all font/integrity checks passed" if all_good else "FAILED")
        + f"; measured {len(WIDTHS) * len(VARIANTS) * len(PARAGRAPHS)} paragraph variants."
    )
    if args.json:
        print(json.dumps(
            {"font_sha256": font_sha, "full": full_results, "summary": summaries},
            ensure_ascii=False, indent=2,
        ))
    return 0 if all_good else 1


if __name__ == "__main__":
    raise SystemExit(main())

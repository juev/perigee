#!/usr/bin/env python3
"""Build a small, deterministic Russian EPUB 3 fixture for Perigee #333.

Usage: python3 book.py OUTPUT.epub

The book is generated from stdlib-only code, contains original synthetic
prose, embeds the repository's Literata variable font (with its OFL
license), and exercises reflow across pages, a cross-file anchor link,
and a footnote with a backlink. Re-running produces byte-identical output.
"""

import hashlib
import io
import os
import re
import sys
import zipfile
from pathlib import Path
from xml.etree import ElementTree

ROOT = Path(__file__).resolve().parents[3]
FONT_PATH = ROOT / "engine/src/main/assets/crengine/fonts/Literata-Variable.ttf"
LICENSE_PATH = ROOT / "licenses/Literata.txt"

TARGET_TEXT = "Лунная пристань"
TARGET_ID = "target"
TARGET_HREF = "c2.xhtml#target"
ZIP_TIME = (2020, 1, 1, 0, 0, 0)
MODIFIED = "2020-01-01T00:00:00Z"
IDENTIFIER = "urn:uuid:6f9d8e1a-3b7c-4a52-9e64-2c1f0b8d7a33"
BOOK_TITLE = "Северный берег"
CHAPTER1_TITLE = "Глава первая. Дорога к северному морю"
CHAPTER2_TITLE = "Глава вторая. Пристань и огни"

CH1_PARAGRAPHS = [
    (
        'Автобус уходил в шесть сорок пять, когда город ещё спал<sup><a '
        'id="fnref1" href="#fn1" epub:type="noteref" role="doc-noteref">1</a></sup>: '
        "окна на первых этажах были темны, и только у пекарни на углу уже горел "
        "жёлтый свет. Водитель, пожилой мужчина в вязаной шапке, взял мой чемодан "
        "и поставил его в багажный отсек, рядом с корзинами и картонными коробками. "
        "«Сядьте справа, — посоветовал он, — там солнце и вид получше». Я послушался "
        "и до самой окраины смотрел, как за окном проплывают витрины, ещё закрытые "
        "ставни и редкие прохожие, спешащие на первую смену."
    ),
    (
        "Пассажиров набралось немного: женщина с ведром морошки, поставившая его "
        "бережно, точно стеклянное; старик в брезентовой куртке, от которого пахло "
        "дымом и рыбой; студентка с толстой папкой, прижимавшая её к груди, словно "
        "что-то живое. Автобус тронулся, дизель загудел ровно и низко, и в салоне "
        "сразу стало уютно — так бывает в ранних рейсах, когда все ещё не до конца "
        "проснулись и молчание кажется естественным. За окном поплыли окраинные "
        "дома, палисадники с георгинами, потом гаражи, потом длинный забор, за "
        "которым уже начинался сосновый лес. Женщина открыла ведро и предложила "
        "соседке попробовать ягоду; та отказалась, но улыбнулась."
    ),
    (
        "Дорога шла вдоль реки, и река была здесь неширокой, тёмной, с длинными "
        "пряслами камыша у берегов. На поворотах открывались деревни: пять-шесть "
        "домов, колодец с журавлём, лодка, перевёрнутая вверх дном на траве. "
        "Названия мелькали на указателях, и я пытался их запомнить, но они "
        "смешивались друг с другом, как смешиваются во сне лица случайных попутчиков. "
        "Чем дальше на север, тем ниже становились облака и тем чаще попадались "
        "на лугах стога, поставленные так плотно, что казались стадом. Водитель "
        "вёл машину спокойно, не торопясь, и на каждой остановке выходил размять "
        "ноги, оставляя дверь открытой."
    ),
    (
        "На почтовой станции, где мы стояли четверть часа, пахло горячим хлебом "
        "и влажным деревом. В буфете продавали чай в толстых стаканах, пирожки "
        "с капустой и варенье, налитое в банки с бумажными крышками. Старик-рыбак "
        "сел за соседний стол и рассказал, что нынче вода в море тёплая и что "
        "сельдь пошла раньше обычного; он говорил медленно, поглядывая то на "
        "меня, то в окно, и его рассказ был похож на длинную неспешную молитву. "
        "Я спросил, скоро ли покажется море. «Как переедем мост и повернём налево, "
        "так и покажется», — ответил он и добавил, что в хорошую погоду маяк "
        "видно ещё с переправы, за двадцать вёрст."
    ),
    (
        "После станции леса пошли гуще, и дорога начала подниматься. На перевале "
        "водитель остановился, ничего не сказав, и все вышли из автобуса. Ветер "
        "здесь был сильный, свежий, с запахом соли и водорослей, какого в городе "
        "не бывает никогда. Внизу, между невысоких сопок, лежало серо-синее "
        "пространство, и в нём не было видно ни одного судна. «Море, — сказала "
        "женщина с морошкой. — Каждый раз не верю, пока не увижу». Я стоял на "
        "краю обочины и думал о том, что дорога, которая ещё утром казалась "
        "длинной, на самом деле была короткой — просто мы ехали медленно и молчали."
    ),
    (
        "Водитель рассказал, что маяк поставили здесь ещё при прежних хозяевах края "
        "и что кирпич для него возили на лошадях по зимнику, а летом поднимали "
        "с баржи. «Я его мальчишкой видел, — сказал он, — он и тогда уже был "
        "старый, а всё стоит. Внизу у нас в городе говорят, что у него в стене "
        "заложено письмо, но кто его туда клал и что в нём написано, никто не "
        "знает». Женщина с морошкой заметила, что письма закладывают, чтобы "
        "возвращаться, и что её дед тоже так делал, когда уходил на промысел. "
        "Автобус между тем спустился с перевала, и мотор его стал звучать ровнее."
    ),
    (
        "Город открылся не сразу: сначала показались трубы, потом белая колокольня "
        "без креста, потом крыши, выкрашенные суриком, и только затем — гавань. "
        "Вода в ней стояла спокойная, почти чёрная, и в ней отражались мачты, "
        "борта лодок и облака, вытянутые в длинные полосы. Автобус проехал по "
        "набережной, где на верёвках сушились сети, и остановился у площади. "
        "Дома здесь были невысокие, в два этажа, с резными наличниками и "
        "ставнями; на некоторых ставнях ещё сохранилась голубая краска. Воздух "
        "после города казался удивительно чистым и немного колючим на языке."
    ),
    (
        "Я устроился в маленькой гостинице на углу — три комнаты, общая кухня "
        "с чугунной печью и часы с кукушкой, которые отставали на четверть часа. "
        "Хозяйка, немолодая женщина в ситцевом платье, налила мне чаю с дымком "
        "и посоветовала вечером непременно спуститься к воде: «У нас там вечером "
        "совсем другой город, не такой, что днём». Я не стал расспрашивать, что "
        "она имеет в виду, и она, видимо, это оценила. О том, что я увидел "
        'на этой пристани после заката, рассказывается <a href="' + TARGET_HREF
        + '">во второй главе</a>: там всё описано по свежей памяти, с теми '
        "словами, которые тогда пришли в голову."
    ),
]

CH1_FOOTNOTE = (
    "Расписание на этой ветке меняли дважды в год — перед навигацией и после "
    "неё; впрочем, водители всё равно ориентировались на погоду, а не на бумагу."
)

CH2_PARAGRAPHS = [
    (
        "Вечер опустился тихо, без сумерек: солнце село за длинную сопку, и сразу "
        "стали заметны огни. В гостинице пахло подгоревшим молоком и сухими "
        "травами, а на улице — рыбой, смолой и дымом от печных труб. Ставни "
        "в домах закрывали по очереди, будто кто-то невидимый обходил улицу "
        "и запирал окна. На площади уже не было никого, кроме двух мальчишек, "
        "игравших в камешки у фонаря, да собаки, которая спала, положив голову "
        "на лапы. Город, днём суетливый и деловой, теперь казался декорацией "
        "к пьесе, которую все давно выучили наизусть."
    ),
    (
        "Я пошёл неспешно, разглядывая вывески. На одной, жестяной, с облупившейся "
        "эмалью, значилось «Рыба и дичь», хотя дверь была заколочена и на ней "
        "висел замок с длинной дужкой. На другой, написанной от руки, — «Приём "
        "стеклотары по вторникам». Под окном сидела кошка, белая с рыжими "
        "пятнами, и при моём приближении не пошевелилась. Часы на пожарной "
        "каланче пробили девять, и звук разошёлся над крышами медленно, будто "
        "нехотя. Я свернул в переулок, который, если верить плану в гостинице, "
        "должен был вывести прямо к воде."
    ),
    (
        "Переулок действительно вывел к спуску. У перил стоял старик в длинном "
        "плаще и чинил сеть, подвесив её на столб: пальцы его двигались быстро "
        "и уверенно, а сам он смотрел не на работу, а куда-то на середину залива. "
        "Разговорились. Он сказал, что рыбачит здесь с двенадцати лет, что "
        "деревянные сваи у берега меняли трижды и что нынешняя молодёжь не "
        "понимает, зачем в лодке должен быть запасной вёсельный штырь. «Ты "
        "посмотри на воду, — сказал он, — она ведь не просто вода. Она всё "
        "помнит». Я не знал, что ответить, и молчал, а он продолжал перебирать "
        "ячейки, и его тень на бетоне становилась длиннее."
    ),
    (
        "Мы спустились по узкой лестнице, выложенной бетонными плитами, и вышли "
        "на деревянный настил, который тянулся вдоль берега шагов на двести. "
        "Старик шёл впереди, не глядя под ноги, и рассказывал, как в позапрошлом "
        "году здесь сорвало штормом три лодки и как потом всей улицей их искали "
        "до рассвета. У одного из столбов он наклонился, вынул из щели тёмную "
        "от времени бумажку и переложил её в карман плаща — я не спросил, что "
        "это, а он не объяснил. Внизу, у самой воды, было теплее, чем наверху, "
        "и пахло тиной и старым деревом."
    ),
    (
        'Лунная пристань — так в городе называли деревянный настил у самого '
        "мола, куда швартовались небольшие шлюпки и рыбацкие лодки. Название "
        "родилось, должно быть, оттого, что по вечерам вода в этом месте "
        "становилась особенно спокойной и отражала всё, что было на небе, до "
        "последней звезды. Доски настила были старые, серые от соли, с широкими "
        "щелями, в которых поблёскивала вода, и при каждом шаге они отзывались "
        "глухим деревянным звуком, как будто отвечали на приветствие. Здесь "
        "пахло не рыбой, а мокрым камнем и далёким дымом, и ветер здесь был "
        "тише, чем наверху, в городе."
    ),
    (
        "Лодки спали, привалившись бортами к сваям; одна из них, тёмно-зелёная, "
        "с облупившейся надписью на носу, была накрыта брезентом, и под ним "
        "что-то тихо постукивало в такт волне. У третьей лодки горел фонарь "
        "на аккумуляторе, и его свет лежал на воде жёлтым пятном, в котором "
        "вились мальки. На дальнем краю деревянного настила двое курили и "
        "говорили о ценах на горючее, их голоса доносились обрывками, и "
        "казалось, что это говорят не они, а сам воздух. Я сел на перевёрнутый "
        "ящик и долго смотрел, как вода поднимается и опускается между досками, "
        "и постепенно всё вокруг наполнилось ровным, успокаивающим шумом."
    ),
    (
        "Когда я вернулся в гостиницу, часы с кукушкой показывали половину "
        "двенадцатого, хотя на самом деле было, наверное, меньше. Хозяйка ещё "
        "не спала: в её комнате горела лампа под зелёным абажуром, и на столе "
        "лежала раскрытая книга с закладкой из фольги. Она поставила чайник, "
        "и мы выпили по второй чашке, уже без разговоров, слушая, как за окном "
        "ветер перебирает водосточный желоб. Я поднялся к себе, открыл окно "
        "и увидел вдалеке на мысу свет маяка: луч медленно поворачивался, "
        "выхватывая из темноты то воду, то камни, то край облака, и мне "
        "показалось, что я всё ещё слышу под ногами тот деревянный настил."
    ),
    (
        "Утром автобус обратного рейса отправлялся в девять с минутами. Я вышел "
        "из гостиницы с ещё тёплым чемоданом и по дороге на площадь в последний "
        "раз спустился к воде. Солнце только поднималось, и вода была светлая, "
        "почти белая у берега; чайки сидели рядами на сваях, втянув головы "
        "в перья. Старик со своим плащом уже был на месте и, завидев меня, "
        "поднял руку. «Приезжай в сентябре, — сказал он, — тут тогда особенно "
        "хорошо». Я пообещал и, кажется, не соврал. Обещания, данные на берегу "
        "моря, вообще трудно нарушить: слишком многое о них напоминает."
    ),
]


def build_ch1():
    paras = []
    for i, raw in enumerate(CH1_PARAGRAPHS):
        cls = ' class="first"' if i == 0 else ""
        paras.append(f"      <p{cls}>{raw}</p>")
    footnote = (
        '      <aside class="footnote" id="fn1" epub:type="footnote" '
        'role="doc-footnote">\n'
        '        <p><span class="fn-num">1.</span> '
        + CH1_FOOTNOTE
        + ' <a class="backlink" href="#fnref1" role="doc-backlink" '
        'aria-label="Вернуться к тексту">↩</a></p>\n'
        "      </aside>"
    )
    body = "\n".join(paras) + "\n" + footnote
    return (
        '<?xml version="1.0" encoding="UTF-8"?>\n'
        "<!DOCTYPE html>\n"
        '<html xmlns="http://www.w3.org/1999/xhtml" '
        'xmlns:epub="http://www.idpf.org/2007/ops" lang="ru" xml:lang="ru">\n'
        "<head>\n"
        '  <meta charset="utf-8"/>\n'
        f"  <title>{CHAPTER1_TITLE}</title>\n"
        '  <link rel="stylesheet" type="text/css" href="style.css"/>\n'
        "</head>\n"
        "<body>\n"
        '  <section class="chapter" epub:type="chapter" role="doc-chapter">\n'
        f"    <h1>{CHAPTER1_TITLE}</h1>\n"
        f"{body}\n"
        "  </section>\n"
        "</body>\n"
        "</html>\n"
    )


def build_ch2():
    paras = []
    for i, raw in enumerate(CH2_PARAGRAPHS):
        cls = ' class="first"' if i == 0 else ""
        pid = f' id="{TARGET_ID}"' if raw.startswith(TARGET_TEXT + " ") else ""
        paras.append(f"      <p{pid}{cls}>{raw}</p>")
    body = "\n".join(paras)
    return (
        '<?xml version="1.0" encoding="UTF-8"?>\n'
        "<!DOCTYPE html>\n"
        '<html xmlns="http://www.w3.org/1999/xhtml" '
        'xmlns:epub="http://www.idpf.org/2007/ops" lang="ru" xml:lang="ru">\n'
        "<head>\n"
        '  <meta charset="utf-8"/>\n'
        f"  <title>{CHAPTER2_TITLE}</title>\n"
        '  <link rel="stylesheet" type="text/css" href="style.css"/>\n'
        "</head>\n"
        "<body>\n"
        '  <section class="chapter" epub:type="chapter" role="doc-chapter">\n'
        f"    <h1>{CHAPTER2_TITLE}</h1>\n"
        f"{body}\n"
        "  </section>\n"
        "</body>\n"
        "</html>\n"
    )


def build_nav():
    return (
        '<?xml version="1.0" encoding="UTF-8"?>\n'
        "<!DOCTYPE html>\n"
        '<html xmlns="http://www.w3.org/1999/xhtml" '
        'xmlns:epub="http://www.idpf.org/2007/ops" lang="ru" xml:lang="ru">\n'
        "<head>\n"
        '  <meta charset="utf-8"/>\n'
        "  <title>Содержание</title>\n"
        '  <link rel="stylesheet" type="text/css" href="style.css"/>\n'
        "</head>\n"
        "<body>\n"
        '  <nav epub:type="toc" role="doc-toc" id="toc">\n'
        "    <h1>Содержание</h1>\n"
        "    <ol>\n"
        f'      <li><a href="c1.xhtml">{CHAPTER1_TITLE}</a></li>\n'
        f'      <li><a href="c2.xhtml">{CHAPTER2_TITLE}</a></li>\n'
        "    </ol>\n"
        "  </nav>\n"
        "</body>\n"
        "</html>\n"
    )


def build_css():
    return """@font-face {
  font-family: "Literata";
  font-style: normal;
  font-weight: 100 900;
  src: url("fonts/Literata-Variable.ttf") format("truetype");
}

html {
  font-size: 100%;
}

body {
  font-family: "Literata", Georgia, serif;
  font-weight: 400;
  line-height: 1.55;
  margin: 0 5%;
  padding: 0;
  color: #1c1b19;
  background-color: #fdfcf8;
  text-align: justify;
  hyphens: auto;
  widows: 2;
  orphans: 2;
}

h1 {
  font-size: 1.45em;
  font-weight: 700;
  line-height: 1.2;
  text-align: left;
  margin: 1.2em 0 1em;
  color: #22201c;
}

p {
  margin: 0;
  text-indent: 1.25em;
}

p.first {
  text-indent: 0;
}

a {
  color: #34506b;
  text-decoration: underline;
}

sup {
  font-size: 0.72em;
  line-height: 0;
  vertical-align: super;
}

aside.footnote {
  margin-top: 2em;
  padding-top: 0.6em;
  border-top: 1px solid #b5aea0;
  font-size: 0.86em;
  line-height: 1.45;
  text-align: left;
  color: #3a3731;
}

aside.footnote p {
  text-indent: 0;
}

.fn-num {
  font-weight: 700;
}

a.backlink {
  text-decoration: none;
  white-space: nowrap;
  margin-left: 0.2em;
}

nav#toc ol {
  list-style: none;
  margin: 0;
  padding: 0;
}

nav#toc li {
  margin: 0.6em 0;
  text-align: left;
}
"""


def build_opf():
    return (
        '<?xml version="1.0" encoding="UTF-8"?>\n'
        '<package xmlns="http://www.idpf.org/2007/opf" version="3.0" '
        'unique-identifier="pub-id" xml:lang="ru">\n'
        '  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">\n'
        f'    <dc:identifier id="pub-id">{IDENTIFIER}</dc:identifier>\n'
        f"    <dc:title>{BOOK_TITLE}</dc:title>\n"
        "    <dc:language>ru</dc:language>\n"
        "    <dc:rights>Шрифт Literata распространяется по лицензии SIL Open "
        "Font License 1.1; текст лицензии находится в файле "
        "licenses/Literata.txt.</dc:rights>\n"
        f'    <meta property="dcterms:modified">{MODIFIED}</meta>\n'
        "  </metadata>\n"
        "  <manifest>\n"
        '    <item id="nav" href="nav.xhtml" '
        'media-type="application/xhtml+xml" properties="nav"/>\n'
        '    <item id="css" href="style.css" media-type="text/css"/>\n'
        '    <item id="c1" href="c1.xhtml" media-type="application/xhtml+xml"/>\n'
        '    <item id="c2" href="c2.xhtml" media-type="application/xhtml+xml"/>\n'
        '    <item id="font" href="fonts/Literata-Variable.ttf" '
        'media-type="font/ttf"/>\n'
        '    <item id="font-license" href="licenses/Literata.txt" '
        'media-type="text/plain"/>\n'
        "  </manifest>\n"
        "  <spine>\n"
        '    <itemref idref="c1"/>\n'
        '    <itemref idref="c2"/>\n'
        "  </spine>\n"
        "</package>\n"
    )


def build_container():
    return (
        '<?xml version="1.0" encoding="UTF-8"?>\n'
        '<container version="1.0" '
        'xmlns="urn:oasis:names:tc:opendocument:xmlns:container">\n'
        "  <rootfiles>\n"
        '    <rootfile full-path="OEBPS/content.opf" '
        'media-type="application/oebps-package+xml"/>\n'
        "  </rootfiles>\n"
        "</container>\n"
    )


def strip_tags(markup):
    text = re.sub(r"<[^>]+>", "", markup)
    return text.replace("&nbsp;", " ")


def add_entry(zf, name, data, compress=zipfile.ZIP_DEFLATED):
    info = zipfile.ZipInfo(name, date_time=ZIP_TIME)
    info.compress_type = compress
    info.create_system = 3
    info.external_attr = (0o100644 & 0xFFFF) << 16
    if isinstance(data, str):
        data = data.encode("utf-8")
    if compress == zipfile.ZIP_DEFLATED:
        zf.writestr(info, data, compress_type=compress, compresslevel=9)
    else:
        zf.writestr(info, data, compress_type=compress)


def build_parts():
    for path in (FONT_PATH, LICENSE_PATH):
        assert path.is_file(), f"missing repo asset: {path}"
    return {
        "nav": build_nav(),
        "ch1": build_ch1(),
        "ch2": build_ch2(),
        "css": build_css(),
        "opf": build_opf(),
        "license_text": LICENSE_PATH.read_text(encoding="utf-8"),
        "font_bytes": FONT_PATH.read_bytes(),
    }


def check(parts):
    """Sanity-check the assembled text and metadata before writing the ZIP."""
    ch1, ch2, nav = parts["ch1"], parts["ch2"], parts["nav"]
    css, opf = parts["css"], parts["opf"]

    assert CH1_PARAGRAPHS[0].count('href="#fn1"') == 1
    assert re.search(r'<a id="fnref1" href="#fn1"[^>]*>1</a>', ch1), (
        "footnote reference missing"
    )
    assert 'aside class="footnote" id="fn1" epub:type="footnote"' in ch1
    assert 'href="#fnref1" role="doc-backlink"' in ch1
    assert ch1.index('href="#fn1"') < ch1.index("Пассажиров набралось")
    assert ch1.index('id="fn1"') > ch1.index("О том, что я увидел")

    assert f'href="{TARGET_HREF}"' in ch1, "cross-file link missing in ch1"
    assert TARGET_TEXT not in strip_tags(ch1), "target text leaked into ch1"
    assert ch2.count(f'id="{TARGET_ID}"') == 1, "target id must be unique"
    assert ch2.count(TARGET_TEXT) == 1, "target text must be unique in ch2"
    assert (ch1 + ch2 + nav).count(TARGET_TEXT) == 1, "target text must be unique"
    assert f'<p id="{TARGET_ID}">{TARGET_TEXT} ' in ch2, (
        "target paragraph must start with target text"
    )
    assert f"#{TARGET_ID}" in ch1, "anchor fragment missing from cross-file link"
    assert 'href="c2.xhtml"' in nav and 'href="c1.xhtml"' in nav

    target_paragraph = ch2.split(f'<p id="{TARGET_ID}">', 1)[1].split("</p>", 1)[0]
    assert len(strip_tags(target_paragraph)) > 200
    c2_plain = strip_tags(ch2)
    start = c2_plain.index(TARGET_TEXT)
    total = len(c2_plain)
    ratio_start = start / total
    ratio_mid = (start + len(TARGET_TEXT) / 2) / total
    assert 0.35 <= ratio_start <= 0.55, f"target too far from middle: {ratio_start:.2f}"
    assert 0.40 <= ratio_mid <= 0.60, f"target middle offset: {ratio_mid:.2f}"

    for name, xhtml in (("c1", ch1), ("c2", ch2), ("nav", nav)):
        body = xhtml.split("<body>", 1)[1]
        assert 'lang="ru"' in xhtml and 'xml:lang="ru"' in xhtml, f"{name}: lang"
        assert "<script" not in xhtml.lower(), f"script in {name}"
        assert "javascript:" not in xhtml.lower(), f"js URI in {name}"
        assert not re.search(r"https?://", body), f"external URL in {name}"
        assert 'href="style.css"' in xhtml, f"{name}: stylesheet link"
    assert "<script" not in css.lower() and "http" not in css.lower()

    assert len(strip_tags(ch1).strip()) > 4300, "chapter 1 too short"
    assert len(strip_tags(ch2).strip()) > 4300, "chapter 2 too short"

    license_text = parts["license_text"]
    assert "SIL Open Font License" in license_text
    assert "Literata" in license_text
    assert '@font-face' in css and 'url("fonts/Literata-Variable.ttf")' in css
    assert 'media-type="font/ttf"' in opf
    assert 'href="fonts/Literata-Variable.ttf"' in opf
    assert 'href="licenses/Literata.txt"' in opf
    font_bytes = parts["font_bytes"]
    assert font_bytes[:4] in (b"\x00\x01\x00\x00", b"OTTO", b"true", b"ttcf")
    assert len(font_bytes) == FONT_PATH.stat().st_size
    assert TARGET_TEXT not in opf
    return ratio_start, ratio_mid


def book_entries(parts):
    return [
        ("mimetype", b"application/epub+zip", zipfile.ZIP_STORED),
        ("META-INF/container.xml", build_container(), zipfile.ZIP_DEFLATED),
        ("OEBPS/content.opf", parts["opf"], zipfile.ZIP_DEFLATED),
        ("OEBPS/nav.xhtml", parts["nav"], zipfile.ZIP_DEFLATED),
        ("OEBPS/c1.xhtml", parts["ch1"], zipfile.ZIP_DEFLATED),
        ("OEBPS/c2.xhtml", parts["ch2"], zipfile.ZIP_DEFLATED),
        ("OEBPS/style.css", parts["css"], zipfile.ZIP_DEFLATED),
        (
            "OEBPS/fonts/Literata-Variable.ttf",
            parts["font_bytes"],
            zipfile.ZIP_DEFLATED,
        ),
        ("OEBPS/licenses/Literata.txt", parts["license_text"], zipfile.ZIP_DEFLATED),
    ]


def build_epub(entries):
    with io.BytesIO() as buf:
        with zipfile.ZipFile(buf, "w") as zf:
            for name, data, compress in entries:
                add_entry(zf, name, data, compress)
        return buf.getvalue()


def verify_written_epub(out_path, parts):
    with zipfile.ZipFile(out_path) as zf:
        assert zf.testzip() is None, "corrupt ZIP"
        names = zf.namelist()
        assert names[0] == "mimetype"
        assert zf.getinfo("mimetype").compress_type == zipfile.ZIP_STORED
        assert zf.read("mimetype") == b"application/epub+zip"
        assert zf.read("OEBPS/fonts/Literata-Variable.ttf") == parts["font_bytes"]
        assert (
            zf.read("OEBPS/licenses/Literata.txt")
            == parts["license_text"].encode("utf-8")
        )

        parsed = {}
        for name in names:
            if name.endswith((".xhtml", ".opf", ".xml")):
                parsed[name] = ElementTree.fromstring(zf.read(name))

        container = parsed["META-INF/container.xml"]
        rootfile = next(
            el
            for el in container.iter()
            if el.tag.endswith("rootfile")
        )
        assert rootfile.get("full-path") == "OEBPS/content.opf"
        assert rootfile.get("media-type") == "application/oebps-package+xml"

        opf = parsed["OEBPS/content.opf"]
        ns = {"opf": "http://www.idpf.org/2007/opf"}
        items = opf.findall(".//opf:manifest/opf:item", ns)
        hrefs = {item.get("href") for item in items}
        ids = {item.get("id") for item in items}
        assert "nav.xhtml" in hrefs
        assert any(item.get("properties") == "nav" for item in items)
        for href in hrefs:
            assert f"OEBPS/{href}" in names, f"manifest item missing: {href}"
        itemrefs = opf.findall(".//opf:spine/opf:itemref", ns)
        assert [el.get("idref") for el in itemrefs] == ["c1", "c2"]
        assert all(el.get("idref") in ids for el in itemrefs)

        expected = {name for name, _, _ in book_entries(parts)}
        assert set(names) == expected


def main(argv):
    if len(argv) != 2:
        print(f"usage: {os.path.basename(argv[0])} OUTPUT.epub", file=sys.stderr)
        return 2
    out_path = Path(argv[1])
    parts = build_parts()
    ratio_start, ratio_mid = check(parts)
    entries = book_entries(parts)
    first = build_epub(entries)
    second = build_epub(entries)
    assert first == second, "output is not deterministic"
    out_path.parent.mkdir(parents=True, exist_ok=True)
    out_path.write_bytes(first)
    verify_written_epub(out_path, parts)

    digest = hashlib.sha256(first).hexdigest()
    print(f"wrote {out_path} ({len(first)} bytes, sha256 {digest[:16]}…)")
    print(
        f"target anchor: OEBPS/c1.xhtml -> OEBPS/c2.xhtml#{TARGET_ID}; "
        f"target paragraph at {ratio_start:.0%}–{ratio_mid:.0%} of chapter 2"
    )
    print(
        "footnote: OEBPS/c1.xhtml #fnref1 -> #fn1, backlink #fn1 -> #fnref1"
    )
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))

"""Compare translated app resources with the English source before Android fallback."""

import re
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path

RES = Path(__file__).resolve().parents[2] / "app/src/main/res"
QUANTITIES = {
    "b+zh+Hans": {"other"},
    "es": {"one", "many", "other"},
    "hi": {"one", "other"},
    "in": {"other"},
    "pt-rBR": {"one", "many", "other"},
    "ru": {"one", "few", "many", "other"},
}
FORMAT = re.compile(r"%%|%(?:\d+\$)?[a-zA-Z]")


class InterfaceLocalesTest(unittest.TestCase):
    def resources(self, directory, source=False):
        entries = {}
        for file in sorted((RES / directory).glob("*.xml")):
            for node in ET.parse(file).getroot():
                if node.tag not in {"string", "plurals"}:
                    continue
                if source and node.get("translatable") == "false":
                    continue
                key = node.tag, node.attrib["name"]
                self.assertNotIn(key, entries, directory)
                entries[key] = node
        return entries

    def test_keys_plural_categories_and_formats_match(self):
        english = self.resources("values", source=True)
        for locale, quantities in QUANTITIES.items():
            with self.subTest(locale=locale):
                translated = self.resources(f"values-{locale}")
                self.assertEqual(translated.keys(), english.keys())
                for key, original in english.items():
                    entry = translated[key]
                    if original.tag == "plurals":
                        self.assertCountEqual([item.attrib["quantity"] for item in entry], quantities, key)
                        pairs = ((original.find(f"item[@quantity='{item.attrib['quantity']}']"), item) for item in entry)
                    else:
                        pairs = [(original, entry)]
                    for source, target in pairs:
                        if source is None:
                            source = original.find("item[@quantity='other']")
                        text = "".join(target.itertext())
                        self.assertTrue(text.strip(), (locale, key))
                        self.assertCountEqual(FORMAT.findall(text), FORMAT.findall("".join(source.itertext())), (locale, key))

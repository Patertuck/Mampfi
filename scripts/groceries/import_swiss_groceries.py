"""Build the bundled grocery catalog using only Python's standard library.

Default input is the checked-in, attributed extract of the official generic-food
sheet. --xlsx refreshes that extract from a locally downloaded official workbook.
Every included food retains its source IDs in catalog-review.csv.
"""
import argparse
import csv
import hashlib
import json
from pathlib import Path
import re
import xml.etree.ElementTree as ET
import zipfile

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent.parent
SNAPSHOT = HERE / "swiss-foods-v7.1.json"
OUTPUT = ROOT / "androidApp/src/main/java/ch/mampfi/app/data/SwissGroceryData.kt"
SOURCE = "https://naehrwertdaten.ch/wp-content/uploads/2026/07/Schweizer_Nahrwertdatenbank.xlsx"


def extract(path):
    ns = {"s": "http://schemas.openxmlformats.org/spreadsheetml/2006/main"}
    with zipfile.ZipFile(path) as book:
        strings = ["".join(x.itertext()) for x in ET.fromstring(book.read("xl/sharedStrings.xml")).findall("s:si", ns)]
        # Resolve the named sheet, rather than relying on its position.
        sheets = ET.fromstring(book.read("xl/workbook.xml"))
        sheet = next(s for s in sheets.findall("s:sheets/s:sheet", ns) if s.attrib["name"] == "Generische Lebensmittel")
        rel_id = sheet.attrib["{http://schemas.openxmlformats.org/officeDocument/2006/relationships}id"]
        relationships = ET.fromstring(book.read("xl/_rels/workbook.xml.rels"))
        target = next(r.attrib["Target"] for r in relationships if r.attrib["Id"] == rel_id)
        target = target.lstrip("/") if target.startswith("/") else "xl/" + target
        rows = []
        for row in ET.fromstring(book.read(target)).findall("s:sheetData/s:row", ns):
            values = {}
            for cell in row.findall("s:c", ns):
                value = cell.find("s:v", ns)
                if value is not None:
                    values[re.sub(r"\d", "", cell.attrib["r"])] = strings[int(value.text)] if cell.attrib.get("t") == "s" else value.text
            if values.get("A", "").isdigit() and "D" in values and "F" in values:
                rows.append(dict(id=values["A"], name=values["D"].strip(), synonyms=values.get("E", ""), category=values["F"]))
    return dict(source=SOURCE, version="7.1 (01.07.2026)", sha256=hashlib.sha256(path.read_bytes()).hexdigest(), rows=rows)


def category_for(row):
    name, category = row["name"].lower(), row["category"]
    if "Gerichte/" in category or "Speziallebensmittel/" in category or ("zubereitet" in name and "Getränke/" not in category):
        return None
    if "tiefgekühlt" in name or "tiefgekühlt" in category or "/Glacen" in category:
        return "FROZEN"
    if "Getränke/" in category or "/Fruchtsäfte" in category or "/Gemüsesäfte" in category:
        return "DRINKS"
    if category.startswith("Früchte/"):
        return "FRUIT"
    if category.startswith("Gemüse/"):
        if name.startswith("tomatenpüree") or ("/Kräuter" in category and "getrocknet" in name):
            return "SPICES_SAUCES"
        return "VEGETABLES"
    if category.startswith("Milch und Milchprodukte/") or category == "Eier":
        return "DAIRY_EGGS"
    if category.startswith(("Fleisch", "Fisch")):
        return "MEAT_FISH"
    if category.startswith("Brote, Flocken"):
        return "BAKERY" if "/Brote und Brotwaren" in category or "/Knäckebrote" in category else "PANTRY"
    if category.startswith("Getreideprodukte"):
        if "/Kartoffeln" in category:
            return "VEGETABLES"
        return "CHILLED" if "/Teige" in category else "PANTRY"
    if category.startswith("Nüsse, Samen"):
        return "FRUIT" if name.startswith("avocado") else "PANTRY"
    if category.startswith("Pflanzliche Proteinlieferanten"):
        return "DAIRY_EGGS" if "/Pflanzliche Getränke" in category or "/Alternativen zu Milchprodukten" in category else "CHILLED"
    if category.startswith("Fette und Öle/"):
        return "DAIRY_EGGS" if "/Rahm" in category or "butter" in name or "margarine" in name else "SPICES_SAUCES"
    if category.startswith("Süssigkeiten/"):
        return "PANTRY" if "/Zucker und Süssstoffe" in category else "SWEETS_SNACKS"
    if category.startswith("Salzige Snacks/"):
        return "SWEETS_SNACKS"
    if category.startswith("Verschiedenes/"):
        if any(x in category for x in ("/Backzutaten", "/Hefe", "/Gelier- und Bindemittel")):
            return "PANTRY"
        return "CHILLED" if "/Aufstriche" in category else "SPICES_SAUCES"
    raise ValueError(f"Unmapped source category: {row}")


def grocery_name(name):
    # Nutrition/preparation qualifiers are not separate shopping products.
    name = re.sub(r"\([^)]*\)", "", name)
    parts = [p.strip() for p in name.split(",")]
    preparation = re.compile(r'^(roh|gekocht|gegart|gedämpft|gedünstet|gebraten|geröstet|gebacken|ungebacken|aufgewärmt|abgetropft|nicht abgetropft|geschält|ungeschält|geschmort|festgekocht|weichgekocht|paniert|frittiert|hausgemacht|pasteurisiert|UHT|standardisiert|vollfett|halbfett|viertelfett|mager|teilentrahmt|entrahmt|gezuckert|ungezuckert|trocken$|zubereitet|im Ofen |im Wasser |"medium"|"rare"|"well done"|ohne |mit Süssungsmittel|mit Calcium|nature mit Calcium|\d|Typ )', re.I)
    kept = [parts[0]] + [p for p in parts[1:] if p and not preparation.match(p)]
    name = ", ".join(kept)
    name = re.sub(r'\s+"(medium|rare|well done)"', '', name)
    name = re.sub(r"\s+", " ", name).strip(" ,")
    # These storage forms must survive collapsing raw/cooked variants.
    if "konserve" in name.lower():
        name = re.sub(r",?\s*Konserve", "", name, flags=re.I).strip(" ,")
    return name


def build(snapshot):
    overrides = json.loads((HERE / "reviewed-overrides.json").read_text(encoding="utf-8"))
    groups = {}
    decisions = []
    for row in snapshot["rows"]:
        category = category_for(row)
        override = overrides.get(row["id"], {})
        if override.get("exclude") or category is None:
            decisions.append([row["id"], row["name"], row["category"], "", "", override.get("reason", "Prepared dish or supplement")])
            continue
        name = grocery_name(row["name"])
        lower = row["name"].lower()
        if "/Hülsenfrüchte" in row["category"] and "getrocknet" not in name and "konserve" not in lower:
            name += ", getrocknet"
        if "konserve" in lower:
            name += " (Konserve)"
        if "tiefgekühlt" in lower:
            name = re.sub(r",?\s*tiefgekühlt", "", name, flags=re.I) + " (tiefgekühlt)"
        name = override.get("name", name)
        category = override.get("category", category)
        key = name.casefold()
        item = groups.setdefault(key, dict(name=name, category=category, aliases=set(), ids=[]))
        if item["category"] != category:
            raise ValueError(f"Conflicting mapping for {name}: {item['category']} / {category}; add a reviewed override")
        item["ids"].append(row["id"])
        # Keep source synonyms and alternate cleaned names, including umlauts.
        for alias in row["synonyms"].split(";") + override.get("aliases", []):
            alias = grocery_name(alias)
            if alias and alias.casefold() != key:
                item["aliases"].add(alias)
        cleaned = grocery_name(row["name"])
        if cleaned.casefold() != key and not any(x in lower for x in ("konserve", "tiefgekühlt", "getrocknet")):
            item["aliases"].add(cleaned)
        decisions.append([row["id"], row["name"], row["category"], name, category, override.get("reason", "Category mapping and preparation normalization")])
    return sorted(groups.values(), key=lambda r: r["name"].casefold()), decisions


def generate(snapshot):
    items, decisions = build(snapshot)
    lines = []
    keys = set()
    for item in items:
        # Retain the original manual-key convention so already-added entries merge.
        key = re.sub(r"[^a-z0-9äöüéèà]+", "-", item["name"].lower()).strip("-")
        if key in keys:
            raise ValueError(f"Duplicate grocery key: {key}; merge the names in reviewed-overrides.json")
        keys.add(key)
        aliases = "|".join(sorted(item["aliases"], key=str.casefold))
        fields = [key, item["name"], item["category"], aliases]
        assert all(not any(c in f for c in ("\t", "\n", '"""', '$')) for f in fields), fields
        lines.append("\t".join(fields))
    chunks = ["\n".join(lines[i:i+80]) for i in range(0, len(lines), 80)]
    output = "// Generated by scripts/groceries/import_swiss_groceries.py. Do not edit.\n"
    output += "// Source: BLV, Schweizer Nährwertdatenbank V " + snapshot["version"] + ".\n"
    output += "// " + SOURCE + "\npackage ch.mampfi.app.data\n\n"
    output += 'internal val swissGroceryRows = listOf(\n' + ",\n".join('    """' + c + '"""' for c in chunks) + '\n)\n'
    OUTPUT.write_text(output, encoding="utf-8", newline="\n")
    with (HERE / "catalog-review.csv").open("w", encoding="utf-8", newline="") as f:
        writer = csv.writer(f, lineterminator="\n")
        writer.writerow(["source_id", "source_name", "source_category", "grocery_name", "grocery_category", "decision"])
        writer.writerows(decisions)
    print(f"{len(snapshot['rows'])} source rows -> {len(items)} groceries; {sum(not r[3] for r in decisions)} excluded")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--xlsx", type=Path, help="Refresh source snapshot from an official V7.1 workbook")
    args = parser.parse_args()
    if args.xlsx:
        SNAPSHOT.write_text(json.dumps(extract(args.xlsx), ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    generate(json.loads(SNAPSHOT.read_text(encoding="utf-8")))

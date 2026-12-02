# Offline grocery catalog

Source: **Bundesamt für Lebensmittelsicherheit und Veterinärwesen BLV,
Schweizer Nährwertdatenbank, V7.1 (01.07.2026)**.

- Official download and reuse terms: https://www.naehrwertdaten.ch/de/downloads/
- Workbook: https://naehrwertdaten.ch/wp-content/uploads/2026/07/Schweizer_Nahrwertdatenbank.xlsx
- Reuse, including commercial reuse, is allowed with source attribution.
  Attribution is also displayed in Mampfi's settings.

`swiss-foods-v7.1.json` is an extract of IDs, German names, synonyms and categories
from **Generische Lebensmittel**, with the workbook SHA-256. No branded sheet or
nutrition values are imported. `catalog-review.csv` records the inclusion,
normalized grocery name, category and decision for every source row.

Run from the repository root (Python 3, standard library only):

```powershell
python scripts/groceries/import_swiss_groceries.py
python -m unittest discover -s scripts/groceries -p "test_*.py"
```

To re-extract the same version from a downloaded workbook:

```powershell
python scripts/groceries/import_swiss_groceries.py --xlsx C:/path/to/Schweizer_Nahrwertdatenbank.xlsx
```

The generator writes `SwissGroceryData.kt` and the review CSV deterministically.
The app never downloads this database at runtime. Future database versions require
review of names, categories, source/version metadata and exceptions before release.

## Shopping categories and normalization

Fruit maps to Obst; vegetables to Gemüse; dairy and eggs to Milch & Eier;
meat/sausage/fish to Fleisch & Fisch. Bread maps to Brot & Backwaren, oats/cereals,
grains, flour, pulses and nuts to Vorräte, and refrigerated dough to Kühlregal.
Drinks and juices map to Getränke. Sweets and salty snacks map to Süsses & Snacks.
Explicitly frozen foods and ice cream map to Tiefkühlprodukte.

Exceptions reviewed in `reviewed-overrides.json` include avocado (Obst), potatoes
(Gemüse), honey/sugar and peanut butter (Vorräte), cocoa butter (Vorräte),
butter/cream/margarine and plant dairy alternatives (Milch & Eier), oils/dressings
and tomato concentrate (Gewürze & Saucen), hummus/guacamole/tzatziki and fresh
filled pasta (Kühlregal), and dry textured soy (Vorräte). Fresh herbs map to Gemüse;
dried herbs to Gewürze & Saucen. Household products are outside this source.

Source Gerichte and supplements are excluded, along with prepared meals identified
outside those groups. Cooking, draining, peeling, heat treatment, nutrition averages
and doneness do not create separate groceries. Canned, dried, pickled, smoked and
frozen forms remain distinct. Cooked dry pulses and rice/pasta refer to the same
shopping ingredient as their uncooked form. Common names such as Tomaten, Milch,
Eier, Butter and Rahm have explicit reviewed merges. Source synonyms remain searchable.

Catalog keys follow the existing `manual:<name-slug>` convention. Saved products
keep their identifiers and chosen categories and take precedence on exact name/key
collisions. Import normalization never rewrites existing groceries.

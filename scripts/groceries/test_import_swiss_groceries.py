import json
import unittest
import import_swiss_groceries as importer


class SwissImportTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.snapshot = json.loads(importer.SNAPSHOT.read_text(encoding="utf-8"))
        cls.items, cls.decisions = importer.build(cls.snapshot)
        cls.by_name = {r["name"]: r for r in cls.items}

    def test_every_source_row_has_a_traceable_decision(self):
        self.assertEqual(len(self.snapshot["rows"]), len(self.decisions))
        self.assertEqual({r["id"] for r in self.snapshot["rows"]}, {r[0] for r in self.decisions})
        self.assertTrue(all(r["category"] != "OTHER" for r in self.items))
        self.assertFalse(any("Gerichte/" in r[2] and r[3] for r in self.decisions))
        self.assertFalse(any("Speziallebensmittel/" in r[2] and r[3] for r in self.decisions))

    def test_cooking_variants_merge_but_canned_dried_and_frozen_survive(self):
        self.assertEqual({"348", "1027"}, set(self.by_name["Tomaten"]["ids"]))
        self.assertEqual(["637"], self.by_name["Tomaten (Konserve)"]["ids"])
        self.assertIn("Tomate, getrocknet", self.by_name)
        self.assertEqual("FROZEN", self.by_name["Erbse, grün (tiefgekühlt)"]["category"])
        self.assertEqual({"62", "63", "14126", "1194"}, set(self.by_name["Milch"]["ids"]))

    def test_category_exceptions_are_explicit(self):
        for name, category in {
            "Kartoffeln": "VEGETABLES", "Honig": "PANTRY", "Zucker": "PANTRY",
            "Butter": "DAIRY_EGGS", "Rahm": "DAIRY_EGGS", "Kakaobutter": "PANTRY",
            "Olivenöl": "SPICES_SAUCES", "Tomatenmark": "SPICES_SAUCES",
            "Tomatensaft": "DRINKS", "Hummus": "CHILLED", "Tofu": "CHILLED",
            "Erdnussbutter": "PANTRY", "Rosmarin, getrocknet": "SPICES_SAUCES",
            "Basilikum": "VEGETABLES",
        }.items():
            self.assertEqual(category, self.by_name[name]["category"], name)

    def test_source_synonyms_are_retained(self):
        self.assertIn("Zucchini", self.by_name["Zucchetti"]["aliases"])
        self.assertIn("Peterli", self.by_name["Petersilie"]["aliases"])
        self.assertIn("Pelati", self.by_name["Tomaten (Konserve)"]["aliases"])


if __name__ == "__main__":
    unittest.main()

package ch.mampfi.app

import ch.mampfi.app.data.*
import kotlin.test.*

class BasicGroceriesTest {
    @Test fun `Swiss catalog maps shopping categories and reviewed exceptions`() {
        val categories = mapOf(
            "Tomaten" to GroceryCategory.VEGETABLES, "Kartoffeln" to GroceryCategory.VEGETABLES,
            "Milch" to GroceryCategory.DAIRY_EGGS, "Eier" to GroceryCategory.DAIRY_EGGS,
            "Butter" to GroceryCategory.DAIRY_EGGS, "Rahm" to GroceryCategory.DAIRY_EGGS,
            "Haferflocken" to GroceryCategory.PANTRY, "Honig" to GroceryCategory.PANTRY,
            "Zucker" to GroceryCategory.PANTRY, "Erdnussbutter" to GroceryCategory.PANTRY,
            "Kakaobutter" to GroceryCategory.PANTRY, "Olivenöl" to GroceryCategory.SPICES_SAUCES,
            "Tomatenmark" to GroceryCategory.SPICES_SAUCES, "Tomatensaft" to GroceryCategory.DRINKS,
            "Hummus" to GroceryCategory.CHILLED, "Tofu" to GroceryCategory.CHILLED,
            "Blätterteig" to GroceryCategory.CHILLED, "Basilikum" to GroceryCategory.VEGETABLES,
            "Rosmarin, getrocknet" to GroceryCategory.SPICES_SAUCES,
        )
        categories.forEach { (name, category) -> assertEquals(category, BasicGroceries.items.single { it.product.name == name }.category, name) }
        assertTrue(BasicGroceries.items.size > 300)
        assertTrue(BasicGroceries.items.none { it.category == GroceryCategory.OTHER })
        assertEquals(BasicGroceries.items.size, BasicGroceries.items.map { it.product.stableKey }.distinct().size)
    }

    @Test fun `one letter and synonyms match with case and accent normalization`() {
        assertTrue(BasicGroceries.search("t").any { it.product.name == "Tomaten" })
        assertEquals("Tomaten", BasicGroceries.search("Tomate").first().product.name)
        assertTrue(BasicGroceries.search(" ZUCCHINI ").any { it.product.name == "Zucchetti" })
        assertTrue(BasicGroceries.search("Peterli").any { it.product.name == "Petersilie" })
        assertEquals(BasicGroceries.search("Käse"), BasicGroceries.search("KASE"))
        assertTrue(BasicGroceries.search(" ").isEmpty())
    }

    @Test fun `preparation variants merge while storage forms remain distinct`() {
        assertEquals(1, BasicGroceries.items.count { it.product.name == "Tomaten" })
        assertTrue(BasicGroceries.items.any { it.product.name == "Tomaten (Konserve)" })
        assertTrue(BasicGroceries.items.any { it.product.name == "Tomate, getrocknet" })
        assertEquals(GroceryCategory.FROZEN, BasicGroceries.items.single { it.product.name == "Erbse, grün (tiefgekühlt)" }.category)
        assertTrue(BasicGroceries.items.none { "roh" == it.product.name.substringAfterLast(", ") || "gekocht" == it.product.name.substringAfterLast(", ") })
    }

    @Test fun `saved name duplicates preserve category and stable identifier`() {
        val remembered = GrocerySuggestion(GroceryProductRef(GrocerySource.MANUAL, "old-key", "milch"), GroceryCategory.CHILLED)
        val matches = BasicGroceries.suggestions("Milch", listOf(remembered))
        val milk = matches.single { it.product.name == "Milch" }
        assertEquals("old-key", milk.product.stableKey)
        assertEquals(GroceryCategory.CHILLED, milk.category)
    }

    @Test fun `exact matches precede prefixes and prefixes precede substrings`() {
        fun item(name: String) = GrocerySuggestion(GroceryProductRef(GrocerySource.MANUAL, name, name), GroceryCategory.OTHER)
        val matches = BasicGroceries.suggestions("baba", listOf(item("Xbaba"), item("Bababa"), item("baba")))
        assertEquals(listOf("Baba", "Bababa", "Xbaba"), matches.map { it.product.name })
        assertEquals("Tomaten", BasicGroceries.suggestions("Tom", emptyList()).first().product.name)
    }
}

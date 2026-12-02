package ch.mampfi.app

import ch.mampfi.app.data.*
import kotlin.test.*

class RecipeGroceryMappingTest {
    @Test fun `recipe ingredients resolve to catalog names categories and identifiers`() {
        for ((recipeName, groceryName) in listOf(
            "Tomate" to "Tomaten",
            "fein gehackte Tomaten" to "Tomaten",
            "Kartoffel" to "Kartoffeln",
            "Zucchini" to "Zucchetti",
            "Peterli" to "Petersilie",
            "Parmesan, frisch gerieben" to "Parmesan",
            "Eier" to "Eier",
            "Pelati" to "Tomaten (Konserve)",
            "Tomaten aus der Dose" to "Tomaten (Konserve)",
            "Tomatenmark" to "Tomatenmark",
            "Tomatensauce" to "Tomatensauce",
            "getrocknete Tomaten" to "Tomate, getrocknet",
            "rote Paprika" to "Peperoni, rot",
            "grüne Bohnen" to "Bohne, grün",
            "Paprikapulver" to "Paprika",
        )) {
            val selected = RecipeIngredient(name = recipeName, amount = "2").toGrocerySelection("2")!!
            val catalog = BasicGroceries.items.single { it.product.name == groceryName }
            assertEquals(catalog, selected.suggestion, recipeName)
        }
    }

    @Test fun `mapping retains scaled quantity unit and custom unit`() {
        val selected = RecipeIngredient(name = "Tomaten", amount = "1", unit = GroceryUnit.KG)
            .toGrocerySelection("1,5")!!
        assertEquals(1500.0, selected.baseQuantity)
        assertEquals(GroceryUnit.KG, selected.unit)
        assertTrue(selected.quantitySpecified)
        val custom = RecipeIngredient(name = "Zucchini", amount = "1", unit = GroceryUnit.CUSTOM, customUnit = "Beutel")
            .toGrocerySelection("3")!!
        assertEquals("Beutel", custom.customUnit)
        assertEquals(3.0, custom.baseQuantity)
    }

    @Test fun `unknown and compound ingredients retain their recipe identity and category`() {
        for (name in listOf("Baba", "Tomaten-Käse-Mischung", "Zimtrollen", "Milchschokoladensauce", "TK-Spinat")) {
            val selected = RecipeIngredient(name = name, category = GroceryCategory.CHILLED).toGrocerySelection(null)!!
            assertEquals(name, selected.suggestion.product.name)
            assertEquals(GrocerySource.RECIPE, selected.suggestion.product.source)
            assertEquals(GroceryCategory.CHILLED, selected.suggestion.category)
            assertFalse(selected.quantitySpecified)
            assertEquals(0.0, selected.baseQuantity)
        }
    }

    @Test fun `storage forms are not collapsed into fresh groceries`() {
        val fresh = RecipeIngredient(name = "Tomaten").toGrocerySelection(null)!!
        val canned = RecipeIngredient(name = "Tomaten (Konserve)").toGrocerySelection(null)!!
        val dried = RecipeIngredient(name = "Tomaten, getrocknet").toGrocerySelection(null)!!
        assertEquals(3, listOf(fresh, canned, dried).map { it.suggestion.product.stableKey }.distinct().size)
        assertEquals("Tomate, getrocknet", dried.suggestion.product.name)
    }

    @Test fun `ambiguous paprika retains the recipe category rather than becoming a spice`() {
        val selected = RecipeIngredient(name = "Paprika", category = GroceryCategory.VEGETABLES).toGrocerySelection(null)!!
        assertEquals(GroceryCategory.VEGETABLES, selected.suggestion.category)
        assertEquals(GrocerySource.RECIPE, selected.suggestion.product.source)
    }

    @Test fun `invalid quantities do not become grocery selections`() {
        val ingredient = RecipeIngredient(name = "Milch", amount = "1", unit = GroceryUnit.L)
        for (value in listOf(null, "", "0", "-1", "NaN", "Infinity")) assertNull(ingredient.toGrocerySelection(value))
    }
}

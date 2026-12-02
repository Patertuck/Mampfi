package ch.mampfi.app

import ch.mampfi.app.data.*
import kotlin.test.*

class IngredientEditorTest {
    @Test fun `imported ingredient edits preserve source link steps and other meal data`() {
        val tomato = RecipeIngredient(id = "tomato", name = "Tomaten", amount = "2", unit = GroceryUnit.PIECE)
        val onion = RecipeIngredient(id = "onion", name = "Zwiebel")
        val imported = Mahlzeit(
            name = "Pasta", rezeptLink = "https://example.test/recipe", recipeServings = 2,
            ingredients = listOf(tomato, onion), recipeSteps = listOf(RecipeStep(id = "step", text = "Kochen")),
            notiz = "Notiz", tags = listOf("VEGETARISCH"),
        )
        val pasta = RecipeIngredient(id = "new-pasta", name = " Pasta ", amount = " 1,5 ", unit = GroceryUnit.KG)
        val updated = updatedRecipeIngredients(imported, "4", listOf(tomato.copy(amount = "4"), pasta, RecipeIngredient(name = " ")))
        assertEquals(imported.id, updated.id)
        assertEquals(imported.rezeptLink, updated.rezeptLink)
        assertEquals(imported.recipeSteps, updated.recipeSteps)
        assertEquals(imported.notiz, updated.notiz)
        assertEquals(imported.tags, updated.tags)
        assertEquals(4, updated.recipeServings)
        assertEquals(listOf("tomato", "new-pasta"), updated.ingredients.map { it.id })
        assertEquals(listOf("4", "1.5"), updated.ingredients.map { it.amount })
        assertEquals("Pasta", updated.ingredients.last().name)
        assertEquals(listOf(tomato, onion), imported.ingredients)
    }
}

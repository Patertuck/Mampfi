package ch.mampfi.app

import ch.mampfi.app.data.Mahlzeit
import ch.mampfi.app.data.RecipeIngredient
import kotlin.test.*

class RecipeExtractionStateTest {
    private val requested = Mahlzeit(name = "Pasta", rezeptLink = "https://example.com/pasta")

    @Test fun `late responses cannot replace changed URL ingredients or servings`() {
        assertFalse(canApplyRecipeExtraction(requested, null))
        assertFalse(canApplyRecipeExtraction(requested, requested.copy(rezeptLink = "https://example.com/salad")))
        assertFalse(canApplyRecipeExtraction(requested, requested.copy(ingredients = listOf(RecipeIngredient(name = "Tomaten")))))
        assertFalse(canApplyRecipeExtraction(requested, requested.copy(recipeServings = 4)))
    }

    @Test fun `unrelated edits can be preserved while applying imported ingredients`() {
        assertTrue(canApplyRecipeExtraction(requested, requested.copy(name = "Neue Pasta", notiz = "Neue Notiz")))
    }
}

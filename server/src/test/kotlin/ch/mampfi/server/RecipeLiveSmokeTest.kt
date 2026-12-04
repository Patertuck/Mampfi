package ch.mampfi.server

import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import kotlin.test.Test
import kotlin.test.assertTrue

/** Explicit opt-in; normal tests remain deterministic and offline. */
class RecipeLiveSmokeTest {
    @Test fun `imports live public recipe examples`() = runBlocking {
        assumeTrue(System.getenv("MAMPFI_LIVE_RECIPE_CHECK") == "1")
        val extractor = SupportedRecipeExtractor()
        val urls = listOf(
            "https://fooby.ch/it/ricette/14241/spaghetti-alla-carbonara",
            "https://app.kptncook.com/de/recipes/blumenkohl-suess-sauer/d1b96d10",
            "https://migusto.migros.ch/de/rezepte/spaghetti-carbonara/19529607",
            "https://www.chefkoch.de/rezepte/1491131254215808/Spaghetti-Carbonara.html",
            "https://www.bettybossi.ch/de/rezepte/rezept/spaghetti-carbonara-10009942/",
        )
        for (url in urls) {
            val recipe = extractor.extract(url)
            assertTrue(recipe.ingredients.isNotEmpty(), url)
            println("${recipe.source}: ${recipe.ingredients.size} ingredients, ${recipe.recipeServings} servings")
        }
    }
}

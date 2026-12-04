package ch.mampfi.server

import kotlin.test.*

class GenericRecipeParserTest {
    private val parser = SupportedRecipeExtractor()
    private fun html(json: String) = "<script type='application/ld+json'>$json</script>"

    @Test fun `captured metadata from five publishers imports quantities and servings`() {
        val counts = mapOf("fooby" to 8, "kptncook" to 10, "migusto" to 7, "chefkoch" to 7, "bettybossi" to 9)
        for ((publisher, count) in counts) {
            val fixture = checkNotNull(javaClass.getResource("/recipes/$publisher.html")).readText()
            val recipe = parser.parse(fixture, publisher)
            assertEquals(count, recipe.ingredients.size, publisher)
            assertEquals(if (publisher == "kptncook") 2 else 4, recipe.recipeServings, publisher)
            assertTrue(recipe.ingredients.any { it.amount != null && it.unit == GroceryUnit.G }, publisher)
            assertFalse(recipe.title.isNullOrBlank(), publisher)
        }
    }

    @Test fun `finds nested recipe with full type URL and tolerates malformed unrelated fields`() {
        val result = parser.parse(html("""{"@graph":[{"@type":"WebPage","mainEntity":{"@type":["Thing","https://schema.org/Recipe"],"name":"Suppe","recipeYield":"2 servings","recipeIngredient":["200g Tomaten",{},null,"1/2 l Wasser","1 ½ EL Öl"]}}]}"""))
        assertEquals("Suppe", result.title)
        assertEquals(2, result.recipeServings)
        assertEquals(listOf("Tomaten", "Wasser", "Öl"), result.ingredients.map { it.name })
        assertEquals(listOf("200", "0.5", "1.5"), result.ingredients.map { it.amount })
        assertEquals(listOf(GroceryUnit.G, GroceryUnit.L, GroceryUnit.TBSP), result.ingredients.map { it.unit })
    }

    @Test fun `equivalent representations do not double ingredients`() {
        val recipe = """{"@type":"Recipe","name":"Reis","recipeIngredient":["200 g Reis","Salz"]}"""
        assertEquals(2, parser.parse(html("[$recipe,$recipe]")).ingredients.size)
    }

    @Test fun `chooses main entity rather than unrelated recommendation`() {
        val result = parser.parse(html("""[
          {"@type":"Recipe","name":"Andere","recipeIngredient":["1 Ei"]},
          {"@type":"WebPage","mainEntity":{"@id":"#recipe"}},
          {"@type":"Recipe","@id":"#recipe","name":"Hauptrezept","recipeIngredient":["200 g Reis"]}
        ]"""), pageUrl = "https://example.com/rezept")
        assertEquals("Hauptrezept", result.title)
    }

    @Test fun `uses URL to identify main recipe and rejects ambiguous pages`() {
        val data = html("""[
          {"@type":"Recipe","url":"/one","name":"One","recipeIngredient":["1 Ei"]},
          {"@type":"Recipe","url":"/two","name":"Two","recipeIngredient":["200 g Reis"]}
        ]""")
        assertEquals("Two", parser.parse(data, pageUrl = "https://example.com/two").title)
        assertFailsWith<IllegalArgumentException> { parser.parse(data) }
    }

    @Test fun `does not guess ingredients from unrelated CSS or unscoped microdata`() {
        assertFailsWith<IllegalArgumentException> {
            parser.parse("<ul class='ingredient-list'><li>Newsletter</li></ul><span itemprop='ingredients'>1 Ei</span>")
        }
        assertFailsWith<IllegalArgumentException> { parser.parse(html("{broken json}")) }
    }

    @Test fun `microdata properties stay inside their recipe scope`() {
        val result = parser.parse("""<div itemscope itemtype="https://schema.org/Recipe">
            <meta itemprop="name" content="Salat"><meta itemprop="recipeYield" content="4 Portionen">
            <span itemprop="recipeIngredient">2 Tomaten</span>
            <div itemscope itemtype="https://schema.org/Person"><span itemprop="ingredients">Nicht übernehmen</span></div>
            </div>""")
        assertEquals("Salat", result.title)
        assertEquals(4, result.recipeServings)
        assertEquals(listOf("Tomaten"), result.ingredients.map { it.name })
    }

    @Test fun `unfamiliar units and invalid fractions retain original editable lines`() {
        val result = parser.parse(html("""{"@type":"Recipe","recipeYield":"4-6 Portionen","recipeIngredient":["2 cups flour","1/0 l Wasser","Salz"]}"""))
        assertNull(result.recipeServings)
        assertEquals(listOf("2 cups flour", "1/0 l Wasser", "Salz"), result.ingredients.map { it.name })
        assertTrue(result.ingredients.all { it.amount == null && it.unit == GroceryUnit.CUSTOM })
    }

    @Test fun `ambiguous and non-serving yields remain unset`() {
        for (yield in listOf("1 loaf", "2 Kuchen", "4 bis 6 Personen", "4–6 Portionen")) {
            assertNull(parser.parse(html("""{"@type":"Recipe","recipeYield":"$yield","recipeIngredient":["Salz"]}""")).recipeServings)
        }
    }
}

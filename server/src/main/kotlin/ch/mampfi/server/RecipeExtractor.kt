package ch.mampfi.server

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import java.math.BigDecimal
import java.net.URI
import java.util.UUID

@Serializable data class RecipeExtractRequest(val url: String)
@Serializable data class RecipeExtractResponse(
    val source: String, val title: String? = null, val recipeServings: Int? = null,
    val ingredients: List<RecipeIngredient>,
)

interface RecipeExtractor { suspend fun extract(url: String): RecipeExtractResponse }

class SupportedRecipeExtractor internal constructor(
    private val fetcher: RecipePageFetcher,
) : RecipeExtractor {
    constructor() : this(SafeRecipePageFetcher())
    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun extract(url: String): RecipeExtractResponse {
        recipeUri(url)
        val page = fetcher.fetch(url)
        val host = URI(page.url).host.lowercase()
        // Preserve the existing source labels without provider-specific parsing.
        val source = when {
            host == "fooby.ch" || host.endsWith(".fooby.ch") -> "FOOBY"
            host == "kptncook.com" || host.endsWith(".kptncook.com") -> "KPTNCOOK"
            else -> host
        }
        return parse(page.html, source, page.url)
    }

    private data class Candidate(val name: String?, val yield: String?, val lines: List<String>, val urls: List<String>, val main: Boolean = false)

    internal fun parse(html: String, source: String = "FOOBY", pageUrl: String = ""): RecipeExtractResponse {
        val document = Jsoup.parse(html, pageUrl)
        val roots = document.select("script[type=application/ld+json]").mapNotNull {
            runCatching { json.parseToJsonElement(it.data()) }.getOrNull()
        }
        val objects = roots.flatMap { jsonObjects(it).toList() }
        val mainIds = objects.flatMap { node ->
            val value = node["mainEntity"]
            when (value) {
                is JsonPrimitive -> listOfNotNull(value.contentOrNull)
                is JsonObject -> listOfNotNull(value["@id"].text())
                else -> emptyList()
            }
        }.toSet()
        val mainObjects = objects.mapNotNull { it["mainEntity"] as? JsonObject }.toSet()
        val candidates = objects.filter { it["@type"].hasRecipeType() }.map { node ->
            val urls = listOfNotNull(node["url"].text(), node["@id"].text(), node["mainEntityOfPage"].text(),
                (node["mainEntityOfPage"] as? JsonObject)?.get("@id").text())
            Candidate(node["name"].text(), node["recipeYield"]?.let(::yieldText),
                stringValues(node["recipeIngredient"] ?: node["ingredients"]), urls,
                node in mainObjects || urls.any { it in mainIds })
        } + document.select("[itemscope][itemtype]").filter { scope ->
            scope.attr("itemtype").split(Regex("\\s+")).any { it.trimEnd('/').substringAfterLast('/') == "Recipe" }
        }.map { scope ->
            fun properties(name: String) = scope.select("[itemprop]").filter { element ->
                name in element.attr("itemprop").split(Regex("\\s+")) &&
                    generateSequence(element.parent()) { it.parent() }.firstOrNull { it.hasAttr("itemscope") } == scope
            }
            fun value(element: Element) = element.attr("content").ifBlank { element.text() }
            Candidate(properties("name").firstOrNull()?.let(::value), properties("recipeYield").firstOrNull()?.let(::value),
                (properties("recipeIngredient") + properties("ingredients")).map(::value),
                listOf(scope.attr("itemid")), "mainEntity" in scope.attr("itemprop").split(' '))
        }
        val usable = candidates.filter { it.lines.isNotEmpty() }.distinctBy { candidate ->
            candidate.name?.lowercase() to candidate.lines.map { it.trim().replace(Regex("\\s+"), " ").lowercase() }
        }
        require(usable.isNotEmpty()) { "Keine lesbaren Rezeptdaten gefunden. Bitte erfasse die Zutaten manuell." }
        fun matchesPage(url: String) = pageUrl.isNotBlank() && runCatching {
            val resolved = URI(pageUrl).resolve(url)
            resolved.scheme == URI(pageUrl).scheme && resolved.authority == URI(pageUrl).authority &&
                resolved.path.trimEnd('/') == URI(pageUrl).path.trimEnd('/')
        }.getOrDefault(false)
        val preferred = usable.filter { it.main }.ifEmpty { usable.filter { it.urls.any(::matchesPage) } }
        val selected = preferred.singleOrNull() ?: usable.singleOrNull()
        require(selected != null) { "Mehrere Rezepte gefunden. Bitte erfasse die Zutaten manuell." }
        val ingredients = selected.lines.mapNotNull { line ->
            runCatching { parseIngredient(line) }.getOrElse { ingredient(line, null, GroceryUnit.CUSTOM, "nach Bedarf") }
        }
        require(ingredients.isNotEmpty()) { "Keine lesbaren Rezeptdaten gefunden. Bitte erfasse die Zutaten manuell." }
        return RecipeExtractResponse(source, selected.name ?: document.selectFirst("h1")?.text(),
            selected.yield?.let(::servingsFromYield), ingredients)
    }

    private fun JsonElement?.text(): String? = (this as? JsonPrimitive)?.contentOrNull
    private fun stringValues(value: JsonElement?): List<String> = when (value) {
        is JsonArray -> value.mapNotNull { it.text()?.takeIf(String::isNotBlank) }
        is JsonPrimitive -> listOfNotNull(value.contentOrNull?.takeIf(String::isNotBlank))
        else -> emptyList()
    }

    private fun parseIngredient(raw: String): RecipeIngredient? {
        val text = raw.trim().replace(Regex("\\s+"), " ")
            .replace(Regex("(?<=\\d)(?=(?:kg|ml|dl|g|l)\\b)", RegexOption.IGNORE_CASE), " ")
        val match = INGREDIENT.matchEntire(text)
            ?: return ingredient(text, null, GroceryUnit.CUSTOM, "nach Bedarf")
        val amount = decimal(match.groupValues[1])
        val remainder = match.groupValues[2].trim()
        if (remainder.isBlank()) return ingredient(raw.trim(), null, GroceryUnit.CUSTOM, "nach Bedarf")

        val unitToken = remainder.substringBefore(' ')
        val remainderAfterUnit = remainder.substringAfter(' ', "").trim()
        val recognizedUnit = unitForOrNull(unitToken)
        return if (recognizedUnit != null && remainderAfterUnit.isNotBlank()) {
            ingredient(remainderAfterUnit, amount, recognizedUnit.first, recognizedUnit.second)
        } else if (unitToken.lowercase().trimEnd('.') in UNKNOWN_UNITS) {
            ingredient(raw.trim(), null, GroceryUnit.CUSTOM, "nach Bedarf")
        } else {
            ingredient(remainder, amount, GroceryUnit.PIECE, null)
        }
    }

    private fun ingredient(
        name: String,
        amount: String?,
        unit: GroceryUnit,
        customUnit: String?,
    ): RecipeIngredient? = name.takeIf { it.isNotBlank() }?.let {
        RecipeIngredient(
            id = UUID.randomUUID().toString(), name = it, amount = amount,
            unit = unit, customUnit = customUnit, category = categoryFor(it),
        )
    }

    private fun unitForOrNull(token: String): Pair<GroceryUnit, String?>? {
        val normalized = token.trim().lowercase().trimEnd('.').replace("(n)", "n").replace("(e)", "e")
        return when (normalized) {
            "g", "gr" -> GroceryUnit.G to null; "kg" -> GroceryUnit.KG to null
            "ml" -> GroceryUnit.ML to null; "dl" -> GroceryUnit.DL to null; "l" -> GroceryUnit.L to null
            "tl", "teelöffel", "tsp", "teaspoon", "teaspoons" -> GroceryUnit.TSP to null; "el", "esslöffel", "tbsp", "tablespoon", "tablespoons" -> GroceryUnit.TBSP to null
            "prise", "prisen" -> GroceryUnit.PINCH to null; "bund" -> GroceryUnit.BUNCH to null
            "packung", "pkg", "päckli" -> GroceryUnit.PACKAGE to null; "dose", "dosen" -> GroceryUnit.CAN to null
            "zehe", "zehen" -> GroceryUnit.CLOVE to null; "würfel" -> GroceryUnit.CUBE to null
            "stück", "stk" -> GroceryUnit.PIECE to null
            "zweig", "zweige", "blatt", "blätter", "scheibe", "scheiben", "handvoll", "becher" ->
                GroceryUnit.CUSTOM to token
            else -> null
        }
    }

    private fun decimal(value: String): String {
        val normalized = value.trim()
        val vulgar = mapOf('¼' to ".25", '½' to ".5", '¾' to ".75", '⅓' to ".333", '⅔' to ".667", '⅛' to ".125", '⅜' to ".375", '⅝' to ".625", '⅞' to ".875")
        val fraction = normalized.lastOrNull()?.let(vulgar::get)
        if (fraction != null) {
            val whole = normalized.dropLast(1).trim().toBigDecimalOrNull() ?: BigDecimal.ZERO
            return (whole + fraction.toBigDecimal()).stripTrailingZeros().toPlainString()
        }
        val slashFraction = SLASH_FRACTION.matchEntire(normalized)
        if (slashFraction != null) {
            val whole = slashFraction.groupValues[1].toBigDecimalOrNull() ?: BigDecimal.ZERO
            val numerator = slashFraction.groupValues[2].toBigDecimal()
            val denominator = slashFraction.groupValues[3].toBigDecimal()
            require(denominator.signum() != 0) { "Ungültige Mengenangabe" }
            return whole.add(numerator.divide(denominator, 6, java.math.RoundingMode.HALF_UP))
                .stripTrailingZeros().toPlainString()
        }
        return normalized.replace(',', '.').toBigDecimal().stripTrailingZeros().toPlainString()
    }

    private fun categoryFor(name: String): GroceryCategory {
        val value = name.lowercase()
        return when {
            listOf("tomat", "zwiebel", "knoblauch", "kartoff", "rüebli", "gemüse", "zucchini", "peperoni").any(value::contains) -> GroceryCategory.VEGETABLES
            listOf("apfel", "birne", "zitrone", "frucht", "beere").any(value::contains) -> GroceryCategory.FRUIT
            listOf("milch", "käse", "joghurt", "rahm", "butter", "ei ").any(value::contains) -> GroceryCategory.DAIRY_EGGS
            listOf("fleisch", "poulet", "huhn", "fisch", "lachs").any(value::contains) -> GroceryCategory.MEAT_FISH
            listOf("salz", "pfeffer", "gewürz", "öl", "essig", "sauce").any(value::contains) -> GroceryCategory.SPICES_SAUCES
            listOf("mehl", "reis", "pasta", "couscous", "zucker").any(value::contains) -> GroceryCategory.PANTRY
            else -> GroceryCategory.OTHER
        }
    }

    private fun jsonObjects(element: JsonElement, depth: Int = 0): Sequence<JsonObject> = sequence {
        if (depth > 64) return@sequence
        when (element) {
            is JsonObject -> { yield(element); element.values.forEach { yieldAll(jsonObjects(it, depth + 1)) } }
            is JsonArray -> element.forEach { yieldAll(jsonObjects(it, depth + 1)) }
            else -> Unit
        }
    }
    private fun JsonElement?.hasRecipeType(): Boolean = when (this) {
        is JsonPrimitive -> contentOrNull?.trimEnd('/')?.substringAfterLast('/')?.substringAfterLast('#') == "Recipe"
        is JsonArray -> any { it.hasRecipeType() }
        else -> false
    }
    private fun yieldText(value: JsonElement): String? = when (value) {
        is JsonPrimitive -> value.contentOrNull
        is JsonArray -> {
            val texts = value.mapNotNull { it.text() }.distinct()
            if (texts.size == 1) texts.single() else {
                val servings = texts.map { servingsFromYield(it) }
                servings.takeIf { it.isNotEmpty() && it.all { count -> count != null } }?.distinct()?.singleOrNull()?.toString()
            }
        }
        else -> null
    }

    private fun servingsFromYield(value: String): Int? {
        val text = value.trim()
        val match = Regex("^(?:Für\\s+)?(\\d+)(?:\\s+(?:Personen?|Portionen?|servings?))?$", RegexOption.IGNORE_CASE).matchEntire(text)
        return match?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it > 0 }
    }

    private companion object {
        val UNKNOWN_UNITS = setOf("cup", "cups", "tasse", "tassen", "cl", "mg", "oz", "ounce", "ounces", "lb", "lbs", "pound", "pounds", "pint", "pints", "fl", "gallon", "gallons")
        const val AMOUNT = "(?:[0-9]+\\s+[0-9]+/[0-9]+|[0-9]+/[0-9]+|[0-9]+\\s+[¼½¾⅓⅔⅛⅜⅝⅞]|[0-9]+(?:[.,][0-9]+)?|[¼½¾⅓⅔⅛⅜⅝⅞])"
        val INGREDIENT = Regex("^($AMOUNT)(?:\\s+(.+))?$")
        val SLASH_FRACTION = Regex("^(?:(\\d+)\\s+)?(\\d+)/(\\d+)$")
    }
}

typealias FoobyRecipeExtractor = SupportedRecipeExtractor

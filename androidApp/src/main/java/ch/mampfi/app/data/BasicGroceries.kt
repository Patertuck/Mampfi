package ch.mampfi.app.data

import java.text.Normalizer
import java.util.Locale

fun capitalizeGroceryName(value: String): String {
    val first = value.indexOfFirst { !it.isWhitespace() }
    if (first < 0) return value
    return value.replaceRange(first, first + 1, value[first].titlecase(Locale.GERMAN))
}

internal fun grocerySearchKey(value: String): String = Normalizer.normalize(
    value.trim().lowercase(Locale.ROOT).replace("ß", "ss"), Normalizer.Form.NFD,
).replace(Regex("\\p{M}+"), "")

/** Offline BLV catalog. Source and mapping decisions: scripts/groceries/README.md. */
object BasicGroceries {
    private data class Entry(val suggestion: GrocerySuggestion, val aliases: List<String>)

    private val entries = swissGroceryRows.flatMap { chunk -> chunk.lines().filter(String::isNotBlank).map { line ->
        val fields = line.split('\t')
        Entry(
            GrocerySuggestion(GroceryProductRef(GrocerySource.MANUAL, "manual:${fields[0]}", fields[1]), GroceryCategory.valueOf(fields[2])),
            fields.getOrElse(3) { "" }.split('|').filter(String::isNotBlank),
        )
    } }
    val items: List<GrocerySuggestion> = entries.map { it.suggestion }
    private val aliasesByKey = entries.associate { entry ->
        entry.suggestion.product.stableKey to entry.aliases.map(::grocerySearchKey)
    }
    private val aliasesByName = entries.associate { entry ->
        grocerySearchKey(entry.suggestion.product.name) to entry.aliases.map(::grocerySearchKey)
    }
    private val recipeNames = entries.groupBy { recipeIngredientKey(it.suggestion.product.name) }
    private val recipeAliases = entries.flatMap { entry ->
        entry.aliases.map { recipeIngredientKey(it) to entry }
    }.groupBy({ it.first }, { it.second })

    fun matchRecipeIngredient(name: String, categoryHint: GroceryCategory = GroceryCategory.OTHER): GrocerySuggestion? {
        // The Swiss entry "Paprika" is the spice; bare recipe names can mean a vegetable.
        if (grocerySearchKey(name) == "paprika" && categoryHint != GroceryCategory.SPICES_SAUCES) return null
        for (key in listOf(recipeIngredientKey(name), recipeIngredientKey(name, removePreparation = true)).distinct()) {
            if (key.isBlank()) continue
            val candidates = (recipeNames[key] ?: recipeAliases[key]).orEmpty().distinctBy { it.suggestion.product.stableKey }
            if (candidates.size == 1) return candidates.single().suggestion
            if (candidates.size > 1) return null
        }
        return null
    }

    private fun rank(suggestion: GrocerySuggestion, needle: String): Int {
        val key = grocerySearchKey(suggestion.product.name)
        val aliases = (aliasesByKey[suggestion.product.stableKey] ?: aliasesByName[key]).orEmpty()
        return when {
            key == needle || needle in aliases -> 0
            key.startsWith(needle) -> 1
            aliases.any { it.startsWith(needle) } -> 2
            needle in key -> 3
            aliases.any { needle in it } -> 4
            else -> 5
        }
    }

    fun search(query: String): List<GrocerySuggestion> = suggestions(query, emptyList(), Int.MAX_VALUE)

    fun categoryFor(name: String): GroceryCategory = search(name).firstOrNull {
        rank(it, grocerySearchKey(name)) == 0
    }?.category ?: GroceryCategory.OTHER

    fun suggestions(query: String, remembered: List<GrocerySuggestion>, limit: Int = 8): List<GrocerySuggestion> {
        val needle = grocerySearchKey(query)
        if (needle.isEmpty()) return emptyList()
        // Retain saved category edits and identifiers when a catalog name is already remembered.
        return (remembered + items)
            .distinctBy { it.product.stableKey }
            .distinctBy { grocerySearchKey(it.product.name) }
            .filter { rank(it, needle) < 5 }
            .sortedWith(compareBy<GrocerySuggestion> { rank(it, needle) }
                .thenBy { it.product.name.count { c -> c == ',' || c == '(' } }
                .thenBy { grocerySearchKey(it.product.name) })
            .take(limit)
            .map { it.copy(product = it.product.copy(name = capitalizeGroceryName(it.product.name))) }
    }
}

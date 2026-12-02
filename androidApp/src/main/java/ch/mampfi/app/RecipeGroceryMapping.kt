package ch.mampfi.app

import ch.mampfi.app.data.*
import java.util.Locale

internal fun RecipeIngredient.toGrocerySelection(value: String?): RecipeGrocerySelection? {
    val numeric = value?.replace(',', '.')?.toDoubleOrNull()
    if (amount != null && (numeric == null || !numeric.isFinite() || numeric <= 0)) return null
    val multiplier = when (unit) { GroceryUnit.KG, GroceryUnit.L -> 1000.0; GroceryUnit.DL -> 100.0; else -> 1.0 }
    val matched = BasicGroceries.matchRecipeIngredient(name, category)
    val key = name.trim().lowercase(Locale.GERMAN).replace(Regex("[^a-z0-9äöüéèà]+"), "-").trim('-')
    return RecipeGrocerySelection(
        matched ?: GrocerySuggestion(GroceryProductRef(GrocerySource.RECIPE, "recipe:$key", capitalizeGroceryName(name.trim())), category),
        (numeric ?: 0.0) * multiplier, unit, customUnit, amount != null,
    )
}

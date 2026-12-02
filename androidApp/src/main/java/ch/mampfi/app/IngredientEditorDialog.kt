package ch.mampfi.app

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import ch.mampfi.app.data.Mahlzeit
import ch.mampfi.app.data.RecipeIngredient

internal fun updatedRecipeIngredients(meal: Mahlzeit, servings: String, ingredients: List<RecipeIngredient>): Mahlzeit = meal.copy(
    recipeServings = servings.toInt(),
    ingredients = ingredients.filter { it.name.isNotBlank() }.map { ingredient ->
        ingredient.copy(
            name = ingredient.name.trim(),
            amount = ingredient.amount?.trim()?.replace(',', '.')?.ifBlank { null },
            customUnit = ingredient.customUnit?.trim()?.ifBlank { null },
        )
    },
)

@Composable
internal fun IngredientEditorDialog(meal: Mahlzeit, dismiss: () -> Unit, save: (Mahlzeit) -> Unit) {
    var servings by remember(meal.id, meal.recipeServings) { mutableStateOf(meal.recipeServings?.toString().orEmpty()) }
    var ingredients by remember(meal.id, meal.ingredients) { mutableStateOf(meal.ingredients) }
    var validationRequested by remember { mutableStateOf(false) }
    val validation = validateManualRecipe(servings, ingredients)
    MampfiDialog(
        title = "Zutaten bearbeiten",
        subtitle = meal.name,
        icon = Icons.Outlined.Edit,
        dismiss = dismiss,
        expanded = true,
        content = {
            OutlinedTextField(
                servings, { servings = it.filter(Char::isDigit) },
                label = { Text("Personen") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                isError = validationRequested && validation.servingsError != null,
                supportingText = if (validationRequested && validation.servingsError != null) {{ Text(validation.servingsError!!) }} else null,
            )
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(ingredients, key = { it.id }) { ingredient ->
                    RecipeIngredientEditRow(
                        ingredient,
                        change = { changed -> ingredients = ingredients.map { if (it.id == changed.id) changed else it } },
                        delete = { ingredients = ingredients.filterNot { it.id == ingredient.id } },
                        amountError = validationRequested && ingredient.id in validation.invalidAmountIds,
                        customUnitError = validationRequested && ingredient.id in validation.invalidCustomUnitIds,
                    )
                }
                item {
                    TextButton({ ingredients = ingredients + RecipeIngredient(name = "") }) {
                        Icon(Icons.Outlined.Add, null)
                        Spacer(Modifier.width(6.dp))
                        Text("Zutat hinzufügen")
                    }
                }
                if (validationRequested && validation.ingredientsError != null) item {
                    Text(validation.ingredientsError, color = MaterialTheme.colorScheme.error)
                }
            }
        },
        actions = {
            TextButton(dismiss, Modifier.weight(1f)) { Text("Abbrechen") }
            Button({
                validationRequested = true
                if (validation.isValid) save(updatedRecipeIngredients(meal, servings, ingredients))
            }, Modifier.weight(1f)) { Text("Speichern") }
        },
    )
}

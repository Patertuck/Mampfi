package ch.mampfi.app

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import ch.mampfi.app.data.capitalizeGroceryName

/** Preserve selection and IME composition, even when titlecasing expands a character. */
internal fun capitalizeGroceryInput(value: TextFieldValue): TextFieldValue {
    val text = capitalizeGroceryName(value.text)
    if (text == value.text) return value
    val first = value.text.indexOfFirst { !it.isWhitespace() }
    val delta = text.length - value.text.length
    fun offset(position: Int) = if (position > first) position + delta else position
    fun range(original: TextRange) = TextRange(offset(original.start), offset(original.end))
    return value.copy(text = text, selection = range(value.selection), composition = value.composition?.let(::range))
}

package ch.mampfi.app

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import kotlin.test.*

class GrocerySearchInputTest {
    @Test fun `typed and pasted text capitalize without changing remaining letters or cursor`() {
        val input = TextFieldValue("tomATen", selection = TextRange(3), composition = TextRange(0, 3))
        val result = capitalizeGroceryInput(input)
        assertEquals("TomATen", result.text)
        assertEquals(input.selection, result.selection)
        assertEquals(input.composition, result.composition)
        assertEquals(" Äpfel", capitalizeGroceryInput(TextFieldValue(" äpfel")).text)
        assertEquals("", capitalizeGroceryInput(TextFieldValue("")).text)
    }

    @Test fun `expanded capital letters preserve cursor and selection boundaries`() {
        val result = capitalizeGroceryInput(TextFieldValue("ßabc", selection = TextRange(1, 4), composition = TextRange(0, 1)))
        assertEquals("Ssabc", result.text)
        assertEquals(TextRange(2, 5), result.selection)
        assertEquals(TextRange(0, 2), result.composition)
    }
}

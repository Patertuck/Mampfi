package ch.mampfi.app.data

/** Full ingredient phrases only: substring search would turn tomato sauce into tomatoes. */
internal fun recipeIngredientKey(value: String, removePreparation: Boolean = false): String {
    var name = grocerySearchKey(value)
        .replace(Regex("\\b(?:aus der dose|aus dem glas|in dosen|dose|dosen|konserviert)\\b"), "konserve")
        .replace(Regex("\\b(?:tk|tiefkuhl|gefroren)\\b"), "tiefgekuhlt")
        .replace("paprikapulver", "paprika")
    val descriptors = setOf("getrocknet", "tiefgekuhlt", "gerauchert", "rot", "grun", "gelb", "weiss", "schwarz")
    name = name.replace(Regex("\\b(getrocknet|tiefgekuhlt|gerauchert|rot|grun|gelb|weiss|schwarz)(?:e|en|er|es)?\\b")) { it.groupValues[1] }
    if (Regex("\\b(rot|grun|gelb)\\b").containsMatchIn(name)) name = name.replace(Regex("\\bpaprika\\b"), "peperoni")
    if (removePreparation) {
        name = name
            .replace(Regex("\\b(?:in (?:kleinen )?(?:wurfeln|scheiben|streifen|stucken)|zum garnieren|nach bedarf)\\b"), " ")
            .replace(Regex("\\b(?:fein|grob|klein|frisch(?:e|en|er|es)?|gehackt(?:e|en|er)?|gewurfelt(?:e|en|er)?|gerieben(?:e|en|er)?|geschnitten(?:e|en|er)?|geschalt(?:e|en|er)?|abgetropft(?:e|en|er)?)\\b"), " ")
    }
    val words = name.replace(Regex("[^a-z0-9]+"), " ").trim().split(Regex("\\s+"))
        .filter(String::isNotEmpty)
    // German adjectives often precede the noun; catalog qualifiers follow it.
    return (words.filterNot { it in descriptors } + words.filter { it in descriptors }.sorted()).joinToString(" ") { word ->
            if (word == "eier") "ei" else {
                val suffix = listOf("en", "er", "e", "n", "s").firstOrNull {
                    word.endsWith(it) && word.length - it.length >= 3
                }
                if (suffix == null) word else word.dropLast(suffix.length)
            }
        }
}

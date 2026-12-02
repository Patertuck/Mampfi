package ch.mampfi.app

import ch.mampfi.app.data.*
import java.io.IOException
import java.lang.reflect.Proxy
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class GroceryAutocompleteTest {
    private fun unsupportedApi(): MealApi = Proxy.newProxyInstance(
        MealApi::class.java.classLoader, arrayOf(MealApi::class.java),
    ) { _, method, _ -> error("Unexpected API call ${method.name}") } as MealApi

    private class MemoryDao : GroceryDao {
        val saved = linkedMapOf<String, GrocerySuggestionEntity>()
        private val groceries = MutableStateFlow<List<GroceryItemEntity>>(emptyList())
        private val mutations = mutableListOf<GroceryMutationEntity>()
        override fun observeAll(): Flow<List<GroceryItemEntity>> = groceries
        override suspend fun all() = groceries.value
        override suspend fun upsert(item: GroceryItemEntity) { groceries.value = groceries.value.filterNot { it.id == item.id } + item }
        override suspend fun upsertAll(items: List<GroceryItemEntity>) { items.forEach { upsert(it) } }
        override suspend fun clearItems() { groceries.value = emptyList() }
        override suspend fun pending() = mutations.toList()
        override suspend fun enqueue(item: GroceryMutationEntity) { mutations += item }
        override suspend fun removeMutations(ids: List<String>) { mutations.removeAll { it.id in ids } }
        override suspend fun suggestions(query: String, limit: Int) = saved.values.filter { it.name.contains(query, true) }.take(limit)
        override suspend fun allSuggestions() = saved.values.toList().asReversed()
        override suspend fun rememberSuggestion(item: GrocerySuggestionEntity) { saved[item.stableKey] = item }
        override suspend fun revision(): Long? = null
        override suspend fun setState(state: GrocerySyncStateEntity) = Unit
    }

    private fun custom(name: String) = GrocerySuggestion(
        GroceryProductRef(GrocerySource.MANUAL, "manual:${name.lowercase()}", name), GroceryCategory.HOUSEHOLD_HYGIENE,
    )

    @Test fun `recipe synonym merges into the same catalog grocery with its quantity`() = runTest {
        val dao = MemoryDao()
        val api = object : MealApi by unsupportedApi() {
            override suspend fun syncGroceries(request: GrocerySyncRequest) = GrocerySyncResponse(
                0, emptyList(), request.operations.map { it.operationId },
            )
        }
        val repository = GroceryRepository(api, dao, "phone")
        val zucchini = BasicGroceries.items.single { it.product.name == "Zucchetti" }
        repository.add(zucchini, 500.0, GroceryUnit.G).getOrThrow()
        val fromRecipe = RecipeIngredient(name = "Zucchini", amount = "250", unit = GroceryUnit.G).toGrocerySelection("250")!!
        repository.addAll(listOf(fromRecipe)).getOrThrow()
        val item = repository.items.first().single()
        assertEquals(zucchini.product.stableKey, item.product.stableKey)
        assertEquals(GroceryCategory.VEGETABLES, item.category)
        assertEquals(750.0, item.baseQuantity)
    }

    @Test fun `custom addition survives repository recreation and offline search with its category`() = runTest {
        val dao = MemoryDao()
        val offline = object : MealApi by unsupportedApi() {
            override suspend fun syncGroceries(request: GrocerySyncRequest): GrocerySyncResponse = throw IOException("offline")
            override suspend fun searchGroceries(request: GrocerySearchRequest): List<GrocerySuggestion> = throw IOException("offline")
        }
        GroceryRepository(offline, dao, "phone").add(custom("baba"), 1.0, GroceryUnit.PIECE).getOrThrow()
        val reopened = GroceryRepository(offline, dao, "phone")
        val result = BasicGroceries.suggestions("b", reopened.localSuggestions() + reopened.remoteSuggestions("b"))
        val baba = result.single { it.product.name == "Baba" }
        assertEquals(GroceryCategory.HOUSEHOLD_HYGIENE, baba.category)
        assertEquals("manual:baba", baba.product.stableKey)
    }

    @Test fun `local suggestions precede server debounce and obsolete responses cannot replace current results`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val calls = mutableListOf<String>()
            val oldResponse = CompletableDeferred<Unit>()
            val api = object : MealApi by unsupportedApi() {
                override suspend fun searchGroceries(request: GrocerySearchRequest): List<GrocerySuggestion> {
                    calls += request.query
                    if (request.query == "old") withContext(NonCancellable) { oldResponse.await() }
                    return listOf(custom(request.query))
                }
            }
            val dao = MemoryDao()
            val repository = GroceryRepository(api, dao, "phone")
            val vm = GroceryViewModel(repository)
            vm.search("T")
            assertTrue(vm.suggestions.value.isNotEmpty())
            assertTrue(vm.suggestions.value.first().product.name.startsWith("T"))
            runCurrent()
            advanceTimeBy(199)
            assertTrue(calls.isEmpty())
            vm.search("old")
            runCurrent()
            advanceTimeBy(200)
            runCurrent()
            assertEquals(listOf("old"), calls)
            vm.search("baba")
            runCurrent()
            advanceTimeBy(200)
            runCurrent()
            assertEquals("Baba", vm.suggestions.value.single().product.name)
            oldResponse.complete(Unit)
            runCurrent()
            assertEquals("Baba", vm.suggestions.value.single().product.name)
            vm.search("new")
            runCurrent()
            vm.clearSearch()
            advanceUntilIdle()
            assertTrue(vm.suggestions.value.isEmpty())
            assertFalse("new" in calls)
            assertTrue(dao.saved.isEmpty(), "Searching or cancelling must not save a custom grocery")
        } finally {
            Dispatchers.resetMain()
        }
    }
}

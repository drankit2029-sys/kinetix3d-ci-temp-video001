package com.kinetix3d.evaluator

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** TASK-043 WS-1 (B002-06): bounded LRU capacity validation and construction. */
class Task043ExpressionRuntimeCacheCapacityTest {
    private val context = DagExpressionContext().update(0f, 0f)

    @Test
    fun `max value max entries constructs and evaluates`() {
        val cache = ExpressionRuntimeCache(Int.MAX_VALUE)
        assertEquals(2f, cache.evaluateOrFallback("1 + 1", context, -1f), 1e-6f)
        assertEquals(1, cache.size())
    }

    @Test
    fun `negative max entries is rejected`() {
        assertFailsWith<IllegalArgumentException> { ExpressionRuntimeCache(-1) }
        assertFailsWith<IllegalArgumentException> { ExpressionRuntimeCache(-2) }
    }

    @Test
    fun `zero max entries keeps the cache empty but still evaluates`() {
        val cache = ExpressionRuntimeCache(0)
        assertEquals(0, cache.size())
        assertEquals(5f, cache.evaluateOrFallback("2 + 3", context, -1f), 1e-6f)
        assertEquals(0, cache.size())
    }
}

package jp.mu.nutritionbridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

/** Parser and validation tests for the relay JSON format (SPEC section 3). */
class MealEntryTest {
    @Test
    fun parsesFullEntryAndConvertsUnits() {
        val entry =
            MealEntry.parse(
                """
                {
                  "id": "test-1",
                  "datetime": "2026-12-09T16:00:00+09:00",
                  "meal_type": "snack",
                  "name": "担々麺",
                  "energy_kcal": 469,
                  "protein_g": 18.7,
                  "calcium_mg": 230,
                  "vitamin_d_mcg": 5.9,
                  "sodium_g": 1.14
                }
                """.trimIndent()
            )
        assertEquals("test-1", entry.id)
        assertEquals(469.0, entry.energyKcal, 0.001)
        assertEquals(18.7, entry.proteinG!!, 0.001)
        // 230 mg -> 0.23 g; 5.9 mcg -> 0.0000059 g.
        assertEquals(0.23, entry.calciumG!!, 0.000001)
        assertEquals(0.0000059, entry.vitaminDG!!, 0.000000001)
        assertEquals(1.14, entry.sodiumG!!, 0.001)
        assertNull(entry.totalFatG)
    }

    @Test
    fun rejectsMissingId() {
        assertThrows(IllegalArgumentException::class.java) {
            MealEntry.parse("""{"datetime": "2026-12-09T16:00:00+09:00", "energy_kcal": 100}""")
        }
    }

    @Test
    fun rejectsOutOfRangeEnergy() {
        assertThrows(IllegalArgumentException::class.java) {
            MealEntry.parse(
                """{"id": "x", "datetime": "2026-12-09T16:00:00+09:00", "energy_kcal": 99999}"""
            )
        }
    }

    @Test
    fun unknownMealTypeFallsBackToUnknown() {
        val entry =
            MealEntry.parse(
                """{"id": "x", "datetime": "2026-12-09T16:00:00+09:00", "energy_kcal": 100, "meal_type": "brunch"}"""
            )
        assertEquals(
            androidx.health.connect.client.records.MealType.MEAL_TYPE_UNKNOWN,
            entry.mealType,
        )
    }
}

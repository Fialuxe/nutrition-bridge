package jp.mu.nutritionbridge

import androidx.health.connect.client.records.MealType
import androidx.health.connect.client.records.NutritionRecord
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.units.Energy
import androidx.health.connect.client.units.Mass
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import org.json.JSONObject

/**
 * One meal entry, parsed from a relay JSON file (SPEC section 3).
 *
 * The JSON keys mirror the Health Connect [NutritionRecord] fields. Every
 * nutrient is optional except energy; unknown keys are ignored so newer AI
 * writers can add fields without breaking older app versions.
 */
data class MealEntry(
    val id: String,
    val startTime: Instant,
    val endTime: Instant,
    val zoneOffset: ZoneOffset,
    val mealType: Int,
    val name: String?,
    // Macronutrients and energy. Mass values are in grams.
    val energyKcal: Double,
    val proteinG: Double?,
    val totalFatG: Double?,
    val saturatedFatG: Double?,
    val monounsaturatedFatG: Double?,
    val polyunsaturatedFatG: Double?,
    val totalCarbsG: Double?,
    val sugarG: Double?,
    val dietaryFiberG: Double?,
    val sodiumG: Double?,
    val cholesterolMg: Double?,
    // Micronutrients. Mass values are in grams unless the name says otherwise.
    val biotinG: Double?,
    val caffeineG: Double?,
    val calciumG: Double?,
    val chlorideG: Double?,
    val chromiumG: Double?,
    val copperG: Double?,
    val folateG: Double?,
    val folicAcidG: Double?,
    val iodineG: Double?,
    val ironG: Double?,
    val magnesiumG: Double?,
    val manganeseG: Double?,
    val molybdenumG: Double?,
    val niacinG: Double?,
    val pantothenicAcidG: Double?,
    val phosphorusG: Double?,
    val potassiumG: Double?,
    val riboflavinG: Double?,
    val seleniumG: Double?,
    val thiaminG: Double?,
    val vitaminAG: Double?,
    val vitaminB12G: Double?,
    val vitaminB6G: Double?,
    val vitaminCG: Double?,
    val vitaminDG: Double?,
    val vitaminEG: Double?,
    val vitaminKG: Double?,
    val zincG: Double?,
) {
    /** Builds the Health Connect record; only non-null nutrients are set. */
    fun toRecord(): NutritionRecord =
        NutritionRecord(
            startTime = startTime,
            endTime = endTime,
            startZoneOffset = zoneOffset,
            endZoneOffset = zoneOffset,
            energy = Energy.kilocalories(energyKcal),
            protein = proteinG?.let { Mass.grams(it) },
            totalFat = totalFatG?.let { Mass.grams(it) },
            saturatedFat = saturatedFatG?.let { Mass.grams(it) },
            monounsaturatedFat = monounsaturatedFatG?.let { Mass.grams(it) },
            polyunsaturatedFat = polyunsaturatedFatG?.let { Mass.grams(it) },
            totalCarbohydrate = totalCarbsG?.let { Mass.grams(it) },
            sugar = sugarG?.let { Mass.grams(it) },
            dietaryFiber = dietaryFiberG?.let { Mass.grams(it) },
            sodium = sodiumG?.let { Mass.grams(it) },
            cholesterol = cholesterolMg?.let { Mass.milligrams(it) },
            biotin = biotinG?.let { Mass.grams(it) },
            caffeine = caffeineG?.let { Mass.grams(it) },
            calcium = calciumG?.let { Mass.grams(it) },
            chloride = chlorideG?.let { Mass.grams(it) },
            chromium = chromiumG?.let { Mass.grams(it) },
            copper = copperG?.let { Mass.grams(it) },
            folate = folateG?.let { Mass.grams(it) },
            folicAcid = folicAcidG?.let { Mass.grams(it) },
            iodine = iodineG?.let { Mass.grams(it) },
            iron = ironG?.let { Mass.grams(it) },
            magnesium = magnesiumG?.let { Mass.grams(it) },
            manganese = manganeseG?.let { Mass.grams(it) },
            molybdenum = molybdenumG?.let { Mass.grams(it) },
            niacin = niacinG?.let { Mass.grams(it) },
            pantothenicAcid = pantothenicAcidG?.let { Mass.grams(it) },
            phosphorus = phosphorusG?.let { Mass.grams(it) },
            potassium = potassiumG?.let { Mass.grams(it) },
            riboflavin = riboflavinG?.let { Mass.grams(it) },
            selenium = seleniumG?.let { Mass.grams(it) },
            thiamin = thiaminG?.let { Mass.grams(it) },
            vitaminA = vitaminAG?.let { Mass.grams(it) },
            vitaminB12 = vitaminB12G?.let { Mass.grams(it) },
            vitaminB6 = vitaminB6G?.let { Mass.grams(it) },
            vitaminC = vitaminCG?.let { Mass.grams(it) },
            vitaminD = vitaminDG?.let { Mass.grams(it) },
            vitaminE = vitaminEG?.let { Mass.grams(it) },
            vitaminK = vitaminKG?.let { Mass.grams(it) },
            zinc = zincG?.let { Mass.grams(it) },
            mealType = mealType,
            name = name,
            // clientRecordId carries the entry UUID: re-importing the same
            // file upserts the same record instead of duplicating it.
            // The pinned client (1.1.0-alpha10) has no Metadata factory
            // helpers — the named-argument constructor is the only way to
            // build one, and the defaults are insert-safe: id stays
            // EMPTY_ID (the provider assigns the real id), dataOrigin is
            // filled in by the provider with this app's package, and
            // clientRecordVersion defaults to 0, which the provider
            // accepts for both first insert and same-version upsert.
            metadata =
                Metadata(
                    clientRecordId = id,
                    recordingMethod = Metadata.RECORDING_METHOD_MANUAL_ENTRY,
                ),
        )

    companion object {
        // Validation ceilings (SPEC section 5). Generous on purpose: the
        // point is to reject physically impossible values, not to judge
        // anyone's diet. Mass ceilings are in grams.
        private const val MAX_ENERGY_KCAL = 10_000.0
        private const val MAX_MACRO_G = 5_000.0
        private const val MAX_MICRO_MG = 100_000.0
        private const val MAX_MICRO_MCG = 1_000_000.0
        private const val MAX_CHOLESTEROL_MG = 10_000.0
        private const val MAX_NAME_LENGTH = 200

        /** Maps the JSON `meal_type` string to a [MealType] constant. */
        fun mealTypeOf(raw: String?): Int =
            when (raw?.lowercase()) {
                "breakfast" -> MealType.MEAL_TYPE_BREAKFAST
                "lunch" -> MealType.MEAL_TYPE_LUNCH
                "dinner" -> MealType.MEAL_TYPE_DINNER
                "snack" -> MealType.MEAL_TYPE_SNACK
                else -> MealType.MEAL_TYPE_UNKNOWN
            }

        /** Strips control characters and caps the length (SPEC section 5). */
        fun sanitizeName(raw: String?): String? {
            val cleaned = raw?.filter { !it.isISOControl() }?.trim()?.take(MAX_NAME_LENGTH)
            return cleaned?.ifEmpty { null }
        }

        /**
         * Parses and validates one relay file.
         *
         * @throws IllegalArgumentException with a human-readable reason when
         * the entry is unusable; the importer records that reason and moves
         * on to the next file instead of aborting the whole sync.
         */
        fun parse(jsonText: String): MealEntry {
            val json =
                try {
                    JSONObject(jsonText)
                } catch (e: Exception) {
                    throw IllegalArgumentException("not a JSON object")
                }

            val id = json.optString("id").trim()
            require(id.isNotEmpty()) { "missing id" }
            require(id.length <= 128) { "id too long" }

            val parsedTime =
                try {
                    OffsetDateTime.parse(json.optString("datetime"))
                } catch (e: Exception) {
                    throw IllegalArgumentException("missing or invalid datetime")
                }
            val start = parsedTime.toInstant()
            // A meal with no explicit end is recorded as a 30-minute span.
            val end =
                if (json.has("end_datetime")) {
                    try {
                        OffsetDateTime.parse(json.getString("end_datetime")).toInstant()
                    } catch (e: Exception) {
                        throw IllegalArgumentException("invalid end_datetime")
                    }
                } else {
                    start.plusSeconds(30 * 60)
                }
            require(end.isAfter(start)) { "end_datetime must be after datetime" }

            fun required(key: String, max: Double): Double {
                require(json.has(key)) { "missing $key" }
                val value = json.optDouble(key, Double.NaN)
                require(!value.isNaN() && value in 0.0..max) { "$key out of range" }
                return value
            }

            fun optional(key: String, max: Double): Double? {
                if (!json.has(key) || json.isNull(key)) return null
                val value = json.optDouble(key, Double.NaN)
                require(!value.isNaN() && value in 0.0..max) { "$key out of range" }
                return value
            }

            // Milligrams in JSON, converted to grams for the record.
            fun optionalMg(key: String): Double? = optional(key, MAX_MICRO_MG)?.div(1_000)
            // Micrograms in JSON, converted to grams for the record.
            fun optionalMcg(key: String): Double? = optional(key, MAX_MICRO_MCG)?.div(1_000_000)

            return MealEntry(
                id = id,
                startTime = start,
                endTime = end,
                zoneOffset = parsedTime.offset,
                mealType = mealTypeOf(json.optString("meal_type")),
                name = sanitizeName(json.optString("name").ifEmpty { null }),
                energyKcal = required("energy_kcal", MAX_ENERGY_KCAL),
                proteinG = optional("protein_g", MAX_MACRO_G),
                totalFatG = optional("total_fat_g", MAX_MACRO_G),
                saturatedFatG = optional("saturated_fat_g", MAX_MACRO_G),
                monounsaturatedFatG = optional("monounsaturated_fat_g", MAX_MACRO_G),
                polyunsaturatedFatG = optional("polyunsaturated_fat_g", MAX_MACRO_G),
                totalCarbsG = optional("total_carbs_g", MAX_MACRO_G),
                sugarG = optional("sugar_g", MAX_MACRO_G),
                dietaryFiberG = optional("dietary_fiber_g", MAX_MACRO_G),
                sodiumG = optional("sodium_g", MAX_MACRO_G),
                cholesterolMg = optional("cholesterol_mg", MAX_CHOLESTEROL_MG),
                biotinG = optionalMcg("biotin_mcg"),
                caffeineG = optionalMg("caffeine_mg"),
                calciumG = optionalMg("calcium_mg"),
                chlorideG = optionalMg("chloride_mg"),
                chromiumG = optionalMcg("chromium_mcg"),
                copperG = optionalMg("copper_mg"),
                folateG = optionalMcg("folate_mcg"),
                folicAcidG = optionalMcg("folic_acid_mcg"),
                iodineG = optionalMcg("iodine_mcg"),
                ironG = optionalMg("iron_mg"),
                magnesiumG = optionalMg("magnesium_mg"),
                manganeseG = optionalMg("manganese_mg"),
                molybdenumG = optionalMcg("molybdenum_mcg"),
                niacinG = optionalMg("niacin_mg"),
                pantothenicAcidG = optionalMg("pantothenic_acid_mg"),
                phosphorusG = optionalMg("phosphorus_mg"),
                potassiumG = optionalMg("potassium_mg"),
                riboflavinG = optionalMg("vitamin_b2_mg"),
                seleniumG = optionalMcg("selenium_mcg"),
                thiaminG = optionalMg("vitamin_b1_mg"),
                vitaminAG = optionalMcg("vitamin_a_mcg"),
                vitaminB12G = optionalMcg("vitamin_b12_mcg"),
                vitaminB6G = optionalMg("vitamin_b6_mg"),
                vitaminCG = optionalMg("vitamin_c_mg"),
                vitaminDG = optionalMcg("vitamin_d_mcg"),
                vitaminEG = optionalMg("vitamin_e_mg"),
                vitaminKG = optionalMcg("vitamin_k_mcg"),
                zincG = optionalMg("zinc_mg"),
            )
        }
    }
}

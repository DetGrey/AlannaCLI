package alanna.core.ir

import kotlinx.serialization.json.Json
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import kotlin.test.assertEquals

class IrValueTest {
    private val verboseJson = Json { encodeDefaults = true }

    /**
     * Checks that mapping changes only known payloads and preserves reasons on unknown values.
     */
    @ParameterizedTest
    @MethodSource("mappingCases")
    fun `map changes known values and carries other states forward`(
        source: IrValue<Int>,
        expected: IrValue<String>
    ) {
        assertEquals(expected, source.map(Int::toString))
    }

    /**
     * Checks that both JSON profiles distinguish and round-trip known, absent, and unknown states.
     */
    @ParameterizedTest
    @MethodSource("wireCases")
    fun `compact and verbose JSON round trip each state`(
        source: IrValue<Int>,
        compact: String,
        verbose: String
    ) {
        for ((json, wire) in listOf(Json to compact, verboseJson to verbose)) {
            assertEquals(json.parseToJsonElement(wire), json.parseToJsonElement(json.encodeToString(source)))
            assertEquals(source, json.decodeFromString<IrValue<Int>>(wire))
        }
    }

    companion object {
        /**
         * Provides a mapping case for each IR value state.
         */
        @JvmStatic
        fun mappingCases(): List<Arguments> = listOf(
            Arguments.of(IrValue.Known(2), IrValue.Known("2")),
            Arguments.of(IrValue.Absent, IrValue.Absent),
            Arguments.of(IrValue.Unknown("Read at runtime"), IrValue.Unknown("Read at runtime"))
        )

        /**
         * Provides the compact and verbose JSON encodings for each IR value state.
         */
        @JvmStatic
        fun wireCases(): List<Arguments> = listOf(
            Arguments.of(IrValue.Known(2), "2", """{"type":"known","value":2}"""),
            Arguments.of(IrValue.Absent, "null", """{"type":"absent"}"""),
            Arguments.of(
                IrValue.Unknown("Read at runtime"),
                """{"type":"unknown","reason":"Read at runtime"}""",
                """{"type":"unknown","reason":"Read at runtime"}"""
            )
        )
    }
}

package alanna.compose.parser.handlers

import alanna.compose.parser.TransformContext
import alanna.compose.testutils.PsiTestEnvironment
import alanna.compose.testutils.PsiTestExtension
import alanna.core.ir.ContainerNode
import alanna.core.ir.CounterAlignment
import alanna.core.ir.IrValue
import alanna.core.ir.LayoutDirection
import alanna.core.ir.PrimaryAlignment
import alanna.core.ir.SourceLocation
import alanna.core.ir.Spacing
import alanna.core.ir.knownOrUnknown
import alanna.core.ir.knownValue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Unit tests for [StandardContainerHandler], verifying container dispatching and callee guards.
 */
@ExtendWith(PsiTestExtension::class)
class StandardContainerHandlerTest {

    private val handler = StandardContainerHandler()
    private val dummyLocation = SourceLocation("Test.kt", 1, 1)

    /**
     * Checks that the handler supportedCallees contains Column Row Box FlowRow and FlowColumn.
     */
    @Test
    fun `supportedCallees contains Column Row Box FlowRow and FlowColumn`() {
        assertEquals(setOf("Column", "Row", "Box", "FlowRow", "FlowColumn"), handler.supportedCallees)
    }

    /**
     * Checks that the handler transforms empty container calls into ContainerNode.
     */
    @ParameterizedTest(name = "transforms empty {0} into ContainerNode with direction {1}")
    @CsvSource(
        "Column, VERTICAL",
        "Row, HORIZONTAL",
        "Box, STACK",
        "FlowRow, HORIZONTAL",
        "FlowColumn, VERTICAL"
    )
    fun `transforms empty container calls into ContainerNode`(
        calleeName: String,
        expectedDirection: LayoutDirection,
        psi: PsiTestEnvironment
    ) {
        val call = psi.parseCall("$calleeName {}")
        val context = TransformContext(
            filePath = Path.of("Test.kt"),
            document = null,
            intraFileComposables = emptyMap(),
            inliningStack = mutableSetOf(),
            extractNodesFromBlock = { _, _ -> emptyList() },
            parseExpression = { _, _ -> emptyList() },
            extractSourceLocation = { _, _ -> dummyLocation }
        )

        val nodes = handler.handle(call, dummyLocation, context)
        assertEquals(1, nodes.size)
        val container = assertIs<ContainerNode>(nodes.first())
        assertEquals(expectedDirection, container.direction.knownValue())
        assertEquals(calleeName, container.name)
        assertTrue(container.children.isEmpty())
    }

    /**
     * Checks that the handler maps flow spacing within and between lines on the correct axes.
     */
    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) | HORIZONTAL",
            "FlowColumn(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) | VERTICAL",
            "FlowRow(Modifier, Arrangement.spacedBy(6.dp), Arrangement.spacedBy(4.dp)) | HORIZONTAL",
            "FlowColumn(Modifier, Arrangement.spacedBy(6.dp), Arrangement.spacedBy(4.dp)) | VERTICAL"
        ]
    )
    fun `maps flow spacing within and between lines on the correct axes`(
        callCode: String,
        direction: LayoutDirection,
        psi: PsiTestEnvironment
    ) {
        val flow = parseFlow(callCode, psi)

        assertEquals(
            Triple(direction, Spacing.Uniform(6f), IrValue.Known(Spacing.Uniform(4f))),
            Triple(flow.direction.knownValue(), flow.spacing.knownValue(), flow.flow?.lineSpacing)
        )
    }

    /**
     * Checks that the handler reads how lines are placed independently of item alignment.
     */
    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "FlowRow(verticalArrangement = Arrangement.Center, itemVerticalAlignment = Alignment.Bottom) | CENTER",
            "FlowColumn(horizontalArrangement = Arrangement.SpaceBetween) | SPACE_BETWEEN",
            "FlowRow(verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.Bottom)) | END",
            "FlowRow(verticalArrangement = Arrangement.spacedBy(4.dp, getAlignment())) | ",
            "FlowColumn(horizontalArrangement = getArrangement()) | ",
            "FlowRow(verticalArrangement = Arrangement.SpaceAround) | ",
            "FlowRow(Modifier, Arrangement.Start) | START"
        ]
    )
    fun `reads how lines are placed independently of item alignment`(
        callCode: String,
        placement: PrimaryAlignment?,
        psi: PsiTestEnvironment
    ) {
        val flow = parseFlow(callCode, psi)
        val actual = requireNotNull(flow.flow).lineArrangement
        if (placement != null) {
            assertEquals(IrValue.Known(placement), actual)
        } else {
            assertIs<IrValue.Unknown>(actual)
        }
    }

    /**
     * Checks that the handler distinguishes absent flow limits from limits whose value is unknown.
     */
    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "FlowRow(maxItemsInEachRow = 3, maxLines = 2) | 3 | 2",
            "FlowColumn(maxItemsInEachColumn = 4) | 4 | omitted",
            "FlowRow(maxLines = getMaxLines()) | omitted | unknown",
            "FlowColumn(Modifier, Arrangement.Top, Arrangement.Start, Alignment.Start, 4, 2) | 4 | 2",
            "FlowRow(Modifier, Arrangement.Start, Arrangement.Top, Alignment.Top, 3, 0) | 3 | 0",
            "FlowRow(maxItemsInEachRow = getItemLimit()) | unknown | omitted"
        ]
    )
    fun `distinguishes absent flow limits from limits whose value is unknown`(
        callCode: String,
        items: String,
        lines: String,
        psi: PsiTestEnvironment
    ) {
        val flow = requireNotNull(parseFlow(callCode, psi).flow)

        assertEquals(
            expectedLimit(items) to expectedLimit(lines),
            flow.maxItemsPerLine to flow.maxLines
        )
    }

    /**
     * Checks that omitted line spacing maps to Compose's default of 0dp between lines,
     * so it can be compared with a Figma wrap layout that has line spacing.
     */
    @ParameterizedTest
    @ValueSource(strings = ["FlowRow()", "FlowColumn()", "FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp))"])
    fun `maps omitted line spacing to 0dp`(
        callCode: String,
        psi: PsiTestEnvironment
    ) {
        val flow = parseFlow(callCode, psi)

        assertEquals(IrValue.Known(Spacing.Uniform(0f)), flow.flow?.lineSpacing)
    }

    /**
     * Checks that the handler returns empty list when callee is not supported.
     */
    @Test
    fun `returns empty list when callee is not supported`(
        psi: PsiTestEnvironment
    ) {
        val call = psi.parseCall("LazyColumn {}")
        val context = TransformContext(
            filePath = Path.of("Test.kt"),
            document = null,
            intraFileComposables = emptyMap(),
            inliningStack = mutableSetOf(),
            extractNodesFromBlock = { _, _ -> emptyList() },
            parseExpression = { _, _ -> emptyList() },
            extractSourceLocation = { _, _ -> dummyLocation }
        )

        val nodes = handler.handle(call, dummyLocation, context)
        assertTrue(nodes.isEmpty())
    }

    private fun parseFlow(callCode: String, psi: PsiTestEnvironment): ContainerNode {
        val call = psi.parseCall("$callCode { Text(\"Item\") }")
        val context = TransformContext(
            filePath = Path.of("Test.kt"),
            document = null,
            intraFileComposables = emptyMap(),
            inliningStack = mutableSetOf(),
            extractNodesFromBlock = { _, _ -> emptyList() },
            parseExpression = { _, _ -> emptyList() },
            extractSourceLocation = { _, _ -> dummyLocation }
        )
        return assertIs<ContainerNode>(handler.handle(call, dummyLocation, context).single())
    }

    /**
     * Checks that the handler stores item placement on the counter axis.
     */
    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "FlowRow(verticalArrangement = Arrangement.Center, itemVerticalAlignment = Alignment.Bottom) | END",
            "FlowColumn(Modifier, Arrangement.Top, Arrangement.End, Alignment.CenterHorizontally) | CENTER",
            "FlowRow(itemVerticalAlignment = getAlignment()) | ",
            "FlowColumn() | START"
        ]
    )
    fun `stores item placement on the counter axis`(
        callCode: String,
        placement: CounterAlignment?,
        psi: PsiTestEnvironment
    ) {
        val actual = parseFlow(callCode, psi).alignment.counter
        if (placement != null) {
            assertEquals(IrValue.Known(placement), actual)
        } else {
            assertIs<IrValue.Unknown>(actual)
        }
    }

    private fun expectedLimit(value: String): IrValue<Int> =
        if (value == "omitted") IrValue.Absent else value.toIntOrNull().knownOrUnknown()
}

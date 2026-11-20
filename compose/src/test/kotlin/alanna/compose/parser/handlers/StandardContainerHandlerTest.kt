package alanna.compose.parser.handlers

import alanna.core.ir.knownValue
import alanna.compose.parser.TransformContext
import alanna.compose.testutils.PsiTestEnvironment
import alanna.compose.testutils.PsiTestExtension
import alanna.core.ir.ContainerNode
import alanna.core.ir.CounterAlignment
import alanna.core.ir.FlowLayout
import alanna.core.ir.IrValue
import alanna.core.ir.knownOrUnknown
import alanna.core.ir.LayoutDirection
import alanna.core.ir.PrimaryAlignment
import alanna.core.ir.SourceLocation
import alanna.core.ir.Spacing
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.nio.file.Path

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
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val call = psi.parseCall(tempDir, "$calleeName {}")
        val context = TransformContext(
            filePath = tempDir.resolve("Test.kt"),
            document = null,
            intraFileComposables = emptyMap(),
            inliningStack = mutableSetOf(),
            extractNodesFromBlock = { _, _ -> emptyList() },
            parseExpression = { _, _ -> emptyList() },
            extractSourceLocation = { _, _ -> dummyLocation }
        )

        val nodes = handler.handle(call, dummyLocation, context)
        assertEquals(1, nodes.size)
        val container = assertInstanceOf(ContainerNode::class.java, nodes.first())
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
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val flow = parseFlow(callCode, psi, tempDir)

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
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val flow = parseFlow(callCode, psi, tempDir)

        assertEquals(placement.knownOrUnknown(), requireNotNull(flow.flow).lineArrangement)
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
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val flow = parseFlow(callCode, psi, tempDir)

        assertEquals(
            FlowLayout(maxItemsPerLine = expectedLimit(items), maxLines = expectedLimit(lines)),
            flow.flow
        )
    }

    /**
     * Checks that the handler returns empty list when callee is not supported.
     */
    @Test
    fun `returns empty list when callee is not supported`(
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        val call = psi.parseCall(tempDir, "LazyColumn {}")
        val context = TransformContext(
            filePath = tempDir.resolve("Test.kt"),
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

    private fun parseFlow(callCode: String, psi: PsiTestEnvironment, tempDir: Path): ContainerNode {
        val call = psi.parseCall(tempDir, "$callCode { Text(\"Item\") }")
        val context = TransformContext(
            filePath = tempDir.resolve("Test.kt"),
            document = null,
            intraFileComposables = emptyMap(),
            inliningStack = mutableSetOf(),
            extractNodesFromBlock = { _, _ -> emptyList() },
            parseExpression = { _, _ -> emptyList() },
            extractSourceLocation = { _, _ -> dummyLocation }
        )
        return assertInstanceOf(ContainerNode::class.java, handler.handle(call, dummyLocation, context).single())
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
        psi: PsiTestEnvironment,
        @TempDir tempDir: Path
    ) {
        assertEquals(placement.knownOrUnknown(), parseFlow(callCode, psi, tempDir).alignment.counter)
    }

    private fun expectedLimit(value: String): IrValue<Int> =
        if (value == "omitted") IrValue.Absent else value.toIntOrNull().knownOrUnknown()
}

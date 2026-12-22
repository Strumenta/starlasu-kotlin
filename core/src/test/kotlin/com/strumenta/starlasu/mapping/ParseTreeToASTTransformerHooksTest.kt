package com.strumenta.starlasu.mapping

import com.strumenta.simplelang.SimpleLangLexer
import com.strumenta.simplelang.SimpleLangParser
import com.strumenta.starlasu.model.ASTNode
import com.strumenta.starlasu.model.Position
import com.strumenta.starlasu.model.hasValidParents
import com.strumenta.starlasu.model.invalidPositions
import com.strumenta.starlasu.parsing.ParseTreeOrigin
import com.strumenta.starlasu.parsing.toPosition
import com.strumenta.starlasu.parsing.withParseTreeNode
import com.strumenta.starlasu.testing.assertASTsAreEqual
import com.strumenta.starlasu.transformation.FailingASTTransformation
import com.strumenta.starlasu.transformation.TransformationContext
import com.strumenta.starlasu.validation.IssueSeverity
import org.antlr.v4.runtime.CharStreams
import org.antlr.v4.runtime.CommonTokenStream
import org.antlr.v4.runtime.ParserRuleContext
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ParseTreeToASTTransformerHooksTest {
    private fun parse(
        code: String,
        expectedErrors: Int = 0,
    ): SimpleLangParser.CompilationUnitContext {
        val lexer = SimpleLangLexer(CharStreams.fromString(code))
        val parser = SimpleLangParser(CommonTokenStream(lexer))
        val pt = parser.compilationUnit()
        assertEquals(expectedErrors, parser.numberOfSyntaxErrors)
        return pt
    }

    private fun transformer(): ParseTreeToASTTransformer {
        val transformer = ParseTreeToASTTransformer()
        transformer
            .registerRule(SimpleLangParser.CompilationUnitContext::class, CU::class)
            .withChild(CU::statements, SimpleLangParser.CompilationUnitContext::statement)
        transformer.registerRule(SimpleLangParser.DisplayStmtContext::class) { ctx ->
            DisplayIntStatement(
                value =
                    ctx
                        .expression()
                        .INT_LIT()
                        .text
                        .toInt(),
            )
        }
        transformer.registerRule(SimpleLangParser.SetStmtContext::class) { ctx ->
            SetStatement(
                variable = ctx.ID().text,
                value =
                    ctx
                        .expression()
                        .INT_LIT()
                        .text
                        .toInt(),
            )
        }
        return transformer
    }

    @Test
    fun afterHookSeesTheParseTreeOriginAndThePosition() {
        val pt = parse("set foo = 123\ndisplay 456")
        val transformer = transformer()
        val seen = mutableListOf<Triple<Any, ASTNode, Position?>>()
        transformer.registerAfterTransformation { source, nodes, _ ->
            val node = nodes.single()
            val origin = node.origin
            assertIs<ParseTreeOrigin>(origin)
            assertSame(source, origin.parseTree)
            // We record the position as seen by the hook, as opposed to the one the node has at the end
            seen.add(Triple(source, node, node.position))
        }

        val transformedCU = transformer.transform(pt) as CU

        assertEquals(3, seen.size)
        assertSame(pt.statement(0), seen[0].first)
        assertSame(transformedCU.statements[0], seen[0].second)
        assertEquals(pt.statement(0).toPosition(), seen[0].third)
        assertSame(pt.statement(1), seen[1].first)
        assertSame(transformedCU.statements[1], seen[1].second)
        assertEquals(pt.statement(1).toPosition(), seen[1].third)
        assertSame(pt, seen[2].first)
        assertSame(transformedCU, seen[2].second)
        assertEquals(pt.toPosition(), seen[2].third)
        seen.forEach { assertNotNull(it.third) }
    }

    @Test
    fun afterHookCanUseTheSourceToUpdateTheNodes() {
        val pt = parse("set foo = 123\ndisplay 456")
        val transformer = transformer()
        transformer.registerAfterTransformation { source, nodes, _ ->
            if (source is ParserRuleContext) {
                nodes.filterIsInstance<SetStatement>().forEach { it.variable = "${it.variable}@${source.start.line}" }
            }
        }
        val transformedCU = transformer.transform(pt)!!
        assertASTsAreEqual(
            CU(
                statements =
                    listOf(
                        SetStatement(variable = "foo@1", value = 123).withParseTreeNode(pt.statement(0)),
                        DisplayIntStatement(value = 456).withParseTreeNode(pt.statement(1)),
                    ),
            ).withParseTreeNode(pt),
            transformedCU,
            considerPosition = true,
        )
        assertTrue { transformedCU.hasValidParents() }
        assertNull(transformedCU.invalidPositions().firstOrNull())
    }

    @Test
    fun beforeHookTakesPrecedenceOverTheHandlingOfParseErrors() {
        val pt = parse("set foo foo 1\ndisplay 456", expectedErrors = 1)
        // Without the hook, the transformer would handle this parse tree node itself, producing a dummy node
        assertNotNull(pt.statement(0).exception)
        val transformer = transformer()
        transformer.registerBeforeTransformation { source, context, _ ->
            if (source is SimpleLangParser.SetStmtContext && source.exception != null) {
                context.addIssue("Malformed set statement", IssueSeverity.ERROR, source.toPosition())
                emptyList()
            } else {
                null
            }
        }
        val afterSources = mutableListOf<Any>()
        transformer.registerAfterTransformation { source, _, _ -> afterSources.add(source) }

        val context = TransformationContext()
        val transformedCU = transformer.transform(pt, context)!!

        assertASTsAreEqual(
            CU(statements = listOf(DisplayIntStatement(value = 456).withParseTreeNode(pt.statement(1))))
                .withParseTreeNode(pt),
            transformedCU,
            considerPosition = true,
        )
        assertEquals(1, context.issues.size)
        assertEquals("Malformed set statement", context.issues[0].message)
        assertEquals(pt.statement(0).toPosition(), context.issues[0].position)
        assertEquals(listOf<Any>(pt.statement(1), pt), afterSources)
    }

    @Test
    fun afterHookIsInvokedForNodesWithParseErrors() {
        val pt = parse("set foo = \ndisplay @@@", expectedErrors = 2)
        val failing = mutableListOf<Any>()
        val transformer = transformer()
        // The rules of this transformer would fail on such parse tree nodes: we fall back on dummy nodes
        transformer.registerRule(SimpleLangParser.SetStmtContext::class) { _ ->
            throw IllegalStateException("Parse error")
        }
        transformer.registerRule(SimpleLangParser.DisplayStmtContext::class) { _ ->
            throw IllegalStateException("Parse error")
        }
        transformer.registerAfterTransformation { source, nodes, _ ->
            if (nodes.any { it.origin is FailingASTTransformation }) {
                failing.add(source)
            }
        }
        val transformedCU = transformer.transform(pt) as CU
        assertEquals(2, transformedCU.statements.size)
        assertEquals(listOf<Any>(pt.statement(0), pt.statement(1)), failing)
    }

    @Test
    fun withoutHooksTheResultIsTheSame() {
        val pt = parse("set foo = 123\ndisplay 456")
        val plain = transformer().transform(pt)!!
        val withPassThroughHooks =
            transformer()
                .apply {
                    registerBeforeTransformation { _, _, _ -> null }
                    registerAfterTransformation { _, _, _ -> }
                }.transform(pt)!!
        val expected =
            CU(
                statements =
                    listOf(
                        SetStatement(variable = "foo", value = 123).withParseTreeNode(pt.statement(0)),
                        DisplayIntStatement(value = 456).withParseTreeNode(pt.statement(1)),
                    ),
            ).withParseTreeNode(pt)
        assertASTsAreEqual(expected, plain, considerPosition = true)
        assertASTsAreEqual(expected, withPassThroughHooks, considerPosition = true)
    }
}

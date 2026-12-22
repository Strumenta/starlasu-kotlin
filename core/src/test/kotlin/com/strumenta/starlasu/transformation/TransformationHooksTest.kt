package com.strumenta.starlasu.transformation

import com.strumenta.starlasu.model.ASTNode
import com.strumenta.starlasu.model.hasValidParents
import com.strumenta.starlasu.testing.assertASTsAreEqual
import com.strumenta.starlasu.validation.IssueSeverity
import org.junit.Test
import kotlin.reflect.KClass
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue

class TransformationHooksTest {
    private fun barToBazTransformer(): ASTTransformer {
        val transformer = ASTTransformer()
        transformer
            .registerRule(BarRoot::class, BazRoot::class)
            .withChild(BazRoot::stmts, BarRoot::stmts)
        transformer.registerRule(BarStmt::class) { s -> BazStmt(s.desc) }
        return transformer
    }

    private fun barRoot() = BarRoot(stmts = mutableListOf(BarStmt("a"), BarStmt("b")))

    @Test
    fun afterHookReceivesSourceAndNodesForEveryRule() {
        val transformer = barToBazTransformer()
        val calls = mutableListOf<Pair<Any, List<ASTNode>>>()
        transformer.registerAfterTransformation { source, nodes, _ -> calls.add(source to nodes) }

        val original = barRoot()
        val transformed = transformer.transform(original) as BazRoot

        // The hook is invoked once per source node, children first, as a node is complete only when its
        // children have been transformed
        assertEquals(3, calls.size)
        assertSame(original.stmts[0], calls[0].first)
        assertEquals(1, calls[0].second.size)
        assertSame(transformed.stmts[0], calls[0].second[0])
        assertSame(original.stmts[1], calls[1].first)
        assertSame(transformed.stmts[1], calls[1].second.single())
        assertSame(original, calls[2].first)
        assertSame(transformed, calls[2].second.single())
        assertASTsAreEqual(BazRoot(mutableListOf(BazStmt("a"), BazStmt("b"))), transformed)
        assertTrue { transformed.hasValidParents() }
    }

    @Test
    fun afterHookSeesCompleteNodes() {
        val transformer = ASTTransformer()
        transformer
            .registerRule(BarRoot::class, BazRoot::class)
            .withChild(BazRoot::stmts, BarRoot::stmts)
            .withFinalizer { root -> root.stmts.add(BazStmt("added by finalizer")) }
        transformer.registerRule(BarStmt::class) { s -> BazStmt(s.desc) }
        var checked = false
        transformer.registerAfterTransformation { source, nodes, _ ->
            if (source is BarRoot) {
                val root = nodes.single() as BazRoot
                assertEquals(listOf("a", "b", "added by finalizer"), root.stmts.map { it.desc })
                assertSame(source, root.origin)
                checked = true
            }
        }
        transformer.transform(barRoot())
        assertTrue(checked)
    }

    @Test
    fun afterHookCanUpdateNodesFromTheirSource() {
        val transformer = ASTTransformer()
        transformer
            .registerRule(CU::class, CU::class)
            .withChild(CU::statements, CU::statements)
        transformer.registerRule(SetStatement::class) { s -> SetStatement(value = s.value) }
        transformer.registerRule(DisplayIntStatement::class) { s -> DisplayIntStatement(s.value) }
        transformer.registerAfterTransformation { source, nodes, _ ->
            if (source is SetStatement) {
                nodes.filterIsInstance<SetStatement>().forEach { it.variable = source.variable.uppercase() }
            }
        }
        val transformed =
            transformer.transform(
                CU(statements = listOf(SetStatement("foo", 1), DisplayIntStatement(2), SetStatement("bar", 3))),
            )!!
        assertASTsAreEqual(
            CU(statements = listOf(SetStatement("FOO", 1), DisplayIntStatement(2), SetStatement("BAR", 3))),
            transformed,
        )
    }

    @Test
    fun afterHookReceivesAllTheNodesProducedByAMultipleTransform() {
        val transformer = ASTTransformer()
        transformer
            .registerRule(BarRoot::class, BazRoot::class)
            .withChild(BazRoot::stmts, BarRoot::stmts)
        transformer.registerMultipleTransform(BarStmt::class) { s ->
            if (s.desc == "none") listOf() else listOf(BazStmt("${s.desc}-1"), BazStmt("${s.desc}-2"))
        }
        val calls = mutableListOf<Pair<Any, List<ASTNode>>>()
        transformer.registerAfterTransformation { source, nodes, _ -> calls.add(source to nodes) }

        val original = BarRoot(stmts = mutableListOf(BarStmt("a"), BarStmt("none")))
        transformer.transform(original)

        assertEquals(3, calls.size)
        assertSame(original.stmts[0], calls[0].first)
        assertEquals(listOf("a-1", "a-2"), calls[0].second.map { (it as BazStmt).desc })
        assertSame(original.stmts[1], calls[1].first)
        assertEquals(emptyList(), calls[1].second)
    }

    @Test
    fun afterHookIsInvokedForTheDefaultTransformation() {
        val transformer = ASTTransformer()
        transformer
            .registerRule(BarRoot::class, BazRoot::class)
            .withChild(BazRoot::stmts) { stmts }
        val calls = mutableListOf<Pair<Any, List<ASTNode>>>()
        transformer.registerAfterTransformation { source, nodes, _ -> calls.add(source to nodes) }

        val original = barRoot()
        val transformed = transformer.transform(original) as BazRoot

        assertEquals(3, calls.size)
        assertSame(original.stmts[0], calls[0].first)
        assertSame(transformed.stmts[0], calls[0].second.single())
        // The origin marking the missing transformation has already been set
        assertIs<MissingASTTransformation>(calls[0].second.single().origin)
    }

    @Test
    fun hooksAreNotInvokedForNullSources() {
        val transformer = barToBazTransformer()
        var invocations = 0
        transformer.registerBeforeTransformation { _, _, _ ->
            invocations++
            null
        }
        transformer.registerAfterTransformation { _, _, _ -> invocations++ }
        assertEquals(null, transformer.transform(null))
        assertEquals(0, invocations)
    }

    @Test
    fun beforeHookReturningNullLetsTheTransformationProceed() {
        val transformer = barToBazTransformer()
        val calls = mutableListOf<Pair<Any, KClass<out ASTNode>>>()
        transformer.registerBeforeTransformation { source, _, expectedType ->
            calls.add(source to expectedType)
            null
        }

        val original = barRoot()
        val transformed = transformer.transform(original, expectedType = BazRoot::class)!!

        assertASTsAreEqual(BazRoot(mutableListOf(BazStmt("a"), BazStmt("b"))), transformed)
        // The hook is invoked before the transformation of the node, hence before the one of its children
        assertEquals(3, calls.size)
        assertSame(original, calls[0].first)
        assertEquals(BazRoot::class, calls[0].second)
        assertSame(original.stmts[0], calls[1].first)
        assertEquals(BazStmt::class, calls[1].second)
        assertSame(original.stmts[1], calls[2].first)
    }

    @Test
    fun beforeHookShortCircuitsWithReplacementNodes() {
        val transformer = ASTTransformer()
        transformer
            .registerRule(BarRoot::class, BazRoot::class)
            .withChild(BazRoot::stmts, BarRoot::stmts)
        val transformedByRule = mutableListOf<String>()
        transformer.registerRule(BarStmt::class) { s ->
            transformedByRule.add(s.desc)
            BazStmt(s.desc)
        }
        transformer.registerBeforeTransformation { source, _, _ ->
            if (source is BarStmt && source.desc == "b") {
                listOf(BazStmt("replacement-1"), BazStmt("replacement-2"))
            } else {
                null
            }
        }
        val afterSources = mutableListOf<Any>()
        transformer.registerAfterTransformation { source, _, _ -> afterSources.add(source) }

        val original = BarRoot(stmts = mutableListOf(BarStmt("a"), BarStmt("b"), BarStmt("c")))
        val transformed = transformer.transform(original) as BazRoot

        assertASTsAreEqual(
            BazRoot(
                mutableListOf(BazStmt("a"), BazStmt("replacement-1"), BazStmt("replacement-2"), BazStmt("c")),
            ),
            transformed,
        )
        assertTrue { transformed.hasValidParents() }
        // The rule is skipped for the intercepted source...
        assertEquals(listOf("a", "c"), transformedByRule)
        // ...and so are the after hooks
        assertEquals(listOf<Any>(original.stmts[0], original.stmts[2], original), afterSources)
    }

    @Test
    fun beforeHookShortCircuitsWithNoNodesAndReportsAnIssue() {
        val transformer = barToBazTransformer()
        transformer.registerBeforeTransformation { source, context, _ ->
            if (source is BarStmt && source.desc.isEmpty()) {
                context.addIssue("A statement requires a description", IssueSeverity.ERROR)
                emptyList()
            } else {
                null
            }
        }

        val context = TransformationContext()
        val original = BarRoot(stmts = mutableListOf(BarStmt("a"), BarStmt(""), BarStmt("c")))
        val transformed = transformer.transform(original, context)!!

        assertASTsAreEqual(BazRoot(mutableListOf(BazStmt("a"), BazStmt("c"))), transformed)
        assertEquals(1, context.issues.size)
        assertEquals("A statement requires a description", context.issues[0].message)
        assertEquals(IssueSeverity.ERROR, context.issues[0].severity)

        // Also when the intercepted source is the root
        val rootContext = TransformationContext()
        assertEquals(null, transformer.transform(BarStmt(""), rootContext))
        assertEquals(1, rootContext.issues.size)
    }

    @Test
    fun beforeHookTakesPrecedenceOverTheDefaultTransformation() {
        // No rules: in strict mode the transformation of an unmapped node would fail
        val transformer = ASTTransformer(faultTolerance = FaultTolerance.STRICT)
        transformer.registerBeforeTransformation { source, _, _ ->
            if (source is BarStmt) listOf(BazStmt(source.desc)) else null
        }
        assertASTsAreEqual(BazStmt("a"), transformer.transform(BarStmt("a"))!!)
    }

    @Test
    fun hooksAreInvokedInRegistrationOrder() {
        val transformer = barToBazTransformer()
        val log = mutableListOf<String>()
        transformer.registerBeforeTransformation { _, _, _ ->
            log.add("before-1")
            null
        }
        transformer.registerBeforeTransformation { source, _, _ ->
            log.add("before-2")
            if (source is BarStmt && source.desc == "intercepted") listOf(BazStmt("from before-2")) else null
        }
        transformer.registerBeforeTransformation { _, _, _ ->
            log.add("before-3")
            null
        }
        transformer.registerAfterTransformation { _, _, _ -> log.add("after-1") }
        transformer.registerAfterTransformation { _, _, _ -> log.add("after-2") }

        assertASTsAreEqual(BazStmt("a"), transformer.transform(BarStmt("a"))!!)
        assertEquals(listOf("before-1", "before-2", "before-3", "after-1", "after-2"), log)

        // The first before hook providing the nodes wins: the following ones are not invoked
        log.clear()
        assertASTsAreEqual(BazStmt("from before-2"), transformer.transform(BarStmt("intercepted"))!!)
        assertEquals(listOf("before-1", "before-2"), log)
    }

    @Test
    fun laterAfterHooksSeeTheChangesOfEarlierOnes() {
        val transformer = ASTTransformer()
        transformer.registerRule(SetStatement::class) { s -> SetStatement(s.variable, s.value) }
        transformer.registerAfterTransformation { _, nodes, _ ->
            nodes.filterIsInstance<SetStatement>().forEach { it.variable += "1" }
        }
        transformer.registerAfterTransformation { _, nodes, _ ->
            nodes.filterIsInstance<SetStatement>().forEach { it.variable += "2" }
        }
        assertASTsAreEqual(SetStatement("foo12", 3), transformer.transform(SetStatement("foo", 3))!!)
    }

    @Test
    fun overridingTransformIntoNodesStillWorks() {
        val log = mutableListOf<String>()
        val transformer =
            object : ASTTransformer() {
                override fun transformIntoNodes(
                    source: Any?,
                    context: TransformationContext,
                    expectedType: KClass<out ASTNode>,
                ): List<ASTNode> {
                    if (source is BarStmt && source.desc == "dropped") {
                        return emptyList()
                    }
                    log.add("override: before super")
                    val nodes = super.transformIntoNodes(source, context, expectedType)
                    log.add("override: after super")
                    return nodes
                }
            }
        transformer.registerRule(BarStmt::class) { s -> BazStmt(s.desc) }
        transformer.registerBeforeTransformation { _, _, _ ->
            log.add("before hook")
            null
        }
        transformer.registerAfterTransformation { _, _, _ -> log.add("after hook") }

        assertASTsAreEqual(BazStmt("a"), transformer.transform(BarStmt("a"))!!)
        assertEquals(listOf("override: before super", "before hook", "after hook", "override: after super"), log)

        log.clear()
        assertEquals(null, transformer.transform(BarStmt("dropped")))
        assertEquals(emptyList(), log)
    }

    @Test
    fun withoutHooksTheResultIsTheSame() {
        val original = barRoot()
        val plain = barToBazTransformer().transform(original)!!
        val withPassThroughHooks =
            barToBazTransformer()
                .apply {
                    registerBeforeTransformation { _, _, _ -> null }
                    registerAfterTransformation { _, _, _ -> }
                }.transform(original)!!
        assertASTsAreEqual(BazRoot(mutableListOf(BazStmt("a"), BazStmt("b"))), plain)
        assertASTsAreEqual(plain, withPassThroughHooks, considerPosition = true)
        assertSame(original, plain.origin)
        assertSame(original, withPassThroughHooks.origin)
        assertTrue { plain.hasValidParents() }
    }
}

package com.strumenta.starlasu.transformation

import com.strumenta.starlasu.model.ASTNode
import com.strumenta.starlasu.model.Origin
import com.strumenta.starlasu.model.PropertyDescription
import com.strumenta.starlasu.model.asContainment
import com.strumenta.starlasu.model.children
import com.strumenta.starlasu.model.processProperties
import com.strumenta.starlasu.model.withOrigin
import kotlin.reflect.KClass
import kotlin.reflect.KMutableProperty1
import kotlin.reflect.KParameter
import kotlin.reflect.KProperty1
import kotlin.reflect.full.createInstance
import kotlin.reflect.full.createType
import kotlin.reflect.full.isSubclassOf
import kotlin.reflect.full.memberFunctions
import kotlin.reflect.full.memberProperties
import kotlin.reflect.full.superclasses

/**
 * Thrown when a transformation rule is configured inconsistently.
 */
class ConfigurationException(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

/**
 * Policy to adopt for handling child nodes in an AST transformer.
 */
enum class ChildrenPolicy {
    /**
     * Child nodes of an AST node are set upon creation, as constructor parameters.
     */
    SET_AT_CONSTRUCTION,

    /**
     * Child nodes of an AST node are set after the creation of the parent node, using a setter method. The parent node
     * is either instantiated automatically by the AST transformer, or by user code.
     */
    SET_AFTER_CONSTRUCTION,

    /**
     * Child nodes of an AST node are not set by the AST transformer.
     */
    SKIP,
}

/**
 * Strategy to instantiate the corresponding transformed AST node given the source node.
 */
class TransformationRule<Source, Output : ASTNode>(
    val constructor: (
        Source,
        TransformationContext,
        ASTTransformer,
        TransformationRule<Source, Output>,
    ) -> List<Output>,
    var children: MutableMap<String, ChildTransformationRule<Source, *, *>?> = mutableMapOf(),
    var finalizer: (Output, TransformationContext) -> Unit = { _, _ -> },
    var childrenPolicy: ChildrenPolicy = ChildrenPolicy.SET_AFTER_CONSTRUCTION,
    var customConstructor: Boolean = true,
) {
    companion object {
        fun <Source, Output : ASTNode> single(
            singleConstructor: (
                Source,
                TransformationContext,
                ASTTransformer,
                TransformationRule<Source, Output>,
            ) -> Output?,
            children: MutableMap<String, ChildTransformationRule<Source, *, *>?> = mutableMapOf(),
            finalizer: (Output, TransformationContext) -> Unit = { _, _ -> },
            childrenPolicy: ChildrenPolicy = ChildrenPolicy.SET_AFTER_CONSTRUCTION,
        ): TransformationRule<Source, Output> =
            TransformationRule({ source, ctx, at, nf ->
                val result = singleConstructor(source, ctx, at, nf)
                if (result == null) emptyList() else listOf(result)
            }, children, finalizer, childrenPolicy)
    }

    /**
     * Specify how to convert a child. The value obtained from the conversion could either be used
     * as a constructor parameter when instantiating the parent, or be used to set the value after
     * the parent has been instantiated.
     *
     * Example using the scopedToType parameter:
     * ```
     *     on.registerRule(SASParser.DatasetOptionContext::class) { ctx ->
     *         when {
     *             ...
     *         }
     *     }
     *         .withChild(SASParser.DatasetOptionContext::macroStatementStrict, ComputedDatasetOption::computedWith, ComputedDatasetOption::class)
     *         .withChild(SASParser.DatasetOptionContext::variableList, DropDatasetOption::variables, DropDatasetOption::class)
     *         .withChild(SASParser.DatasetOptionContext::variableList, KeepDatasetOption::variables, KeepDatasetOption::class)
     *         .withChild(SASParser.DatasetOptionContext::variableList, InDatasetOption::variables, InDatasetOption::class)
     *         .withChild("indexDatasetOption.variables", IndexDatasetOption::variables, IndexDatasetOption::class)
     *  ```
     *
     *  Please note that we cannot merge this method with the variant without the type (making the type optional),
     *  as it would not permit to specify the lambda outside the list of method parameters.
     */
    fun withChild(
        targetProperty: KMutableProperty1<*, *>,
        sourceAccessor: Source.() -> Any?,
        scopedToType: KClass<*>,
    ): TransformationRule<Source, Output> =
        withChild(
            get = { source -> source.sourceAccessor() },
            set = (targetProperty as KMutableProperty1<Any, Any?>)::set,
            targetProperty.name,
            scopedToType,
            getPropertyType(targetProperty),
        )

    private fun getPropertyType(targetProperty: KProperty1<out Any, *>): KClass<out ASTNode> {
        val returnType = targetProperty.asContainment().type
        return if (returnType.isSubclassOf(ASTNode::class)) {
            returnType as KClass<out ASTNode>
        } else {
            ASTNode::class
        }
    }

    /**
     * Specify how to convert a child. The value obtained from the conversion could either be used
     * as a constructor parameter when instantiating the parent, or be used to set the value after
     * the parent has been instantiated.
     */
    fun withChild(
        targetProperty: KMutableProperty1<out Any, *>,
        sourceAccessor: Source.() -> Any?,
    ): TransformationRule<Source, Output> =
        withChild(
            get = { source -> source.sourceAccessor() },
            set = (targetProperty as KMutableProperty1<Any, Any?>)::set,
            targetProperty.name,
            null,
            getPropertyType(targetProperty),
        )

    /**
     * Specify how to convert a child. The value obtained from the conversion can only be used
     * as a constructor parameter when instantiating the parent. It cannot be used to set the value after
     * the parent has been instantiated, because the property is not mutable.
     */
    fun withChild(
        targetProperty: KProperty1<out Any, *>,
        sourceAccessor: Source.() -> Any?,
    ): TransformationRule<Source, Output> =
        withChild<Output, Any>(
            get = { source -> source.sourceAccessor() },
            null,
            targetProperty.name,
            null,
            getPropertyType(targetProperty),
        )

    /**
     * Specify how to convert a child. The value obtained from the conversion can only be used
     * as a constructor parameter when instantiating the parent. It cannot be used to set the value after
     * the parent has been instantiated, because the property is not mutable.
     *
     * Please note that we cannot merge this method with the variant without the type (making the type optional),
     * as it would not permit to specify the lambda outside the list of method parameters.
     */
    fun withChild(
        targetProperty: KProperty1<out Any, *>,
        sourceAccessor: Source.() -> Any?,
        scopedToType: KClass<*>,
    ): TransformationRule<Source, Output> =
        withChild<Output, ASTNode>(
            get = { source -> source.sourceAccessor() },
            null,
            targetProperty.name,
            scopedToType,
            getPropertyType(targetProperty),
        )

    /**
     * Specify how to convert a child. The value obtained from the conversion could either be used
     * as a constructor parameter when instantiating the parent, or be used to set the value after
     * the parent has been instantiated.
     */
    @JvmOverloads
    fun <Target : Output, Child : Any> withChild(
        get: (Source) -> Any?,
        set: ((Target, Child?) -> Unit)?,
        name: String,
        scopedToType: KClass<*>? = null,
        childType: KClass<out ASTNode> = ASTNode::class,
    ): TransformationRule<Source, Output> {
        if (childrenPolicy == ChildrenPolicy.SKIP) {
            throw ConfigurationException("Children are configured to be skipped, calling withChild is illegal")
        }
        val prefix = if (scopedToType != null) scopedToType.qualifiedName + "#" else ""
        if (set == null) {
            if (customConstructor) {
                throw ConfigurationException("A custom constructor was provided, but child $name has no setter")
            } else {
                // given we have no setter we MUST set the children at construction
                childrenPolicy = ChildrenPolicy.SET_AT_CONSTRUCTION
            }
        }

        children[prefix + name] = ChildTransformationRule(prefix + name, get, set, childType)
        return this
    }

    fun withFinalizer(finalizer: (Output, TransformationContext) -> Unit): TransformationRule<Source, Output> {
        this.finalizer = finalizer
        return this
    }

    fun withFinalizer(finalizer: (Output) -> Unit): TransformationRule<Source, Output> {
        this.finalizer = { n, _ -> finalizer(n) }
        return this
    }

    /**
     * Tells the transformer whether this factory already takes care of the node's children and no further computation
     * is desired on that subtree. E.g., when we're mapping an ANTLR parse tree, and we have a context that is only a
     * wrapper over several alternatives, and for some reason those are not labeled alternatives in ANTLR (subclasses),
     * we may configure the transformer as follows:
     *
     * ```kotlin
     * transformer.registerRule(XYZContext::class) { ctx -> transformer.transform(ctx.children[0]) }
     * ```
     *
     * However, if the result of `transformer.transform(ctx.children[0])` is an instance of a ASTNode with a child
     * for which `withChild` was configured, the transformer will think that it has to populate that child,
     * according to the configuration determined by reflection. When it tries to do so, the "source" of the node will
     * be an instance of `XYZContext` that may not have a child with a corresponding name, and the transformation will
     * fail – or worse, it will map an unrelated node.
     */
    fun skipChildren(skip: Boolean = true): TransformationRule<Source, Output> {
        if (skip) {
            childrenPolicy = ChildrenPolicy.SKIP
        } else if (childrenPolicy == ChildrenPolicy.SKIP) {
            childrenPolicy = ChildrenPolicy.SET_AFTER_CONSTRUCTION
        }
        return this
    }

    fun getter(path: String) =
        { src: Source ->
            var sub: Any? = src
            for (elem in path.split('.')) {
                if (sub == null) {
                    break
                }
                sub = getSubExpression(sub, elem)
            }
            sub
        }

    private fun getSubExpression(
        src: Any,
        elem: String,
    ): Any? =
        if (src is Collection<*>) {
            src.map { getSubExpression(it!!, elem) }
        } else {
            val sourceProp = src::class.memberProperties.find { it.name == elem }
            if (sourceProp == null) {
                val sourceMethod =
                    src::class.memberFunctions.find { it.name == elem && it.parameters.size == 1 }
                        ?: throw Error("$elem not found in $src (${src::class})")
                sourceMethod.call(src)
            } else {
                (sourceProp as KProperty1<Any, Any>).get(src)
            }
        }
}

/**
 * Information on how to retrieve a child node.
 *
 * The setter could be null, if the property is not mutable. In that case the value
 * must necessarily be passed when constructing the parent.
 *
 * @param type the property type if single, the collection's element type if multiple
 */
data class ChildTransformationRule<Source, Target, Child : Any>(
    val name: String,
    val get: (Source) -> Any?,
    val setter: ((Target, Child?) -> Unit)?,
    val type: KClass<out ASTNode>,
) {
    fun set(
        node: Target,
        child: Child?,
    ) {
        if (setter == null) {
            throw IllegalStateException("Unable to set value $name in $node")
        }
        try {
            setter!!(node, child)
        } catch (e: Exception) {
            throw Exception("$name could not set child $child of $node using $setter", e)
        }
    }
}

/**
 * Sentinel value used to represent the information that a given property is not a child node.
 */
private val NO_CHILD_NODE = ChildTransformationRule<Any, Any, Any>("", { x -> x }, { _, _ -> }, ASTNode::class)

/**
 * How an [ASTTransformer] reacts when a node cannot be transformed.
 */
enum class FaultTolerance {
    /**
     * If a transformation fails, we'll throw an exception.
     */
    STRICT,

    /**
     * Same as [STRICT] when the failure is due to a node not being mapped; otherwise, same as [LOOSE].
     */
    THROW_ONLY_ON_UNMAPPED,

    /**
     * In case a transformation fails, we will add a node with the origin FailingASTTransformation.
     */
    LOOSE,
}

/**
 * A hook invoked by an [ASTTransformer] before transforming a source node. It returns `null` to let the regular
 * transformation proceed, or the nodes (possibly none) to use as the result of the transformation of the source node.
 *
 * @see ASTTransformer.registerBeforeTransformation
 */
typealias BeforeTransformationHook = (
    source: Any,
    context: TransformationContext,
    expectedType: KClass<out ASTNode>,
) -> List<ASTNode>?

/**
 * A hook invoked by an [ASTTransformer] after a source node has been transformed into the given nodes.
 *
 * @see ASTTransformer.registerAfterTransformation
 */
typealias AfterTransformationHook = (
    source: Any,
    nodes: List<ASTNode>,
    context: TransformationContext,
) -> Unit

/**
 * Implementation of a tree-to-tree transformation. For each source node type, we can register a factory that knows how
 * to create a transformed node. Then, this transformer can read metadata in the transformed node to recursively
 * transform and assign children.
 * If no factory is provided for a source node type, a GenericNode is created, and the processing of the subtree stops
 * there.
 */
open class ASTTransformer
    @JvmOverloads
    constructor(
        val faultTolerance: FaultTolerance = FaultTolerance.LOOSE,
        val defaultTransformation: (
            (
                source: Any?,
                context: TransformationContext,
                expectedType: KClass<out ASTNode>,
                astTransformer: ASTTransformer,
            ) -> List<ASTNode>
        )? = null,
    ) {
        /**
         * Factories that map from source tree node to target tree node.
         */
        val rules = mutableMapOf<KClass<*>, TransformationRule<*, *>>()

        private val _knownClasses = mutableMapOf<String, MutableSet<KClass<*>>>()
        val knownClasses: Map<String, Set<KClass<*>>> = _knownClasses

        /**
         * This ensures that the generated value is a single ASTNode or null.
         */
        @JvmOverloads
        fun transform(
            source: Any?,
            context: TransformationContext = TransformationContext(),
            expectedType: KClass<out ASTNode> = ASTNode::class,
        ): ASTNode? {
            val result = transformIntoNodes(source, context, expectedType)
            return when (result.size) {
                0 -> null
                1 -> {
                    val node = result.first()
                    require(node is ASTNode)
                    node
                }

                else -> throw IllegalStateException(
                    "Cannot transform into a single ASTNode as multiple nodes where produced",
                )
            }
        }

        private val beforeTransformationHooks = mutableListOf<BeforeTransformationHook>()
        private val afterTransformationHooks = mutableListOf<AfterTransformationHook>()

        /**
         * Registers a hook that is invoked before the transformation of each source node, i.e., before looking up
         * the transformation rule for it. The hook is not invoked for null sources.
         *
         * The hook returns `null` to let the regular transformation proceed. If it returns a list of nodes instead
         * (possibly empty), those nodes are used as the result of the transformation of the source node: the remaining
         * hooks registered with this method, the transformation rules, the default transformation and the hooks
         * registered with [registerAfterTransformation] are all skipped for that source node. The hook is then fully
         * responsible for the nodes it returns (e.g., for their origin and their children): the transformer only
         * sets their parent.
         *
         * Several hooks can be registered: they are invoked in registration order, until one of them returns a
         * non-null value.
         *
         * Typical usage: intercepting source nodes that should not go through the regular rules, reporting an issue
         * and deciding which nodes they produce.
         *
         * ```kotlin
         * transformer.registerBeforeTransformation { source, context, _ ->
         *     if (source is MalformedThing) {
         *         context.addIssue("Malformed thing", IssueSeverity.ERROR)
         *         emptyList()
         *     } else {
         *         null
         *     }
         * }
         * ```
         */
        fun registerBeforeTransformation(hook: BeforeTransformationHook) {
            beforeTransformationHooks.add(hook)
        }

        /**
         * Registers a hook that is invoked after a source node has been transformed, either by a transformation rule
         * or by the default transformation. It receives the source node and the nodes produced for it (possibly none).
         * It is not invoked for null sources, nor when a hook registered with [registerBeforeTransformation] provided
         * the nodes.
         *
         * When the hook is invoked the nodes are complete: their children have been transformed (so the hooks have
         * already been invoked for the descendants), the finalizer of the rule has been executed, and the origin has
         * been assigned. In particular, with a [com.strumenta.starlasu.mapping.ParseTreeToASTTransformer] the nodes
         * already have their parse tree origin, and therefore their position.
         *
         * Several hooks can be registered: they are all invoked, in registration order.
         *
         * Typical usage: setting something on the produced nodes from the source node, independently of the rule
         * which produced them.
         *
         * ```kotlin
         * transformer.registerAfterTransformation { source, nodes, _ ->
         *     nodes.filterIsInstance<Documented>().forEach { it.documentation = documentationOf(source) }
         * }
         * ```
         */
        fun registerAfterTransformation(hook: AfterTransformationHook) {
            afterTransformationHooks.add(hook)
        }

        /**
         * Performs the transformation of a node and, recursively, its descendants.
         *
         * To customize the transformation of many source node types at once, prefer [registerBeforeTransformation]
         * and [registerAfterTransformation] to overriding this method.
         */
        @JvmOverloads
        open fun transformIntoNodes(
            source: Any?,
            context: TransformationContext,
            expectedType: KClass<out ASTNode> = ASTNode::class,
        ): List<ASTNode> {
            if (source == null) {
                return emptyList()
            }
            if (source is Collection<*>) {
                throw Error("Mapping error: received collection when value was expected")
            }
            for (hook in beforeTransformationHooks) {
                val nodes = hook(source, context, expectedType)
                if (nodes != null) {
                    nodes.forEach { node -> node.parent = context.parent }
                    return nodes
                }
            }
            val nodes = transformSourceIntoNodes(source, context, expectedType)
            afterTransformationHooks.forEach { hook -> hook(source, nodes, context) }
            return nodes
        }

        /**
         * The regular transformation of a non-null source node: it applies the transformation rule registered for
         * the source node or, when there is none, the default transformation.
         *
         * It is invoked by [transformIntoNodes] after the hooks registered with [registerBeforeTransformation] and
         * before the ones registered with [registerAfterTransformation]. Subclasses can override it to change how
         * all nodes are produced (e.g., to assign an origin to them), without interfering with the hooks.
         */
        protected open fun transformSourceIntoNodes(
            source: Any,
            context: TransformationContext,
            expectedType: KClass<out ASTNode>,
        ): List<ASTNode> {
            val transform = getTransformationRule<Any, ASTNode>(source::class as KClass<Any>)
            val nodes: List<ASTNode>
            if (transform != null) {
                nodes = makeNodes(transform, source, context)
                val parent = context.parent
                if (transform.childrenPolicy == ChildrenPolicy.SET_AFTER_CONSTRUCTION) {
                    nodes.forEach { node ->
                        context.parent = node
                        setChildren(transform, source, context)
                    }
                }
                context.parent = parent
                nodes.forEach { node ->
                    transform.finalizer(node, context)
                    node.parent = parent
                }
            } else {
                if (defaultTransformation == null && faultTolerance != FaultTolerance.LOOSE) {
                    throw IllegalStateException(
                        "Unable to translate node $source (class ${source::class.qualifiedName})",
                    )
                }
                nodes = defaultNodes(source, context, expectedType)
                nodes.filter { it.origin == null }.forEach { node ->
                    node.origin = MissingASTTransformation(asOrigin(source, context), source, expectedType)
                }
            }
            return nodes
        }

        protected fun defaultNodes(
            source: Any,
            context: TransformationContext,
            expectedType: KClass<out ASTNode>,
            nullable: Boolean = false,
        ): List<ASTNode> =
            defaultTransformation?.invoke(source, context, expectedType, this)
                ?: if (nullable) {
                    listOf()
                } else if (expectedType.isDirectlyOrIndirectlyInstantiable()) {
                    try {
                        val node = expectedType.dummyInstance()
                        listOf(node)
                    } catch (e: Exception) {
                        throw IllegalStateException(
                            "Unable to instantiate desired node type ${expectedType.qualifiedName}",
                            e,
                        )
                    }
                } else {
                    throw IllegalStateException(
                        "Unable to translate node $source (class ${source::class.qualifiedName})",
                    )
                }

        protected open fun setChildren(
            rule: TransformationRule<Any, ASTNode>,
            source: Any,
            context: TransformationContext,
        ) {
            val node = context.parent!!
            node.processProperties { pd ->
                val childTransform = rule.getChildTransformationRule<Any, ASTNode, Any>(node, pd.name)
                if (childTransform != null) {
                    if (childTransform != NO_CHILD_NODE) {
                        setChild(childTransform, source, context, pd)
                    }
                } else {
                    rule.children[getChildKey(node.nodeType, pd.name)] = NO_CHILD_NODE
                }
            }
        }

        open fun asOrigin(
            source: Any,
            context: TransformationContext,
        ): Origin? = source as? Origin

        protected open fun setChild(
            childTransformationRule: ChildTransformationRule<*, *, *>,
            source: Any,
            context: TransformationContext,
            pd: PropertyDescription,
        ) {
            val node = context.parent!!
            val childFactory = childTransformationRule as ChildTransformationRule<Any, Any, Any>
            val childrenSource = childFactory.get(getSource(node, source))
            val child: Any? =
                if (pd.multiple) {
                    (childrenSource as List<*>?)
                        ?.map {
                            transformIntoNodes(it, context, childFactory.type)
                        }?.flatten() ?: listOf<ASTNode>()
                } else {
                    transform(childrenSource, context)
                }
            try {
                childTransformationRule.set(node, child)
            } catch (e: IllegalArgumentException) {
                throw Error("Could not set child $childTransformationRule", e)
            }
        }

        protected open fun getSource(
            node: ASTNode,
            source: Any,
        ): Any = source

        protected open fun <S : Any, T : ASTNode> makeNodes(
            rule: TransformationRule<S, T>,
            source: S,
            context: TransformationContext,
        ): List<ASTNode> {
            val nodes = rule.constructor(source, context, this, rule)
            nodes.forEach { node ->
                if (node.origin == null) {
                    node.withOrigin(asOrigin(source, context))
                }
            }
            return nodes
        }

        protected open fun <S : Any, T : ASTNode> getTransformationRule(kClass: KClass<S>): TransformationRule<S, T>? {
            val rule = rules[kClass]
            if (rule != null) {
                return rule as TransformationRule<S, T>
            } else {
                if (kClass == Any::class) {
                    return null
                }
                for (superclass in kClass.superclasses) {
                    val rule = getTransformationRule<S, T>(superclass as KClass<S>)
                    if (rule != null) {
                        return rule
                    }
                }
            }
            return null
        }

        fun <S : Any, T : ASTNode> registerRule(
            kclass: KClass<S>,
            factory: (S, TransformationContext, ASTTransformer, TransformationRule<S, T>) -> T?,
        ): TransformationRule<S, T> {
            val transformationRule = TransformationRule.single(factory)
            rules[kclass] = transformationRule
            return transformationRule
        }

        fun <S : Any, T : ASTNode> registerMultipleTransform(
            kclass: KClass<S>,
            factory: (S, TransformationContext, ASTTransformer, TransformationRule<S, T>) -> List<T>,
        ): TransformationRule<S, T> {
            val transformationRule = TransformationRule(factory)
            rules[kclass] = transformationRule
            return transformationRule
        }

        fun <S : Any, T : ASTNode> registerRule(
            kclass: KClass<S>,
            factory: (S, TransformationContext, ASTTransformer) -> T?,
        ): TransformationRule<S, T> =
            registerRule(kclass) { source, context, transformer, _ -> factory(source, context, transformer) }

        fun <S : Any, T : ASTNode> registerRule(
            kclass: KClass<S>,
            factory: (S, TransformationContext) -> T?,
        ): TransformationRule<S, T> = registerRule(kclass) { source, context, _, _ -> factory(source, context) }

        inline fun <reified S : Any, T : ASTNode> registerRule(
            crossinline factory: S.(TransformationContext) -> T?,
        ): TransformationRule<S, T> = registerRule(S::class) { source, context, _, _ -> source.factory(context) }

        /**
         * We need T to be reified because we may need to install dummy classes of T.
         */
        inline fun <S : Any, reified T : ASTNode> registerRule(
            kclass: KClass<S>,
            crossinline factory: (S) -> T?,
        ): TransformationRule<S, T> =
            registerRule(kclass) { input, context ->
                try {
                    factory(input)
                } catch (t: NotImplementedError) {
                    if (faultTolerance != FaultTolerance.STRICT) {
                        val node = T::class.dummyInstance()
                        node.origin =
                            FailingASTTransformation(
                                asOrigin(input, context),
                                "Failed to transform $input into $kclass because the implementation is not complete " +
                                    "(${t.message}",
                            )
                        node
                    } else {
                        throw RuntimeException("Failed to transform $input into $kclass", t)
                    }
                } catch (e: Exception) {
                    if (faultTolerance != FaultTolerance.STRICT) {
                        val node = T::class.dummyInstance()
                        node.origin =
                            FailingASTTransformation(
                                asOrigin(input, context),
                                "Failed to transform $input into $kclass because of an error (${e.message})",
                            )
                        node
                    } else {
                        throw RuntimeException("Failed to transform $input into $kclass", e)
                    }
                }
            }

        fun <S : Any, T : ASTNode> registerMultipleTransform(
            kclass: KClass<S>,
            factory: (S) -> List<T>,
        ): TransformationRule<S, T> = registerMultipleTransform(kclass) { input, _, _, _ -> factory(input) }

        inline fun <reified S : Any, reified T : ASTNode> registerRule(): TransformationRule<S, T> =
            registerRule(S::class, T::class)
                .apply { customConstructor = false }

        inline fun <reified S : Any> notTranslateDirectly(): TransformationRule<S, ASTNode> =
            registerRule<S, ASTNode> {
                throw java.lang.IllegalStateException(
                    "A ASTNode of this type (${this.javaClass.canonicalName}) should never be translated directly. " +
                        "It is expected that the container will not delegate the translation of this node but it " +
                        "will handle it directly",
                )
            }

        private fun <S : Any, T : ASTNode> parameterValue(
            kParameter: KParameter,
            source: S,
            childTransformationRule: ChildTransformationRule<Any, T, Any>,
            context: TransformationContext,
        ): ParameterValue =
            when (val childSource = childTransformationRule.get.invoke(source)) {
                null -> {
                    AbsentParameterValue
                }

                is List<*> -> {
                    PresentParameterValue(
                        childSource
                            .map { transformIntoNodes(it, context) }
                            .flatten()
                            .toMutableList(),
                    )
                }

                is String -> {
                    PresentParameterValue(childSource)
                }

                else -> {
                    if (kParameter.type == String::class.createType()) {
                        val string = asString(childSource)
                        if (string != null) {
                            PresentParameterValue(string)
                        } else {
                            AbsentParameterValue
                        }
                    } else if ((kParameter.type.classifier as? KClass<*>)?.isSubclassOf(Collection::class) == true) {
                        PresentParameterValue(transformIntoNodes(childSource, context))
                    } else {
                        PresentParameterValue(transform(childSource, context))
                    }
                }
            }

        protected open fun asString(source: Any): String? = null

        /**
         * Registers a factory that will be used to translate nodes of type S.
         *
         * @param source the class of the source node
         * @param target the class of the target node
         * @param nodeType the [ASTNode.nodeType] of the target node. Normally, the node type is the same as the class name,
         * however, [ASTNode] subclasses may want to override it, and in that case, the parameter must be provided explicitly.
         */
        fun <S : Any, T : ASTNode> registerRule(
            source: KClass<S>,
            target: KClass<T>,
            nodeType: String = target.qualifiedName!!,
        ): TransformationRule<S, T> {
            registerKnownClass(target)
            // We are looking for any constructor with does not take parameters or have default
            // values for all its parameters
            val emptyLikeConstructor = target.constructors.find { it.parameters.all { param -> param.isOptional } }
            val transformationRule =
                TransformationRule.single(
                    { source: S, context, _, thisTransform ->
                        if (target.isSealed) {
                            throw IllegalStateException("Unable to instantiate sealed class $target")
                        }

                        fun getConstructorParameterValue(kParameter: KParameter): ParameterValue {
                            try {
                                val childTransform =
                                    thisTransform.getChildTransformationRule<Any, T, Any>(
                                        nodeType,
                                        kParameter.name!!,
                                    )
                                if (childTransform == null) {
                                    if (kParameter.isOptional) {
                                        return AbsentParameterValue
                                    }
                                    throw java.lang.IllegalStateException(
                                        "We do not know how to produce parameter ${kParameter.name!!} for $target",
                                    )
                                } else {
                                    return parameterValue(kParameter, source, childTransform, context)
                                }
                            } catch (t: Throwable) {
                                throw RuntimeException(
                                    "Issue while populating parameter ${kParameter.name} in " +
                                        "constructor ${target.qualifiedName}.${target.preferredConstructor()}",
                                    t,
                                )
                            }
                        }
                        // We check `childrenSetAtConstruction` and not `emptyLikeConstructor` because, while we set this value
                        // initially based on `emptyLikeConstructor` being equal to null, this can be later changed in `withChild`,
                        // so we should really check the value that `childrenSetAtConstruction` time has when we actually invoke
                        // the factory.
                        val instance =
                            if (thisTransform.childrenPolicy == ChildrenPolicy.SET_AT_CONSTRUCTION) {
                                val constructor = target.preferredConstructor()
                                val constructorParamValues =
                                    constructor.parameters
                                        .map { it to getConstructorParameterValue(it) }
                                        .filter { it.second is PresentParameterValue }
                                        .associate { it.first to (it.second as PresentParameterValue).value }
                                try {
                                    val instance = constructor.callBy(constructorParamValues)
                                    instance.children.forEach { child -> child.parent = instance }
                                    instance
                                } catch (t: Throwable) {
                                    throw RuntimeException(
                                        "Invocation of constructor $constructor failed. " +
                                            "We passed: ${
                                                constructorParamValues.map { "${it.key.name}=${it.value}" }
                                                    .joinToString(", ")
                                            }",
                                        t,
                                    )
                                }
                            } else {
                                if (emptyLikeConstructor == null) {
                                    throw RuntimeException(
                                        "childrenSetAtConstruction is not set but there is no empty like " +
                                            "constructor for $target",
                                    )
                                }
                                target.createInstance()
                            }
                        if (instance.nodeType != nodeType) {
                            throw RuntimeException(
                                "Configuration exception: nodeType of instance of $target is " +
                                    "${instance.nodeType} instead of $nodeType",
                            )
                        }
                        instance
                    },
                    // If I do not have an emptyLikeConstructor, then I am forced to invoke a constructor with parameters and
                    // therefore setting the children at construction time.
                    // Note that we are assuming that either we set no children at construction time or we set all of them
                    childrenPolicy =
                        if (emptyLikeConstructor == null) {
                            ChildrenPolicy.SET_AT_CONSTRUCTION
                        } else {
                            ChildrenPolicy.SET_AFTER_CONSTRUCTION
                        },
                )
            transformationRule.customConstructor = false
            rules[source] = transformationRule
            return transformationRule
        }

        /**
         * Here the method needs to be inlined and the type parameter reified as in the invoked
         * registerRule we need to access the nodeClass
         */
        inline fun <reified T : ASTNode> registerIdentityTransformation(nodeClass: KClass<T>) =
            registerRule(nodeClass) { node -> node }.skipChildren()

        private fun registerKnownClass(target: KClass<*>) {
            val qualifiedName = target.qualifiedName
            val packageName =
                if (qualifiedName != null) {
                    val endIndex = qualifiedName.lastIndexOf('.')
                    if (endIndex >= 0) {
                        qualifiedName.substring(0, endIndex)
                    } else {
                        ""
                    }
                } else {
                    ""
                }
            val set = _knownClasses.computeIfAbsent(packageName) { mutableSetOf() }
            set.add(target)
        }
    }

private fun <Source : Any, Target : ASTNode, Child : Any> TransformationRule<*, *>.getChildTransformationRule(
    node: Target,
    parameterName: String,
): ChildTransformationRule<Source, Target, Child>? = getChildTransformationRule(node.nodeType, parameterName)

private fun <Source : Any, Target : ASTNode, Child : Any> TransformationRule<*, *>.getChildTransformationRule(
    nodeType: String,
    parameterName: String,
): ChildTransformationRule<Source, Target, Child>? {
    val childKey = getChildKey(nodeType, parameterName)
    var childRule = this.children[childKey]
    if (childRule == null) {
        childRule = this.children[parameterName]
    }
    return childRule as ChildTransformationRule<Source, Target, Child>?
}

private fun <Target : Any> getChildKey(
    nodeClass: KClass<out Target>,
    parameterName: String,
): String = getChildKey(nodeClass.qualifiedName!!, parameterName)

private fun getChildKey(
    nodeType: String,
    parameterName: String,
): String = "$nodeType#$parameterName"

private sealed class ParameterValue

private class PresentParameterValue(
    val value: Any?,
) : ParameterValue()

private object AbsentParameterValue : ParameterValue()

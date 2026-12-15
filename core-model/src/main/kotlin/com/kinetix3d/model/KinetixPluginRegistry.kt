/*
 * Kinetix3D Studio — core-model
 * Phase 5 plugin registry. Pure Kotlin: no android.*, no GL, no UI.
 *
 * Third-party operators annotate their class with [KinetixPlugin]; the registry
 * tracks [PluginOperatorDescriptor]s on top of [KinetixOperatorCatalog.all],
 * rejects duplicate operator ids and re-validates schema invariants
 * (unique socket/param/mode keys, valid visibleParams references).
 */

package com.kinetix3d.model

import java.util.concurrent.atomic.AtomicLong

/** Marks a plugin class as a Kinetix operator provider. */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
annotation class KinetixPlugin(
    val id: String,
    val version: Int = 1,
)

/** Contract implemented by classes annotated with [KinetixPlugin]. */
interface KinetixPluginProvider {
    fun provideDescriptor(): PluginOperatorDescriptor
}

/** One registered operator: its [schema], whether it ships built-in, and free-form [tags]. */
data class PluginOperatorDescriptor(
    val schema: KinetixOperatorSchema,
    val builtIn: Boolean = true,
    val tags: Set<String> = emptySet(),
) {
    /** Convenience accessor mirroring [KinetixOperatorSchema.id]. */
    val id: String
        get() = schema.id
}

/**
 * Ordered registry of operator descriptors. Backed by [KinetixOperatorCatalog.all]
 * (see [fromCatalog]); `byId`/`requireById` mirror [KinetixOperatorCatalog].
 *
 * Thread-safe: [default] is shared across threads, so every read/write takes [lock].
 */
class KinetixPluginRegistry private constructor(
    initial: List<PluginOperatorDescriptor>,
) {
    private val lock = Any()
    private val descriptors = LinkedHashMap<String, PluginOperatorDescriptor>()
    private val revisionCounter = AtomicLong(0L)

    init {
        initial.forEach { registerInternal(it, replace = false) }
    }

    /** Monotonically incremented whenever descriptors are added or removed. */
    val revision: Long get() = revisionCounter.get()

    /** Every registered schema, in registration order. */
    fun all(): List<KinetixOperatorSchema> = synchronized(lock) { descriptors.values.map { it.schema } }

    /** Every registered descriptor, in registration order. */
    fun descriptors(): List<PluginOperatorDescriptor> = synchronized(lock) { descriptors.values.toList() }

    /** Every registered descriptor, in registration order. */
    fun allDescriptors(): List<PluginOperatorDescriptor> = descriptors()

    /** Every registered schema, in registration order. */
    fun allSchemas(): List<KinetixOperatorSchema> = all()

    /** Schemas in [category], in registration order. */
    fun byCategory(category: OperatorCategory): List<KinetixOperatorSchema> =
        synchronized(lock) { descriptors.values.filter { it.schema.category == category }.map { it.schema } }

    /** Descriptors in [category], in registration order. */
    fun descriptorsByCategory(category: OperatorCategory): List<PluginOperatorDescriptor> =
        synchronized(lock) { descriptors.values.filter { it.schema.category == category } }

    /** Schema for [id], or null. Compatible with [KinetixOperatorCatalog.byId]. */
    fun byId(id: String): KinetixOperatorSchema? = synchronized(lock) { descriptors[id]?.schema }

    /** Schema for [id]. Compatible with [KinetixOperatorCatalog.requireById]. */
    fun requireById(id: String): KinetixOperatorSchema = requireNotNull(byId(id)) { "Unknown operator schema id '$id'" }

    /** Descriptor for [id], or null. */
    fun descriptor(id: String): PluginOperatorDescriptor? = synchronized(lock) { descriptors[id] }

    /** Descriptor for [id]. */
    fun requireDescriptor(id: String): PluginOperatorDescriptor =
        requireNotNull(descriptor(id)) { "Unknown operator schema id '$id'" }

    /** Register [descriptor]; rejects duplicate ids and invalid schemas. */
    fun register(descriptor: PluginOperatorDescriptor): KinetixPluginRegistry {
        registerInternal(descriptor, replace = false)
        return this
    }

    /** Removes a non-built-in descriptor, bumping [revision]; built-ins/unknown ids return false. */
    fun unregister(id: String): Boolean =
        synchronized(lock) {
            val existing = descriptors[id] ?: return false
            if (existing.builtIn) return false
            descriptors.remove(id)
            revisionCounter.incrementAndGet()
            true
        }

    /** Removes every non-built-in descriptor, bumping [revision] when non-empty. */
    fun clearCustomPlugins() {
        synchronized(lock) {
            val custom = descriptors.values.filterNot { it.builtIn }
            if (custom.isEmpty()) return
            custom.forEach { descriptors.remove(it.id) }
            revisionCounter.incrementAndGet()
        }
    }

    /**
     * Registers a [@KinetixPlugin]-annotated [provider]. Enforces:
     * 1. Class carries [@KinetixPlugin].
     * 2. Annotation [KinetixPlugin.id] matches `descriptor.schema.id`.
     * 3. Annotation [KinetixPlugin.version] >= 1.
     * 4. Schema passes [validateSchema] and id is not already registered.
     */
    fun registerProvider(provider: KinetixPluginProvider): KinetixPluginRegistry {
        val annotation =
            requireNotNull(provider::class.java.getAnnotation(KinetixPlugin::class.java)) {
                "Provider ${provider::class.java.name} must be annotated with @KinetixPlugin"
            }
        require(annotation.id.isNotBlank()) { "@KinetixPlugin.id must not be blank" }
        require(annotation.version >= 1) { "@KinetixPlugin.version must be >= 1, got ${annotation.version}" }
        val descriptor = provider.provideDescriptor()
        require(descriptor.schema.id == annotation.id) {
            "@KinetixPlugin id '${annotation.id}' does not match schema id '${descriptor.schema.id}'"
        }
        return register(descriptor.copy(builtIn = false))
    }

    /** Instantiates a no-arg [@KinetixPlugin] [KinetixPluginProvider] class and registers it. */
    fun registerAnnotated(clazz: Class<out KinetixPluginProvider>): KinetixPluginRegistry =
        registerProvider(clazz.getDeclaredConstructor().newInstance())

    /** Complete default [ParamChannel]s for every [ParamSpec] of [schemaId]. */
    fun defaultParamsFor(schemaId: String): Map<String, ParamChannel> =
        byId(schemaId)?.let(::schemaDefaultChannels) ?: emptyMap()

    /** Sanitizes non-finite [value] to the schema default, then clamps Float/Int specs to range. */
    fun clampParam(
        schemaId: String,
        key: String,
        value: Float,
    ): Float = clampToSchema(byId(schemaId), key, value)

    private fun registerInternal(
        descriptor: PluginOperatorDescriptor,
        replace: Boolean,
    ) {
        synchronized(lock) {
            val schema = descriptor.schema
            validateSchema(schema)
            require(!descriptor.tags.any { it.isBlank() }) { "Operator '${schema.id}' has a blank tag" }
            if (!replace) {
                require(!descriptors.containsKey(schema.id)) { "Duplicate operator id '${schema.id}'" }
            }
            descriptors[schema.id] = descriptor
            revisionCounter.incrementAndGet()
        }
    }

    companion object {
        /** Shared process-wide registry pre-populated with [KinetixOperatorCatalog.all]. */
        val default: KinetixPluginRegistry = fromCatalog()

        /** Build a fresh isolated registry from [KinetixOperatorCatalog.all]. */
        fun fromCatalog(): KinetixPluginRegistry =
            KinetixPluginRegistry(KinetixOperatorCatalog.all.map { PluginOperatorDescriptor(it, builtIn = true) })

        /** Build a registry from explicit [descriptors]. */
        fun fromDescriptors(descriptors: List<PluginOperatorDescriptor>): KinetixPluginRegistry =
            KinetixPluginRegistry(descriptors)

        /** Empty registry. */
        fun empty(): KinetixPluginRegistry = KinetixPluginRegistry(emptyList())

        /**
         * Re-validate schema invariants (defensive; [KinetixOperatorSchema.init]
         * already enforces them at construction).
         */
        fun validateSchema(schema: KinetixOperatorSchema) {
            require(schema.id.isNotBlank()) { "Operator id must not be blank" }
            require(schema.sockets.isNotEmpty()) { "Operator '${schema.id}' must declare at least one socket" }
            val socketNames = schema.sockets.map { it.name }
            require(socketNames.toSet().size == socketNames.size) { "Duplicate socket name in '${schema.id}'" }
            require(schema.sockets.all { it.name.isNotBlank() }) { "Operator '${schema.id}' has a blank socket name" }
            val paramKeys = schema.params.map { it.key }
            require(paramKeys.toSet().size == paramKeys.size) { "Duplicate param key in '${schema.id}'" }
            require(paramKeys.all { it.isNotBlank() }) { "Operator '${schema.id}' has a blank param key" }
            val modeIds = schema.modes.map { it.modeId }
            require(modeIds.toSet().size == modeIds.size) { "Duplicate mode id in '${schema.id}'" }
            require(modeIds.all { it.isNotBlank() }) { "Operator '${schema.id}' has a blank mode id" }
            val known = paramKeys.toSet()
            schema.modes.forEach { mode ->
                require(mode.visibleParams.isNotEmpty()) {
                    "Mode '${mode.modeId}' in '${schema.id}' must declare visible params"
                }
                val unknown = mode.visibleParams.filterNot { it in known }
                require(unknown.isEmpty()) {
                    "Mode '${mode.modeId}' in '${schema.id}' references unknown params $unknown"
                }
            }
        }
    }
}

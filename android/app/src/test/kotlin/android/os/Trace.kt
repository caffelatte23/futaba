package android.os

// Compose traces even synchronous compositions. JVM tests do not need platform tracing.
object Trace {
    @JvmStatic
    fun beginSection(
        @Suppress("UNUSED_PARAMETER") sectionName: String,
    ) = Unit

    @JvmStatic
    fun endSection() = Unit
}

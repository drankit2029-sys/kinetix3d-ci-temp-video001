package com.kinetix3d.studio

import org.junit.Test
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * TASK-028 guard: the AndroidX Test & Espresso 3.7.0 bump is authorized for
 * androidTestImplementation only, so no runtime/APK or JVM unit-test classpath may
 * grow an instrumentation dependency and the Robolectric/Roborazzi pins stay put.
 */
class Task028DependencyAndManifestGuardTest {
    private val modules =
        listOf(
            "app",
            "core-model",
            "core-evaluator",
            "core-platform-api",
            "engine-media",
            "engine-render",
            "engine-ai",
            "ui-studio",
        )
    private val dependencyStart = Regex("^([A-Za-z0-9_]+)\\s*\\(")

    @Test
    fun versionCatalogPinsSdk37TestDependencies() {
        val catalog = catalogText()
        listOf(
            "androidxTestCore = \"1.7.0\"",
            "androidxTestRunner = \"1.7.0\"",
            "androidxTestExtJunit = \"1.3.0\"",
            "espressoCore = \"3.7.0\"",
        ).forEach { pin ->
            assertTrue(catalog.contains(pin), "missing version pin: $pin")
        }
        val expectedAliases =
            mapOf(
                "androidx-test-core" to Triple("androidx.test", "core", "androidxTestCore"),
                "androidx-test-runner" to Triple("androidx.test", "runner", "androidxTestRunner"),
                "androidx-test-ext-junit" to Triple("androidx.test.ext", "junit", "androidxTestExtJunit"),
                "androidx-test-espresso-core" to Triple("androidx.test.espresso", "espresso-core", "espressoCore"),
            )
        expectedAliases.forEach { (alias, coordinate) ->
            val line =
                catalog.lineSequence().firstOrNull { it.startsWith("$alias =") }
                    ?: fail("missing library alias: $alias")
            assertTrue(line.contains("group = \"${coordinate.first}\""), "$alias has the wrong group")
            assertTrue(line.contains("name = \"${coordinate.second}\""), "$alias has the wrong name")
            assertTrue(line.contains("version.ref = \"${coordinate.third}\""), "$alias has the wrong version.ref")
        }
    }

    @Test
    fun allEightModulesKeepAndroidTestDependenciesIsolated() {
        modules.forEach { module ->
            val text = buildFileText(module)
            assertFalse(text.contains("androidx.test:runner:1.6.2"), "$module pins the old runner")
            assertFalse(text.contains("androidx.test.ext:junit:1.2.1"), "$module pins the old ext junit")
            dependencyStatements(module).forEach { (configuration, statement) ->
                val instrumentation = statement.contains("androidx.test") || statement.contains("espresso")
                if (instrumentation) {
                    assertEquals(
                        "androidTestImplementation",
                        configuration,
                        "$module leaks a test dependency into $configuration: $statement",
                    )
                }
            }
        }
    }

    @Test
    fun uiStudioUnitTestClasspathPreservesRobolectricAndRoborazzi() {
        dependencyStatements("ui-studio")
            .filter { (configuration, _) -> configuration == "testImplementation" }
            .forEach { (_, statement) ->
                assertFalse(
                    statement.contains("espresso") || statement.contains("androidx.test.core"),
                    "ui-studio testImplementation must stay Robolectric-only: $statement",
                )
            }
        val catalog = catalogText()
        assertTrue(catalog.contains("robolectric = \"4.18.1\""), "robolectric pin changed")
        assertTrue(catalog.contains("roborazzi = \"1.80.0\""), "roborazzi pin changed")
    }

    @Test
    fun appRuntimeClasspathExcludesEspressoAndAndroidTestRunner() {
        dependencyStatements("app").forEach { (configuration, statement) ->
            assertFalse(
                statement.contains("espresso") || statement.contains("androidx.test"),
                "app must not depend on instrumentation artifacts ($configuration): $statement",
            )
        }
        assertFailsWith<ClassNotFoundException> {
            Class.forName("androidx.test.espresso.Espresso")
        }
    }

    private fun repoRoot(): File {
        var directory: File? = File("").absoluteFile
        while (directory != null) {
            if (File(directory, "settings.gradle.kts").isFile && File(directory, "gradle/libs.versions.toml").isFile) {
                return directory
            }
            directory = directory.parentFile
        }
        fail("repository root not found above ${File("").absoluteFile}")
    }

    private fun catalogText(): String = File(repoRoot(), "gradle/libs.versions.toml").readText()

    private fun buildFileText(module: String): String = File(repoRoot(), "$module/build.gradle.kts").readText()

    /**
     * Dependency statements from a module build script as (configuration, joined text)
     * pairs, joining wrapped lines until their parentheses balance.
     */
    private fun dependencyStatements(module: String): List<Pair<String, String>> {
        val statements = mutableListOf<Pair<String, String>>()
        val buffer = StringBuilder()
        var inStatement = false
        var configuration = ""
        var depth = 0
        buildFileText(module).lineSequence().forEach { rawLine ->
            val line = rawLine.substringBefore("//").trim()
            if (line.isEmpty()) return@forEach
            if (!inStatement) {
                val open = dependencyStart.find(line)?.groupValues?.get(1) ?: return@forEach
                inStatement = true
                configuration = open
                buffer.setLength(0)
                buffer.append(line)
                depth = parenDelta(line)
            } else {
                buffer.append(' ').append(line)
                depth += parenDelta(line)
            }
            if (depth <= 0) {
                statements += configuration to buffer.toString()
                inStatement = false
            }
        }
        return statements
    }

    private fun parenDelta(line: String): Int = line.count { it == '(' } - line.count { it == ')' }
}

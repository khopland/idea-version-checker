package io.github.khopland.versionchecker.gradle

import com.intellij.testFramework.LightVirtualFile
import io.github.khopland.versionchecker.repo.MavenLookup
import org.junit.Assert.assertEquals
import org.junit.Test

class GradleProviderTest {
    private val file = LightVirtualFile("build.gradle.kts")

    @Test
    fun scripts() {
        val text = """
            plugins {
                id("org.jetbrains.intellij.platform") version "2.19.0"
                id 'com.example.groovy' version '1.0'
                kotlin("jvm") version "2.4.21"
                id("no.version")
            }
            dependencies {
                implementation("com.google.guava:guava:33.0.0-jre")
                testImplementation 'junit:junit:4.13.2'
                implementation(platform("org.junit:junit-bom:5.10.0"))
                implementation("org.example:dynamic:1.+")
                implementation("org.example:templated:${'$'}version")
                // implementation("org.example:commented:1.0")
                implementation("androidx.core:core-ktx:1.12.0")
            }
        """.trimIndent()
        val declarations = GradleScripts.collect(text, file)
        assertEquals(listOf("plugin org.jetbrains.intellij.platform", "plugin com.example.groovy", "plugin org.jetbrains.kotlin.jvm",
            "com.google.guava:guava", "junit:junit", "org.junit:junit-bom", "androidx.core:core-ktx"), declarations.map { it.name })
        assertEquals(listOf("2.19.0", "1.0", "2.4.21", "33.0.0-jre", "4.13.2", "5.10.0", "1.12.0"), declarations.map { it.range.substring(text) })
        assertEquals("org.jetbrains.kotlin.jvm.gradle.plugin", (declarations[2].lookup as MavenLookup).artifactId)
        assertEquals("https://dl.google.com/dl/android/maven2", (declarations[6].lookup as MavenLookup).repos.single().base)
    }

    @Test
    fun mapsClassifiersAndQualifiedVariables() {
        val text = """
            ext.nettyVersion = '4.1.100.Final'
            dependencies {
                implementation group: 'org.apache.commons', name: 'commons-lang3', version: '3.12.0'
                implementation(group = "com.google.guava", name = "guava", version = "33.0.0-jre")
                implementation group: 'io.netty', name: 'netty-all', version: nettyVersion
                implementation group: 'io.netty', name: 'netty-buffer', version: "${'$'}nettyVersion"
                implementation group: 'org.example', name: 'managed'
                implementation 'io.netty:netty-transport:4.1.100.Final:linux-x86_64'
                implementation 'com.example:widget:1.0@aar'
                implementation "io.netty:netty-codec:${'$'}rootProject.ext.nettyVersion"
                implementation "io.netty:netty-handler:${'$'}rootProject.nettyVersion:tests"
                exclude group: 'org.example', module: 'other'
            }
        """.trimIndent()
        val declarations = GradleScripts.collect(text, file)
        assertEquals(listOf("org.apache.commons:commons-lang3 3.12.0", "com.google.guava:guava 33.0.0-jre", "io.netty:netty-all 4.1.100.Final",
            "io.netty:netty-buffer 4.1.100.Final", "io.netty:netty-transport 4.1.100.Final", "com.example:widget 1.0",
            "io.netty:netty-codec 4.1.100.Final", "io.netty:netty-handler 4.1.100.Final"), declarations.map { "${it.name} ${it.current}" })
        assertEquals("nettyVersion", declarations[2].range.substring(text))
        assertEquals("4.1.100.Final", declarations[4].range.substring(text))
        assertEquals("1.0", declarations[5].range.substring(text))
        // The variable is written once, for all its users.
        assertEquals(1, listOf(2, 3, 6, 7).map { declarations[it].edit!!.key }.distinct().size)
    }

    @Test
    fun catalogWithLiteralStrings() {
        val text = """
            [versions]
            junit = '5.10.0'
            [libraries]
            junit-api = { module = 'org.junit.jupiter:junit-jupiter-api', version.ref = 'junit' }
            guava = 'com.google.guava:guava:33.0.0-jre'
            [plugins]
            detekt = { id = 'io.gitlab.arturbosch.detekt', version = '1.23.0' }
        """.trimIndent()
        assertEquals(listOf("5.10.0", "33.0.0-jre", "1.23.0"),
            GradleCatalog.collect(text, LightVirtualFile("libs.versions.toml")).map { it.edit!!.range.substring(text) })
        assertEquals(listOf("junit-api", "guava", "detekt"), CatalogEntries.unused(text, emptyList<String>()).map { it.alias })
    }

    @Test
    fun catalog() {
        val text = """
            [versions]
            kotlin = "2.0.0"
            junit = "5.10.0"   # comment
            strict = { strictly = "1.0" }

            [libraries]
            junit-api = { module = "org.junit.jupiter:junit-jupiter-api", version.ref = "junit" }
            junit-engine = { group = "org.junit.jupiter", name = "junit-jupiter-engine", version.ref = "junit" }
            guava = "com.google.guava:guava:33.0.0-jre"
            slf4j = { module = "org.slf4j:slf4j-api", version = "2.0.9" }
            managed = { module = "org.example:managed" }
            strict-lib = { module = "org.example:strict", version.ref = "strict" }

            [plugins]
            kotlin-jvm = { id = "org.jetbrains.kotlin.jvm", version.ref = "kotlin" }
            detekt = "io.gitlab.arturbosch.detekt:1.23.0"
        """.trimIndent()
        val declarations = GradleCatalog.collect(text, LightVirtualFile("libs.versions.toml"))
        assertEquals(listOf("org.junit.jupiter:junit-jupiter-api", "org.junit.jupiter:junit-jupiter-engine", "com.google.guava:guava",
            "org.slf4j:slf4j-api", "plugin org.jetbrains.kotlin.jvm", "plugin io.gitlab.arturbosch.detekt"), declarations.map { it.name })
        // Shared references highlight the reference and edit the [versions] entry.
        assertEquals("junit", declarations[0].range.substring(text))
        assertEquals("5.10.0", declarations[0].edit!!.range.substring(text))
        assertEquals(declarations[0].edit!!.key, declarations[1].edit!!.key)
        assertEquals(listOf("5.10.0", "5.10.0", "33.0.0-jre", "2.0.9", "2.0.0", "1.23.0"), declarations.map { it.current })
        assertEquals("33.0.0-jre", declarations[2].range.substring(text))
        assertEquals("1.23.0", declarations[5].range.substring(text))
    }

    @Test
    fun thisRepositorysSettingsScript() {
        val text = java.io.File("settings.gradle.kts").readText()
        val names = GradleScripts.collect(text, file).map { it.name }
        assertEquals(listOf("plugin org.jetbrains.kotlin.jvm", "plugin org.jetbrains.changelog",
            "plugin org.gradle.toolchains.foojay-resolver-convention", "plugin org.jetbrains.intellij.platform.settings"), names)
    }
}

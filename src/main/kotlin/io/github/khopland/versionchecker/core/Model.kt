package io.github.khopland.versionchecker.core

import com.intellij.codeInsight.intention.IntentionAction
import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiFile
import com.intellij.psi.search.FilenameIndex
import com.intellij.psi.search.GlobalSearchScope

/** The published versions of one package in one place. */
class Releases(
    val versions: List<String>,
    /** Registry deprecation messages by version. */
    val deprecated: Map<String, String> = emptyMap(),
    /** When set, every listed version was published at or before this time (epoch milliseconds). */
    val allPublishedBefore: Long? = null,
    /** Publication time of one version, or null when the repository cannot tell. */
    private val publishedAt: (suspend (String) -> Long?)? = null,
    /** The repository already hides new releases, for example a Nexus quarantine on npm, so the minimum release age does not apply. */
    val ignoresMinimumAge: Boolean = false,
    /** New coordinates when the package has moved. */
    val moved: Moved? = null,
    /** What each version needs beside it, for the versions that need something. */
    val needs: Map<String, Needs> = emptyMap(),
    /** The version the publisher recommends, such as npm's `latest` tag. */
    val latest: String? = null,
) {
    /** The [versions] without the deprecated ones, such as a release published by mistake. All of them when the whole package is deprecated. */
    val maintained: List<String> by lazy { if (deprecated.isEmpty()) versions else versions.filter { it !in deprecated }.ifEmpty { versions } }

    /**
     * The versions an update of [current] may offer: [maintained], and none above [latest], where publishers keep versions
     * that are not for everyone yet. A project that is already above it has chosen to be, so it gets all of them.
     */
    fun offered(current: String): List<String> {
        val newest = latest?.takeIf { Versions.isStable(it) && Versions.compare(it, current) >= 0 } ?: return maintained
        return maintained.filter { Versions.compare(it, newest) <= 0 }
    }

    suspend fun publishedAt(version: String): Long? = publishedAt?.invoke(version)
}

/** The coordinates a package moved to, with the [newest] release there when known, and the publisher's [message]. */
data class Moved(val to: String, val newest: String? = null, val message: String? = null)

/** Fetches [Releases]. Lookups with the same [key] share one request and one cache entry. */
interface Lookup {
    val key: String
    suspend fun fetch(): Releases

    /** Whether [releaseNotes] can find a page, so the editor offers the action. */
    val hasReleaseNotes: Boolean get() = false

    /** A page with the changes in [version], such as the project's GitHub releases. Only called when the user asks. */
    suspend fun releaseNotes(version: String): String? = null
}

/** Text to replace when the user updates a declaration. [label] names what changes, for example a property. */
class Edit(val file: VirtualFile, val range: TextRange, val expected: String, val label: String? = null,
           val format: (String) -> String = { it }) {
    val key get() = "${file.path}@${range.startOffset}"
}

/**
 * One version in a build file.
 * [range] is where the warning shows, in the file that was scanned. A null [edit] means the plugin
 * can check the version but not change it, and [note] says why. [ecosystem] is where vulnerability databases
 * list the package, or null when they do not, as for Gradle plugins and wrappers. [installed] is the version a lockfile
 * resolves [current] to, such as 1.4.0 for `^1.2.3`. [install] is shared by the declarations that are installed together
 * and can conflict, and then [name] is the package name. [floats] is the kind of update an install may take without an
 * edit, as `^1.2.3` takes minor releases.
 */
class Declaration(
    val name: String,
    val range: TextRange,
    val current: String,
    val lookup: Lookup,
    val edit: Edit?,
    val note: String? = null,
    val ecosystem: Ecosystem? = null,
    val installed: String? = null,
    val install: Install? = null,
    val floats: UpdateKind? = null,
) {
    /** The version the vulnerability check uses: [installed], unless the lockfile is older than [current]. */
    val checked get() = installed?.takeIf { Versions.compare(it, current) > 0 } ?: current

    val pkg get() = ecosystem?.let { Pkg(it, name, checked) }
}

/**
 * A package that a declared dependency brings in, at the version the build resolves. [via] names the declared dependency,
 * [range] is where it is declared, and [path] lists the packages between it and [pkg]. [lookup] finds the package's
 * releases, for a safe version to pin.
 */
class Transitive(val via: String, val range: TextRange, val pkg: Pkg, val path: List<String> = emptyList(), val lookup: Lookup? = null)

/**
 * A fix that pins a package. Fixes with the same [target], such as `qs@^6` or `group:artifact`, write the same entry,
 * so only the one with the highest [version] is offered.
 */
interface PinFix : IntentionAction {
    val target: String
    val version: String
}

/** Finds declarations in the build files of one ecosystem. */
interface DeclarationProvider {
    /** File names to scan for **Update All Files**. */
    val fileNames: Collection<String>

    /** The files **Update All Files** scans. Runs in a read action. */
    fun buildFiles(project: Project, scope: GlobalSearchScope): Collection<VirtualFile> =
        fileNames.flatMap { FilenameIndex.getVirtualFilesByName(it, scope) }

    fun accepts(file: PsiFile): Boolean

    /** Runs in a read action. May read files through the VFS, such as a lockfile, but must not use the network. */
    fun collect(file: PsiFile): List<Declaration>

    /**
     * Declarations in other files that share an edit with [declarations], such as other modules that use
     * a parent POM property. They take part in the agreement on a shared version but get no warning here.
     */
    fun related(file: PsiFile, declarations: List<Declaration>): List<Declaration> = emptyList()

    /**
     * The packages that the dependencies declared in [file] bring in, as the IDE or a lockfile resolved them. Runs in a
     * read action. May read files through the VFS, but must not use the network.
     */
    fun transitive(file: PsiFile): List<Transitive> = emptyList()

    /** A fix that makes the build resolve [transitive] at [version] instead, or null when [file] cannot say so. Runs in a read action. */
    fun pin(file: PsiFile, transitive: Transitive, version: String): PinFix? = null

    /** What [file] says about its Nexus IQ application, or null when it says nothing. Runs in a read action. Must not do I/O. */
    fun application(file: PsiFile): ApplicationHint? = null

    /**
     * What [collect], [related], [transitive] and [application] read that is neither PSI nor a file in the IDE's file
     * system, such as the user's `settings.xml` or what Maven imported. [FileSnapshot] keeps what the annotators
     * collected while this is equal to what it was. Runs in a read action for every annotator, so it must stay cheap.
     */
    fun stamp(file: PsiFile): Any? = null

    companion object {
        val EP = ExtensionPointName<DeclarationProvider>("io.github.khopland.version-checker.declarationProvider")

        /**
         * Null in a project the user has not trusted. Its files name the servers to ask and can put environment variables and
         * the user's credentials in the request, as `registry=https://example.com/${TOKEN}` in `.npmrc` does.
         */
        fun forFile(file: PsiFile): DeclarationProvider? =
            if (TrustedProjects.isProjectTrusted(file.project)) EP.extensionList.firstOrNull { it.accepts(file) } else null
    }
}

sealed interface Outcome {
    /** [needs] has the checked version and the [targets], where they need something. */
    data class Updates(val targets: Targets, val deprecated: String?, val moved: Moved? = null, val needs: Map<String, Needs> = emptyMap()) : Outcome
    data class Failed(val message: String) : Outcome

    /** Not checked yet: the repository is slow, and the editor shows the other versions first. */
    data object Pending : Outcome
}

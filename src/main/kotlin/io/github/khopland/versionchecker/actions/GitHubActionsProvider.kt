package io.github.khopland.versionchecker.actions

import com.intellij.openapi.project.Project
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiFile
import com.intellij.psi.search.FilenameIndex
import com.intellij.psi.search.GlobalSearchScope
import io.github.khopland.versionchecker.core.*
import java.util.concurrent.ConcurrentHashMap

/**
 * `uses: owner/repo@v4` in GitHub workflows (YAML files in `.github/workflows`) and composite actions (`action.yml`). An
 * update keeps the shape of the tag: `v4` is offered `v5`, and `v4.1.2` is offered `v4.2.0`. An action pinned to a commit
 * is checked at the version in the comment after it, as in `owner/repo@<commit> # v4.1.2`, and an update writes the new
 * commit and version together. Branches, commits without a version, Docker and local actions are skipped.
 */
class GitHubActionsProvider : DeclarationProvider {
    override val fileNames = listOf("action.yml", "action.yaml")

    override fun buildFiles(project: Project, scope: GlobalSearchScope): Collection<VirtualFile> =
        super.buildFiles(project, scope) + listOf("yml", "yaml").flatMap { FilenameIndex.getAllFilesByExt(project, it, scope) }.filter(::isWorkflow)

    override fun accepts(file: PsiFile) = file.name in fileNames || file.virtualFile?.let(::isWorkflow) == true

    private fun isWorkflow(file: VirtualFile) =
        (file.extension == "yml" || file.extension == "yaml") && file.parent?.name == "workflows" && file.parent?.parent?.name == ".github"

    override fun collect(file: PsiFile): List<Declaration> {
        val vfile = file.virtualFile ?: return emptyList()
        return uses.findAll(file.text).mapNotNull { match ->
            val (owner, repo, ref) = match.destructured
            val group = match.groups[3]!!
            if (tag.matches(ref)) {
                val range = TextRange(group.range.first, group.range.last + 1)
                return@mapNotNull Declaration("$owner/$repo", range, ref, GitHubTags(owner, repo, ref), Edit(vfile, range, ref))
            }
            val version = match.groups[4]?.takeIf { commit.matches(ref) } ?: return@mapNotNull null
            val range = TextRange(group.range.first, version.range.last + 1)
            val pinned = range.substring(file.text)
            val between = pinned.substring(ref.length, pinned.length - version.value.length)
            Declaration("$owner/$repo", range, version.value, GitHubTags(owner, repo, version.value), Edit(vfile, range, pinned) { new ->
                // The check that found the new version read its commit too. Without it, nothing changes.
                GitHubTags.commit(owner, repo, new)?.let { it + between + new } ?: pinned
            })
        }.toList()
    }

    private companion object {
        val uses = Regex("""(?m)^[ \t]*(?:-[ \t]+)?uses[ \t]*:[ \t]*['"]?([\w.\-]+)/([\w.\-]+)(?:/[^@\s'"]*)?@([\w.\-]+)['"]?""" +
            // The version in the comment of a pinned commit: `# v4.1.2`, `# tag=v4.1.2` or `# ratchet:owner/repo@v4.1.2`.
            """[ \t]*(?:#[ \t]*(?:tag=|ratchet:\S+@)?(v?\d+(?:\.\d+){0,2})(?=\s|$).*|#.*)?$""")
        val commit = Regex("[0-9a-f]{40}")
        val tag = Regex("""^v?\d+(?:\.\d+){0,2}$""")
    }
}

/**
 * The tags of a GitHub repository, read from the Git protocol's reference list, which needs no API token.
 * Only tags with the same shape as [current] count: the same `v` prefix and the same number of parts.
 */
class GitHubTags(private val owner: String, private val repo: String, private val current: String,
                 private val server: String = "https://github.com", private val http: () -> Http = Http::getInstance) : Lookup {
    override val key = "github-tags:$owner/$repo:" + (if (current.startsWith("v")) "v" else "") + current.removePrefix("v").split('.').size

    override suspend fun fetch(): Releases {
        val response = http().get("$server/$owner/$repo.git/info/refs?service=git-upload-pack")
        // A private or deleted repository asks for credentials.
        if (response.status == 401 || response.status == 404) return Releases(emptyList(), ignoresMinimumAge = true)
        if (!response.ok) throw HttpFailure("github.com returned HTTP ${response.status}")
        val commits = commits(response.text())
        COMMITS["$owner/$repo"] = commits
        // The list has no times, so the minimum release age cannot apply.
        return Releases(shaped(commits.keys, current), ignoresMinimumAge = true)
    }

    override val hasReleaseNotes get() = true
    override suspend fun releaseNotes(version: String) = "https://github.com/$owner/$repo/releases/tag/$version"

    companion object {
        private val numbers = Regex("""^\d+(?:\.\d+)*$""")
        private val ref = Regex("""([0-9a-f]{40}) refs/tags/([^\s^\u0000]+)(\^\{})?""")

        /** The commit of each tag by `owner/repo`, from the last check, for the updates it offers. */
        private val COMMITS = ConcurrentHashMap<String, Map<String, String>>()

        /** The commit that [tag] pointed to at the last check of the repository. */
        fun commit(owner: String, repo: String, tag: String): String? = COMMITS["$owner/$repo"]?.get(tag)

        /** The tags with the same `v` prefix and number of parts as [current]. */
        fun shaped(tags: Collection<String>, current: String): List<String> {
            val prefix = if (current.startsWith("v")) "v" else ""
            val parts = current.removePrefix("v").split('.').size
            return tags.filter { tag ->
                tag.startsWith(prefix) && tag.removePrefix(prefix).let { numbers.matches(it) && it.split('.').size == parts }
            }
        }

        /** Each tag and its commit. An annotated tag is an object of its own, and its commit follows on a line that ends in `^{}`. */
        fun commits(advertisement: String): Map<String, String> =
            ref.findAll(advertisement).associate { it.groupValues[2] to it.groupValues[1] }
    }
}

# Version Checker

An IntelliJ IDEA plugin that highlights outdated dependency versions in build files and updates them by patch, minor or major version.

> junit:junit 4.12 → 4.12.1 (patch) · 4.13.2 (minor) · 5.0.0 (major)

## Install

Use IntelliJ IDEA 2026.1.4 through 2026.3.x. Open **Settings → Plugins → Marketplace** and search for **Version Checker**.

## Use

| Task | Action |
| --- | --- |
| See every outdated version in the project | Open the **Dependency Updates** tool window, or **Tools → Versions → Show Dependency Updates**. |
| Update one version | Put the caret on the warning and press **Alt+Enter**. Pick the patch, minor or major update. |
| Read what changed | **Alt+Enter** → **Open release notes**. It opens the GitHub releases of the project when its POM or `package.json` points to GitHub, otherwise its home page, or the release notes of Gradle, Maven, Node.js or the action. |
| Update every version in a file | **Tools → Versions → Update This File → Patch / Minor / Major**, or the editor and Project view context menus. |
| Update every build file in the project | **Tools → Versions → Update All Files → Patch / Minor / Major**. |
| Hear about updates without looking | When a project opens, the plugin checks every build file in the background and says how many versions are outdated or vulnerable, with a link to the tool window. It says so again only when the list changes. Turn it off in the settings, or with **Don't show again**. |
| Check again now | **Tools → Versions → Check Now**. Results otherwise stay cached for 30 minutes. After that, and after a restart, the plugin asks the repository whether its stored copy is still current, so an unchanged document is not downloaded again. |

The **Dependency Updates** tool window lists every outdated version in the project, one row each, with the newest patch, minor and major update and where it is declared.
With [vulnerability checks](docs/vulnerabilities.md) on, it lists the vulnerable versions first, with their severity and safe version.
Up-to-date versions and versions kept by a suppress comment are left out. Versions that could not be checked come last, with the reason.
Double-click a row, or press **Enter** or **F4**, to go to the declaration. Select rows, or none for all of them, and pick **Update → Patch / Minor / Major** in the toolbar or the context menu.
A grey version cannot be written, for example a shared property whose users need different versions. The tooltip says why.
The list checks again after an update, after **Check Now** and when you edit a listed build file.

Each mode picks the newest version in its branch. **Patch** finds the newest `1.2.x` even when `2.0` exists. **Minor** stays on the same major version.
A bulk update is one edit, across all files. **Edit → Undo** reverts all of it.
**Update All Files** and the tool window leave out build files in test sources and test resources, which are data for a test. The editor still checks them.
The plugin only edits declarations. It does not change lockfiles, `node_modules` or downloaded artifacts.
Reload Maven or Gradle afterwards, then build and test: a newer version is not a compatibility guarantee.

### npm conflicts

An update in `package.json` says when it does not fit what is installed beside it:

> react-dom 18.2.0 → 18.3.1 (minor) · 19.0.0 (major). 19.0.0 needs react ^19.0.0, not 18.2.0

| Conflict | Message |
| --- | --- |
| The new version needs a peer dependency in a range the project does not have. | `19.0.0 needs react ^19.0.0, not 18.2.0` |
| Another dependency needs the old version as its peer. A newer version of it that accepts the update is named. | `9.0.0 breaks eslint-plugin-x 3.0.0, which needs ^8.0.0 (eslint-plugin-x 4.0.0 accepts it)` |
| The new version needs another Node.js than the nearest `.nvmrc`, `.node-version` or `.tool-versions` names. | `6.0.0 needs Node.js >=20, not 18.19.0` |

The fix says so too: **Update to 19.0.0 (major, conflicts with react)**. It still writes the version, so you can update the other package next.
**Update This File** and **Update All Files** update the packages together and list only the conflicts that remain.

Only `dependencies`, `devDependencies` and `optionalDependencies` of the same `package.json` are compared, at the version the lockfile installs.
A peer moves within its declared range: with `"react": "^18.2.0"`, a package that needs react `^18.3.1` is no conflict.
A conflict the project already has is not reported again. Packages deeper in the tree and other workspace packages are not compared.

Only stable versions are suggested, without alpha, beta, milestone, RC, preview or snapshot versions.
An npm version above the package's `latest` tag is not suggested, unless you already use one above it. A deprecated npm version is not suggested either, unless every version is deprecated.
If you use a prerelease, its final release counts as newer: `4.0.0-rc-5` is offered `4.0.0`.

A version is read as numbers, an optional prerelease marker and an optional variant. The variant is kept:

| Version | Updates to |
| --- | --- |
| `33.0.0-jre` | Newer `-jre` versions, never `-android`. |
| `2.3-groovy-3.0` (Spock) | Newer `-groovy-3.0` versions, never `-groovy-4.0`. |
| `5.2.9.RELEASE`, `5.6.15.Final` | Plain newer versions. `.RELEASE`, `.Final` and `.GA` are not variants. |
| `1.2.3-1` | `1.2.3-2`: a number right after the version is a build number. |

Versions that are not semver use the same rule: the first number is major, the second minor, and everything after is patch.
A two-part `1.2` has minor updates, a date version like `20231013` only has major updates, and a calendar version like `2024.1.0` treats the year as major.
Versions that do not start with a number, like `r09`, are not suggested.

## What is checked

| Build system | Declarations |
| --- | --- |
| Maven | `pom.xml`: dependencies, dependency management and BOMs, build plugins with their own dependencies and annotation processors, plugin management, report plugins, extensions, profiles and an external parent. Literal versions and `${property}` versions. The fix changes the property where it is set, also in a parent POM in the project. |
| npm | `package.json`: `dependencies`, `devDependencies` and `optionalDependencies`, `overrides` (npm), `resolutions` (Yarn), `pnpm.overrides`, and Bun's `catalog` and `catalogs`. `packageManager`, such as `pnpm@9.12.0`, is checked too; with a `+sha512` hash it only warns, because the hash must change as well. `pnpm-workspace.yaml`: `catalog`, `catalogs` and `overrides`. Exact, `^` and `~` versions keep their operator, also in an alias such as `npm:react@^17.0.2`. Works for npm, pnpm, Yarn and Bun projects. Registry deprecations show in the message. |
| Gradle | Build scripts: `"group:artifact:version"` strings, also with a classifier or `@aar`, `group: "g", name: "a", version: "v"`, `id("x") version "v"` and `kotlin("jvm") version "v"`. The version can be a variable, as in `"group:artifact:$x"`, `"group:artifact:$rootProject.x"`, `${property("x")}` or `version kotlinVersion`, set in the script (`val`, `def`, `ext`, `extra`), as an extra property of the root project or in `gradle.properties`. The fix changes it where it is set. `libs.versions.toml`: `[libraries]` and `[plugins]`, with literal versions or `version.ref`. |
| Wrappers | `distributionUrl` in `.mvn/wrapper/maven-wrapper.properties` and `gradle/wrapper/gradle-wrapper.properties`. |
| Toolchains | `.nvmrc` and `.node-version` with a full Node.js version. Major updates are LTS releases only. `.sdkmanrc` lines such as `java=21.0.2-tem`, from the SDKMAN! list for your platform; Java keeps its vendor suffix. `.tool-versions` (asdf, mise): `nodejs`, `maven` and `gradle`. |
| GitHub Actions | `uses: owner/repo@v4` in `.github/workflows` and `action.yml`. A tag keeps its shape: `v4` is offered `v5`, `v4.1.2` is offered `v4.2.0`. An action pinned to a commit is checked at the version in the comment after it, `owner/repo@<commit> # v4.1.2`, and an update writes the new commit and version together. Tags come from github.com without an API token. Commits without a version, branches, Docker and local actions are not checked. |
| Docker | `FROM image:tag` in a `Dockerfile`, `Dockerfile.*`, `*.dockerfile` or `Containerfile`, and `image: image:tag` in Compose files (`compose.yaml`, `docker-compose.yml` and variants such as `compose.prod.yaml`). A tag keeps its shape and its variant: `node:20-alpine` is offered `22-alpine`, never `22.11.0-alpine` or `22-slim`. Tags come from Docker Hub, ghcr.io, quay.io and other registries that list public images without a login. An image with a `@sha256:` digest is checked but not changed. Images without a version tag, `latest`, tags with a variable such as `${NODE_VERSION}`, build stages and private images are not checked. |

A version that several declarations share, like a Maven property or a catalog `version.ref`, changes only when they all want the same version.

Not checked: version ranges and tags, computed versions, transitive and peer dependencies, lockfiles, and Gradle versions from maps such as `versions.junit`, functions, `buildSrc` constants or convention plugins.

## Moved dependencies

The **Moved dependency** inspection reports a Maven or Gradle dependency whose publisher moved it to new coordinates:

- a `<relocation>` in the newest POM, for example `mysql:mysql-connector-java` to `com.mysql:mysql-connector-j`,
- a built-in list of moves without relocation POMs, reported only when the new coordinates have a stable release:
  - `javax.*` APIs to `jakarta.*`, for example `javax.servlet:javax.servlet-api` to `jakarta.servlet:jakarta.servlet-api`,
  - Jackson 3: `com.fasterxml.jackson.*` to `tools.jackson.*`, except `jackson-annotations` and the modules Jackson 3 merged into `jackson-databind`,
  - Testcontainers 2 modules, for example `org.testcontainers:postgresql` to `org.testcontainers:testcontainers-postgresql`,
  - BouncyCastle `*-jdk15on` to `*-jdk18on`, and AWS SDK v1 `com.amazonaws:aws-java-sdk-<service>` to `software.amazon.awssdk:<service>`,
  - frozen libraries such as `log4j:log4j`, `dom4j:dom4j`, `commons-lang`, `commons-collections`, Jackson 1, `okhttp` 2, `retrofit` 1, RxJava 1 and 2, `mockito-all` and `hamcrest-all`,
  - the Gradle plugins `com.github.johnrengelman.shadow` and `org.jetbrains.intellij`.

  The full list is `MOVES` and `knownMove` in `repo/MavenLookup.kt`.

It shows as a weak warning with no fix, because the code usually has to change too. Old coordinates can still get releases, as Jackson 2 does, so turn the inspection off or suppress it if you stay on them on purpose.

## Keep a version on purpose

A suppress comment in the build file keeps one version. It lives in the file, so the whole team shares it, and **Update This File** and **Update All Files** skip the version too.

```xml
<!--suppress OutdatedDependencyVersion: waiting for Spring 7 -->
<dependency>…<version>5.3.39</version></dependency>
```

| File | Comment |
| --- | --- |
| `pom.xml` | `<!--suppress OutdatedDependencyVersion -->` above the tag, or for a whole file above `<project>`. |
| Gradle scripts | `//noinspection OutdatedDependencyVersion` on the line above. |
| `libs.versions.toml` | `#noinspection OutdatedDependencyVersion` on the line above. |
| Wrapper properties | `# suppress inspection "OutdatedDependencyVersion"` on the line above. |
| `pnpm-workspace.yaml`, workflows, Dockerfiles, Compose files, `.sdkmanrc`, `.tool-versions` | `#noinspection OutdatedDependencyVersion` on the line above. |

To add the comment, press **Alt+Enter** on the warning, open the submenu of any fix with the right arrow, and pick **Suppress for tag**, **Suppress for statement** or **Suppress for line**. A comment where the version is set, on a Maven property or a catalog `[versions]` entry, keeps every declaration that uses it.
Use `MovedDependency` the same way for moved packages, and `VulnerableDependency` for vulnerable versions.

`package.json` cannot have comments, so it lists the versions to keep, with the reason as the value:

```json
"versionChecker": {
  "keep": {
    "react": "waiting for the new types",
    "pnpm": ""
  }
}
```

The name is the package, also for an override, or the package manager for `packageManager`. A plain list of names works too.
The list in the root `package.json` of a workspace counts for every package below it.
To add the entry, press **Alt+Enter** on the warning, open the submenu of any fix with the right arrow, and pick **Keep this version**. The list keeps outdated versions only: a vulnerable version still shows.

## Vulnerabilities

Optionally, the plugin reports declared versions with known vulnerabilities from [OSV.dev](https://osv.dev), or from your Nexus IQ server, with a fix to the nearest safe version:

> CVE-2021-44228 (critical): Remote code injection in Log4j. Fixed in 2.15.0

It is off by default, because it sends dependency names and versions to `api.osv.dev` or to your Nexus IQ server. Turn on **Check for known vulnerabilities** in **Settings → Tools → Version Checker**.

- Declared Maven, Gradle and npm dependencies, with npm dependencies at the version the lockfile installs.
- The packages they bring in, in Maven projects and from `package-lock.json`, `pnpm-lock.yaml`, `yarn.lock` and `bun.lock`, with a fix that pins the package for Maven, npm, pnpm, Yarn and Bun.
- The **Dependency Updates** tool window lists the vulnerable versions first and updates them to safe versions.
- With Nexus IQ, only what your application's policies flag and nobody waived.

See [Vulnerabilities](docs/vulnerabilities.md) for what is sent, the lockfiles, the fixes, Nexus IQ and the limits.

## Redundant Maven overrides

The **Redundant Maven override** inspection works offline and reports:

- a dependency `<version>` that equals the managed version from a parent or BOM, or is older than it,
- a plugin `<version>` in `<build><plugins>` that equals the version in plugin management of this POM or a parent, or is older than it,
- a dependency management entry that repeats the parent module's version,
- a property with the same value as in the parent, or an older value,
- a version property that no POM in the project or parent chain uses,
- the same dependency twice in one `<dependencies>` block, which Maven only warns about at build time. The fix removes the copy when both are the same, and otherwise you choose which one to keep.

Use **Alt+Enter** to remove one, or **Fix all** in the file.

## Duplicate npm dependencies

The **Duplicate npm dependency** inspection reports a package that `package.json` lists in both `dependencies` and `devDependencies` (or `optionalDependencies`), and a package in both `dependencies` and `optionalDependencies`, which overrides it.
**Alt+Enter** removes it from `devDependencies` or `dependencies`. A package in both `peerDependencies` and `devDependencies` is normal and is not reported.

## Unused pnpm catalog entries

The **Unused pnpm catalog entry** inspection reports a `catalog` or `catalogs` entry in `pnpm-workspace.yaml` that no package uses.
An entry is used when a `package.json` below the file has `"catalog:"` or `"catalog:name"` for the package, or an override in `pnpm-workspace.yaml` has.
**Alt+Enter** removes the entry. It works offline.

## Unused version catalog entries

The **Unused version catalog entry** inspection reports entries in `gradle/libs.versions.toml` that nothing uses:

- a `[versions]` entry without a `version.ref` in the catalog or a `libs.versions.x` in a build script,
- a `[libraries]` alias that no build script uses as `libs.x` and no bundle lists,
- a `[plugins]` alias that no build script uses as `libs.plugins.x`.

The alias `junit-api` is the accessor `libs.junit.api`. An alias in quotes, as in `libs.findLibrary("junit-api")`, also counts.
Build scripts, `buildSrc` and included builds that import the catalog are searched. The check is skipped when the settings script registers a catalog with another name.

## Settings

**Settings → Tools → Version Checker**:

- **Minimum release age (hours)**: hide Maven, Gradle, wrapper, Node.js and npm versions published less recently than this, for example `24` to match a Nexus quarantine, or to wait until a hijacked release has been found and removed. The fix for a vulnerability follows it too. It does not apply to Docker images, GitHub Actions and SDKMAN! versions: their lists do not say when a version was published.
- **Check for known vulnerabilities**: off by default. See [Vulnerabilities](#vulnerabilities).
- **Show a summary when a project opens**: on by default. Checks every build file in the background after the project opens and says how many versions are outdated or vulnerable. The same list is not announced twice.
- **Nexus IQ**, per project: the server, credentials and optional application for [Nexus IQ](docs/vulnerabilities.md#nexus-iq).

To turn a check off, or change its severity, use **Settings → Editor → Inspections → Version Checker**.

## Repositories and credentials

The plugin reads repository metadata over HTTP, using the IDE proxy settings. It does not start Maven, Node or Gradle.

Nothing is checked in a project you have not trusted, one open in the IDE's safe mode. A build file names the servers to ask and can put environment variables in the request, so opening somebody else's project must not send anything.
Credentials go only to the server they are for: a redirect to another host gets none.

| Build system | Repositories | Credentials |
| --- | --- | --- |
| Maven | The repositories IDEA imported for the module, with mirrors applied. Maven Central if the project is not imported. **Work offline** stops checks. | `<server>` entries in your `settings.xml`, matched by repository or mirror id: `username` and `password`, or `configuration/httpHeaders`. `${env.NAME}` works. Encrypted `{…}` passwords are decrypted with the master password in `~/.m2/settings-security.xml`, like Maven 3. Maven 4 `{[name=master,…]…}` passwords use the `master` configuration in `~/.m2/settings-security4.xml`, with an `env:`, `file:` or `system-property:` source for the master password. Sources that prompt or ask another program (`pinentry-prompt`, `gpg-agent`, 1Password) are not supported. An IDE started from the Dock or Start menu does not see variables set in a shell profile. |
| npm | `registry` and `@scope:registry` from `.npmrc` files in the package directory and above, the user `.npmrc` and `npm_config_registry`. With a `.yarnrc.yml` (Yarn 2+), `npmRegistryServer` and `npmScopes` from `.yarnrc.yml` instead. | `//host/path/:_authToken`, `_auth`, or `username` and `_password` in `.npmrc`. For Yarn 2+, `npmAuthToken` or `npmAuthIdent` in `.yarnrc.yml`, per scope, per registry or for all. `${NAME}` works. |
| Gradle | The `repositories { }` the build declares, read from the scripts as text: `mavenCentral()`, `google()`, `gradlePluginPortal()` and `maven { url = … }`. Libraries use `dependencyResolutionManagement` in the settings script, or the project's own, `allprojects` and `subprojects` repositories, as Gradle's `repositoriesMode` says. Plugins use `pluginManagement`, and `classpath` dependencies use `buildscript`. Init scripts in `~/.gradle/init.d` add theirs. Without declared repositories: Maven Central (Google's repository for `androidx`, `com.android` and similar groups) and the Gradle Plugin Portal. `publishing` repositories are ignored. | `credentials { username = …; password = … }`, `credentials(HttpHeaderCredentials::class) { name = …; value = … }`, or `credentials(PasswordCredentials::class)` with the properties `<name>Username` and `<name>Password`. Values can be literals, Gradle properties (`providers.gradleProperty("x")`, `findProperty("x")` or a bare name) from `ORG_GRADLE_PROJECT_x`, `~/.gradle/gradle.properties` or the build's `gradle.properties`, and environment variables (`System.getenv("X")`, `providers.environmentVariable("X")`). An IDE started from the Dock or Start menu does not see variables set in a shell profile. |

When a repository fails for several versions in a file, for example without VPN, the file shows one warning that says how many versions were not checked.

Release times for the minimum release age come from the POM's `Last-Modified` header (Maven and Gradle), `services.gradle.org` (Gradle wrapper) and the full registry document (npm).
The npm document can be several megabytes, so it is read only for a package that has an update, and only while the setting is above zero.
A version without a known release time is hidden while the setting is above zero. An npm registry that gives no release times at all hides nothing.

## Development

```bash
./gradlew runIde                        # A sandbox IDE with the plugin.
./gradlew test                          # Unit and platform tests, with no network.
./gradlew test -Plive=true --tests '*LiveRepositoriesTest'   # Against the public registries.
NEXUS_IQ_URL=… NEXUS_IQ_APP=… NEXUS_IQ_USER=… NEXUS_IQ_PASSWORD=… ./gradlew test -Plive=true --tests '*LiveNexusIqTest'   # Against your Nexus IQ server.
./gradlew buildPlugin verifyPlugin      # The ZIP in build/distributions, and binary compatibility.
./gradlew integrationTest               # The plugin in a real sandbox IDE, against the demo projects (about 5 minutes).
./gradlew marketplaceScreenshots        # The Marketplace screenshots, in build/marketplace-screenshots (about 3 minutes).
```

`integrationTest` starts the IDE from the Gradle cache with the built plugin, through JetBrains' Starter and Driver.
Each test opens a copy of a demo project, reads the plugin's warnings and runs quick fixes and actions through IDE calls.
It sends no keyboard or mouse input, so you can keep working, but an IDE window opens and closes several times.
It needs the network for Maven Central and npm. It is not part of `check` or CI.
Starter takes screenshots of the whole screen when a step fails; the task deletes them after every run.
`marketplaceScreenshots` is separate: the IDE paints its own window into each image, so nothing else on the screen is in them.

The platform tests open editors, so they need fonts even on a headless machine: on Linux, install `fontconfig` and a font such as `fonts-dejavu-core`. Without them, most tests fail with `Could not initialize class sun.awt.X11FontManager`.

The demo projects in `src/test/resources` have outdated versions on purpose. Copy one to the Git-ignored `examples/` directory and open the copy.

| Package | Contents |
| --- | --- |
| `core` | Version ordering and targets, the HTTP client, the cached checkers for versions and vulnerabilities, the annotator and inspections, quick fixes and bulk updates. |
| `repo` | The Maven-layout repository lookup used by Maven, Gradle and the Maven wrapper. |
| `vuln` | The OSV.dev and Nexus IQ `VulnerabilitySource`s, the Nexus IQ settings and the action that opens a report. |
| `maven`, `npm`, `gradle`, `wrapper`, `toolchain`, `actions`, `docker` | One `DeclarationProvider` each: find versions in a file, and say how to look them up and edit them. |

To release a version, see [Releasing](docs/releasing.md).

## License

Copyright 2026 Kristoffer Larsen Hopland. Licensed under the [Apache License, Version 2.0](LICENSE).
The CVSS 4.0 scoring comes from FIRST's calculator under the BSD 2-Clause License; see [NOTICE](NOTICE).

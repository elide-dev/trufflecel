# Maven publishing

The release pipeline follows TruffleData's Bazel publications and Komodo's R2/rclone
upload convention. It produces four thin Maven artifacts under `dev.elide`:

| Artifact | Runtime dependencies in addition to core |
| --- | --- |
| `trufflecel-core` | Truffle API, TruffleRegex, optional RE2/J, TruffleData core |
| `trufflecel-protobuf` | TruffleData protobuf and protobuf-runtime, protobuf-java, TruffleData core, Truffle API |
| `trufflecel-json` | Oracle's shaded Truffle JSON |
| `trufflecel-processor` | None; build-time javac annotation processor only |

The protobuf and JSON adapters depend on the same version of `trufflecel-core`.
The processor has no runtime dependencies; its generated adapters compile against matching core. Java 25 is
required. Publications built from the current source tree pin TruffleData `0.23.0` and Elide GraalVM `25.7.0-elide.7`,
matching `maven_install.json`. JARs contain owned classes only; test libraries, JDBC
drivers, GraalVM and other runtime dependencies are not bundled.

## Build and stage

```sh
bazel build //tools/release:publications --//tools/release:version=0.1.0
# Full suite, publication build, repository layout and checksums; no network writes:
tools/release/publish.sh 0.1.0
```

The second command prints a unique directory under ignored `build/release-repo.*`.
It contains binary, source and javadoc JARs, POMs, Maven metadata and MD5/SHA-1/SHA-256/SHA-512
checksums. The binary and source JARs are taken from each library's JavaInfo, including generated
Truffle classes in the binary. No separate source inventory is maintained. The `-javadoc.jar`
packages the module's API reference, rendered from the same JavaInfo by
[elide-dev/doclet](API_DOCS.md); it holds the doclet's HTML and Markdown pages, not the
standard Javadoc layout. Bazel adds `META-INF/LICENSE`, `LICENSE-MIT`, `LICENSE-APACHE`, and
`NOTICE` to all three JARs. POMs list both licenses and explicitly identify the choice as
`MIT OR Apache-2.0`. Publication tests verify these files against the repository
texts for all four modules. Existing published versions remain immutable; releases up to
0.15.0 have no javadoc JARs, and they are not backfilled.

The Bazel build setting defaults to `0.1.0-SNAPSHOT` for CI validation. The release script
requires an explicit immutable version and rejects snapshots. The example version is
only a staging example, not a statement that a release has been published.

## Publish

The publishing host needs Bash, Python 3, curl, rclone and Bazelisk. Builds and JVM tests
continue to use the hermetic Bazel toolchains and configured BuildBuddy RBE/cache.
Configure rclone credentials outside the repository, using remote `elide:` and bucket
`elide-maven`, as in TruffleData. Override with `MAVEN_BUCKET` when needed.

```sh
# From a clean, committed checkout; writes to the public repository:
tools/release/publish.sh 0.1.0 --publish
```

The script refuses an existing version, fails on listing/authentication errors, and
preserves existing metadata. It runs the full suite, stages publications, uploads immutable
payloads, verifies bucket contents and public bytes at `https://maven.elide.dev`, and only
then updates discovery metadata. It does not tag or push Git history.

Serialize publishers across machines: R2/rclone has no multi-artifact transaction or
cross-machine release lock. A failed upload can leave a partial immutable version; inspect
and repair it before retrying. Automatic overwrite/resume is deliberately unsupported.
The CI publisher signs provenance with short-lived GitHub OIDC credentials;
no long-lived signing keys or Maven Central upload are configured.
See [provenance and verification](PROVENANCE.md), including failure recovery
and the distinction between the release source and workflow revisions.

## CI validation

`bazel test //...` includes release layout/POM/checksum/metadata checks and a JVM consumer
test. The consumer compiles against the actual publication JARs via `java_import`, exercises
the native row and optional adapters, generates and evaluates a POJO adapter using the published
processor, and verifies Polyglot language discovery. Processor packaging tests verify its javac
service registration, and processor source is included in the production coverage gate. POM dependency
versions are checked against the Maven lock. Core's JAR is checked for optional-code leakage.
Each javadoc JAR must document its own module's classes only and carry the doclet's model,
element list and renderer license notices; any doc comment the doclet cannot represent fails
the build.
Small repository-layout checks use Python from the pinned RBE image; language and consumer
tests run on the JVM.

GitHub Actions and BuildBuddy build the publications. GitHub Actions archives the binary,
source and javadoc JARs and POMs with the test and coverage reports. Release Please now invokes the reusable Maven publisher after successful main checks.
Pull requests cannot publish. See [CI setup](CI.md) for credentials, tag verification and
manual recovery. No external CI secrets or bucket settings are modified by this setup.

## Consume

```kotlin
repositories {
    mavenCentral()
    maven("https://maven.elide.dev")
    maven("https://maven.elide.dev/gvm-elide/25.7.0-elide.7") // use 25.6.0-elide.11 for TruffleCEL 0.17.0
}
dependencies {
    implementation("dev.elide:trufflecel-core:<published-version>")
    implementation("dev.elide:trufflecel-protobuf:<published-version>") // optional
    implementation("dev.elide:trufflecel-json:<published-version>") // optional
    annotationProcessor("dev.elide:trufflecel-processor:<published-version>") // optional
}
```

The POMs declare the Elide and GraalVM fork repositories for Maven consumers. Gradle and
Bazel consumers must explicitly configure them. For Bazel, add the desired coordinates to
`maven.install` and repin. The embedder supplies the matching Truffle runtime and any JDBC
libraries/drivers it needs.

## Release Please

Release PRs maintain `VERSION`, `.release-please-manifest.json` and `CHANGELOG.md`. The
reusable publisher checks out and verifies the exact release tag before calling the uploader
with its version. All modules release together. The explicit local `--publish` command
remains available; coordinate manual publishes with CI to avoid concurrent metadata writes.

The repository history was rewritten once (2026-11-13) to remove tool attribution lines.
Tags `v0.8.0` through `v0.12.0` and the published artifacts were left untouched and still
point at the pre-rewrite commits, which are no longer reachable from `main`. Release Please
therefore cannot find the last release by tag, so `release-please-config.json` pins
top-level `last-release-sha` to the rewritten 0.12.0 release commit (identical tree). Advance it, or
remove it once a release created after the rewrite exists, rather than moving release tags.

Releases from 0.15.0 through 0.16.0 require TruffleData 0.18.0; releases from
0.16.1 through 0.17.0 require TruffleData 0.23.0 and Elide GraalVM 25.6.0-elide.11; see
[the dependency gate](CI.md#truffledata-gate-for-the-0100-wave). TruffleData 0.18.0
was built with Myna 0.23.0. TruffleCEL has no direct Myna dependency and does not
ship the optional Myna cells artifacts. Staging a development build does not by
itself qualify a new release.
The staging script resolves Bazel's physical configuration output directory rather
than following the mutable `bazel-bin` symlink while copying publication files.

# CI and release operations

`ci.yml` is the entry point for main pushes, pull requests and manual checks. It calls
`check.bazel.yml` and `benchmarks.yml`. Successful main pushes then call
`release-please.yml`; a newly created release calls `publish.maven.yml` and then `pages.yml`
directly in the same dependency chain. This avoids relying on a second workflow being triggered by a bot's
GitHub release event. Failed correctness, guest-JIT, allocation, or simulation checks block
release creation. `check.bazel.yml` runs both the JVM suite (including `//benchmarks:compiled`)
and `//benchmarks:jit_smoke`, which builds with Truffle blocklist checks enabled and verifies
actual native guest compilation. The native job also checks independent restores of a
[suspended CEL call](INSTRUMENTATION.md#checkpoint-a-running-evaluation).

Jobs use Ubuntu 24.04, commit-pinned actions, StepSecurity harden-runner in audit mode,
explicit permissions, timeouts and non-persistent checkout credentials. Codecov reporting and CodSpeed
measurement get OIDC permission. Reusable-workflow defaults are read-only; Release Please itself needs
only `contents: read` and `id-token: write`.
The publisher has read-only GitHub access and scoped R2 credentials in its upload step.

## Repository provisioning

Provide these existing organization conventions to `elide-dev/trufflecel`:

| Secret or service | Purpose |
| --- | --- |
| `BUILDBUDDY_API_KEY` or `BUILDBUDDY_APIKEY` | RBE and cache; without it CI explicitly builds on the hosted Linux runner |
| `CLOUDFLARE_ACCOUNT_ID`, `R2_ACCESS_KEY_ID`, `R2_SECRET_ACCESS_KEY` | Publishing to the `elide-maven` R2 bucket |
| `CODECOV_TOKEN` (optional) / Codecov GitHub integration | JVM LCOV and JVM/native JIT test reporting; uses OIDC when no token is provided |
| CodSpeed GitHub integration | Enable `elide-dev/trufflecel`; uploads use GitHub OIDC, without a stored CodSpeed token |

After the dependency gate, the shared release workflow authenticates with OIDC and opens
release PRs as `roboelide[bot]`. Those PRs trigger the normal Bazel and benchmark checks.
On release, the workflow pushes a verified annotated tag and creates a draft. The Maven
publisher attaches the qualified provenance files, their OpenPGP signatures and Sigstore
bundles, then publishes the GitHub release.
Fork PRs get no BuildBuddy key; their builds use the local Linux profile.

The files must be committed and pushed to the repository for GitHub to run them. Branch
protection should require the reusable Bazel and benchmark jobs before merging. The local
configuration does not install the CodSpeed app, grant organization-secret access, or modify
branch protection. Those administrative settings must be provisioned on GitHub/CodSpeed.

## Version and publishing contract

`VERSION` and `.release-please-manifest.json` record the latest release. Conventional
commits produce stable release PRs, updating VERSION, the manifest and CHANGELOG together.
Before 1.0, feature commits advance the minor version. All four Maven
artifacts share the resulting version. Bazel's default publication version is a development
snapshot; the release workflow always supplies the exact version explicitly.
The Bazel root module is unversioned because it is not published to a Bazel registry;
Maven release bumps therefore leave the dependency lockfile unchanged.

The publisher checks out `v<version>`, verifies both version files, verifies that HEAD is
that tag's commit, and verifies that the commit belongs to main before using R2 credentials.
It reruns tests on the release checkout, builds/stages the JARs, and uses the immutable uploader.
The global `maven-publication` concurrency group serializes GitHub publishers. External/manual
publishers must also be serialized with CI. Existing/partial versions are never overwritten.

For recovery, dispatch `publish.maven.yml` on main with an existing release version. It still
requires a matching tag and files, main ancestry, passing tests and an unused Maven version.
An upload that already wrote part of a version needs inspection/repair before retrying.
Release Please may have created a GitHub release before a Maven upload failure; the workflow
status and preserved staging artifacts are the evidence of publication success.

See [Publishing](PUBLISHING.md) for local staging and the uploader's integrity checks.

## API reference on GitHub Pages

After a successful Maven publication, `ci.yml` calls `pages.yml` with the same release version.
Its build job checks out `v<version>`, runs the same tag, version-file and main-ancestry checks as
the publisher, builds `//tools/docs:site` for that version and uploads it as the Pages artifact.
It has read-only repository access and receives only the BuildBuddy secret. A separate deploy
job, in the `github-pages` environment, alone holds `pages: write` and `id-token: write`; it checks
out and runs no repository code, confirms the Pages URL matches the theme's `baseUrl`, and deploys.
The `github-pages` concurrency group serializes deployments. Each deployment replaces the site with
one release's reference. Pull requests never deploy; CI builds the site on every run, so a doc
comment the doclet rejects fails the Bazel job.

To republish (for example after a failed deployment or a fixed Maven recovery), dispatch
`pages.yml` on main with an existing release version. Dispatching an older version replaces the
deployed site with that version. See [API reference](API_DOCS.md) for the build itself.

Pages must be enabled with **GitHub Actions** as its source; until then the deploy job fails
and the Maven publication is unaffected. The environment's deployment branch policy must allow
`main`. Releases up to 0.15.0 have no API reference build at their tags, so they cannot be
deployed with this workflow.

## Codecov reporting

The Bazel jobs upload production JVM LCOV coverage and JUnit test results to Codecov,
using the same pinned action and token/OIDC authentication as TruffleData. Reports use
`jvm` and `native-jit` flags. JVM test results are preserved before the coverage invocation
changes Bazel's test-log symlinks; failure details are retained and uploaded even when tests
fail. LCOV source paths are validated against the checkout before upload.

Uploads run on main, manual runs, and same-repository PRs; fork PRs retain reports as
GitHub artifacts without uploading to Codecov. Upload errors fail CI. The existing local
coverage threshold remains enforced independently. Enable this repository in Codecov and
allow its GitHub OIDC identity, or provide `CODECOV_TOKEN` through repository/organization
secrets. Reports are also retained under `build/reports/` in the existing CI artifacts.

## Security checks

See [Maintenance](MAINTENANCE.md) for Dependabot, CodeQL, dependency review,
Scorecard publication and dependency automation limits. Security workflows have
job-scoped SARIF write permission; only the Scorecard job receives OIDC for publication.

`fuzzing.yml` supplements the 2,000-input Jazzer PR/main smoke run with a daily
100,000-input campaign on Linux x86-64. It uses the pinned toolchain, local hosted
execution, no publishing credentials, a 30-minute timeout, and a required nonzero
coverage check. Crash reproducers and coverage reports are retained for 30 days.
Maintainers can dispatch it manually on main. Neither a finite run nor Scorecard
recognition proves the absence of defects.

## TruffleData gate for the 0.10.0 wave

This dependency requirement was satisfied for the published TruffleCEL 0.10.0
release. `tools/release/dependency_gate.json` records its contract: stable
TruffleData 0.10.0 must be published and adopted. The gate verifies the
four TruffleData coordinates in MODULE.bazel and the Maven lock, and the three
published adapter dependencies (JDBC remains test/integration-only). It also
checks the upstream GitHub release is published, non-draft and non-prerelease.

Release Please is skipped while this gate is held, including automatic release
PR creation and updates. Ordinary development checks and staging remain available.
The local/CI `publish.sh --publish` path independently enforces the gate before
any R2 access, including for manually created tags. Existing 0.9.x publication
recovery is unaffected. Network failures do not open the gate.

For a future dependency wave, update all pins and repin normally, then run the full
conformance, coverage, packaged-consumer, allocation and native/JIT gates. Do not
change the gate just to unblock publication. Future dependency waves must update
the policy explicitly.

The 0.11.0 dependency wave advances the policy to TruffleData 0.11.0 for
TruffleCEL releases starting at 0.11.0, aligned with Elide GraalVM 25.5.5-elide.28.

The 0.12.0 dependency wave advances the policy to TruffleData 0.12.0 for
TruffleCEL releases starting at 0.12.0; the Elide GraalVM pin stays at
25.5.5-elide.28.

The 0.13.0 dependency wave advances the policy to TruffleData 0.14.0 (built with
Myna 0.19.0) for TruffleCEL releases starting at 0.13.0. TruffleData 0.13.x was
not adopted. The Elide GraalVM pin stays at 25.5.5-elide.28.

The 0.14.0 release wave requires TruffleData 0.15.0 and uses Elide GraalVM 25.5.5-elide.31.

The 0.15.0 release wave requires TruffleData 0.18.0 (built with Myna 0.23.0) and uses
Elide GraalVM 25.5.5-elide.33. TruffleData 0.16.0 and 0.17.0 were not adopted separately.

TruffleCEL 0.18.0 requires stable [TruffleData 0.24.0](https://github.com/elide-dev/truffledata/releases/tag/v0.24.0).
TruffleCEL 0.19.0 uses TruffleData 0.28.3 and Elide GraalVM 25.7.0-elide.12.

For the next release we require stable [TruffleData 0.30.0](https://github.com/elide-dev/truffledata/releases/tag/v0.30.0).
The gate resolves the annotated tag to [commit `7750c410277951b93d6c1f8c03dd091077398481`](https://github.com/elide-dev/truffledata/commit/7750c410277951b93d6c1f8c03dd091077398481)
and compares it with `truffledata_commit` in the release policy. Update both fields together.
Its build uses Myna 0.30.0 and Elide Toolchain 2026.12.5. TruffleCEL directly pins the
GraalVM 25.7.0-elide.17 distribution and keeps its own Bazel execution platforms.

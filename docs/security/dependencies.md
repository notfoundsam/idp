# Dependencies

Where third-party components come from, how a release lists them, and how long a known vulnerability or an update may wait. The workflow `Deploy` checks all three before anything moves and stops the release on a breach, see [docs/release.md](../release.md). This covers V15.1.1, V15.1.2 and V15.2.1 in [asvs-l2.md](asvs-l2.md).

## Registries

| Ecosystem | Registry | Where it is set |
|---|---|---|
| Gradle plugins | Gradle Plugin Portal, Maven Central | `pluginManagement` of `backend/settings.gradle.kts` |
| Java libraries | Maven Central | `dependencyResolutionManagement`, which refuses repositories of a project |
| OpenSAML | Shibboleth, only for `org.opensaml` and `net.shibboleth` through `exclusiveContent`, see [ADR-004](../adr/004-saml-library-and-keys.md) | the same |
| Gradle | `services.gradle.org` with `distributionSha256Sum` | `backend/gradle/wrapper/gradle-wrapper.properties` |
| npm packages | `https://registry.npmjs.org/` | `.npmrc` of `frontend` and of `infra/deploy`, each with its lockfile |

`infra/deploy/registries.mjs` fails on any other repository in a Gradle script, a Shibboleth repository outside `exclusiveContent`, another or a scoped npm registry, and a package in a lockfile that comes from a tarball, git or a file. `make check-registries` runs it in the CI job `infra`, and the release runs it first. Gradle resolves the exact versions of `backend/gradle/libs.versions.toml` and the Spring Boot BOM, pnpm installs from its lockfiles with the integrity hashes of the registry and takes only versions at least 7 days old, as Dependabot does.

## SBOM

Every release writes CycloneDX 1.6 SBOMs of what it ships into `build/sbom`, `make sbom` locally:

- `backend.cdx.json`: the runtime classpath of `app`, `worker`, `ops` and `migrator` as Gradle resolves it for each jar, by the plugin `org.cyclonedx.bom` of the version catalog. Tests and build tools stay out.
- `idp-canary.cdx.json`: the packages of `infra/deploy/package.json` from its lockfile, which a release zips into the Lambda of the canary. The AWS SDK comes with the Lambda runtime and is not listed.
- `idp-login.cdx.json` and `idp-console.cdx.json`: the production packages of each app from the lockfile, by `pnpm sbom` of the pnpm pinned in `frontend/package.json`, in the `frontend` container.
- `image-<name>.cdx.json`: every image that runs once the release is live, the backend images of the release and those of `infra/` under `infra_image_tag`, with the OS packages of their base images, by `make image-sbom` with Trivy from ECR. The images exist only after the build, so the release scans them after pushing them and before any revision names them.

The run keeps them with the reports of Trivy as the artifact `sbom-<env>-<version>` for 90 days, the most GitHub keeps an artifact of a public repository. The git tag `release/<env>/<version>` names the commit, from which `make sbom` writes the same lists again.

## Vulnerabilities

`make vulnerabilities` matches the SBOMs with the database of Trivy, in the image `aquasec/trivy` pinned in `docker-compose.yml`, and `infra/deploy/vulnerabilities.mjs` judges the findings. A vulnerability is remediated within its time frame, counted from the publication of its advisory:

| Severity | Time frame |
|---|---|
| Critical | 7 days |
| High | 30 days |
| Medium | 90 days |
| Low | 180 days |
| Unknown | 90 days |

Remediated means that no shipped component has it: updated, replaced or removed. A finding past its time frame stops the release, one within it shows as a warning in the run. A finding without a publication date counts as past its time frame, and so does an SBOM without components, so a gap never reads as a clean result.

When no fix exists or the vulnerable code cannot be reached, an entry in `infra/deploy/accepted-vulnerabilities.json` lets releases go on: the advisory `id`, the `package` as Trivy names it, the `reason` and the date `until`, at most 90 days ahead. The pull request that adds it is the review of that decision, and an expired entry stops the release again.

A version that a library asks for and that is past its time frame is overridden by a constraint in `backend/build.gradle.kts`, as for Bouncy Castle and Guava that OpenSAML 5.2.3 pulls in.

Tags in ECR are immutable, so a fix in an image of `infra/` needs a new `infra_image_tag`, see "Images of infra" in `infra/terraform/README.md`. `infra/db-bootstrap` installs from the release of Amazon Linux that its Dockerfile names, so a fix there raises that tag first.

The workflow `Vulnerabilities` runs the same check on `main` every Sunday, between releases. It scans the SBOMs, the images of `infra/` and that of the backend without a jar as `main` builds them, and fails on what passes its time frame within 14 days. It sees no environment, so an environment that runs older images is judged only by its next release. GitHub mails a failed run to whoever last changed the schedule, and it pauses the schedule of a public repository after 60 days without activity.

## Updates

Dependabot looks every week for new versions at least 7 days old and opens one pull request for all minor and patch versions of an ecosystem and one for each major version, as `.github/dependabot.yml` says. It belongs to GitHub, which holds the code anyway, so no other company gets write access to the repository. An update is merged, or closed with the reason in a comment, within:

| Update | Time frame |
|---|---|
| Patch or minor | 30 days |
| Major | 90 days |

`infra/deploy/updates.mjs` reads the pull requests of Dependabot with `gh pr list` and stops the release on an open one older than its time frame. It tells a major update by the versions in the title. A pull request of several updates names none and gets the shorter time frame. It also stops the release when Dependabot opened none in 60 days, because then it does not run. A version that `.github/dependabot.yml` holds back, such as Kotlin for CodeQL, gets no pull request, and its reason stays in that rule. A vulnerability with a fix takes the shorter time frame above.

The images that a release ships are pinned by digest next to their tag, so a rebuild of the same tag comes as a pull request too. Public ECR tells no publication dates, so a new image of Amazon Linux comes without the wait of 7 days.

The backend runs on an image of its own, `backend/Dockerfile`: Corretto from the RPM of Amazon Linux 2023 on `scratch`, with the few libraries the JVM needs and no shell, package manager or curl. The dated tag of Amazon Linux names the release dnf installs from, so the pull request that raises it brings the fixes of the system and of Java together. `java-25-amazon-corretto-headless` keeps the major version, which moves with the toolchain of Gradle. The RPM database stays in the image, so Trivy finds every package, the JVM included. [ADR-022](../adr/022-java-and-its-image.md) compares it with ready images and says why it is Java 25.

People raise what Dependabot does not:

- **Terraform and its providers:** Dependabot runs `terraform init` with a version of its own, and the roots accept only the exact version they name, so that nobody writes the state with another one. The image in `docker-compose.yml` and `required_version` of each root change together.
- **Valkey:** `engine_version` of `modules/valkey` and the image in `docker-compose.yml` change together, once ElastiCache offers the version. Dependabot raises only the patch version of the image, and ElastiCache applies its own patches.
- **Node, a new major version:** the images in `docker-compose.yml`, `node-version` of the workflows and of `.github/actions/ci-jobs`, `engines` and `@types/node` change together, before the running one reaches its end of life.
- **TFLint plugin** in `infra/terraform/.tflint.hcl` and **pnpm** in `packageManager`.
- **Playwright image** in `docker-compose.yml`: raise it in the pull request of `@playwright/test`, whose e2e tests fail until both have the same version.

No pull request and no gate covers the Postgres of Aurora. Aurora applies no minor version on its own, and a person raises `db_engine_version` of each environment by "Upgrading Postgres" in `infra/terraform/README.md`, within the time frames above, counted from the day Aurora offers the version, which comes weeks after the release of Postgres. The pull request of Dependabot that raises the `postgres` image of `docker-compose.yml` announces a new one.

## What else watches

Pull requests run `dependency-review`, which fails on a new dependency with a vulnerability of high severity or above, and every push to `main` sends the dependency graph to GitHub for its alerts. ECR scans every image on push and stops nothing, the release gate above covers the images. These cover the build tools and tests, which the SBOMs leave out.

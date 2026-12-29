# ADR-022: Java and its image

## Status

Accepted

## Decision

- **Java 25, the current LTS:** the backend is built and run on Amazon Corretto 25. Releases between two LTS are skipped. The next LTS is planned as Java 29 for September 2027, and we move to it once Spring Boot, Kotlin and CodeQL support it. Corretto 25 gets updates until October 2032, so nothing forces the date.
- **One version everywhere:** the toolchain of Gradle, `java-version` of the workflows and the package in `backend/Dockerfile` name the same major version and change together.
- **An image of our own:** `app`, `ops`, `worker` and `migrator` run on Corretto from the RPM of Amazon Linux 2023 on `scratch`, without a shell, a package manager or curl. The local environment uses the same image. [dependencies.md](../security/dependencies.md) says how it is updated.
- **When to look again:** when a ready image offers a pinned LTS, no shell, fixes in time and a JVM that the scanner sees, all without a subscription.

## Rationale

A release between two LTS gets updates for about seven months: Corretto 27, the newest one, ends in April 2027. Staying on such releases means a new major version of Java every half a year, each to be tested with every library, and a late move leaves the service without security fixes. Nothing here needs a feature newer than 25.

Corretto comes from the vendor of the platform, free of charge for the whole life of an LTS, and its fixes and those of the system arrive through one tag of Amazon Linux.

A shell, curl and a package manager serve an intruder and not the service, and each package more is one more to follow. The images compared on 2026-12-26, scanned with Trivy for arm64 and our own for amd64:

| Image | Packages | Findings | Past our time frames |
|---|---|---|---|
| Corretto on AL2023, used before | 133 | 1 | 0 |
| Distroless Java 25 of Google | 25 | 66, none with a fix | 32 |
| Corretto Alpine | 29 | 43 | 20 |
| Temurin JRE Alpine | 44 | 43 | 22 |
| Temurin on UBI 10 minimal | 155 | 0 | 0 |
| Chainguard JRE, free | 49 | 0 | 0 |
| **Our own** | **15** | **0** | **0** |

- **Distroless** has no shell either, but its packages come from Debian, where many findings wait long for a fix. A finding past its time frame stops a release.
- **Chainguard** gives only `latest` free of charge, which was Java 27 already. Pinning Java 25 needs a subscription.
- **Temurin** on Ubuntu and UBI hides the JVM from Trivy, so a clean scan says nothing about Java itself.

The price of our own image is a build stage to maintain and no shell to look around in a running container. The health check is a small Java class instead of curl for the same reason.

# The JVM and the libraries it needs, without a shell or a package manager, after "Building bare-bones AL2023 container images" of
# AWS. The tag names a release of Amazon Linux, and dnf installs from that release alone, so it also decides the version of Java.
FROM public.ecr.aws/amazonlinux/amazonlinux:2023.12.20261219.0@sha256:9e9af0f7601231ecd771b27e649d6a6e857f3b527d269950c648cc5eaf4cfa1f AS packages

# libjvm.so needs libstdc++, which its package does not name. The scripts of the packages have run by the time the tools they call go.
# The RPM database stays, since Trivy reads from it what the image holds.
RUN dnf --installroot /sysroot --releasever="$(rpm -q system-release --qf '%{VERSION}')" --setopt=install_weak_deps=False --nodocs -y \
        install java-25-amazon-corretto-headless libstdc++ tzdata \
    && rpm --root /sysroot --erase --nodeps --noscripts \
        alternatives amazon-linux-repo-cdn basesystem bash chkconfig coreutils coreutils-common crypto-policies gmp grep libacl \
        libattr libcap libffi libselinux libsepol libtasn1 ncurses-base ncurses-libs openssl-fips-provider-latest openssl-libs \
        p11-kit p11-kit-trust pcre2 pcre2-syntax popt sed \
    && dnf --installroot /sysroot clean all \
    && install -d -o 65532 -g 65532 -m 0700 /sysroot/run/idp

# The local environment runs the jars from the host on this stage.
FROM scratch AS java

COPY --from=packages /sysroot /
ENV LANG=C.UTF-8
USER 65532:65532

FROM java

ARG MODULE

COPY ${MODULE}/build/libs/${MODULE}.jar /app/service.jar

# ECS runs the task with a read-only root, and fills a volume at this path from the image. Tomcat keeps its files there.
VOLUME /run/idp

# A failover of the database moves its name to another address, which the JVM would otherwise learn after 30 seconds.
ENTRYPOINT ["java", "-Djava.io.tmpdir=/run/idp", "-Dsun.net.inetaddr.ttl=5", "-jar", "/app/service.jar"]

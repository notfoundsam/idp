FROM public.ecr.aws/amazonlinux/amazonlinux:2023.12.20261219.0-minimal@sha256:115cd96018a95d1e173735e9f947986b0fe2bd6015e4e3f6e9dea9130f303c65

# Only psql: the postgres image also carries a server and gosu, whose Go library collects vulnerabilities past their time frame.
RUN microdnf install -y --setopt=install_weak_deps=0 postgresql18 \
    && microdnf clean all \
    && install -d -o 65532 -g 65532 -m 0700 /run/idp
COPY bootstrap-owner.sh set-role-passwords.sh /usr/local/lib/idp/
USER 65532:65532

# ECS runs the task with a read-only root, and fills a volume at this path from the image.
ENV TMPDIR=/run/idp
VOLUME /run/idp

ENTRYPOINT ["sh"]

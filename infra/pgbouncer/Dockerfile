FROM edoburu/pgbouncer:v1.26.2-p0@sha256:001ba8507c02529935f25116d7ca678b95a1112c7b1d8b682f6d986b8c76f28c

USER root
# The base image is not rebuilt for every fix of Alpine.
RUN apk upgrade --no-cache
RUN install -d -o 70 -g 70 -m 0700 /run/idp
COPY entrypoint.sh /usr/local/lib/idp/entrypoint.sh
USER 70:70

# ECS runs the task with a read-only root, and fills a volume at this path from the image.
VOLUME /run/idp

ENTRYPOINT ["sh", "/usr/local/lib/idp/entrypoint.sh"]

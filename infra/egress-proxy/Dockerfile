# The way of worker to the services of customers. It resolves each name itself, refuses every address that is not public and connects
# to the very address it checked, see docs/security/communications.md.
FROM ghcr.io/stripe/smokescreen:v1.0.1@sha256:e62052a184ce5ef97c32b00a32583fc5376d4ca5d9ec941cf9a4566eef0556e8 AS official

# The program alone: it opens no TLS, so it needs no certificates, and no package of a system can go out of date.
FROM scratch

COPY --from=official /smokescreen /smokescreen

USER 65532:65532

ENTRYPOINT ["/smokescreen"]
CMD ["--listen-ip", "0.0.0.0", "--listen-port", "4750", "--timeout", "5s", "--max-concurrent-connect-tunnels", "200"]

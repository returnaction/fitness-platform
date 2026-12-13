FROM golang:1.25.5-bookworm@sha256:d9132cce84391efab786495288756d60e1da215b1f94e87860aeefc3d4c45b6d AS build
# Upstream RELEASE.2025-10-15T17-29-55Z
RUN --mount=type=cache,target=/go/pkg/mod --mount=type=cache,target=/root/.cache/go-build \
    CGO_ENABLED=0 go install -p 3 github.com/minio/minio@9e49d5e7a648f00e26f2246f4dc28e6b07f8c84a

FROM scratch
COPY --from=build /go/bin/minio /minio
ENTRYPOINT ["/minio"]

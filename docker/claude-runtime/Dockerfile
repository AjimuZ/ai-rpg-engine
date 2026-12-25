# syntax=docker/dockerfile:1.27.1@sha256:4edf897a3ffa55b89f906fc8cc78afdb3f1834cc9c7083565e611a8a7d5fe99e

# Packaged runtime of the second narration client (Compose service `claude`, P20.2, ADR 0020).
#
# It installs the unmodified upstream client at one exact version, from the public npm registry and
# with the integrity the registry publishes. The repository never redistributes the client. The image
# holds no credential, no account state and no engine code: the sign-in lives in a runtime-only
# volume, and an API key is mounted at run time.
#
# Pins (mirrored in docs/adr/0009-toolchain-baseline.md; change them together):
# - the four ARG values and the whole `fetch` stage equal tools/runtime_probe/claude_client/Dockerfile,
#   which holds the reasons and the verifier's negative controls (test_claude_client.py compares them);
# - the final base equals docker/gateway/Dockerfile (test_claude_runtime.py compares them).

ARG BASE_IMAGE=debian:trixie-20261020-slim@sha256:62bd423aeee912639ca8ee681c2b762cb3e25137e0a92b20be455898a9f034ad
ARG CLIENT_VERSION=2.1.323
ARG WRAPPER_INTEGRITY=sha512-6YjP5aY9xKZfYsYOoUDZ/AKNbPCSOnjMvSI2vdfoBjBN5adCeQIZ3u/QkEFK21Z0PMdssQWOyw75a1IeS0B65g==
ARG PLATFORM_INTEGRITY=sha512-cUAH9W7KrcfM5v7hWjvv1rurvAAgvOe+BVfOlk17sXH3Vqh9V+tVj0WZin6RiJ8MiZ7RpEtVfaVKPcgrY3x6Vw==

FROM ${BASE_IMAGE} AS fetch
ARG TARGETARCH
ARG CLIENT_VERSION
ARG WRAPPER_INTEGRITY
ARG PLATFORM_INTEGRITY
# Other architectures have no pinned integrity yet and must fail instead of fetching
# an unverified archive.
RUN test "$TARGETARCH" = amd64 || { echo "only linux/amd64 is pinned" >&2; exit 1; }
COPY --chmod=0555 verify-sri.sh /usr/local/bin/verify-sri
# A remote ADD has no SHA-512 checksum option, so the next RUN verifies both archives
# before extracting them; a replaced archive fails the build there.
ADD https://registry.npmjs.org/@anthropic-ai/claude-code/-/claude-code-${CLIENT_VERSION}.tgz /fetch/wrapper.tgz
ADD https://registry.npmjs.org/@anthropic-ai/claude-code-linux-x64/-/claude-code-linux-x64-${CLIENT_VERSION}.tgz /fetch/platform.tgz
# The wrapper package is fetched only to prove that this exact version names the same
# platform package version; its scripts and placeholder `bin/claude.exe` are never
# used. The platform archive holds `package/claude`, installed unchanged.
RUN verify-sri /fetch/wrapper.tgz "$WRAPPER_INTEGRITY" \
 && verify-sri /fetch/platform.tgz "$PLATFORM_INTEGRITY" \
 && mkdir /fetch/wrapper /fetch/platform \
 && tar -xzf /fetch/wrapper.tgz -C /fetch/wrapper --no-same-owner \
 && tar -xzf /fetch/platform.tgz -C /fetch/platform --no-same-owner \
 && grep -Eq "\"version\"[[:space:]]*:[[:space:]]*\"$CLIENT_VERSION\"" /fetch/wrapper/package/package.json \
 && grep -Eq "\"@anthropic-ai/claude-code-linux-x64\"[[:space:]]*:[[:space:]]*\"$CLIENT_VERSION\"" /fetch/wrapper/package/package.json \
 && grep -Eq "\"version\"[[:space:]]*:[[:space:]]*\"$CLIENT_VERSION\"" /fetch/platform/package/package.json \
 && test -f /fetch/platform/package/claude \
 && install -m 0755 /fetch/platform/package/claude /fetch/claude

FROM python:3.15.1-slim-trixie@sha256:533b0b2f9b5d46fd097091cf826f27902f1d6c3bca714b6dc74551356aa97a51
ARG CLIENT_VERSION
# The same non-root identity as the engine (UID/GID 10001), which must be able to open the socket. A new
# named volume takes the owner and mode of the directory it mounts over. Without CA certificates every
# task would fail, so a base that lacks them fails the build instead.
RUN groupadd --gid 10001 runtime \
 && useradd --uid 10001 --gid 10001 --no-create-home \
      --home-dir /var/lib/runtime/home --shell /usr/sbin/nologin runtime \
 && install -d -o 10001 -g 10001 -m 0700 /var/lib/runtime/home /var/lib/runtime/workspace /run/claude-ipc \
 && test -s /etc/ssl/certs/ca-certificates.crt
COPY --from=fetch /fetch/claude /usr/local/bin/claude
# Root-owned, so the service account cannot change them. The mode also applies to the directories this
# creates, which the account must be able to enter.
COPY --chmod=0755 runtime_server.py qualified-pairs.txt /opt/claude-runtime/
COPY --chmod=0755 supervisor/ /opt/claude-runtime/supervisor/
# No variable here may start with ANTHROPIC_ or CLAUDE_: the server refuses to start beside one.
ENV HOME=/var/lib/runtime/home \
    RUNTIME_CLIENT_VERSION=${CLIENT_VERSION}
USER 10001:10001
WORKDIR /var/lib/runtime/workspace
ENTRYPOINT ["python", "-I", "-B", "/opt/claude-runtime/runtime_server.py"]
CMD ["serve"]

# The image of the Pi AI provider: its command line tool on a pinned Node.js base.
# Pinned are the base image, by its digest, and Pi, ripgrep and fd, by their versions. apt and npm resolve their
# dependencies when the image is built, so a build on another day can differ in them.
FROM docker.io/library/node:22-slim@sha256:be979e5523c76fa4d5ca4ebd3099078f220aa47ec39c48ad5b5df9314debd6eb
LABEL org.opencontainers.image.description="the Pi coding agent 1.8.0 with ripgrep and fd on Node.js 22: runs an AI step of the PI provider"

# Pi's grep and find tools run rg and fd. Traceworks starts Pi offline, so Pi cannot download them itself.
# rg is Debian's. fd is a release of fd's own, since Debian's fd 8.6.0 does not know --no-require-git, which Pi's
# find passes (fd added it in 8.7.0). It is 10.5.2, released 2026-11-07: the newest release when it was pinned. The
# asset is the build for this glibc base, fd-v<version>-<arch>-unknown-linux-gnu.tar.gz, for amd64 and arm64 only
# (Pi 1.8.0 itself would download the musl build).
# The release publishes no checksum file. Each sha256 below is the digest GitHub publishes for the asset
# (https://api.github.com/repos/sharkdp/fd/releases/tags/v10.5.2, field "digest"), and matched the sha256sum of the
# downloaded archive on 2026-11-18.
# ripgrep is pinned to one build of Debian's package (13.0.0-4+b2) and comes from the live archive, which keeps only
# the current build of a package. When Debian replaces that build (a rebuild, a point release), apt-get no longer
# finds this version and 'traceworks images build pi' fails with "Version '13.0.0-4+b2' for 'ripgrep' was not found",
# without a change in this repository. That break is accepted: it is loud, it happens only when the image is built,
# and an image that is built already keeps working. To fix it, look up the build the archive has now
# (https://packages.debian.org/bookworm/ripgrep, or 'apt-cache policy ripgrep' in the base image after
# 'apt-get update'), put it into the apt-get install line below, and build the image again. A new upstream version
# (not 13.0.0) also changes what docs/workflow-format.md and SystemPromptLaunchContainerTest say about rg.
# curl downloads it, since curl honours HTTP_PROXY and HTTPS_PROXY as apt and npm do. curl and ca-certificates are
# removed in the same layer and never reach the image, and the sha256 checks the bytes they fetch, so their versions
# are not pinned.
RUN set -eu; \
    version=10.5.2; \
    arch="$(dpkg --print-architecture)"; \
    case "$arch" in \
      amd64) target=x86_64-unknown-linux-gnu; sum=985e24041e9ef6e9a38e9e088743405dde23d7220aa96740f091862167d9ff28 ;; \
      arm64) target=aarch64-unknown-linux-gnu; sum=4b144f38bd7352cd4c95020b58e8e575476e60edcdf1dc5e0733e3d01efba6dd ;; \
      *) echo "The pi image has fd for amd64 and arm64 only, not for $arch" >&2; exit 1 ;; \
    esac; \
    asset="fd-v$version-$target.tar.gz"; \
    apt-get update; \
    apt-get install --no-install-recommends -y ripgrep=13.0.0-4+b2 curl ca-certificates; \
    curl -fsSL --proto '=https' --proto-redir '=https' -o "/tmp/$asset" \
      "https://github.com/sharkdp/fd/releases/download/v$version/$asset"; \
    echo "$sum  /tmp/$asset" | sha256sum -c -; \
    tar -xzf "/tmp/$asset" -C /tmp; \
    install -m 0755 "/tmp/fd-v$version-$target/fd" /usr/local/bin/fd; \
    rm -rf "/tmp/$asset" "/tmp/fd-v$version-$target"; \
    apt-get purge -y --auto-remove curl ca-certificates; \
    rm -rf /var/lib/apt/lists/*

# Pi 1.8.0 was checked offline on 2026-12-09, against a fake API on the container's loopback, with the arguments
# Traceworks gives it (PiCli, whose test keeps this line on PiCli.VERSION), in a read-only and in a writable workspace
# that held every project file Pi knows, under a home that trusts every project: --no-approve applies none of the
# workspace's .pi/ (no settings, MCP servers, extensions, skills, prompts, themes or system prompt files), and
# --no-extensions and --no-mcp start no MCP server. Pi still parses .pi/settings.json for a session directory, which
# --no-session leaves unused (of a read-only workspace it cannot lock the file and says so on stderr), and renames a
# writable workspace's .pi/commands/ to .pi/prompts/ when it has no .pi/prompts/ yet. The same cases gave the same
# with Pi 1.5.2, the version before. Each case was also run with those switches taken away, where the workspace's
# files did apply, so the check sees what it looks for.
# Upgrading Pi: check all of that again, offline, and raise PiCli.VERSION with the version below.
RUN npm install -g @earendil-works/pi-coding-agent@1.8.0 \
    && npm cache clean --force

# No USER line: Traceworks starts the container with --user, as the person who runs it.

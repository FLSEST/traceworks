# A fake Claude CLI for the integration tests: no model, no network. It stands in for the built-in image "claude"
# through ai_images in a test home's traceworks.json, so the tests never build, tag or remove traceworks/claude.
# The base is the one of images/claude, pinned by its digest.
FROM docker.io/library/node:22-slim@sha256:be979e5523c76fa4d5ca4ebd3099078f220aa47ec39c48ad5b5df9314debd6eb
LABEL org.opencontainers.image.description="a fake Claude CLI for the integration tests: a script that answers from a file"

COPY claude /usr/local/bin/claude
RUN chmod 0755 /usr/local/bin/claude

# No USER line: Traceworks starts the container with --user, as the person who runs it.

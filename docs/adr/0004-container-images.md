# 0004 - Multi-stage Dockerfile, non-root, next to Jib

**Status:** Proposed (the group chooses which one the CI uses)

## Context
WP5 asks for a Docker image per service built in several stages and running as a non-root user.
The images were built with Jib (`images.yml`), which runs as root by default and uses no Dockerfile.

## Decision
One `Dockerfile` at the root, `--build-arg SERVICE=<module>`: a JDK stage compiles the service and
`common`; a JRE stage keeps only the jar and runs it as user 10001. Verified with airports-routes:
the process runs as `aisafe` and the service reports UP.

## Alternatives
- Keep Jib and set `container.user`: non-root, but not a multi-stage build as asked.

## Consequences
- The CI should build with this Dockerfile (or Jib with a non-root user), not both. To decide when
  the pipeline is reviewed.
- Deploying from GitHub to a laptop's k3s needs a self-hosted runner, or the pipeline only publishes
  the images and a script applies them. To decide in another ADR.

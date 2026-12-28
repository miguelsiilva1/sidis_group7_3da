# 0004 - Multi-stage Dockerfile, non-root, next to Jib

**Status:** Accepted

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
- GitHub Actions builds and publishes the images with this Dockerfile (`images.yml`), the same that
  `deploy/compose` and the k3s of one computer use.
- Jib stays for one case: a cluster of other machines with `IMAGES=local`, where the images are made on a
  computer without Docker, maybe with another processor. The pods set the user 10001 themselves
  (`runAsNonRoot`), so they do not run as root with those images either.
- GitHub cannot reach a cluster at home. The pipeline deploys to a k3s that it creates on the runner, with the
  same script (`deploy/setup.sh`), and runs the checks there (`ci.yml`, job `deploy`).

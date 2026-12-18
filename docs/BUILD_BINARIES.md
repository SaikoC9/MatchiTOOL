# Building jq, curl and iperf3

`.github/workflows/build-binaries.yml` builds `jq`, `curl` and `iperf3` for arm64 Android from pinned upstream tags with the NDK (API 26 = minSdk). `curl` links OpenSSL statically. The other binaries have their own workflows: `build-socat.yml`, and `build-sendat.yml`, `build-zreq.yml`, `build-guard.yml`, `build-doctor.yml`, `build-sampler.yml` (Go, sources in `tools/`).

## Manual build

1. GitHub > Actions > "Build jq, curl and iperf3 (arm64 Android)" > Run workflow. Defaults: jq-1.8.2, curl-8_23_0, openssl-3.5.9, iperf3 3.19.1 (3.0 reached end of support 2026-09-07; 3.5 is LTS).
2. Download artifact `matchitool-binaries-arm64`; note the SHA-256 values in the job summary.
3. Copy over `app/src/main/assets/bin/jq`, `.../curl` and `.../iperf3`.
4. Replace the old hashes, source tag, OpenSSL tag and NDK version in `NOTICE.md` and `docs/BINARIES.md`.

Tags can be moved. For a stricter pin, put the full commit SHA in the workflow inputs. `curl` and `jq` build the same bytes from the same tags and NDK ([`BINARIES.md`](BINARIES.md)).

## One run for everything (`release-tools.yml`)

Push a tag starting with `tools-v` (e.g. `tools-v2026.11.1`) or run "Release tools (build, compare, hashes, PR)". It:

1. Builds `curl`, `jq`, `iperf3`, `socat`, `sendat`, `zreq`, `matchi-guard`, `matchi-doctor` and `matchi-sampler` (calls the workflows above, same versions).
2. Builds the Go tools (`sendat`, `zreq`, `matchi-guard`, `matchi-doctor`, `matchi-sampler`) twice and fails if not byte-identical. `curl`, `jq`, `iperf3` and `socat` are built twice only on a manual run with "check_native" ticked (about twice as long).
3. Uploads `matchitool-tools-arm64` and tries to record build provenance (needs a public repo or GitHub Enterprise Cloud; on a private repo this step fails and the run continues).
4. Runs `scripts/update_binary_hashes.py`: copies binaries into `assets/bin`, replaces old SHA-256 values in `NOTICE.md` and `docs/BINARIES.md`, rewrites `BinaryHashes.kt` and the `SOCAT_SHA256` pin in `SaikoRoot.kt` (without it the app refuses the new socat).
5. Opens a pull request "Rebuilt bundled binaries".

The script rewrites hashes only; update version words (Go, curl, OpenSSL, jq, socat) yourself. Repo settings > Actions > General: "Allow GitHub Actions to create and approve pull requests" must be on, or the pull request step fails. Such a PR does not start other workflows; run "Build APK" on its branch by hand.


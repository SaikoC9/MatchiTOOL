# Building jq and iperf3

`.github/workflows/build-binaries.yml` builds `jq` and `iperf3` for arm64 Android from pinned upstream tags with the NDK (API 26 = minSdk). The other binaries have their own workflows: `build-zreq.yml`, `build-guard.yml`, `build-sampler.yml` (Go, sources in `tools/`). `curl` ([`tools/mcurl`](../tools/mcurl/README.md)) and `matchi-doctor` (C) are built locally: [`tools/doctor/README.md`](../tools/doctor/README.md).

## Manual build

1. GitHub > Actions > "Build jq and iperf3 (arm64 Android)" > Run workflow. Defaults: jq-1.8.2, iperf3 3.19.1.
2. Download artifact `matchitool-binaries-arm64`; note the SHA-256 values in the job summary.
3. Copy over `app/src/main/assets/bin/jq`, `.../iperf3`.
4. Replace the old hashes, source tag and NDK version in `NOTICE.md` and `docs/BINARIES.md`.

Tags can be moved. For a stricter pin, put the full commit SHA in the workflow inputs. `jq` builds the same bytes from the same tags and NDK ([`BINARIES.md`](BINARIES.md)).

## One run for everything (`release-tools.yml`)

Push a tag starting with `tools-v` (e.g. `tools-v2026.11.1`) or run "Release tools (build, compare, hashes, PR)". It:

1. Builds `jq`, `iperf3`, `zreq`, `matchi-guard` and `matchi-sampler` (calls the workflows above, same versions).
2. Builds `zreq`, `matchi-guard` and `matchi-sampler` twice and fails if not byte-identical. `jq` and `iperf3` are built twice only on a manual run with "check_native" ticked (about twice as long).
3. Uploads `matchitool-tools-arm64` and tries to record build provenance (needs a public repo or GitHub Enterprise Cloud; on a private repo this step fails and the run continues).
4. Runs `scripts/update_binary_hashes.py`: copies binaries into `assets/bin`, replaces old SHA-256 values in `NOTICE.md` and `docs/BINARIES.md`, rewrites `BinaryHashes.kt`.
5. Opens a pull request "Rebuilt bundled binaries".

The script rewrites hashes only; update version words (Go, jq) yourself. Repo settings > Actions > General: "Allow GitHub Actions to create and approve pull requests" must be on, or the pull request step fails. Such a PR does not start other workflows; run "Build APK" on its branch by hand.


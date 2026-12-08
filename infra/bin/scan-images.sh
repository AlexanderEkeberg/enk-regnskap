#!/usr/bin/env bash
# Leter etter kjente sikkerhetshull i Docker-bilder, også i Java-pakkene i appen.
# Bruk: infra/bin/scan-images.sh BILDE [BILDE ...]
# Feiler når et alvorlig hull har en rettelse. Unntakene og grunnen til dem står i infra/scan/grype.yaml.
set -euo pipefail
[ $# -gt 0 ] || { echo "Bruk: $0 BILDE [BILDE ...]" >&2; exit 2; }

# Grype 0.122.1, låst til innholdet og ikke bare navnet
grype=anchore/grype@sha256:661583704a253c0448ed63998b5ea2cd9d5a76ee71eedc4aed439b8ce3e93a1c
root=$(cd "$(dirname "$0")/../.." && pwd)
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT

failed=0
for image in "$@"; do
  echo "== $image"
  # Bildet leses fra en fil, så verktøyet ikke får tilgang til Docker
  docker save "$image" -o "$work/image.tar"
  chmod 644 "$work/image.tar"
  docker run --rm -v "$work/image.tar:/image.tar:ro" -v "$root/infra/scan/grype.yaml:/grype.yaml:ro" \
    -e GRYPE_CHECK_FOR_APP_UPDATE=false "$grype" docker-archive:/image.tar \
    --config /grype.yaml --only-fixed --fail-on high || failed=1
done
exit $failed

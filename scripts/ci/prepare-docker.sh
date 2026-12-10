#!/usr/bin/env bash
# Provision Docker only on disposable GitHub-hosted runners.
set -euo pipefail
meets_minimum() {
  [[ "$1" =~ ^v?([0-9]+)\.([0-9]+)(\.[0-9]+)?$ ]] || return 1
  local major=$((10#${BASH_REMATCH[1]})) minor=$((10#${BASH_REMATCH[2]}))
  (( major > $2 || (major == $2 && minor >= $3) ))
}
api=$(docker version --format '{{.Server.APIVersion}}' 2>/dev/null || true)
compose=$(docker compose version --short 2>/dev/null || true)
if ! meets_minimum "$api" 1 49 || ! meets_minimum "$compose" 2 36; then
  if [[ "${GITHUB_ACTIONS:-}" != true || "${RUNNER_ENVIRONMENT:-}" != github-hosted ]]; then
    echo 'Docker Engine API 1.49+ and Compose 2.36+ are required; automatic upgrades run only on GitHub-hosted runners.' >&2
    exit 1
  fi
  # ubuntu-24.04 hosted runner only; use Docker's signed Noble repository.
  . /etc/os-release
  test "$VERSION_CODENAME" = noble
  test "$(dpkg --print-architecture)" = amd64
  sudo install -d -m 0755 /etc/apt/keyrings
  sudo curl --fail --silent --show-error --location --retry 3 --max-time 30 \
    https://download.docker.com/linux/ubuntu/gpg -o /etc/apt/keyrings/roomscanner-docker.asc
  sudo chmod 0644 /etc/apt/keyrings/roomscanner-docker.asc
  printf '%s\n' 'deb [arch=amd64 signed-by=/etc/apt/keyrings/roomscanner-docker.asc] https://download.docker.com/linux/ubuntu noble stable' \
    | sudo tee /etc/apt/sources.list.d/roomscanner-docker.list >/dev/null
  apt_source=(-o Dir::Etc::sourcelist=/etc/apt/sources.list.d/roomscanner-docker.list -o Dir::Etc::sourceparts=-)
  sudo apt-get "${apt_source[@]}" update
  engine='5:29.10.1-1~ubuntu.24.04~noble'
  sudo apt-get "${apt_source[@]}" install --yes --no-install-recommends \
    "docker-ce=$engine" "docker-ce-cli=$engine" \
    'docker-compose-plugin=5.8.1-1~ubuntu.24.04~noble'
  sudo systemctl restart docker
fi
server=$(docker version --format '{{.Server.Version}}')
api=$(docker version --format '{{.Server.APIVersion}}')
compose=$(docker compose version --short)
printf 'Docker context=%s Engine=%s daemon API=%s Compose=%s\n' "$(docker context show)" "$server" "$api" "$compose"
if ! meets_minimum "$api" 1 49 || ! meets_minimum "$compose" 2 36; then
  echo '::error::Compose interface_name requires Docker Engine 28.1 (daemon API 1.49) and Compose 2.36 or newer.'
  exit 1
fi

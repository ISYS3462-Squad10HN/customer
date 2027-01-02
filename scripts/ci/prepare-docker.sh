#!/usr/bin/env bash
# Provision Docker only on disposable GitHub-hosted runners.
set -euo pipefail
mode="${1:-}"
if [[ $# -gt 1 || ( $# -eq 1 && "$mode" != --config-hash-fixture ) ]]; then
  echo 'Unexpected Docker preflight option.' >&2
  exit 2
fi
docker_cli=(docker)
if [[ "$mode" == --config-hash-fixture ]]; then
  # Same explicit local socket as the reviewed Testing adapter.
  docker_cli=(env -i PATH=/usr/sbin:/usr/bin:/sbin:/bin HOME=/nonexistent LANG=C.UTF-8
              docker --host unix:///var/run/docker.sock)
fi
meets_minimum() {
  [[ "$1" =~ ^v?([0-9]+)\.([0-9]+)(\.[0-9]+)?$ ]] || return 1
  local major=$((10#${BASH_REMATCH[1]})) minor=$((10#${BASH_REMATCH[2]}))
  (( major > $2 || (major == $2 && minor >= $3) ))
}
meets_requirements() {
  meets_minimum "$1" 1 49 && meets_minimum "$2" 2 36 &&
    [[ "$mode" != --config-hash-fixture || "${2#v}" == 5.8.1 ]]
}
api=$("${docker_cli[@]}" version --format '{{.Server.APIVersion}}' 2>/dev/null || true)
compose=$("${docker_cli[@]}" compose version --short 2>/dev/null || true)
if ! meets_requirements "$api" "$compose"; then
  if [[ "${GITHUB_ACTIONS:-}" != true || "${RUNNER_ENVIRONMENT:-}" != github-hosted ]]; then
    echo 'Docker Engine API 1.49+, Compose 2.36+ (exact 5.8.1 for the config-hash fixture); provisioning is GitHub-hosted only.' >&2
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
  plugin='docker-compose-plugin=5.8.1-1~ubuntu.24.04~noble'
  if [[ "$mode" == --config-hash-fixture ]] && meets_minimum "$api" 1 49; then
    # This disposable runner's daemon is already sufficient; use the pinned
    # client plugin without restarting Docker or changing the engine.
    sudo apt-get "${apt_source[@]}" install --yes --allow-downgrades --no-install-recommends "$plugin"
  else
    sudo apt-get "${apt_source[@]}" install --yes --no-install-recommends \
      "docker-ce=$engine" "docker-ce-cli=$engine" "$plugin"
    sudo systemctl restart docker
  fi
fi
server=$("${docker_cli[@]}" version --format '{{.Server.Version}}')
api=$("${docker_cli[@]}" version --format '{{.Server.APIVersion}}')
compose=$("${docker_cli[@]}" compose version --short)
printf 'Docker context=%s Engine=%s daemon API=%s Compose=%s\n' "$("${docker_cli[@]}" context show)" "$server" "$api" "$compose"
if ! meets_requirements "$api" "$compose"; then
  echo '::error::Docker Engine API 1.49+, Compose 2.36+ and exact Compose 5.8.1 for the config-hash fixture are required.' >&2
  exit 1
fi

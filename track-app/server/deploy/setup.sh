#!/bin/sh
# First run on a fresh Debian VM: Docker, a little swap, the code, secrets made here (they never leave the VM), and the stack.
# usage: sudo sh setup.sh DOMAIN [BRANCH]
set -eu
DOMAIN=$1; BRANCH=${2:-aruani-grid-track}
if ! command -v docker >/dev/null; then
  apt-get update -q && apt-get install -yq ca-certificates curl git
  curl -fsSL https://get.docker.com | sh
fi
if [ ! -f /swapfile ]; then fallocate -l 2G /swapfile && chmod 600 /swapfile && mkswap /swapfile && swapon /swapfile && echo '/swapfile none swap sw 0 0' >> /etc/fstab; fi
mkdir -p /opt && cd /opt
[ -d axiom ] || git clone --depth 1 --branch "$BRANCH" https://github.com/kqubit/axiom.git
cd axiom && git fetch --depth 1 origin "$BRANCH" && git reset -q --hard FETCH_HEAD
cd track-app/server/deploy
if [ ! -f .env ]; then
  umask 077
  printf 'DOMAIN=%s\nDB_PASSWORD=%s\nJWT_SECRET=%s\n' "$DOMAIN" "$(head -c 24 /dev/urandom | base64 | tr -d '/+=')" "$(head -c 48 /dev/urandom | base64 | tr -d '/+=')" > .env
fi
docker compose up -d --build
docker compose ps

#!/bin/sh
set -eu
export DEBIAN_FRONTEND=noninteractive
install_packages() {
    apt-get -o Acquire::Retries=2 -o Acquire::http::Timeout=40 install -y --no-install-recommends "$@"
}
if ! install_packages "$@"; then
    apt-get -o Acquire::Retries=2 -o Acquire::http::Timeout=40 update
    install_packages "$@"
fi

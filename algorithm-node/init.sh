#!/bin/sh
set -eu
root=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd -P)
env_name=prod
check=
while [ "$#" -gt 0 ]; do
    case "$1" in
        --env) env_name=${2:?missing environment}; shift 2 ;;
        --check) check=--check; shift ;;
        *) echo "Usage: ./init.sh [--env prod] [--check]" >&2; exit 2 ;;
    esac
done
case "$env_name" in
    local|dev|test|staging|prod) ;;
    *) echo 'Environment must be local, dev, test, staging or prod.' >&2; exit 2 ;;
esac
if [ -z "$check" ]; then
    if [ "$(id -u)" -ne 0 ]; then echo 'Run sudo ./init.sh to install system services.' >&2; exit 1; fi
    if [ ! -d /run/systemd/system ]; then echo 'This server requires systemd.' >&2; exit 1; fi
    exec 9>/run/lock/streamfusion-node-init.lock
    flock -n 9 || { echo 'Another node installation is running on this host.' >&2; exit 1; }
    id streamfusion >/dev/null 2>&1 || useradd --system --user-group --no-create-home --shell /usr/sbin/nologin streamfusion
    export UV_PYTHON_INSTALL_DIR="$root/software/python"
    if command -v apt-get >/dev/null && {
        ! command -v cc >/dev/null || ! command -v curl >/dev/null ||
        ! command -v pkg-config >/dev/null || ! pkg-config --exists mysqlclient ||
        ! command -v python3 >/dev/null || { ! command -v uv >/dev/null && [ ! -x "$root/software/uv/bin/uv" ]; };
    }; then
        sh "$root/deploy/bootstrap/apt-install.sh" curl ca-certificates python3-venv python3-dev build-essential pkg-config default-libmysqlclient-dev
    fi
    uv_bin=$(command -v uv || true)
    if [ -z "$uv_bin" ]; then
        uv_bin="$root/software/uv/bin/uv"
        if [ ! -x "$uv_bin" ]; then
            python3 -m venv "$root/software/uv"
            "$root/software/uv/bin/pip" install 'uv==0.7.19'
        fi
    fi
    for project in node-agent runtime; do
        "$uv_bin" sync --project "$root/$project" --python 3.12 --locked --no-dev --inexact
        runuser -u streamfusion -- "$root/$project/.venv/bin/python" -V >/dev/null || {
            echo "Service user streamfusion must be able to execute $root/$project/.venv/bin/python" >&2
            exit 1
        }
    done
fi
exec "$root/node-agent/.venv/bin/python" "$root/deploy/bootstrap/install.py" --env "$env_name" ${check:+"$check"}

#!/bin/sh
set -eu

if [ "$(id -u)" -ne 0 ] || [ "$#" -ne 2 ]; then
    echo "Usage: sudo $0 CONFIG_ENV LAN_CA_PEM" >&2
    exit 2
fi
test -r "$1"
test -r "$2"
source_dir=$(CDPATH='' cd -- "$(dirname -- "$0")" && pwd)
install -d -m 0755 /usr/local/lib/hoellenwecker
install -d -m 0750 /etc/hoellenwecker
install -m 0600 "$1" /etc/hoellenwecker/check-in.env
install -m 0644 "$2" /etc/hoellenwecker/lan-ca.pem
install -m 0644 "$source_dir/check_in.py" /usr/local/lib/hoellenwecker/check_in.py
install -m 0644 "$source_dir/hoellenwecker-check-in.service" /etc/systemd/system/
install -m 0644 "$source_dir/hoellenwecker-check-in.timer" /etc/systemd/system/
systemctl daemon-reload
systemctl enable --now hoellenwecker-check-in.timer

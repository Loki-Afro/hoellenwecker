#!/usr/bin/env python3
"""Check this boot against the server. Failures leave the machine running."""

import http.client
import json
import os
from pathlib import Path
import ssl
import subprocess
import sys
from urllib.parse import urlsplit


def check_in():
    endpoint = urlsplit(os.environ["HW_CHECK_IN_URL"])
    if (
        endpoint.scheme != "https"
        or not endpoint.hostname
        or endpoint.path != "/v1/check-in"
        or endpoint.username is not None
        or endpoint.query
        or endpoint.fragment
    ):
        raise ValueError("Invalid LAN check-in URL")

    boot_id = Path("/proc/sys/kernel/random/boot_id").read_text().strip()
    tls = ssl.create_default_context(cafile=os.environ["HW_LAN_CA_FILE"])
    connection = http.client.HTTPSConnection(endpoint.hostname, endpoint.port, timeout=5, context=tls)
    try:
        connection.request(
            "POST",
            endpoint.path,
            json.dumps({"boot_id": boot_id}),
            {
                "Content-Type": "application/json",
                "Authorization": "Bearer " + os.environ["HW_PC_TOKEN"],
            },
        )
        with connection.getresponse() as response:
            if response.status != 200:
                raise ValueError(f"Check-in returned HTTP {response.status}")
            content = response.read(2049)
            if len(content) > 2048:
                raise ValueError("Check-in response is too large")
            command = json.loads(content)
    finally:
        connection.close()

    if not isinstance(command, dict) or command.get("boot_id") != boot_id:
        raise ValueError("Response boot ID does not match")
    action = command.get("action")
    if action not in ("shutdown", "continue"):
        raise ValueError("Invalid check-in action")
    if action == "shutdown":
        subprocess.run(["shutdown", "-h", "now"], check=True, timeout=5)


if __name__ == "__main__":
    try:
        check_in()
    except (OSError, ValueError, KeyError, http.client.HTTPException, subprocess.SubprocessError) as error:
        print(f"hoellenwecker check-in: {error}", file=sys.stderr)
        sys.exit(1)

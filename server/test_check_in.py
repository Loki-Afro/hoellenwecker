import http.client
import json
import os
import sys
import unittest
from pathlib import Path
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "pc"))
import check_in


class CheckInTest(unittest.TestCase):
    def setUp(self):
        boot = patch.object(check_in.Path, "read_text", return_value="boot-id\n")
        tls = patch.object(check_in.ssl, "create_default_context")
        https = patch.object(check_in.http.client, "HTTPSConnection")
        shutdown = patch.object(check_in.subprocess, "run")
        env = patch.dict(os.environ, {
            "HW_CHECK_IN_URL": "https://192.168.1.20:16667/v1/check-in",
            "HW_LAN_CA_FILE": "/etc/hoellenwecker/lan-ca.pem",
            "HW_PC_TOKEN": "test-token",
        })
        for mock in (boot, tls, https, shutdown, env):
            self.addCleanup(mock.stop)
        boot.start()
        self.tls = tls.start()
        self.connection = https.start().return_value
        self.shutdown = shutdown.start()
        env.start()
        self.response = self.connection.getresponse.return_value.__enter__.return_value
        self.response.status = 200

    def serve(self, boot_id, action):
        self.response.read.return_value = json.dumps({"boot_id": boot_id, "action": action}).encode()

    def test_explicit_shutdown_for_this_boot(self):
        self.serve("boot-id", "shutdown")
        check_in.check_in()
        self.tls.assert_called_once_with(cafile="/etc/hoellenwecker/lan-ca.pem")
        self.shutdown.assert_called_once_with(["shutdown", "-h", "now"], check=True, timeout=5)

    def test_continue_for_this_boot(self):
        self.serve("boot-id", "continue")
        check_in.check_in()
        self.shutdown.assert_not_called()

    def test_stop_for_different_boot_is_ignored(self):
        self.serve("other-boot", "shutdown")
        with self.assertRaises(ValueError):
            check_in.check_in()
        self.shutdown.assert_not_called()

    def test_connection_error_leaves_pc_running(self):
        self.connection.getresponse.side_effect = http.client.RemoteDisconnected()
        with self.assertRaises(http.client.RemoteDisconnected):
            check_in.check_in()
        self.shutdown.assert_not_called()

    def test_http_error_leaves_pc_running(self):
        self.response.status = 503
        with self.assertRaises(ValueError):
            check_in.check_in()
        self.shutdown.assert_not_called()

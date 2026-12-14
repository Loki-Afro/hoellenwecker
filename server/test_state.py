import tempfile
import unittest
from pathlib import Path

from state import Conflict, State


class StateTest(unittest.TestCase):
    def setUp(self):
        data = tempfile.TemporaryDirectory()
        self.addCleanup(data.cleanup)
        self.path = Path(data.name) / "state.db"
        self.now = 10_000
        self.wakes = 0

        def wake():
            self.wakes += 1
            # A second reader can see the new deadline before the packet is sent.
            persisted = State(self.path, lambda: None, lambda: self.now)
            self.assertEqual(persisted.apply("status", {})["run_until"], self.now + 1800)

        self.wake = wake
        self.state = State(self.path, self.wake, lambda: self.now)
        self.a = {"boot_id": "ce57ef4e-3644-4647-b442-8914a200a00e"}
        self.b = {"boot_id": "d73c8721-ef73-426f-8d75-9b1d4571b65e"}

    def test_start_then_confirm_and_expire(self):
        started = self.state.apply("start", {})
        self.assertEqual(self.wakes, 1)
        self.assertEqual(started["wake"], "sent")
        self.assertFalse(started["checked_in"])
        self.assertEqual(self.state.apply("check-in", self.a)["action"], "continue")
        self.assertTrue(self.state.apply("status", {})["checked_in"])
        self.now += 1799
        self.assertEqual(self.state.apply("check-in", self.a)["action"], "continue")
        self.now += 1
        self.assertEqual(self.state.apply("check-in", self.a)["action"], "shutdown")

    def test_manual_boot_gets_fifteen_minutes_once(self):
        self.state.apply("check-in", self.a)
        self.now += 60
        self.state.apply("check-in", self.a)
        self.assertEqual(self.state.apply("status", {})["run_until"], 10_900)
        self.now = 10_900
        self.assertEqual(self.state.apply("check-in", self.a)["action"], "shutdown")
        self.assertEqual(self.state.apply("check-in", self.b)["action"], "continue")
        self.assertEqual(self.state.apply("status", {})["run_until"], 11_800)
        with self.assertRaises(Conflict):
            self.state.apply("check-in", self.a)

    def test_missed_poll_and_service_restart_preserve_run(self):
        self.state.apply("check-in", self.a)
        self.now += 300
        self.state = State(self.path, self.wake, lambda: self.now)
        self.assertFalse(self.state.apply("status", {})["checked_in"])
        self.assertEqual(self.state.apply("check-in", self.a)["action"], "continue")
        self.assertEqual(self.state.apply("status", {})["run_until"], 10_900)

    def test_extend_and_select_time(self):
        self.state.apply("check-in", self.a)
        current = self.state.apply("status", {})
        extended = self.state.apply("extend", {"revision": current["revision"], "seconds": 900})
        self.assertEqual(extended["run_until"], 11_800)
        with self.assertRaises(Conflict):
            self.state.apply("stop", {"revision": current["revision"]})
        updated = self.state.apply("extend", {"revision": extended["revision"], "until": 20_000})
        self.assertEqual(updated["run_until"], 20_000)
        self.now = 20_000
        self.assertEqual(self.state.apply("check-in", self.a)["action"], "shutdown")

    def test_stop_during_wake_and_next_manual_boot(self):
        self.state.apply("start", {})
        self.state.apply("stop", {})
        self.assertEqual(self.state.apply("check-in", self.a)["action"], "shutdown")
        self.assertEqual(self.state.apply("check-in", self.b)["action"], "continue")
        self.assertEqual(self.state.apply("status", {})["run_until"], 10_900)

    def test_start_survives_new_boot_before_next_check_in(self):
        self.state.apply("check-in", self.a)
        self.now += 30
        started = self.state.apply("start", {})
        self.state.apply("check-in", self.b)
        self.assertEqual(self.state.apply("status", {})["run_until"], started["run_until"])

    def test_wake_error_keeps_deadline(self):
        def blocked():
            raise OSError("test wake failure")

        state = State(self.path, blocked, lambda: self.now)
        failed = state.apply("start", {})
        self.assertEqual(failed["wake"], "failed")
        self.assertEqual(failed["run_until"], 11_800)

    def test_new_start_keeps_last_seen_but_awaits_confirmation(self):
        self.state.apply("check-in", self.a)
        self.now += 300
        started = self.state.apply("start", {})
        self.assertEqual(started["last_check_in"], 10_000)
        self.assertFalse(started["checked_in"])
        self.state.apply("check-in", self.b)
        self.assertEqual(self.state.apply("status", {})["run_until"], started["run_until"])


if __name__ == "__main__":
    unittest.main()

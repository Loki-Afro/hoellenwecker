import sqlite3
import time
from contextlib import closing
from threading import Lock


class Conflict(Exception):
    pass


class State:
    def __init__(self, path, wake, clock=time.time):
        self.path = path
        self.wake = wake
        self.clock = clock
        self.lock = Lock()
        with closing(sqlite3.connect(path)) as db, db:
            db.execute("""
                CREATE TABLE IF NOT EXISTS pc (
                    id INTEGER PRIMARY KEY CHECK (id = 1),
                    mode TEXT NOT NULL DEFAULT 'idle',
                    deadline INTEGER,
                    revision INTEGER NOT NULL DEFAULT 0,
                    boot_id TEXT,
                    last_seen INTEGER,
                    wake TEXT,
                    awaiting_until INTEGER,
                    run_checked_in INTEGER NOT NULL DEFAULT 0
                )
            """)
            db.execute("CREATE TABLE IF NOT EXISTS boots (id TEXT PRIMARY KEY)")
            db.execute("INSERT OR IGNORE INTO pc (id) VALUES (1)")

    def snapshot(self, db, now):
        row = dict(db.execute("SELECT * FROM pc WHERE id = 1").fetchone())
        run = row["mode"] == "run"
        state = "expired" if run and row["deadline"] <= now else row["mode"]
        seen = row["last_seen"]
        return {
            "state": state,
            "run_until": row["deadline"],
            "revision": row["revision"],
            "last_check_in": seen,
            "checked_in": bool(row["run_checked_in"]) and seen is not None and 0 <= now - seen <= 150,
            "run_checked_in": bool(row["run_checked_in"]),
            "wake": row["wake"],
        }

    def apply(self, action, payload):
        with self.lock, closing(sqlite3.connect(self.path)) as db:
            db.row_factory = sqlite3.Row
            now = int(self.clock())
            with db:
                if action == "start":
                    db.execute("""
                        UPDATE pc SET revision = revision + 1, wake = 'pending',
                            awaiting_until = ?,
                            run_checked_in = CASE
                                WHEN mode = 'run' AND deadline > ? AND last_seen >= ?
                                THEN run_checked_in ELSE 0 END,
                            mode = 'run', deadline = ?
                    """, (now + 1800, now, now - 150, now + 1800))
                elif action == "stop":
                    self.check_revision(db, payload)
                    db.execute("""
                        UPDATE pc SET mode = 'stop', deadline = NULL,
                            revision = revision + 1, wake = NULL
                    """)
                elif action == "extend":
                    self.check_revision(db, payload)
                    current = self.snapshot(db, now)
                    if current["state"] != "run":
                        raise Conflict("There is no run to extend")
                    if "seconds" in payload:
                        deadline = current["run_until"] + payload["seconds"]
                    else:
                        deadline = payload["until"]
                    if not now < deadline <= now + 7 * 86400:
                        raise ValueError("Deadline must be within the next seven days")
                    db.execute("""
                        UPDATE pc SET mode = 'run', deadline = ?, revision = revision + 1,
                            awaiting_until = CASE WHEN awaiting_until IS NOT NULL THEN ? END
                    """, (deadline, deadline))
                elif action == "check-in":
                    boot_id = payload["boot_id"]
                    previous = db.execute("SELECT * FROM pc WHERE id = 1").fetchone()
                    if boot_id != previous["boot_id"]:
                        inserted = db.execute("INSERT OR IGNORE INTO boots VALUES (?)", (boot_id,))
                        if inserted.rowcount == 0:
                            raise Conflict("This boot ID is no longer current")
                        awaiting_wake = (
                            previous["awaiting_until"] is not None
                            and previous["awaiting_until"] > now
                        )
                        if not awaiting_wake:
                            db.execute("""
                                UPDATE pc SET mode = 'run', deadline = ?, wake = NULL,
                                    revision = revision + 1
                            """, (now + 900,))
                    db.execute("""
                        UPDATE pc SET boot_id = ?, last_seen = ?, awaiting_until = NULL, run_checked_in = 1,
                            wake = CASE WHEN wake = 'pending' THEN 'unknown' ELSE wake END
                    """, (boot_id, now))

            if action == "start":
                try:
                    self.wake()
                    result = "sent"
                except OSError:
                    result = "failed"
                with db:
                    db.execute("UPDATE pc SET wake = ?", (result,))

            status = self.snapshot(db, now)
            if action == "check-in":
                return {
                    "boot_id": payload["boot_id"],
                    "action": "shutdown" if status["state"] in ("stop", "expired") else "continue",
                }
            return status

    @staticmethod
    def check_revision(db, payload):
        if "revision" in payload:
            current = db.execute("SELECT revision FROM pc WHERE id = 1").fetchone()[0]
            if payload["revision"] != current:
                raise Conflict("The run changed. Refresh and try again.")

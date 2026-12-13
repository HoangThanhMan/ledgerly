"""The assistant's own small database: conversations, in one SQLite file.

Files from older versions may also hold a proposals table. It is no longer used and is left as it is."""

import sqlite3
from threading import Lock

_SCHEMA = """
CREATE TABLE IF NOT EXISTS conversations (
    id          TEXT PRIMARY KEY,
    user_sub    TEXT NOT NULL,
    title       TEXT NOT NULL,
    messages    TEXT NOT NULL,              -- what the model is sent, as JSON
    transcript  TEXT NOT NULL,              -- what the page shows, as JSON
    created_at  TEXT NOT NULL,
    updated_at  TEXT NOT NULL,
    renamed     INTEGER NOT NULL DEFAULT 0  -- 1 once the user named it: its title is then never replaced
);
CREATE INDEX IF NOT EXISTS conversations_by_user ON conversations (user_sub, updated_at);
"""


class Database:
    def __init__(self, path: str = ":memory:"):
        # One connection shared by FastAPI's worker threads, each statement under the lock.
        self._connection = sqlite3.connect(path, check_same_thread=False, isolation_level=None)
        self._connection.row_factory = sqlite3.Row
        self._lock = Lock()
        with self._lock:
            self._connection.executescript(_SCHEMA)
            # Files made before conversations could be renamed lack the column.
            columns = {row["name"] for row in self._connection.execute("PRAGMA table_info(conversations)")}
            if "renamed" not in columns:
                self._connection.execute("ALTER TABLE conversations ADD COLUMN renamed INTEGER NOT NULL DEFAULT 0")

    def execute(self, sql: str, params: tuple = ()) -> list[sqlite3.Row]:
        with self._lock:
            return self._connection.execute(sql, params).fetchall()

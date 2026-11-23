from os import environ

import psycopg
from psycopg.rows import dict_row


def connect():
    conninfo = environ.get("HIREU_AI_DATABASE_URL")
    settings = {} if conninfo else {
        "host": environ.get("POSTGRES_HOST", "127.0.0.1"),
        "port": environ.get("POSTGRES_PORT", "5432"),
        "dbname": environ.get("POSTGRES_DB", "interview_guide"),
        "user": environ.get("POSTGRES_USER", "postgres"),
        "password": environ.get("POSTGRES_PASSWORD", ""),
    }
    return psycopg.connect(
        conninfo or "", **settings, connect_timeout=5, row_factory=dict_row,
        options="-c statement_timeout=20000 -c lock_timeout=5000",
    )

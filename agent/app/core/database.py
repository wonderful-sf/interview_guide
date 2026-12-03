from os import environ

import psycopg
from psycopg.conninfo import make_conninfo
from psycopg.rows import dict_row


def database_configured() -> bool:
    return any(environ.get(key) for key in (
        "HIREU_AI_DATABASE_URL", "POSTGRES_HOST", "POSTGRES_PORT",
        "POSTGRES_DB", "POSTGRES_USER", "POSTGRES_PASSWORD",
    ))


def connection_info() -> str:
    conninfo = environ.get("HIREU_AI_DATABASE_URL")
    settings = {} if conninfo else {
        "host": environ.get("POSTGRES_HOST", "127.0.0.1"),
        "port": environ.get("POSTGRES_PORT", "5432"),
        "dbname": environ.get("POSTGRES_DB", "interview_guide"),
        "user": environ.get("POSTGRES_USER", "postgres"),
        "password": environ.get("POSTGRES_PASSWORD", ""),
    }
    return make_conninfo(
        conninfo or "", **settings, connect_timeout=5,
        options="-c statement_timeout=20000 -c lock_timeout=5000",
    )


def connect():
    return psycopg.connect(connection_info(), row_factory=dict_row)

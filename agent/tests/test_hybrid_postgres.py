"""Opt-in SQL regression against the task's isolated PostgreSQL database."""

import asyncio
from contextlib import asynccontextmanager
import json
import os
import unittest
from unittest.mock import patch
from uuid import uuid4

import psycopg
from fastapi import HTTPException
from psycopg.rows import dict_row
from psycopg.types.json import Jsonb

from app.modules.knowledgebase import vectors
from app.modules.knowledgebase.vector_schemas import VectorQuery


@unittest.skipUnless(os.getenv("HYBRID_TEST_DSN"), "requires isolated PostgreSQL test container")
class HybridPostgresTests(unittest.IsolatedAsyncioTestCase):
    def _setupAsyncioRunner(self):
        self._asyncioRunner = asyncio.Runner(loop_factory=asyncio.SelectorEventLoop)

    async def test_dense_sparse_rrf_pending_filter_and_version_guard_with_real_sql(self):
        dsn = os.environ["HYBRID_TEST_DSN"]
        marker = uuid4().hex
        kb_id = 8_000_000_000 + int(marker[:8], 16)
        dense_id, sparse_id, pending_id = [uuid4() for _ in range(3)]
        query_vector = [1.0, *([0.0] * 1023)]
        sparse_vector = [0.0, 1.0, *([0.0] * 1022)]
        with psycopg.connect(dsn, row_factory=dict_row) as connection:
            version = connection.execute("SELECT vector_space_version FROM llm_global_settings WHERE id=1").fetchone()["vector_space_version"]
            connection.execute("""INSERT INTO knowledge_bases
                (id,file_hash,name,original_filename,file_size,content_type,storage_key,document_text,text_length,uploaded_at,last_accessed_at,vector_status)
                VALUES(%s,%s,'hybrid regression','test.md',1,'text/markdown',%s,'SQL test',8,NOW(),NOW(),'COMPLETED')""",
                (kb_id, marker, marker))
            for chunk_id, text, vector, pending in [
                (dense_id, "dense semantic context", query_vector, False),
                (sparse_id, "PreciselyNamedIndex regression", sparse_vector, False),
                (pending_id, "PreciselyNamedIndex unactivated", query_vector, True),
            ]:
                metadata = {"kb_id": str(kb_id)}
                if pending:
                    metadata["kb_vector_job_id"] = marker
                connection.execute("INSERT INTO vector_store(id,content,metadata,embedding) VALUES(%s,%s,%s,%s::public.vector)",
                                   (chunk_id, text, Jsonb(metadata), json.dumps(vector)))

        @asynccontextmanager
        async def real_connection():
            async with await psycopg.AsyncConnection.connect(dsn, row_factory=dict_row) as connection:
                yield connection

        try:
            options = VectorQuery(query="PreciselyNamedIndex", kbIds=[kb_id], topK=6, minScore=0.5, timeoutMs=5000)
            with patch.object(vectors, "async_connection", real_connection):
                result = await vectors._read_hits(options, query_vector, version)
                self.assertEqual({dense_id, sparse_id}, {row.id for row in result.chunks})
                self.assertNotIn(pending_id, {row.id for row in result.chunks})
                with self.assertRaises(HTTPException) as mismatch:
                    await vectors._read_hits(options, query_vector, version + 1)
                self.assertEqual(409, mismatch.exception.status_code)
        finally:
            with psycopg.connect(dsn) as connection:
                connection.execute("DELETE FROM vector_store WHERE id=ANY(%s)", ([dense_id, sparse_id, pending_id],))
                connection.execute("DELETE FROM knowledge_bases WHERE id=%s", (kb_id,))

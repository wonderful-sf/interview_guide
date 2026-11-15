CREATE TABLE rag_chat_sessions (
    id BIGSERIAL PRIMARY KEY,
    title VARCHAR(255) NOT NULL,
    message_count INTEGER NOT NULL DEFAULT 0,
    is_pinned BOOLEAN NOT NULL DEFAULT FALSE,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX idx_rag_sessions_order ON rag_chat_sessions (is_pinned DESC, updated_at DESC, id DESC);

CREATE TABLE rag_session_knowledge_bases (
    session_id BIGINT NOT NULL REFERENCES rag_chat_sessions(id) ON DELETE CASCADE,
    knowledge_base_id BIGINT NOT NULL REFERENCES knowledge_bases(id) ON DELETE CASCADE,
    selection_order INTEGER NOT NULL,
    PRIMARY KEY (session_id, knowledge_base_id),
    UNIQUE (session_id, selection_order)
);
CREATE INDEX idx_rag_session_kb ON rag_session_knowledge_bases (knowledge_base_id);

CREATE TABLE rag_chat_messages (
    id BIGSERIAL PRIMARY KEY,
    session_id BIGINT NOT NULL REFERENCES rag_chat_sessions(id) ON DELETE CASCADE,
    type VARCHAR(16) NOT NULL CHECK (type IN ('USER', 'ASSISTANT')),
    content TEXT NOT NULL DEFAULT '',
    message_order INTEGER NOT NULL,
    status VARCHAR(16) NOT NULL CHECK (status IN ('PROCESSING', 'COMPLETED', 'FAILED', 'CANCELLED')),
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (session_id, message_order)
);
CREATE UNIQUE INDEX idx_rag_one_active_turn ON rag_chat_messages (session_id) WHERE status='PROCESSING';

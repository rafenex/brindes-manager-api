CREATE TABLE gmail_ignored_messages (
    company_id BIGINT NOT NULL REFERENCES companies(id),
    mailbox VARCHAR(254) NOT NULL,
    message_id TEXT NOT NULL,
    ignored_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    PRIMARY KEY (company_id, mailbox, message_id)
);

-- Controle de lido/nao lido exclusivo nos orcamentos
ALTER TABLE store_quotes
    ADD COLUMN unread BOOLEAN NOT NULL DEFAULT TRUE;

CREATE INDEX idx_store_quotes_company_unread
    ON store_quotes (company_id, unread, received_at DESC);

-- Vinculo opcional do pedido com o orcamento original (imutavel)
ALTER TABLE customer_orders
    ADD COLUMN source_quote_id BIGINT REFERENCES store_quotes(id) ON DELETE SET NULL;

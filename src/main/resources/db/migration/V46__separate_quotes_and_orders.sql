CREATE TABLE gmail_ignored_messages (
    company_id BIGINT NOT NULL REFERENCES companies(id),
    mailbox VARCHAR(254) NOT NULL,
    message_id TEXT NOT NULL,
    ignored_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    PRIMARY KEY (company_id, mailbox, message_id)
);

-- Registra todos os message_id ja importados antes da limpeza controlada para evitar reimportacao pelo Gmail
INSERT INTO gmail_ignored_messages (company_id, mailbox, message_id)
SELECT company_id, mailbox, message_id
FROM store_quotes
ON CONFLICT (company_id, mailbox, message_id) DO NOTHING;

-- Avanca o cursor de sincronizacao de caixas conectadas para impedir busca de e-mails historicos anteriores a migracao
UPDATE gmail_settings
SET last_success_at = GREATEST(COALESCE(last_success_at, NOW()), NOW())
WHERE refresh_token IS NOT NULL;

-- Limpeza controlada autorizada dos pedidos, itens, orcamentos e notificacoes de orcamento de teste
DELETE FROM notifications WHERE category = 'NEW_QUOTE';
DELETE FROM order_items;
DELETE FROM store_quotes;
DELETE FROM customer_orders;

-- Controle de lido/nao lido exclusivo nos orcamentos
ALTER TABLE store_quotes
    ADD COLUMN unread BOOLEAN NOT NULL DEFAULT TRUE;

CREATE INDEX idx_store_quotes_company_unread
    ON store_quotes (company_id, unread, received_at DESC);

-- Vinculo opcional do pedido com o orcamento original (imutavel)
ALTER TABLE customer_orders
    ADD COLUMN source_quote_id BIGINT REFERENCES store_quotes(id) ON DELETE SET NULL;

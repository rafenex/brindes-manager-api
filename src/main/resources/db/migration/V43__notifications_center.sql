CREATE TABLE notifications (
    id BIGSERIAL PRIMARY KEY,
    company_id BIGINT NOT NULL REFERENCES companies(id) ON DELETE CASCADE,
    category VARCHAR(40) NOT NULL,
    severity VARCHAR(20) NOT NULL,
    title VARCHAR(160) NOT NULL,
    message VARCHAR(600) NOT NULL,
    resource_type VARCHAR(40),
    resource_id BIGINT,
    action_route VARCHAR(255),
    admin_only_action BOOLEAN NOT NULL DEFAULT FALSE,
    dedup_key VARCHAR(160),
    metadata JSONB NOT NULL DEFAULT '{}'::jsonb,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT chk_notifications_category CHECK (
        category IN ('NEW_QUOTE', 'PUBLISHED_STOCK_CHANGE', 'XBZ_PRODUCT_REMOVED', 'INTEGRATION_ERROR')
    ),
    CONSTRAINT chk_notifications_severity CHECK (
        severity IN ('INFO', 'WARNING', 'ERROR')
    )
);

CREATE INDEX idx_notifications_company_created
    ON notifications (company_id, created_at DESC, id DESC);

CREATE INDEX idx_notifications_company_category_created
    ON notifications (company_id, category, created_at DESC, id DESC);

CREATE INDEX idx_notifications_company_dedup_created
    ON notifications (company_id, dedup_key, created_at DESC)
    WHERE dedup_key IS NOT NULL;

CREATE TABLE notification_reads (
    notification_id BIGINT NOT NULL REFERENCES notifications(id) ON DELETE CASCADE,
    user_id BIGINT NOT NULL REFERENCES app_users(id) ON DELETE CASCADE,
    read_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (notification_id, user_id)
);

CREATE INDEX idx_notification_reads_user
    ON notification_reads (user_id, notification_id);

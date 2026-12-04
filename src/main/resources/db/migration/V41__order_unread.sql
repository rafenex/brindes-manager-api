alter table customer_orders add column unread boolean not null default false
    check (not unread or origin='LOJA_INTEGRADA');

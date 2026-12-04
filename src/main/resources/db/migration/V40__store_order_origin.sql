alter table customer_orders add column origin varchar(20) not null default 'MANUAL'
    check (origin in ('MANUAL', 'LOJA_INTEGRADA'));
alter table store_quotes add column pending_reason text;
update customer_orders o set origin='LOJA_INTEGRADA'
where exists(select 1 from store_quotes q where q.order_id=o.id and q.company_id=o.company_id);

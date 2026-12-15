alter table customer_orders
    drop constraint if exists customer_orders_origin_check;

alter table customer_orders
    add constraint customer_orders_origin_check
    check (origin in ('MANUAL', 'LOJA_INTEGRADA', 'SITE_PROPRIO'));

update customer_orders o
set origin = 'SITE_PROPRIO'
from store_quotes q
where q.order_id = o.id
  and q.company_id = o.company_id
  and q.origin = 'SITE_PROPRIO'
  and o.origin <> 'SITE_PROPRIO';

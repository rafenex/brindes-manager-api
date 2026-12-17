alter table order_items
    add column if not exists product_rotation integer not null default 0
    check (product_rotation in (0, 90, 180, 270));

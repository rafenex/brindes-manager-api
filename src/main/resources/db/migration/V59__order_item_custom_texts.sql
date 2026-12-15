alter table order_items
    add column if not exists custom_texts text;

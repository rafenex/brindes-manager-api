alter table order_items
    add column if not exists logo_white_bg_mode varchar(20) not null default 'NONE'
    check (logo_white_bg_mode in ('NONE', 'BACKGROUND', 'ALL_WHITE'));

update order_items
set logo_white_bg_mode = 'BACKGROUND'
where logo_remove_white_bg = true
  and logo_white_bg_mode = 'NONE';

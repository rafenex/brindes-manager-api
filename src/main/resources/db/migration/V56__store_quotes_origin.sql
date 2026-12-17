alter table store_quotes
    add column if not exists origin varchar(32) not null default 'GMAIL';

alter table catalog_variants add column weight_grams numeric;
alter table loja_batch_jobs add column operation varchar(10) not null default 'PUBLISH'
    check (operation in ('PUBLISH', 'UPDATE', 'WITHDRAW'));

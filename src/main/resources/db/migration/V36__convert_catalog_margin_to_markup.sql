alter table catalog_company_products rename column margin_percent to markup_percent;
alter table catalog_company_products alter column markup_percent type numeric(50, 24);

update catalog_company_products set markup_percent = null
where markup_percent < 0 or markup_percent >= 100;

-- Round upward at storage precision to preserve half-cent rounding in subsequent price calculations.
update catalog_company_products
set markup_percent = ceil((markup_percent * 100)::numeric(65, 36)
    / (100 - markup_percent) * 1000000000000000000000000)
    * 0.000000000000000000000001
where markup_percent is not null;

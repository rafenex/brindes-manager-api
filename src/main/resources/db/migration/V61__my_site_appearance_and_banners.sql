alter table companies
    add column if not exists public_secondary_color varchar(7),
    add column if not exists public_whatsapp varchar(30),
    add column if not exists public_instagram_url varchar(255),
    add column if not exists public_facebook_url varchar(255),
    add column if not exists public_linkedin_url varchar(255),
    add column if not exists public_website_url varchar(255),
    add column if not exists public_business_hours varchar(160);

create table if not exists company_site_banners (
    id bigserial primary key,
    company_id bigint not null references companies(id) on delete cascade,
    image_url text not null,
    title varchar(160),
    link_url varchar(500),
    sort_order integer not null default 0,
    active boolean not null default true,
    created_at timestamp not null default current_timestamp,
    updated_at timestamp not null default current_timestamp
);

create index if not exists idx_company_site_banners_company_order
    on company_site_banners(company_id, sort_order, id);

alter table categories
    add column if not exists public_featured boolean not null default false,
    add column if not exists public_sort_order integer not null default 0;

alter table catalog_company_products
    add column if not exists own_site_featured boolean not null default false,
    add column if not exists own_site_featured_order integer not null default 0;

alter table companies
    add column if not exists public_domain varchar(255),
    add column if not exists public_primary_color varchar(7),
    add column if not exists public_tagline varchar(160);

create unique index if not exists uk_companies_public_domain_lower
    on companies (lower(public_domain))
    where public_domain is not null;

alter table categories
    add column if not exists image_url text;

create table loja_batch_jobs (
    id bigint generated always as identity primary key,
    company_id bigint not null references companies(id),
    state text not null check (state in ('ACTIVE','PAUSED','CANCELED','DONE')),
    created_at timestamptz not null default now()
);
create unique index loja_batch_open_company on loja_batch_jobs(company_id)
    where state in ('ACTIVE','PAUSED');
create index loja_batch_company_history on loja_batch_jobs(company_id,id desc);
create table loja_batch_items (
    job_id bigint not null references loja_batch_jobs(id) on delete cascade,
    product_id bigint not null,
    reference text not null,
    state text not null check (state in ('PENDING','RUNNING','PUBLISHED','SKIPPED','FAILED','CANCELED')),
    reason text,
    next_attempt timestamptz not null default now(),
    lease_until timestamptz,
    claim uuid,
    primary key (job_id,product_id)
);
create index loja_batch_due on loja_batch_items(job_id,state,next_attempt,product_id);
create table loja_request_gate (
    store_key text primary key,
    next_request timestamptz not null,
    blocked_until timestamptz not null default '-infinity'
);

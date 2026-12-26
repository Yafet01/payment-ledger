-- The fake provider's own books. The ledger must never read this schema: it only knows what it hears over HTTP.
create schema provider;

create table provider.collection (
    tx_id      uuid primary key default gen_random_uuid(),
    account    uuid not null,
    reference  uuid unique,           -- empty for money that arrived without a request
    behaviour  text not null,
    amount     bigint not null check (amount > 0),   -- what the customer really paid
    fee        bigint not null check (fee >= 0),
    result     text not null check (result in ('SUCCESSFUL', 'FAILED')),
    settles_at timestamptz not null,
    created_at timestamptz not null default now()
);
create index on provider.collection (account);

create table provider.callback (
    id      bigint generated always as identity primary key,
    body    text not null,
    send_at timestamptz not null,
    created_at timestamptz not null default now()
);
create index on provider.callback (send_at);

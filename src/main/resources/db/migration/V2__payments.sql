-- Payments, everything the provider told us about them, and what needs a person.

create table payment (
    id              uuid primary key default gen_random_uuid(),  -- also the reference we give the provider
    sandbox_id      uuid not null references sandbox on delete cascade,
    idempotency_key text not null check (length(idempotency_key) between 1 and 100),
    amount          bigint not null check (amount > 0),
    payer           text not null,
    state           text not null default 'CREATED'
        check (state in ('CREATED', 'PENDING', 'UNKNOWN', 'SUCCEEDED', 'FAILED', 'REVIEW')),
    -- The payment row is its own outbox: saving it also saves the promise to call the provider.
    next_check_at   timestamptz default now(),
    attempts        int not null default 0,
    created_at      timestamptz not null default now(),
    unique (sandbox_id, idempotency_key),
    unique (id, sandbox_id)
);
create index on payment (next_check_at) where next_check_at is not null;

create table provider_event (
    id             bigint generated always as identity primary key,
    sandbox_id     uuid not null references sandbox on delete cascade,
    payment_id     uuid references payment on delete cascade,
    source         text not null check (source in ('request', 'callback', 'status_check', 'statement')),
    status         text not null,
    amount         bigint,
    outcome        text not null,
    body           text,        -- a callback exactly as it arrived
    body_hash      text,
    times_received int not null default 1,
    received_at    timestamptz not null default now(),
    unique (sandbox_id, body_hash)
);
create index on provider_event (payment_id);

create table recon_run (
    id               bigint generated always as identity primary key,
    sandbox_id       uuid not null references sandbox on delete cascade,
    started_at       timestamptz not null,
    statement_lines  int not null,
    ledger_balance   bigint,
    provider_balance bigint not null
);
create index on recon_run (sandbox_id);

create table review_item (
    id         bigint generated always as identity primary key,
    sandbox_id uuid not null references sandbox on delete cascade,
    run_id     bigint references recon_run on delete cascade,  -- empty when a callback or check raised it
    subject    text not null,                                  -- our payment, or the provider's transaction
    reason     text not null,
    action     text not null,                                  -- what the system did about it
    needs_person boolean not null,
    created_at timestamptz not null default now(),
    unique (sandbox_id, subject, reason)
);

create table statement_line (
    id             bigint generated always as identity primary key,
    sandbox_id     uuid not null references sandbox on delete cascade,
    provider_tx_id uuid not null,
    reference      uuid,
    amount         bigint not null check (amount > 0),
    fee            bigint not null check (fee >= 0),
    unique (sandbox_id, provider_tx_id),
    unique (id, sandbox_id)
);

alter table journal_entry
    add column payment_id uuid,
    add column statement_line_id bigint,
    add foreign key (payment_id, sandbox_id) references payment (id, sandbox_id),
    add foreign key (statement_line_id, sandbox_id) references statement_line (id, sandbox_id),
    drop constraint journal_entry_kind_check,
    add constraint journal_entry_kind_check check (kind in ('settlement', 'fee', 'suspense', 'correction'));

-- One payment settles once, and one statement line is booked once, whatever the code does.
create unique index one_entry_per_payment on journal_entry (payment_id, kind) where kind <> 'correction';
create unique index one_entry_per_line on journal_entry (statement_line_id, kind);

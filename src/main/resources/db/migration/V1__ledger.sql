-- The ledger. Its rules live here, not in Java, so no code path can get around them by accident.

create table sandbox (
    id         uuid primary key default gen_random_uuid(),
    created_at timestamptz not null default now(),
    expires_at timestamptz not null default now() + interval '24 hours'
);

create table account (
    id         bigint generated always as identity primary key,
    sandbox_id uuid not null references sandbox on delete cascade,
    code       text not null check (code in ('provider_float', 'merchant_payable', 'fees', 'suspense')),
    -- shortcut: one currency, so an entry cannot mix two; add a per-currency balance check before allowing more
    currency   text not null default 'UGX' check (currency = 'UGX'),
    unique (sandbox_id, code),
    unique (id, sandbox_id)
);

create table journal_entry (
    id         bigint generated always as identity primary key,
    sandbox_id uuid not null references sandbox on delete cascade,
    kind       text not null check (kind in ('settlement', 'fee', 'suspense')),
    created_at timestamptz not null default now(),
    created_tx xid8 not null default pg_current_xact_id(),
    unique (id, sandbox_id)
);
create index on journal_entry (sandbox_id);

create table posting (
    id         bigint generated always as identity primary key,
    sandbox_id uuid not null references sandbox on delete cascade,
    entry_id   bigint not null,
    account_id bigint not null,
    amount     bigint not null check (amount <> 0),  -- minor units; UGX has no decimals
    -- both sides of a posting must belong to its own sandbox
    foreign key (entry_id, sandbox_id) references journal_entry (id, sandbox_id),
    foreign key (account_id, sandbox_id) references account (id, sandbox_id)
);
create index on posting (entry_id);
create index on posting (account_id);
create index on posting (sandbox_id);

-- Rule 1: every entry has postings and they sum to zero, checked at commit.
create function check_entry_balances() returns trigger language plpgsql as $$
declare
    entry bigint;
    lines int;
    total numeric;
begin
    if tg_table_name = 'journal_entry' then
        entry := new.id;
    else
        entry := new.entry_id;
    end if;
    select count(*), coalesce(sum(amount), 0) into lines, total from posting where entry_id = entry;
    if lines = 0 or total <> 0 then
        raise exception 'journal entry % does not balance: % postings, total %', entry, lines, total
            using errcode = 'check_violation';
    end if;
    return null;
end $$;

create constraint trigger entry_balances after insert on journal_entry
    deferrable initially deferred for each row execute function check_entry_balances();
create constraint trigger entry_balances after insert on posting
    deferrable initially deferred for each row execute function check_entry_balances();

-- Rule 2: an entry is closed once its transaction commits, so even a balanced pair cannot be added later.
create function refuse_late_posting() returns trigger language plpgsql as $$
begin
    if exists (select from journal_entry where id = new.entry_id and created_tx <> pg_current_xact_id()) then
        raise exception 'journal entry % is closed', new.entry_id using errcode = 'restrict_violation';
    end if;
    return new;
end $$;

create trigger entry_closed before insert on posting
    for each row execute function refuse_late_posting();

-- Rule 3: history is never edited. Rows leave only with their whole sandbox, and only after it expires.
create function refuse_change() returns trigger language plpgsql as $$
begin
    raise exception '% rows cannot be changed (%)', tg_table_name, lower(tg_op) using errcode = 'restrict_violation';
end $$;

create function refuse_delete() returns trigger language plpgsql as $$
begin
    -- in a cascade from the sandbox, the sandbox row is already gone
    if exists (select from sandbox where id = old.sandbox_id) then
        raise exception '% rows cannot be deleted', tg_table_name using errcode = 'restrict_violation';
    end if;
    return old;
end $$;

create function refuse_live_sandbox_delete() returns trigger language plpgsql as $$
begin
    if old.expires_at > now() then
        raise exception 'sandbox % has not expired', old.id using errcode = 'restrict_violation';
    end if;
    return old;
end $$;

create trigger no_change before update or truncate on sandbox       execute function refuse_change();
create trigger no_change before update or truncate on account       execute function refuse_change();
create trigger no_change before update or truncate on journal_entry execute function refuse_change();
create trigger no_change before update or truncate on posting       execute function refuse_change();

create trigger no_delete before delete on account       for each row execute function refuse_delete();
create trigger no_delete before delete on journal_entry for each row execute function refuse_delete();
create trigger no_delete before delete on posting       for each row execute function refuse_delete();
create trigger expired_only before delete on sandbox    for each row execute function refuse_live_sandbox_delete();

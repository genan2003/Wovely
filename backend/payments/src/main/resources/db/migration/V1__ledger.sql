-- Double-entry ledger (PLAN.md 8.4, ADR 0010). Amounts are whole RON cents.
-- The rules live here so that no bug in the application can break them:
--   * every entry balances (its postings sum to zero) and can never be changed;
--   * an account's balance only moves through postings;
--   * users can't spend money they don't have, and an order can't give back more than it holds.

CREATE TABLE accounts (
    id            bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    kind          text        NOT NULL CHECK (kind IN ('AVAILABLE', 'ESCROW', 'TOPUP_CLEARING', 'FEES', 'MIGRATION_ADJUSTMENT')),
    owner_id      text        NOT NULL,   -- AVAILABLE: user id; ESCROW: order id; otherwise 'platform'
    balance_cents bigint      NOT NULL DEFAULT 0,
    created_at    timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT accounts_kind_owner UNIQUE (kind, owner_id)
);

INSERT INTO accounts (kind, owner_id)
VALUES ('TOPUP_CLEARING', 'platform'), ('FEES', 'platform'), ('MIGRATION_ADJUSTMENT', 'platform');

-- One row per request that changed something: a repeat finds its key here and gets the stored answer.
CREATE TABLE operations (
    operation_key text PRIMARY KEY CHECK (length(operation_key) BETWEEN 1 AND 300),
    request       text        NOT NULL,   -- what was asked, to tell a repeat from a reused key
    answer        text,
    created_at    timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE entries (
    id            bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    operation_key text        NOT NULL REFERENCES operations,
    type          text        NOT NULL CHECK (type IN ('TOP_UP', 'PAYMENT', 'PAYOUT', 'REFUND', 'PAYOUT_REVERSAL', 'ADJUSTMENT')),
    order_id      text,
    description   text,
    imported      boolean     NOT NULL DEFAULT false,   -- replayed from the old MongoDB wallet
    occurred_at   timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX entries_order ON entries (order_id) WHERE order_id IS NOT NULL;

CREATE TABLE postings (
    id                  bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    entry_id            bigint NOT NULL REFERENCES entries,
    account_id          bigint NOT NULL REFERENCES accounts,
    amount_cents        bigint NOT NULL CHECK (amount_cents <> 0),   -- + into the account, - out of it
    balance_after_cents bigint NOT NULL,                             -- filled in by the trigger below
    CONSTRAINT postings_once_per_account UNIQUE (entry_id, account_id)
);
CREATE INDEX postings_account ON postings (account_id, id DESC);

-- What an order's money did; its escrow balance is always paid - refunded - released.
CREATE TABLE order_payments (
    order_id       text PRIMARY KEY,
    order_number   text,
    buyer_id       text,     -- unknown when an order is voided before its hold arrives
    seller_id      text,
    paid_cents     bigint      NOT NULL DEFAULT 0 CHECK (paid_cents >= 0),
    refunded_cents bigint      NOT NULL DEFAULT 0 CHECK (refunded_cents >= 0),
    released_cents bigint      NOT NULL DEFAULT 0 CHECK (released_cents >= 0),
    status         text        NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN', 'VOIDED')),
    created_at     timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT order_payments_within_paid CHECK (refunded_cents + released_cents <= paid_cents)
);

-- A posting moves its account's balance and records the result, so the two can't disagree.
CREATE FUNCTION apply_posting() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    account_kind text;
    entry_type   text;
    is_import    boolean;
BEGIN
    SELECT type, imported INTO entry_type, is_import FROM entries WHERE id = NEW.entry_id;
    UPDATE accounts SET balance_cents = balance_cents + NEW.amount_cents WHERE id = NEW.account_id
        RETURNING balance_cents, kind INTO NEW.balance_after_cents, account_kind;
    IF NEW.amount_cents < 0 AND NEW.balance_after_cents < 0 AND (
            account_kind = 'ESCROW'
            OR (account_kind = 'AVAILABLE' AND entry_type <> 'PAYOUT_REVERSAL' AND NOT is_import)) THEN
        RAISE EXCEPTION 'insufficient funds in % account %', account_kind, NEW.account_id
            USING ERRCODE = 'check_violation', CONSTRAINT = 'insufficient_funds';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER postings_apply BEFORE INSERT ON postings FOR EACH ROW EXECUTE FUNCTION apply_posting();

-- Balances move only from inside apply_posting (a nested trigger), never by a direct statement.
CREATE FUNCTION guard_balance() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    before bigint := 0;
BEGIN
    IF TG_OP = 'UPDATE' THEN
        before := OLD.balance_cents;
    END IF;
    IF pg_trigger_depth() < 2 AND NEW.balance_cents <> before THEN
        RAISE EXCEPTION 'only postings may change a balance' USING ERRCODE = 'check_violation';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER accounts_guard BEFORE INSERT OR UPDATE ON accounts FOR EACH ROW EXECUTE FUNCTION guard_balance();

-- Checked at commit, when all postings of the entry are there.
CREATE FUNCTION check_entry_balances() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    entry bigint;
    total numeric;
    n     integer;
BEGIN
    IF TG_TABLE_NAME = 'entries' THEN
        entry := NEW.id;
    ELSE
        entry := NEW.entry_id;
    END IF;
    SELECT coalesce(sum(amount_cents), 0), count(*) INTO total, n FROM postings WHERE entry_id = entry;
    IF total <> 0 OR n < 2 THEN
        RAISE EXCEPTION 'entry % does not balance (% postings, sum %)', entry, n, total USING ERRCODE = 'check_violation';
    END IF;
    RETURN NULL;
END $$;
CREATE CONSTRAINT TRIGGER entries_balance AFTER INSERT ON entries
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION check_entry_balances();
CREATE CONSTRAINT TRIGGER postings_balance AFTER INSERT ON postings
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION check_entry_balances();

CREATE FUNCTION refuse_change() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION '% is append-only: post a correcting entry instead', TG_TABLE_NAME USING ERRCODE = 'check_violation';
END $$;
CREATE TRIGGER entries_append_only BEFORE UPDATE OR DELETE OR TRUNCATE ON entries
    FOR EACH STATEMENT EXECUTE FUNCTION refuse_change();
CREATE TRIGGER postings_append_only BEFORE UPDATE OR DELETE OR TRUNCATE ON postings
    FOR EACH STATEMENT EXECUTE FUNCTION refuse_change();

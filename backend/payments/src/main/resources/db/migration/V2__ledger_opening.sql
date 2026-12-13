-- The ledger starts closed: nobody can use it until core has handed over the old MongoDB wallets (PLAN.md 8.4).
-- Otherwise a top-up made during the import would mix with balances that are only half there.
CREATE TABLE ledger_state (
    single    boolean PRIMARY KEY DEFAULT true CHECK (single),   -- one row
    opened_at timestamptz                                        -- null: closed
);
INSERT INTO ledger_state DEFAULT VALUES;

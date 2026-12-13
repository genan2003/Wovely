package com.wovely.payments.services;

import org.springframework.dao.DataAccessResourceFailureException;

/**
 * The old wallets aren't imported yet. Treated like a database that is away: requests get 503 "try again" and refund
 * instructions wait, because both will work as soon as the import is done.
 */
public class LedgerClosedException extends DataAccessResourceFailureException {

    public LedgerClosedException() {
        super("The ledger is closed until core has imported the old wallets");
    }
}

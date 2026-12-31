-- Every new payout locks the row of its account to check this key. With the check at once, all waiting requests of one
-- account hold such a lock, and PostgreSQL has to write the list of them into every new version of the row. At the end
-- of the transaction we have changed the row ourselves, so the check costs nothing.
ALTER TABLE payout ALTER CONSTRAINT payout_account_id_fkey DEFERRABLE INITIALLY DEFERRED;

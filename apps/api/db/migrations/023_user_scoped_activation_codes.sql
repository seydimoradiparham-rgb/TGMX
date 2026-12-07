-- Activation codes are scoped to a user account; different users may be assigned
-- the same eight-digit code by an administrator. Verification always matches
-- both the account phone and that account's current unconsumed code.
DROP INDEX IF EXISTS activation_codes_code_hash_unique;

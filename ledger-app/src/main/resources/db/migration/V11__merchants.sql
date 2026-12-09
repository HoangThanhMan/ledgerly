-- Merchants: businesses that users act for, with members, a plan and API keys.

-- Platform operators, besides customers.
ALTER TABLE users DROP CONSTRAINT users_role_check;
ALTER TABLE users ADD CONSTRAINT users_role_check CHECK (role IN ('CUSTOMER', 'OPS'));

-- Every merchant has an account its money is paid out from. It belongs to the merchant, not to a user.
ALTER TABLE accounts DROP CONSTRAINT accounts_type_check;
ALTER TABLE accounts ADD CONSTRAINT accounts_type_check CHECK (type IN ('USER_WALLET', 'SYSTEM', 'MERCHANT_PAYOUT'));

CREATE TABLE merchants (
    id                UUID        PRIMARY KEY DEFAULT uuidv7(),
    name              TEXT        NOT NULL CHECK (length(name) BETWEEN 1 AND 100),
    plan              TEXT        NOT NULL DEFAULT 'FREE' CHECK (plan IN ('FREE', 'PRO')),
    payout_account_id UUID        NOT NULL UNIQUE REFERENCES accounts (id),
    created_at        TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- Who acts for a merchant, and as what. A user may be a member of several merchants.
CREATE TABLE memberships (
    merchant_id UUID        NOT NULL REFERENCES merchants (id),
    user_id     UUID        NOT NULL REFERENCES users (id),
    role        TEXT        NOT NULL CHECK (role IN ('OWNER', 'STAFF')),
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (merchant_id, user_id)
);
CREATE INDEX memberships_user_id ON memberships (user_id);

-- Keys a merchant's servers call the API with: ldg_<prefix>_<secret>. Only a hash of the secret is kept.
CREATE TABLE api_keys (
    id          UUID        PRIMARY KEY DEFAULT uuidv7(),
    merchant_id UUID        NOT NULL REFERENCES merchants (id),
    name        TEXT        NOT NULL CHECK (length(name) BETWEEN 1 AND 100),
    prefix      TEXT        NOT NULL UNIQUE CHECK (prefix ~ '^[a-z0-9]{8}$'),
    secret_hash BYTEA       NOT NULL CHECK (length(secret_hash) = 32),        -- SHA-256
    scopes      TEXT[]      NOT NULL,
    created_by  UUID        NOT NULL REFERENCES users (id),
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    revoked_at  TIMESTAMPTZ
);
CREATE INDEX api_keys_merchant_id ON api_keys (merchant_id);

-- A transaction sees and writes the keys of one merchant only: the one it names with
-- set_config('app.merchant_id', <id>, true). A transaction that names none sees no key at all. Once a connection has
-- named a merchant, the setting reads as '' after the transaction, hence NULLIF: '' must hide every row, not fail.
ALTER TABLE api_keys ENABLE ROW LEVEL SECURITY;
CREATE POLICY api_keys_of_the_merchant ON api_keys
    USING (merchant_id = NULLIF(current_setting('app.merchant_id', true), '')::uuid)
    WITH CHECK (merchant_id = NULLIF(current_setting('app.merchant_id', true), '')::uuid);

-- Authenticating a request by its API key finds the key before anyone knows the merchant. This function, which runs
-- as the owner of the table, finds the one key with a given prefix and nothing else.
CREATE FUNCTION api_key_for_prefix(key_prefix TEXT)
    RETURNS TABLE (id UUID, merchant_id UUID, secret_hash BYTEA, scopes TEXT[], revoked_at TIMESTAMPTZ)
    LANGUAGE sql STABLE SECURITY DEFINER
    SET search_path = pg_catalog, public
AS $$
    SELECT id, merchant_id, secret_hash, scopes, revoked_at FROM api_keys WHERE prefix = key_prefix
$$;
REVOKE ALL ON FUNCTION api_key_for_prefix(TEXT) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION api_key_for_prefix(TEXT) TO ledgerly_app;

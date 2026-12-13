-- Invitations to join a merchant. An owner invites an email, and the answer is the same whether or not anyone has
-- signed up with it, so inviting tells nothing about which emails are registered. The user who signs in with that
-- email accepts the invitation, and only then becomes a member. An invitation is deleted when it is accepted or
-- revoked; one past expires_at is no longer shown, and inviting the same email again replaces it.
CREATE TABLE merchant_invitations (
    id          UUID        PRIMARY KEY DEFAULT uuidv7(),
    merchant_id UUID        NOT NULL REFERENCES merchants (id),
    email       TEXT        NOT NULL CHECK (email = lower(email) AND length(email) BETWEEN 3 AND 254),
    role        TEXT        NOT NULL CHECK (role IN ('OWNER', 'STAFF')),
    invited_by  UUID        NOT NULL REFERENCES users (id),
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    expires_at  TIMESTAMPTZ NOT NULL CHECK (expires_at > created_at),
    UNIQUE (merchant_id, email)
);
-- The invitations addressed to a user, looked up by their email.
CREATE INDEX merchant_invitations_email ON merchant_invitations (email);

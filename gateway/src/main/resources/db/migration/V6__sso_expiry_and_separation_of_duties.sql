-- v0.4: people can sign in through the company's identity provider (OIDC), so an account may have
-- no toolgate token at all; and every toolgate token now expires.
ALTER TABLE account ALTER COLUMN token_hash DROP NOT NULL;
ALTER TABLE account ALTER COLUMN token_hint DROP NOT NULL;
ALTER TABLE account ALTER COLUMN token_issued_at DROP NOT NULL;
ALTER TABLE account ADD COLUMN token_expires_at TIMESTAMPTZ;
ALTER TABLE account ADD COLUMN last_sso_at TIMESTAMPTZ;

-- Who owned the agent when its call was held. That person may not approve it.
ALTER TABLE approval_request ADD COLUMN agent_owner VARCHAR(64);

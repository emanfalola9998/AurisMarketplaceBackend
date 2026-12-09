-- ─── conf/evolutions/default/7.sql ──────────────────────────────────────────
-- Pre-launch waitlist for patients. Surgeons are onboarded through the normal
-- application flow, so this table only holds prospective patients.
--
-- Emails are stored lowercased so a plain UNIQUE constraint de-duplicates
-- them. unsubscribe_token lets each person remove themselves from a link in
-- the confirmation email without having an account.

-- !Ups

CREATE TABLE waitlist_entries (
  id                 UUID        PRIMARY KEY,
  email              TEXT        NOT NULL UNIQUE,
  procedure_interest TEXT,
  city               TEXT,
  unsubscribe_token  TEXT        NOT NULL UNIQUE,
  consented_at       TIMESTAMPTZ NOT NULL,
  created_at         TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX waitlist_entries_created_at_idx ON waitlist_entries (created_at DESC);

-- !Downs

DROP TABLE waitlist_entries;

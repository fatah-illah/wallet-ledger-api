CREATE TABLE users (
    id            uuid         PRIMARY KEY DEFAULT uuidv7(),
    email         varchar(254) NOT NULL,
    password_hash varchar(255) NOT NULL,
    full_name     varchar(100) NOT NULL,
    role          varchar(16)  NOT NULL,
    created_at    timestamptz  NOT NULL DEFAULT now(),
    CONSTRAINT users_email_key       UNIQUE (email),
    -- Emails are normalised to lower case by the app; the DB enforces it so uniqueness is
    -- case-insensitive.
    CONSTRAINT users_email_lowercase CHECK (email = lower(email)),
    CONSTRAINT users_role_check      CHECK (role IN ('USER', 'ADMIN'))
);

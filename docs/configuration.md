# Configuration

Postfly is configured with environment variables. With Docker Compose, put them in `deploy/.env`,
one `NAME=value` per line.

| Variable | Default | Purpose |
|---|---|---|
| `POSTFLY_ENCRYPTION_KEY` | none, **required** | Key for encrypting stored secrets. See below. |
| `POSTFLY_DATABASE_URL` | `jdbc:postgresql://localhost:5432/postfly` | JDBC URL of the PostgreSQL database. |
| `POSTFLY_DATABASE_USERNAME` | `postfly` | Database user. |
| `POSTFLY_DATABASE_PASSWORD` | `postfly` | Database password. |

Postfly needs PostgreSQL 18 or newer. It creates and updates its tables itself on startup.

The Compose file in `deploy/` sets the database URL and user for you. There,
`POSTFLY_DATABASE_PASSWORD` is also the password the database container is created with, so
choose it before the first start.

## Encryption key

Postfly encrypts the secrets it stores in the database, such as webhook signing secrets and
the headers it sends to destinations. `POSTFLY_ENCRYPTION_KEY` is the key for that. It must be
the Base64 form of 32 random bytes. Generate one with:

```sh
openssl rand -base64 32
```

Postfly does not start without a valid key.

- **Keep the key.** Secrets encrypted with one key cannot be read with another. If you lose the
  key, you have to enter those secrets again.
- **Back it up separately from the database.** A database backup is only useful together with
  the key, and keeping them apart means a leaked backup does not expose the secrets.
- **Changing the key is not supported yet.** Use the same key on every start and on every
  instance that shares the database.

Secrets are encrypted with AES-256-GCM. Each stored value is one version byte (`1`), a random
12-byte nonce, and then the ciphertext with its 16-byte authentication tag. The version byte is
authenticated as well, as additional authenticated data.

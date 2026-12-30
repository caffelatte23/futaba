## Deploy
Copy `.env.example` to `.env.development` or `.env.production` and set `GOOGLE_CLIENT_IDS`.
Deploy looks up the D1 database by exact Worker name (`futaba-dev` for development, `futaba` for production),
creates it if missing, then applies migrations and binds the Worker to the same database.
No database ID is needed in the mode file. Local migrations (`pnpm db:local`) and `pnpm dev` use local state.

From `server/`, run `fnox exec -- pnpm --filter server deploy:development` (or `deploy:production`).
The first deploy needs all declared secrets from fnox. Existing Workers can reuse their secrets without fnox.

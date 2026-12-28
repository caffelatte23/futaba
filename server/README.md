## Deploy
From `server/`, run `fnox exec -- pnpm --filter server deploy:development` (or `deploy:production`).
The first deploy needs all declared secrets from fnox. Existing Workers can reuse their secrets without fnox.

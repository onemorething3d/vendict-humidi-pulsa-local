# pulsa-sync

Cloudflare Worker + D1 that stores one JSON document (custom modes, deletions, own colours) and the
connection log lines (newest 3000) for the Pulsa Android app on the owner's phone and tablet. Merging happens in the app (`Sync.kt`); the server
only does compare-and-set on `rev`.

- URL: `workers.dev` only (no zone route). `wrangler.toml`
- Auth: `Authorization: Bearer <SYNC_TOKEN>` (wrangler secret;
  the app reads `captures/sync-token.txt` / `captures/sync-url.txt` at build time).
- Deploy: `wrangler deploy`; schema: `wrangler d1 execute pulsa-sync --remote --file schema.sql`
- Reset data: `wrangler d1 execute pulsa-sync --remote --command "DELETE FROM state; DELETE FROM logs; DELETE FROM battery"`
- Battery log (v2.25): table `battery`, `/v1/battery` (30 days); learned watts live in the state document (`power`).
- App demo mode (`--ez demo true`) does not sync; add `--ez demoSync true` to test against the server.
- Remove: `wrangler delete pulsa-sync` and `wrangler d1 delete pulsa-sync`

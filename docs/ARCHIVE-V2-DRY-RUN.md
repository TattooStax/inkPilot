# Encrypted Studio archive v2: read-only dry run

This is an internal archive format and verifier, not a customer backup/restore feature.
The Settings export remains the explicit **plaintext v1 Studio ZIP, export-only**.
No restore button, native Telephony import, or live database write is provided.
The backup/restore beta release gate in `DEVICE-ACCEPTANCE.md` remains red.

## Envelope

The internal producer streams the same Studio table rows and retained originals as v1,
but emits a v2 manifest with `plaintext=false` inside an authenticated envelope.
The application writes no plaintext ZIP to shared storage in this path.

| Field | Encoding |
| --- | --- |
| Magic | ASCII `INKPILOT-STUDIO-2` |
| Version | big-endian 32-bit integer `2` |
| KDF work factor | big-endian 32-bit integer `600000` |
| Salt | 16 random bytes |
| Nonce prefix | 8 random bytes per archive |
| Chunk size | big-endian 32-bit integer `65536` |
| Record | big-endian 32-bit plaintext length, then AES-GCM ciphertext and 16-byte tag |

The key is 256 bits from PBKDF2-HMAC-SHA256; the cipher is AES-256-GCM with
a 128-bit tag. The nonce is the random prefix followed by the big-endian
32-bit record index. The exact header, record index, plaintext length, and
final flag are additional authenticated data. Each record is authenticated
before its plaintext reaches the dry-run parser. A zero-length authenticated
record is mandatory at the end, followed by exact EOF. Record indices cannot
wrap. The producer emits that final record only after the Studio exporter
returns successfully, including its app-lock check.

The passphrase must be at least 12 characters. It is not stored by the app.
The format has no recovery if the passphrase is lost, and it is not exposed to
staff until a recovery UX and device performance are qualified. Fresh salt
and nonce prefix are generated with `SecureRandom` for each archive.

## Dry-run bounds and scope

The verifier stages authenticated ZIP bytes **in memory only**: at most
32 MiB ZIP plaintext, 64 MiB total decompressed entries, 16 MiB per data
entry, 1 MiB manifest, 8 MiB per JSONL row, and 256 entries. It uses the
bounded backing buffer directly, avoiding a second full ZIP copy. It checks
the final ZIP directory, rejects duplicate or unsafe paths,
requires the manifest last, and compares every entry's byte count, SHA-256,
table row count and columns to the manifest. Only `studio/tables/*.jsonl`
and `studio/images/*` entries are accepted. It requires Studio schema v7 and
compares the full business table set and ordered columns against a fresh
in-memory production schema; SQLite-owned tables are excluded and an optional
platform locale table is checked separately. Archived SQL is never executed.
A v6 archive fails clearly until a separate migration path is tested.
The v2 manifest also authenticates SQLite AUTOINCREMENT high-water marks,
including IDs whose rows were deleted. The verifier checks their table names;
the staging rehearsal rejects a sequence below a retained row ID and checks
readback after applying the high-water marks.

An internal import rehearsal decodes all verified v7 rows into a fresh
**in-memory** Studio database built by production schema code. It checks
constraints, integrity, row counts, exact typed SQLite values after each
insert, and retained-original bytes, then destroys the database and wipes
staged image buffers. Operational send records and provider IDs remain inert
inside that disposable database; the report counts items needing later
reconciliation. No file or production database is replaced.
The report contains only counts, digests and schema metadata, never contact
or image contents.

These fixed memory limits deliberately exclude larger archives. This is a
security and format slice, not a general-purpose restore parser. Before any
customer use, build a bounded staging design for larger archives, a durable
operational quarantine, and fault-injected atomic live cutover/rollback tests.

## Still missing for a full recovery

Native SMS/MMS provider snapshot and import, app settings, model weights,
credentials, Android roles and permissions, and the separate local message
and scheduling journals are outside v2. No archive reader writes live state.
A full recovery must map provider IDs, quarantine ambiguous send state,
re-pair secrets, verify model bytes, and rehearse role/transaction rollback.
The old `.debug` package with a different signer needs its own migration
qualification. Do not clear it or switch roles for this dry-run.

Android recommends AES-GCM and SecureRandom; PBKDF2-HMAC-SHA256 with
600,000 iterations follows OWASP's current recommendation. The code uses
platform JCA primitives available to the app's API 26 minimum.

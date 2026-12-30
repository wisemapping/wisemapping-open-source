# Keeping the maps in an S3-compatible bucket

By default WiseMapping keeps the content of every map, and of every version in its history, in the
database (`mindmap_xml`, `mindmap_history`, `mindmap_inactive_user`). That content is most of the
database's size, of its backups and of its vacuum work. A server can keep it in an S3-compatible
bucket instead: DigitalOcean Spaces, AWS S3, Cloudflare R2 or MinIO.

**It is off by default.** With `app.storage.map-content.type: database`, nothing changes.

## What changes when it is on

- **Every new write goes to the bucket**: a new map, each save, each new version of the history, of
  any map, old ones included. The database keeps only where each content is (`storage_key`) and its
  version (`content_version`).
- **The maps already in the database move by themselves when they are used**: when the editor
  opens a map, or a save edits it, and some of its content is still in the database, it is copied
  to the bucket in the background, with its history. The request does not wait for it.
- **The maps that nobody opens** move with a job that an administrator starts from the admin
  console (see [Moving the rest](#moving-the-rest)).
- The browser never reaches the bucket. Every read still goes through the API and its permission
  checks; there are no public objects and no presigned links.

`mindmap.content_store` says where the content of each map is: `database` (or empty), `mixed` (some
of each), or `s3`.

## Settings

```yaml
app:
  storage:
    map-content:
      type: s3                # database (default) | s3
      move-on-access: true    # move a map still in the database when it is opened or edited
      move:
        threads: 2            # the background moves on access
        queue-size: 10000     # maps waiting to move; when full, a map waits for the next time it is opened
        max-requests-per-second: 100   # shared by the moves on access and the migration job
      cache-size: 52428800    # bytes of contents read from the bucket kept in memory
    s3:
      endpoint: https://nyc3.digitaloceanspaces.com
      region: us-east-1
      bucket: wisemapping-maps
      prefix: prod/           # several environments can share a bucket
      access-key: ${S3_ACCESS_KEY:}
      secret-key: ${S3_SECRET_KEY:}
      path-style: false
      allow-insecure-endpoint: false   # true only for a local MinIO over http
```

The `application.yml` of the API reads the bucket from `S3_ENDPOINT`, `S3_REGION`, `S3_BUCKET`,
`S3_PREFIX`, `S3_ACCESS_KEY` and `S3_SECRET_KEY`; turn it on with
`APP_STORAGE_MAPCONTENT_TYPE=s3`. Any other setting can be given the same way
(`APP_STORAGE_MAPCONTENT_MOVE_MAXREQUESTSPERSECOND=50`).

- Give the keys through the environment or a secret manager, never in a committed file. The API
  never logs them. With no `access-key`, the AWS SDK's default chain is used (an IAM role, for
  instance).
- The endpoint must be `https://`: the API refuses to start with `http://` unless
  `allow-insecure-endpoint` is `true`.
- The bucket can be set up while `type` stays `database`: the API then reads the contents already
  in the bucket and writes the new ones to the database.
- The API refuses to start when some rows point to a bucket and none is set up, rather than show
  those maps empty. When the bucket does not answer at startup, it logs an error and starts.

### Providers

| Provider            | `endpoint`                                   | `region`            | `path-style` |
| ------------------- | -------------------------------------------- | ------------------- | ------------ |
| DigitalOcean Spaces | `https://<region>.digitaloceanspaces.com`    | `us-east-1`         | `false`      |
| AWS S3              | empty                                        | the bucket's region | `false`      |
| Cloudflare R2       | `https://<account>.r2.cloudflarestorage.com` | `auto`              | `false`      |
| MinIO               | `http://host:9000`                           | `us-east-1`         | `true`       |

The API uses only the calls that all of them have (put, get, copy, delete, list), through the AWS
SDK for Java v2.

## The bucket

- **Private**: no public access, no public listing.
- **On DigitalOcean, a Standard Spaces bucket, not Cold Storage.** Cold Storage bills each object as
  at least 128 KiB, and a map is about 4 KB.
- **A key for this bucket only.** On Spaces, a limited-access key with read and write on this
  bucket, not a full-access key. On AWS, an IAM user or role with only `s3:GetObject`,
  `s3:PutObject`, `s3:DeleteObject` on `arn:aws:s3:::<bucket>/<prefix>*` and `s3:ListBucket` on
  that prefix. Give it no `s3:DeleteObjectVersion`, nor rights on the bucket's policy, lifecycle or
  ACLs. Add a bucket policy that refuses requests without TLS (`aws:SecureTransport` is `false`),
  and turn on Block Public Access.
- **Versioning on, with a lifecycle rule that expires old versions after 30 days.** The API never
  reads them: they are a net against a mistake or a stolen key, which can overwrite or delete but
  cannot destroy for good without `DeleteObjectVersion`. A deleted map is then fully gone after 30
  days: that is the retention to state in the privacy policy.
- **Encryption at rest is the provider's.** AWS encrypts every object by default; ask DigitalOcean
  what Spaces does. The API does not encrypt the maps, so the bucket key is as sensitive as the
  database password.

### What is in it

```
<prefix>maps/<map hash>/current/<yyyyMMdd'T'HHmmss'Z'>-<8 hex>.zip    the content of a map
<prefix>maps/<map hash>/history/<yyyyMMdd'T'HHmmss'Z'>-<8 hex>.zip    a version of its history
```

- Each object is exactly the zip that the database column held, so any unzip tool reads it.
- An object is never overwritten: a save writes a new one, and the row points to it when the
  transaction commits. The object it replaces is deleted by the sweep, 15 minutes later.
- Each version of the history has its own object, a copy made in the bucket.
- Each object carries, as metadata, only ids, times and hashes: `wm-map-id`, `wm-map-hash`,
  `wm-kind`, `wm-creator-id`, `wm-editor-id`, `wm-saved-at`, `wm-source` (`create`, `save`,
  `history`, `access`, `migration`), `wm-content-version`, `wm-format` (`1`: the zip of the
  column) and `wm-api-version`. No email, name or title: look the ids up in the database.
- Every read checks the object against its row: its version must be the row's `content_version`,
  and its `wm-map-hash` that of the map. An object that was changed, swapped or replaced by an
  older one is refused and logged. When a row still has its bytes in the database, those are served
  instead.

## Moving the rest

Two jobs in the admin console (**Jobs**), also at `POST /api/restful/admin/jobs/<id>/runs`. Both
refuse to start unless `type` is `s3`, stop after 3 hours (`max-duration-minutes`), and pick up
where the last run stopped. Neither has a schedule by default; set a `cron-expression` to run one
each night.

1. **`map-content-migration`** copies to the bucket every map whose `content_store` is not `s3`, the
   most recently edited first, with its history, then the archived maps. **The database keeps its
   copy.** It stops a run when more than 1% of a page of maps fails. About 11M rows at 100 requests
   a second take some 31 hours, so about 10 nightly runs. Run `history-cleanup` before it, so that
   versions about to be deleted are not copied.
2. **`map-content-release-database`** empties the database copy of each row whose object holds the
   same bytes, after reading it again from the bucket. A row whose object does not match is kept,
   and logged.

Until the release runs, every map still opens from the database if the bucket is turned off or
the API goes back to an earlier release.

### Turning it on is a one-way door

A release from before this feature reads only the database column. After the release job, and for
every map written while `type` is `s3`, that column is empty. Turn it on only once this release is
the oldest one you would go back to.

### Giving the disk back

Once the columns are empty, PostgreSQL reuses the space, but its files do not shrink. Run
`pg_repack` on `mindmap_xml` and `mindmap_history` to give the disk back without locking the
tables. That is an operations step, outside the API.

## Deleting

- **`map-content-sweep`** (every 15 minutes) deletes the objects that no row needs any more: a
  replaced content, a deleted map or version, a deleted account. It waits 15 minutes after a row
  stops pointing to an object, and never deletes one that a row points to again.
- **`map-content-reconcile`** (the first of each month) lists the bucket and reports the objects
  that no row points to, which a crash between an upload and its commit can leave. (When a move
  can not point its row to the object it uploaded, because the row stayed locked or the database
  failed, the object goes to the sweep instead.) It deletes nothing unless
  `app.batch.map-content-reconcile.delete` is `true`, and even then not if more than 1% of the
  objects look unreferenced, as after restoring the database from an older backup.

Neither runs on its schedule without a bucket.

## Rolling it out

1. **Deploy with it off.** Flyway runs `V5__map_content_storage.sql` at startup. Adding the columns
   changes only the catalog; the four indexes read their tables, and each blocks the writes to its
   table while it is built. On PostgreSQL 15 with 1M maps and 10M versions, the whole script took
   1.4 seconds (1.2 of them for `mindmap_history`). On a much larger or slower database, create the
   indexes beforehand with `CREATE INDEX CONCURRENTLY` (PostgreSQL) and the names in the script,
   which then finds them made. The release reads and writes the version of each content (`content_version`) from
   then on, also with the bucket off.
2. **Turn it on**: set the `S3_*` variables and `app.storage.map-content.type: s3`
   (`APP_STORAGE_MAP_CONTENT_TYPE=s3`), and restart. The log says `New map contents are kept in
   the bucket`, and an error if the bucket does not answer. New contents go to the bucket, and the
   maps people open follow.
3. **Move the rest** when it suits: `map-content-migration`, then, once you would not go back,
   `map-content-release-database` (see [Moving the rest](#moving-the-rest)).

Turning it off again (`type: database`, with the `S3_*` variables kept) keeps every map readable:
new saves go back to the column. Removing the `S3_*` variables while some rows point to the bucket
stops the API at startup, with a message that says so, instead of serving those maps empty.

### What it costs in time

Measured through the repository, each operation in a transaction of its own, against PostgreSQL 15
on the same machine, with maps of 220 topics (2.8 KB zipped). The S3 server was S3Mock on the same
machine, so the network to the bucket is missing: with Spaces in the same region, add one request
(some 20 to 60 ms, more at the p99) to a save and to an open that the cache does not have.

| p50 / p99 (ms)    | database   | bucket (S3Mock) |
| ----------------- | ---------- | --------------- |
| save              | 3.4 / 6.6  | 10.3 / 15.0     |
| open, not cached  | 1.5 / 2.0  | 4.9 / 10.6      |
| open, cached      | 1.4 / 2.1  | 2.3 / 3.5       |

The editor saves in the background, so nobody waits on a save. The upload happens before the
transaction, so no database connection waits on the bucket. To measure again, on any database or
bucket: `WM_BENCH=1 mvn test -Dtest=MapContentLatencyBench -DskipBucketTests`, with the settings in
the environment; it appends to `target/map-content-bench.txt`.

## Moving between providers

The database holds only keys, never addresses. Copy the bucket with `rclone sync`, change the
settings, restart the API, and run `rclone sync` once more for what changed in between.

## Metrics

| Metric (Prometheus)                    | What                                                          |
| -------------------------------------- | ------------------------------------------------------------- |
| `map_content_store_seconds{op}`        | the time of each call to the bucket (`put`, `get`, `copy`...) |
| `map_content_integrity_failures_total` | objects refused because they are not what their row says      |
| `map_content_fallbacks_total`          | contents served from the database because the bucket failed   |
| `map_content_moved_total{source}`      | rows moved to the bucket on access                            |
| `map_content_move_queue_size`          | maps waiting to move                                          |
| `map_content_move_dropped_total`       | maps opened that did not fit in the queue                     |

Alert on any integrity failure.

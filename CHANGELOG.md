# Changelog

All notable changes to the Wisemapping Frontend project are documented in this file.

## [Unreleased]

### 🔧 Backend (wisemapping-open-source)

#### Security & Privacy
- **Removed Collaborators Kept Receiving the Live Map**: A browser gets what the live topics of a map send as soon as its subscription is accepted, whether it joined the map's room or not. When somebody lost the access to a map (taken off it, or their account suspended or deleted), only their tabs in the room were disconnected: a connection that had subscribed to the topics without joining the room, or had left it, kept receiving every change and the text being typed, for as long as it stayed open. Every connection of that account subscribed to the map is now closed, when the access changes and in the check repeated every minute
- **Phishing Through Invitation Emails**: The title of a map and the message of an invitation went as HTML into the invitation email, sent from WiseMapping's address to any address: a map titled `<a href="…">Your session expired, sign in</a>` became a live link, and the filter of the message let `&lt;a …&gt;` through. They are now escaped, as are the names in the other emails. Each account can also send at most 100 invitation emails an hour, one per new collaborator and per change of role: a request that would go over answers `429 Too Many Requests` and changes nothing. The limit is `resilience4j.ratelimiter.instances.collaborationInviteLimiter`; a single request that invites more people than it is always refused
- **What a Public Map Showed of Its Creator and Its Past**: `GET /api/restful/maps/{id}/metadata` gave the email of the creator of a public map to anyone, without signing in, and `GET /api/restful/maps/{id}` to any signed-in user. Any signed-in user could also read the history of a public map (`/history/` and `/{id}/{hid}/document/xml`), with the versions from before it was published and what was removed before publishing it. The email (`createdBy`, `creator`, `owner`) is now only given to the people the map is shared with, and the others get the name (`creatorFullName`). The history needs the map to be shared with the caller, or the administrator: the others get `403 Forbidden`. The editor never showed the history of a public map to its visitors, so it is unaffected. **For API clients**: `createdBy`, `creator` and `owner` can be `null`
- **Maps Are Known by a Random Hash, Not by a Number**: Maps were addressed by their number in the database, so anyone could go through the public ones by counting, and see how many there were. Each map now has a random 128-bit hash, and the REST API, the live room, the emails and the web addresses use only that: `/c/maps/<hash>/edit`. The number of a map created from now on opens nothing. Links and embeds made before still work: the number of an older map redirects to its new address, for those who can see it, so older public maps can still be found by counting. Only the admin API still shows the number, next to the hash. **Breaking for API clients**: the `id` of a map is now a string, and the numeric one is not accepted; `GET /api/restful/maps/legacy/{number}` gives the new `id` of an older map. Upgrade the API and the frontend together, with the old API stopped: a map it creates has no hash until the new API starts again. **Rollback**: the previous version works on the updated database, so going back is deploying the previous API and frontend; the addresses with a hash open nothing until the upgrade is done again
- **Emails of the Collaborators of a Public Map**: `GET /api/restful/maps/{id}/collabs` gave the email of every collaborator of a public map to any signed-in user. Now only the people the map is shared with and the administrator can read it; the rest get `403 Forbidden`
- **Scripts Hidden in the Writing of a Note**: The check of the notes read the XML as it was written, so `<note text="%3Cscript%3E">` and `<note>&lt;script&gt;` passed it. It now checks each note as the editor reads it, in every save and in every live change
- **A Suspended Account Kept Editing**: An account that was suspended or deleted while it had a map open went on editing it until it closed the page. It is now disconnected at once. Who may be on each open map is also checked again every minute, and when the database does not answer that check is repeated
- **Refused Changes of Title, Description and Labels Were Saved**: `PUT /api/restful/maps/{id}/title` and `/description`, and adding or removing a label of a map, checked the permission after changing the map. The API answered `403 Forbidden`, and the change was saved anyway: a viewer could rename a map or change its description, and so could any signed-in user on a public map. The permission is now checked first, as when the map itself is saved
- **Compressed and Encrypted JWTs Rejected**: JJWT through 0.13.0, the latest release, inflates compressed tokens without a size limit (CVE-2026-142242), so a small crafted token can exhaust the heap. WiseMapping never compresses or encrypts its tokens; the token parser now accepts only signed, uncompressed tokens, so such a token is rejected before anything is inflated. The parser is also built once at startup instead of on every request. No configuration change is needed
- **Stored XSS Through the Map Document Endpoints**: `/api/restful/maps/{id}/document/xml` and `/document/xml-pub` (public, no login needed) served the map's XML as `application/xml` with no Content-Security-Policy. A map containing an XHTML-namespaced `<h:script>` ran its script on the app's origin when someone opened that URL, and the session cookie is readable from script there. Every `/api/**` response now carries `Content-Security-Policy: default-src 'none'; frame-ancestors 'none'; sandbox`, and the map document endpoints (including history versions and the admin export) send `Content-Disposition: attachment`. The editor reads them with `fetch()` and is unaffected
- **HTML Validator Bypasses**: The check that blocks scripts in saved maps was a case-sensitive substring search. It missed `<SCRIPT>`, namespaced tags (`<h:script>`), event handlers such as `onclick` and `<svg/onload>`, and `javascript:` hidden behind character references (`java&#115;cript:`) or tabs. `PUT /api/restful/maps/{id}`, which also accepts the map XML, skipped the check entirely. The check now covers these forms, rejects XHTML and SVG namespace declarations, and runs on every endpoint that stores map XML. The editor's own sanitizer still cleans notes when it displays them; this is the server-side layer. A map whose notes contain upper-case forbidden tags, event-handler attributes or an XHTML/SVG namespace can no longer be saved until that content is removed
- **Regular-Expression Denial of Service in Spam Detection**: Some spam patterns backtracked without bound on crafted input. The excessive-links check, run on every map save, took 16.7 s on 306 bytes, and other HTML and address patterns took from 2 s to 28 s on 100 KB. Any registered user could tie up the server's request threads. The excessive-links check is now a linear scan, the other patterns' repetitions are bounded, and registration checks an email's length (254 characters) before matching it. All of them now take milliseconds on 1 MB of adversarial input
- **Database Ports on All Interfaces**: The PostgreSQL, MySQL and MariaDB compose files published the database port on every network interface, and Docker-published ports bypass host firewalls such as ufw. They are now bound to `127.0.0.1`. Backups and local tools on the host keep working; reaching the database from another machine now needs an explicit change to the compose file
- **Hard-Coded JWT Signing Secret**: `application.yml` shipped a fixed `app.jwt.secret`, and the Docker images and compose files did not override it. Every installation that kept it signed sessions with the same public key, so anyone could forge a token for any account, the admin included. Startup only logged a warning. The shipped value is gone: when no secret is configured, or the old public one is, the API now generates a random secret at each startup. A secret that is not valid Base64 or decodes to fewer than 32 bytes now stops the startup instead of failing every login. **Upgrade note**: installations that never set a secret will sign users out on every restart, and several API instances behind one load balancer will reject each other's tokens. Set a fixed one with `APP_JWT_SECRET` (`openssl rand -base64 64`); the compose files and `.env.example` now pass it through. Installations that already set their own secret are unaffected
- **Account Takeover via a Case-Variant Email**: Login issued its token for the typed email lowercased, not for the account whose password it had checked. Someone who registered `ADMIN@wisemapping.org` (or `Victim@example.org`) with their own password therefore received a session for `admin@wisemapping.org` (or `victim@example.org`). The takeover needed the attacker's account to be active: immediate where `app.registration.email-confirmation-enabled` is `false`, otherwise only once the victim clicked the activation link sent to their own mailbox. The token now names the authenticated account exactly as stored. Registration and the admin user create/update endpoints also refuse an email that differs from an existing account only in case. Operators can look for pairs created before the fix with `SELECT lower(email) FROM account GROUP BY lower(email) HAVING count(*) > 1`; such a pair could have been used against the account that holds the other spelling
- **Account Takeover via an Unverified OAuth/OIDC Email**: Google and OpenID Connect logins are matched to accounts by email, and the login trusted that email even when the provider had not verified it. On an identity provider whose users can sign up or change their email without verification (e.g. Keycloak with self-registration), a user could set their email to `admin@wisemapping.org` or a victim's address and sign in as that WiseMapping account, including local password accounts. The link confirmation did not stop it: the session was issued before it. Logins are now refused unless the provider sends `email_verified: true`. **Upgrade note**: a provider that sends no `email_verified` claim (Microsoft Entra ID, for instance) is refused after upgrading. If your administrators control every email it issues, set `app.oauth.require-verified-email: false` (`APP_OAUTH_REQUIREVERIFIEDEMAIL=false`). See `doc/oidc/README.md`. Facebook login is unaffected
- **Docker Image OS Packages (nginx, OpenSSL, busybox, expat, zlib)**: Both images now run `apk upgrade` on top of the `eclipse-temurin:27-jre-alpine` base. That base is rebuilt only every few weeks, and its 2026-11-20 build still carried OpenSSL 3.5.9 (7 CVEs, mostly QUIC/X.509 denial of service), busybox 1.37.0-r31 (6), expat 2.10.0 (3) and zlib 1.3.2 (1). None is reachable through WiseMapping's own code paths in a default deployment, but every image scanner reports them. The nginx floor moves from 1.30.7 to 1.30.9, which fixes seven more nginx flaws. Two of them sit in core HTTP handling that the image's plain-HTTP config uses: CVE-2026-137663 (use-after-free when a request body is discarded) and CVE-2026-141133 (memory disclosure through `$document_root`). Pull the new image
- **NGINX2Root (CVE-2026-123007, CVE-2026-123633, CVE-2026-121810, CVE-2026-123634, CVE-2026-113425)**: The `wisemapping/wisemapping` image shipped nginx 1.30.6, which carries five critical flaws that F5 fixed on 18 November 2026. They let an unauthenticated attacker run code as the nginx worker, and a public proof-of-concept exists for CVE-2026-123007. The image's own nginx config serves plain HTTP/1.1 and enables none of the affected features (HTTP/2, HTTP/3/QUIC, the mail proxy, `resolver`), so a default deployment was not reachable. A deployment that mounts its own nginx config enabling them was. The image now installs nginx 1.30.7 from Alpine 3.24, and the build fails if only an older nginx is available. Pull the new image. The API-only image contains no nginx and is not affected
- **CVE-2026-114938 ("Java4Shell")**: A heap overflow in the JDK's AVX-512 Base64 decoder lets a crafted ~65-byte input execute code, on x86-64 CPUs with AVX-512 VBMI (Intel Ice Lake and newer, AMD Zen 4 and newer). The Java 26 runtime the images shipped carries the vulnerable code and, being out of support, gets no fix. Both images now run Java 27 and launch the JVM with `-XX:-UseBASE64Intrinsics`, which turns the vulnerable decoder off. The flag is on the `java` command line, not in `JAVA_OPTS`, so a deployment that overrides `JAVA_OPTS` keeps it. It stays until the `eclipse-temurin:27-jre-alpine` base image carries the fixed 27.0.1.1 build. Operators running the jar outside Docker on Java 17.0.6+ should upgrade the JDK (17.0.21.1, 21.0.13.1, 25.0.5.1, 27.0.1.1) or add the same flag
- **Dependency CVEs (Tomcat, Jackson, MariaDB, OpenTelemetry)**: An OSV scan of the runtime dependencies found 16 known vulnerabilities, now all fixed. Spring Boot 4.1.1 → 4.1.2 brings embedded Tomcat 11.0.24 → 11.0.27 (four critical CVEs, among them CVE-2026-65905, a DIGEST authentication bypass, and CVE-2026-65637, an HTTP/2 SNI validation bypass) and Jackson 3.1.5 → 3.1.7 (CVE-2026-68497, CVE-2026-91776, CVE-2026-91777, CVE-2026-89407 and CVE-2026-89425: parser and deserializer denial of service). The MariaDB driver moved 3.5.10 → 3.5.11 (CVE-2026-119210 and three more, triggered by a rogue database server). The OpenTelemetry BOM moved 1.66.0 → 1.68.0 (CVE-2026-118259, quadratic CPU use parsing the W3C `tracestate` header)
- **CVE-2026-45292 (OpenTelemetry)**: Aligned the whole `io.opentelemetry` family on 1.62.0 via an imported BOM. `opentelemetry-api` and `opentelemetry-extension-trace-propagators` were resolving to 1.55.0 — managed by the Spring Boot parent — which is vulnerable to unbounded memory allocation when parsing oversized W3C baggage headers. The existing version on `opentelemetry-exporter-otlp` alone did not govern the rest of the family
- **CVE-2026-71497 (jsoup)**: Updated jsoup 1.22.2 → 1.23.2. `Cleaner` could emit active markup when a custom `Safelist` permits raw-text elements. The safelist in `MindmapParser.sanitizeHtmlContent` permits no raw-text elements and flattens its result to text, so exposure was low, but the fix is a one-line pin
- **OAuth Token Encryption**: Added encryption for OAuth tokens to prevent token leakage
- **PII Removal from Logs**: Stripped personally identifiable information (email addresses, names) from server logs across the authentication and user management stack
- **Email → User ID in Logs**: Replaced email addresses in log statements with internal user IDs to prevent PII exposure in log aggregation systems
- **Metrics PII Cleanup**: Removed PII and unnecessary metadata from all metrics tracking events
- **Metrics Disabled by Default**: Disabled metrics collection by default; operators must explicitly opt in
- **Reset Password Endpoint Protection**: Strengthened authorization checks on the reset-password and logout endpoints to prevent unauthenticated access
- **Login Migration to User ID**: Refactored login session handling to reference internal user IDs rather than email addresses

#### Features
- **Timeline and Fishbone Layouts**: The XML of a map takes the layouts `timeline` and `fishbone`, and the live maps take the change to them. **Upgrade the API before the frontend**: an older API does not know them, and a map with one of them goes back to the mind map layout when it is edited in several tabs
- **Boundaries in the Maps**: A topic can have a boundary around its branch, in the new attributes `boundary`, `boundaryColor` and `boundaryText` of its XML, and the live maps take the changes of them. **Upgrade the API before the web application**: an older API refuses these changes while a map is open in several tabs
- **Sticky Notes in the Maps**: The XML of a map takes `<sticky>` elements, with a text, a colour and a position, and the live maps take the actions that change them. **Upgrade** the API before the frontend: an older API refuses those actions. An older editor drops the sticky notes of a map that it saves
- **The Maps Can Be Kept in an S3-Compatible Bucket**: The content of every map and of every version of its history was in the database, most of its size and of its backups. With `app.storage.map-content.type: s3` and `app.storage.s3`, new contents go to a bucket instead: DigitalOcean Spaces, AWS S3, Cloudflare R2 or MinIO, chosen by settings. It is off by default, and nothing changes without it. Once on, a map still in the database moves to the bucket in the background when it is opened or edited, with its history, and two jobs of the admin console move the rest (`map-content-migration`) and then empty the database copies (`map-content-release-database`). The browser never reaches the bucket, every object is checked on read against the version its row expects, and objects that no row needs are deleted by `map-content-sweep` 15 minutes later. **Upgrade note**: a release from before this one reads only the database, so turn the bucket on only once you would not go back to one. See `doc/storage/README.md`
- **The Document of a Preview**: `GET /api/restful/maps/{id}/document/preview` gives the XML of a map with only what a small picture of it shows, to whoever can read the map: no notes, links, icons, tasks nor images, and no topics more than two levels under the central one. The editor uses it to show the map that a topic links to
- **Metrics of the Maps Processed by the Scheduled Jobs**: The new counter `wisemapping.api.jobs.maps.processed` says how many maps the spam detection, the history cleanup and the migration of inactive maps went through, with the tags `job` and `result` (`clean`, `spam`, `history_removed`, `migrated`, `failed`...). The history cleanup had no metrics, and maps that failed were only in the log. As with the other metrics, it needs `app.telemetry.enabled: true`. See `doc/api-documentation/backend/telemetry/Telemetry.md`
- **Jobs in the Admin Console**: Administrators see the scheduled jobs (spam detection, suspension of spam and inactive accounts, archive of inactive maps, history cleanup), with their next run, and the runs of the last six months: who started each one, how long it took, how many items it processed and changed, and its error if it failed. A job can also be started by hand (`GET /api/restful/admin/jobs`, `GET /admin/jobs/runs`, `POST /admin/jobs/{id}/runs`); the jobs run one at a time, and never one twice at once. The runs are kept in the new table `batch_job_run`
- **A New Welcome Map**: The map a new account starts with was from years ago: it told to add a topic with Ctrl, to publish maps, and used icons that no longer exist. The new one is about what the app does today (tasks with progress, notes, emojis, images, boundaries, sticky notes, the outline, the presentation, editing together, sharing with a link, import and export), with an example of each thing that a map can hold, such as a relationship, a background, icons and a task due in a week. Its first branch is a list of first steps to tick off, and it opens at a zoom at which it fits. It is in the 13 languages
- **Spam Detection by a Trained Classifier**: Map content is now judged by an Apache OpenNLP model trained on about 5,000 maps from the last 12 months, labeled spam or legitimate, instead of the keyword, link-count and contact-detail rules. On a test set of maps from authors not seen in training it catches 97% of spam (the rules caught 28%) and flags about 3% of legitimate maps, as the rules did; it also recognizes one-topic casino brand maps, single-link pitches, and offers of escorts, drugs or medicine without prescription, which the rules missed. Most public maps with a single topic and no links were spam, so the model blocks publishing such a map whatever its title: a user who publishes a map before adding to it gets the spam message, and publishing works once the map has a few topics. The model ships in the jar (`spam/spam-model.bin`); `SpamModelTrainer` rebuilds it from labeled maps. The HTML-content and user-behavior checks and the exemption for educational email domains are unchanged. The batch spam job version moves, so its next run scans again, with the new model, every public map and every private map marked by one of the old automatic rules: a map the model clears loses its mark but stays private until its owner publishes it again. Marks set by an administrator are kept. **Upgrade note**: the settings `app.batch.spam-detection.min-nodes-exemption`, `app.batch.spam-detection.service-directory.*` and `app.batch.spam-detection.link-farm.*` are gone and ignored if present; the new `app.batch.spam-detection.classifier.*` settings can point to another model or change the threshold.
- **Robust Reset Password**: Replaced the previous reset-password flow with a secure link-based mechanism — a time-limited signed token is emailed to the user; clicking the link opens a dedicated reset form, eliminating the possibility of replay or enumeration attacks
- **Arabic Language Support**: Added Arabic (`ar`) to the supported server-side message bundles, enabling fully localized error messages and email templates for Arabic-speaking users
- **MariaDB Native Support**: Added first-class MariaDB support with the native JDBC driver and dialect, dedicated `schema-mariadb.sql` / `data-mariadb.sql` seed files, and a ready-to-run `distribution/app-mariadb/` Docker Compose overlay
- **Generic OpenID Connect Login**: Self-hosted instances can delegate sign-in to their own identity provider (Keycloak, Authentik, Authelia, Okta, Entra ID, Zitadel…) through the standard `spring.security.oauth2.client` settings under the registration id `oidc`; endpoints are discovered from `issuer-uri`. Off unless configured. The login button label comes from `app.oauth.oidc.label`. Once configured, OIDC becomes the way users sign in, so the identity provider's policies (MFA, password rules…) apply to every login ([#67](https://github.com/wisemapping/wisemapping-open-source/issues/67)): email/password login of local accounts (form and HTTP Basic), self-registration and password reset are disabled, and `/api/restful/app/config` exposes `localLoginEnabled: false` so the login page can hide the form. Accounts are created on first OIDC login; existing local accounts, the admin included, keep their maps by signing in with the same email and confirming the link once. Google, Facebook and LDAP logins are unaffected. Setup guide: `doc/oidc/README.md`
- **See Who Is on a Map, One Editor at a Time**: Opening a map now joins its live room, over native STOMP on the WebSocket `/api/ws`. The first person to enter who may edit the map becomes its editor and the others view it; they see each other's cursors and who joins or leaves. When the editor leaves, the first of the others to click "Start editing" takes over. Permissions are the same as before: someone with the viewer role never becomes the editor, and every save checks the role in the database. The editor keeps the map for 30 seconds after losing the connection, so a reload does not lose it, and gives it up after 30 idle minutes if somebody else wants it. Only collaborators of a map join its room; visitors of a public map see nobody and are seen by nobody. This replaces the lock, which was taken on the first save instead of on opening, so two people could edit the same map and one of them lost the changes. **Upgrade note**: `PUT /api/restful/maps/{id}/lock` and the `locked`, `isLocked`, `isLockedBy` and `lockedBy` fields are gone. A save while somebody else is editing answers `409 Conflict` with the new message key `MAP_BEING_EDITED` instead of `MINDMAP_IS_LOCKED`. A reverse proxy in front of WiseMapping must let WebSockets through on `/api/ws` (see `distribution/app/README.md`); without it maps still open and save, but without the live room. Rooms live in memory, as the lock did, so run a single API instance
- **Several People Edit a Map at Once**: Everybody with the editor role on a map edits it at the same time, and two tabs of one person count as two editors. While a map is open in several tabs, the API receives each change, applies it to the map with a Java model equal to the editor's, and saves it within 3 seconds. A topic somebody is writing in or dragging can not be changed by the rest until they finish. While a map is shared, `PUT /api/restful/maps/{id}/document` answers `409 Conflict`, and `GET /api/restful/maps/{id}/document/xml` tells in the `X-Map-Sequence` header which changes it has. Set `app.collaboration.several-editors: false` to keep one editor at a time. Shared maps live in memory: run a single API instance
- **The Database Updates Itself**: The API now changes the database schema by itself at startup, with Flyway, so an upgrade has no SQL to run by hand. An existing database is recognized and gets only what it lacks; a new one is created whole. **Upgrade**: back up the database first, and, if your `app.yml` was copied from `distribution/`, delete its `spring.sql.init.schema-locations` line (`classpath:schema-<database>.sql`): those files are gone, and the API does not start while the line is there. An HSQLDB file database should also drop `ddl-auto: update`. The database user needs permission to create and alter tables
- **Indexes for the History and the Collaborators of a Map**: Opening the history of a map, checking who can see it and listing the maps shared with somebody read the whole table on PostgreSQL. The API creates the indexes they lacked when it starts (migration `V3`). That blocks the writes to those two tables until each one is built, usually seconds, more with a very large history. **To avoid it on PostgreSQL**, run these before the upgrade, one at a time and outside a transaction; the migration then finds them and does nothing. If one fails, drop that index and run it again, as PostgreSQL leaves an invalid one behind:
  ```sql
  CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_mindmap_history_mindmap ON mindmap_history (mindmap_id, creation_date DESC);
  CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_collaboration_mindmap ON collaboration (mindmap_id, collaborator_id);
  CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_collaboration_collaborator ON collaboration (collaborator_id);
  ```
- **Automatic Version History**: The previous version of a map is kept in its history before a save: one every 10 minutes while it is edited, and always how it was left before a pause of 10 minutes or more
- **Compressed Map Downloads**: Map XML is sent compressed, about six times smaller on a large map

#### Bug Fixes
- **Jobs Stuck in "Running" After a Restart**: A job that a restart cut could stay as running in the admin console for good. The server closed those runs only when it started, but in a deploy the previous one is still up then, and can start another job, or record the progress of a closed one, before it stops. The runs that no server has are now looked for every minute, and shown as interrupted once 10 minutes have passed since they were requested, those already stuck included
- **Map Descriptions Over 255 Characters Failed**: On a database created before May 2026, saving a description of 256 to 512 characters failed with a database error, as its column was still `VARCHAR(255)`. The API widens it when it starts (migration `V6`); on MySQL and MariaDB that blocks the writes to the maps while the table is copied. The endpoints that change a description now also refuse one over 512 characters, as creating a map did
- **Map Titles Over 255 Characters Failed With a Database Error**: The API accepted titles of up to 512 characters, and its column holds 255. It now refuses a longer one, when a map is created, duplicated or renamed
- **Inactive Maps Skipped by the Migration**: The weekly job that moves the maps of users suspended for inactivity left some behind for users with more maps than `app.batch.inactive-mindmap-migration.mindmap-batch-size` (10 by default), and they waited for the next run. Each run now moves them all
- **Broken Links in Emails**: The link of the email that welcomes a new account led nowhere in every language but French, and the one to reset the password in Spanish. Some messages in English and French showed `{0}` instead of the name or the address
- **Themes and Backgrounds Missing From the Schema of the Maps**: `mindmap.xsd` did not list the `aurora` and `retro` themes, which the editor offers, nor the attributes of the background of a map
- **A Save No Longer Undoes One From Another Tab**: A save based on an old version of the map was refused only when somebody else had saved it since. From another tab of the same account it was accepted, and it could also undo what several people had just done together. Any save based on an old version now answers `409 Conflict`, and the editor joins both. A repeated save of what is already in the database is still accepted
- **Shared Maps That Stopped Being Saved**: Adding topics beyond the limit to a map edited by several people was accepted, and from then on nothing of that map was saved. The change is now refused. The same happened to maps whose last editor had deleted their account. A failed save is repeated after 1 to 30 seconds, not four times per second
- **Restoring a Version Keeps What It Replaces**: The last changes before going back to an old version could be missing from the history
- **A Private Map Became Public Again**: Making a map private while it was being saved could be undone by that save. A save now writes only what changed
- **Changing a Role Keeps the Person on the Map**: Giving a collaborator another role removed them and added them again: they could be disconnected, and lost the star of the map. The role now changes in place, and the email is sent afterwards
- **Slow or Stuck Rooms**: All the live rooms shared two threads with the nightly jobs, so two people waiting for the database stopped the changes of everybody. They have their own threads now, and nobody waits more than 5 seconds for a busy map
- **"Saving…" Forever**: When the database did not answer, or the map had been deleted, the browser waited without end. It now connects again, or is told that the map is gone
- **Valid Notes Refused at Random**: Two maps saved at the same moment could be refused with a note-length error, as they shared one XML parser
- **Notes and Topics Refused by Mistake**: The limit of 10 links counted those of the whole map; it is now per note. A topic or a note with a text such as "JavaScript: basics" can be saved: script addresses are refused only in links and in the HTML of the notes
- **Deep Maps Edited by Several People**: Maps with more than about 100 levels could only be edited by one person at a time. The limit is now 500
- **Deleting an Account Failed When It Was the Last Editor of a Map of Somebody Else**: It answered `500`. Those maps, and the versions that the person saved of them, are now left to the creator of the map
- **The History Was Never Cleaned Up**: The weekly job looked for maps older than two years and newer than one at the same time, so it found none. It now does what `app.batch.history-cleanup` says: a map not changed for 6 months to a year keeps its last 4 versions, and one not changed for 1 to 2 years keeps none, only the map itself. Older maps keep what they have. **The first run after the upgrade deletes the versions accumulated until now**: set `app.batch.history-cleanup.enabled` to `false` before it to keep them. The job also skipped maps while it deleted
- **Public Maps Taken as Scanned for Spam**: The first run with the trained classifier still had the fault below, and recorded every public map as scanned and clean, and cleared the marks of the older rules, before the fix was released. The batch spam job version moves to 13, so its next run scans the public maps again, the newest first. Private maps that lost their mark are not scanned: they are checked when they are published
- **Spam Batch Scanned No Map Content**: The nightly spam job read each map outside a database session, so the map's content never loaded; every map was recorded as scanned and clean without being classified, and a map that had never been scanned could not have its result stored, so it was selected again on every run. Each map is now loaded and classified in its own short transaction, one map in memory at a time, and its result is stored. The job also pages by map id instead of by offset, which skipped maps once earlier ones were scanned
- **Admin Map Deletion**: `DELETE /api/restful/admin/maps/{id}` acted on behalf of the account with id 1 instead of the admin. It deleted only maps that account had created; for any other map it removed that account's collaboration (if it had one) and left the map in place, while still answering `204`. The admin delete now removes the map and its history whoever created it
- **Deleting an Account**: A second click while the account was being deleted made it answer `500`. The deletion was also done in parts, so one that failed halfway left the account without its maps. It is now all or nothing, and a repeated request does no harm. Accounts with a label inside another one can be deleted too, and the administrator can delete accounts that have labels
- **Account Deletion with Archived Maps**: Deleting a user (from the admin console or by the user themself) failed with `500` once the inactive-user job had archived any of their maps to `mindmap_inactive_user`. Databases with a foreign key from that table to `account` refused to delete the account row. Deleting an account now also deletes the user's archived maps, and clears the user from the last-editor field of other users' archived maps
- **[#69](https://github.com/wisemapping/wisemapping-open-source/issues/69)**: Normalized database identifiers and data types across MySQL, MariaDB, PostgreSQL and HSQLDB; all JPA entity table names and the schema files are now lowercase so deployments on case-sensitive Linux filesystems behave identically to macOS/Windows
- **[#70](https://github.com/wisemapping/wisemapping-open-source/issues/70)**: Fixed the 6.0.8 Docker image failing at startup with `ModuleNotFoundError: No module named 'xmlrpclib'`; the container now uses `tini` as PID 1 with a small shell launcher instead of the broken Alpine supervisor + Python combination, removing Python from the runtime image entirely
- **OAuth2 Login in the Docker Image**: Google and Facebook login could not complete in `wisemapping/wisemapping`: nginx only proxied `/api/` to the API, so `/oauth2/authorization/{id}` and the provider callback `/login/oauth2/code/{id}` fell through to the frontend. Both paths are now proxied with the forwarded headers Spring needs to rebuild the public redirect URI
- **OAuth2 Email Case**: An OAuth2/OIDC login whose email differed only in case from an existing account (identity providers such as Entra ID return `John.Doe@Example.com`) created a second account instead of signing in to the existing one. Accounts are now matched ignoring case, and a login that matches several accounts differing only in case is refused
- **OAuth2 Missing Email Claim**: A provider that releases no `email` claim now fails the login with a log message naming the cause, instead of an unexplained `oauth_failed`
- **Docker Docs – Google Login Keys**: The Docker Hub page configured Google login with `app.security.oauth2.google.*`, keys no code reads, so following it produced no login button. It now points to the `spring.security.oauth2.client` settings and documents the `X-Forwarded-Proto` header the reverse proxy must forward for OAuth2 logins behind HTTPS
- **OAuth2 Sign-In to an Account Never Activated**: Signing in with Google, Facebook or OpenID Connect to an email registered with a password whose activation link was never opened asked to link the accounts, and the link always failed: the frontend confirms it with the session, and an account that is not active gets none, so the user read "Your current session has expired" on every attempt. Such an account now becomes the provider's account at sign-in, in one step: activated, linked, and with its password removed. The provider's verified email proves what the activation link would have; the password goes because it may have been chosen by someone who registered an email they do not own, and activating the account while still waiting for a confirmation would have made it usable in between. Active accounts are still asked to confirm the link, and an email the provider did not verify (with `app.oauth.require-verified-email: false`) activates nothing
- **Unchecked Layout on Map Creation**: `POST /api/restful/maps?layout=` copied the value into the new map's XML without checking or escaping it, so a malformed one created a map that could not be opened, or one with content the caller had not asked for. It now accepts only `mindmap`, `tree` and the new `list` layout, and answers `400` to anything else. Without the parameter the map is still a `mindmap`

#### Maintenance
- **Java 27**: Moved the build and both runtime images from Java 24 to Java 27. Java 24 stopped receiving updates in September 2025 — its `eclipse-temurin:24-jre-alpine` base image had not been rebuilt since August 2025, so neither JVM nor Alpine security patches were reaching the published containers. An interim move to Java 26 hit the same wall: 26 left support when 27 shipped and gets no fix for CVE-2026-114938. Building from source now requires JDK 27 or higher. The compiled classes had stayed on Java 17 bytecode: Spring Boot's parent compiles with `release=${java.version}` (default 17), which overrides `maven.compiler.source`/`target`, so the version is now set through `java.version`. JaCoCo moved 0.8.13 → 0.8.16 to read Java 27 class files: 0.8.13 failed to instrument every Mockito mock with `Unsupported class file major version 70`
- **ARM64 Docker Images**: Restored multi-architecture publishing — both `wisemapping/wisemapping` and the API image are now built for `linux/amd64` and `linux/arm64`, so 6.x runs natively on Apple Silicon, AWS Graviton and Raspberry Pi again. ARM64 had been dropped when the release pipeline moved to GitHub Actions, leaving 5.x as the last multi-arch release. The full-stack image builds each architecture on a native runner and merges them into a single manifest list; the API image cross-builds both under QEMU
- **Dependency Bump**: Moved every dependency to its latest stable release — Spring Boot 4.0.6 → 4.2.0 (the 4.0 line reaches end of support in December 2026; 4.2 brings Spring Security 7.2, Hibernate 7.4.15, Micrometer 1.18 and MySQL Connector/J 26.10), PostgreSQL JDBC 42.7.15, jsoup 1.24.1, Velocity 2.5, commons-validator 1.11.0, OpenTelemetry 1.69.0 and Jackson 2.23.1. The explicit MariaDB driver pin was dropped now that Spring Boot manages the fixed 3.5.11 itself. The OpenTelemetry and Jackson families are now governed by imported BOMs rather than single-artifact pins, which is what let their transitive members drift onto older, vulnerable releases
- **Toolchain & Base Images**: MySQL 8.0 → 8.4 LTS in the reference compose (8.0 reached end of life in April 2026), Qodana linter 2025.2 → 2026.2, and every GitHub Action moved to its current major (checkout v7, setup-java v6, upload-artifact v7, download-artifact v8, docker/* v4)
- **Dead Code Removal**: Cleaned up unused code paths and legacy tracking utilities

### 🎨 Frontend (wisemapping-frontend)

#### Features
- **Timeline and Fishbone Layouts**: Two new options in **Change Layout**. The timeline puts the main topics along an axis, in turns over and under it, each with its branch: for plans, roadmaps and history. The fishbone (cause and effect, or Ishikawa) has the central topic as its head, on the right, and the main topics as its bones, with their causes along each one. Dragging, the arrow keys, collapsing, the previews and the exported images work as in the other layouts, and XMind maps with a timeline or a fishbone keep it when they are imported
- **Markdown Import**: A `.md` or `.markdown` file can be imported as a map. The headings and the lists are the topics, and what is written between them their notes; checkboxes are tasks, with their priority and due date, and the links, footnotes and emojis are kept. A single first level heading is the central topic; otherwise it is the title of the document or of the map. The Markdown that WiseMapping exports can be imported back. Images are imported as links, and a text too long for one note goes on in topics added under it
- **Boundaries Around a Branch**: The new **Boundary** button of the toolbar puts a frame around a topic and all its subtopics, with a text on it, a solid, dashed or dotted line and its own colour, or that of the branch. The map makes room for it, it follows the branch as this changes, and one can be inside another. They work in the three layouts, on phones and tablets, with several people editing, and in the exported images. The clouds of FreeMind and Freeplane are imported as boundaries, and boundaries are exported as clouds, without their text
- **The Editor Toolbar Is Centred**: It is in the middle of the area of the map in any window, and its tools scroll in a very short one
- **Sticky Notes**: Notes that are free on the map, not part of its tree. The new button of the toolbar adds one in a free place near the middle of what is seen; it is dragged anywhere, grows with its text, and has its own colour. They work with undo, with several people editing, on phones and tablets, and in the previews and the exported images; the text, Markdown and FreeMind exports leave them out
- **The Jobs of the Bucket in the Admin Console**: The Jobs page names the four jobs of the maps kept in a bucket (cleanup, check, move of the maps, release of the database copies), says what each does, and what a run did, in every language
- **Video Tutorial in the Help Menu**: The help button of the maps list now links to a video that explains how to make a first mind map, in Spanish for those who use the app in Spanish and in English for the rest
- **Vietnamese**: WiseMapping is now available in Vietnamese: the site, the editor, the emails and the welcome map
- **The Try Page Shows the New Welcome Map**: `/c/maps/{id}/try` showed a map of the database, in English only. It now has its own map, the same that a new account starts with, in the language of the visitor, and needs nothing of the API. The links to it, such as `/c/maps/3/try`, keep working
- **One Place to Share a Map**: The Publish dialog is gone, and Share now has a **General access** setting: *Restricted*, only the people the map is shared with, or *Anyone with the link*, who can view it without signing in. The link and the embed code are there too. Maps that were public are now *Anyone with the link*, with the same addresses and embeds. **Search engines are now asked not to list shared maps** (`noindex`): a map that Google lists today disappears from it over time, though its link keeps working. The API and the database do not change. **Upgrade note**: an installation with its own web server configuration in front of the frontend should send `X-Robots-Tag: noindex` for `/c/maps/`, as `distribution/app/nginx.conf` now does; without it, only the page itself asks for it
- **Icon Picker Enhancements**: Added full-text search and a "Frequently Used" section to the icon picker gallery for faster icon discovery
- **AI Icons**: Added a new set of AI-themed icons to the icon panel
- **Remember Position**: Added support for remembering the last scroll/zoom position in the editor canvas
- **Two-Finger Zoom**: Improved touch-based zoom-in / zoom-out gestures on the editor canvas for a smoother trackpad and touchscreen experience
- **Login Flow Optimization**: Streamlined the post-login transition with reduced perceived latency and a more reliable handoff to the editor
- **Footer Refresh**: Updated the footer layout for better readability and consistent placement across pages
- **Registration Layout**: Refreshed the registration page layout for a cleaner first-time signup experience
- **SEO & Social Sharing Metadata**: Added `robots`, Open Graph and Twitter Card meta tags so shared WiseMapping links render rich previews on social platforms
- **Live Collaboration on a Map**: The top bar shows an avatar for each person on the map, with a pencil on the one editing, and a short label when somebody joins or leaves. Everyone's cursor moves on the map with the same avatar and colour; pointing at an avatar highlights its cursor and clicking it centres the map there. While somebody else is on the map, each change is saved as soon as it is done and the viewers get it a moment later, updating only the topics that changed
- **Everybody Edits at Once**: All the people with the editor role on a map can change it at the same time. Each change shows at once and reaches the rest a moment later; undo only takes back your own changes. While somebody writes in a topic, its note or its link, or drags it, the others see who it is and can not change it
- **Maps Save Themselves**: The Save button and its shortcut are gone. Changes are saved a few seconds after they are made, and the top bar says whether everything is saved. A save that fails is tried again until it works, and the browser asks before closing a page with unsaved changes

#### Bug Fixes
- **Deleting an Account Shows Its Progress**: The dialog gave no sign that the account was being deleted, and its buttons could be pressed again. They now wait for the answer. A message then says that the account was deleted, and counts down to the login page
- **Deleting an Account Signs Out**: The session stayed in the browser, and would have been good again for a new account with the same email
- **SVG Icon Rendering**: Fixed an issue where SVG icons in the icon gallery were not rendering all paths correctly
- **CSS Border Conflict**: Fixed a form-fieldset border-reset in `theme/index.ts` (changed `& fieldset` → `& fieldset:not(.MuiOutlinedInput-notchedOutline)`) that collided with MUI's internal notched-outline fieldset, eliminating an injection-order race condition
- **PII Log Issues**: Fixed several places where user email addresses were leaked into client-side logs
- **Console Page Loader**: Fixed a stuck loading spinner on the console page during route transitions
- **reCAPTCHA Integration**: Restored reCAPTCHA validation on the affected forms after a regression; surface clearer error logging when the challenge fails
- **Image Export Background**: Fixed export-to-image so the background renders correctly instead of appearing transparent or clipped

#### Translations
- Added Arabic (RTL) translations across the editor and webapp UI
- Added missing i18n keys for consent, registration, and reset-password flows

#### Maintenance
- **react-query v5 Migration**: Migrated from `react-query` v4 to `@tanstack/react-query` v5, including aligning all query/mutation call sites with the new API
- **Library Modernization**: Replaced several unmaintained libraries with actively maintained equivalents and upgraded the remaining frontend dependencies
- Excluded golden test files from Prettier formatting

---

## [6.0.7] - April, 2026

### 🚀 CI/CD & Release Management

#### Release Tagging
- **Automated Git Tagging**: Publishing a Docker App image via `workflow_dispatch` now automatically creates and pushes a git tag on both `wisemapping-open-source` and `wisemapping-frontend` repositories, ensuring every published image is traceable to an exact source snapshot
- **Cross-Repository Token**: Frontend tagging is performed using a scoped fine-grained PAT (`WISEMAPPING_FRONTEND_TOKEN`) with `contents: write` permission — required even within the same org, as the default `GITHUB_TOKEN` is restricted to the triggering repository
- **Release Tag in Build**: The `workflow_dispatch` tag input is forwarded to Maven as `-Dbuild.number`, so the release version is baked into the JAR at build time and visible in the Spring Boot startup banner

#### Spring Boot Startup Banner
- **Version Block**: Replaced the plain-text banner with a boxed format displaying the release tag, build date, Git branch and commit, and Spring Boot version at every startup
- **Removed POM Version**: The Maven artifact version (`x.y.z-SNAPSHOT`) is no longer shown in the banner — the release tag is the single source of version truth, defaulting to `unknown` when no tag was provided at build time

#### CORS
- **Eliminated `HandlerMappingIntrospector` Warning**: Spring Security's `.cors(Customizer.withDefaults())` was silently falling back to `HandlerMappingIntrospector` on every request because no `CorsConfigurationSource` bean existed. Added an explicit `CorsConfigurationSource` bean that mirrors the existing MVC CORS mapping, resolving the `WARN` log

### 🔧 Backend (wisemapping-open-source)

#### Bug Fixes
- **[#62](https://github.com/wisemapping/wisemapping-open-source/issues/62)**: Fixed full-stack Dockerfile missing a required layer, causing container startup failures in certain deployment configurations
- **[#63](https://github.com/wisemapping/wisemapping-open-source/issues/63)**: Strengthened `GlobalExceptionHandler` with consolidated helper methods for identifying and classifying expected exceptions, reducing noise in error logs
- **[#64](https://github.com/wisemapping/wisemapping-open-source/issues/64)**: Fixed CORS `HandlerMappingIntrospector` warning and improved the CI/CD release pipeline with automated tagging and build number propagation
- **[#65](https://github.com/wisemapping/wisemapping-open-source/issues/65)**: Fixed exception thrown during mindmap save caused by an incorrect path configuration in the Dockerfile
- **Logger Configuration**: Corrected misconfigured logger settings in `application.yml` that were producing errors at startup
- **Admin Role Check**: Fixed role prefix comparison using `startsWith` across `AccountController`, `AdminController`, `UserDetailsService`, and `MindmapServiceImpl` — previously failing for users with the `ROLE_` prefix
- **Admin Email**: Corrected admin contact email from `admin@wisemapping.com` to `admin@wisemapping.org` in documentation and README
- **User Registration Privacy**: Added mandatory privacy policy confirmation field to user registration (`RestUserRegistration`); `UserController` now enforces its presence before account creation
- **JWT Cookie Overflow**: Added an error-level log warning when a generated JWT token exceeds the maximum safe size for browser cookies, preventing silent authentication failures

#### Security
- **Hardcoded JWT Secret (Critical)**: The default JWT signing secret was committed to the public repository, allowing anyone to forge valid tokens for any user including admin — a full authentication bypass. `JwtTokenUtil` now detects the default secret at startup and forces operators to provide their own via the `APP_JWT_SECRET` environment variable
- **Security Filter Chain Separation**: Split the single `SecurityFilterChain` into two dedicated chains — a stateless chain for `/api/**` (JWT-based) and a stateful chain for web/OAuth2 endpoints — enabling independent session and authentication policies per surface

#### Features & Improvements
- **OpenTelemetry Tracing**: Added OpenTelemetry tracing dependencies to enable distributed tracing in production deployments
- **Validation Exception Handling**: `GlobalExceptionHandler` now handles `ValidationException` explicitly, returning structured error responses instead of generic 500s
- **Reduced Log Verbosity**: Lowered Tomcat request logging level to reduce noise in production logs
- **Dependency Upgrades**: Updated project dependencies to latest stable versions

### 🎨 Frontend (wisemapping-frontend)

#### Bug Fixes
- **Consent Dialog**: Fixed consent dialog failing to render correctly on initial page load

#### Features
- **Consent Management**: Replaced direct AdSense script injection with Google Funding Choices CMP integration for GDPR-compliant consent handling; subsequently refactored to a delayed AdSense loader to improve initial page load performance
- **Privacy Link**: Added privacy policy link to the application footer

#### Dependencies & Tooling
- **Vite 8**: Upgraded Vite 7 → 8 and `@vitejs/plugin-react` 5 → 6; migrated from `vite-plugin-html` to the native Vite 8 HTML transform API; replaced `vite-tsconfig-paths` with Vite's built-in `resolve.tsconfigPaths`
- **Storybook 10.3**: Updated Storybook ecosystem from 10.2 to 10.3; fixed build ordering by aliasing workspace packages directly to source
- **React & ESLint**: Updated React ecosystem packages; aligned ESLint React plugin to version 19.0.0
- **MUI**: Updated Material UI and styling dependencies including `@mui/lab`
- **Test Infrastructure**: Updated Cypress and test dependencies; fixed `afterEach` spy assertions that were crashing when spies were uninitialized
- **Linting & Formatting**: Updated ESLint, Prettier, and related tooling dependencies
- **Workspace Packages**: Migrated internal workspace cross-references to wildcard versions for easier monorepo maintenance

---

## September, 2025

### 🚀 Major Features & Enhancements

#### Theme System Overhaul
- **Dark Mode Support**: Added comprehensive dark mode support throughout the application
- **Theme Variants**: Implemented theme variant system with mandatory variant parameters for consistent theme resolution
- **New Themes**: Added Ocean theme variant with improved color schemes
- **Theme Styling**: Moved theme styles to JSON format for better maintainability and consistency
- **Font Color "None" Option**: Fixed font color "none" option to work correctly in both light and dark modes

#### Social Media Integration
- **Facebook Support**: Enabled Facebook social media integration for sharing and collaboration features

#### UI/UX Improvements
- **Look and Feel**: Significant improvements to overall application appearance and user experience
- **Relationship Styling**: Added enhanced styling options for mindmap relationships
- **Image Support**: Completed emoji-based image support implementation
- **Background Colors**: Added support for custom background colors in themes

#### Docker Distribution & Deployment
- **Full Stack Docker Image**: Added comprehensive Docker distribution with both frontend and backend in a single container
- **Multi-stage Build**: Implemented optimized multi-stage Dockerfile for efficient image building
- **All-in-One Deployment**: Created complete application deployment solution with Nginx reverse proxy
- **Container Orchestration**: Added Supervisor configuration for process management within containers
- **Production Ready**: Full stack Docker image ready for production deployment with persistent data support

### 🔧 Technical Improvements

#### Code Modernization
- **jQuery Removal**: Completed migration away from jQuery dependency
- **JavaScript Migration**: Completed .js to TypeScript migration across the codebase
- **Type Safety**: Enhanced TypeScript type safety for theme-related operations
- **Code Cleanup**: Removed unused imports, variables, and deprecated logic

#### Testing & Quality Assurance
- **Test Coverage**: Added multiple new test cases for improved code coverage
- **Linting**: Fixed various linting issues across the codebase
- **Compilation**: Resolved TypeScript compilation errors
- **Test Fixes**: Fixed and re-enabled previously failing tests

### 🐛 Bug Fixes

#### Rendering & Display
- **Render Bugs**: Fixed several rendering issues that affected mindmap display
- **Theme Selector**: Fixed theme selector background display issues
- **Image Rendering**: Fixed image rendering and event handling issues
- **Color Resolution**: Fixed color resolution issues in various theme modes

#### Analytics & Tracking
- **Analytics Events**: Improved analytics event tracking implementation
- **Topic Tracking**: Removed tracking for selected topic to improve performance and privacy

### 📦 Dependencies & Version Updates

#### Version Management
- **Version 6**: Updated application to version 6.0
- **Copyright**: Updated copyright information across the project
- **Package Updates**: Various package.json updates for consistency

### 🔄 Refactoring & Architecture

#### Theme Architecture
- **ThemeFactory**: Updated ThemeFactory.create() and createById() to require variant parameters
- **Theme Implementations**: Refactored all theme implementations (PrismTheme, EnhancedPrismTheme, DarkPrismTheme, ClassicTheme, RobotTheme)
- **Topic Styling**: Updated Topic class methods for better theme integration
- **Component Updates**: Updated all components to properly handle theme variants

#### Component Improvements
- **StandaloneActionDispatcher**: Enhanced color change methods to use Designer's current variant
- **NodePropertyBuilder**: Updated to pass variant when getting color values
- **MindplotWebComponent**: Improved theme resolution and variant handling

#### Infrastructure & Deployment
- **Docker Distribution**: Created comprehensive Docker distribution system with multiple deployment options
- **CI/CD Integration**: Updated GitHub Actions workflows for automated Docker image building and publishing
- **Multi-stage Builds**: Implemented efficient multi-stage Docker builds for both API-only and full-stack deployments
- **Container Orchestration**: Added Supervisor configuration for managing multiple processes in containers
- **Nginx Configuration**: Optimized Nginx reverse proxy setup for production deployments

### 📁 Files Modified

#### Core Theme Files
- `packages/mindplot/src/components/theme/Theme.ts`
- `packages/mindplot/src/components/theme/ThemeFactory.ts`
- `packages/mindplot/src/components/theme/DefaultTheme.ts`
- `packages/mindplot/src/components/theme/PrismTheme.ts`
- `packages/mindplot/src/components/theme/EnhancedPrismTheme.ts`
- `packages/mindplot/src/components/theme/DarkPrismTheme.ts`
- `packages/mindplot/src/components/theme/ClassicTheme.ts`
- `packages/mindplot/src/components/theme/RobotTheme.ts`

#### Component Updates
- `packages/mindplot/src/components/Topic.ts`
- `packages/mindplot/src/components/StandaloneActionDispatcher.ts`
- `packages/mindplot/src/components/DesignerActionRunner.ts`
- `packages/mindplot/src/components/MainTopic.ts`
- `packages/mindplot/src/components/ImageEmoji.ts`
- `packages/mindplot/src/components/ImageEmojiFeature.ts`
- `packages/mindplot/src/components/ConnectionLine.ts`

#### Editor Components
- `packages/editor/src/classes/model/node-property-builder/index.ts`
- Multiple editor component files updated for theme consistency

#### Docker Distribution Files
- `distribution/README.md` - Comprehensive Docker distribution documentation
- `distribution/app/Dockerfile` - Full stack multi-stage Docker build configuration
- `distribution/app/nginx.conf` - Production-ready Nginx reverse proxy configuration
- `distribution/app/supervisord.conf` - Container process management configuration
- `distribution/app/.dockerignore` - Docker build optimization
- `.github/workflows/docker-app-publish.yml` - Automated Docker image publishing workflow
- `.github/workflows/docker-api-publish.yml` - API-only Docker image publishing workflow

### 🎯 Impact Summary

This week's changes represent a major milestone in the Wisemapping Frontend project:

1. **Enhanced User Experience**: Dark mode support and improved theming provide users with better visual customization options
2. **Better Performance**: Removal of jQuery and code cleanup improve application performance
3. **Improved Maintainability**: JSON-based theme configuration and better type safety make the codebase more maintainable
4. **Social Integration**: Facebook support expands collaboration capabilities
5. **Quality Assurance**: Comprehensive testing improvements ensure more reliable functionality
6. **Production Deployment**: Docker distribution system enables easy deployment and scaling in production environments

### 🔮 Future Considerations

The theme system overhaul and dark mode implementation provide a solid foundation for:
- Additional theme variants and customization options
- Enhanced accessibility features
- Improved mobile responsiveness
- Advanced collaboration features

---

*This changelog is automatically generated based on git commit history and may be updated as new changes are merged.*

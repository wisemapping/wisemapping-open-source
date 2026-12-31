# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## What this repo is

The Spring Boot backend for WiseMapping — a REST API + persistence + auth layer that the separately-versioned frontend (`wisemapping-frontend`) consumes. Single-module Maven project under `wise-api/`. Java 27, Spring Boot 4.1.x, JPA/Hibernate.

The frontend is **not** in this repo. Local dev requires checking out `https://github.com/wisemapping/wisemapping-frontend` separately and pointing it at this API (see README "Option 2").

## Common commands

All commands below run against `wise-api/pom.xml`. The repo has no parent POM — invoke Maven with `-f wise-api/pom.xml` from the root, or `cd wise-api` first.

```sh
mvn -f wise-api/pom.xml package                  # full build (fat jar at wise-api/target/wisemapping-api.jar)
mvn -f wise-api/pom.xml package -DskipTests      # skip tests
cd wise-api && mvn spring-boot:run               # run locally on :8080 (HSQLDB in-memory by default)

# Tests (JUnit 5 via surefire)
cd wise-api && mvn test
cd wise-api && mvn test -Dtest=MindmapControllerTest                  # single class
cd wise-api && mvn test -Dtest=MindmapControllerTest#shouldCreateMap  # single method

# Run with an external config override (preferred way to point at PostgreSQL/MySQL/SMTP/etc.)
java -jar wise-api/target/wisemapping-api.jar \
  --spring.config.additional-location=path/to/app.yml

# Full stack via Docker (HSQLDB in-memory, builds fat jar first)
mvn -f wise-api/pom.xml package
docker compose up --build       # uses distribution/app-postgresql/docker-compose.yml if invoked from there

# PostgreSQL stack
cd distribution/app-postgresql && docker compose up --build
```

Default seed credentials in dev: `test@wisemapping.org` / `password`, or the administrator `admin@wisemapping.org` / `testAdmin123`.

## Building the whole project (API and frontend)

When asked to compile, build or start "the whole project", do both repositories: this one and `wisemapping-frontend`, next to it. Do not stop at the API.

### Required tools

| Tool | Version | For | Check |
| :--- | :--- | :--- | :--- |
| Git | any | Both: getting the code | `git --version` |
| JDK | 27 or later | The API: compile and run (a JRE is not enough) | `javac -version` |
| Maven | 3.x | The API: compile and test | `mvn -v`, which also has to say Java 27 or later |
| Node | 24 or later (`.nvmrc` of the frontend has the one it is developed with) | The frontend | `node -v` |
| Corepack | any | The frontend: it runs the Yarn 4 of its `package.json` | `corepack --version` |
| Google Chrome | current | Only the integration tests of the frontend | |
| Docker | current, and running | Only the image with both, and the databases of `distribution/` | `docker info` |

Not needed: Yarn (Corepack brings it; a Yarn 1 installed globally is the wrong one), a database (the API starts with HSQLDB in memory) or a web server.

```sh
# macOS (Homebrew)
brew install --cask temurin
brew install git maven node corepack
brew install --cask google-chrome docker-desktop      # optional: tests of the frontend, Docker image

# Windows (winget). Run the commands of this section in Git Bash or WSL: `APP_CONFIG_TYPE=... command` is not for cmd or PowerShell
winget install Git.Git EclipseAdoptium.Temurin.27.JDK OpenJS.NodeJS.LTS
npm install -g corepack
# Maven is not in winget: unzip it from https://maven.apache.org/download.cgi and add its bin to PATH
winget install Google.Chrome Docker.DockerDesktop     # optional
```

On Linux, take git and Maven from the packages of the distribution, the JDK from [Adoptium](https://adoptium.net/installation/linux/) (`temurin-27-jdk`) and Node from [nodejs.org](https://nodejs.org/en/download), as those of the distribution are often older; then `npm install -g corepack`. If `mvn -v` says another Java, set `JAVA_HOME` to the JDK 27.

### Commands

```sh
git clone -b develop https://github.com/wisemapping/wisemapping-frontend.git ../wisemapping-frontend   # only if it is not there

# Compile, from the root of this repository
mvn -f wise-api/pom.xml clean package               # -> wise-api/target/wisemapping-api.jar (-DskipTests to only compile)
(cd ../wisemapping-frontend && corepack yarn install --immutable && APP_CONFIG_TYPE=file:prod corepack yarn build)   # -> packages/webapp/dist

# Start, each in its own terminal: the API on :8080 and the web app on :3000
java -jar wise-api/target/wisemapping-api.jar
(cd ../wisemapping-frontend && APP_CONFIG_TYPE=file:dev corepack yarn workspace @wisemapping/webapp dev)

# Test
mvn -f wise-api/pom.xml test
(cd ../wisemapping-frontend && corepack yarn lint && corepack yarn test)   # needs Chrome, and macOS for the screenshots; test:unit does not
```

Follow these steps:

1. **Tools.** Check the required ones first, and say which are missing or too old. Ask before installing any. The optional ones only matter if their part is asked for.
2. **Repositories.** If `../wisemapping-frontend` is not there, clone it on the same branch as this one. If it is there, use it as it is: do not switch its branch, pull or discard changes, and say which branch and commit you built.
3. **Compile both.** Neither build needs the other, so they can run at the same time. Always set `APP_CONFIG_TYPE` for the frontend: without it the build works, but the app uses a mock client and never calls the API.
4. **Start both**, if asked to run or check it, in the background. If `:8080` or `:3000` is taken, do not stop what is there: tell the user.
5. **Check it through the web app**, on `:3000`, which also proves that it reaches the API: `/c/login` answers 200, and so does a `POST` to `/api/restful/authenticate` with the seed credentials (`{"email": "...", "password": "..."}`).
6. **Report** what was built and where (`wise-api/target/wisemapping-api.jar`, `packages/webapp/dist`), which tests ran, and what was skipped or failed. Stop what you started, unless the user wants to use it.

The Docker image with both clones the frontend from GitHub: it does not have the local changes of `../wisemapping-frontend`.

The same steps for people, with the values of `APP_CONFIG_TYPE` and the Docker image, are in [README.md](README.md) > "Option 2" > **Manual**. When a step of the build changes, change both.

## Configuration model

`wise-api/src/main/resources/application.yml` holds defaults for every feature. Don't edit it for environment-specific values — override via Spring's external config (`--spring.config.additional-location=...`) or environment variables. Example overlays live in `distribution/app-*/app.yml`.

Key namespaces (read `application.yml` before changing behavior):
- `spring.datasource` — defaults to embedded HSQLDB. Switch to `postgresql`/`mysql`/`mariadb` by overriding driver/url/username/password; Flyway applies the matching `db/migration/<database>` scripts, and `spring.sql.init.platform` picks the `data-*.sql` seed. Reference overlays live under `distribution/app-{postgresql,mysql,mariadb}/app.yml`.
- `spring.security.oauth2.client` — Google/Facebook OAuth2, plus a generic OpenID Connect provider under the registration id `oidc` (see `doc/oidc/README.md`); client IDs/secrets are expected to be supplied via overlay. Configuring `oidc` disables database email/password login, self-registration and password reset by design (`LocalLoginPolicy`), so every login goes through the identity provider.
- `spring.ldap` + `app.security.ldap` — LDAP auth (see `doc/ldap/README.md`). Disabled by default.
- `app.jwt` — JWT signing key + expiration (used by `JwtTokenUtil`, `JwtAuthController`).
- `app.site.*` — base URLs the API embeds in emails and OAuth redirects.
- `management.*` — Actuator, Prometheus, OpenTelemetry. Spam detection, history cleanup, and inactive-user/inactive-map cleanup are scheduled jobs configured here too.

## Architecture (big picture)

Layered Spring Boot app. Entry point: `com.wisemapping.Application`.

- **`rest/`** — `@RestController` HTTP surface. One controller per top-level resource: `AccountController`, `MindmapController`, `LabelController`, `AdminController`, `UserController`, `JwtAuthController`, `OAuth2Controller`, `AppController` (the last serves the runtime config blob the frontend consumes at `/api/restful/app/config` — including `analyticsAccount`, OAuth URLs, recaptcha, registration flag). DTOs live in `rest/model/`.
- **`service/`** — Business logic. `MindmapService` (CRUD + history + collaboration), `UserService`, `LabelService`, `MailerService`, `RecaptchaService`, `NotificationService`. The spam pipeline is a separate cluster: `SpamDetectionService`, `SpamDetectionBatchService`, `SpamUserSuspensionService`, plus strategies under `service/spam/` (`NlpSpamStrategy`, the trained content classifier; `HtmlContentStrategy`; `UserBehaviorStrategy`). History retention is implemented as a chain-of-responsibility: `HistoryCleanupHandler` → `Phase1HistoryCleanupHandler` → `Phase2HistoryCleanupHandler`, driven by `HistoryPurgeService`.
- **`security/`** — Spring Security wiring. `AuthenticationProvider` (DB) and `AuthenticationProviderLDAP` plug in based on config. JWT is the session mechanism (`JwtTokenUtil`); OAuth2 success funnels through `OAuth2AuthenticationSuccessHandler`. **Map-level authorization** is AOP-based: `MapPermissionsSecurityAdvice` + `ReadSecurityAdvise` / `UpdateSecurityAdvise` intercept service methods and enforce `MapAccessPermission` against `Collaboration`/`CollaborationRole` records. Don't bypass these by calling DAOs directly from controllers.
- **`model/`** — JPA entities (`Mindmap`, `Account`, `Collaboration`, `MindmapLabel`, `MindMapHistory`, etc.) plus enums like `CollaborationRole`, `SpamStrategyType`, `SuspensionReason`.
- **`dao/`** — Repositories.
- **`mindmap/`** — Mind-map XML domain (parsing/serializing the on-disk format, validated against `mindmap.xsd`).
- **`scheduler/`** — `@Scheduled` jobs (history purge, inactive-user/inactive-map cleanup, spam batch). They all run through `BatchJobRunner`, which records each run in `batch_job_run` and lets an administrator start one (`AdminJobController`, `/api/restful/admin/jobs`). A new job is a value of `BatchJob`, named as its settings (`app.batch.<id>`), and its work returns a `JobResult`; let its errors out, or a failed run is recorded as a good one.
- **`collaboration/`** — The live room of each map: who is there, who edits, their cursors. STOMP over `/api/ws` (`WebSocketConfig`), with the JWT checked in the `CONNECT` frame and every destination checked by `StompSecurityInterceptor`. `MapRooms` holds the rules, in memory (single API instance). One account edits at a time: it takes the *seat*, which only restricts and never grants. Every endpoint that writes map content must check the EDITOR permission and then `takeSeatToSave`, and call `announceSaved` once saved (see `MindmapController`).
- **`filter/`** — Servlet filters; `MindmapFilter` in `rest/` handles per-request map context for permission advice.
- **`listener/`**, **`metrics/`** — JPA event listeners and Micrometer metrics; OTLP + Prometheus exporters are wired in `pom.xml`.
- **`config/`** — `AppConfig` (top-level beans), `GlobalExceptionHandler` (consistent JSON error responses), `LdapProperties`.

Cross-cutting things to know:
- **Caching**: Hibernate L2 cache via EHCache (`ehcache.xml`). Adding a `@Cacheable` entity/region requires an entry there.
- **i18n**: User-facing strings live in `messages_*.properties` (resolved by Spring `MessageSource`). Email templates use Velocity (`mail/`).
- **Spam**: Detection runs both on write (`SpamDetectionService` invoked from `MindmapController`) and as a scheduled batch. Map content is judged by an Apache OpenNLP model shipped in `resources/spam/spam-model.bin` (see "Training the spam classifier" below); `disposable-email-domains.txt` is used at registration.
- **Resilience4j**: Used to circuit-break external calls (recaptcha, mail). Configured under `resilience4j.*` in `application.yml`.

## Reviewing maps for SEO spam

Labels maps as spam or legitimate, to find what the automatic detector misses or marks by mistake and to build a training set. The review is **read-only**: never mark, unmark, delete or suspend in WiseMapping without explicit approval of the exact list.

Two independent scripts (Python 3.9+, standard library only):

| Step | Script | Input | Output in `spam-review/maps/` |
| :--- | :--- | :--- | :--- |
| 1. Download | `scripts/spam_download.py --months 1` | WiseMapping admin API | `map-<id>.xml`, `.md` (compact outline, about 85% smaller) and `.json` (metadata, detector result) |
| 2. Evaluate | `scripts/spam_evaluate.py run` | The local `.md` and `.json` files | `map-<id>.label.json` and `spam-review/index.csv` |

**Download.** Fetches public maps and the maps hidden by a spam mark as one pool: the existing mark is not trusted and is only stored as metadata. Other private maps are never downloaded. It skips welcome maps that the user never changed. The admin runs it in their own terminal and types the credentials there, or pastes a JWT (accounts that sign in with Google have no password). The token stays in memory. Agents must not ask for the password or the JWT, read them from the browser, or print them. Keep the default of 4 parallel requests: this is production.

**Evaluate.** Sends each outline to an LLM through the Claude API (`ANTHROPIC_API_KEY`). It labels only maps without a label. The detector result is not sent, so it cannot influence the label. Try `--limit 20` first and check the reasons. To use labels made elsewhere, such as by an agent reading the `.md` files, write them to a JSON file and use `import`.

**Labels.** `scripts/spam_prompt.md` is the only definition of the labels and the rules to choose them; change it there. The verdict follows from the subtype:
- Spam: `business-listing`, `promo-pitch`, `disguised-backlink`, `brand-gambling`, `person-promo`, `adult-or-drugs`.
- Legitimate: `education`, `personal`, `business-work`, `resource-list`, `empty-or-template`.

Train on the verdict first; the subtypes show where a model fails and can be merged later, but not split without labeling again. Check labels with `confidence: low` by hand before training on them. The last four legitimate subtypes matter most: they are the easiest to flag by mistake.

**Files.** Nothing is deleted: an XML that changed is renamed and a replaced label is kept under `previous`. `spam-review/` ignores itself in git because it holds user content, including private data. Never commit it. A map copied into the test examples must be anonymized and renamed first, as `wise-api/src/test/resources/spam-examples/README.md` explains.

**Admin API** (`AdminController`): `GET /api/restful/admin/maps` takes `filterPublic`, `filterSpam`, `dateFilter` (months or `all`), `page` and `pageSize` (200 at most); `search` ignores `dateFilter`. `GET /admin/maps/{id}/xml` returns the content. `PUT /admin/maps/{id}/spam` with `{"isSpam": true}` marks a map; the scripts never call it.

**Training the spam classifier.** `SpamModelTrainer` (in `wise-api`) reads `spam-review/maps/` (XML, metadata and labels), splits by author 70/15/15, picks the best maxent variant and threshold on validation, reports the test set next to the previous detector's marks, then trains on every label and writes `src/main/resources/spam/spam-model.bin` and `spam-model.properties`. Commit both; the report (ids only) stays in `spam-review/training/`.
```sh
cd wise-api && mvn compile spring-boot:run \
  -Dspring-boot.run.main-class=com.wisemapping.service.spam.SpamModelTrainer \
  -Dspring-boot.run.arguments="--data=../spam-review"
```
`SpamTextFeatures` turns a map into tokens for both training and detection: change it and the model must be trained again. Bump `app.batch.spam-detection.version` after shipping a new model so the batch job rescans public maps and private maps marked by an automatic check (administrator marks are kept). The job loads each map in its own transaction because the map XML is lazy: a test transaction hides lazy-loading failures, so `SpamDetectionBatchServiceIntegrationTest` runs it without one. `SpamDetectionExamplesTest` runs the shipped model on the anonymized examples in `src/test/resources/spam-examples/<subtype>/`: every legitimate one must pass and nearly all spam must be caught. The trainer skips the maps listed in `spam-review/test-examples.json`, so the examples are never used for training.

**Known detector problems**
- The batch job never scans private maps that were not marked, so spam kept private is only caught when it is published.
- Every map with a single topic and no links scores just over the threshold, whatever its title, so publishing a newly created map is blocked until it has a few topics. About half of the spam the model catches is caught this way, not by recognizing the brand name.
- One-topic maps with only a brand-like name and no gambling word are labeled inconsistently (`brand-gambling`, `promo-pitch` or `empty-or-template`, mostly with low confidence), so the model learns them from the email-domain pattern more than from their text.
- Few labeled examples of `resource-list`, `person-promo` and `adult-or-drugs`: test results for them are not reliable yet.

## Distribution / deployment

- `distribution/api/Dockerfile` — image for the API jar.
- `distribution/app/Dockerfile` + `nginx.conf` + `supervisord.conf` — combined image (nginx serving the prebuilt frontend + the API behind it). This is what production uses.
- `distribution/app-postgresql/docker-compose.yml` — reference compose for PostgreSQL deployment, with a sample overlay at `app.yml`.

The README directs production users to the published images on Docker Hub (`wisemapping/wisemapping`) rather than building locally.

## Code conventions

Patterns observed across the existing code — match them when adding new files. These are not enforced by tooling, so they're easy to break by accident.

**License header** — every `.java` file starts with the WiseMapping Public License v1.0 block (`Copyright [2007-2025] [wisemapping]`, links to `LICENSE.md`). Copy verbatim from any existing file (e.g. `rest/MindmapController.java`). New files without it will be inconsistent and may fail review.

**Package layout & naming**
- Controllers in `rest/`, suffix `Controller`. DTOs returned/accepted by controllers live in `rest/model/` and are distinct from JPA entities in `model/` — never return entities from a controller.
- Services follow an interface + `*Impl` split (`MindmapService` / `MindmapServiceImpl`). The interface is the injection target.
- Exceptions extend `ClientException` (→ `WiseMappingException`); each carries a `MSG_KEY` constant that resolves through the message bundle (see i18n below).
- Nullability is annotated with `org.jetbrains.annotations.@NotNull` / `@Nullable` (not `jakarta.annotation`, not `javax`). Apply on parameters and return types.

**Dependency injection** — `@Autowired` field injection is the existing house style (see `MindmapServiceImpl`, `GlobalExceptionHandler`). Stay consistent within a file. Service classes are `@Service("beanName")` with an explicit qualifier name.

**Transactions** — `@Transactional` lives at the service layer (typically class-level on `*Impl`, with `Propagation.REQUIRED`). Do not put `@Transactional` on controllers or DAOs.

**Authorization** — Map-scoped operations are guarded by `@PreAuthorize` on service methods, evaluated by `MapPermissionsSecurityAdvice` against `Collaboration` records. New methods that touch a `Mindmap` must declare a `@PreAuthorize` rule; never enforce permissions inline in the controller.

**Logging** — SLF4J. Declare as `private static final Logger logger = LoggerFactory.getLogger(Foo.class);` (the field name is `logger`, not `log` or `LOG`). Use parameterized messages (`logger.warn("msg {}", id)`), never string concatenation. No `System.out` / `printStackTrace`.

**i18n (user-facing strings)**
- All messages shown to end users go through `src/main/resources/messages*.properties`. The base bundle is `messages.properties` (English defaults); per-locale files are `messages_<lang>.properties` for `ar de en es fr hi it ja pt ru uk zh zh-CN`. **Adding a new key requires updating every locale file** (English first, others can copy English until translated).
- The integration point is `ClientException` subclasses: each defines `private static final String MSG_KEY = "..."` matching a properties key, and `GlobalExceptionHandler` resolves it via `MessageSource` using the request `Locale`. To add a user-visible error, write a new `ClientException` subclass with a `MSG_KEY`, add the key to every bundle, and let the global handler render it.
- Email templates are Velocity files under `resources/mail/` and use the same bundle for substitutions. Don't hardcode strings in templates.
- Server logs and exception messages passed to other services are **not** localized — keep those English.

**Validation** — input validation belongs in `validator/` (`@Component`-based validators like `MapInfoValidator`, `HtmlContentValidator`). Throw `ValidationException` / `HtmlContentValidationException` with a `MSG_KEY` rather than returning error strings.

**SQL & schema** — the schema is managed by **Flyway**, and only by it: nobody runs SQL by hand on a database, and Hibernate never changes one (`ddl-auto` is `none` or `validate`). At startup the API runs the scripts of `src/main/resources/db/migration/{hsqldb,postgresql,mysql,mariadb}/` that the database lacks. Seed data is in `data-*.sql`. For every schema change:
- **Add a new script** `V<next number>__<what_it_does>.sql`, with the same number and name in **all four** folders; CI runs against HSQLDB but production is PostgreSQL. The MariaDB one is normally the same as the MySQL one.
- **Never edit, rename or delete a script that has been released** (`V1` is the schema from before Flyway): Flyway checks their checksums, and the API does not start on a database that ran the old text. A correction is another script.
- **Every change can be rolled back**: the version before the change must work, reading and writing, on the changed database, so that going back is only deploying it again, with no SQL and no lost data. So a script only **adds**: a new column is nullable or has a default, as the old version does not write it. What the new version stops using (a column, a table, a value) stays, and is dropped, renamed, narrowed or made `NOT NULL` by **another script in a later release**, when nobody would go back to a version that needs it. To rename or change the type of a column: add the new one and write both, then in the later release drop the old one. Rows the old version writes after a rollback must be completed when the new one comes back (`afterMigrate__map_hash.sql`). The same goes for what is stored inside a column, such as the map XML: a version first learns to read a new form, and only the next one writes it.
- **Migrate the data in the same script** (`V2__map_hash.sql` is an example), so that the new version works on a database with content as soon as it starts. MySQL and MariaDB can not roll back DDL: keep each script small.
- **Try it on a database with content** of PostgreSQL, MySQL and MariaDB (their images in Docker), start the previous version of the API on the result, and cover both in `SchemaMigrationTest`.

### Database Standards & Type Mappings
To ensure cross-platform consistency and resolve encoding/case-sensitivity issues (ref: Issue #69), follow these standards:

1.  **Naming Convention**: All table and column names must be **lowercase**. (Linux environments are case-sensitive; lowercase ensures compatibility with Hibernate's default naming strategy).
2.  **MySQL Encoding**: Always use `CHARACTER SET UTF8MB4` for MySQL tables and string columns to support emojis and international characters.
3.  **Data Type Mapping Table**:

| Logical Type | MySQL | PostgreSQL | HSQLDB | Typical Usage |
| :--- | :--- | :--- | :--- | :--- |
| **Primary Key (Auto)** | `INTEGER ... AUTO_INCREMENT` | `SERIAL` | `INTEGER ... IDENTITY` | Database IDs (Collaborator, Mindmap, etc.) |
| **Dates & Times** | `DATETIME` | `TIMESTAMP` | `DATETIME` | Creation, modification, and activation dates |
| **Booleans** | `BOOL` (TinyInt) | `BOOL` | `BOOLEAN` | Flags (isPublic, suspended, allowSendEmail) |
| **Large Text** | `MEDIUMTEXT` | `TEXT` | `LONGVARCHAR` | JSON settings, OAuth tokens, long descriptions |
| **Large Binary** | `MEDIUMBLOB` | `BYTEA` | `LONGVARBINARY` | Compressed Mindmap XML and history snapshots |
| **Standard String** | `VARCHAR(255)` | `VARCHAR(255)` | `VARCHAR(255)` | Titles, emails, names, and identifiers |

*Note: `MEDIUMTEXT`/`MEDIUMBLOB` (16MB) is preferred over `TEXT`/`BLOB` (64KB) for MySQL to prevent truncation of large mindmaps or user settings.*

**Tests** — JUnit 5 (`junit-vintage-engine` is excluded; don't import JUnit 4). Spring Boot test slices preferred over full-context tests when possible. Test class naming mirrors the SUT: `FooService` → `FooServiceTest`.

**Documenting changes** — a change is not done until it is documented.
- **Changelog**: every functional change (feature, bug fix, security fix, breaking change, behavior or configuration change an operator would notice) adds an entry under `## [Unreleased]` → `### 🔧 Backend (wisemapping-open-source)` in `CHANGELOG.md`, in the matching `Security & Privacy` / `Features` / `Bug Fixes` / `Maintenance` subsection. Follow the existing style: a bold title, then what changed and why it matters to users or operators. Pure refactors and test-only changes need no entry. Use the `update-changelog` skill to regenerate the section before a release.
- **Docs**: a change to configuration, deployment or authentication updates the doc that owns the topic (`doc/<topic>/README.md`, `distribution/<variant>/README.md`, the comments in `application.yml`). Keep one source per topic and link to it rather than copying it. `distribution/app/README.md` is the Docker Hub page: keep it short, link to the repo with absolute GitHub URLs, and paste it to Docker Hub by hand at release (no workflow syncs it).
- **Breaking changes** (removed features, config keys, migrations that need something from the operator) also need upgrade instructions in the changelog entry.

## The map model is a copy of the frontend's

`com.wisemapping.mindmap.live` is what the API edits a map with while several tabs have it open. It is a **1:1 copy of the frontend's model** (`Mindmap`, `NodeModel`, the features, `XMLSerializerTango`, `RemoteAction`), which is the source of truth: the API and every browser play the same actions, and must end with the same XML.

- **Do not change its behaviour here first.** Change `wisemapping-frontend`, then follow "The map model has a copy in Java" in its `CLAUDE.md`: it has the table of what is the copy of what, the rules of the copy, and the steps as a prompt.
- `MindmapContractTest` checks it with the cases that the frontend writes (`wise-api/src/test/resources/mindmap-contract/`, copied without changes). When it fails, the Java code is what is wrong: never edit a case.
- A bug found here is almost always in the frontend too: fix it there, write the cases again, and bring both.

## Documentation pointers

- `doc/api-documentation/` — REST API reference + backend specifics (telemetry, OpenAPI).
- `doc/concurrent-editing.md` — concurrent editing (rooms, STOMP, live saving): progress, rules agreed and next steps. Update it when a step ships or a decision changes.
- `doc/oidc/README.md` — generic OpenID Connect login (Keycloak, Authentik, Okta...).
- `doc/ldap/README.md` — LDAP setup. The `app.security.ldap` block in `application.yml` is heavily commented and is the source of truth.
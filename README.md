# WiseMapping Open Source

WiseMapping is a free, open-source, web-based mind mapping tool designed for individuals, teams, and educational institutions. It enables users to create, share, and edit mind maps together in real time, with role-based access control, facilitating brainstorming sessions, project planning, and knowledge management. Built with modern open standards technologies like SVG and React, WiseMapping provides a versatile and user-friendly platform to visualize and organize complex information effectively. The open-source codebase powers https://www.wisemapping.com, ensuring reliability and continuity in its development.

## 🎯 Capabilities

WiseMapping provides a comprehensive set of features for creating, managing and sharing mind maps.

### ✏️ Mind map editing

- **Topics & structure**: Unlimited hierarchy, drag-and-drop reordering, indent/outdent, sibling and child creation, multi-selection, copy/paste (including paste-as-child), and detached free-floating topics (`Ctrl`/`⌘` + drag to disconnect)
- **Layouts**: Radial mind map (balanced on both sides), top-down tree, or list, with one topic per row and each branch indented; switching is instant and can be undone
- **Topic styling**: Shapes (rectangle, rounded rectangle, ellipse, line, none, image), fill and border colours, border styles (solid, dashed, dotted), and font family, size, weight, style and colour
- **Connector styles**: Seven connector shapes — thin and thick curved, arc, straight and curved polyline, heartbeat and neuron — with per-branch colour overrides
- **Boundaries**: A frame around a topic and its whole branch, with an optional text, a solid, dashed or dotted line and its own colour; the layout makes room for it, and one can be inside another
- **Relationships**: Free-form connections between any two topics, with configurable colour, line type, start/end arrowheads and solid/dashed/dotted strokes
- **Sticky notes**: Free notes placed anywhere on the map, each with its colour, which grow with their text and are not part of the tree
- **Themes**: Seven built-in themes — Classic, Prism, Robot, Sunrise, Ocean, Aurora and Retro — plus light and dark mode
- **Canvas**: Configurable background colour and pattern (solid, grid, dots) with adjustable grid size and colour; pan, zoom, zoom-to-fit, two-finger/trackpad zoom, and remembered scroll and zoom position
- **Undo/redo**: Command-based undo history covering every editing action
- **Automatic saving**: Changes are saved a few seconds after they are made, and tried again if the connection fails; the top bar tells when everything is saved

### 📝 Content on topics

- **Rich-text notes**: Bold, italic, underline, strikethrough, nested bulleted and numbered lists, inline links and icons, with Markdown shortcuts while typing
- **Tasks & progress**: Turn any topic into a task with its progress, priority (1 to 9) and due date; a parent shows the average of its tasks, and finished ones can be hidden
- **Links**: Attach external URLs to any topic, or link it to another of your mind maps
- **Icons**: Searchable SVG icon gallery with a "frequently used" section, plus the full emoji set
- **Topic images**: Render a topic as an image picked from the gallery

### 🔍 Navigating & reviewing

- **Find in map**: Incremental search (`Ctrl`/`⌘` + `F`) with match-by-match navigation across every topic
- **Outline view**: See and edit the whole map as a bulleted list (`Ctrl`/`⌘` + `O`), with notes, icons, links and styles; an indented list pastes as topics
- **Presentation mode**: Present any map in full screen, one branch at a time, with no slides to prepare; it also works in shared and embedded maps
- **Links to a topic**: Copy a link that opens the map centred on one topic
- **Expand & collapse**: Per-branch collapse, expand/collapse all, and expand to a chosen depth
- **Keyboard-first editing**: Comprehensive shortcuts with an in-editor reference pane for both Windows/Linux and macOS bindings
- **Version history**: Earlier versions are kept automatically as you work; browse them and revert to any
- **Print**: Print-optimised rendering of the current map
- **Guided tours**: A short tour of the map list and the editor for new users

### 📊 Import & export

- **Import**: WiseMapping XML (`.wxml`), Freemind (`.mm`), Freeplane (`.mmx`), XMind (`.xmind`), MindManager (`.mmap`), OPML and Markdown (`.md`)
- **Export as image**: SVG, PNG, JPG and PDF
- **Export as document**: Plain text and Markdown, with tasks as a checklist
- **Export to other tools**: WiseMapping XML, Freemind and Freeplane

### 👥 Sharing & collaboration

- **Role-based sharing**: Invite collaborators per map as owner, editor or viewer, enforced by map-level permission checks on every request
- **Real-time collaboration**: Several people edit the same map at once, with live cursors and avatars; each change reaches the others a moment later, a topic somebody is writing in is held for them, and undo only takes back your own changes. See [doc/concurrent-editing.md](doc/concurrent-editing.md)
- **Share with a link**: Keep a map restricted to the people you invite, or let anyone with the link view it without an account. Search engines are asked not to list shared maps
- **Private addresses**: Each map has a long random address that cannot be guessed
- **Embed**: Show a shared map in web pages, blogs and documentation
- **Organisation**: Colour-coded labels, starred maps, filtered views (all, owned, shared, starred, public, by label), duplicate, rename, bulk delete, and per-map info

### 🔐 Accounts & administration

- **Authentication**: Database accounts, Google and Facebook OAuth2, any OpenID Connect provider ([doc/oidc](doc/oidc/README.md)), and LDAP (deprecated, use OpenID Connect instead), with JWT-based sessions
- **Account self-service**: Registration with optional reCAPTCHA, email activation, link-based password reset, and account deletion
- **Admin console**: Account management and system status pages for administrators
- **Spam & abuse controls**: Spam detection with a trained classifier, on write and as a scheduled batch, with automatic user suspension
- **Housekeeping**: Scheduled history purge plus inactive-user and inactive-map cleanup
- **Telemetry**: Micrometer metrics with Prometheus and OpenTelemetry/OTLP exporters, disabled by default and opt-in per operator

### 🌐 Platform

- **Multi-platform**: Runs in any modern browser on desktop or mobile, built on open standards (SVG, React)
- **Multi-language**: 14 UI languages — English, Spanish, French, German, Italian, Portuguese, Russian, Ukrainian, Chinese (Simplified and Traditional), Japanese, Hindi, Vietnamese and Arabic (right-to-left)
- **REST API**: Full REST API for integration and automation, documented with OpenAPI
- **Self-hosted**: Complete control over your data with on-premise deployment
- **Automatic database upgrades**: The schema is created and updated at startup with Flyway, with no SQL to run by hand
- **Supported persistence**: PostgreSQL v15+ (recommended for production), MySQL v8+ and MariaDB v11.4+ (supported for production), HSQLDB v2.7+ (development/testing only)
- **Docker deployment**: Production-ready multi-architecture (amd64 and arm64) images on [Docker Hub](https://hub.docker.com/r/wisemapping/wisemapping)
- **🆓 100% free**: Every feature, without restrictions

## Deployment (Production - Recommended)

For production deployments, follow the official Docker images and instructions on Docker Hub: `https://hub.docker.com/r/wisemapping/wisemapping`.

## Development (Local)

The following steps are intended for local development only (not production). For production, see the Deployment section above.

## Prerequisites

* Option 1 only needs Docker.
* Option 2 needs JDK 27, Maven 3, Node 24 and Corepack, or higher. Its manual steps say how to check them.

## Option 1: Quick Start with Docker Compose

The fastest way to get a full stack running is one of the reference Compose overlays under
`distribution/`. They run the published `wisemapping/wisemapping` image against a real database,
so no local build is required:

```
$ cd distribution/app-postgresql     # or app-mysql / app-mariadb
$ cp .env.example .env               # set WISEMAPPING_DATA_DIR and POSTGRES_PASSWORD in it
$ mkdir -p <WISEMAPPING_DATA_DIR>/logs
$ docker compose up -d
```

`WISEMAPPING_DATA_DIR` and the database password are mandatory — Compose fails fast if either is
unset. See `distribution/app-postgresql/README.md` for the full set of variables.

Application will start at http://localhost/c/login. You can login using *test@wisemapping.org*
with password *password*, or as an administrator with *admin@wisemapping.org* / *testAdmin123*.

## Option 2: Start Frontend and Backend API

WiseMapping is two repositories: this one (the API) and
[wisemapping-frontend](https://github.com/wisemapping/wisemapping-frontend) (the web app). Clone them
side by side, on the same branch:

```sh
git clone -b develop https://github.com/wisemapping/wisemapping-open-source.git
git clone -b develop https://github.com/wisemapping/wisemapping-frontend.git
```

Then choose how to compile them. Click one to open it:

<details>
<summary><b>🤖 Using Claude</b></summary>

<br>

With [Claude Code](https://claude.com/claude-code) installed, start it with access to both repositories:

```sh
cd wisemapping-open-source
claude --add-dir ../wisemapping-frontend
```

And ask it:

> Compile the whole project, the API and the frontend, start both and check that I can log in. Follow
> "Building the whole project" in CLAUDE.md. If a tool is missing, tell me before you install it.

It follows the steps of the manual way, and asks for your permission before it runs commands.

</details>

<details>
<summary><b>🛠️ Manual</b></summary>

#### 1. Install the tools

| Tool | Version | Check it with | Get it from |
| :--- | :--- | :--- | :--- |
| JDK | 27 or higher | `java -version` | <https://adoptium.net> |
| Maven | 3.x | `mvn -v` (it also has to say Java 27) | <https://maven.apache.org> |
| Node | 24 or higher | `node -v` | <https://nodejs.org> |
| Corepack | any | `corepack --version` | `npm install -g corepack` (recent versions of Node do not include it) |

Corepack runs the version of Yarn that the frontend needs: do not install Yarn yourself.

#### 2. Compile the API

```sh
cd wisemapping-open-source
mvn -f wise-api/pom.xml clean package        # add -DskipTests to skip the tests
```

The result is `wise-api/target/wisemapping-api.jar`.

#### 3. Compile the frontend

```sh
cd ../wisemapping-frontend
corepack yarn install --immutable
APP_CONFIG_TYPE=file:prod corepack yarn build
```

It compiles `web2d`, `mindplot`, `editor` and `webapp`, in that order. The result is
`packages/webapp/dist`, the static files of the web app.

`APP_CONFIG_TYPE` chooses the backend of the web app. **Without it everything compiles, but the app
uses sample data and never calls the API.**

| Value | The web app |
| :--- | :--- |
| `file:prod` | asks the API for its settings, at the `url` of `packages/webapp/config.prod.json`. It is `localhost:3000`: change it before you compile for another address |
| `file:dev` | has the settings of `packages/webapp/config.dev.json`, for local development |
| `remote` | has the settings given as JSON in `APP_CONFIG_JSON` |
| not set, or `file:mock` | uses sample data, with no backend |

#### 4. Start both

Each one in its own terminal:

```sh
# In wisemapping-open-source: the API, on :8080
java -jar wise-api/target/wisemapping-api.jar

# In wisemapping-frontend: the web app, on :3000
APP_CONFIG_TYPE=file:dev corepack yarn workspace @wisemapping/webapp dev
```

The API uses an in-memory HSQLDB, so it needs no database, and **the maps are lost when it stops**. To
keep them, point it at PostgreSQL, MySQL or MariaDB (see [Configuration](#configuration)).

#### 5. Check that it works

Open <http://localhost:3000/c/login> and log in with *test@wisemapping.org* / *password*, or as an
administrator with *admin@wisemapping.org* / *testAdmin123*. The web app sends `/api` to the API on
:8080, so both have to be running.

#### 6. Run the tests (optional)

```sh
mvn -f wise-api/pom.xml test                 # in wisemapping-open-source
corepack yarn lint && corepack yarn test     # in wisemapping-frontend
```

Those of the frontend need Google Chrome, and their screenshots only match on macOS.
`corepack yarn test:unit` runs without either.

#### 7. Make a Docker image with both (optional)

It only needs Docker, and not the steps before. In `wisemapping-open-source`:

```sh
docker build -f distribution/app/Dockerfile \
  --build-arg FRONTEND_BRANCH=develop --build-arg CACHEBUST=$(date +%s) -t wisemapping:local .
docker run --rm -p 80:80 wisemapping:local   # http://localhost
```

The API comes from your checkout, but the frontend is **cloned from GitHub**: changes of the frontend
that are not pushed are not in the image.

</details>

## Supportability Matrix

### Databases

* **PostgreSQL v15 or higher** (Recommended for production)
* **MySQL v8 or higher** (Supported for production)
* **MariaDB v11.4 or higher** (Supported for production)
* **Hsqldb v2.7 or higher** (Development and testing only - NOT for production)

## Configuration

WiseMapping backend is based on Spring Boot v4 and it's highly customizable. Additional documentation can be found [here](https://docs.spring.io/spring-boot/reference/features/external-config.html)

The preferred option is to extend it by overriding [application.yml](https://github.com/wisemapping/wisemapping-open-source/blob/develop/wise-api/src/main/resources/application.yml)

```
$ java -jar wise-api/target/wisemapping-api.jar --spring.config.additional-location=file:./app.yml
```

For example, this [overlay](https://github.com/wisemapping/wisemapping-open-source/blob/develop/distribution/app-postgresql/app.yml)
configures PostgreSQL as the database. Equivalent overlays for MySQL and MariaDB live alongside it
under [`distribution/`](https://github.com/wisemapping/wisemapping-open-source/tree/develop/distribution).

### Before going to production

* Run a **single API instance**: the maps that several people have open are kept in its memory.
* A reverse proxy in front of WiseMapping must let WebSockets through on `/api/ws`. Without them maps
  still open and save, but there is no real-time collaboration. See [distribution/app/README.md](distribution/app/README.md).
* **Back up the database before an upgrade**: the new version updates the schema when it starts. The
  upgrade notes of each version are in the [CHANGELOG](CHANGELOG.md).

## Members

### Founders

   * Paulo Veiga <pveiga@wisemapping.com>
   * Pablo Luna <pablo@wisemapping.com>

### Past Individual Contributors

   * Ezequiel Bergamaschi <ezequielbergamaschi@gmail.com>
   
## License

The source code is Licensed under the WiseMapping Open License, Version 1.0 (the “License”);
You may obtain a copy of the License at: [https://github.com/wisemapping/wisemapping-open-source/blob/develop/LICENSE.md](https://github.com/wisemapping/wisemapping-open-source/blob/develop/LICENSE.md)


## 📚 Documentation

- **[API Documentation](doc/api-documentation/README.md)** - Complete REST API documentation with examples
- **[Backend Documentation](doc/api-documentation/backend/README.md)** - Backend-specific documentation including telemetry and OpenAPI specs
- **[Deployment Guide](distribution/)** - Docker and deployment documentation

> This README focuses on development setup. For production, use the Deployment section above.
# Changelog

All notable changes to the Wisemapping Frontend project are documented in this file.

## [Unreleased]

### 🔧 Backend (wisemapping-open-source)

#### Security & Privacy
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
- **Robust Reset Password**: Replaced the previous reset-password flow with a secure link-based mechanism — a time-limited signed token is emailed to the user; clicking the link opens a dedicated reset form, eliminating the possibility of replay or enumeration attacks
- **Arabic Language Support**: Added Arabic (`ar`) to the supported server-side message bundles, enabling fully localized error messages and email templates for Arabic-speaking users
- **MariaDB Native Support**: Added first-class MariaDB support with the native JDBC driver and dialect, dedicated `schema-mariadb.sql` / `data-mariadb.sql` seed files, and a ready-to-run `distribution/app-mariadb/` Docker Compose overlay
- **Generic OpenID Connect Login**: Self-hosted instances can delegate sign-in to their own identity provider (Keycloak, Authentik, Authelia, Okta, Entra ID, Zitadel…) through the standard `spring.security.oauth2.client` settings under the registration id `oidc`; endpoints are discovered from `issuer-uri`. Off unless configured. The login button label comes from `app.oauth.oidc.label`. Once configured, OIDC becomes the way users sign in, so the identity provider's policies (MFA, password rules…) apply to every login ([#67](https://github.com/wisemapping/wisemapping-open-source/issues/67)): email/password login of local accounts (form and HTTP Basic), self-registration and password reset are disabled, and `/api/restful/app/config` exposes `localLoginEnabled: false` so the login page can hide the form. Accounts are created on first OIDC login; existing local accounts, the admin included, keep their maps by signing in with the same email and confirming the link once. Google, Facebook and LDAP logins are unaffected. Setup guide: `doc/oidc/README.md`

#### Bug Fixes
- **[#69](https://github.com/wisemapping/wisemapping-open-source/issues/69)**: Normalized database identifiers and data types across MySQL, MariaDB, PostgreSQL and HSQLDB; all JPA entity table names and the schema files are now lowercase so deployments on case-sensitive Linux filesystems behave identically to macOS/Windows
- **[#70](https://github.com/wisemapping/wisemapping-open-source/issues/70)**: Fixed the 6.0.8 Docker image failing at startup with `ModuleNotFoundError: No module named 'xmlrpclib'`; the container now uses `tini` as PID 1 with a small shell launcher instead of the broken Alpine supervisor + Python combination, removing Python from the runtime image entirely
- **OAuth2 Login in the Docker Image**: Google and Facebook login could not complete in `wisemapping/wisemapping`: nginx only proxied `/api/` to the API, so `/oauth2/authorization/{id}` and the provider callback `/login/oauth2/code/{id}` fell through to the frontend. Both paths are now proxied with the forwarded headers Spring needs to rebuild the public redirect URI
- **OAuth2 Email Case**: An OAuth2/OIDC login whose email differed only in case from an existing account (identity providers such as Entra ID return `John.Doe@Example.com`) created a second account instead of signing in to the existing one. Accounts are now matched ignoring case, and a login that matches several accounts differing only in case is refused
- **OAuth2 Missing Email Claim**: A provider that releases no `email` claim now fails the login with a log message naming the cause, instead of an unexplained `oauth_failed`
- **Docker Docs – Google Login Keys**: The Docker Hub page configured Google login with `app.security.oauth2.google.*`, keys no code reads, so following it produced no login button. It now points to the `spring.security.oauth2.client` settings and documents the `X-Forwarded-Proto` header the reverse proxy must forward for OAuth2 logins behind HTTPS

#### Maintenance
- **Java 27**: Moved the build and both runtime images from Java 24 to Java 27. Java 24 stopped receiving updates in September 2025 — its `eclipse-temurin:24-jre-alpine` base image had not been rebuilt since August 2025, so neither JVM nor Alpine security patches were reaching the published containers. An interim move to Java 26 hit the same wall: 26 left support when 27 shipped and gets no fix for CVE-2026-114938. Building from source now requires JDK 27 or higher. The compiled classes had stayed on Java 17 bytecode: Spring Boot's parent compiles with `release=${java.version}` (default 17), which overrides `maven.compiler.source`/`target`, so the version is now set through `java.version`. JaCoCo moved 0.8.13 → 0.8.16 to read Java 27 class files: 0.8.13 failed to instrument every Mockito mock with `Unsupported class file major version 70`
- **ARM64 Docker Images**: Restored multi-architecture publishing — both `wisemapping/wisemapping` and the API image are now built for `linux/amd64` and `linux/arm64`, so 6.x runs natively on Apple Silicon, AWS Graviton and Raspberry Pi again. ARM64 had been dropped when the release pipeline moved to GitHub Actions, leaving 5.x as the last multi-arch release. The full-stack image builds each architecture on a native runner and merges them into a single manifest list; the API image cross-builds both under QEMU
- **Dependency Bump**: Moved every dependency to its latest stable release — Spring Boot 4.0.6 → 4.2.0 (the 4.0 line reaches end of support in December 2026; 4.2 brings Spring Security 7.2, Hibernate 7.4.15, Micrometer 1.18 and MySQL Connector/J 26.10), PostgreSQL JDBC 42.7.15, jsoup 1.24.1, Velocity 2.5, commons-validator 1.11.0, OpenTelemetry 1.69.0 and Jackson 2.23.1. The explicit MariaDB driver pin was dropped now that Spring Boot manages the fixed 3.5.11 itself. The OpenTelemetry and Jackson families are now governed by imported BOMs rather than single-artifact pins, which is what let their transitive members drift onto older, vulnerable releases
- **Toolchain & Base Images**: MySQL 8.0 → 8.4 LTS in the reference compose (8.0 reached end of life in April 2026), Qodana linter 2025.2 → 2026.2, and every GitHub Action moved to its current major (checkout v7, setup-java v6, upload-artifact v7, download-artifact v8, docker/* v4)
- **Dead Code Removal**: Cleaned up unused code paths and legacy tracking utilities

### 🎨 Frontend (wisemapping-frontend)

#### Features
- **Icon Picker Enhancements**: Added full-text search and a "Frequently Used" section to the icon picker gallery for faster icon discovery
- **AI Icons**: Added a new set of AI-themed icons to the icon panel
- **Remember Position**: Added support for remembering the last scroll/zoom position in the editor canvas
- **Two-Finger Zoom**: Improved touch-based zoom-in / zoom-out gestures on the editor canvas for a smoother trackpad and touchscreen experience
- **Login Flow Optimization**: Streamlined the post-login transition with reduced perceived latency and a more reliable handoff to the editor
- **Footer Refresh**: Updated the footer layout for better readability and consistent placement across pages
- **Registration Layout**: Refreshed the registration page layout for a cleaner first-time signup experience
- **SEO & Social Sharing Metadata**: Added `robots`, Open Graph and Twitter Card meta tags so shared WiseMapping links render rich previews on social platforms

#### Bug Fixes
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

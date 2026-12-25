# Generic OpenID Connect (OIDC) login

WiseMapping can delegate sign-in to any OpenID Connect provider — Keycloak, Authentik,
Authelia, Okta, Microsoft Entra ID, Zitadel, … — next to (or instead of) Google and Facebook.
The provider is configured with standard Spring Security properties under the registration id
**`oidc`**; nothing is enabled unless that registration exists.

## How it works

1. The login page shows a **"Sign in with {label}"** button when `/api/restful/app/config`
   returns `oidcOauth2Enabled: true`. The label comes from `app.oauth.oidc.label`.
2. The button opens `{api-base-url}/oauth2/authorization/oidc`; Spring Security runs the
   authorization-code flow against the provider.
3. On the callback (`{api-base-url}/login/oauth2/code/oidc`) the user is matched **by e-mail**
   (ignoring case; a login whose e-mail matches several accounts that differ only in case is refused):
   - **no account** → an account of type `OIDC` is created (no local password);
   - **an `OIDC` account** → signed in;
   - **a local (`DATABASE`) account** → the user is asked to confirm the link once; the account
     then becomes `OIDC` and its local password is cleared;
   - **a local account never activated** (its e-mail confirmation still pending) → it becomes
     `OIDC` at once, activated and without its password: the provider's verified e-mail proves
     what the activation link would have, and the password may have been set by someone who
     registered an e-mail they do not own. Not with an unverified e-mail
     (`app.oauth.require-verified-email: false`): that one is asked to confirm, as above;
   - **an account bound to another provider** (Google, Facebook, LDAP) → refused.

> **Security** — because accounts are matched by e-mail, a login is refused unless the provider
> marks the e-mail as verified (`email_verified: true` in the ID token or userinfo). Otherwise
> anyone able to sign up or change their e-mail at the provider without verifying it could sign in
> as the WiseMapping user with that address, the admin included.
>
> Some providers send no `email_verified` claim (Microsoft Entra ID, for instance). If, and only
> if, your administrators control every e-mail the provider issues (a single-tenant directory whose
> users cannot edit their own e-mail), you can accept those logins with
> `app.oauth.require-verified-email: false` (`APP_OAUTH_REQUIREVERIFIEDEMAIL=false`). The setting
> also applies to Google login.

## Local login is disabled

Once the `oidc` registration is configured, the identity provider is **the** way to sign in.
This is the expected behaviour, not an option, so the provider's policies (MFA, password rules,
account lockout…) apply to every login:

- **Email/password login is disabled** for local (`DATABASE`) accounts, through the login form
  and through HTTP Basic (`app.api.http-basic-enabled`). The login page hides the form
  (`/api/restful/app/config` returns `localLoginEnabled: false`).
- **Self-registration is disabled**, whatever `app.registration.enabled` says. Accounts are
  created on each user's first OIDC login instead.
- **Password reset sends no e-mail**; the user is told to sign in with the external provider.
- **Existing local accounts keep their maps.** Their owners sign in with the identity provider
  using the same e-mail and confirm the link once (see step 3 above). This includes the admin:
  the account named by `app.admin.user` must exist in the identity provider with that e-mail.
- Google and Facebook login, when configured, keep working. LDAP is not affected.
- Sessions opened with a password before OIDC was configured stay valid until their token
  expires (`app.jwt.expirationMin`, 7 days by default).

To go back to email/password login, remove the `oidc` registration.

## Configuration

Endpoints are discovered from the issuer (`<issuer-uri>/.well-known/openid-configuration`).

```yaml
spring:
  security:
    oauth2:
      client:
        registration:
          oidc:
            client-id: wisemapping
            client-secret: <client secret>
            authorization-grant-type: authorization_code   # required for a custom registration id
            scope: openid,profile,email
            redirect-uri: "${app.site.api-base-url}/login/oauth2/code/{registrationId}"
        provider:
          oidc:
            issuer-uri: https://sso.example.com/realms/example
            user-name-attribute: sub

app:
  oauth:
    oidc:
      label: Example SSO          # button text: "Sign in with Example SSO"
```

The same settings as environment variables (Docker):

```sh
SPRING_SECURITY_OAUTH2_CLIENT_REGISTRATION_OIDC_CLIENT_ID=wisemapping
SPRING_SECURITY_OAUTH2_CLIENT_REGISTRATION_OIDC_CLIENT_SECRET=<client secret>
SPRING_SECURITY_OAUTH2_CLIENT_REGISTRATION_OIDC_AUTHORIZATION_GRANT_TYPE=authorization_code
SPRING_SECURITY_OAUTH2_CLIENT_REGISTRATION_OIDC_SCOPE=openid,profile,email
SPRING_SECURITY_OAUTH2_CLIENT_REGISTRATION_OIDC_REDIRECT_URI={baseUrl}/login/oauth2/code/{registrationId}
SPRING_SECURITY_OAUTH2_CLIENT_PROVIDER_OIDC_ISSUER_URI=https://sso.example.com/realms/example
SPRING_SECURITY_OAUTH2_CLIENT_PROVIDER_OIDC_USER_NAME_ATTRIBUTE=sub
APP_OAUTH_OIDC_LABEL="Example SSO"
```

The provider must return the `email` claim (scope `email`). `given_name` and `family_name`
fill the account's first and last name.

### Keycloak

- Client: *OpenID Connect*, *Client authentication* on, *Standard flow* only.
- Valid redirect URI: `https://wm.example.com/login/oauth2/code/oidc`.
- Issuer: `https://keycloak.example.com/realms/<realm>`.

### Authentik

- Provider: *OAuth2/OpenID Provider*, client type *Confidential*, scopes `openid`, `email`,
  `profile`.
- Redirect URI (strict): `https://wm.example.com/login/oauth2/code/oidc`.
- Issuer: `https://authentik.example.com/application/o/<application-slug>/`
  (keep the trailing slash: it is part of the issuer Authentik announces).

## Checking the setup

1. `curl -s {api-base-url}/api/restful/app/config` must return `"oidcOauth2Enabled":true` and
   the label in `oidcOauth2Label`. `false` means the `client-id` setting did not reach the API.
2. The login page shows the **"Sign in with {label}"** button.
3. Signing in with a user of the provider brings you back to WiseMapping signed in; the first
   login creates the account.
4. If the login fails, the API log says why (see below).

## Troubleshooting

- **`authorizationGrantType cannot be null` at startup** — add
  `authorization-grant-type: authorization_code`; Spring only presets it for the providers it
  knows (Google, Facebook, GitHub, Okta).
- **`redirect_uri` mismatch** — the URI registered in the provider must be exactly
  `{api-base-url}/login/oauth2/code/oidc`. Behind an HTTPS reverse proxy, a mismatch on the
  scheme (`http://` sent instead of `https://`) means the proxy does not forward
  `X-Forwarded-Proto`; see
  [SSL/HTTPS with Reverse Proxy](../../distribution/app/README.md#sslhttps-with-reverse-proxy).
- **Login fails and the log says `the provider returned no email claim`** — request the `email`
  scope and make sure the provider releases the claim (Microsoft Entra ID, for instance, only
  sends it when the optional `email` claim is configured on the app registration).
- **Login fails and the log says `the provider did not mark the email as verified`** — the
  provider sent `email_verified: false` or no such claim. Verify the user's e-mail at the provider
  (Keycloak: *Email verified* on the user), or see the **Security** note above.
- **Issuer mismatch** — `issuer-uri` must equal the `issuer` field of the discovery document,
  character for character.

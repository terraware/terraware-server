# Keycloak quickstart guide

Terraware-server currently depends on [Keycloak](https://keycloak.org/) to manage user registration and login.

It can use an existing Keycloak server or a locally-hosted one. Either way, some initial setup is required.

## Setting Up Keycloak

You probably don't need to set up Keycloak if you work at Terraformation. Please check with a fellow developer. It is likely that someone else has already configured a Keycloak instance for use with terraware-server development environments. If that's the case, skip the "Running Keycloak locally" and "Configuring Keycloak" sections. You may proceed to the "Terraware-server configuration" section.

If you don't have access to a Keycloak instance then proceed to "Running Keycloak locally".

### Running Keycloak locally

The easiest way to bring up a local Keycloak server in a development environment is to use Keycloak's official Docker image. By default, the Keycloak image will use a local database inside the container, so there's no need to set up a separate database server. Obviously that's not what you'd want for production use, but for a local dev environment it's usually sufficient.

This repo has a Docker Compose file that launches a local Keycloak server. The easiest way to get started is to use it:

```shell
docker compose -f docker/keycloak-docker-compose.yml up -d
```

Go to http://localhost:8081/ and click "Administration Console".

Log in with a username of `admin` and a password of `admin` (these are set in environment variables in the Docker Compose file).

Follow the instructions in the next section to configure Keycloak for terraware-server.

### Configuring Keycloak

These steps apply to a local instance of Keycloak, and also to an existing one that isn't yet configured for use with terraware-server.

1. Log into the Keycloak administration console.
2. Add a new realm for Terraware users.
   1. Mouse over "Master" in the left navbar and click "Add Realm."
   2. Set the name to `terraware`.
   3. Click "Create."
   4. Click the "Login" tab.
   5. Enable the following options:
      - User registration
      - Forgot password
      - Remember me
      - Email as username
      - Login with email
   6. Click "Authentication" in the left navbar.
   7. On the "Flows" tab, click "registration."
   8. Click the gear icon on the "Password Validation" line.
   9. Set "Alias" to `registration-password-config`.
   10. Enable "Always set password on register form."
   11. Click "Save."
   12. Click "Authentication" in the left navbar.
   13. Click the "Policies" tab, then the "Password policy" sub-tab.
   14. Select "Minimum length" from the "Add policy" drop-down menu and set it to `8`.
   15. Select "Maximum length" from the "Add policy" drop-down menu and set it to `100`.
   16. Select "Not email" from the "Add policy" drop-down menu.
   17. Click "Save."
3. Create a client for terraware-server to use for its Keycloak admin API requests.
   1. Click "Clients" in the left navbar.
   2. Click "Create client."
   3. Set the client ID to `dev-terraware-server`.
   4. Click "Next."
   5. Set "Client authentication" to "On," disable "Standard flow," and enable "Service accounts roles."
   6. Click "Next."
   7. Set "Root URL" to `http://localhost:3000/` (assuming you're going to use the default port for the terraware-web dev server).
   8. Click "Save." This will take you to a settings page.
   9. In the "Capability config" section, enable "Standard flow."
   10. Click the "Service Account Roles" tab.
   11. Click "Assign Roles" then "Client Roles."
   12. Select each of the following roles and click the "Add selected" button (note that the list of roles in the dialog is paginated, so search for them or navigate to the appropriate pages):
   - manage-users
   - view-identity-providers (checks the fallback for accounts removing their last passkey without a password)
   - view-realm
   - view-users
   13. Click the "Assign" button.
   14. Click the "Credentials" tab.
   15. Copy the value of the "client secret" field; you'll be using it later.
4. Create a role that will identify the synthetic Keycloak users for API clients.
   1. Click "Realm roles" in the left navbar.
   2. Click "Create Role."
   3. Enter a role name of `api-client`. (You can use a different name if you prefer, but we'll use that name in these instructions.)
   4. Click "Save."
5. Create a group that grants the new role to API clients.
   1. Click "Groups" in the left navbar.
   2. Click "Create group."
   3. Use a group name of `api-clients`. (If you choose a different name, you will have to override a configuration setting as described later.)
   4. Click "Create."
   5. Click the `api-clients` link in the groups list.
   6. Click the "Role Mapping" tab.
   7. Click "Assign role."
   8. Select "api-client" in the list of available roles.
   9. Click "Assign."
6. Create an authentication flow that only allows users with the API client role to authenticate.
   1. Click "Authentication" in the left navbar.
   2. Click "Create flow."
   3. Set the name to `API Client Authentication` and the flow type to "Basic flow." (You can use a different name if you prefer.)
   4. Click "Create."
   5. Click "Add execution."
   6. Select "Username Validation." (Note that the list of steps is paginated.)
   7. Click "Add."
   8. Click "Add step."
   9. Select "Password."
   10. Click "Add."
   11. Select "Required" in the drop-down menu on the "Password" line.
   12. Click "Add sub-flow."
   13. Set the name to `Require API Client Role` and the flow type to "Generic." (You can use a different name if you prefer.)
   14. Click "Add."
   15. Select "Conditional" in the "Requirement" drop-down menu on the "Require API Client Role" line.
   16. Select "Add condition" from the "+" drop-down menu on the "Require API Client Role" line.
   17. Select "Condition - user role."
   18. Click "Add."
   19. Select "Required" in the drop-down menu on the "Condition - user role" line.
   20. Click the gear icon on the "Condition - user role" line.
   21. Set "Alias" to `api-client`.
   22. Select "api-client" in the right-hand dropdown under "User role."
   23. Set "Negate output" to "On."
   24. Click "Save."
   25. Click "Add step."
   26. Select "Deny Access."
   27. Click "Add."
   28. Select "Required" in the drop-down menu on the "Deny access" line.
7. Create a Keycloak client that terraware-server API clients will use to request access tokens.
   1. Click "Clients" in the left navbar.
   2. Click "Create client."
   3. Set the client ID to `api`. Leave the other fields set to their default values.
   4. Click "Next."
   5. Uncheck "Standard flow."
   6. Click "Save."
   7. Click the "Advanced" tab.
   8. In the "Authentication flow overrides" section, set "Browser Flow" to "API Client Authentication."
   9. Set "Direct Grant Flow" to "API Client Authentication."
   10. Click "Save."
8. Configure opt-in two-factor authentication in the `terraware` realm.
   1. Click "Authentication" in the left navbar.
   2. Click the "Required actions" tab.
   3. Enable "Configure OTP" and "Recovery Authentication Codes." Leave "Set as default action" off for both.
   4. Click the gear icon on the "Configure OTP" line.
   5. Turn on "Add Recovery Codes" and click "Save."
   6. Click the "Policies" tab, then the "OTP Policy" sub-tab.
   7. Check that "OTP type" is set to "Time based."
   8. Click the "Flows" tab. Check the active realm bindings and any overrides for interactive clients and identity providers. Duplicate the active flows to preserve any custom checks.
   9. Select "Duplicate" from the actions menu for the browser flow. Give the copy a name and click "Duplicate."
   10. Open the copy and find the "Conditional 2FA" sub-flow.
   11. Set "Condition - user configured" to "Required."
   12. Set "OTP Form" and "Recovery Authentication Code Form" to "Alternative."
   13. Select "Bind flow" from the actions menu and bind the copy as the "Browser flow."
   14. Repeat steps 9 through 13 for the first broker login flow, binding the copy as the "First broker login flow."
   15. Duplicate the reset credentials flow and open the copy.
   16. In the "Conditional OTP" sub-flow, set "Reset OTP" to "Disabled."
   17. Select "Add step" from the "+" menu on the sub-flow. Add "OTP Form" and "Recovery Authentication Code Form" and set both to "Alternative."
   18. Bind the copy as the "Reset credentials flow."
   19. On the "Flows" tab, click "Create flow." For providers that already use a custom post-login flow, open that flow and skip to step 22.
   20. Set the name to `terraware-post-login` and the flow type to "Basic flow." Click "Create."
   21. Click "Add step," select "Allow access" and click "Add." Set it to "Required."
   22. Click "Add sub-flow." Set the name to `broker-2fa` and the flow type to "Generic." Click "Add."
   23. Select "Conditional" in the "Requirement" drop-down menu on the "broker-2fa" line.
   24. Use "Add condition" on the "+" menu for "broker-2fa" to add "Condition - user configured" and "Condition - credential." Set both to "Required."
   25. Click the gear icon on the "Condition - credential" line.
   26. Set "Alias" to `broker-second-factor-not-used`. Under "Credentials," select `otp` and `recovery-authn-codes`. Turn off "Included" and click "Save." This skips the second prompt if account linking already verified a factor.
   27. Add "OTP Form" and "Recovery Authentication Code Form" to "broker-2fa" and set both to "Alternative."
   28. Click "Identity providers" in the left navbar.
   29. Click "Google," set "Post login flow" to the flow you configured in steps 19 through 27 and click "Save." Repeat for Apple.
   30. Verify password, Google and Apple sign-in with and without two-factor authentication, including first-time account linking. Check that resetting a password preserves enrolled authenticators.

   Android zero-tap restore uses its own direct grant flow and works with TOTP enrolled. If a user closes the window after verifying their first authenticator or using their last recovery code, Keycloak keeps recovery setup pending on the account. Keycloak 26.8.1 rejects direct grants with “Account is not fully set up” until the user finishes recovery setup at an interactive sign-in.

### Passkeys

Use the stable public Keycloak hostname as the relying party ID (localhost for development).
Changing it requires users to enroll again.

1. Under Authentication → Required actions enable Webauthn Register Passwordless and leave the default action off.
2. In Policies → WebAuthn Passwordless Policy, set the relying party name to Terraware. Set both discoverable credential and user verification to Required. Leave the realm Login → Enable Passkeys switch off. The theme uses explicit authentication executions to select the account.
3. Duplicate the browser flow configured above. Keep the combined username/password form and Conditional 2FA together in the existing Alternative forms subflow, including OTP and recovery codes.
4. After forms, add an Alternative subflow named `email-passkey`. Inside it add Username Form and WebAuthn Passwordless Authenticator in that order, both Required.
5. After `email-passkey`, add a second WebAuthn Passwordless Authenticator at the top level as Alternative. This lets users reauthenticate with a passkey when Keycloak already knows the account.
6. Bind the copy as the Browser flow and preserve client-specific overrides.
7. Verify password sign-in with OTP and recovery codes. On fresh sign-in, verify that "Use a passkey" offers only credentials for the entered email. Change the email and repeat for another account. In Security, verify passkey reauthentication, then repeat and cancel the prompt. Switch to password and confirm the email stays read-only and the callback returns the original user.

For a lost passkey, verify identity under the support account recovery procedure. Under Users →
the verified account → Credentials, confirm another sign-in method is available, then delete only
the affected WebAuthn Passwordless credential. Have the user sign in and add a replacement in Security.
Removing a passkey leaves authenticator apps and recovery codes active.

### Terraware-server configuration

You'll need to run Keycloak to authenticate to terraware-server, and terraware-server needs to know how to communicate with Keycloak, which requires supplying four configuration settings. There are also some settings that have default values you can override if needed.

There are two main ways to supply these settings: in environment variables or in a profile-specific properties file. Generally, you'll use a properties file in a local development environment, and environment variables everywhere else. If for some reason you set a value both ways, the environment variable will take precedence.

If you work at Terraformation then ask a fellow developer for the values of these settings (likely in the Terraformation 1Password Eng Infra Vault).

|                              Property                               |                        Environment Variable                        |                                                                                                                                               Description                                                                                                                                                |
|---------------------------------------------------------------------|--------------------------------------------------------------------|----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `spring.security.oauth2.client.provider.keycloak.issuer-uri`        | `SPRING_SECURITY_OAUTH2_CLIENT_PROVIDER_KEYCLOAK_ISSUERURI`        | The base URL of the Terraware realm on your Keycloak server. If you are running Keycloak locally, this will be `http://localhost:8081/realms/terraware`. Otherwise, it will be the URL of your Keycloak server including the realm prefix for the Terraware realm, which is usually `/realms/terraware`. |
| `spring.security.oauth2.client.registration.keycloak.client-id`     | `SPRING_SECURITY_OAUTH2_CLIENT_REGISTRATION_CLIENTID`              | The client ID terraware-server will use to make Keycloak API requests. If you followed the instructions to create a local Keycloak instance, then this will be `dev-terraware-server`.                                                                                                                   |
| `spring.security.oauth2.client.registration.keycloak.client-secret` | `SPRING_SECURITY_OAUTH2_CLIENT_REGISTRATION_KEYCLOAK_CLIENTSECRET` | The secret associated with the client ID.                                                                                                                                                                                                                                                                |
| `spring.security.oauth2.resourceserver.jwt.issuer-uri`              | `SPRING_SECURITY_OAUTH2_RESOURCESERVER_JWT_ISSUERURI`              | Set this to the same value as the other issuer URI.                                                                                                                                                                                                                                                      |
| `terraware.keycloak.api-client-id`                                  | `TERRAWARE_KEYCLOAK_API_CLIENT_ID`                                 | The Keycloak client ID that terraware-server API clients will use to generate access tokens. If you followed the instructions to create a local Keycloak instance, then this will be `api`.                                                                                                              |
| `terraware.keycloak.api-client-group-name`                          | `TERRAWARE_KEYCLOAK_API_CLIENT_GROUP_NAME`                         | The name of the Keycloak group to add newly-created API client users to. The default is `/api-clients`. If you chose a different group name when you were setting up Keycloak, you'll need to set this. Note that because Keycloak group names are hierarchical, the value must start with `/`.          |
| `terraware.keycloak.api-client-username-prefix`                     | `TERRAWARE_KEYCLOAK_API_CLIENT_USERNAME_PREFIX`                    | A prefix to put at the beginning of the Keycloak usernames of API client users. The default is `api-`. This is to make the users easy to identify in the Keycloak admin console.                                                                                                                         |

#### Using environment variables

If you're launching the server from the command line (including using Gradle) you can set these in your shell.

If you're launching the server from an IDE such as IntelliJ IDEA, you can set them in the IDE's configuration. In IntelliJ, environment variables are part of the "run configuration" for the server. Follow the instructions below to make IntelliJ pass the environment variables to the server each time you run it.

1. In the drop-down menu of run configurations in the toolbar at the top of the IntelliJ window, choose "Edit Configurations..."
2. Select "Application" under "Spring Boot" if it's not already selected.
3. Click the little icon at the end of the "Environment Variables" text field to pop up a dialog that shows the current set of environment variables.
4. Add all the environment variables listed above, or set the absolute path to `docker/.env`.
5. Click OK on the environment variable dialog and the run configurations dialog.

#### Using a profile-specific properties file for local development

See the "Using a profile-specific properties file for local development" section in [SETUP.md](SETUP.md) to learn more about this; you can also set other values that aren't related to Keycloak. The Keycloak-related part of the properties file will be structured hierarchically, for example:

```yaml
spring:
  security:
    oauth2:
      client:
        provider:
          keycloak:
            issuer-uri: http://your-server/realms/your-realm
        registration:
          keycloak:
            client-id: your-client-id
            client-secret: your-client-secret
      resourceserver:
        jwt:
          issuer-uri: http://your-server/realms/your-realm
```


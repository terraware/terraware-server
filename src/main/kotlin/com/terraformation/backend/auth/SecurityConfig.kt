package com.terraformation.backend.auth

import com.terraformation.backend.VERSION
import com.terraformation.backend.config.TerrawareServerConfig
import com.terraformation.backend.customer.UserSecurityService
import com.terraformation.backend.customer.db.UserStore
import com.terraformation.backend.customer.model.DeviceManagerUser
import com.terraformation.backend.customer.model.IndividualUser
import com.terraformation.backend.i18n.Messages
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import java.time.InstantSource
import java.util.UUID
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.security.config.ObjectPostProcessor
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity
import org.springframework.security.config.annotation.web.invoke
import org.springframework.security.config.http.SessionCreationPolicy
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken
import org.springframework.security.oauth2.client.oidc.web.logout.OidcClientInitiatedLogoutSuccessHandler
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository
import org.springframework.security.oauth2.client.web.OAuth2LoginAuthenticationFilter
import org.springframework.security.oauth2.core.OAuth2AuthenticationException
import org.springframework.security.oauth2.core.oidc.user.OidcUser
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter
import org.springframework.security.web.SecurityFilterChain
import org.springframework.security.web.authentication.HttpStatusEntryPoint
import org.springframework.security.web.authentication.SavedRequestAwareAuthenticationSuccessHandler
import org.springframework.security.web.authentication.SimpleUrlAuthenticationFailureHandler
import org.springframework.security.web.authentication.SimpleUrlAuthenticationSuccessHandler
import org.springframework.security.web.context.SecurityContextHolderFilter
import org.springframework.security.web.header.writers.StaticHeadersWriter
import org.springframework.security.web.savedrequest.HttpSessionRequestCache
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher
import org.springframework.security.web.util.matcher.MediaTypeRequestMatcher
import org.springframework.security.web.util.matcher.OrRequestMatcher
import org.springframework.web.cors.CorsConfiguration
import org.springframework.web.cors.CorsConfigurationSource
import org.springframework.web.cors.UrlBasedCorsConfigurationSource
import org.thymeleaf.context.Context
import org.thymeleaf.spring6.SpringTemplateEngine

/**
 * Configures Spring Security to authenticate incoming requests.
 *
 * You probably don't need to mess with any of this. In the application code, you can call
 * [currentUser] to get the currently logged-in user's details.
 *
 * Most of the heavy lifting is done by the Spring Security OAuth2 code. It takes care of verifying
 * the signatures on bearer tokens, redirecting the user to Keycloak to log in, and creating new
 * sessions for interactive users.
 *
 * Once a user's authentication details are verified, they're stored in the [SecurityContextHolder].
 * For interactive users, Spring creates a new login session and sets a cookie with the session ID.
 * The authentication details are serialized and stored as a session attribute so the client doesn't
 * have to pass them to the server with every request.
 *
 * Non-interactive clients (e.g., the device manager) authenticate using a bearer token they request
 * directly from Keycloak; they pass the token to the server with every request and no sessions or
 * cookies are generated for them.
 *
 * The authentication details Spring OAuth2 produces are generic and have no Terraware-specific
 * information, just the Keycloak user ID. [TerrawareUserFilter], which runs after the
 * authentication details are verified, looks up the [IndividualUser] or [DeviceManagerUser] with
 * the given Keycloak user ID and stores it in [CurrentUserHolder] to make it available to
 * application code.
 */
@Configuration
@EnableWebSecurity
class SecurityConfig(
    private val clock: InstantSource,
    private val config: TerrawareServerConfig,
    private val messages: Messages,
    private val templateEngine: SpringTemplateEngine,
    private val userStore: UserStore,
) {
  @Bean
  fun securityFilter(
      http: HttpSecurity,
      clientRegistrationRepository: ClientRegistrationRepository,
      userSecurityService: UserSecurityService,
  ): SecurityFilterChain {
    val savedRequestCache = HttpSessionRequestCache()
    savedRequestCache.setRequestMatcher(
        OrRequestMatcher(
            listOf(
                PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.GET, "/api/v1/login"),
                PathPatternRequestMatcher.withDefaults().matcher("/admin/**"),
            )
        )
    )

    val requests = ReauthenticationRequestRepository(clock)
    val resolver =
        CustomOAuth2AuthorizationRequestResolver(
            clientRegistrationRepository,
            "/api/oauth2/authorization",
        ) { authId, authenticatedAt ->
          userSecurityService.getSecurity(authenticatedAt, userStore.fetchByAuthId(authId))
        }

    val loginSuccess = SavedRequestAwareAuthenticationSuccessHandler()
    loginSuccess.setRequestCache(savedRequestCache)
    val loginFailure = SimpleUrlAuthenticationFailureHandler("/login?error")

    val reauthenticationSuccess =
        object : SimpleUrlAuthenticationSuccessHandler() {
          override fun determineTargetUrl(
              request: HttpServletRequest,
              response: HttpServletResponse,
          ): String = ReauthenticationRequestRepository.getReturnTo(request)!!
        }

    // The success handler runs after Spring saves the authorized client and replaces the session's
    // authentication. Check the account while converting the verified OIDC result, before either.
    http.oauth2Login { login ->
      login.withObjectPostProcessor(
          object : ObjectPostProcessor<OAuth2LoginAuthenticationFilter> {
            override fun <O : OAuth2LoginAuthenticationFilter> postProcess(filter: O): O {
              filter.setAuthenticationResultConverter { result ->
                val principal = result.principal!!
                val current =
                    SecurityContextHolder.getContext().authentication?.principal as? OidcUser
                ReauthenticationRequestRepository.checkAccount(
                    result.authorizationExchange.authorizationRequest,
                    current?.subject,
                    (principal as? OidcUser)?.subject,
                )
                OAuth2AuthenticationToken(
                    principal,
                    result.authorities,
                    result.clientRegistration.registrationId,
                )
              }
              return filter
            }
          }
      )
    }

    http {
      cors {}
      csrf { disable() }
      authorizeHttpRequests {
        // Allow unauthenticated users to fetch localized strings.
        authorize("/api/v1/i18n/**", permitAll)

        // Allow unauthenticated users to check their app versions for compatibility.
        authorize("/api/v1/versions", permitAll)

        // Allow unauthenticated users to fetch aggregate platform statistics.
        authorize("/api/v1/public/**", permitAll)

        // Allow unauthenticated users of the Android app to sign in using restore credentials.
        authorize("/api/v1/restoreCredentials/**", permitAll)

        // Allow unauthenticated users to fetch OpenAPI docs.
        authorize("/v3/**", permitAll)
        authorize("/swagger-ui/**", permitAll)
        authorize("/swagger-ui.html", permitAll)

        // Allow unauthenticated users (such as load balancers) to access health checks.
        authorize("/actuator/health", permitAll)

        // Allow unauthenticated users to fetch files using temporary access tokens.
        authorize("/api/v1/files/tokens/**", permitAll)

        // Allow webhook requests from external services.
        authorize("/api/v1/webhooks/**", permitAll)

        authorize("/api/**", fullyAuthenticated)
        authorize("/admin/**", fullyAuthenticated)
      }

      httpBasic { disable() }

      // By default, Spring Security will create a new session for each request that doesn't already
      // have one. It will persist the session to the session store and generate a cookie, and then
      // when a new request comes in, it will see the cookie and look up the existing session to
      // get the user's identity.
      //
      // For noninteractive clients, we don't want that; they'll include an authentication token
      // with each request and with the default behavior, we'd be constantly creating a bunch of
      // sessions the client would just ignore because it's not looking at the Cookie header in the
      // response.
      //
      // But for interactive clients, we do want a cookie so they don't have to authenticate each
      // request separately.
      //
      // Setting the session creation policy to NEVER tells Spring Security to never automatically
      // create a session. But the application code is still allowed to explicitly create one, and
      // Spring Security will honor it. In this case, the "application code" is the Keycloak
      // adapter's interactive login endpoint (/sso/login, which the user gets redirected to after
      // entering their password): the adapter explicitly creates a session so it can attach the
      // user's Keycloak identity to the session.
      //
      // This gives us the behavior we want: a session cookie for interactive users, and no cookie
      // for programmatic clients because they never go through the interactive login process and
      // thus never hit the /sso/login endpoint.
      sessionManagement {
        sessionCreationPolicy = SessionCreationPolicy.NEVER
        // Use a new JDBC row so an in-flight request can't write the old session ID back.
        sessionFixation { migrateSession() }
      }

      // This has nothing to do with security, but Spring Security supports adding custom headers.
      headers { addHeaderWriter(StaticHeadersWriter("Server", "Terraware-Server/$VERSION")) }

      oauth2Login {
        authorizationEndpoint {
          baseUri = "/api/oauth2/authorization"
          authorizationRequestResolver = resolver
          authorizationRequestRepository = requests
        }
        redirectionEndpoint { baseUri = "/api/oauth2/code/*" }

        authenticationSuccessHandler = { request, response, authentication ->
          val popup = ReauthenticationRequestRepository.getPopup(request)
          val setup = resolver.resolveSetup(request)
          if (setup != null) {
            requests.saveAuthorizationRequest(setup, request, response)
            response.sendRedirect(setup.authorizationRequestUri)
          } else if (popup != null) {
            finishPopup(response, popup)
          } else if (ReauthenticationRequestRepository.getReturnTo(request) != null) {
            // If this login was a reauthentication, go to whichever URL the client requested.
            savedRequestCache.removeRequest(request, response)
            reauthenticationSuccess.onAuthenticationSuccess(request, response, authentication)
          } else {
            loginSuccess.onAuthenticationSuccess(request, response, authentication)
          }
        }
        authenticationFailureHandler = { request, response, exception ->
          val popup = ReauthenticationRequestRepository.getPopup(request)
          val returnTo = ReauthenticationRequestRepository.getReturnTo(request)
          when {
            exception is OAuth2AuthenticationException &&
                exception.error.errorCode == ReauthenticationRequestRepository.ACCOUNT_MISMATCH &&
                request.getAttribute(ReauthenticationRequestRepository.SETUP_ATTRIBUTE) != null -> {
              response.status = HttpServletResponse.SC_FORBIDDEN
              response.contentType = "text/plain;charset=UTF-8"
              response.writer.write(messages.authenticationAccountMismatch())
            }
            popup != null -> finishPopup(response, popup)
            returnTo != null -> response.sendRedirect(returnTo)
            else -> loginFailure.onAuthenticationFailure(request, response, exception)
          }
        }
      }

      logout {
        logoutUrl = "/sso/logout"
        logoutSuccessHandler =
            OidcClientInitiatedLogoutSuccessHandler(clientRegistrationRepository).apply {
              setPostLogoutRedirectUri("{baseUrl}")
            }
      }

      // Allow clients to authenticate using JWT-encoded access tokens.
      oauth2ResourceServer { jwt {} }

      // Add request ID to the logging context before any filters that would query the database so
      // we can tag database queries with request IDs.
      addFilterBefore<SecurityContextHolderFilter>(RequestIdFilter())

      // Add a request handling filter that uses the user ID from the OAuth2 authentication data to
      // look up a TerrawareUser. This needs to come after Spring has had a chance to authenticate
      // the request.
      addFilterAfter<BearerTokenAuthenticationFilter>(TerrawareUserFilter(userStore))

      // Add a request filter that logs request and response payloads for users whose email
      // addresses match a configured regex.
      if (config.requestLog.emailRegex != null) {
        addFilterAfter<TerrawareUserFilter>(RequestResponseLoggingFilter(config.requestLog))
      }

      // For requests from API clients, return HTTP 401 instead of redirecting to the login page.
      // "API clients" are distinguished from browser clients by the presence of application/json
      // in the Accept header line.
      exceptionHandling {
        val matcher = MediaTypeRequestMatcher(MediaType.APPLICATION_JSON)
        matcher.setIgnoredMediaTypes(setOf(MediaType.ALL))

        defaultAuthenticationEntryPointFor(HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED), matcher)
      }

      requestCache { requestCache = savedRequestCache }
    }

    return http.build()
  }

  /**
   * Keycloak can save the authenticator before the user cancels recovery setup. Signal the original
   * tab to refresh its security settings on either outcome.
   */
  private fun finishPopup(response: HttpServletResponse, channel: UUID) {
    val context = Context()
    context.setVariable("channel", channel)
    context.setVariable("message", messages.authenticationCloseWindow())

    response.contentType = "text/html;charset=UTF-8"
    response.setHeader("Cache-Control", "no-store")
    templateEngine.process("/auth/finishPopup.html", context, response.writer)
  }

  @Bean
  fun corsConfigurationSource(): CorsConfigurationSource {
    val configuration = CorsConfiguration().applyPermitDefaultValues()
    val source = UrlBasedCorsConfigurationSource()
    configuration.allowedMethods = listOf("*")
    configuration.allowedOriginPatterns = listOf("*")
    configuration.allowCredentials = true
    source.registerCorsConfiguration("/**", configuration)
    return source
  }
}

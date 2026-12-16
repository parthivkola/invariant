package com.invariant.security;

import com.invariant.api.ApiError;
import jakarta.servlet.http.HttpServletRequest;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.web.DefaultOAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestCustomizers;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpMethod;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;
import org.springframework.security.web.csrf.HttpSessionCsrfTokenRepository;
import org.springframework.web.util.UriComponentsBuilder;

import tools.jackson.databind.json.JsonMapper;

@Configuration
@EnableWebSecurity
class WorkspaceSecurity {
    static final String SESSION_ENDPOINT = "/api/v1/local-session";

    @Bean
    HttpSessionSecurityContextRepository workspaceSessions() {
        return new HttpSessionSecurityContextRepository();
    }

    @Bean
    HttpSessionCsrfTokenRepository workspaceCsrf() {
        var repository = new HttpSessionCsrfTokenRepository();
        repository.setHeaderName("X-CSRF-Token");
        return repository;
    }

    @Bean
    @Order(1)
    SecurityFilterChain agentRoutes(HttpSecurity http) throws Exception {
        return http.securityMatcher("/api/v1/agents/enroll", "/api/v1/agents/heartbeat", "/api/v1/agents/tasks/**")
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .requestCache(cache -> cache.disable()).csrf(csrf -> csrf.disable())
                // These routes authenticate the enrollment or agent bearer inside the project transaction.
                .authorizeHttpRequests(routes -> routes.anyRequest().permitAll()).build();
    }

    @Bean
    @Order(2)
    SecurityFilterChain ciRoutes(HttpSecurity http) throws Exception {
        // Only the controllers below accept CI. They authenticate and check scope on every request.
        return http.securityMatcher(request -> {
            String authorization = request.getHeader("Authorization");
            if (authorization == null || !authorization.regionMatches(true,0,"Bearer ",0,7)) {
                return false;
            }
            String path = request.getServletPath();
            return switch (request.getMethod()) {
                case "GET" -> path.matches("/api/v1/(runs/[^/]+(?:/report|/results)?|results/[^/]+)");
                case "POST" -> path.matches("/api/v1/(runs|runs/[^/]+/agent-enrollments|agents/[^/]+/revoke|projects/[^/]+/run-evidence)");
                default -> false;
            };
        }).sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
          .csrf(csrf -> csrf.disable()).requestCache(cache -> cache.disable())
          .authorizeHttpRequests(routes -> routes.anyRequest().permitAll()).build();
    }

    @Bean
    SecurityFilterChain workspaceRoutes(HttpSecurity http, HttpSessionSecurityContextRepository sessions,
                                       HttpSessionCsrfTokenRepository csrfTokens, JsonMapper mapper,
                                       @Value("${invariant.hosted:false}") boolean hosted,
                                       @Value("${invariant.public-registration:false}") boolean publicRegistration,
                                       @Value("${invariant.oidc.logout-return-uri:}") String logoutReturnUri,
                                       ObjectProvider<ClientRegistrationRepository> registrations) throws Exception {
        String providerLogout = hosted && !logoutReturnUri.isBlank()
                ? cognitoLogout(registrations.getObject(), logoutReturnUri) : null;
        if (hosted) {
            var resolver = new DefaultOAuth2AuthorizationRequestResolver(registrations.getObject(),
                    "/oauth2/authorization");
            resolver.setAuthorizationRequestCustomizer(OAuth2AuthorizationRequestCustomizers.withPkce());
            var signup = new DefaultOAuth2AuthorizationRequestResolver(registrations.getObject(), "/oauth2/signup");
            signup.setAuthorizationRequestCustomizer(OAuth2AuthorizationRequestCustomizers.withPkce().andThen(builder ->
                    // Cognito accepts the same authorization parameters at its signup page.
                    builder.authorizationRequestUri(uri -> uri.replacePath("/signup").build())));
            http.oauth2Login(login -> login.clientRegistrationRepository(registrations.getObject())
                    .authorizationEndpoint(endpoint -> endpoint.authorizationRequestResolver(new OAuth2AuthorizationRequestResolver() {
                        @Override
                        public OAuth2AuthorizationRequest resolve(HttpServletRequest request) {
                            if (publicRegistration && "/oauth2/signup/cognito".equals(request.getServletPath())) {
                                return signup.resolve(request);
                            }
                            return resolver.resolve(request);
                        }

                        @Override
                        public OAuth2AuthorizationRequest resolve(HttpServletRequest request, String registrationId) {
                            return resolver.resolve(request, registrationId);
                        }
                    }))
                    .successHandler((request, response, authentication) -> {
                        try {
                            HostedWorkspace.verified(authentication.getPrincipal());
                            response.sendRedirect("/");
                        } catch (ApiError invalid) {
                            request.getSession().invalidate();
                            SecurityContextHolder.clearContext();
                            response.sendRedirect("/?verifyEmail=1");
                        }
                    }).failureUrl("/?signInFailed=1"));
        }
        return http
                .requestCache(cache -> cache.disable())
                .logout(logout -> logout.logoutUrl("/api/v1/session/logout")
                        .logoutSuccessHandler((request, response, authentication) -> {
                            response.setHeader("Cache-Control", "no-store");
                            if (providerLogout != null) response.setHeader("X-Invariant-Logout-Url", providerLogout);
                            response.setStatus(204);
                        }))
                .securityContext(context -> context.securityContextRepository(sessions))
                .csrf(csrf -> csrf.csrfTokenRepository(csrfTokens)
                        .ignoringRequestMatchers(SESSION_ENDPOINT)
                        .csrfTokenRequestHandler(new CsrfTokenRequestAttributeHandler() {
                            @Override
                            public String resolveCsrfTokenValue(HttpServletRequest request, CsrfToken token) {
                                return request.getHeader(token.getHeaderName());
                            }
                        }))
                .authorizeHttpRequests(routes -> routes
                        .requestMatchers(HttpMethod.GET, "/actuator/health", "/actuator/health/**").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/v1/session").permitAll()
                        .requestMatchers("/oauth2/authorization/**", "/oauth2/signup/cognito", "/login/oauth2/code/**").permitAll()
                        .requestMatchers(HttpMethod.POST, SESSION_ENDPOINT).access((authentication, context) ->
                                new org.springframework.security.authorization.AuthorizationDecision(!hosted))
                        .anyRequest().hasAuthority(hosted ? "OIDC_USER" : "ROLE_WORKSPACE_MEMBER"))
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint((request, response, failure) ->
                                credentialError(request).write(request, response, mapper))
                        .accessDeniedHandler((request, response, failure) -> {
                            var authentication = SecurityContextHolder.getContext().getAuthentication();
                            ApiError error = authentication == null || authentication instanceof AnonymousAuthenticationToken
                                    ? credentialError(request) : ApiError.forbidden();
                            error.write(request, response, mapper);
                        }))
                .build();
    }

    private String cognitoLogout(ClientRegistrationRepository registrations, String logoutReturnUri) {
        var client = registrations.findByRegistrationId("cognito");
        // Use the configured callback origin. Request and forwarding headers do not choose the destination.
        return UriComponentsBuilder.fromUriString(client.getProviderDetails().getAuthorizationUri())
                .replacePath("/logout").replaceQuery(null)
                .queryParam("client_id", client.getClientId())
                .queryParam("logout_uri", logoutReturnUri)
                .build().encode().toUriString();
    }

    private ApiError credentialError(HttpServletRequest request) {
        String authorization = request.getHeader("Authorization");
        return authorization != null && authorization.regionMatches(true, 0, "Bearer ", 0, 7)
                ? ApiError.forbidden() : ApiError.invalidCredential();
    }
}

package tech.wenisch.kairos.config;

import tech.wenisch.kairos.entity.AppUser;
import tech.wenisch.kairos.entity.ApiKeyPermission;
import tech.wenisch.kairos.entity.CorsAllowedOrigin;
import tech.wenisch.kairos.entity.EmbedPolicy;
import tech.wenisch.kairos.entity.ResourceTypeConfig;
import tech.wenisch.kairos.repository.CorsAllowedOriginRepository;
import tech.wenisch.kairos.repository.ResourceTypeConfigRepository;
import tech.wenisch.kairos.service.EmbedSettingsService;
import tech.wenisch.kairos.service.UserService;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.oauth2.client.web.AuthorizationRequestRepository;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;
import tech.wenisch.kairos.ha.ValkeyOAuth2AuthorizationRequestRepository;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.ProviderManager;
import org.springframework.security.authentication.dao.DaoAuthenticationProvider;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrations;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.client.web.DefaultOAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.client.endpoint.RestClientAuthorizationCodeTokenResponseClient;
import org.springframework.security.oauth2.client.http.OAuth2ErrorResponseErrorHandler;
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserService;
import org.springframework.security.oauth2.client.userinfo.DefaultOAuth2UserService;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.http.converter.OAuth2AccessTokenResponseHttpMessageConverter;
import org.springframework.security.oauth2.core.oidc.IdTokenClaimNames;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.oauth2.core.user.OAuth2User;
import org.springframework.security.oauth2.jwt.JwtDecoderFactory;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpMethod;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestTemplate;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AuthenticationSuccessHandler;
import org.springframework.security.web.authentication.SavedRequestAwareAuthenticationSuccessHandler;
import org.springframework.security.web.authentication.logout.SecurityContextLogoutHandler;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.XorCsrfTokenRequestAttributeHandler;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import java.net.http.HttpClient;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.web.client.RestClient;

@Configuration
@EnableWebSecurity
@Slf4j
public class SecurityConfig {
    private static final java.time.Duration OIDC_HTTP_TIMEOUT = java.time.Duration.ofSeconds(15);


    @Value("${OIDC_ENABLED:false}")
    private boolean oidcEnabled;

    @Value("${OIDC_CLIENT_ID:}")
    private String oidcClientId;

    @Value("${OIDC_CLIENT_SECRET:}")
    private String oidcClientSecret;

    @Value("${OIDC_ISSUER_URI:}")
    private String oidcIssuerUri;

    @Value("${OIDC_CREATEUSERS:true}")
    private boolean oidcCreateUsers;

    @Value("${OIDC_IGNORE_TLS:false}")
    private boolean oidcIgnoreTls;

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    public AuthenticationManager authenticationManager(UserService userService, PasswordEncoder passwordEncoder) {
        DaoAuthenticationProvider provider = new DaoAuthenticationProvider(userService);
        provider.setPasswordEncoder(passwordEncoder);
        return new ProviderManager(provider);
    }

    @Bean
    public AuthenticationSuccessHandler formLoginSuccessHandler(UserService userService) {
        SavedRequestAwareAuthenticationSuccessHandler handler = new SavedRequestAwareAuthenticationSuccessHandler();
        handler.setDefaultTargetUrl("/");
        return (request, response, authentication) -> {
            userService.updateLastLogin(authentication.getName());
            handler.onAuthenticationSuccess(request, response, authentication);
        };
    }

    // Only registered while OIDC_IGNORE_TLS is enabled, so the normal path keeps Spring's default ID token validation untouched.
    @Bean
    @ConditionalOnProperty(name = "OIDC_IGNORE_TLS", havingValue = "true")
    public JwtDecoderFactory<ClientRegistration> idTokenDecoderFactory() {
        return clientRegistration -> NimbusJwtDecoder
                .withJwkSetUri(clientRegistration.getProviderDetails().getJwkSetUri())
                .restOperations(insecureRestTemplate())
                .build();
    }

        @Bean
        public SecurityFilterChain filterChain(HttpSecurity http, UserService userService,
            ResourceTypeConfigRepository resourceTypeConfigRepository,
            CorsAllowedOriginRepository corsAllowedOriginRepository,
            EmbedSettingsService embedSettingsService,
            AuthenticationSuccessHandler formLoginSuccessHandler,
            ApiKeyAuthenticationFilter apiKeyAuthenticationFilter,
            ObjectProvider<ValkeyOAuth2AuthorizationRequestRepository> sharedAuthorizationRequests) throws Exception {
        http
            .authorizeHttpRequests(auth -> auth
            .requestMatchers("/login", "/error", "/css/**", "/js/**", "/img/**").permitAll()
            .requestMatchers("/embed/**").permitAll()
            // Authenticated by the unguessable token in the path, so cron jobs need no session or API key.
            .requestMatchers("/api/heartbeat/*").permitAll()
            .requestMatchers("/groups/**").permitAll()
            .requestMatchers("/", "/announcements", "/outages", "/resources/**", "/instant-check", "/actuator/prometheus", "/actuator/health", "/actuator/health/**", "/h2-console/**",
                "/swagger-ui/**", "/swagger-ui.html", "/v3/api-docs", "/v3/api-docs/**", "/api")
            .access((authentication, context) -> new org.springframework.security.authorization.AuthorizationDecision(
                isPublicAccessAllowed(resourceTypeConfigRepository) || isAuthenticated(authentication.get())
            ))
            .requestMatchers(HttpMethod.GET, "/api/resources")
            .access((authentication, context) -> new org.springframework.security.authorization.AuthorizationDecision(
                isPublicAccessAllowed(resourceTypeConfigRepository)
                    || hasSessionOrPermission(authentication.get(), ApiKeyPermission.STATUS_READ)
            ))
            .requestMatchers(HttpMethod.GET, "/api/resources/*")
            .access((authentication, context) -> new org.springframework.security.authorization.AuthorizationDecision(
                isPublicAccessAllowed(resourceTypeConfigRepository)
                    || hasSessionOrPermission(authentication.get(), ApiKeyPermission.STATUS_READ)
            ))
            .requestMatchers(HttpMethod.GET, "/api/resources/*/status-update")
            .access((authentication, context) -> new org.springframework.security.authorization.AuthorizationDecision(
                isPublicAccessAllowed(resourceTypeConfigRepository)
                    || hasSessionOrPermission(authentication.get(), ApiKeyPermission.STATUS_READ)
            ))
            .requestMatchers(HttpMethod.GET, "/api/resources/*/latency-samples")
            .access((authentication, context) -> new org.springframework.security.authorization.AuthorizationDecision(
                isPublicAccessAllowed(resourceTypeConfigRepository)
                    || hasSessionOrPermission(authentication.get(), ApiKeyPermission.STATUS_READ)
            ))
            .requestMatchers(HttpMethod.GET, "/api/outages", "/api/resources/*/outages")
            .access((authentication, context) -> new org.springframework.security.authorization.AuthorizationDecision(
                isPublicAccessAllowed(resourceTypeConfigRepository)
                    || hasSessionOrPermission(authentication.get(), ApiKeyPermission.STATUS_READ)
            ))
            .requestMatchers(HttpMethod.GET, "/api/announcements", "/api/announcements/*")
            .access((authentication, context) -> new org.springframework.security.authorization.AuthorizationDecision(
                isPublicAccessAllowed(resourceTypeConfigRepository)
                    || hasSessionOrPermission(authentication.get(), ApiKeyPermission.STATUS_READ)
            ))
                .requestMatchers("/sse", "/mcp/**")
                .access((authentication, context) -> new AuthorizationDecision(
                    hasSessionOrPermission(authentication.get(), ApiKeyPermission.MCP_ACCESS)
                ))
                .requestMatchers("/admin/**").hasRole("ADMIN")
                .requestMatchers(HttpMethod.GET, "/api/resources/*/history")
                .access((authentication, context) -> new AuthorizationDecision(
                    hasSessionOrPermission(authentication.get(), ApiKeyPermission.STATUS_READ)
                ))
                .requestMatchers(HttpMethod.POST, "/api/resources", "/api/resources/templates")
                .access((authentication, context) -> new AuthorizationDecision(
                    hasAdminOrPermission(authentication.get(), ApiKeyPermission.RESOURCE_MANAGE)
                ))
                .requestMatchers(HttpMethod.DELETE, "/api/resources/*")
                .access((authentication, context) -> new AuthorizationDecision(
                    hasAdminOrPermission(authentication.get(), ApiKeyPermission.RESOURCE_MANAGE)
                ))
                .requestMatchers(HttpMethod.POST, "/api/announcements")
                .access((authentication, context) -> new AuthorizationDecision(
                    hasAdminOrPermission(authentication.get(), ApiKeyPermission.ANNOUNCEMENT_MANAGE)
                ))
                .requestMatchers(HttpMethod.PUT, "/api/announcements/*")
                .access((authentication, context) -> new AuthorizationDecision(
                    hasAdminOrPermission(authentication.get(), ApiKeyPermission.ANNOUNCEMENT_MANAGE)
                ))
                .requestMatchers(HttpMethod.DELETE, "/api/announcements/*")
                .access((authentication, context) -> new AuthorizationDecision(
                    hasAdminOrPermission(authentication.get(), ApiKeyPermission.ANNOUNCEMENT_MANAGE)
                ))
                .anyRequest().authenticated()
            )
            .formLogin(form -> form
                .loginPage("/login")
                .successHandler(formLoginSuccessHandler)
                .permitAll()
            )
            .logout(logout -> logout
                .logoutSuccessUrl("/")
                .permitAll()
            )
            .cors(cors -> cors.configurationSource(request -> {
                String path = request.getRequestURI();
                if (!path.startsWith("/api/")) {
                    return null;
                }
                List<String> allowedOrigins = corsAllowedOriginRepository.findAll()
                        .stream()
                        .map(CorsAllowedOrigin::getOrigin)
                        .collect(Collectors.toList());
                if (allowedOrigins.isEmpty()) {
                    return null;
                }
                CorsConfiguration config = new CorsConfiguration();
                config.setAllowedOrigins(allowedOrigins);
                config.addAllowedMethod("*");
                config.addAllowedHeader("*");
                config.setMaxAge(3600L);
                return config;
            }))
            .csrf(csrf -> csrf
                .csrfTokenRepository(CookieCsrfTokenRepository.withHttpOnlyFalse())
                .csrfTokenRequestHandler(new XorCsrfTokenRequestAttributeHandler())
                .ignoringRequestMatchers("/h2-console/**", "/api/heartbeat/*", "/api/resources", "/api/resources/**",
                        "/api/announcements", "/api/announcements/**",
                        "/mcp/**", "/sse")
            )
            .headers(headers -> headers
                .frameOptions(frame -> frame.disable())
                .addHeaderWriter((request, response) -> {
                    if (!request.getRequestURI().startsWith("/embed/")) {
                        response.setHeader("X-Frame-Options", "SAMEORIGIN");
                        return;
                    }

                    EmbedPolicy policy = embedSettingsService.getPolicy();
                    if (policy == EmbedPolicy.DISABLED) {
                        response.setHeader("X-Frame-Options", "DENY");
                        response.setHeader("Content-Security-Policy", "frame-ancestors 'none'");
                        return;
                    }

                    response.setHeader("Content-Security-Policy",
                            "frame-ancestors " + embedSettingsService.frameAncestorsDirective());
                })
            );

        http.addFilterBefore(apiKeyAuthenticationFilter, UsernamePasswordAuthenticationFilter.class);

        if (oidcEnabled && !oidcClientId.isBlank() && !oidcClientSecret.isBlank() && !oidcIssuerUri.isBlank()) {
            configureOidcTls();
            log.info("OIDC authentication enabled");
            ClientRegistration registration = resolveOidcClientRegistrationBuilder()
                    .registrationId("oidc")
                    .clientId(oidcClientId)
                    .clientSecret(oidcClientSecret)
                    .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                    .redirectUri("{baseUrl}/login/oauth2/code/{registrationId}")
                    .scope("openid", "profile", "email")
                    .userNameAttributeName(IdTokenClaimNames.SUB)
                    .clientName("OIDC")
                    .build();

            InMemoryClientRegistrationRepository clientRegistrationRepository =
                    new InMemoryClientRegistrationRepository(registration);
            OAuth2AuthorizationRequestResolver authorizationRequestResolver =
                    oauth2AuthorizationRequestResolver(clientRegistrationRepository);

            http.oauth2Login(oauth2 -> oauth2
                    .clientRegistrationRepository(clientRegistrationRepository)
                    .authorizationEndpoint(authorization -> authorization
                            .authorizationRequestResolver(authorizationRequestResolver)
                            .authorizationRequestRepository(authorizationRequestRepository(sharedAuthorizationRequests)))
                    .tokenEndpoint(token -> token
                        .accessTokenResponseClient(authorizationCodeTokenResponseClient()))
                    .userInfoEndpoint(userInfo -> userInfo.oidcUserService(oidcUserService()))
                    .loginPage("/login")
                    .failureHandler((request, response, exception) -> {
                        log.warn("OIDC login failed: {}", exception.getMessage());
                        response.sendRedirect("/login?oidcError");
                    })
                    .successHandler((request, response, authentication) -> {
                        String email = resolveOidcEmail(authentication);
                        if (email.isBlank()) {
                            log.warn("OIDC login rejected because the provider response did not contain an email-like identifier");
                            rejectOidcLogin(request, response, authentication);
                            return;
                        }
                        Optional<AppUser> syncedUser = userService.syncOidcUser(email, oidcCreateUsers);
                        if (syncedUser.isEmpty()) {
                            log.info("OIDC login rejected for unknown user {} because OIDC_CREATEUSERS is disabled", email);
                            rejectOidcLogin(request, response, authentication);
                            return;
                        }
                        // The framework already persisted the default-authority context before this handler ran, so
                        // the DB-derived role must be applied and explicitly re-saved for it to take effect.
                        Authentication roleAwareAuthentication = applyDatabaseRole(authentication, syncedUser.get());
                        SecurityContext securityContext = SecurityContextHolder.getContext();
                        securityContext.setAuthentication(roleAwareAuthentication);
                        new HttpSessionSecurityContextRepository().saveContext(securityContext, request, response);
                        response.sendRedirect("/");
                    })
            );
        }

        return http.build();
    }

    private static boolean hasSessionOrPermission(Authentication authentication, ApiKeyPermission permission) {
        return isAuthenticated(authentication)
                && (!hasAuthority(authentication, "ROLE_API_KEY")
                    || hasAuthority(authentication, permission.authority()));
    }

    private static boolean hasAdminOrPermission(Authentication authentication, ApiKeyPermission permission) {
        return isAuthenticated(authentication)
                && (hasAuthority(authentication, "ROLE_ADMIN")
                    || hasAuthority(authentication, permission.authority()));
    }

    private static boolean hasAuthority(Authentication authentication, String authority) {
        return authentication != null && authentication.getAuthorities().stream()
                .anyMatch(granted -> authority.equals(granted.getAuthority()));
    }

    private void configureOidcTls() {
        if (oidcIgnoreTls) {
            log.warn("OIDC_IGNORE_TLS is enabled: OIDC TLS certificate and hostname verification are disabled. Use only for temporary troubleshooting.");
        }
    }

    private ClientRegistration.Builder resolveOidcClientRegistrationBuilder() {
        if (!oidcIgnoreTls) {
            return ClientRegistrations.fromIssuerLocation(oidcIssuerUri);
        }

        // ClientRegistrations.fromIssuerLocation has no hook for a custom HTTP client,
        // so fetch the discovery document ourselves with the TLS-bypassing client.
        String metadataUrl = (oidcIssuerUri.endsWith("/") ? oidcIssuerUri : oidcIssuerUri + "/")
                + ".well-known/openid-configuration";
        Map<String, Object> configuration = RestClient.builder()
                .requestFactory(insecureRequestFactory())
                .build()
                .get()
                .uri(metadataUrl)
                .retrieve()
                .body(new ParameterizedTypeReference<Map<String, Object>>() {
                });
        if (configuration == null) {
            throw new IllegalStateException("OIDC discovery document at " + metadataUrl + " was empty");
        }
        return ClientRegistrations.fromOidcConfiguration(configuration);
    }

    private RestClientAuthorizationCodeTokenResponseClient authorizationCodeTokenResponseClient() {
        RestClientAuthorizationCodeTokenResponseClient tokenClient =
                new RestClientAuthorizationCodeTokenResponseClient();
        if (oidcIgnoreTls) {
            // Rebuild with the same converters/error handler as the default RestClient,
            // only swapping the request factory - setRestClient() replaces it wholesale.
            tokenClient.setRestClient(RestClient.builder()
                    .requestFactory(insecureRequestFactory())
                    .configureMessageConverters(converters -> converters.addCustomConverter(new OAuth2AccessTokenResponseHttpMessageConverter()))
                    .defaultStatusHandler(new OAuth2ErrorResponseErrorHandler())
                    .build());
        }
        return tokenClient;
    }

    /** The login state lives in Valkey with several replicas (the callback may hit another one), in memory otherwise. */
    private static AuthorizationRequestRepository<OAuth2AuthorizationRequest> authorizationRequestRepository(
            ObjectProvider<ValkeyOAuth2AuthorizationRequestRepository> shared) {
        ValkeyOAuth2AuthorizationRequestRepository valkey = shared.getIfAvailable();
        if (valkey != null) {
            return valkey;
        }
        return new StateOAuth2AuthorizationRequestRepository();
    }

    private OidcUserService oidcUserService() {
        OidcUserService userService = new OidcUserService();
        if (oidcIgnoreTls) {
            DefaultOAuth2UserService delegate = new DefaultOAuth2UserService();
            delegate.setRestOperations(insecureRestTemplate());
            userService.setOauth2UserService(delegate);
        }
        return userService;
    }

    private RestTemplate insecureRestTemplate() {
        RestTemplate restTemplate = new RestTemplate(insecureRequestFactory());
        restTemplate.setErrorHandler(new OAuth2ErrorResponseErrorHandler());
        return restTemplate;
    }

    /** Without a read timeout an unresponsive identity provider would block login requests indefinitely. */
    private JdkClientHttpRequestFactory insecureRequestFactory() {
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(insecureHttpClient());
        factory.setReadTimeout(OIDC_HTTP_TIMEOUT);
        return factory;
    }

    private HttpClient insecureHttpClient() {
        try {
            TrustManager[] trustAllCertificates = {new X509TrustManager() {
                @Override
                public void checkClientTrusted(X509Certificate[] certificateChain, String authType) {
                }

                @Override
                public void checkServerTrusted(X509Certificate[] certificateChain, String authType) {
                }

                @Override
                public X509Certificate[] getAcceptedIssuers() {
                    return new X509Certificate[0];
                }
            }};
            SSLContext sslContext = SSLContext.getInstance("TLS");
            sslContext.init(null, trustAllCertificates, new SecureRandom());
            SSLParameters sslParameters = new SSLParameters();
            sslParameters.setEndpointIdentificationAlgorithm("");
            return HttpClient.newBuilder()
                    .sslContext(sslContext)
                    .sslParameters(sslParameters)
                    .connectTimeout(OIDC_HTTP_TIMEOUT)
                    .build();
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("Unable to configure OIDC TLS verification bypass", exception);
        }
    }

    private boolean isPublicAccessAllowed(ResourceTypeConfigRepository resourceTypeConfigRepository) {
        List<ResourceTypeConfig> configs = resourceTypeConfigRepository.findAll();
        if (configs.isEmpty()) {
            return true;
        }
        return configs.stream().allMatch(ResourceTypeConfig::isAllowPublicAccess);
    }

    private static boolean isAuthenticated(org.springframework.security.core.Authentication authentication) {
        return authentication != null
                && authentication.isAuthenticated()
                && !(authentication instanceof AnonymousAuthenticationToken);
    }

    private String resolveOidcEmail(org.springframework.security.core.Authentication authentication) {
        Object principal = authentication.getPrincipal();
        if (principal instanceof OidcUser oidcUser) {
            return firstEmailLike(oidcUser.getEmail(), oidcUser.getPreferredUsername(), authentication.getName());
        }
        if (principal instanceof OAuth2User oauth2User) {
            return firstEmailLike(stringValue(oauth2User.getAttribute("email")),
                    stringValue(oauth2User.getAttribute("preferred_username")),
                    authentication.getName());
        }
        return firstEmailLike(authentication.getName());
    }

    private void rejectOidcLogin(jakarta.servlet.http.HttpServletRequest request,
                                 jakarta.servlet.http.HttpServletResponse response,
                                 org.springframework.security.core.Authentication authentication) throws java.io.IOException {
        new SecurityContextLogoutHandler().logout(request, response, authentication);
        SecurityContextHolder.clearContext();
        response.sendRedirect("/login?oidcError");
    }

    private Authentication applyDatabaseRole(Authentication authentication, AppUser user) {
        List<GrantedAuthority> authorities = List.of(new SimpleGrantedAuthority("ROLE_" + user.getRole().name()));
        if (authentication instanceof OAuth2AuthenticationToken oauth2Authentication) {
            return new OAuth2AuthenticationToken(oauth2Authentication.getPrincipal(), authorities,
                    oauth2Authentication.getAuthorizedClientRegistrationId());
        }
        return authentication;
    }

    private String firstEmailLike(String... candidates) {
        for (String candidate : candidates) {
            if (candidate != null && !candidate.isBlank()) {
                String normalized = candidate.trim();
                if (normalized.contains("@")) {
                    return normalized;
                }
            }
        }
        return "";
    }

    private String stringValue(Object value) {
        return value instanceof String string ? string : "";
    }

    private OAuth2AuthorizationRequestResolver oauth2AuthorizationRequestResolver(
            ClientRegistrationRepository clientRegistrationRepository) {
        DefaultOAuth2AuthorizationRequestResolver resolver =
                new DefaultOAuth2AuthorizationRequestResolver(clientRegistrationRepository, "/oauth2/authorization");
        resolver.setAuthorizationRequestCustomizer(builder -> builder.state(generateOauthState()));
        return resolver;
    }

    private String generateOauthState() {
        byte[] random = new byte[32];
        new SecureRandom().nextBytes(random);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(random);
    }
}

package io.orderflow.auth.config;

import java.io.IOException;
import java.net.URI;
import java.security.GeneralSecurityException;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jose.JOSEException;
import io.orderflow.auth.login.LoginController;
import io.orderflow.auth.profile.ProfileController;
import io.orderflow.auth.registration.RegistrationController;
import io.orderflow.common.security.AccessTokens;
import io.orderflow.common.web.ApiProblemType;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.ProviderManager;
import org.springframework.security.authentication.dao.DaoAuthenticationProvider;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;

@Configuration(proxyBeanMethods = false)
public class SecurityConfig {
    @Bean
    @Profile("!test")
    SigningKeys signingKeys(@Value("${auth.jwt.access-private-key}") Resource access,
            @Value("${auth.jwt.refresh-private-key}") Resource refresh) throws IOException, GeneralSecurityException {
        return new SigningKeys(SigningKeys.read(access), SigningKeys.read(refresh));
    }

    @Bean
    BCryptPasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder(12);
    }

    @Bean
    AuthenticationManager authenticationManager(UserDetailsService accounts, BCryptPasswordEncoder encoder) {
        var provider = new DaoAuthenticationProvider(accounts);
        provider.setPasswordEncoder(encoder);
        return new ProviderManager(provider);
    }

    @Bean
    JwtDecoder accessDecoder(SigningKeys keys, @Value("${auth.jwt.issuer}") String issuer) throws JOSEException {
        return AccessTokens.decoder(keys.access().toRSAPublicKey(), issuer);
    }

    @Bean
    @Order(1)
    SecurityFilterChain profileSecurity(HttpSecurity http, ObjectMapper mapper) throws Exception {
        AuthenticationEntryPoint unauthorized = (request, response, ex) -> {
            response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
            writeProblem(mapper, request, response, HttpStatus.UNAUTHORIZED);
        };
        var profile = PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.GET, ProfileController.PATH);
        return http
                .securityMatcher(profile)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth.anyRequest().hasAnyAuthority("ROLE_USER", "ROLE_ADMIN"))
                .oauth2ResourceServer(resource -> resource.authenticationEntryPoint(unauthorized)
                        .jwt(jwt -> jwt.jwtAuthenticationConverter(AccessTokens.converter())))
                .exceptionHandling(errors -> errors.authenticationEntryPoint(unauthorized)
                        .accessDeniedHandler((request, response, ex) ->
                                writeProblem(mapper, request, response, HttpStatus.FORBIDDEN)))
                .build();
    }

    @Bean
    @Order(2)
    SecurityFilterChain securityFilterChain(HttpSecurity http, ObjectMapper mapper) throws Exception {
        var paths = PathPatternRequestMatcher.withDefaults();
        var register = paths.matcher(HttpMethod.POST, RegistrationController.PATH);
        var login = paths.matcher(HttpMethod.POST, LoginController.PATH);
        var refresh = paths.matcher(HttpMethod.POST, LoginController.REFRESH_PATH);
        var logout = paths.matcher(HttpMethod.POST, LoginController.LOGOUT_PATH);
        return http
                .csrf(csrf -> csrf.ignoringRequestMatchers(register, login, refresh, logout))
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .logout(AbstractHttpConfigurer::disable)
                .authorizeHttpRequests(auth -> auth
                        .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                        .requestMatchers(register, login, refresh, logout).permitAll()
                        .requestMatchers(HttpMethod.GET, "/actuator/health", "/swagger-ui.html", "/swagger-ui/**",
                                "/v3/api-docs", "/v3/api-docs/**", "/v3/api-docs.yaml").permitAll()
                        .anyRequest().authenticated())
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint((request, response, ex) ->
                                writeProblem(mapper, request, response, HttpStatus.UNAUTHORIZED))
                        .accessDeniedHandler((request, response, ex) ->
                                writeProblem(mapper, request, response, HttpStatus.FORBIDDEN)))
                .build();
    }

    private static void writeProblem(ObjectMapper mapper, HttpServletRequest request, HttpServletResponse response,
            HttpStatus status) throws IOException {
        var type = new ApiProblemType(status.name(), status, status.getReasonPhrase());
        var problem = type.create(status == HttpStatus.UNAUTHORIZED ? "Требуется аутентификация." : "Доступ запрещён.",
                URI.create(request.getRequestURI()));
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        mapper.writeValue(response.getOutputStream(), problem);
    }
}

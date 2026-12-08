package com.wovely.search.security;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

import com.wovely.common.security.AuthTokenFilter;
import com.wovely.common.security.ClaimsSecurityConfiguration;
import com.wovely.common.security.InternalApiKeyFilter;
import com.wovely.common.security.JwtPrincipal;
import com.wovely.common.security.JwtUtils;
import com.wovely.common.security.RestAuthHandlers;

/**
 * Search access rules (PLAN.md 8.2): searching the catalog is public (it only ever returns listings for sale);
 * "find by photo" is for sellers, over their own listings (PLAN.md 7.3); reindexing is for admins ({@code /api/admin/search/**}) or other services ({@code /internal/**}, service key).
 */
@Configuration
@Import(ClaimsSecurityConfiguration.class)
@EnableWebSecurity
@EnableMethodSecurity
public class WebSecurityConfig {

    @Bean
    SecurityFilterChain filterChain(HttpSecurity http, JwtUtils jwtUtils, RestAuthHandlers authHandlers,
            @Value("${wovely.internal.apiKey:}") String internalApiKey) throws Exception {
        http.csrf(csrf -> csrf.disable())
            .cors(Customizer.withDefaults())
            .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .exceptionHandling(e -> e.authenticationEntryPoint(authHandlers).accessDeniedHandler(authHandlers))
            .authorizeHttpRequests(auth -> auth
                .requestMatchers("/error").permitAll()
                .requestMatchers("/actuator/health", "/actuator/health/**").permitAll()
                .requestMatchers("/v3/api-docs", "/v3/api-docs/**", "/swagger-ui.html", "/swagger-ui/**").permitAll()
                .requestMatchers("/internal/**").hasAuthority(JwtPrincipal.SERVICE_ROLE)
                .requestMatchers(HttpMethod.GET, "/api/search", "/api/search/suggest").permitAll()
                .requestMatchers(HttpMethod.POST, "/api/search/photo-lookup").hasRole("SELLER")
                .requestMatchers("/api/admin/search/**").hasRole("ADMIN")
                .anyRequest().denyAll())
            .addFilterBefore(new InternalApiKeyFilter(internalApiKey), UsernamePasswordAuthenticationFilter.class)
            .addFilterBefore(new AuthTokenFilter(jwtUtils), UsernamePasswordAuthenticationFilter.class);
        return http.build();
    }
}

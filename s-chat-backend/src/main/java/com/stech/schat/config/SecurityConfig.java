package com.stech.schat.config;

import com.stech.schat.security.JsonAuthenticationEntryPoint;
import com.stech.schat.security.JwtAuthFilter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.util.List;

@Configuration
@EnableWebSecurity
public class SecurityConfig {

    // Comma-separated list of allowed origins, e.g. https://s-chat.vercel.app
    @Value("${app.cors.allowed-origins}")
    private String allowedOrigins;

    // Origin(s) where the stand-alone OTP page is hosted (comma-separated). Empty = same origins as the app only.
    @Value("${app.otp.ui-origins:}")
    private String otpUiOrigins;

    private final JwtAuthFilter jwtAuthFilter;
    private final JsonAuthenticationEntryPoint jsonAuthenticationEntryPoint;

    public SecurityConfig(JwtAuthFilter jwtAuthFilter, JsonAuthenticationEntryPoint jsonAuthenticationEntryPoint) {
        this.jwtAuthFilter = jwtAuthFilter;
        this.jsonAuthenticationEntryPoint = jsonAuthenticationEntryPoint;
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        // Strength 12 — deliberately slower than the bcrypt default to raise the cost of offline cracking
        return new BCryptPasswordEncoder(12);
    }

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http) throws Exception {
        http
            .csrf(csrf -> csrf.disable()) // API authentication uses Authorization bearer tokens; refresh cookie is protected by same-origin CORS + custom header
            .cors(cors -> cors.configurationSource(corsConfigurationSource()))
            .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .exceptionHandling(ex -> ex.authenticationEntryPoint(jsonAuthenticationEntryPoint))
            .headers(headers -> headers
                    .contentSecurityPolicy(csp -> csp.policyDirectives(
                            // This service only returns JSON; it never serves pages, so lock everything down.
                            "default-src 'none'; frame-ancestors 'none'; base-uri 'none'"))
                    .frameOptions(frame -> frame.deny())
                    .httpStrictTransportSecurity(hsts -> hsts
                            .includeSubDomains(true)
                            .maxAgeInSeconds(31536000))
            )
            .authorizeHttpRequests(auth -> auth
                    .requestMatchers(HttpMethod.OPTIONS, "/**").permitAll()
                    .requestMatchers("/api/auth/ws-ticket").authenticated()
                    .requestMatchers("/api/auth/**").permitAll()
                    .requestMatchers("/api/public/**").permitAll()
                    .requestMatchers("/api/otp/**").permitAll() // rate-limited in OtpController; /introspect needs an API key
                    .requestMatchers("/actuator/health").permitAll()
                    // The WS handshake can't carry an Authorization header from a browser —
                    // JwtHandshakeInterceptor validates the token (passed as a query param) itself.
                    .requestMatchers("/ws/**").permitAll()
                    .requestMatchers("/api/dev/auth/**").permitAll()
                    .requestMatchers("/api/dev/**").hasRole("DEVELOPER")
                    .requestMatchers("/api/v1/**").permitAll() // developer API: authenticated by API key inside the controller
                    .requestMatchers("/api/admin/**").hasAnyRole("ADMIN", "SUPERADMIN")
                    .requestMatchers("/api/superadmin/**").hasRole("SUPERADMIN")
                    .anyRequest().hasAnyRole("USER", "ADMIN", "SUPERADMIN") // developer tokens never reach end-user endpoints
            )
            .addFilterBefore(jwtAuthFilter, UsernamePasswordAuthenticationFilter.class);

        return http.build();
    }

    private CorsConfigurationSource corsConfigurationSource() {
        CorsConfiguration config = new CorsConfiguration();
        config.setAllowedOrigins(List.of((allowedOrigins + "," + otpUiOrigins).split(",")).stream()
                .map(String::trim)
                .filter(origin -> !origin.isBlank())
                .toList());
        config.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        config.setAllowedHeaders(List.of("Authorization", "Content-Type", "X-S-Chat-Client"));
        config.setAllowCredentials(true);
        config.setMaxAge(3600L);

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", config);
        return source;
    }
}

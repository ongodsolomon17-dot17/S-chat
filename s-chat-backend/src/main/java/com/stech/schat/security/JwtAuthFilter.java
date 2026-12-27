package com.stech.schat.security;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.JwtException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.lang.NonNull;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;

@Component
public class JwtAuthFilter extends OncePerRequestFilter {

    /** Request attribute JsonAuthenticationEntryPoint reads to give a more specific 401 message. */
    public static final String AUTH_FAILURE_REASON_ATTR = "schat.authFailureReason";

    private final JwtService jwtService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private TokenRevocationRegistry revocations;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private AuthStateCache authState;

    public JwtAuthFilter(JwtService jwtService) {
        this.jwtService = jwtService;
    }

    @Override
    protected void doFilterInternal(
            @NonNull HttpServletRequest request,
            @NonNull HttpServletResponse response,
            @NonNull FilterChain filterChain
    ) throws ServletException, IOException {

        String header = request.getHeader("Authorization");

        if (header != null && header.startsWith("Bearer ")) {
            String token = header.substring(7);
            try {
                Claims claims = jwtService.parseAndValidate(token);

                if ("access".equals(claims.get("type", String.class))) {
                    String userId = claims.getSubject();
                    String role = claims.get("role", String.class);
                    String sid = claims.get("sid", String.class);

                    if (revocations != null && revocations.isRevoked(
                            sid == null ? null : java.util.UUID.fromString(sid), java.util.UUID.fromString(userId), claims.getIssuedAt())) {
                        // Signed out from another device, or the account was suspended/deleted/password-reset.
                        request.setAttribute(AUTH_FAILURE_REASON_ATTR, "Session ended. Please sign in again.");
                    } else {
                        // Is the account still allowed, with the same role, and were these tokens issued after the last "sign out everywhere"?
                        AuthStateCache.State st = authState == null ? null : authState.user(java.util.UUID.fromString(userId));
                        String deny = st == null ? null
                                : TokenGate.denyReason(st.exists(), st.active(), st.role(), st.validAfter(), role, claims.getIssuedAt());
                        if (deny != null) {
                            request.setAttribute(AUTH_FAILURE_REASON_ATTR, deny);
                        } else {
                            var authorities = List.of(new SimpleGrantedAuthority("ROLE_" + role));
                            var auth = new UsernamePasswordAuthenticationToken(userId, null, authorities);
                            auth.setDetails(sid); // lets SessionController know which device is calling
                            SecurityContextHolder.getContext().setAuthentication(auth);
                        }
                    }
                } else if ("dev".equals(claims.get("type", String.class))) {
                    if (revocations != null && revocations.isRevoked(null, java.util.UUID.fromString(claims.getSubject()), claims.getIssuedAt())) {
                        request.setAttribute(AUTH_FAILURE_REASON_ATTR, "Session ended. Please sign in again.");
                    } else {
                        AuthStateCache.State st = authState == null ? null : authState.developer(java.util.UUID.fromString(claims.getSubject()));
                        String deny = st == null ? null : TokenGate.denyReason(st.exists(), st.active(), null, st.validAfter(), null, claims.getIssuedAt());
                        if (deny != null) {
                            request.setAttribute(AUTH_FAILURE_REASON_ATTR, deny);
                        } else {
                            var devAuth = new UsernamePasswordAuthenticationToken(claims.getSubject(), null,
                                    List.of(new SimpleGrantedAuthority("ROLE_DEVELOPER")));
                            SecurityContextHolder.getContext().setAuthentication(devAuth);
                        }
                    }
                } else {
                    request.setAttribute(AUTH_FAILURE_REASON_ATTR, "Invalid access token");
                }
            } catch (ExpiredJwtException ex) {
                // Deliberately does NOT short-circuit the chain here: this filter's only job is to
                // populate (or not populate) the security context. Whether a 401 actually gets
                // returned is still Spring Security's call (authorizeHttpRequests below) — that's
                // what keeps public endpoints (/api/auth/**, /actuator/health, /ws/**) working even
                // if a stale/expired Authorization header happens to be present on the request.
                SecurityContextHolder.clearContext();
                request.setAttribute(AUTH_FAILURE_REASON_ATTR, "Your session has expired. Please log in again.");
            } catch (JwtException | IllegalArgumentException ex) {
                SecurityContextHolder.clearContext();
                request.setAttribute(AUTH_FAILURE_REASON_ATTR, "Invalid access token");
            }
        }

        filterChain.doFilter(request, response);
    }
}

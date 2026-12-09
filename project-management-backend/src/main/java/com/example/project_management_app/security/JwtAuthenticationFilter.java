package com.example.project_management_app.security;

import com.example.project_management_app.util.JwtUtil;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Collections;

/**
 * Authenticates HTTP bearer tokens and populates an empty security context
 * with the token username and {@code ROLE_USER}. WebSocket and SockJS paths
 * bypass this filter because STOMP authentication is handled separately.
 */
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    /**
     * Validates bearer tokens and extracts the username used for HTTP authentication.
     */
    private final JwtUtil jwtUtil;

    /**
     * Creates a bearer-token filter backed by the supplied JWT utility.
     *
     * @param jwtUtil the token validation and username extraction utility
     */
    public JwtAuthenticationFilter(JwtUtil jwtUtil) {
        this.jwtUtil = jwtUtil;
    }

    /**
     * Identifies WebSocket and SockJS requests that bypass HTTP token filtering.
     *
     * @param request the incoming HTTP request
     * @return whether the request path starts with {@code /ws} or contains {@code /ws/}
     */
    @Override
    public boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        return path.startsWith("/ws") || path.contains("/ws/");
    }

    /**
     * Validates a bearer token and authenticates its username if the security
     * context is empty. Continues the chain when a token is absent or unreadable.
     *
     * @param request the request containing an optional Authorization header
     * @param response the response passed to the remaining filter chain
     * @param chain the remaining HTTP filters
     * @throws ServletException if a downstream filter reports a servlet failure
     * @throws IOException if request or response processing fails
     */
    @Override
    public void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {

        final String authorizationHeader = request.getHeader("Authorization");

        String username = null;
        String jwt = null;

        if (authorizationHeader != null && authorizationHeader.startsWith("Bearer ")) {
            jwt = authorizationHeader.substring(7);
            try {
                username = jwtUtil.extractUsername(jwt);
            } catch (Exception e) {
                logger.error("Error extracting username from token", e);
            }
        }

        if (username != null && SecurityContextHolder.getContext().getAuthentication() == null) {
            if (jwtUtil.validateToken(jwt)) {
                UserDetails userDetails = new User(username, "",
                        Collections.singletonList(new SimpleGrantedAuthority("ROLE_USER")));

                UsernamePasswordAuthenticationToken authentication =
                        new UsernamePasswordAuthenticationToken(userDetails, null, userDetails.getAuthorities());
                authentication.setDetails(new WebAuthenticationDetailsSource().buildDetails(request));
                SecurityContextHolder.getContext().setAuthentication(authentication);
            }
        }

        chain.doFilter(request, response);
    }
}
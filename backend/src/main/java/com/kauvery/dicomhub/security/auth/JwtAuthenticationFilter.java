package com.kauvery.dicomhub.security.auth;

import com.kauvery.dicomhub.domain.entity.HubUser;
import com.kauvery.dicomhub.domain.repository.HubUserRepository;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Optional;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Stateless JWT authentication filter accepting signed HS256 JWTs from either
 * Authorization: Bearer <token> or the HttpOnly DHUB_SESSION cookie.
 * Never trusts client-supplied X-User-Id / X-User-Name / X-User-Role spoofing headers.
 */
@Component
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    public static final String FILTER_EXECUTED_ATTR = JwtAuthenticationFilter.class.getName() + ".EXECUTED";

    private final JwtTokenService jwtTokenService;
    private final HubUserRepository hubUserRepository;

    public JwtAuthenticationFilter(
            JwtTokenService jwtTokenService,
            HubUserRepository hubUserRepository) {
        this.jwtTokenService = jwtTokenService;
        this.hubUserRepository = hubUserRepository;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain) throws ServletException, IOException {

        request.setAttribute(FILTER_EXECUTED_ATTR, Boolean.TRUE);

        if (SecurityContextHolder.getContext().getAuthentication() == null) {
            Optional<String> tokenOpt = jwtTokenService.extractTokenFromRequest(request);
            if (tokenOpt.isPresent()) {
                Optional<JwtTokenService.VerifiedJwtClaims> claimsOpt = jwtTokenService.verifyToken(tokenOpt.get());
                if (claimsOpt.isPresent()) {
                    JwtTokenService.VerifiedJwtClaims claims = claimsOpt.get();
                    Optional<HubUser> userOpt = hubUserRepository.findById(claims.userId())
                            .filter(HubUser::isActive)
                            .filter(u -> u.getSiteId().equals(claims.siteId()));
                    if (userOpt.isPresent()) {
                        HubUserPrincipal principal = new HubUserPrincipal(userOpt.get(), claims.jti());
                        if (principal.isAccountNonLocked()) {
                            UsernamePasswordAuthenticationToken auth = new UsernamePasswordAuthenticationToken(
                                    principal, null, principal.getAuthorities());
                            auth.setDetails(new WebAuthenticationDetailsSource().buildDetails(request));
                            SecurityContextHolder.getContext().setAuthentication(auth);
                        }
                    }
                }
            }
        }

        filterChain.doFilter(request, response);
    }
}

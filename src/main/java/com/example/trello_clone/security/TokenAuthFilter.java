package com.example.trello_clone.security;

import com.example.trello_clone.entity.AuthToken;
import com.example.trello_clone.repository.AuthTokenRepository;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Optional;

@Component
public class TokenAuthFilter extends OncePerRequestFilter {

    private final AuthTokenRepository tokenRepo;

    public TokenAuthFilter(AuthTokenRepository tokenRepo) {
        this.tokenRepo = tokenRepo;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        return path.equals("/auth/register")
                || path.equals("/auth/login")
                || path.equals("/")
                || path.equals("/index.html")
                || path.equals("/app.js")
                || path.equals("/style.css")
                || path.equals("/favicon.ico")
                || path.startsWith("/ws")
                || path.startsWith("/h2-console");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        String header = request.getHeader("Authorization");
        if (header == null || !header.startsWith("Bearer ")) {
            unauthorized(response);
            return;
        }
        Optional<AuthToken> t = tokenRepo.findByToken(header.substring(7));
        if (t.isEmpty()) {
            unauthorized(response);
            return;
        }
        request.setAttribute("userId", t.get().getUser().getId());
        chain.doFilter(request, response);
    }

    private void unauthorized(HttpServletResponse response) throws IOException {
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setContentType("application/json");
        response.getWriter().write("{\"error\":\"Unauthorized\"}");
    }
}

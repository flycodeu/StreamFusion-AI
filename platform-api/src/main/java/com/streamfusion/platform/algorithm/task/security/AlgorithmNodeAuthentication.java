package com.streamfusion.platform.algorithm.task.security;

import com.streamfusion.platform.algorithm.task.config.AlgorithmNodeProperties;
import com.streamfusion.platform.common.exception.ErrorCode;
import com.streamfusion.platform.common.web.ApiErrorWriter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

@RequiredArgsConstructor
public final class AlgorithmNodeAuthentication extends OncePerRequestFilter {
    private final AlgorithmNodeProperties properties;
    private final ApiErrorWriter errors;

    @Override
    protected void doFilterInternal(
            HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String node = request.getHeader("X-Node-Id");
        String expected = node == null ? null : properties.getNodeTokens().get(node);
        String header = request.getHeader("Authorization");
        if (!request.isSecure()
                || expected == null
                || header == null
                || header.length() > 263
                || !header.startsWith("Bearer ")
                || !MessageDigest.isEqual(
                        expected.getBytes(StandardCharsets.UTF_8),
                        header.substring(7).getBytes(StandardCharsets.UTF_8))) {
            errors.write(request, response, ErrorCode.UNAUTHORIZED);
            return;
        }
        if (request.getContentLengthLong() > 65536
                || request.getHeader("Transfer-Encoding") != null) {
            errors.write(request, response, ErrorCode.PAYLOAD_TOO_LARGE);
            return;
        }
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(
                        node, null, List.of(new SimpleGrantedAuthority("ROLE_ALGORITHM_NODE"))));
        SecurityContextHolder.setContext(context);
        try {
            chain.doFilter(request, response);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }
}

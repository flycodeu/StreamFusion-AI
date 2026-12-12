package com.streamfusion.platform.algorithm.task.security;

import com.streamfusion.platform.common.exception.ErrorCode;
import com.streamfusion.platform.common.web.ApiErrorWriter;
import com.streamfusion.platform.nodes.AlgorithmNodeTokenStore;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

@RequiredArgsConstructor
public final class AlgorithmNodeAuthentication extends OncePerRequestFilter {
    public static final String NODE_ID = AlgorithmNodeAuthentication.class.getName() + ".NODE_ID";
    private final AlgorithmNodeTokenStore tokenStore;
    private final ApiErrorWriter errors;

    @Override
    protected void doFilterInternal(
            HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String node = request.getHeader("X-Node-Id");
        String header = request.getHeader("Authorization");
        if (node == null
                || !node.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,63}")
                || header == null
                || header.length() > 263
                || !header.startsWith("Bearer ")
                || !tokenStore.matches(node, header.substring(7))) {
            errors.write(request, response, ErrorCode.UNAUTHORIZED);
            return;
        }
        String events = request.getContextPath() + "/internal/algo/v2/events/";
        boolean resultBatch = request.getRequestURI().equals(events + "batch");
        boolean video =
                request.getRequestURI().equals(events + "video")
                        || request.getRequestURI().equals(events + "video/authorize");
        long length = request.getContentLengthLong();
        if (((resultBatch || video) && length < 0)
                || length > (resultBatch ? 131072 : 65536)
                || request.getHeader("Transfer-Encoding") != null) {
            errors.write(request, response, ErrorCode.PAYLOAD_TOO_LARGE);
            return;
        }
        request.setAttribute(NODE_ID, node);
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

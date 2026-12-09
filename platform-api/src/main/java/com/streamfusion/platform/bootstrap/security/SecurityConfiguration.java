package com.streamfusion.platform.bootstrap.security;

import com.streamfusion.platform.algorithm.task.security.AlgorithmNodeAuthentication;
import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;
import com.streamfusion.platform.common.web.ApiErrorWriter;
import com.streamfusion.platform.inspection.evidence.config.InspectionEvidenceProperties;
import com.streamfusion.platform.inspection.evidence.config.InspectionNodeAuthentication;
import com.streamfusion.platform.monitor.loginrecord.service.LoginRecordService;
import com.streamfusion.platform.nodes.AlgorithmNodeTokenStore;
import com.streamfusion.platform.system.auth.security.ModuleAuthorizationService;
import com.streamfusion.platform.system.auth.security.SessionGuardFilter;
import com.streamfusion.platform.system.auth.service.CurrentUserService;
import jakarta.servlet.DispatcherType;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.context.SecurityContextHolderFilter;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.csrf.CsrfException;
import org.springframework.security.web.csrf.HttpSessionCsrfTokenRepository;

/** Authenticates API requests; module authorization is applied by the MVC interceptor. */
@Configuration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class SecurityConfiguration {
    @Bean
    @Order(0)
    SecurityFilterChain algorithmNodes(
            HttpSecurity http, ApiErrorWriter writer, AlgorithmNodeTokenStore tokenStore)
            throws Exception {
        http.securityMatcher("/internal/algo/v1/**", "/internal/algo/v2/**")
                .authorizeHttpRequests(
                        r ->
                                r.dispatcherTypeMatchers(DispatcherType.ASYNC)
                                        .access(
                                                (authentication, context) ->
                                                        new AuthorizationDecision(
                                                                context.getRequest()
                                                                                .getAttribute(
                                                                                        AlgorithmNodeAuthentication
                                                                                                .NODE_ID)
                                                                        != null))
                                        .anyRequest()
                                        .hasRole("ALGORITHM_NODE"))
                .csrf(AbstractHttpConfigurer::disable)
                .securityContext(
                        c ->
                                c.securityContextRepository(
                                        new org.springframework.security.web.context
                                                .NullSecurityContextRepository()))
                .sessionManagement(
                        s ->
                                s.sessionCreationPolicy(
                                        org.springframework.security.config.http
                                                .SessionCreationPolicy.STATELESS))
                .requestCache(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .addFilterAfter(
                        new AlgorithmNodeAuthentication(tokenStore, writer),
                        SecurityContextHolderFilter.class);
        return http.build();
    }

    @Bean
    @Order(1)
    SecurityFilterChain inspectionEvidenceChain(
            HttpSecurity http, ApiErrorWriter writer, InspectionEvidenceProperties properties)
            throws Exception {
        http.securityMatcher(
                        "/inspection-nodes/evidence/authorize",
                        "/inspection-nodes/evidence/complete")
                .authorizeHttpRequests(authorize -> authorize.anyRequest().authenticated())
                .csrf(AbstractHttpConfigurer::disable)
                .securityContext(context -> context.requireExplicitSave(true))
                .sessionManagement(
                        session ->
                                session.sessionCreationPolicy(
                                        org.springframework.security.config.http
                                                .SessionCreationPolicy.STATELESS))
                .formLogin(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .requestCache(AbstractHttpConfigurer::disable)
                .exceptionHandling(
                        errors ->
                                errors.authenticationEntryPoint(
                                        (request, response, exception) ->
                                                writer.write(
                                                        request,
                                                        response,
                                                        ErrorCode.UNAUTHORIZED)));
        http.addFilterAfter(
                new InspectionNodeAuthentication(properties, writer),
                SecurityContextHolderFilter.class);
        return http.build();
    }

    @Bean
    @Order(2)
    SecurityFilterChain securityFilterChain(
            HttpSecurity http,
            ApiErrorWriter writer,
            CurrentUserService current,
            ModuleAuthorizationService modules,
            LoginRecordService loginRecords,
            SecurityContextRepository contexts,
            HttpSessionCsrfTokenRepository csrf,
            @Value("${springdoc.api-docs.enabled:true}") boolean docsEnabled)
            throws Exception {
        http.authorizeHttpRequests(
                authorize -> {
                    authorize.dispatcherTypeMatchers(DispatcherType.ERROR).permitAll();
                    authorize.requestMatchers("/actuator/health").permitAll();
                    authorize
                            .requestMatchers(
                                    "/auth/csrf",
                                    "/auth/login/challenge",
                                    "/auth/login/secure",
                                    "/auth/captcha",
                                    "/auth/captcha/*/image")
                            .permitAll();
                    if (docsEnabled) {
                        authorize
                                .requestMatchers(
                                        "/v3/api-docs",
                                        "/v3/api-docs/**",
                                        "/v3/api-docs.yaml",
                                        "/swagger-ui.html",
                                        "/swagger-ui/**")
                                .access(
                                        (authentication, context) -> {
                                            try {
                                                // Protect both schema handlers and static Swagger
                                                // resources before MVC; page visibility is not
                                                // auth.
                                                modules.authorize(context.getRequest(), "api-docs");
                                                return new AuthorizationDecision(true);
                                            } catch (BusinessException denied) {
                                                return new AuthorizationDecision(false);
                                            }
                                        });
                    }
                    // TraceFilter recognizes registered @ModuleAccess paths before this chain.
                    // The error-contract boundary also preserves existing business URL behavior.
                    authorize.requestMatchers(ApiErrorWriter::isBusinessRequest).authenticated();
                    // MVC still rejects undeclared business handlers; unknown roots stay denied.
                    authorize.anyRequest().denyAll();
                });
        http.formLogin(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .requestCache(AbstractHttpConfigurer::disable)
                .exceptionHandling(
                        errors -> {
                            errors.authenticationEntryPoint(
                                    (request, response, exception) ->
                                            writer.write(
                                                    request, response, ErrorCode.UNAUTHORIZED));
                            errors.accessDeniedHandler(accessDeniedHandler(writer));
                        });
        http.securityContext(
                config -> config.securityContextRepository(contexts).requireExplicitSave(true));
        http.csrf(config -> config.csrfTokenRepository(csrf));
        http.addFilterAfter(
                new SessionGuardFilter(current, writer, loginRecords),
                SecurityContextHolderFilter.class);
        return http.build();
    }

    private static AccessDeniedHandler accessDeniedHandler(ApiErrorWriter writer) {
        return (request, response, exception) -> {
            ErrorCode code =
                    exception instanceof CsrfException && ApiErrorWriter.isBusinessRequest(request)
                            ? ErrorCode.CSRF_INVALID
                            : ErrorCode.FORBIDDEN;
            writer.write(request, response, code);
        };
    }
}

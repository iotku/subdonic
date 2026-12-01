package net.iotku.subdonic.web;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;

import java.net.InetAddress;
import java.net.UnknownHostException;

@Configuration
@EnableConfigurationProperties(WebProperties.class)
public class SecurityConfig {

    /**
     * {@code /api/v1/**} is the bot's own internal API (it calls itself over localhost, unauthenticated), so only
     * accept it from loopback and never from a reverse proxy forwarding an outside request.
     */
    static boolean isInternalRequest(HttpServletRequest req) {
        if (req.getHeader("X-Forwarded-For") != null || req.getHeader("Forwarded") != null) return false;
        try {
            return InetAddress.getByName(req.getRemoteAddr()).isLoopbackAddress();
        } catch (UnknownHostException e) {
            return false;
        }
    }

    @Bean
    SecurityFilterChain filterChain(HttpSecurity http) throws Exception {
        CsrfTokenRequestAttributeHandler csrfHandler = new CsrfTokenRequestAttributeHandler();
        csrfHandler.setCsrfRequestAttributeName(null); // plain (non-XOR) token so the SPA can echo the cookie

        http
            .authorizeHttpRequests(auth -> auth
                .requestMatchers("/api/v1/**").access((authn, ctx) -> new AuthorizationDecision(isInternalRequest(ctx.getRequest())))
                .requestMatchers("/", "/index.html", "/app.js", "/admin.html", "/admin.js", "/style.css", "/error").permitAll()
                .requestMatchers("/web/api/**").authenticated()
                .anyRequest().denyAll())
            .oauth2Login(o -> o.defaultSuccessUrl("/", true))
            .logout(l -> l.logoutSuccessUrl("/"))
            .csrf(csrf -> csrf
                .csrfTokenRepository(CookieCsrfTokenRepository.withHttpOnlyFalse())
                .csrfTokenRequestHandler(csrfHandler)
                .ignoringRequestMatchers("/api/v1/**"))
            .exceptionHandling(e -> e.defaultAuthenticationEntryPointFor(
                    new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED),
                    PathPatternRequestMatcher.withDefaults().matcher("/web/api/**")))
            .headers(h -> h.contentSecurityPolicy(csp -> csp.policyDirectives(
                    "default-src 'self'; img-src 'self' https://cdn.discordapp.com data:; frame-ancestors 'none'")))
            .sessionManagement(Customizer.withDefaults());
        return http.build();
    }
}

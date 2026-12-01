package edu.team.harbor.store.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.*;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.*;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.LoginUrlAuthenticationEntryPoint;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.session.web.http.DefaultCookieSerializer;
import java.util.Map;

@Configuration
@org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity
public class FrameworkSecurityConfig {
    @Bean
    PasswordEncoder passwordEncoder() {
        // Accept both foundation BCrypt hashes and explicitly prefixed BCrypt hashes.
        var encoder = new DelegatingPasswordEncoder("bcrypt", Map.of("bcrypt", new BCryptPasswordEncoder()));
        encoder.setDefaultPasswordEncoderForMatches(new BCryptPasswordEncoder());
        return encoder;
    }

    @Bean
    @ConditionalOnWebApplication
    SecurityFilterChain storeSecurityFilterChain(HttpSecurity http, SecurityErrorWriter errors, edu.team.harbor.store.auth.repository.UserAccountRepository users) throws Exception {
        RequestMatcher api = request -> (request.getServletPath().startsWith("/api/") || request.getServletPath().startsWith("/internal/api/"));
        var login = new LoginUrlAuthenticationEntryPoint("/login");
        return http.addFilterBefore(new edu.team.harbor.store.auth.service.AccountSessionFilter(users),
                        org.springframework.security.web.authentication.AnonymousAuthenticationFilter.class)
                .authorizeHttpRequests(requests -> requests
                        .requestMatchers("/actuator/health", "/actuator/health/**", "/login", "/css/**", "/js/**", "/error").permitAll()
                        .requestMatchers("/internal/**").hasRole("ADMIN")
                        .requestMatchers("/api/v1/session", "/").authenticated()
                        .requestMatchers("/", "/products/**", "/orders/**", "/api/v1/products/**", "/api/v1/orders/**", "/api/v1/session").hasRole("CUSTOMER")
                        .anyRequest().denyAll())
                .exceptionHandling(exceptions -> exceptions
                        .authenticationEntryPoint((request, response, exception) -> {
                            if (api.matches(request)) errors.write(request, response, 401);
                            else login.commence(request, response, exception);
                        })
                        .accessDeniedHandler((request, response, exception) -> {
                            if (api.matches(request)) errors.write(request, response, 403);
                            else response.sendError(403);
                        }))
                .formLogin(form -> form.loginPage("/login")
                        .successHandler((request,response,authentication)->response.sendRedirect(request.getContextPath()+(authentication.getAuthorities().stream().anyMatch(a->a.getAuthority().equals("ROLE_ADMIN")) ? "/internal/diagnostics" : "/products")))
                        .failureUrl("/login?error").permitAll())
                .logout(logout -> logout.logoutSuccessUrl("/login?logout").invalidateHttpSession(true)
                        .clearAuthentication(true).deleteCookies("SESSION"))
                .httpBasic(AbstractHttpConfigurer::disable)
                .build();
    }

    @Bean
    DefaultCookieSerializer sessionCookieSerializer() {
        var cookie = new DefaultCookieSerializer();
        cookie.setUseHttpOnlyCookie(true);
        cookie.setSameSite("Lax");
        // Secure is selected automatically for HTTPS requests.
        return cookie;
    }
}

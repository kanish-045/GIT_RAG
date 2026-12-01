package com.example.Git_RAG.security;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.authentication.SimpleUrlAuthenticationSuccessHandler;
import org.springframework.stereotype.Component;
import org.springframework.web.util.UriComponentsBuilder;

import java.io.IOException;

/**
 * Redirects authenticated users to the configured frontend dashboard after OAuth2 login.
 */
@Component
public class OAuth2AuthenticationSuccessHandler extends SimpleUrlAuthenticationSuccessHandler {

    private final String dashboardRedirectUrl;

    public OAuth2AuthenticationSuccessHandler(
            @Value("${app.frontend.url:http://localhost:5173}") String frontendUrl,
            @Value("${app.frontend.dashboard-path:/dashboard}") String dashboardPath
    ) {
        String normalizedPath = dashboardPath.startsWith("/") ? dashboardPath : "/" + dashboardPath;
        this.dashboardRedirectUrl = UriComponentsBuilder.fromUriString(frontendUrl)
                .path(normalizedPath)
                .build()
                .toUriString();
        setDefaultTargetUrl(this.dashboardRedirectUrl);
    }

    @Override
    public void onAuthenticationSuccess(
            HttpServletRequest request,
            HttpServletResponse response,
            Authentication authentication
    ) throws IOException, ServletException {
        clearAuthenticationAttributes(request);
        getRedirectStrategy().sendRedirect(request, response, dashboardRedirectUrl);
    }
}

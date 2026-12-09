package com.example.project_management_app.security;

import com.example.project_management_app.service.OAuth2Service;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.web.authentication.SimpleUrlAuthenticationSuccessHandler;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.Map;

/**
 * Processes successful OAuth logins into local user credentials and redirects
 * the browser to the frontend with the resulting authentication details.
 */
@Component
public class OAuth2AuthenticationSuccessHandler extends SimpleUrlAuthenticationSuccessHandler {

    /**
     * Resolves provider profiles, creates local credentials, and builds frontend redirects.
     */
    @Autowired
    private OAuth2Service oAuth2Service;

    /**
     * Creates the success handler using the parent handler's default configuration.
     */
    public OAuth2AuthenticationSuccessHandler() {
        super();
    }

    /**
     * Builds the frontend redirect from a successful OAuth provider login.
     * Delegates other authentication types to the parent success handler.
     *
     * @param request the request that completed authentication
     * @param response the response used for the redirect
     * @param authentication the successful authentication result
     * @throws IOException if the redirect cannot be written
     * @throws ServletException if the parent handler fails
     */
    @Override
    public void onAuthenticationSuccess(HttpServletRequest request, HttpServletResponse response,
                                        Authentication authentication) throws IOException, ServletException {
        if (authentication instanceof OAuth2AuthenticationToken) {
            OAuth2AuthenticationToken oauthToken = (OAuth2AuthenticationToken) authentication;

            Map<String, String> userInfo = oAuth2Service.processOAuth2User(oauthToken);

            String redirectUrl = oAuth2Service.buildRedirectUrl(
                    userInfo.get("token"),
                    userInfo.get("username"),
                    userInfo.get("email")
            );

            getRedirectStrategy().sendRedirect(request, response, redirectUrl);
        } else {
            super.onAuthenticationSuccess(request, response, authentication);
        }
    }
}
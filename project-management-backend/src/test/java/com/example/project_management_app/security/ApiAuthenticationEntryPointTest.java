package com.example.project_management_app.security;

import com.example.project_management_app.security.OAuth2AuthenticationSuccessHandler;
import com.example.project_management_app.security.SecurityConfig;
import com.example.project_management_app.util.JwtUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.web.FilterChainProxy;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.junit.jupiter.SpringExtension;
import org.springframework.test.context.web.WebAppConfiguration;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@ExtendWith(SpringExtension.class)
@WebAppConfiguration
@TestPropertySource(properties = {"jwt.secret=test-only-signing-secret-at-least-32-bytes-long", "jwt.expiration=60000"})
@ContextConfiguration(classes = ApiAuthenticationEntryPointTest.TestConfiguration.class)
class ApiAuthenticationEntryPointTest {
    @Configuration
    @EnableWebMvc
    @Import(SecurityConfig.class)
    static class TestConfiguration {
        @Bean
        JwtUtil jwtUtil() {
            return new JwtUtil();
        }

        @Bean
        ClientRegistrationRepository registrations() {
            return new InMemoryClientRegistrationRepository(ClientRegistration.withRegistrationId("google")
                    .clientId("test-client")
                    .clientSecret("test-secret")
                    .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                    .redirectUri("{baseUrl}/login/oauth2/code/{registrationId}")
                    .authorizationUri("https://provider.example.test/authorize")
                    .tokenUri("https://provider.example.test/token")
                    .userInfoUri("https://provider.example.test/userinfo")
                    .userNameAttributeName("sub")
                    .scope("profile")
                    .build());
        }

        @Bean
        ProbeController probeController() {
            return new ProbeController();
        }
    }

    @RestController
    static class ProbeController {
        @RequestMapping({"/api/projects", "/api/ai/conversations", "/api/ai/conversations/7",
                "/api/ai/conversations/7/messages", "/api/auth/probe"})
        Map<String, Boolean> probe() {
            return Map.of("ok", true);
        }
    }

    @MockBean
    private OAuth2AuthenticationSuccessHandler successHandler;

    @Autowired
    private WebApplicationContext context;

    @Autowired
    private JwtUtil jwtUtil;

    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean(FilterChainProxy.class)).build();
    }

    @Test
    void missingTokenReturnsUnauthorizedInsteadOfLoginHtml() throws Exception {
        for (String path : new String[]{"/api/projects", "/api/ai/conversations"}) {
            for (String accept : new String[]{"application/json, text/plain, */*", "text/html"}) {
                MockHttpServletResponse response = mvc.perform(get(path).header("Accept", accept))
                        .andExpect(status().isUnauthorized()).andReturn().getResponse();
                assertNull(response.getHeader("Location"));
                assertFalse(response.getContentAsString().contains("Please sign in"));
            }
        }
    }

    @Test
    void invalidTokenReturnsUnauthorizedInsteadOfRedirect() throws Exception {
        mvc.perform(get("/api/projects").header("Authorization", "Bearer invalid-test-token"))
                .andExpect(status().isUnauthorized()).andExpect(header().doesNotExist("Location"));
    }

    @Test
    void expiredTokenReturnsUnauthorizedInsteadOfRedirect() throws Exception {
        ReflectionTestUtils.setField(jwtUtil, "expiration", -60000L);
        String expired;
        try {
            expired = jwtUtil.generateToken("test-user");
        } finally {
            ReflectionTestUtils.setField(jwtUtil, "expiration", 60000L);
        }
        mvc.perform(get("/api/projects").header("Authorization", "Bearer " + expired))
                .andExpect(status().isUnauthorized()).andExpect(header().doesNotExist("Location"));
    }

    @Test
    void validBearerTokenPreservesApiAccessAndHistoryMethods() throws Exception {
        String token = jwtUtil.generateToken("test-user");
        MockHttpServletRequestBuilder[] requests = {
                get("/api/projects"), get("/api/ai/conversations"), post("/api/ai/conversations"),
                get("/api/ai/conversations/7"), post("/api/ai/conversations/7/messages"),
                delete("/api/ai/conversations/7"), delete("/api/ai/conversations")
        };
        for (MockHttpServletRequestBuilder request : requests) {
            mvc.perform(request.header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk()).andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                    .andExpect(content().json("{\"ok\":true}"));
        }
    }

    @Test
    void publicAuthenticationEndpointsRemainAccessible() throws Exception {
        mvc.perform(post("/api/auth/probe")).andExpect(status().isOk());
    }

    @Test
    void oauthLoginStillRedirectsToProvider() throws Exception {
        String location = mvc.perform(get("/oauth2/authorization/google"))
                .andExpect(status().isFound()).andReturn().getResponse().getHeader("Location");
        assertNotNull(location);
        assertTrue(location.startsWith("https://provider.example.test/authorize?"));
        mvc.perform(get("/login")).andExpect(status().isOk());
    }
}

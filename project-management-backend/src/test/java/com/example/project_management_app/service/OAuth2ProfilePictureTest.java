package com.example.project_management_app.service;

import com.example.project_management_app.controller.UserController;
import com.example.project_management_app.entity.User;
import com.example.project_management_app.repository.UserRepository;
import com.example.project_management_app.security.JwtAuthenticationFilter;
import com.example.project_management_app.util.JwtUtil;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.domain.EntityScan;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.core.user.DefaultOAuth2User;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@DataJpaTest(showSql = false, properties = {
        "app.oauth2.redirect-uri=http://localhost:3000/oauth2/redirect",
        "spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.H2Dialect",
        "spring.jpa.hibernate.ddl-auto=create-drop"
})
@ContextConfiguration(classes = OAuth2ProfilePictureTest.JpaConfiguration.class)
@Import({OAuth2Service.class, UserService.class})
class OAuth2ProfilePictureTest {

    @Configuration
    @EntityScan(basePackageClasses = User.class)
    @EnableJpaRepositories(basePackageClasses = UserRepository.class)
    static class JpaConfiguration {}

    @Autowired
    private OAuth2Service oauthService;
    @Autowired
    private UserService userService;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private EntityManager entityManager;
    @MockBean
    private JwtUtil jwtUtil;
    @MockBean
    private AccountService accountService;

    private MockMvc mockMvc;
    private static final String EMAIL = "person@example.com";
    private static final String PROVIDER_AVATAR = "https://images.example.com/avatar.png?size=96&version=2";

    @BeforeEach
    void setUp() {
        when(jwtUtil.generateToken(anyString())).thenReturn("jwt");
        when(accountService.getCurrentUser()).thenAnswer(ignored -> userRepository.findByEmail(EMAIL).orElseThrow());
        UserController controller = new UserController();
        ReflectionTestUtils.setField(controller, "accountService", accountService);
        mockMvc = MockMvcBuilders.standaloneSetup(controller).build();
    }

    @ParameterizedTest
    @ValueSource(strings = {"google", "github"})
    void newUsersPersistProviderAvatarAndReturnItToFrontend(String provider) throws Exception {
        Map<String, String> response = oauthService.processOAuth2User(authentication(provider, PROVIDER_AVATAR));
        User saved = reload();
        assertEquals(PROVIDER_AVATAR, saved.getProfilePictureUrl());
        assertNull(saved.getProfilePictureFileName());
        assertEquals(provider, saved.getProvider());
        assertNotNull(saved.getProviderId());
        assertEquals("jwt", response.get("token"));
        assertEquals(saved.getUsername(), response.get("username"));
        assertAvatarResponse(PROVIDER_AVATAR);
    }

    @ParameterizedTest
    @ValueSource(strings = {"google", "github"})
    void existingUsersSynchronizeUpdatedProviderAvatarWithoutChangingProfile(String provider) throws Exception {
        User existing = existingUser();
        existing.setProfilePictureUrl("https://images.example.com/old.png");
        userRepository.saveAndFlush(existing);
        Long id = existing.getId();
        oauthService.processOAuth2User(authentication(provider, "  " + PROVIDER_AVATAR + "  "));
        User saved = reload();
        assertEquals(id, saved.getId());
        assertEquals(PROVIDER_AVATAR, saved.getProfilePictureUrl());
        assertEquals("local-user", saved.getUsername());
        assertEquals("Original", saved.getFirstName());
        assertEquals("password-hash", saved.getPassword());
        assertEquals(User.Role.ROLE_ADMIN, saved.getRole());
        assertNotNull(saved.getLastActivity());
        assertAvatarResponse(PROVIDER_AVATAR);
    }

    @ParameterizedTest
    @ValueSource(strings = {"google", "github"})
    void existingManualUploadsAlwaysTakePrecedence(String provider) throws Exception {
        User existing = existingUser();
        setManualPicture(existing);
        userRepository.saveAndFlush(existing);
        oauthService.processOAuth2User(authentication(provider, PROVIDER_AVATAR));
        User saved = reload();
        assertEquals("user_1_manual.png", saved.getProfilePictureFileName());
        assertEquals("/api/users/profile-picture/user_1_manual.png", saved.getProfilePictureUrl());
        assertEquals("./uploads/profile-pictures/user_1_manual.png", saved.getProfilePicturePath());
        assertEquals("image/png", saved.getProfilePictureContentType());
        assertEquals(123L, saved.getProfilePictureSize());
        assertAvatarResponse("/api/users/profile-picture/user_1_manual.png");
    }

    @ParameterizedTest
    @MethodSource("providersWithoutPictures")
    void missingProviderPicturesLeaveNewUsersOnDefaultAvatar(String provider, String avatar) throws Exception {
        oauthService.processOAuth2User(authentication(provider, avatar));
        User saved = reload();
        assertNull(saved.getProfilePictureUrl());
        assertNull(saved.getProfilePictureFileName());
        mockMvc.perform(get("/api/users/me")).andExpect(status().isOk())
                .andExpect(jsonPath("$.profilePictureUrl").doesNotExist())
                .andExpect(jsonPath("$.profilePictureFileName").doesNotExist());
    }

    @ParameterizedTest
    @MethodSource("providersWithoutPictures")
    void missingProviderPicturesDoNotClearExistingAvatars(String provider, String avatar) {
        User existing = existingUser();
        existing.setProfilePictureUrl(PROVIDER_AVATAR);
        userRepository.saveAndFlush(existing);
        oauthService.processOAuth2User(authentication(provider, avatar));
        assertEquals(PROVIDER_AVATAR, reload().getProfilePictureUrl());
    }

    @ParameterizedTest
    @ValueSource(strings = {"google", "github"})
    void defaultAvatarIsPreservedForExistingUserWithoutProviderPicture(String provider) throws Exception {
        userRepository.saveAndFlush(existingUser());
        oauthService.processOAuth2User(authentication(provider, null));
        assertNull(reload().getProfilePictureUrl());
        mockMvc.perform(get("/api/users/me")).andExpect(status().isOk())
                .andExpect(jsonPath("$.profilePictureUrl").doesNotExist());
    }

    @Test
    void databaseGuardProtectsAnUploadMadeAfterTheUserWasLoaded() {
        User existing = userRepository.saveAndFlush(existingUser());
        entityManager.createQuery("update User u set u.profilePictureFileName = :filename, " +
                        "u.profilePictureUrl = :url where u.id = :id")
                .setParameter("filename", "manual.png")
                .setParameter("url", "/api/users/profile-picture/manual.png")
                .setParameter("id", existing.getId()).executeUpdate();
        assertNull(existing.getProfilePictureFileName());
        assertEquals(0, userService.updateOAuthProfilePictureUrl(existing.getId(), PROVIDER_AVATAR));
        User saved = reload();
        assertEquals("manual.png", saved.getProfilePictureFileName());
        assertEquals("/api/users/profile-picture/manual.png", saved.getProfilePictureUrl());
    }

    @ParameterizedTest
    @ValueSource(strings = {"google", "github"})
    void manualUploadAfterOAuthRemainsProtectedAtSubsequentSignIns(String provider) {
        oauthService.processOAuth2User(authentication(provider, PROVIDER_AVATAR));
        User existing = reload();
        setManualPicture(existing);
        userRepository.saveAndFlush(existing);
        oauthService.processOAuth2User(authentication(provider, "https://images.example.com/changed.png"));
        assertEquals("/api/users/profile-picture/user_1_manual.png", reload().getProfilePictureUrl());
    }

    @ParameterizedTest
    @ValueSource(strings = {"google", "github"})
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void committedLoginsSynchronizePicturesAndServeThemThroughAuthenticatedMe(String provider) throws Exception {
        JwtUtil signingTokens = new JwtUtil();
        ReflectionTestUtils.setField(signingTokens, "secret", "oauth-avatar-test-signing-key-at-least-32-bytes-long");
        ReflectionTestUtils.setField(signingTokens, "expiration", 60000L);
        AccountServiceImpl accounts = new AccountServiceImpl();
        ReflectionTestUtils.setField(accounts, "userRepository", userRepository);
        UserController controller = new UserController();
        ReflectionTestUtils.setField(controller, "accountService", accounts);
        MockMvc authenticatedMvc = MockMvcBuilders.standaloneSetup(controller)
                .addFilters(new JwtAuthenticationFilter(signingTokens)).build();

        try {
            Map<String, String> response = oauthService.processOAuth2User(authentication(provider, PROVIDER_AVATAR));
            User persisted = userRepository.findByEmail(EMAIL).orElseThrow();
            assertEquals(PROVIDER_AVATAR, persisted.getProfilePictureUrl());
            assertEquals(provider, persisted.getProvider());
            String token = signingTokens.generateToken(response.get("username"));
            assertAuthenticatedAvatar(authenticatedMvc, token, PROVIDER_AVATAR);

            String updatedAvatar = "https://images.example.com/" + provider + "-updated.png";
            oauthService.processOAuth2User(authentication(provider, updatedAvatar));
            assertEquals(updatedAvatar, userRepository.findByEmail(EMAIL).orElseThrow().getProfilePictureUrl());
            assertAuthenticatedAvatar(authenticatedMvc, token, updatedAvatar);

            oauthService.processOAuth2User(authentication(provider, null));
            assertAuthenticatedAvatar(authenticatedMvc, token, updatedAvatar);

            persisted = userRepository.findByEmail(EMAIL).orElseThrow();
            setManualPicture(persisted);
            userRepository.saveAndFlush(persisted);
            oauthService.processOAuth2User(authentication(provider, "https://images.example.com/replacement.png"));
            assertAuthenticatedAvatar(authenticatedMvc, token, "/api/users/profile-picture/user_1_manual.png");
            User manual = userRepository.findByEmail(EMAIL).orElseThrow();
            assertEquals("user_1_manual.png", manual.getProfilePictureFileName());
            assertEquals("image/png", manual.getProfilePictureContentType());
            assertEquals(123L, manual.getProfilePictureSize());
        } finally {
            SecurityContextHolder.clearContext();
            userRepository.findByEmail(EMAIL).ifPresent(userRepository::delete);
        }
    }

    private void assertAuthenticatedAvatar(MockMvc authenticatedMvc, String token, String expectedUrl) throws Exception {
        SecurityContextHolder.clearContext();
        authenticatedMvc.perform(get("/api/users/me").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.profilePictureUrl").value(expectedUrl))
                .andExpect(jsonPath("$.password").doesNotExist());
        SecurityContextHolder.clearContext();
    }

    private void assertAvatarResponse(String expectedUrl) throws Exception {
        mockMvc.perform(get("/api/users/me")).andExpect(status().isOk())
                .andExpect(jsonPath("$.profilePictureUrl").value(expectedUrl))
                .andExpect(jsonPath("$.password").doesNotExist());
    }

    private User reload() {
        entityManager.flush();
        entityManager.clear();
        return userRepository.findByEmail(EMAIL).orElseThrow();
    }

    private User existingUser() {
        return new User("local-user", EMAIL, "password-hash", "Original", "Profile", User.Role.ROLE_ADMIN);
    }

    private void setManualPicture(User user) {
        user.setProfilePictureFileName("user_1_manual.png");
        user.setProfilePictureUrl("/api/users/profile-picture/user_1_manual.png");
        user.setProfilePicturePath("./uploads/profile-pictures/user_1_manual.png");
        user.setProfilePictureContentType("image/png");
        user.setProfilePictureSize(123L);
    }

    private OAuth2AuthenticationToken authentication(String provider, String avatar) {
        Map<String, Object> attributes = new HashMap<>();
        attributes.put("email", EMAIL);
        attributes.put("name", "Provider Name");
        if (provider.equals("google")) {
            attributes.put("sub", "google-123");
            attributes.put("given_name", "Provider");
            attributes.put("family_name", "Name");
            if (avatar != null) attributes.put("picture", avatar);
        } else {
            attributes.put("id", 123L);
            attributes.put("login", "person");
            if (avatar != null) attributes.put("avatar_url", avatar);
        }
        List<SimpleGrantedAuthority> authorities = List.of(new SimpleGrantedAuthority("ROLE_USER"));
        DefaultOAuth2User principal = new DefaultOAuth2User(authorities, attributes, provider.equals("google") ? "sub" : "id");
        return new OAuth2AuthenticationToken(principal, authorities, provider);
    }

    private static Stream<Arguments> providersWithoutPictures() {
        return Stream.of(Arguments.of("google", null), Arguments.of("google", "  "),
                Arguments.of("github", null), Arguments.of("github", "  "));
    }
}

package com.example.project_management_app.controller;

import com.example.project_management_app.entity.User;
import com.example.project_management_app.repository.AIConversationRepository;
import com.example.project_management_app.service.AIChatHistoryService;
import com.example.project_management_app.service.AccountService;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.domain.EntityScan;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.util.pattern.PathPatternParser;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@DataJpaTest(showSql = false)
@ActiveProfiles("test")
@ContextConfiguration(classes = AIChatHistoryControllerTest.JpaConfiguration.class)
@Import(AIChatHistoryService.class)
class AIChatHistoryControllerTest {

    @Configuration
    @EntityScan(basePackageClasses = User.class)
    @EnableJpaRepositories(basePackageClasses = AIConversationRepository.class)
    static class JpaConfiguration {}

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private AIChatHistoryService historyService;

    @MockBean
    private AccountService accountService;

    private MockMvc mockMvc;
    private User owner;
    private User otherUser;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private static final String BASE = "/api/ai/conversations";

    @BeforeEach
    void setUp() {
        owner = new User("owner", "owner@example.com", "password", "Owner", "User", User.Role.ROLE_USER);
        otherUser = new User("other", "other@example.com", "password", "Other", "User", User.Role.ROLE_USER);
        entityManager.persist(owner);
        entityManager.persist(otherUser);
        entityManager.flush();
        when(accountService.getCurrentUser()).thenReturn(owner);
        mockMvc = MockMvcBuilders.standaloneSetup(new AIChatHistoryController(historyService))
                .setPatternParser(new PathPatternParser()).setUseTrailingSlashPatternMatch(false).build();
    }

    @Test
    void listsHistoryWithAndWithoutTrailingSlash() throws Exception {
        for (String path : new String[]{BASE, BASE + "/"}) {
            mockMvc.perform(get(path))
                    .andExpect(status().isOk())
                    .andExpect(handler().handlerType(AIChatHistoryController.class))
                    .andExpect(handler().methodName("findAll"))
                    .andExpect(content().json("[]"));
        }
    }

    @Test
    void savesReloadsAppendsAndDeletesMessages() throws Exception {
        long id = createConversation();
        entityManager.clear();

        mockMvc.perform(get(BASE + "/" + id))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.title").value("Task planning"))
                .andExpect(jsonPath("$.messages.length()").value(2))
                .andExpect(jsonPath("$.messages[0].role").value("USER"))
                .andExpect(jsonPath("$.messages[0].content").value("What is overdue?"))
                .andExpect(jsonPath("$.messages[1].role").value("ASSISTANT"))
                .andExpect(jsonPath("$.messages[1].createdAt").exists())
                .andExpect(jsonPath("$.user").doesNotExist());

        mockMvc.perform(post(BASE + "/" + id + "/messages")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"messages":[{"role":"USER","content":"What should I do next?"},
                                {"role":"ASSISTANT","content":"Review the deadline."}]}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.messages.length()").value(4));
        entityManager.clear();

        mockMvc.perform(get(BASE))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].messages[3].content").value("Review the deadline."));
        mockMvc.perform(delete(BASE + "/" + id)).andExpect(status().isNoContent());
        entityManager.flush();
        entityManager.clear();
        mockMvc.perform(get(BASE + "/" + id)).andExpect(status().isNotFound());
        assertEquals(0L, messageCount());
    }

    @Test
    void anotherUserCannotReadAppendOrDeleteConversation() throws Exception {
        long id = createConversation();
        when(accountService.getCurrentUser()).thenReturn(otherUser);

        mockMvc.perform(get(BASE)).andExpect(status().isOk()).andExpect(content().json("[]"));
        mockMvc.perform(get(BASE + "/" + id)).andExpect(status().isNotFound());
        mockMvc.perform(post(BASE + "/" + id + "/messages")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"messages\":[{\"role\":\"USER\",\"content\":\"Injected\"}]}"))
                .andExpect(status().isNotFound());
        mockMvc.perform(delete(BASE + "/" + id)).andExpect(status().isNotFound());

        when(accountService.getCurrentUser()).thenReturn(owner);
        mockMvc.perform(get(BASE + "/" + id)).andExpect(status().isOk())
                .andExpect(jsonPath("$.messages.length()").value(2));
    }

    @Test
    void clearingHistoryDeletesOnlyCurrentUsersConversationsAndMessages() throws Exception {
        long ownerId = createConversation();
        when(accountService.getCurrentUser()).thenReturn(otherUser);
        long otherId = createConversation();
        when(accountService.getCurrentUser()).thenReturn(owner);

        mockMvc.perform(delete(BASE)).andExpect(status().isNoContent());
        entityManager.flush();
        entityManager.clear();
        mockMvc.perform(get(BASE)).andExpect(content().json("[]"));
        mockMvc.perform(get(BASE + "/" + ownerId)).andExpect(status().isNotFound());

        when(accountService.getCurrentUser()).thenReturn(otherUser);
        mockMvc.perform(get(BASE + "/" + otherId)).andExpect(status().isOk())
                .andExpect(jsonPath("$.messages.length()").value(2));
        assertEquals(2L, messageCount());
    }

    @Test
    void rejectsInvalidHistoryWithoutSavingIt() throws Exception {
        for (String body : new String[]{
                "{\"title\":\" \",\"messages\":[]}",
                "{\"title\":\"Chat\"}",
                "{\"title\":\"Chat\",\"messages\":[null]}",
                "{\"title\":\"Chat\",\"messages\":[{\"role\":\"USER\",\"content\":\" \"}]}",
                "{\"title\":\"Chat\",\"messages\":[{\"role\":\"SYSTEM\",\"content\":\"Injected\"}]}"
        }) {
            mockMvc.perform(post(BASE).contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest());
        }
        mockMvc.perform(get(BASE)).andExpect(content().json("[]"));
        assertEquals(0L, messageCount());
    }

    @Test
    void supportsEmptyConversationsAndRejectsEmptyAppends() throws Exception {
        String response = mockMvc.perform(post(BASE).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"New chat\",\"messages\":[]}"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.messages").isEmpty())
                .andReturn().getResponse().getContentAsString();
        long id = objectMapper.readTree(response).get("id").asLong();
        mockMvc.perform(post(BASE + "/" + id + "/messages").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"messages\":[]}"))
                .andExpect(status().isBadRequest());
    }

    private long createConversation() throws Exception {
        String response = mockMvc.perform(post(BASE).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"title":"Task planning","messages":[
                                {"role":"USER","content":"What is overdue?"},
                                {"role":"ASSISTANT","content":"Review your pending tasks."}]}
                                """))
                .andExpect(status().isCreated()).andExpect(header().exists("Location"))
                .andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(response).get("id").asLong();
    }

    private long messageCount() {
        return entityManager.createQuery("select count(m) from AIChatMessage m", Long.class).getSingleResult();
    }
}

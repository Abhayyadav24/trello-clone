package com.example.trello_clone;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
class RbacPermissionTest {

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;

    private String registerAndLogin(String email, String name) throws Exception {
        mvc.perform(post("/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(new java.util.LinkedHashMap<String, String>() {{
                            put("email", email);
                            put("password", "secret123");
                            put("name", name);
                        }})))
                .andExpect(status().isCreated());

        MvcResult res = mvc.perform(post("/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"password\":\"secret123\"}"))
                .andExpect(status().isOk())
                .andReturn();

        JsonNode node = mapper.readTree(res.getResponse().getContentAsString());
        return node.get("token").asString();
    }

    private long userIdOf(String token) throws Exception {
        MvcResult res = mvc.perform(get("/me").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn();
        return mapper.readTree(res.getResponse().getContentAsString()).get("id").asLong();
    }

    @Test
    void rbacMatrixAndInviteFlowAreEnforcedOnServer() throws Exception {
        String p = String.valueOf(System.nanoTime());
        String ownerTok = registerAndLogin("owner_" + p + "@test.com", "Owner");
        String adminTok = registerAndLogin("admin_" + p + "@test.com", "Admin");
        String memberTok = registerAndLogin("member_" + p + "@test.com", "Member");
        String viewerTok = registerAndLogin("viewer_" + p + "@test.com", "Viewer");
        String outsiderTok = registerAndLogin("outsider_" + p + "@test.com", "Outsider");

        long viewerId = userIdOf(viewerTok);

        // Unauthenticated fails 401
        mvc.perform(get("/workspaces")).andExpect(status().isUnauthorized());

        // Owner creates workspace
        MvcResult wsRes = mvc.perform(post("/workspaces")
                        .header("Authorization", "Bearer " + ownerTok)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"RBAC Team\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        long wsId = mapper.readTree(wsRes.getResponse().getContentAsString()).get("id").asLong();

        // Add Admin, Member directly; Viewer via Invite token
        mvc.perform(post("/workspaces/" + wsId + "/members")
                        .header("Authorization", "Bearer " + ownerTok)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"admin_" + p + "@test.com\",\"role\":\"ADMIN\"}"))
                .andExpect(status().isCreated());

        mvc.perform(post("/workspaces/" + wsId + "/members")
                        .header("Authorization", "Bearer " + adminTok)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"member_" + p + "@test.com\",\"role\":\"MEMBER\"}"))
                .andExpect(status().isCreated());

        MvcResult invRes = mvc.perform(post("/workspaces/" + wsId + "/invites")
                        .header("Authorization", "Bearer " + adminTok)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"role\":\"VIEWER\",\"ttlHours\":24}"))
                .andExpect(status().isCreated())
                .andReturn();
        String inviteToken = mapper.readTree(invRes.getResponse().getContentAsString()).get("token").asString();

        mvc.perform(post("/invites/" + inviteToken + "/accept")
                        .header("Authorization", "Bearer " + viewerTok))
                .andExpect(status().isOk());

        // Admin creates board; Member creates list & card
        MvcResult boardRes = mvc.perform(post("/workspaces/" + wsId + "/boards")
                        .header("Authorization", "Bearer " + adminTok)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Sprint 1\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        long boardId = mapper.readTree(boardRes.getResponse().getContentAsString()).get("id").asLong();

        MvcResult listRes = mvc.perform(post("/boards/" + boardId + "/lists")
                        .header("Authorization", "Bearer " + memberTok)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"To Do\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        long listId = mapper.readTree(listRes.getResponse().getContentAsString()).get("id").asLong();

        MvcResult cardRes = mvc.perform(post("/lists/" + listId + "/cards")
                        .header("Authorization", "Bearer " + memberTok)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"Task 1\",\"description\":\"desc\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        long cardId = mapper.readTree(cardRes.getResponse().getContentAsString()).get("id").asLong();

        // Outsider cannot view workspace boards or board
        mvc.perform(get("/workspaces/" + wsId + "/boards").header("Authorization", "Bearer " + outsiderTok))
                .andExpect(status().isForbidden());
        mvc.perform(get("/boards/" + boardId).header("Authorization", "Bearer " + outsiderTok))
                .andExpect(status().isForbidden());

        // Viewer can read, but ALL writes are 403
        mvc.perform(get("/boards/" + boardId).header("Authorization", "Bearer " + viewerTok))
                .andExpect(status().isOk());
        mvc.perform(post("/lists/" + listId + "/cards")
                        .header("Authorization", "Bearer " + viewerTok)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"Hack\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(put("/cards/" + cardId)
                        .header("Authorization", "Bearer " + viewerTok)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"Hack\",\"version\":0}"))
                .andExpect(status().isForbidden());
        mvc.perform(delete("/cards/" + cardId).header("Authorization", "Bearer " + viewerTok))
                .andExpect(status().isForbidden());

        // Member cannot create board or archive workspace
        mvc.perform(post("/workspaces/" + wsId + "/boards")
                        .header("Authorization", "Bearer " + memberTok)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Denied\"}"))
                .andExpect(status().isForbidden());

        // Admin cannot archive workspace (OWNER only)
        mvc.perform(delete("/workspaces/" + wsId).header("Authorization", "Bearer " + adminTok))
                .andExpect(status().isForbidden());

        // Admin removes Viewer -> Viewer immediately loses read access
        mvc.perform(delete("/workspaces/" + wsId + "/members/" + viewerId)
                        .header("Authorization", "Bearer " + adminTok))
                .andExpect(status().isNoContent());
        mvc.perform(get("/boards/" + boardId).header("Authorization", "Bearer " + viewerTok))
                .andExpect(status().isForbidden());

        // Owner can archive workspace
        mvc.perform(delete("/workspaces/" + wsId).header("Authorization", "Bearer " + ownerTok))
                .andExpect(status().isNoContent());
    }

    @Test
    void staticFrontendAssetsAreServedWithoutToken() throws Exception {
        mvc.perform(get("/")).andExpect(status().isOk());
        mvc.perform(get("/index.html")).andExpect(status().isOk());
        mvc.perform(get("/style.css")).andExpect(status().isOk());
        mvc.perform(get("/app.js")).andExpect(status().isOk());
    }
}

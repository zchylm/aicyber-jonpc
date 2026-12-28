package com.aicyber.backend.auth;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.util.UUID;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {
        "jonpc.email.provider=resend", "jonpc.email.dispatch-enabled=false",
        "jonpc.email.resend.base-url=http://127.0.0.1:1",
        "jonpc.auth.email-verification-enabled=true",
        "jonpc.auth.email-verification-url=https://jonpc.com.au/"
})
@ActiveProfiles("local")
@AutoConfigureMockMvc
@Transactional
class StorefrontAccountIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper json;

    @Test
    void bothStorefrontDomainsSupportAuthenticatedRequests() throws Exception {
        for (String origin : new String[]{"https://jonpc.com.au", "https://www.jonpc.com.au"}) {
            mvc.perform(options("/api/auth/me").header("Origin", origin)
                    .header("Access-Control-Request-Method", "GET")
                    .header("Access-Control-Request-Headers", "authorization,content-type"))
                    .andExpect(status().isOk())
                    .andExpect(header().string("Access-Control-Allow-Origin", origin));
        }
    }

    @Test
    void registrationConfirmationAndLoginUseTheStorefrontOrigin() throws Exception {
        String email = UUID.randomUUID() + "@example.test";
        String credentials = "\"email\":\"" + email + "\",\"password\":\"local-test-only\"";
        mvc.perform(post("/api/auth/register").contentType("application/json")
                        .content("{" + credentials + ",\"displayName\":\"Test Buyer\"}"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.user.emailVerified").value(false));
        String body = db.queryForObject("""
                SELECT text_body FROM transactional_email_outbox
                 WHERE recipient_email = ? AND message_type = 'ACCOUNT_VERIFICATION'
                """, String.class, email);
        var link = Pattern.compile(Pattern.quote("https://jonpc.com.au/?verifyEmailToken=")
                + "([a-zA-Z0-9_-]+)").matcher(body);
        assertTrue(link.find(), "Verification link did not target the storefront");
        mvc.perform(post("/api/auth/email-verification/confirm").contentType("application/json")
                .content("{\"token\":\"" + link.group(1) + "\"}")).andExpect(status().isOk());
        String response = mvc.perform(post("/api/auth/login").contentType("application/json")
                        .content("{" + credentials + "}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.user.emailVerified").value(true))
                .andReturn().getResponse().getContentAsString();
        String token = json.readTree(response).path("accessToken").asString();
        mvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + token)
                        .header("Origin", "https://jonpc.com.au"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.email").value(email))
                .andExpect(jsonPath("$.emailVerified").value(true));
    }
}

package com.tomato.live;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.tomato.live.auth.TokenService;
import com.tomato.live.user.Role;
import com.tomato.live.user.User;
import com.tomato.live.user.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.FilterChainProxy;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.Date;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = "tomato.evaluation.enabled=false")
@Import({TestcontainersConfiguration.class, AuthenticationTests.Probes.class})
@Transactional
class AuthenticationTests {
    @Autowired UserRepository users;
    @Autowired PasswordEncoder passwords;
    @Autowired TokenService tokens;
    @Autowired ObjectMapper mapper;
    @Autowired JdbcTemplate jdbc;
    MockMvc mvc;

    @RestController
    static class Probes {
        @GetMapping("/api/admin/check")
        String read() { return "ok"; }

    }

    @BeforeEach
    void setup(@Autowired WebApplicationContext context, @Autowired FilterChainProxy filters) {
        mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(filters).build();
    }

    @Test
    void disabledEvaluationIsAbsentFromDocumentation() throws Exception {
        mvc.perform(get("/v3/api-docs")).andExpect(status().isOk())
                .andExpect(jsonPath("$.paths['/api/eval/actors']").doesNotExist());
    }

    @Test
    void disabledEvaluationCannotCreateAccounts() throws Exception {
        long before = users.count();
        mvc.perform(post("/api/eval/actors").contentType("application/json").content("""
                {"riders":0,"customers":1,"restaurants":0,"near":{"lat":0,"lng":0},"rider_capacity":2}
                """)).andExpect(status().isUnauthorized());
        assertEquals(before, users.count());
    }

    User account(Role role) {
        return users.saveAndFlush(new User("Test", role + "@example.test", passwords.encode("sample"), role));
    }

    @Test
    void loginReturnsUsableTokenAndRejectsInvalidInput() throws Exception {
        User customer = account(Role.CUSTOMER);
        var request = post("/api/auth/login").contentType("application/json");
        mvc.perform(request.content("{}")).andExpect(status().isBadRequest()).andExpect(jsonPath("$.status").value(400));
        mvc.perform(request.content("""
                {"email":"CUSTOMER@example.test","password":"wrong"}
                """)).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.status").value(401));
        String body = mvc.perform(request.content("""
                {"email":"CUSTOMER@example.test","password":"sample"}
                """)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String token = mapper.readTree(body).get("token").asString();
        mvc.perform(post("/api/orders").header("Authorization", "Bearer " + token)).andExpect(status().isBadRequest());
        mvc.perform(post("/api/orders")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/orders").header("Authorization", "Bearer " + token + "xx"))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.status").value(401));
        jdbc.update("update users set is_active=false where id=?", customer.getId());
        entityManager.clear();
        mvc.perform(post("/api/orders").header("Authorization", "Bearer " + token)).andExpect(status().isUnauthorized());
    }

    @Autowired jakarta.persistence.EntityManager entityManager;

    @Test
    void rejectsExpiredSignedToken(@org.springframework.beans.factory.annotation.Value("${tomato.jwt-secret}") String key)
            throws Exception {
        User user = account(Role.CUSTOMER);
        var claims = new JWTClaimsSet.Builder().issuer("tomato-live").subject(user.getId().toString())
                .claim("role", "CUSTOMER").expirationTime(Date.from(Instant.now().minusSeconds(300))).build();
        var expired = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims);
        expired.sign(new MACSigner(key));
        mvc.perform(post("/api/orders").header("Authorization", "Bearer " + expired.serialize()))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void rejectsPasswordsOverBcryptByteLimit() throws Exception {
        String body = mapper.writeValueAsString(java.util.Map.of(
                "email", "customer@example.test", "password", "é".repeat(37)));
        mvc.perform(post("/api/auth/login").contentType("application/json").content(body))
                .andExpect(status().isBadRequest());
    }

    @Test
    void checksRolesAndRiderIdentity() throws Exception {
        User rider = account(Role.RIDER);
        String bearer = "Bearer " + tokens.issue(rider);
        mvc.perform(get("/api/riders/{id}/offers", rider.getId()).header("Authorization", bearer))
                .andExpect(status().isOk());
        mvc.perform(get("/api/riders/{id}/offers", UUID.randomUUID()).header("Authorization", bearer))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.status").value(403));
        mvc.perform(post("/api/orders").header("Authorization", bearer)).andExpect(status().isForbidden());
        String restaurant = "Bearer " + tokens.issue(account(Role.RESTAURANT));
        mvc.perform(post("/api/orders/{id}/status", UUID.randomUUID()).header("Authorization", restaurant)
                .contentType("application/json").content("{\"status\":\"ACCEPTED\"}"))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/admin/check").header("Authorization", restaurant)).andExpect(status().isForbidden());
        mvc.perform(get("/api/admin/check").header("Authorization", "Bearer " + tokens.issue(account(Role.ADMIN))))
                .andExpect(status().isOk());
    }
}

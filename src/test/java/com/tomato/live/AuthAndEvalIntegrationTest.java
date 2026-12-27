package com.tomato.live;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.live.auth.JwtService;
import com.tomato.live.rider.Rider;
import com.tomato.live.rider.RiderRepository;
import com.tomato.live.user.Role;
import com.tomato.live.user.User;
import com.tomato.live.user.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AuthAndEvalIntegrationTest {

    @Autowired MockMvc mockMvc;
    @Autowired ObjectMapper objectMapper;
    @Autowired UserRepository userRepository;
    @Autowired RiderRepository riderRepository;
    @Autowired JwtService jwtService;

    @Test
    void registerLoginAndMeFlowWorks() throws Exception {
        String email = "alice-" + UUID.randomUUID() + "@test.com";
        MvcResult reg = mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email": "%s",
                                  "password": "Password123!",
                                  "fullName": "Alice Customer",
                                  "role": "CUSTOMER"
                                }
                                """.formatted(email)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.token").isNotEmpty())
                .andExpect(jsonPath("$.tokenType").value("Bearer"))
                .andExpect(jsonPath("$.user.role").value("CUSTOMER"))
                .andReturn();

        String token = objectMapper.readTree(reg.getResponse().getContentAsString()).get("token").asText();

        // /api/auth/me requires valid JWT
        mockMvc.perform(get("/api/auth/me"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

        mockMvc.perform(get("/api/auth/me")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value(email));

        // Customer cannot access admin endpoint
        mockMvc.perform(get("/api/admin/summary")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        // Customer cannot create a restaurant
        mockMvc.perform(post("/api/restaurants")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name": "Blocked Kitchen", "lat": 13.08, "lng": 80.27}
                                """))
                .andExpect(status().isForbidden());

        // Login returns fresh valid token
        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email": "%s", "password": "Password123!"}
                                """.formatted(email)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.token").isNotEmpty());
    }

    @Test
    void selfRegisterAsAdminIsForbidden() throws Exception {
        mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email": "hacker-%s@test.com",
                                  "password": "Password123!",
                                  "fullName": "Hacker",
                                  "role": "ADMIN"
                                }
                                """.formatted(UUID.randomUUID())))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ADMIN_SELF_REGISTER_FORBIDDEN"));
    }

    @Test
    void adminCanAccessSummaryAndRestaurantOwnerCanCreateRestaurant() throws Exception {
        User admin = userRepository.save(new User(null, "admin-" + UUID.randomUUID() + "@test.com", "hash", "Admin", Role.ADMIN));
        String adminToken = jwtService.generateToken(admin);

        mockMvc.perform(get("/api/admin/summary")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalUsers").isNumber());

        MvcResult reg = mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email": "chef-%s@test.com",
                                  "password": "Password123!",
                                  "fullName": "Chef",
                                  "role": "RESTAURANT"
                                }
                                """.formatted(UUID.randomUUID())))
                .andExpect(status().isCreated())
                .andReturn();

        String ownerToken = objectMapper.readTree(reg.getResponse().getContentAsString()).get("token").asText();

        mockMvc.perform(post("/api/restaurants")
                        .header("Authorization", "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name": "Madras Curry House", "address": "T Nagar", "lat": 13.04, "lng": 80.23}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.name").value("Madras Curry House"));
    }

    @Test
    void evalActorsEndpointCreatesRealActorsWithValidTokensAndCapacity() throws Exception {
        MvcResult result = mockMvc.perform(post("/api/eval/actors")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "riders": 3,
                                  "restaurants": 2,
                                  "customers": 4,
                                  "near": {
                                    "lat": 13.0827,
                                    "lng": 80.2707
                                  },
                                  "rider_capacity": 2
                                }
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.riders.length()").value(3))
                .andExpect(jsonPath("$.restaurants.length()").value(2))
                .andExpect(jsonPath("$.customers.length()").value(4))
                .andReturn();

        JsonNode root = objectMapper.readTree(result.getResponse().getContentAsString());
        UUID firstRiderId = UUID.fromString(root.get("riders").get(0).get("id").asText());
        String firstCustomerToken = root.get("customers").get(0).get("token").asText();

        Rider rider = riderRepository.findById(firstRiderId).orElseThrow();
        assertThat(rider.getMaxCapacity()).isEqualTo(2);
        assertThat(rider.getCurrentLat()).isNotNull();

        // Returned customer token actually authenticates against /api/auth/me
        mockMvc.perform(get("/api/auth/me")
                        .header("Authorization", "Bearer " + firstCustomerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("CUSTOMER"));
    }
}

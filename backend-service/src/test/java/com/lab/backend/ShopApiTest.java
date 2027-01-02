package com.lab.backend;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(properties = "lab.instance-id=test-1")
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class ShopApiTest {

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    UserCache userCache;

    // Three users, two products, three orders. User 1 spent 2,500 over 2 orders, user 2 spent 1,500,
    // user 3 has none. Product 2 has 1 item left.
    @BeforeEach
    void data() {
        userCache.clear();                                                   // the Spring context, and its cache, outlive each test
        jdbc.sql("TRUNCATE orders, products, users RESTART IDENTITY CASCADE").update();
        jdbc.sql("""
                INSERT INTO users (id, name, email, created_at) VALUES
                  (1, 'User 1', 'user1@example.com', now()),
                  (2, 'User 2', 'user2@example.com', now()),
                  (3, 'User 3', 'user3@example.com', now())
                """).update();
        jdbc.sql("INSERT INTO products (id, name, price_cents, stock) VALUES (1, 'P1', 500, 10), (2, 'P2', 1000, 1)")
                .update();
        jdbc.sql("""
                INSERT INTO orders (user_id, product_id, quantity, amount_cents, created_at) VALUES
                  (1, 1, 1,  500, now() - interval '2 days'),
                  (1, 2, 2, 2000, now() - interval '1 day'),
                  (2, 1, 3, 1500, now())
                """).update();
    }

    int orderCount() {
        return jdbc.sql("SELECT count(*) FROM orders").query(Integer.class).single();
    }

    int stockOf(long productId) {
        return jdbc.sql("SELECT stock FROM products WHERE id = :id").param("id", productId).query(Integer.class).single();
    }

    // --- reads

    @Test
    void userByPrimaryKey() throws Exception {
        mvc.perform(get("/users/2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value("user2@example.com"))
                .andExpect(jsonPath("$.servedBy").value("test-1"));
    }

    @Test
    void unknownUserIs404() throws Exception {
        mvc.perform(get("/users/999")).andExpect(status().isNotFound());
    }

    @Test
    void userByEmail() throws Exception {
        mvc.perform(get("/users").param("email", "user3@example.com"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(3));
        mvc.perform(get("/users").param("email", "nobody@example.com")).andExpect(status().isNotFound());
    }

    @Test
    void ordersOfOneUserNewestFirst() throws Exception {
        mvc.perform(get("/users/1/orders"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.orders.length()").value(2))
                .andExpect(jsonPath("$.orders[0].amountCents").value(2000))
                .andExpect(jsonPath("$.orders[1].amountCents").value(500));
    }

    @Test
    void topUsersBySpend() throws Exception {
        mvc.perform(get("/stats/top-users"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.users.length()").value(2))
                .andExpect(jsonPath("$.users[0].userId").value(1))
                .andExpect(jsonPath("$.users[0].orders").value(2))
                .andExpect(jsonPath("$.users[0].totalCents").value(2500))
                .andExpect(jsonPath("$.users[1].userId").value(2));
    }

    @Test
    void loopAndJoinReturnTheSameUsersAndOrdersInDifferentNumbersOfQueries() throws Exception {
        String loop = mvc.perform(get("/users/with-orders").param("limit", "3").param("strategy", "loop"))
                .andExpect(jsonPath("$.queries").value(4))                   // 1 for the users + 1 per user
                .andReturn().getResponse().getContentAsString();
        String join = mvc.perform(get("/users/with-orders").param("limit", "3").param("strategy", "join"))
                .andExpect(jsonPath("$.queries").value(1))
                .andExpect(jsonPath("$.users[0].orders.length()").value(2))
                .andExpect(jsonPath("$.users[2].orders.length()").value(0))  // user 3: LEFT JOIN keeps them
                .andReturn().getResponse().getContentAsString();

        assertThat(join.replace("\"join\"", "").replaceAll("\"queries\":\\d+", ""))
                .isEqualTo(loop.replace("\"loop\"", "").replaceAll("\"queries\":\\d+", ""));
    }

    // --- the in-process LRU cache in front of /users/{id}

    @Test
    void theSecondLookupIsAHitAndDoesNotSeeChangesInPostgres() throws Exception {
        mvc.perform(get("/users/2")).andExpect(header().string("X-Cache", "MISS"));
        mvc.perform(get("/users/2"))
                .andExpect(header().string("X-Cache", "HIT"))
                .andExpect(jsonPath("$.name").value("User 2"));

        jdbc.sql("UPDATE users SET name = 'Renamed' WHERE id = 2").update();

        mvc.perform(get("/users/2"))                                          // stale: no TTL, no invalidation yet
                .andExpect(header().string("X-Cache", "HIT"))
                .andExpect(jsonPath("$.name").value("User 2"));
    }

    @Test
    void unknownUsersAreNeverCached() throws Exception {
        mvc.perform(get("/users/999")).andExpect(status().isNotFound()).andExpect(header().string("X-Cache", "MISS"));
        mvc.perform(get("/users/999")).andExpect(status().isNotFound()).andExpect(header().string("X-Cache", "MISS"));

        assertThat(userCache.stats().size()).isZero();
    }

    @Test
    void cacheStatsCountHitsAndMisses() throws Exception {
        mvc.perform(get("/users/1"));                                         // miss
        mvc.perform(get("/users/1"));                                         // hit
        mvc.perform(get("/users/1"));                                         // hit
        mvc.perform(get("/users/3"));                                         // miss

        mvc.perform(get("/cache/stats"))
                .andExpect(jsonPath("$.users.hits").value(2))
                .andExpect(jsonPath("$.users.misses").value(2))
                .andExpect(jsonPath("$.users.hitRatio").value(0.5))
                .andExpect(jsonPath("$.users.size").value(2))
                .andExpect(jsonPath("$.users.capacity").value(10000))
                .andExpect(jsonPath("$.servedBy").value("test-1"));
    }

    // --- the transaction

    @Test
    void placingAnOrderWritesTheOrderAndLowersTheStock() throws Exception {
        mvc.perform(post("/orders").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\": 3, \"productId\": 1, \"quantity\": 2}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.amountCents").value(1000));

        assertThat(orderCount()).isEqualTo(4);
        assertThat(stockOf(1)).isEqualTo(8);
    }

    @Test
    void aFailureAfterBothWritesRollsBothBack() throws Exception {
        mvc.perform(post("/orders").param("simulateFailure", "true").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\": 3, \"productId\": 1, \"quantity\": 2}"))
                .andExpect(status().isInternalServerError());

        assertThat(orderCount()).isEqualTo(3);                               // the inserted order is gone
        assertThat(stockOf(1)).isEqualTo(10);                                // and the stock is back
    }

    @Test
    void notEnoughStockIs409AndChangesNothing() throws Exception {
        mvc.perform(post("/orders").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\": 3, \"productId\": 2, \"quantity\": 2}"))
                .andExpect(status().isConflict());

        assertThat(orderCount()).isEqualTo(3);                               // the order insert rolled back
        assertThat(stockOf(2)).isEqualTo(1);
    }

    @Test
    void unknownUserIs400() throws Exception {
        mvc.perform(post("/orders").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\": 999, \"productId\": 1, \"quantity\": 1}"))
                .andExpect(status().isBadRequest());

        assertThat(stockOf(1)).isEqualTo(10);
    }
}

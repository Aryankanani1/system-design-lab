package com.lab.backend;

import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;

// Zero delay keeps the tests fast; the instance id proves the env/property wiring works.
@SpringBootTest(properties = {"lab.instance-id=test-1", "lab.min-delay-ms=0", "lab.max-delay-ms=0"})
@AutoConfigureMockMvc
class LabControllerTest {

    @Autowired
    MockMvc mvc;

    @Test
    void helloReportsTheInstance() throws Exception {
        mvc.perform(get("/hello"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.instance").value("test-1"));
    }

    @Test
    void userIsReturnedWithServedBy() throws Exception {
        mvc.perform(get("/users/42"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(42))
                .andExpect(jsonPath("$.email").value(startsWith("user42@")))
                .andExpect(jsonPath("$.servedBy").value("test-1"));
    }

    @Test
    void unknownUserIs404() throws Exception {
        mvc.perform(get("/users/0")).andExpect(status().isNotFound());
    }

    @Test
    void healthIsUp() throws Exception {
        mvc.perform(get("/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));
    }
}

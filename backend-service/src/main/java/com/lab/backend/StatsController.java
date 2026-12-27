package com.lab.backend;

import java.util.List;

import com.lab.backend.ShopRepository.UserTotal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** Totals over every order: slow with or without an index, which is what Step 4's cache is for. */
@RestController
public class StatsController {

    public record TopUsers(List<UserTotal> users, String servedBy) {
    }

    private final ShopRepository repo;
    private final String instance;

    public StatsController(ShopRepository repo, ServiceProperties props) {
        this.repo = repo;
        this.instance = props.instanceId();
    }

    @GetMapping("/stats/top-users")
    public TopUsers topUsers() {
        return new TopUsers(repo.topUsers(10), instance);
    }
}

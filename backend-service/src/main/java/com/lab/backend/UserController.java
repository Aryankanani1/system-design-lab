package com.lab.backend;

import java.util.List;

import com.lab.backend.ShopRepository.Order;
import com.lab.backend.ShopRepository.User;
import com.lab.backend.ShopRepository.UserWithOrders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The user endpoints, each with a different database cost (see ShopRepository). */
@RestController
public class UserController {

    public record UserView(long id, String name, String email, String servedBy) {
    }

    public record UserOrders(long userId, List<Order> orders, String servedBy) {
    }

    public record UsersWithOrders(String strategy, int queries, List<UserWithOrders> users, String servedBy) {
    }

    private final ShopRepository repo;
    private final UserCache users;
    private final String instance;

    public UserController(ShopRepository repo, UserCache users, ServiceProperties props) {
        this.repo = repo;
        this.users = users;
        this.instance = props.instanceId();
    }

    /** Primary key lookup, through this backend's LRU cache. X-Cache says whether Postgres was asked. */
    @GetMapping("/users/{id}")
    public ResponseEntity<UserView> user(@PathVariable long id) {
        UserCache.Lookup found = users.find(id);
        String cache = found.hit() ? "HIT" : "MISS";
        return found.user()
                .map(u -> ResponseEntity.ok().header("X-Cache", cache).body(view(u)))
                .orElseGet(() -> ResponseEntity.notFound().header("X-Cache", cache).build());
    }

    /** Search by email: a full table scan until the email column has an index. */
    @GetMapping("/users")
    public ResponseEntity<UserView> userByEmail(@RequestParam String email) {
        return ResponseEntity.of(repo.findUserByEmail(email).map(this::view));
    }

    /** One user's orders: slow until orders.user_id has an index. */
    @GetMapping("/users/{id}/orders")
    public UserOrders orders(@PathVariable long id) {
        return new UserOrders(id, repo.ordersOf(id), instance);
    }

    /**
     * The first `limit` users with their orders, two ways. "loop" is the N+1 problem: one query for the
     * users, then one more per user. "join" gets the same answer in a single query.
     */
    @GetMapping("/users/with-orders")
    public UsersWithOrders withOrders(@RequestParam(defaultValue = "50") int limit,
                                      @RequestParam(defaultValue = "loop") String strategy) {
        if (strategy.equals("join")) {
            return new UsersWithOrders("join", 1, repo.firstUsersWithOrders(limit), instance);
        }
        List<User> users = repo.firstUsers(limit);
        List<UserWithOrders> result = users.stream()
                .map(u -> new UserWithOrders(u, repo.ordersOf(u.id())))   // one query per user
                .toList();
        return new UsersWithOrders("loop", 1 + users.size(), result, instance);
    }

    private UserView view(User u) {
        return new UserView(u.id(), u.name(), u.email(), instance);
    }
}

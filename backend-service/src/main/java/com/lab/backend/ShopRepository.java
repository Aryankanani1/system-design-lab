package com.lab.backend;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Every SQL statement the service runs, in one place. Each query borrows a connection from the
 * HikariCP pool for as long as it runs, then gives it back.
 */
@Repository
public class ShopRepository {

    public record User(long id, String name, String email) {
    }

    public record Order(long id, long userId, long productId, int quantity, int amountCents, OffsetDateTime createdAt) {
    }

    public record UserTotal(long userId, long orders, long totalCents) {
    }

    public record UserWithOrders(User user, List<Order> orders) {
    }

    private final JdbcClient jdbc;

    public ShopRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    // Primary key lookup: the users_pkey index finds the row directly.
    public Optional<User> findUser(long id) {
        return jdbc.sql("SELECT id, name, email FROM users WHERE id = :id")
                .param("id", id)
                .query(User.class)
                .optional();
    }

    // No index on email until db/indexes.sql: Postgres reads all 100,000 rows to find one.
    public Optional<User> findUserByEmail(String email) {
        return jdbc.sql("SELECT id, name, email FROM users WHERE email = :email")
                .param("email", email)
                .query(User.class)
                .optional();
    }

    // The foreign key on orders.user_id is not an index: until db/indexes.sql this reads 1,000,000 rows.
    public List<Order> ordersOf(long userId) {
        return jdbc.sql("""
                        SELECT id, user_id, product_id, quantity, amount_cents, created_at
                        FROM orders
                        WHERE user_id = :userId
                        ORDER BY created_at DESC
                        """)
                .param("userId", userId)
                .query(Order.class)
                .list();
    }

    // Has to look at every order no matter which index exists: that is what "totals" means.
    public List<UserTotal> topUsers(int limit) {
        return jdbc.sql("""
                        SELECT user_id, count(*) AS orders, sum(amount_cents) AS total_cents
                        FROM orders
                        GROUP BY user_id
                        ORDER BY total_cents DESC
                        LIMIT :limit
                        """)
                .param("limit", limit)
                .query(UserTotal.class)
                .list();
    }

    public List<User> firstUsers(int limit) {
        return jdbc.sql("SELECT id, name, email FROM users ORDER BY id LIMIT :limit")
                .param("limit", limit)
                .query(User.class)
                .list();
    }

    // The same result as firstUsers + ordersOf for each user, in one query instead of limit + 1.
    public List<UserWithOrders> firstUsersWithOrders(int limit) {
        Map<Long, UserWithOrders> byUser = new LinkedHashMap<>();
        jdbc.sql("""
                        SELECT u.id, u.name, u.email,
                               o.id AS order_id, o.product_id, o.quantity, o.amount_cents, o.created_at
                        FROM (SELECT id, name, email FROM users ORDER BY id LIMIT :limit) AS u
                        LEFT JOIN orders o ON o.user_id = u.id
                        ORDER BY u.id, o.created_at DESC
                        """)
                .param("limit", limit)
                .query(rs -> {
                    long userId = rs.getLong("id");
                    User user = new User(userId, rs.getString("name"), rs.getString("email"));
                    UserWithOrders entry = byUser.computeIfAbsent(userId, id -> new UserWithOrders(user, new ArrayList<>()));
                    long orderId = rs.getLong("order_id");
                    if (!rs.wasNull()) {                      // LEFT JOIN: a user with no orders has NULLs here
                        entry.orders().add(new Order(orderId, userId, rs.getLong("product_id"), rs.getInt("quantity"),
                                rs.getInt("amount_cents"), rs.getObject("created_at", OffsetDateTime.class)));
                    }
                });
        return List.copyOf(byUser.values());
    }

    public Optional<Integer> priceOf(long productId) {
        return jdbc.sql("SELECT price_cents FROM products WHERE id = :id")
                .param("id", productId)
                .query(Integer.class)
                .optional();
    }

    public Order insertOrder(long userId, long productId, int quantity, int amountCents) {
        return jdbc.sql("""
                        INSERT INTO orders (user_id, product_id, quantity, amount_cents, created_at)
                        VALUES (:userId, :productId, :quantity, :amountCents, now())
                        RETURNING id, user_id, product_id, quantity, amount_cents, created_at
                        """)
                .param("userId", userId)
                .param("productId", productId)
                .param("quantity", quantity)
                .param("amountCents", amountCents)
                .query(Order.class)
                .single();
    }

    // false when there isn't enough stock. The check and the change are one statement, so two
    // concurrent orders can't both take the last item.
    public boolean lowerStock(long productId, int quantity) {
        return jdbc.sql("UPDATE products SET stock = stock - :quantity WHERE id = :id AND stock >= :quantity")
                .param("quantity", quantity)
                .param("id", productId)
                .update() == 1;
    }
}

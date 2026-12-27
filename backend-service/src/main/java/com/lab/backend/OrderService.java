package com.lab.backend;

import com.lab.backend.ShopRepository.Order;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.ResponseStatus;

/** Placing an order changes two tables, so both changes happen in one transaction or not at all. */
@Service
public class OrderService {

    @ResponseStatus(HttpStatus.NOT_FOUND)
    public static class UnknownProductException extends RuntimeException {
        UnknownProductException(long productId) {
            super("no product " + productId);
        }
    }

    @ResponseStatus(HttpStatus.CONFLICT)
    public static class OutOfStockException extends RuntimeException {
        OutOfStockException(long productId) {
            super("not enough stock for product " + productId);
        }
    }

    // Stands in for whatever can go wrong after the writes: a payment that fails, a crash.
    @ResponseStatus(HttpStatus.INTERNAL_SERVER_ERROR)
    public static class SimulatedFailureException extends RuntimeException {
        SimulatedFailureException() {
            super("payment failed after the order was written and the stock lowered");
        }
    }

    private final ShopRepository repo;

    public OrderService(ShopRepository repo) {
        this.repo = repo;
    }

    // One connection, one transaction: Spring begins it here and commits on return. Any RuntimeException
    // rolls back BOTH the inserted order and the lowered stock, as if neither had happened.
    @Transactional
    public Order placeOrder(long userId, long productId, int quantity, boolean simulateFailure) {
        int price = repo.priceOf(productId).orElseThrow(() -> new UnknownProductException(productId));
        Order order = repo.insertOrder(userId, productId, quantity, quantity * price);   // change 1
        if (!repo.lowerStock(productId, quantity)) {                                      // change 2
            throw new OutOfStockException(productId);
        }
        if (simulateFailure) {
            throw new SimulatedFailureException();
        }
        return order;
    }
}

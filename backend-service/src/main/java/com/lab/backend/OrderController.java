package com.lab.backend;

import com.lab.backend.ShopRepository.Order;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * POST /orders {"userId": 7, "productId": 3, "quantity": 2}
 * Add ?simulateFailure=true to fail after both writes and watch them roll back.
 */
@RestController
public class OrderController {

    public record NewOrder(long userId, long productId, int quantity) {
    }

    private final OrderService orders;

    public OrderController(OrderService orders) {
        this.orders = orders;
    }

    @PostMapping("/orders")
    @ResponseStatus(HttpStatus.CREATED)
    public Order place(@RequestBody NewOrder req, @RequestParam(defaultValue = "false") boolean simulateFailure) {
        return orders.placeOrder(req.userId(), req.productId(), req.quantity(), simulateFailure);
    }

    // An unknown user breaks the foreign key, a quantity below 1 breaks the CHECK: the client's mistake.
    @ExceptionHandler(DataIntegrityViolationException.class)
    ProblemDetail badOrder(DataIntegrityViolationException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "unknown user or invalid quantity");
    }
}

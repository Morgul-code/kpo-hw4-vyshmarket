package ru.hse.vyshmarket.orders.order;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping(OrderController.ORDERS_PATH)
public class OrderController {
    static final String ORDERS_PATH = "/api/orders";
    private static final String USER_ID_HEADER = "X-User-Id";

    private final OrderService orders;

    public OrderController(OrderService orders) {
        this.orders = orders;
    }

    @PostMapping
    public ResponseEntity<Order> create(@RequestHeader(USER_ID_HEADER) UUID userId,
                                        @Valid @RequestBody CreateOrderRequest request) {
        Order order = orders.create(userId, request.amount(), request.description());
        return ResponseEntity.created(URI.create(ORDERS_PATH + "/" + order.id())).body(order);
    }

    @GetMapping
    public List<Order> listOrders(@RequestHeader(USER_ID_HEADER) UUID userId) {
        return orders.listForUser(userId);
    }

    @GetMapping("/{orderId}")
    public Order getOrder(@RequestHeader(USER_ID_HEADER) UUID userId, @PathVariable("orderId") UUID orderId) {
        return orders.findForUser(orderId, userId).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.NOT_FOUND, "Order not found"));
    }

    record CreateOrderRequest(
            @NotNull @Positive Long amount,
            @NotBlank @Size(max = 500) @Pattern(regexp = "[^\\x00]*", message = "must not contain a null character")
            String description
    ) {
    }
}

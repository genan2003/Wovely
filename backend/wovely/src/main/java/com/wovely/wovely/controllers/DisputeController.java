package com.wovely.wovely.controllers;

import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.wovely.wovely.models.EDisputeReason;
import com.wovely.wovely.payload.request.PhotoRequest;
import com.wovely.wovely.payload.response.DisputeView;
import com.wovely.wovely.services.DisputeService;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** The dispute of an order (PLAN.md 9.2), for its buyer, its seller and admins; who may do what is in DisputeService. */
@RestController
@RequestMapping("/api/orders/{orderId}/dispute")
@PreAuthorize("hasAnyRole('USER', 'SELLER', 'ADMIN')")
public class DisputeController {

    public record OpenRequest(@NotNull(message = "choose what is wrong") EDisputeReason reason,
            @NotBlank(message = "describe the problem") @Size(max = 2000) String text,
            @Size(max = 5, message = "at most 5 photos per message") List<@NotNull @Valid PhotoRequest> photos) {
    }

    public record MessageRequest(@NotBlank(message = "write a message") @Size(max = 2000) String text,
            @Size(max = 5, message = "at most 5 photos per message") List<@NotNull @Valid PhotoRequest> photos) {
    }

    public enum Answer { REFUND, CONTEST }

    public record ResponseRequest(@NotNull(message = "action must be REFUND or CONTEST") Answer action,
            @Size(max = 2000) String text,
            @Size(max = 5, message = "at most 5 photos per message") List<@NotNull @Valid PhotoRequest> photos) {
    }

    private final DisputeService disputes;

    public DisputeController(DisputeService disputes) {
        this.disputes = disputes;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public DisputeView open(@PathVariable String orderId, @Valid @RequestBody OpenRequest r) {
        return disputes.open(orderId, r.reason(), r.text(), r.photos());
    }

    @GetMapping
    public DisputeView get(@PathVariable String orderId) {
        return disputes.get(orderId);
    }

    @PostMapping("/messages")
    public DisputeView message(@PathVariable String orderId, @Valid @RequestBody MessageRequest r) {
        return disputes.message(orderId, r.text(), r.photos());
    }

    /** Seller: refund everything, or contest with a statement. */
    @PostMapping("/response")
    public DisputeView respond(@PathVariable String orderId, @Valid @RequestBody ResponseRequest r) {
        return disputes.respond(orderId, r.action() == Answer.REFUND, r.text(), r.photos());
    }

    @PostMapping("/withdraw")
    public DisputeView withdraw(@PathVariable String orderId) {
        return disputes.withdraw(orderId);
    }
}

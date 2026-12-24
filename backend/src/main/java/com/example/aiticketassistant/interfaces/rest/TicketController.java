package com.example.aiticketassistant.interfaces.rest;

import com.example.aiticketassistant.application.support.BlockingExecutor;
import com.example.aiticketassistant.domain.shared.NotFoundException;
import com.example.aiticketassistant.domain.ticket.Ticket;
import com.example.aiticketassistant.domain.ticket.TicketId;
import com.example.aiticketassistant.domain.ticket.TicketRepository;
import jakarta.validation.constraints.NotBlank;
import java.util.List;
import java.util.Map;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;

@Validated
@RestController
@RequestMapping("/tickets")
public class TicketController {
    private final TicketRepository repository;
    private final BlockingExecutor blockingExecutor;

    public TicketController(TicketRepository repository, BlockingExecutor blockingExecutor) {
        this.repository = repository;
        this.blockingExecutor = blockingExecutor;
    }

    @GetMapping
    public Mono<List<Map<String, Object>>> list() {
        return blockingExecutor.execute(() -> repository.findOpenTickets().stream().map(this::toDto).toList());
    }

    @GetMapping("/{id}")
    public Mono<Map<String, Object>> get(@PathVariable @NotBlank(message = "id must not be blank") String id) {
        return blockingExecutor.execute(() -> repository.findById(new TicketId(id))
                .map(this::toDto)
                .orElseThrow(() -> new NotFoundException("Ticket not found: " + id)));
    }

    private Map<String, Object> toDto(Ticket ticket) {
        return Map.of(
                "id", ticket.id().value(),
                "customerId", ticket.customerId(),
                "title", ticket.title(),
                "category", ticket.category().name(),
                "priority", ticket.priority().name(),
                "status", ticket.status().name(),
                "updatedAt", ticket.updatedAt());
    }
}

package com.purrandpour;

import com.purrandpour.SecurityConfig.Identity;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
@RequestMapping("/api")
public class CoffeeController {
    public record OrderLineInput(
        @NotBlank @Size(max=80) String menuItemId,
        @Min(1) @Max(10) int quantity,
        @NotNull @Pattern(regexp="whole|oat|almond|none") String milk,
        @NotNull @Pattern(regexp="hot|iced") String temperature) {}
    public record OrderInput(
        @NotBlank @Size(max=80) String customerName,
        @NotBlank @Email @Size(max=254) String email,
        @Size(max=300) String notes,
        boolean practice,
        @NotBlank @Size(min=10,max=100) String requestId,
        @NotNull @Min(1) Long catalogRevision,
        @NotEmpty @Size(max=20) List<@Valid OrderLineInput> lines) {}
    public record PreferencesInput(@Size(max=80) String selectedPet, Boolean reducedMotion, Boolean soundEnabled) {}
    public record ShopInput(String subtitle, @NotNull @Min(1) Long expectedVersion,
        @NotBlank @Size(min=10,max=100) String requestId) {}
    public record VersionInput(@NotNull @Min(1) Long expectedVersion, @NotBlank @Size(min=10,max=100) String requestId) {}
    public record OrderStatusInput(
        @NotNull @Pattern(regexp="placed|inprogress|complete|cancelled") String status,
        @NotNull @Min(1) Long expectedVersion, @NotBlank @Size(min=10,max=100) String requestId,
        @NotBlank @Size(max=300) String reason) {}
    public record QueueInput(@NotNull @Min(1) Long expectedQueueVersion,
        @NotNull List<@NotBlank String> orderIds, @NotBlank @Size(min=10,max=100) String requestId) {}
    public record QueueMoveInput(@NotNull @Min(1) Long expectedQueueVersion,
        @NotBlank @Size(max=80) String orderId, @Size(max=80) String beforeOrderId,
        @NotBlank @Size(min=10,max=100) String requestId) {}
    public record MenuItemInput(
        @NotBlank @Size(max=80) String name,
        @NotNull @Size(max=250) String description,
        @NotNull @Min(50) @Max(10000) Integer priceCents,
        @NotNull Boolean available,
        @NotNull @Pattern(regexp="coffee|tea|treats") String category,
        @Min(1) Long expectedVersion,
        @NotBlank @Size(min=10,max=100) String requestId) {}

    private final CoffeeStore store;
    private final OrderEvents events;
    public CoffeeController(CoffeeStore store, OrderEvents events) { this.store = store; this.events = events; }

    @GetMapping("/shop")
    public Map<String, Object> shop() {
        var shop = new java.util.LinkedHashMap<>(store.shop());
        shop.putAll(Map.of("name", "Purra & Pour", "currency", "USD",
            "announcement", "Good coffee. Better company.", "paymentEnabled", false,
            "rabbitEnabled", events.rabbitEnabled(), "practiceMode", true, "pickupMinutes", 10));
        return shop;
    }
    @PatchMapping("/admin/shop")
    public Map<String,Object> updateShop(@AuthenticationPrincipal Identity who,@Valid @RequestBody ShopInput input) {
        store.updateShop(who,input);
        return shop();
    }
    @GetMapping("/menu") public Map<String, Object> menu() { return store.catalog(false); }
    @GetMapping("/pets") public List<Map<String, Object>> pets() { return store.pets(); }
    @GetMapping("/me") public Map<String, Object> me(@AuthenticationPrincipal Identity who) { return store.me(who); }
    @PatchMapping("/me") public Map<String, Object> preferences(@AuthenticationPrincipal Identity who, @Valid @RequestBody PreferencesInput input) { return store.preferences(who, input); }
    @GetMapping("/orders") public Map<String, Object> orders(@AuthenticationPrincipal Identity who,
        @RequestParam(required=false) String cursor, @RequestParam(defaultValue="all") String status,
        @RequestParam(required=false) String start, @RequestParam(required=false) String end) {
        return store.orders(who,false,cursor,status,"",start,end);
    }
    @PostMapping("/orders") @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> place(@AuthenticationPrincipal Identity who, @Valid @RequestBody OrderInput input) { return store.place(who, input); }
    @GetMapping("/orders/{id}") public Map<String,Object> order(@AuthenticationPrincipal Identity who,@PathVariable String id) { return store.detail(who,id,false); }
    @PostMapping("/orders/{id}/cancel") public Map<String,Object> cancel(@AuthenticationPrincipal Identity who,@PathVariable String id,@Valid @RequestBody VersionInput input) {
        return store.transition(who,id,new OrderStatusInput("cancelled",input.expectedVersion(),input.requestId(),"Customer cancellation"),true,false);
    }
    @GetMapping("/staff/orders") public Map<String, Object> staffOrders(@AuthenticationPrincipal Identity who,
        @RequestParam(required=false) String cursor, @RequestParam(defaultValue="all") String status,
        @RequestParam(defaultValue="") String search, @RequestParam(required=false) String start,@RequestParam(required=false) String end) {
        return store.orders(who,true,cursor,status,search,start,end);
    }
    @GetMapping("/staff/orders/{id}") public Map<String,Object> staffOrder(@AuthenticationPrincipal Identity who,@PathVariable String id) { return store.detail(who,id,true); }
    @PatchMapping("/staff/orders/{id}/status")
    public Map<String, Object> updateOrder(@AuthenticationPrincipal Identity who,@PathVariable String id, @Valid @RequestBody OrderStatusInput input) { return store.transition(who,id,input,false,false); }
    @PatchMapping("/admin/orders/{id}/status")
    public Map<String,Object> override(@AuthenticationPrincipal Identity who,@PathVariable String id,@Valid @RequestBody OrderStatusInput input) { return store.transition(who,id,input,false,true); }
    @GetMapping("/staff/queue") public Map<String,Object> queue(@AuthenticationPrincipal Identity who) { return store.queue(who); }
    @PutMapping("/admin/queue") public Map<String,Object> reorder(@AuthenticationPrincipal Identity who,@Valid @RequestBody QueueInput input) { return store.reorder(who,input); }
    @PatchMapping("/admin/queue/move") public Map<String,Object> moveQueue(@AuthenticationPrincipal Identity who,@Valid @RequestBody QueueMoveInput input) { return store.moveQueue(who,input); }
    @GetMapping("/admin/menu") public Map<String,Object> adminMenu(@AuthenticationPrincipal Identity who) { store.requireAdmin(who); return store.catalog(true); }
    @PostMapping("/admin/menu") @ResponseStatus(HttpStatus.CREATED)
    public Map<String,Object> createMenu(@AuthenticationPrincipal Identity who,@Valid @RequestBody MenuItemInput input) { return store.saveMenu(who,null,input); }
    @PatchMapping("/admin/menu/{id}")
    public Map<String, Object> updateMenu(@AuthenticationPrincipal Identity who,@PathVariable String id, @Valid @RequestBody MenuItemInput input) { return store.saveMenu(who,id,input); }
    @DeleteMapping("/admin/menu/{id}")
    public Map<String,Object> archiveMenu(@AuthenticationPrincipal Identity who,@PathVariable String id,@Valid @RequestBody VersionInput input) { return store.archiveMenu(who,id,input); }
    @GetMapping("/admin/analytics") public Map<String,Object> analytics(@AuthenticationPrincipal Identity who,
        @RequestParam(required=false) String start,@RequestParam(required=false) String end) { return store.analytics(who,start,end); }
    @GetMapping("/admin/event-health") public Map<String,Object> eventHealth(@AuthenticationPrincipal Identity who) {
        store.requireAdmin(who);
        return Map.of("rabbitConfigured",events.rabbitEnabled(),"delivery",events.deliveryHealth(),
            "mode",events.rabbitEnabled()?"rabbitmq-fanout":"local-single-process-practice");
    }
    @GetMapping(value="/events", produces="text/event-stream")
    public SseEmitter subscribe(@AuthenticationPrincipal Identity who) { return events.subscribe(who); }

    @RestControllerAdvice
    public static class Errors {
        @ExceptionHandler(ResponseStatusException.class)
        ResponseEntity<Map<String, String>> status(ResponseStatusException e) {
            return ResponseEntity.status(e.getStatusCode()).body(Map.of("code", "HTTP_"+e.getStatusCode().value(),"error", e.getReason() == null ? "Request failed" : e.getReason()));
        }
        @ExceptionHandler({MethodArgumentNotValidException.class, HttpMessageNotReadableException.class})
        ResponseEntity<Map<String, String>> invalid(Exception e) {
            return ResponseEntity.badRequest().body(Map.of("code","INVALID_INPUT","error", "Please check the required fields and selected options."));
        }
    }
}

package no.aeregnskap.services;

import java.util.List;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/services")
class ServiceController {

    private final Services services;

    ServiceController(Services services) {
        this.services = services;
    }

    @GetMapping
    List<ServiceInfo> list(@RequestParam(defaultValue = "false") boolean archived) {
        return services.list(archived);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    ServiceInfo create(@RequestBody Services.ServiceRequest request) {
        return services.create(request);
    }

    @PutMapping("/{id}")
    ServiceInfo update(@PathVariable UUID id, @RequestBody Services.ServiceRequest request) {
        return services.update(id, request);
    }

    @PostMapping("/{id}/archive")
    ServiceInfo archive(@PathVariable UUID id) {
        return services.archive(id);
    }
}

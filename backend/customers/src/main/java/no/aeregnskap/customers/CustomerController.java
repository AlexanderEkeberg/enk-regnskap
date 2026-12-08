package no.aeregnskap.customers;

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

/** Ingen foretaks-id i adressene: foretaket utledes fra innlogget bruker. */
@RestController
@RequestMapping("/api/v1/customers")
class CustomerController {

    private final Customers customers;

    CustomerController(Customers customers) {
        this.customers = customers;
    }

    @GetMapping
    List<CustomerInfo> list(@RequestParam(defaultValue = "false") boolean archived) {
        return customers.list(archived);
    }

    @GetMapping("/{id}")
    CustomerInfo get(@PathVariable UUID id) {
        return customers.get(id);
    }

    record LookupRequest(String orgNumber) {
    }

    @PostMapping("/lookup")
    no.aeregnskap.company.EntityRegister.Entry lookup(@RequestBody LookupRequest request) {
        return customers.lookup(request.orgNumber());
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    CustomerInfo create(@RequestBody Customers.CustomerRequest request) {
        return customers.create(request);
    }

    @PutMapping("/{id}")
    CustomerInfo update(@PathVariable UUID id, @RequestBody Customers.CustomerRequest request) {
        return customers.update(id, request);
    }

    @PostMapping("/{id}/archive")
    CustomerInfo archive(@PathVariable UUID id) {
        return customers.archive(id);
    }

    @PostMapping("/{id}/restore")
    CustomerInfo restore(@PathVariable UUID id) {
        return customers.restore(id);
    }
}

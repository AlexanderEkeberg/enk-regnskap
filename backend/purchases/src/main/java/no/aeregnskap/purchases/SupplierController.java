package no.aeregnskap.purchases;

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
@RequestMapping("/api/v1/suppliers")
class SupplierController {

    private final Suppliers suppliers;

    SupplierController(Suppliers suppliers) {
        this.suppliers = suppliers;
    }

    @GetMapping
    List<Suppliers.Supplier> list(@RequestParam(defaultValue = "false") boolean archived) {
        return suppliers.list(archived);
    }

    @GetMapping("/{id}")
    Suppliers.Supplier get(@PathVariable UUID id) {
        return suppliers.get(id);
    }

    record LookupRequest(String orgNumber) { }

    @PostMapping("/lookup")
    no.aeregnskap.company.EntityRegister.Entry lookup(@RequestBody LookupRequest lookup) {
        return suppliers.lookup(lookup.orgNumber());
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    Suppliers.Supplier create(@RequestBody Suppliers.Request request) {
        return suppliers.save(null, request);
    }

    @PutMapping("/{id}")
    Suppliers.Supplier update(@PathVariable UUID id, @RequestBody Suppliers.Request request) {
        return suppliers.save(id, request);
    }

    @PostMapping("/{id}/archive")
    Suppliers.Supplier archive(@PathVariable UUID id) {
        return suppliers.archive(id);
    }

    @PostMapping("/{id}/restore")
    Suppliers.Supplier restore(@PathVariable UUID id) {
        return suppliers.restore(id);
    }
}

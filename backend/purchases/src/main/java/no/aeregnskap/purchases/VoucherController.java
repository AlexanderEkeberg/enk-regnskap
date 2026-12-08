package no.aeregnskap.purchases;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.time.Duration;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1/vouchers")
class VoucherController {
    private final Vouchers vouchers;
    private final VoucherPreview preview;

    VoucherController(Vouchers vouchers, VoucherPreview preview) {
        this.vouchers = vouchers;
        this.preview = preview;
    }

    record PreviewInfo(int pages) {
    }

    /**
     * Ferdige forhåndsvisninger, nøklet på innholdssummen. Tilgangen sjekkes alltid først (RLS), så bufferen
     * gir bare bilder av en fil foretaket selv har. Hindrer at listen laster inn og tegner hver PDF på nytt.
     */
    private final Cache<String, byte[]> images = Caffeine.newBuilder()
        .maximumWeight(24L * 1024 * 1024).weigher((String k, byte[] v) -> v.length)
        .expireAfterAccess(Duration.ofMinutes(30)).build();
    private final Cache<String, Integer> pageCounts = Caffeine.newBuilder()
        .maximumSize(2_000).expireAfterAccess(Duration.ofHours(1)).build();

    /** Hvor mange sider av originalen som kan vises som bilder. 0 betyr at den må åpnes i egen fane. */
    @GetMapping("/{id}/preview")
    PreviewInfo previewInfo(@PathVariable UUID id) {
        var key = vouchers.fileKey(id);
        if (!"application/pdf".equals(key.contentType())) {
            return new PreviewInfo(0);
        }
        return new PreviewInfo(pageCounts.get(key.sha256(), k -> VoucherPreview.pages(vouchers.file(id).content())));
    }

    @GetMapping("/{id}/preview/{page}")
    ResponseEntity<byte[]> previewPage(@PathVariable UUID id, @PathVariable int page,
                                       @RequestParam(name = "small", defaultValue = "false") boolean small) {
        var key = vouchers.fileKey(id);
        if (!"application/pdf".equals(key.contentType()) || page < 1 || page > VoucherPreview.MAX_PAGES) {
            return ResponseEntity.notFound().build();
        }
        String cacheKey = key.sha256() + ':' + page + (small ? ":s" : "");
        byte[] cached = images.getIfPresent(cacheKey);
        var png = cached != null ? java.util.Optional.of(cached) : preview.render(vouchers.file(id).content(), page, small);
        png.ifPresent(bytes -> images.put(cacheKey, bytes));
        return png
            .map(bytes -> ResponseEntity.ok()
                .contentType(MediaType.IMAGE_PNG)
                .header(HttpHeaders.CACHE_CONTROL, "private, max-age=600")
                .header("X-Content-Type-Options", "nosniff")
                .body(bytes))
            .orElseGet(() -> ResponseEntity.notFound().build());
    }

    @GetMapping
    List<Vouchers.Summary> list() {
        return vouchers.list();
    }

    @GetMapping("/used-accounts")
    List<Vouchers.UsedAccount> usedAccounts(@RequestParam UUID supplierId) {
        return vouchers.usedAccounts(supplierId);
    }

    /** Kurs fra Norges Bank på fakturadatoen, til et forslag som brukeren kontrollerer */
    @GetMapping("/exchange-rate")
    ExchangeRates.Rate exchangeRate(@RequestParam String currency, @RequestParam java.time.LocalDate date) {
        return vouchers.exchangeRate(currency, date);
    }

    @GetMapping("/accounts")
    List<Vouchers.Account> accounts() {
        return vouchers.accounts();
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    Vouchers.View upload(@RequestParam("file") MultipartFile file) throws IOException {
        return vouchers.upload(file.getOriginalFilename(), file.getBytes());
    }

    @PostMapping("/reject")
    List<Vouchers.Summary> reject(@RequestBody Vouchers.RejectRequest request) {
        return vouchers.reject(request);
    }

    @PostMapping("/restore")
    List<Vouchers.Summary> restore(@RequestBody Vouchers.RejectRequest request) {
        return vouchers.restore(request);
    }

    @GetMapping("/{id}")
    Vouchers.View get(@PathVariable UUID id) {
        return vouchers.get(id);
    }

    @GetMapping("/{id}/file")
    ResponseEntity<byte[]> file(@PathVariable UUID id) {
        var file = vouchers.file(id);
        var disposition = "application/xml".equals(file.contentType()) ? ContentDisposition.attachment() : ContentDisposition.inline();
        return ResponseEntity.ok()
            .contentType(MediaType.parseMediaType(file.contentType()))
            .header(HttpHeaders.CONTENT_DISPOSITION, disposition.filename(file.filename(), StandardCharsets.UTF_8).build().toString())
            .header(HttpHeaders.CACHE_CONTROL, "no-store")
            .header("X-Content-Type-Options", "nosniff")
            .body(file.content());
    }

    @PutMapping("/{id}")
    Vouchers.View save(@PathVariable UUID id, @RequestBody Vouchers.Request request) {
        return vouchers.save(id, request, false);
    }

    @PostMapping("/{id}/extract")
    VoucherSuggestion extract(@PathVariable UUID id) {
        return vouchers.extract(id);
    }

    @PostMapping("/{id}/post")
    Vouchers.View post(@PathVariable UUID id, @RequestBody Vouchers.Request request) {
        return vouchers.save(id, request, true);
    }

    @PostMapping("/{id}/pay")
    Vouchers.View pay(@PathVariable UUID id, @RequestBody Vouchers.DatedAction request) {
        return vouchers.pay(id, request);
    }

    @PostMapping("/{id}/reverse")
    Vouchers.View reverse(@PathVariable UUID id, @RequestBody Vouchers.DatedAction request) {
        return vouchers.reverse(id, request);
    }
}

package no.aeregnskap.operations;

import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import no.aeregnskap.identity.CurrentUsers;
import no.aeregnskap.identity.RateLimitStatistics;
import no.aeregnskap.platform.FeatureService;
import no.aeregnskap.platform.ScheduledJobs;
import no.aeregnskap.platform.SystemNotices;

@RestController
@RequestMapping("/api/v1/operations")
class OperationsController {

    private static final Set<String> DECISIONS = Set.of("APPROVED", "REJECTED");
    private static final Set<String> STATES = Set.of("OFF", "ONLY_ME", "SELECTED", "ALL");

    private final OperationsDatabase database;
    private final FeatureService features;
    private final String ownerOrgNumber;
    private final SystemNotices notices;
    private final ScheduledJobs jobs;
    private final RateLimitStatistics rateLimits;
    private final SystemStatus status;

    OperationsController(OperationsDatabase database, FeatureService features, SystemNotices notices, ScheduledJobs jobs,
                         RateLimitStatistics rateLimits, SystemStatus status,
                         @Value("${regnskap.operations.owner-org-number:}") String ownerOrgNumber) {
        this.database = database;
        this.features = features;
        this.notices = notices;
        this.jobs = jobs;
        this.rateLimits = rateLimits;
        this.status = status;
        this.ownerOrgNumber = ownerOrgNumber.strip();
    }

    record Account(String status, Instant lockedUntil, Instant lastLoginAt, boolean passkey, boolean totp, int sessions,
                   int ehfThisMonth) {
    }

    /** Bare for kontoer som venter: navn og e-post for å sjekke at søkeren er innehaver. */
    record Applicant(String fullName, String email, String legalForm, Instant registeredAt) {
    }

    record Company(String orgNumber, String name, String status, boolean own, Account account, Applicant applicant) {
    }

    record Flag(String key, String description, String state, List<String> orgNumbers, Instant updatedAt) {
    }

    record Event(long id, Instant occurredAt, String type, String companyName, String detail) {
    }

    record Security(long failedLoginsToday, long lockouts24h, long lockedNow, long blockedNow, int rateLimited,
                    int rateLimitedAddresses) {
    }

    record Notice(boolean maintenance, String banner) {
    }

    record FailedDelivery(String companyName, String channel, int attempts, Instant updatedAt, Instant nextAttemptAt) {
    }

    record Deliveries(long sentToday, long ehfSentMonth, long emailSentToday, long queued, long failed, long manual,
                      List<FailedDelivery> failing) {
    }

    record OutboxItem(long id, String eventType, String companyName, Instant createdAt, int attempts, String errorReference,
                      Instant availableAt) {
    }

    record OutboxStatus(long pending, long retrying, long processedToday, List<OutboxItem> items) {
    }

    /** Hjelp til innlogging. Navnet er bare med mens personen skal ringes. Aldri e-post, kode eller lenke. */
    record Recovery(UUID id, String orgNumber, String companyName, String fullName, String status, Instant requestedAt,
                    Instant confirmedAt, Instant readyAt, Instant linkExpiresAt, Instant finishedAt, String stoppedBy) {
    }

    record Dashboard(List<Recovery> recoveries, List<Company> companies, List<Flag> flags, List<Event> events, Security security, Notice notice,
                     Deliveries deliveries, OutboxStatus outbox, List<ScheduledJobs.Job> jobs,
                     List<SystemStatus.Integration> integrations, List<SystemStatus.Demo> demoValues,
                     SystemStatus.Server server, SystemStatus.Backup backup) {
    }

    record MaintenanceChange(Boolean maintenance, String banner) {
    }

    record Review(String orgNumber, String decision) {
    }

    record FlagChange(String key, String state, List<String> orgNumbers) {
    }

    @GetMapping
    Dashboard dashboard() {
        operator();
        var limits = rateLimits.last24Hours();
        return database.execute(db -> {
            var companies = db.sql("""
                SELECT c.org_number, c.name, c.approval_status, a.account_status, a.locked_until, a.last_login_at,
                       a.has_passkey, a.has_totp, a.active_sessions, a.ehf_month,
                       p.full_name, p.email, p.legal_form, p.registered_at
                FROM companies c
                LEFT JOIN operations_accounts a ON a.org_number = c.org_number
                LEFT JOIN operations_pending_applicants p ON p.org_number = c.org_number
                ORDER BY c.created_at DESC, c.org_number
                """).query((rs, n) -> new Company(rs.getString(1), rs.getString(2), rs.getString(3),
                    rs.getString(1).equals(ownerOrgNumber),
                    rs.getString(4) == null ? null : new Account(rs.getString(4), instant(rs.getTimestamp(5)),
                        instant(rs.getTimestamp(6)), rs.getBoolean(7), rs.getBoolean(8), rs.getInt(9), rs.getInt(10)),
                    rs.getString(11) == null ? null : new Applicant(rs.getString(11), rs.getString(12), rs.getString(13),
                        instant(rs.getTimestamp(14))))).list();
            var flags = db.sql("""
                SELECT f.key, f.description, f.state,
                    ARRAY(SELECT c.org_number::text FROM feature_flag_companies m JOIN companies c ON c.id = m.company_id
                          WHERE m.flag_key = f.key ORDER BY c.org_number),
                    f.updated_at
                FROM feature_flags f ORDER BY f.key
                """).query((rs, n) -> new Flag(rs.getString(1), rs.getString(2), rs.getString(3),
                    List.of((String[]) rs.getArray(4).getArray()), instant(rs.getTimestamp(5)))).list();
            var events = db.sql("""
                SELECT id, occurred_at, event_type, company_name, detail FROM operations_events ORDER BY id DESC LIMIT 50
                """).query((rs, n) -> new Event(rs.getLong(1), rs.getTimestamp(2).toInstant(), rs.getString(3),
                    rs.getString(4), rs.getString(5))).list();
            var security = db.sql("SELECT failed_logins_today, lockouts_24h, locked_now, blocked_now FROM operations_security_stats")
                .query((rs, n) -> new Security(rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getLong(4),
                    limits.blocked(), limits.addresses())).single();
            var notice = db.sql("SELECT maintenance, banner FROM system_settings")
                .query((rs, n) -> new Notice(rs.getBoolean(1), rs.getString(2))).single();
            var failing = db.sql("""
                SELECT company_name, channel, attempts, updated_at, next_attempt_at FROM operations_failed_deliveries
                """).query((rs, n) -> new FailedDelivery(rs.getString(1), rs.getString(2), rs.getInt(3),
                    instant(rs.getTimestamp(4)), instant(rs.getTimestamp(5)))).list();
            var deliveries = db.sql("""
                SELECT sent_today, ehf_sent_month, email_sent_today, queued, failed, manual FROM operations_delivery_stats
                """).query((rs, n) -> new Deliveries(rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getLong(4),
                    rs.getLong(5), rs.getLong(6), failing)).single();
            var items = db.sql("""
                SELECT id, event_type, company_name, created_at, attempts, error_reference, available_at FROM operations_outbox
                """).query((rs, n) -> new OutboxItem(rs.getLong(1), rs.getString(2), rs.getString(3),
                    instant(rs.getTimestamp(4)), rs.getInt(5), rs.getString(6), instant(rs.getTimestamp(7)))).list();
            var outbox = db.sql("SELECT pending, retrying, processed_today FROM operations_outbox_stats")
                .query((rs, n) -> new OutboxStatus(rs.getLong(1), rs.getLong(2), rs.getLong(3), items)).single();
            var recoveries = db.sql("""
                SELECT id, org_number, company_name, full_name, status, requested_at, confirmed_at, ready_at, link_expires_at,
                       finished_at, stopped_by
                FROM operations_recoveries ORDER BY (finished_at IS NULL) DESC, requested_at DESC LIMIT 50
                """).query((rs, n) -> new Recovery(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4),
                    rs.getString(5), instant(rs.getTimestamp(6)), instant(rs.getTimestamp(7)), instant(rs.getTimestamp(8)),
                    instant(rs.getTimestamp(9)), instant(rs.getTimestamp(10)), rs.getString(11))).list();
            return new Dashboard(recoveries, companies, flags, events, security, notice, deliveries, outbox, jobs.list(),
                status.integrations(deliveries.ehfSentMonth(), deliveries.emailSentToday()), status.demoValues(),
                status.server(db), status.backup());
        });
    }

    @PostMapping("/accounts/{orgNumber}/{action}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void account(@PathVariable String orgNumber, @PathVariable String action) {
        UUID actor = operator();
        if (!orgNumber.matches("[0-9]{9}")) {
            throw error(HttpStatus.BAD_REQUEST, "Ugyldig organisasjonsnummer.");
        }
        String sql = switch (action) {
            case "block" -> "SELECT operations_set_blocked(?, ?, true)";
            case "unblock" -> "SELECT operations_set_blocked(?, ?, false)";
            case "unlock" -> "SELECT operations_unlock(?, ?)";
            case "logout" -> "SELECT operations_revoke_sessions(?, ?)";
            case "delete" -> {
                if (orgNumber.equals(ownerOrgNumber)) {
                    throw error(HttpStatus.CONFLICT, "Ditt eget foretak kan ikke slettes herfra.");
                }
                yield "SELECT operations_delete_account(?, ?)";
            }
            default -> throw error(HttpStatus.NOT_FOUND, "Ukjent handling.");
        };
        call(() -> database.execute(db -> db.sql(sql).params(actor, orgNumber).query().singleRow()));
    }

    @PostMapping("/maintenance")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void maintenance(@RequestBody MaintenanceChange body) {
        UUID actor = operator();
        String banner = body.banner() == null || body.banner().isBlank() ? null : body.banner().strip();
        if (body.maintenance() == null || (banner != null && banner.length() > 300)) {
            throw error(HttpStatus.BAD_REQUEST, "Meldingen kan være opptil 300 tegn.");
        }
        database.execute(db -> {
            var before = db.sql("SELECT maintenance, banner FROM system_settings FOR UPDATE")
                .query((rs, n) -> new Notice(rs.getBoolean(1), rs.getString(2))).single();
            db.sql("UPDATE system_settings SET maintenance = ?, banner = ?, updated_by = ?, updated_at = now()")
                .params(body.maintenance(), banner, actor).update();
            if (before.maintenance() != body.maintenance()) {
                db.sql("SELECT record_operations_event(?, NULL, 'MAINTENANCE_CHANGED', jsonb_build_object('on', CAST(? AS text)))")
                    .params(actor, body.maintenance() ? "på" : "av").query().singleRow();
            }
            if (!java.util.Objects.equals(before.banner(), banner)) {
                db.sql("SELECT record_operations_event(?, NULL, 'BANNER_CHANGED', '{}'::jsonb)").param(actor).query().singleRow();
            }
            return null;
        });
        notices.invalidate();
    }

    /** Kategoriene i driftsloggen og hvilke hendelsestyper de dekker */
    private static final Map<String, List<String>> EVENT_CATEGORIES = Map.of(
        "accounts", List.of("COMPANY_REVIEWED", "ACCOUNT_BLOCKED", "ACCOUNT_UNBLOCKED", "ACCOUNT_UNLOCKED", "SESSIONS_REVOKED",
            "ACCOUNT_DELETED", "RECOVERY_REQUESTED", "RECOVERY_CONFIRMED", "RECOVERY_LINK_SENT", "RECOVERY_COMPLETED",
            "RECOVERY_STOPPED", "RECOVERY_EXPIRED"),
        "flags", List.of("FEATURE_FLAG_CHANGED"),
        "maintenance", List.of("MAINTENANCE_CHANGED", "BANNER_CHANGED"),
        "jobs", List.of("OUTBOX_RETRIED", "JOB_RUN_REQUESTED"),
        "logins", List.of("LOGIN_SUCCEEDED"));
    static final int EVENT_PAGE = 50;

    record EventPage(List<Event> events, boolean more) {
    }

    /** Driftsloggen bakover i tid, eventuelt bare én kategori. {@code before} er id-en til den eldste hendelsen du har. */
    @GetMapping("/events")
    EventPage events(@org.springframework.web.bind.annotation.RequestParam(required = false) Long before,
                     @org.springframework.web.bind.annotation.RequestParam(required = false) String category) {
        operator();
        if (category != null && !EVENT_CATEGORIES.containsKey(category)) {
            throw error(HttpStatus.BAD_REQUEST, "Ukjent kategori.");
        }
        String sql = "SELECT id, occurred_at, event_type, company_name, detail FROM operations_events WHERE id < :before"
            + (category == null ? "" : " AND event_type IN (:types)") + " ORDER BY id DESC LIMIT :limit";
        var rows = database.execute(db -> {
            var spec = db.sql(sql).param("before", before == null ? Long.MAX_VALUE : before).param("limit", EVENT_PAGE + 1);
            if (category != null) {
                spec = spec.param("types", EVENT_CATEGORIES.get(category));
            }
            return spec.query((rs, n) -> new Event(rs.getLong(1), rs.getTimestamp(2).toInstant(), rs.getString(3),
                rs.getString(4), rs.getString(5))).list();
        });
        return new EventPage(rows.size() > EVENT_PAGE ? rows.subList(0, EVENT_PAGE) : rows, rows.size() > EVENT_PAGE);
    }

    @PostMapping("/outbox/{id}/retry")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void retryOutbox(@PathVariable long id) {
        UUID actor = operator();
        call(() -> database.execute(db -> db.sql("SELECT operations_retry_outbox(?, ?)").params(actor, id).query().singleRow()));
    }

    @PostMapping("/jobs/{key}/run")
    @ResponseStatus(HttpStatus.ACCEPTED)
    void runJob(@PathVariable String key) {
        UUID actor = operator();
        if (!key.matches("[a-z0-9-]{1,40}") || jobs.list().stream().noneMatch(job -> job.key().equals(key))) {
            throw error(HttpStatus.NOT_FOUND, "Ukjent jobb.");
        }
        database.execute(db -> db.sql("SELECT record_operations_event(?, NULL, 'JOB_RUN_REQUESTED', jsonb_build_object('job', CAST(? AS text)))")
            .params(actor, key).query().singleRow());
        jobs.start(key);
    }

    /** Feil fra databasefunksjonene blir forståelige svar. Ingen detaljer fra databasen sendes videre. */
    private void call(Runnable work) {
        try {
            work.run();
        } catch (DataAccessException e) {
            String state = e.getMostSpecificCause() instanceof SQLException sql ? sql.getSQLState() : "";
            throw switch (state) {
                case "P0002" -> error(HttpStatus.NOT_FOUND, "Fant ikke kontoen eller hendelsen.");
                case "23514" -> error(HttpStatus.CONFLICT, "Kontoen har allerede denne statusen.");
                case "42501" -> error(HttpStatus.FORBIDDEN, "Drift krever driftskonto.");
                case "55000" -> error(HttpStatus.CONFLICT, "Kontoen har bokført regnskap og kan ikke slettes. Sperr den i stedet.");
                default -> e;
            };
        }
    }

    private static Instant instant(java.sql.Timestamp t) {
        return t == null ? null : t.toInstant();
    }

    @PostMapping("/review")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void review(@RequestBody Review body) {
        UUID actor = operator();
        if (body.orgNumber() == null || !body.orgNumber().matches("[0-9]{9}")
                || body.decision() == null || !DECISIONS.contains(body.decision())) {
            throw error(HttpStatus.BAD_REQUEST, "Velg et foretak og en gyldig avgjørelse.");
        }
        database.execute(db -> {
            UUID company = db.sql("""
                UPDATE companies SET approval_status = ?, updated_at = now()
                WHERE org_number = ? AND approval_status = 'PENDING' RETURNING id
                """).params(body.decision(), body.orgNumber()).query(UUID.class).optional()
                .orElseThrow(() -> error(HttpStatus.CONFLICT, "Foretaket finnes ikke blant søknader som venter."));
            db.sql("INSERT INTO account_approvals (company_id, decision, decided_by) VALUES (?, ?, ?)")
                .params(company, body.decision(), actor).update();
            db.sql("""
                SELECT record_operations_event(?, ?, 'COMPANY_REVIEWED', jsonb_build_object('decision', CAST(? AS text)))
                """).params(actor, company, body.decision()).query().singleRow();
            return null;
        });
    }

    @PostMapping("/feature")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void changeFlag(@RequestBody FlagChange body) {
        UUID actor = operator();
        if (body.key() == null || !body.key().matches("[a-z0-9-]{1,80}") || body.state() == null || !STATES.contains(body.state())) {
            throw error(HttpStatus.BAD_REQUEST, "Velg en funksjon og et gyldig nivå.");
        }
        List<String> selected = body.orgNumbers() == null ? List.of() : body.orgNumbers();
        if (("SELECTED".equals(body.state()) && selected.isEmpty()) || selected.size() > 100
                || selected.stream().anyMatch(org -> org == null || !org.matches("[0-9]{9}"))) {
            throw error(HttpStatus.BAD_REQUEST, "Velg opptil 100 godkjente foretak.");
        }
        if ("ONLY_ME".equals(body.state()) && ownerOrgNumber.isEmpty()) {
            throw error(HttpStatus.CONFLICT, "Sett OPERATIONS_OWNER_ORG_NUMBER før du bruker Bare meg.");
        }
        String state = body.state();
        database.execute(db -> {
            if ("ONLY_ME".equals(state)) {
                approvedCompany(db, ownerOrgNumber);
            }
            int updated = db.sql("UPDATE feature_flags SET state = ?, updated_by = ?, updated_at = now() WHERE key = ?")
                .params(state, actor, body.key()).update();
            if (updated != 1) {
                throw error(HttpStatus.NOT_FOUND, "Funksjonen finnes ikke.");
            }
            db.sql("DELETE FROM feature_flag_companies WHERE flag_key = ?").param(body.key()).update();
            if ("SELECTED".equals(state)) {
                for (String org : selected.stream().distinct().toList()) {
                    db.sql("INSERT INTO feature_flag_companies (flag_key, company_id) VALUES (?, ?)")
                        .params(body.key(), approvedCompany(db, org)).update();
                }
            }
            db.sql("""
                SELECT record_operations_event(?, NULL, 'FEATURE_FLAG_CHANGED',
                    jsonb_build_object('key', CAST(? AS text), 'state', CAST(? AS text)))
                """).params(actor, body.key(), state).query().singleRow();
            return null;
        });
        features.invalidate();
    }

    private UUID approvedCompany(JdbcClient db, String orgNumber) {
        return db.sql("SELECT id FROM companies WHERE org_number = ? AND approval_status = 'APPROVED'")
            .param(orgNumber).query(UUID.class).optional()
            .orElseThrow(() -> error(HttpStatus.BAD_REQUEST, "Valgte foretak må være godkjent."));
    }

    private UUID operator() {
        return CurrentUsers.current().filter(user -> "OPERATOR".equals(user.role())).map(user -> user.id())
            .orElseThrow(() -> error(HttpStatus.FORBIDDEN, "Drift krever driftskonto."));
    }

    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<Map<String, String>> report(ResponseStatusException error) {
        return ResponseEntity.status(error.getStatusCode())
            .body(Map.of("code", "OPERATIONS_REQUEST_FAILED", "message", error.getReason()));
    }

    private ResponseStatusException error(HttpStatus status, String message) {
        return new ResponseStatusException(status, message);
    }
}

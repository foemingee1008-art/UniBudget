package my.unibudget.reports;

import java.time.Clock;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import my.unibudget.api.ApiResponse;
import my.unibudget.common.ConflictException;
import my.unibudget.common.ValidationException;
import my.unibudget.consistency.RevisionGuard;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class TngAnalysisService {
    private static final Pattern FINGERPRINT = Pattern.compile("wallet-v2:[0-9a-f]{1,8}:[0-9a-f]{1,8}:[0-9]{1,8}");
    private final JdbcClient jdbc;
    private final RevisionGuard revisions;
    private final Clock clock;

    public TngAnalysisService(JdbcClient jdbc, RevisionGuard revisions, Clock clock) {
        this.jdbc = jdbc; this.revisions = revisions; this.clock = clock;
    }
    public record Row(String fingerprint, LocalDate date, Long signedSen, String kind) {}
    public record Request(List<Row> rows, Long expectedRevision) {}
    public record Result(int saved, int duplicate) {}

    /** No ledger writes. A duplicate with different metadata is a conflict, not a silent replacement. */
    @Transactional
    public ApiResponse<Result> save(UUID user, Request request) {
        if (request == null || request.expectedRevision() == null || request.expectedRevision() < 0 ||
                request.rows() == null || request.rows().isEmpty() || request.rows().size() > 500) {
            throw new ValidationException(Map.of("rows", "Send 1-500 verified analysis rows and a revision."));
        }
        var seen = new HashSet<String>();
        for (Row r : request.rows()) {
            if (r == null || r.fingerprint() == null || !FINGERPRINT.matcher(r.fingerprint()).matches() ||
                    !seen.add(r.fingerprint()) || r.date() == null || r.date().isAfter(LocalDate.now(clock)) ||
                    r.signedSen() == null || r.signedSen() == 0 || r.signedSen() < -99_999_999L ||
                    r.signedSen() > 99_999_999L || r.kind() == null ||
                    !(r.kind().equals("Transfer") || (r.kind().equals("Expense") && r.signedSen() < 0) ||
                      (List.of("Income", "Refund").contains(r.kind()) && r.signedSen() > 0))) {
                throw new ValidationException(Map.of("rows", "Invalid or repeated analysis row."));
            }
        }
        long current = revisions.lockAndCheck(user, request.expectedRevision());
        int added = 0;
        for (Row r : request.rows()) {
            int n = jdbc.sql("""
                    insert into public.tng_analysis_rows(user_id,fingerprint,date,signed_sen,kind)
                    values (:u,:fp,:date,:sen,:kind) on conflict (user_id,fingerprint) do nothing
                    """).param("u",user).param("fp",r.fingerprint()).param("date",r.date())
                    .param("sen",r.signedSen()).param("kind",r.kind()).update();
            if (n == 0) {
                boolean same = jdbc.sql("""
                        select exists(select 1 from public.tng_analysis_rows where user_id=:u and fingerprint=:fp
                        and date=:date and signed_sen=:sen and kind=:kind)
                        """).param("u",user).param("fp",r.fingerprint()).param("date",r.date())
                        .param("sen",r.signedSen()).param("kind",r.kind()).query(Boolean.class).single();
                if (!same) throw new ConflictException("TNG_ANALYSIS_CONFLICT", "A previously imported reference has different data. No changes saved.");
            }
            added += n;
        }
        return ApiResponse.of(new Result(added, request.rows().size() - added), added == 0 ? current : revisions.bump(user));
    }
}

package my.unibudget.more;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import my.unibudget.api.ApiResponse;
import my.unibudget.api.Page;
import my.unibudget.common.ApiException;
import my.unibudget.common.ValidationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

/**
 * Support tickets (contract v0.1 §09, RC6 MoreState.submitTicket). Stored for the team to read; attachments are
 * never public. The app may only say "sent" after this returns 201.
 */
@Service
public class SupportService {

    public static final List<String> KINDS = List.of("Report an issue", "Suggestion");
    public static final int MAX_IMAGES = 3;
    /** Abuse limits for the free database: tickets per user per day, and attachment storage per user. */
    static final int MAX_TICKETS_PER_DAY = 10;
    static final long MAX_ATTACHMENT_BYTES_PER_USER = 50L * 1024 * 1024;

    private final JdbcClient jdbc;

    public SupportService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** {@code ticketId} is the human reference, e.g. UB-000042 (RC6 shows UB-DEMO-001 locally). */
    public record TicketView(UUID id, String ticketId, String kind, String subject, String description,
                             String status, int attachmentCount, Instant createdAt) {
    }

    @Transactional
    public ApiResponse<TicketView> create(UUID userId, String kind, String subject, String description,
                                          List<MultipartFile> files) {
        String s = subject == null ? "" : subject.strip();
        String d = description == null ? "" : description.strip();
        List<MultipartFile> present = files.stream().filter(f -> f != null && !f.isEmpty()).toList();
        ValidationException.Collector c = new ValidationException.Collector()
                .check(KINDS.contains(kind), "kind", "Use Report an issue or Suggestion.")
                .check(!s.isEmpty() && s.length() <= 100, "subject", "Subject must be 1-100 characters.")
                .check(!d.isEmpty() && d.length() <= 1000, "description", "Description must be 1-1000 characters.")
                .check(present.size() == files.size(), "images", "Empty files are not accepted.")
                .check(present.size() <= MAX_IMAGES, "images", "Attach at most 3 images.");
        List<Images.Image> images = new ArrayList<>();
        for (MultipartFile f : present) {
            Images.Image img = Images.check(f);
            c.check(img != null, "images", "Use JPG or PNG images of at most 5 MB each.");
            if (img != null) {
                images.add(img);
            }
        }
        c.throwIfAny();

        // Serialize this user's ticket writes so the limits below cannot be raced.
        jdbc.sql("select id from users where id = :u for update").param("u", userId).query(UUID.class).optional();
        int today = jdbc.sql("select count(*) from support_tickets where user_id = :u and created_at > now() - interval '1 day'")
                .param("u", userId).query(Integer.class).single();
        if (today >= MAX_TICKETS_PER_DAY) {
            throw new ApiException(429, "RATE_LIMITED", "You have sent many tickets today. Please try again tomorrow.");
        }
        long used = jdbc.sql("select coalesce(sum(size_bytes), 0) from support_attachments where user_id = :u")
                .param("u", userId).query(Long.class).single();
        long adding = images.stream().mapToLong(i -> i.data().length).sum();
        if (used + adding > MAX_ATTACHMENT_BYTES_PER_USER) {
            throw new ValidationException(Map.of("images", "Attachment storage is full. Send the ticket without images."));
        }

        TicketView t = jdbc.sql("insert into support_tickets (user_id, kind, subject, description) values (:u, :k, :s, :d)"
                        + " returning id, number, kind, subject, description, status, created_at")
                .param("u", userId).param("k", kind).param("s", s).param("d", d)
                .query((rs, n) -> new TicketView(rs.getObject("id", UUID.class), reference(rs.getLong("number")),
                        rs.getString("kind"), rs.getString("subject"), rs.getString("description"),
                        rs.getString("status"), images.size(), rs.getTimestamp("created_at").toInstant()))
                .single();
        for (Images.Image img : images) {
            jdbc.sql("insert into support_attachments (ticket_id, user_id, file_name, content_type, size_bytes, data)"
                            + " values (:t, :u, :n, :ct, :s, :d)")
                    .param("t", t.id()).param("u", userId).param("n", img.fileName()).param("ct", img.contentType())
                    .param("s", img.data().length).param("d", img.data()).update();
        }
        return ApiResponse.of(t);
    }

    @Transactional(readOnly = true)
    public ApiResponse<Page<TicketView>> list(UUID userId, Page.Request page) {
        List<TicketView> rows = jdbc.sql("""
                        select t.id, t.number, t.kind, t.subject, t.description, t.status, t.created_at,
                               (select count(*) from support_attachments a where a.ticket_id = t.id) as attachments
                        from support_tickets t where t.user_id = :u
                        order by t.created_at desc, t.id limit :limit offset :offset""")
                .param("u", userId).param("limit", page.limit() + 1).param("offset", page.offset())
                .query((rs, n) -> new TicketView(rs.getObject("id", UUID.class), reference(rs.getLong("number")),
                        rs.getString("kind"), rs.getString("subject"), rs.getString("description"),
                        rs.getString("status"), rs.getInt("attachments"), rs.getTimestamp("created_at").toInstant()))
                .list();
        return ApiResponse.of(Page.of(rows, page));
    }

    static String reference(long number) {
        return "UB-%06d".formatted(number);
    }
}

package my.unibudget.ai;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Copilot conversation history (contract v0.1 §10, optional). Team decision: kept on the server for 30 days after
 * the last message, or until the user deletes it. Replies are stored exactly as returned (they can mention
 * balances), owner-scoped, and never logged.
 */
@Repository
public class AiHistoryRepository {

    public static final int RETENTION_DAYS = 30;
    static final int MAX_TITLE_CODE_POINTS = 70;
    private static final Logger log = LoggerFactory.getLogger(AiHistoryRepository.class);
    private static final String ALIVE = "updated_at > now() - make_interval(days => " + RETENTION_DAYS + ")";

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public AiHistoryRepository(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public record TurnView(UUID id, String question, JsonNode reply, Boolean helpful, Instant createdAt) {
    }

    public record ConversationView(UUID id, String title, String source, String topic, Instant createdAt,
                                   Instant updatedAt, List<TurnView> turns) {
    }

    /** The user's live conversation with this id, if {@code id} is one. */
    public Optional<UUID> findAlive(UUID userId, String id) {
        UUID uuid;
        try {
            uuid = id == null ? null : UUID.fromString(id);
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
        if (uuid == null) {
            return Optional.empty();
        }
        return jdbc.sql("select id from ai_conversations where user_id = :u and id = :id and " + ALIVE)
                .param("u", userId).param("id", uuid).query(UUID.class).optional();
    }

    /** RC6 CopilotSession.record: the first question (max 70 characters + "…") becomes the title. */
    public UUID create(UUID userId, String firstQuestion, String source, String topic) {
        return jdbc.sql("insert into ai_conversations (user_id, title, source, topic) values (:u, :t, :s, :topic)"
                        + " returning id")
                .param("u", userId).param("t", title(firstQuestion)).param("s", source).param("topic", topic)
                .query(UUID.class).single();
    }

    public UUID addTurn(UUID userId, UUID conversationId, String question, Object reply) {
        jdbc.sql("update ai_conversations set updated_at = now() where user_id = :u and id = :c")
                .param("u", userId).param("c", conversationId).update();
        return jdbc.sql("insert into ai_turns (conversation_id, user_id, question, reply)"
                        + " values (:c, :u, :q, cast(:r as jsonb)) returning id")
                .param("c", conversationId).param("u", userId).param("q", question)
                .param("r", json.writeValueAsString(reply))
                .query(UUID.class).single();
    }

    /** Live conversations, most recently used first, each with its turns in order. */
    public List<ConversationView> list(UUID userId, int offset, int limit) {
        List<ConversationView> heads = jdbc.sql("select id, title, source, topic, created_at, updated_at"
                        + " from ai_conversations where user_id = :u and " + ALIVE
                        + " order by updated_at desc, id limit :limit offset :offset")
                .param("u", userId).param("limit", limit).param("offset", offset)
                .query((rs, n) -> new ConversationView(rs.getObject("id", UUID.class), rs.getString("title"),
                        rs.getString("source"), rs.getString("topic"), rs.getTimestamp("created_at").toInstant(),
                        rs.getTimestamp("updated_at").toInstant(), new ArrayList<>()))
                .list();
        if (heads.isEmpty()) {
            return heads;
        }
        Map<UUID, ConversationView> byId = new LinkedHashMap<>();
        heads.forEach(c -> byId.put(c.id(), c));
        jdbc.sql("select id, conversation_id, question, reply::text as reply, helpful, created_at from ai_turns"
                        + " where user_id = :u and conversation_id in (:ids) order by created_at, id")
                .param("u", userId).param("ids", List.copyOf(byId.keySet()))
                .query((rs, n) -> {
                    Object helpful = rs.getObject("helpful");
                    byId.get(rs.getObject("conversation_id", UUID.class)).turns().add(new TurnView(
                            rs.getObject("id", UUID.class), rs.getString("question"), json.readTree(rs.getString("reply")),
                            helpful == null ? null : (Boolean) helpful, rs.getTimestamp("created_at").toInstant()));
                    return null;
                })
                .list();
        return heads;
    }

    public boolean delete(UUID userId, UUID conversationId) {
        return jdbc.sql("delete from ai_conversations where user_id = :u and id = :c")
                .param("u", userId).param("c", conversationId).update() == 1;
    }

    /** Sets the RC6 "helpful" flag on one turn of a live conversation. */
    public boolean setHelpful(UUID userId, UUID conversationId, UUID turnId, boolean helpful) {
        return jdbc.sql("update ai_turns t set helpful = :h from ai_conversations c"
                        + " where t.id = :t and t.conversation_id = :c and t.user_id = :u"
                        + " and c.id = t.conversation_id and c.user_id = :u and c." + ALIVE)
                .param("h", helpful).param("t", turnId).param("c", conversationId).param("u", userId)
                .update() == 1;
    }

    /** Deletes conversations idle for more than 30 days (turns cascade). Runs hourly while the server is awake. */
    @Scheduled(fixedDelayString = "PT1H", initialDelayString = "PT1M")
    @Transactional
    public void purgeExpired() {
        int n = jdbc.sql("delete from ai_conversations where not (" + ALIVE + ")").update();
        if (n > 0) {
            log.info("Deleted {} expired copilot conversations", n);
        }
    }

    static String title(String question) {
        String q = question.strip();
        return q.codePointCount(0, q.length()) > MAX_TITLE_CODE_POINTS
                ? q.substring(0, q.offsetByCodePoints(0, MAX_TITLE_CODE_POINTS)) + "…"
                : q;
    }
}

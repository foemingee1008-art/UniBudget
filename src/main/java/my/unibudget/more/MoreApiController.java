package my.unibudget.more;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import my.unibudget.api.ApiResponse;
import my.unibudget.api.Page;
import my.unibudget.auth.AppUser;
import my.unibudget.common.NotFoundException;
import my.unibudget.common.ValidationException;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/** RC6 "More" tab (contract v0.1 §09): preferences, profile picture and support tickets. Never financial. */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "More: preferences, avatar, support")
public class MoreApiController {

    private final PreferenceService preferences;
    private final SupportService support;
    private final JdbcClient jdbc;

    public MoreApiController(PreferenceService preferences, SupportService support, JdbcClient jdbc) {
        this.preferences = preferences;
        this.support = support;
        this.jdbc = jdbc;
    }

    public record AvatarView(String contentType, int sizeBytes, Instant updatedAt, String url) {
    }

    @GetMapping("/preferences")
    @Operation(summary = "Preferences (RC6 defaults if never saved)")
    public ApiResponse<PreferenceService.Preferences> getPreferences(@AuthenticationPrincipal AppUser user) {
        return preferences.get(user.id());
    }

    @PatchMapping("/preferences")
    @Operation(summary = "Change preferences", description = "quickActions: ordered, unique, max 5 RC6 values. "
            + "language: English | Bahasa Melayu | 中文. renewals is the global renewal-reminder switch.")
    public ApiResponse<PreferenceService.Preferences> patchPreferences(@AuthenticationPrincipal AppUser user,
                                                                      @RequestBody PreferenceService.PreferencesPatch body) {
        return preferences.update(user.id(), body);
    }

    @PutMapping(value = "/me/avatar", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Transactional
    @Operation(summary = "Upload a profile picture", description = "Multipart field 'image': JPG or PNG, at most 5 MiB. "
            + "The file content is checked, not only its name.")
    public ApiResponse<AvatarView> putAvatar(@AuthenticationPrincipal AppUser user,
                                             @RequestPart("image") MultipartFile image) {
        Images.Image img = Images.check(image);
        if (img == null) {
            throw new ValidationException(Map.of("image", "Use a JPG or PNG image of at most 5 MB."));
        }
        Instant updated = jdbc.sql("""
                        insert into user_avatars (user_id, content_type, size_bytes, data) values (:u, :t, :s, :d)
                        on conflict (user_id) do update set content_type = excluded.content_type,
                            size_bytes = excluded.size_bytes, data = excluded.data, updated_at = now()
                        returning updated_at""")
                .param("u", user.id()).param("t", img.contentType()).param("s", img.data().length)
                .param("d", img.data())
                .query((rs, n) -> rs.getTimestamp(1).toInstant()).single();
        return ApiResponse.of(new AvatarView(img.contentType(), img.data().length, updated, "/api/v1/me/avatar"));
    }

    @GetMapping("/me/avatar")
    @Operation(summary = "Download your profile picture", description = "404 if none was uploaded.")
    public ResponseEntity<byte[]> getAvatar(@AuthenticationPrincipal AppUser user) {
        return jdbc.sql("select content_type, data from user_avatars where user_id = :u").param("u", user.id())
                .query((rs, n) -> ResponseEntity.ok()
                        .contentType(MediaType.parseMediaType(rs.getString("content_type")))
                        .cacheControl(CacheControl.noStore())
                        .header("X-Content-Type-Options", "nosniff")
                        .body(rs.getBytes("data")))
                .optional().orElseThrow(() -> new NotFoundException("Profile picture"));
    }

    @PostMapping(value = "/support/tickets", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Send a support ticket", description = "Multipart: kind (Report an issue | Suggestion), "
            + "subject (1-100), description (1-1000), images (0-3 JPG/PNG, each at most 5 MiB).")
    public ApiResponse<SupportService.TicketView> createTicket(@AuthenticationPrincipal AppUser user,
            @RequestParam(value = "kind", required = false) String kind,
            @RequestParam(value = "subject", required = false) String subject,
            @RequestParam(value = "description", required = false) String description,
            @RequestPart(value = "images", required = false) List<MultipartFile> images) {
        return support.create(user.id(), kind, subject, description, images == null ? List.of() : images);
    }

    @GetMapping("/support/tickets")
    @Operation(summary = "Your own tickets, newest first")
    public ApiResponse<Page<SupportService.TicketView>> tickets(@AuthenticationPrincipal AppUser user,
            @RequestParam(required = false) String cursor, @RequestParam(required = false) Integer limit) {
        return support.list(user.id(), Page.request(cursor, limit));
    }

}

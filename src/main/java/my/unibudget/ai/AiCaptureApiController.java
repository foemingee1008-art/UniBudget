package my.unibudget.ai;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.Locale;
import java.util.Map;
import my.unibudget.api.ApiResponse;
import my.unibudget.auth.AppUser;
import my.unibudget.common.ValidationException;
import my.unibudget.more.Images;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * Voice and receipt capture with ILMU (Supplement 09 option B). Every route is review-only: it returns drafts and
 * never writes data. The app saves the reviewed drafts through POST /drafts and /drafts/confirm, which keep
 * expectedRevision, idempotency and duplicate checks. On 503 AI_UNAVAILABLE the app offers manual entry.
 */
@RestController
@RequestMapping("/api/v1/ai")
@Tag(name = "AI (ILMU) capture")
public class AiCaptureApiController {

    static final int TRANSCRIBE_PER_MINUTE = 10;
    static final int VOICE_EXTRACT_PER_MINUTE = 20;
    static final int RECEIPT_PER_MINUTE = 10;

    private final VoiceExtractionService voice;
    private final ReceiptExtractionService receipts;
    private final AiRateLimiter limiter;

    public AiCaptureApiController(VoiceExtractionService voice, ReceiptExtractionService receipts,
                                  AiRateLimiter limiter) {
        this.voice = voice;
        this.receipts = receipts;
        this.limiter = limiter;
    }

    public record VoiceExtractRequest(String transcript, String requestId) {
    }

    @PostMapping(value = "/voice/transcribe", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(summary = "Speech to editable text (ILMU ASR)",
            description = "Multipart part 'audio': flac, m4a/mp4, mp3, ogg, wav or webm, at most 5 MB. Optional "
                    + "fields: language (en, ms, zh) and requestId. Returns the raw transcript for the user to edit; "
                    + "nothing is stored or logged.")
    public ApiResponse<VoiceExtractionService.TranscriptView> transcribe(
            @AuthenticationPrincipal AppUser user, @RequestPart("audio") MultipartFile audio,
            @RequestParam(required = false) String language, @RequestParam(required = false) String requestId) {
        String lang = language == null || language.isBlank() ? null : language.strip().toLowerCase(Locale.ROOT);
        new ValidationException.Collector()
                .check(AudioFiles.validLanguage(lang), "language", "Use en, ms or zh, or leave it out.")
                .check(requestId == null || requestId.length() <= 128, "requestId", "At most 128 characters.")
                .throwIfAny();
        AudioFiles.Clip clip = AudioFiles.check(audio);
        if (clip == null) {
            throw new ValidationException(Map.of("audio",
                    "Use a flac, m4a, mp3, ogg, wav or webm recording of at most 5 MB."));
        }
        limiter.check(user.id(), "voice-transcribe", TRANSCRIBE_PER_MINUTE);
        return ApiResponse.of(voice.transcribe(clip.data(), clip.fileName(), lang, requestId));
    }

    @PostMapping("/voice/extract")
    @Operation(summary = "Transcript to draft batch for review",
            description = "ILMU Flash (prompt v0.2) with strict validation; falls back to the RC6 local parser "
                    + "(provider = local). If batchBlocked is true, no draft may be confirmed until the user fixes "
                    + "blockReasons. Never saves anything.")
    public ApiResponse<VoiceExtractionService.VoiceReview> extractVoice(@AuthenticationPrincipal AppUser user,
                                                                       @RequestBody VoiceExtractRequest body) {
        String t = body.transcript() == null ? "" : body.transcript().strip();
        new ValidationException.Collector()
                .check(!t.isEmpty() && t.length() <= VoiceExtractionService.MAX_TRANSCRIPT, "transcript",
                        "Send a transcript of 1-" + VoiceExtractionService.MAX_TRANSCRIPT + " characters.")
                .check(body.requestId() == null || body.requestId().length() <= 128, "requestId",
                        "At most 128 characters.")
                .throwIfAny();
        limiter.check(user.id(), "voice-extract", VOICE_EXTRACT_PER_MINUTE);
        return ApiResponse.of(voice.extract(t, body.requestId()));
    }

    @PostMapping(value = "/receipt/extract", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(summary = "Receipt or payment screenshot to one draft for review (ILMU Vision)",
            description = "Multipart part 'image': JPG or PNG, at most 5 MB. Optional fields: kind (receipt | "
                    + "screenshot, sets the source Receipt Scan | Screenshot Scan) and requestId. Never saves "
                    + "anything; the image is not stored or logged.")
    public ApiResponse<ReceiptExtractionService.ReceiptReview> extractReceipt(
            @AuthenticationPrincipal AppUser user, @RequestPart("image") MultipartFile image,
            @RequestParam(required = false) String kind, @RequestParam(required = false) String requestId) {
        String k = kind == null || kind.isBlank() ? "receipt" : kind.strip();
        new ValidationException.Collector()
                .check("receipt".equals(k) || "screenshot".equals(k), "kind", "Use receipt or screenshot.")
                .check(requestId == null || requestId.length() <= 128, "requestId", "At most 128 characters.")
                .throwIfAny();
        Images.Image img = Images.check(image);
        if (img == null) {
            throw new ValidationException(Map.of("image", "Use a JPG or PNG image of at most 5 MB."));
        }
        limiter.check(user.id(), "receipt-extract", RECEIPT_PER_MINUTE);
        String source = "receipt".equals(k) ? "Receipt Scan" : "Screenshot Scan";
        return ApiResponse.of(receipts.extract(img.data(), img.contentType(), source, requestId));
    }

    @PostMapping(value = "/receipt/extract-batch", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(summary = "One screenshot to all independently completed transaction drafts (review only)",
            description = "JPG or PNG, at most 5 MB and eight completed transactions. Incomplete or blocked batches "
                    + "cannot be saved by the app. Shares the existing receipt rate limit. No financial writes.")
    public ApiResponse<ReceiptExtractionService.ScreenshotBatch> extractScreenshotBatch(
            @AuthenticationPrincipal AppUser user, @RequestPart("image") MultipartFile image,
            @RequestParam(required = false) String requestId) {
        new ValidationException.Collector()
                .check(requestId == null || requestId.length() <= 128, "requestId", "At most 128 characters.")
                .throwIfAny();
        Images.Image img = Images.check(image);
        if (img == null) {
            throw new ValidationException(Map.of("image", "Use a JPG or PNG image of at most 5 MB."));
        }
        limiter.check(user.id(), "receipt-extract", RECEIPT_PER_MINUTE);
        return ApiResponse.of(receipts.extractScreenshotBatch(img.data(), img.contentType(), requestId));
    }

}

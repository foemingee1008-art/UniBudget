package my.unibudget.more;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Locale;
import org.springframework.web.multipart.MultipartFile;

/**
 * RC6 FeedbackAttachment rules (more_logic.dart): JPG/JPEG/PNG, more than 0 bytes and at most 5 MiB. The server
 * also checks the actual file content (magic bytes), not just the name, as the contract requires.
 */
public final class Images {

    public static final int MAX_BYTES = 5 * 1024 * 1024;

    private Images() {
    }

    public record Image(String fileName, String contentType, byte[] data) {
    }

    /** @return the checked image, or null if it is not an accepted JPG/PNG within the size limit */
    public static Image check(MultipartFile file) {
        if (file == null || file.isEmpty() || file.getSize() > MAX_BYTES) {
            return null;
        }
        String name = file.getOriginalFilename() == null ? "" : file.getOriginalFilename().strip();
        if (!name.toLowerCase(Locale.ROOT).matches(".*\\.(jpe?g|png)$") || name.length() > 200) {
            return null;
        }
        byte[] data;
        try {
            data = file.getBytes();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        String type = detect(data);
        return type == null ? null : new Image(name.replaceAll("[\\p{Cntrl}/\\\\]", "_"), type, data);
    }

    /** image/jpeg or image/png from the first bytes, else null. */
    public static String detect(byte[] d) {
        if (d.length >= 3 && (d[0] & 0xFF) == 0xFF && (d[1] & 0xFF) == 0xD8 && (d[2] & 0xFF) == 0xFF) {
            return "image/jpeg";
        }
        if (d.length >= 8 && (d[0] & 0xFF) == 0x89 && d[1] == 'P' && d[2] == 'N' && d[3] == 'G'
                && d[4] == 0x0D && d[5] == 0x0A && d[6] == 0x1A && d[7] == 0x0A) {
            return "image/png";
        }
        return null;
    }
}

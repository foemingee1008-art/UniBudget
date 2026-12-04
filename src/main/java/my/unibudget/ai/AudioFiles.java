package my.unibudget.ai;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Set;
import org.springframework.web.multipart.MultipartFile;

/**
 * Voice clip checks for /ai/voice/transcribe. The content (magic bytes) decides the format, not the name. The size
 * cap (5 MiB, about 5 minutes of m4a) is also the duration limit: the server never decodes audio.
 */
final class AudioFiles {

    static final int MAX_BYTES = 5 * 1024 * 1024;

    private AudioFiles() {
    }

    /** A checked clip; {@code fileName} is neutral ("clip.m4a") so the user's file name never reaches ILMU. */
    record Clip(String fileName, byte[] data) {
    }

    /** @return the checked clip, or null if it is empty, too large, or not a format ILMU ASR accepts */
    static Clip check(MultipartFile file) {
        if (file == null || file.isEmpty() || file.getSize() > MAX_BYTES) {
            return null;
        }
        byte[] data;
        try {
            data = file.getBytes();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        String ext = detect(data);
        return ext == null ? null : new Clip("clip." + ext, data);
    }

    /** File extension for the detected format (flac, wav, ogg, webm, m4a, mp3), else null. */
    static String detect(byte[] d) {
        if (starts(d, 0, "fLaC")) {
            return "flac";
        }
        if (starts(d, 0, "RIFF") && starts(d, 8, "WAVE")) {
            return "wav";
        }
        if (starts(d, 0, "OggS")) {
            return "ogg";
        }
        if (d.length >= 4 && (d[0] & 0xFF) == 0x1A && (d[1] & 0xFF) == 0x45 && (d[2] & 0xFF) == 0xDF
                && (d[3] & 0xFF) == 0xA3) {
            return "webm";
        }
        if (starts(d, 4, "ftyp")) {
            return "m4a";      // MP4 family (m4a, mp4, 3gp-style AAC from phone recorders)
        }
        if (starts(d, 0, "ID3") || (d.length >= 2 && (d[0] & 0xFF) == 0xFF && (d[1] & 0xE0) == 0xE0)) {
            return "mp3";
        }
        return null;
    }

    private static boolean starts(byte[] d, int offset, String ascii) {
        byte[] p = ascii.getBytes(StandardCharsets.US_ASCII);
        if (d.length < offset + p.length) {
            return false;
        }
        for (int i = 0; i < p.length; i++) {
            if (d[offset + i] != p[i]) {
                return false;
            }
        }
        return true;
    }

    /** ASR language hint: en, ms or zh; null lets the model detect it. Anything else is invalid. */
    static boolean validLanguage(String language) {
        return language == null || LANGUAGES.contains(language.toLowerCase(Locale.ROOT));
    }

    static final Set<String> LANGUAGES = Set.of("en", "ms", "zh");
}

package my.unibudget.auth;

import my.unibudget.common.ApiException;

/** Supabase Auth rejected or could not process a request. Messages are generic and safe to show. */
public class SupabaseAuthException extends ApiException {

    public SupabaseAuthException(int status, String code, String userMessage) {
        super(status, code, userMessage);
    }

    static SupabaseAuthException invalidCredentials() {
        return new SupabaseAuthException(401, "INVALID_CREDENTIALS", "Incorrect email or password.");
    }

    static SupabaseAuthException invalidRefreshToken() {
        return new SupabaseAuthException(401, "INVALID_REFRESH_TOKEN", "Your session has ended. Please sign in again.");
    }

    static SupabaseAuthException emailTaken() {
        return new SupabaseAuthException(409, "EMAIL_ALREADY_REGISTERED",
                "An account with this email already exists. Please sign in.");
    }

    static SupabaseAuthException weakPassword() {
        return new SupabaseAuthException(422, "WEAK_PASSWORD", "Please choose a stronger password (at least 8 characters).");
    }

    static SupabaseAuthException invalidEmail() {
        return new SupabaseAuthException(422, "INVALID_EMAIL", "Enter a valid email address.");
    }

    static SupabaseAuthException confirmationRequired() {
        return new SupabaseAuthException(422, "EMAIL_CONFIRMATION_REQUIRED",
                "Check your inbox to confirm your email, then sign in.");
    }

    static SupabaseAuthException invalidResetCode() {
        return new SupabaseAuthException(422, "INVALID_RESET_CODE",
                "This code is wrong or has expired. Request a new reset email.");
    }

    static SupabaseAuthException samePassword() {
        return new SupabaseAuthException(422, "SAME_PASSWORD", "Choose a password different from your current one.");
    }

    static SupabaseAuthException rateLimited() {
        return new SupabaseAuthException(429, "RATE_LIMITED", "Too many attempts. Please wait a minute and try again.");
    }

    static SupabaseAuthException unavailable() {
        return new SupabaseAuthException(503, "AUTH_UNAVAILABLE", "Sign-in is temporarily unavailable. Please try again shortly.");
    }
}

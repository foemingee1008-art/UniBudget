package my.unibudget.auth;

import java.util.UUID;

/**
 * The signed-in student, taken from a verified Supabase access token. {@code id} is the token's {@code sub}
 * (Supabase {@code auth.users.id}) and scopes every database query.
 */
public record AppUser(UUID id, String email) {
}

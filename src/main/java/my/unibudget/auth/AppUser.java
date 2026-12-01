package my.unibudget.auth;

import java.io.Serializable;
import java.util.UUID;

/**
 * The signed-in student, stored in the server session after Supabase Auth verified the password.
 * {@code id} is the Supabase {@code auth.users.id} and scopes every database query.
 */
public record AppUser(UUID id, String email) implements Serializable {
}

package my.unibudget.auth;

/** Sign-up or sign-in was rejected. The message is safe to show to the user. */
public class SupabaseAuthException extends RuntimeException {

    public SupabaseAuthException(String userMessage) {
        super(userMessage);
    }
}

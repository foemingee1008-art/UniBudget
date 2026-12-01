package my.unibudget.common;

/** A requested record does not exist or does not belong to the signed-in user. Rendered as 404. */
public class NotFoundException extends RuntimeException {

    public NotFoundException(String what) {
        super(what + " not found");
    }
}

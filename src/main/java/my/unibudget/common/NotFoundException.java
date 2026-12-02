package my.unibudget.common;

/**
 * The resource does not exist or belongs to another account: HTTP 404. The two cases are deliberately
 * indistinguishable so other users' data is never disclosed.
 */
public class NotFoundException extends ApiException {

    public NotFoundException(String what) {
        super(404, "NOT_FOUND", what + " not found");
    }
}

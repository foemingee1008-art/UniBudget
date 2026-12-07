package my.unibudget.api;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a response field added by financial model v2. It is left out of responses while
 * {@code FINANCIAL_MODEL=v1}, so the current app sees exactly today's API (see {@link V2FieldsModule}).
 */
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.FIELD, ElementType.METHOD, ElementType.RECORD_COMPONENT})
public @interface V2Field {
}

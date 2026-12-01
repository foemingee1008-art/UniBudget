package my.unibudget.finance;

/** A short explanation of a What-if result, with where it came from so the UI can label it honestly. */
public record Explanation(String text, boolean fromAi) {
}

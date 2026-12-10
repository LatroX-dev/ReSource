package dev.latrox.resourceunified.pack;

import java.util.List;

/**
 * Raised when pack-author configuration fails schema, registry, or required-provider validation.
 */
public final class PackValidationException extends IllegalStateException {
    private final List<String> diagnostics;

    public PackValidationException(String summary, List<String> diagnostics) {
        super(formatMessage(summary, diagnostics));
        this.diagnostics = List.copyOf(diagnostics);
    }

    public List<String> diagnostics() {
        return diagnostics;
    }

    private static String formatMessage(String summary, List<String> diagnostics) {
        var builder = new StringBuilder(summary);
        for (String diagnostic : diagnostics) {
            builder.append("\n  - ").append(diagnostic);
        }
        return builder.toString();
    }
}

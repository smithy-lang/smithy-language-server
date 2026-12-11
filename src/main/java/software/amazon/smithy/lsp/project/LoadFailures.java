/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */

package software.amazon.smithy.lsp.project;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.eclipse.lsp4j.Position;
import software.amazon.smithy.lsp.document.Document;
import software.amazon.smithy.lsp.syntax.Syntax;
import software.amazon.smithy.model.Model;
import software.amazon.smithy.model.SourceLocation;
import software.amazon.smithy.model.loader.ModelAssembler;
import software.amazon.smithy.model.node.Node;
import software.amazon.smithy.model.validation.Severity;
import software.amazon.smithy.model.validation.ValidatedResult;
import software.amazon.smithy.model.validation.ValidationEvent;

/**
 * A failure to assemble a project's model, because smithy-model threw instead
 * of reporting validation events.
 *
 * <p>smithy-model throws on invalid tagged string literal content, like
 * {@code #hex "a"}, and a validator can throw too. If the model loads without
 * validation, it's kept unvalidated, and the updated files get an error for
 * the failure.
 *
 * <p>Otherwise, since the exception has no source location, the literals of
 * the files that were assembled are decoded one by one to find the files to
 * blame, which get an error at each literal that fails to decode. The files to
 * blame are left out of the model, so the other files' updates aren't lost
 * with theirs, and a project loads without them. If they're the only files an
 * update changed, the previous model is kept instead, so the shapes from their
 * last successful load stand in for them while their literals are typed,
 * unless those shapes are from changes that were discarded. A file left out of
 * the model would fail again, so it's only reloaded once its own literals
 * decode, and every other file, except those whose shapes stand in, is
 * reloaded with it, since shapes in other files that depend on its shapes,
 * like by mixin, were left out too. If the model then fails with nothing to
 * blame, the model loaded without the files that rejoined it, so they're left
 * out again, with an error at their start, until they change.
 *
 * <p>If no file can be blamed, or the model still fails without the files to
 * blame, the model from the last successful assembly is kept, and the updated
 * files are stale: their updates are lost, so they're made again on the next
 * update, and each stale file gets an error saying so. Loading a project
 * fails instead.
 *
 * <p>That error can't say which file caused the failure. Every update fails
 * until that file is fixed, so a file updated in the meantime gets the error
 * too, and a file that's fixed while another one still fails to load keeps it.
 * If no updated file is still in the project, like when files were only
 * removed, the failure is only logged.
 *
 * <p>TODO: Remove the blame once smithy-model reports tagged literal decoding
 *  failures as located validation events.
 *
 * @param message The message of the error for the failure, empty if there's
 *  no failure.
 * @param errorPaths The paths of the files in the project that get the error.
 * @param stalePaths The paths of the files whose updates, or removal, were
 *  lost. Their events from the last successful assembly are left out, since
 *  their text has changed since.
 * @param blamedErrors The errors at the invalid literals of the files to
 *  blame, by path, which they get instead of the error for the failure. Their
 *  current text isn't in the model, so their events from the last successful
 *  assembly are left out too.
 * @param leftOutPaths The paths of the files whose shapes are left out of the
 *  model, rather than standing in from their last successful load.
 */
record LoadFailures(
        String message,
        Set<String> errorPaths,
        Set<String> stalePaths,
        Map<String, List<ValidationEvent>> blamedErrors,
        Set<String> leftOutPaths
) {
    static final LoadFailures NONE = new LoadFailures("", Set.of(), Set.of(), Map.of(), Set.of());

    private static final Logger LOGGER = Logger.getLogger(LoadFailures.class.getName());
    private static final String LOAD_FAILED = "Failed to load model, so changes to this file aren't loaded: ";

    LoadFailures {
        errorPaths = Set.copyOf(errorPaths);
        stalePaths = Set.copyOf(stalePaths);
        blamedErrors = Map.copyOf(blamedErrors);
        leftOutPaths = Set.copyOf(leftOutPaths);
    }

    /**
     * @param e The exception thrown while loading the model.
     * @param updatedPaths The paths of the updated files, which are now stale.
     * @param projectPaths The paths of the files in the project.
     * @return The failures of an update whose model failed to load.
     */
    static LoadFailures loadFailed(RuntimeException e, Set<String> updatedPaths, Set<String> projectPaths) {
        return new LoadFailures(LOAD_FAILED + describe(e),
                inProject(updatedPaths, projectPaths), updatedPaths, Map.of(), Set.of());
    }

    /**
     * @param e The exception thrown while validating the model, which loaded
     *  without validation.
     * @param updatedPaths The paths of the updated files.
     * @param projectPaths The paths of the files in the project.
     * @return The failures of an update whose model failed to validate.
     */
    static LoadFailures validationFailed(RuntimeException e, Set<String> updatedPaths, Set<String> projectPaths) {
        return new LoadFailures("Failed to validate model: " + describe(e),
                inProject(updatedPaths, projectPaths), Set.of(), Map.of(), Set.of());
    }

    /**
     * @param e The exception thrown while assembling a model.
     * @param texts The text of each file that was assembled, by path.
     * @return Errors for the invalid tagged literals in {@code texts}, by path,
     *  which explain {@code e} if there are any.
     */
    static Map<String, List<ValidationEvent>> blame(RuntimeException e, Map<String, String> texts) {
        Map<String, List<ValidationEvent>> errors = new HashMap<>();
        texts.forEach((path, text) -> {
            List<ValidationEvent> fileErrors = invalidTaggedLiterals(path, text);
            if (!fileErrors.isEmpty()) {
                errors.put(path, fileErrors);
            }
        });
        if (!errors.isEmpty()) {
            LOGGER.log(Level.FINE, "Failed to assemble model due to invalid tagged literals in " + errors.keySet(), e);
        }
        return errors;
    }

    /**
     * @param e The exception thrown while assembling a model with the files
     *  that rejoined it, which no literal explains.
     * @param rejoinedPaths The paths of the files that rejoined the model.
     * @return Errors for the files that rejoined, by path, which are left out
     *  again, since the model loaded without them.
     */
    static Map<String, List<ValidationEvent>> blameRejoined(RuntimeException e, Set<String> rejoinedPaths) {
        Map<String, List<ValidationEvent>> errors = new HashMap<>();
        for (String path : rejoinedPaths) {
            errors.put(path, List.of(errorAtStart(path, LOAD_FAILED + describe(e))));
        }
        LOGGER.log(Level.FINE, "Failed to assemble model once " + rejoinedPaths + " rejoined it", e);
        return errors;
    }

    /**
     * @param updatedPaths The paths of the files being updated.
     * @return These failures, with {@code updatedPaths} stale.
     */
    LoadFailures withStalePaths(Set<String> updatedPaths) {
        return new LoadFailures(message, errorPaths, updatedPaths, blamedErrors, leftOutPaths);
    }

    /**
     * @param blamedErrors The errors of the files to blame, by path.
     * @param leftOutPaths The paths of the files left out of the model.
     * @return These failures, with the files to blame, which get their errors
     *  instead of the error for the failure.
     */
    LoadFailures withBlame(Map<String, List<ValidationEvent>> blamedErrors, Set<String> leftOutPaths) {
        Set<String> unblamedErrorPaths = new HashSet<>(errorPaths);
        unblamedErrorPaths.removeAll(blamedErrors.keySet());
        return new LoadFailures(message, unblamedErrorPaths, stalePaths, blamedErrors, leftOutPaths);
    }

    /**
     * @param previous The failures these ones follow.
     * @return The paths of the files that got or lost an error, or whose errors
     *  changed, or whose events were left out or restored, from {@code previous}
     *  to these failures.
     */
    Set<String> pathsChangedSince(LoadFailures previous) {
        Set<String> paths = new HashSet<>();
        for (LoadFailures failures : List.of(previous, this)) {
            paths.addAll(failures.errorPaths);
            paths.addAll(failures.stalePaths);
            paths.addAll(failures.blamedErrors.keySet());
        }
        paths.removeIf(path -> Objects.equals(errorMessageOf(path), previous.errorMessageOf(path))
                && Objects.equals(blamedErrors.get(path), previous.blamedErrors.get(path))
                && stalePaths.contains(path) == previous.stalePaths.contains(path));
        return paths;
    }

    /**
     * @param assembled The result of the last successful assembly.
     * @return {@code assembled}, without the events of the stale files and the
     *  files to blame, and with the errors of each file that gets any.
     */
    ValidatedResult<Model> applyTo(ValidatedResult<Model> assembled) {
        if (errorPaths.isEmpty() && stalePaths.isEmpty() && blamedErrors.isEmpty()) {
            return assembled;
        }
        List<ValidationEvent> events = new ArrayList<>();
        for (ValidationEvent event : assembled.getValidationEvents()) {
            String path = event.getSourceLocation().getFilename();
            if (!stalePaths.contains(path) && !blamedErrors.containsKey(path)) {
                events.add(event);
            }
        }
        for (String path : errorPaths) {
            events.add(errorAtStart(path, message));
        }
        blamedErrors.values().forEach(events::addAll);
        return new ValidatedResult<>(assembled.getResult().orElse(null), events);
    }

    /**
     * Walks the literals smithy-model would decode, i.e. outside comments and
     * doc comments, which only exist in the IDL.
     *
     * @param path The path of the file.
     * @param text The text of the file.
     * @return Errors for the tagged literals in {@code text} that fail to decode.
     */
    static List<ValidationEvent> invalidTaggedLiterals(String path, String text) {
        if (!path.endsWith(".smithy")) {
            return List.of();
        }

        Document document = Document.of(text);
        Syntax.IdlParseResult parse = Syntax.parseIdl(document);
        // In order, so the literals within an earlier one can be skipped
        SortedSet<Integer> literalStarts = new TreeSet<>();
        for (Syntax.Statement statement : parse.statements()) {
            Syntax.Node value = switch (statement) {
                case Syntax.Statement.Control control -> control.value();
                case Syntax.Statement.Metadata metadata -> metadata.value();
                case Syntax.Statement.TraitApplication application -> application.value();
                case Syntax.Statement.MemberDef memberDef -> memberDef.value();
                case Syntax.Statement.ElidedMemberDef elidedMemberDef -> elidedMemberDef.value();
                case Syntax.Statement.EnumMemberDef enumMemberDef -> enumMemberDef.value();
                case Syntax.Statement.NodeMemberDef nodeMemberDef -> nodeMemberDef.value();
                default -> null;
            };
            if (value != null) {
                value.consume(node -> addLiteralStart(text, node, literalStarts));
            }
        }
        // The parser leaves a value it fails to parse out of its object, array, or trait
        // value, so it's only in the errors
        for (Syntax.Err err : parse.errors()) {
            if (err instanceof Syntax.Node.Err nodeErr) {
                addLiteralStart(text, nodeErr, literalStarts);
            }
        }

        String version = parse.version().version();
        List<ValidationEvent> errors = new ArrayList<>();
        int scannedTo = 0;
        for (int start : literalStarts) {
            // Literals within an earlier one, as smithy-model reads it, aren't decoded
            int end = start < scannedTo ? -1 : taggedLiteralEnd(text, start);
            if (end < 0) {
                continue;
            }
            scannedTo = end;
            String failure = decodingFailure(version, text.substring(start, end));
            if (failure != null) {
                Position position = document.positionAtIndex(start);
                errors.add(ValidationEvent.builder()
                        .id("Model")
                        .severity(Severity.ERROR)
                        .sourceLocation(new SourceLocation(path, position.getLine() + 1, position.getCharacter() + 1))
                        .message(failure)
                        .build());
            }
        }
        return errors;
    }

    private String errorMessageOf(String path) {
        return errorPaths.contains(path) ? message : null;
    }

    // The exception has no source location, so the error is at the start of the file
    private static ValidationEvent errorAtStart(String path, String message) {
        return ValidationEvent.builder()
                .id("Model")
                .severity(Severity.ERROR)
                .sourceLocation(new SourceLocation(path, 1, 1))
                .message(message)
                .build();
    }

    private static String describe(RuntimeException e) {
        // Validators run in a parallel stream, which rethrows an exception from another thread as a
        // copy with the original as its cause, so the message would depend on where it was thrown
        Throwable original = e;
        while (original.getCause() != null && original.getCause().getClass() == original.getClass()) {
            original = original.getCause();
        }
        return Objects.requireNonNullElse(original.getMessage(), original.toString());
    }

    private static Set<String> inProject(Set<String> paths, Set<String> projectPaths) {
        Set<String> result = new HashSet<>(paths);
        result.retainAll(projectPaths);
        return result;
    }

    // Adds the start of the tagged literal that node is, if it's one
    private static void addLiteralStart(String text, Syntax.Node node, Set<Integer> literalStarts) {
        switch (node) {
            // Not the node's span, which a trait value's extends to its parens
            case Syntax.Node.Tagged tagged -> literalStarts.add(tagged.tag().start() - 1); // '#'
            // The parser ends a raw string at a new line, unlike smithy-model, so a
            // tagged literal that doesn't is an error, which starts at its tag, or at
            // the paren of a trait value
            case Syntax.Node.Err err -> {
                int start = text.indexOf('#', err.start());
                if (start >= 0 && start < err.end()) {
                    literalStarts.add(start);
                }
            }
            default -> {
            }
        }
    }

    // Finds the end of the tagged literal at the '#' at start the way smithy-model's
    // tokenizer does, which unlike the parser reads a raw string across new lines, to
    // the next unescaped quote, or the end of the text. Returns -1 if there's no
    // string after the tag, so it's not a tagged literal.
    private static int taggedLiteralEnd(String text, int start) {
        int i = start + 1;
        while (i < text.length() && (Character.isLetterOrDigit(text.charAt(i)) || text.charAt(i) == '_')) {
            i++;
        }
        while (i < text.length() && (text.charAt(i) == ' ' || text.charAt(i) == '\t')) {
            i++;
        }
        if (!text.startsWith("\"", i)) {
            return -1;
        }
        if (text.startsWith("\"\"", i) && !text.startsWith("\"\"\"", i)) {
            return i + 2;
        }

        String delimiter = text.startsWith("\"\"\"", i) ? "\"\"\"" : "\"";
        i += delimiter.length();
        while (i < text.length() && !text.startsWith(delimiter, i)) {
            i += text.charAt(i) == '\\' ? 2 : 1;
        }
        return Math.min(i + delimiter.length(), text.length());
    }

    // smithy-model's decoding isn't public, so the literal is decoded by loading
    // it alone, in a file with the same version, since a version that doesn't
    // support tagged literals reports a syntax error instead of throwing.
    private static String decodingFailure(String version, String literal) {
        StringBuilder model = new StringBuilder();
        if (!version.isEmpty()) {
            model.append("$version: ").append(Node.printJson(Node.from(version))).append('\n');
        }
        model.append("metadata literal = ").append(literal).append('\n');
        try {
            new ModelAssembler()
                    .disablePrelude()
                    .disableValidation()
                    .addUnparsedModel("literal.smithy", model.toString())
                    .assemble();
            return null;
        } catch (RuntimeException e) {
            return e.getMessage();
        }
    }
}

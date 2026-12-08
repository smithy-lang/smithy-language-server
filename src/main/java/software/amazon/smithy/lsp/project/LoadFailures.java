/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */

package software.amazon.smithy.lsp.project;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import software.amazon.smithy.model.Model;
import software.amazon.smithy.model.SourceLocation;
import software.amazon.smithy.model.validation.Severity;
import software.amazon.smithy.model.validation.ValidatedResult;
import software.amazon.smithy.model.validation.ValidationEvent;

/**
 * A failure to assemble a project's model on an update, because smithy-model
 * threw instead of reporting validation events.
 *
 * <p>smithy-model throws on invalid tagged string literal content, like
 * {@code #hex "a"}, and a validator can throw too. If the model loads without
 * validation, it's kept unvalidated, and the updated files get an error for
 * the failure. Otherwise the model from the last successful assembly is kept,
 * and the updated files are stale: their updates are lost, so they're made
 * again on the next update, and each stale file gets an error saying so.
 *
 * <p>The exception has no source location, so the error can't say which file
 * caused the failure. Every update fails until that file is fixed, so a file
 * updated in the meantime gets the error too, and a file that's fixed while
 * another one still fails to load keeps it. If no updated file is still in
 * the project, like when files were only removed, the failure is only logged.
 *
 * @param message The message of the error for the failure, empty if there's
 *  no failure.
 * @param errorPaths The paths of the files in the project that get the error.
 * @param stalePaths The paths of the files whose updates, or removal, were
 *  lost. Their events from the last successful assembly are left out, since
 *  their text has changed since.
 */
record LoadFailures(String message, Set<String> errorPaths, Set<String> stalePaths) {
    static final LoadFailures NONE = new LoadFailures("", Set.of(), Set.of());

    LoadFailures {
        errorPaths = Set.copyOf(errorPaths);
        stalePaths = Set.copyOf(stalePaths);
    }

    /**
     * @param e The exception thrown while loading the model.
     * @param updatedPaths The paths of the updated files, which are now stale.
     * @param projectPaths The paths of the files in the project.
     * @return The failures of an update whose model failed to load.
     */
    static LoadFailures loadFailed(RuntimeException e, Set<String> updatedPaths, Set<String> projectPaths) {
        return new LoadFailures("Failed to load model, so changes to this file aren't loaded: " + describe(e),
                inProject(updatedPaths, projectPaths), updatedPaths);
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
                inProject(updatedPaths, projectPaths), Set.of());
    }

    /**
     * @param updatedPaths The paths of the files being updated.
     * @return These failures, with {@code updatedPaths} stale.
     */
    LoadFailures withStalePaths(Set<String> updatedPaths) {
        return new LoadFailures(message, errorPaths, updatedPaths);
    }

    /**
     * @param previous The failures these ones follow.
     * @return The paths of the files that got or lost an error, or whose error
     *  message changed, or whose events were left out or restored, from
     *  {@code previous} to these failures.
     */
    Set<String> pathsChangedSince(LoadFailures previous) {
        Set<String> paths = new HashSet<>();
        for (LoadFailures failures : List.of(previous, this)) {
            paths.addAll(failures.errorPaths);
            paths.addAll(failures.stalePaths);
        }
        paths.removeIf(path -> Objects.equals(errorMessageOf(path), previous.errorMessageOf(path))
                && stalePaths.contains(path) == previous.stalePaths.contains(path));
        return paths;
    }

    /**
     * @param assembled The result of the last successful assembly.
     * @return {@code assembled}, without the events of the stale files, and
     *  with an error on each file that gets one.
     */
    ValidatedResult<Model> applyTo(ValidatedResult<Model> assembled) {
        if (errorPaths.isEmpty() && stalePaths.isEmpty()) {
            return assembled;
        }
        List<ValidationEvent> events = new ArrayList<>();
        for (ValidationEvent event : assembled.getValidationEvents()) {
            if (!stalePaths.contains(event.getSourceLocation().getFilename())) {
                events.add(event);
            }
        }
        for (String path : errorPaths) {
            // The exception has no source location, so the error is at the start of the file
            events.add(ValidationEvent.builder()
                    .id("Model")
                    .severity(Severity.ERROR)
                    .sourceLocation(new SourceLocation(path, 1, 1))
                    .message(message)
                    .build());
        }
        return new ValidatedResult<>(assembled.getResult().orElse(null), events);
    }

    private String errorMessageOf(String path) {
        return errorPaths.contains(path) ? message : null;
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
}

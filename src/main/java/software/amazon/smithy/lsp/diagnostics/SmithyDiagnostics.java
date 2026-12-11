/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */

package software.amazon.smithy.lsp.diagnostics;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;
import org.eclipse.lsp4j.Diagnostic;
import org.eclipse.lsp4j.DiagnosticCodeDescription;
import org.eclipse.lsp4j.DiagnosticSeverity;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.Range;
import software.amazon.smithy.lsp.document.DocumentParser;
import software.amazon.smithy.lsp.project.BuildFile;
import software.amazon.smithy.lsp.project.IdlFile;
import software.amazon.smithy.lsp.project.Project;
import software.amazon.smithy.lsp.project.ProjectAndFile;
import software.amazon.smithy.lsp.project.SmithyFile;
import software.amazon.smithy.lsp.protocol.LspAdapter;
import software.amazon.smithy.lsp.syntax.StatementView;
import software.amazon.smithy.lsp.syntax.Syntax;
import software.amazon.smithy.model.validation.Severity;
import software.amazon.smithy.model.validation.ValidationEvent;

/**
 * Creates diagnostics for Smithy files.
 */
public final class SmithyDiagnostics {
    public static final String UPDATE_VERSION = "migrating-idl-1-to-2";
    public static final String DEFINE_VERSION = "define-idl-version";
    public static final String DETACHED_FILE = "detached-file";
    public static final String USE_SMITHY_BUILD = "use-smithy-build";

    private static final DiagnosticCodeDescription UPDATE_VERSION_DESCRIPTION =
            new DiagnosticCodeDescription("https://smithy.io/2.0/guides/migrating-idl-1-to-2.html");
    private static final DiagnosticCodeDescription USE_SMITHY_BUILD_DESCRIPTION =
            new DiagnosticCodeDescription("https://smithy.io/2.0/guides/smithy-build-json.html#using-smithy-build-json");

    private SmithyDiagnostics() {
    }

    /**
     * @param projectAndFile Project and file to get diagnostics for
     * @param minimumSeverity Minimum severity of validation events to diagnose
     * @return A list of diagnostics for the given project and file
     */
    public static List<Diagnostic> getFileDiagnostics(ProjectAndFile projectAndFile, Severity minimumSeverity) {
        if (LspAdapter.isJarFile(projectAndFile.uri()) || LspAdapter.isSmithyJarFile(projectAndFile.uri())) {
            // Don't send diagnostics to jar files since they can't be edited
            // and diagnostics could be misleading.
            return List.of();
        }

        Diagnose diagnose = switch (projectAndFile.file()) {
            case SmithyFile smithyFile -> new DiagnoseSmithy(smithyFile, projectAndFile.project());
            case BuildFile buildFile -> new DiagnoseBuild(buildFile, projectAndFile.project());
        };

        String path = projectAndFile.file().path();
        EventToDiagnostic eventToDiagnostic = diagnose.getEventToDiagnostic();

        List<Diagnostic> diagnostics = diagnose.getValidationEvents().stream()
                .filter(event -> event.getSeverity().compareTo(minimumSeverity) >= 0
                                 && event.getSourceLocation().getFilename().equals(path))
                .map(eventToDiagnostic::toDiagnostic)
                .collect(Collectors.toCollection(ArrayList::new));

        diagnose.addExtraDiagnostics(diagnostics);

        return diagnostics;
    }

    private sealed interface Diagnose {
        List<ValidationEvent> getValidationEvents();

        EventToDiagnostic getEventToDiagnostic();

        void addExtraDiagnostics(List<Diagnostic> diagnostics);
    }

    private record DiagnoseSmithy(SmithyFile smithyFile, Project project) implements Diagnose {
        @Override
        public List<ValidationEvent> getValidationEvents() {
            return project.modelResult().getValidationEvents();
        }

        @Override
        public EventToDiagnostic getEventToDiagnostic() {
            if (!(smithyFile instanceof IdlFile idlFile)) {
                return new Simple();
            }

            var idlParse = idlFile.getParse();
            var view = StatementView.createAtStart(idlParse).orElse(null);
            if (view == null) {
                return new Simple();
            } else {
                var documentParser = DocumentParser.forStatements(
                        smithyFile.document(), view.parseResult().statements());
                return new Idl(view, documentParser);
            }
        }

        @Override
        public void addExtraDiagnostics(List<Diagnostic> diagnostics) {
            Diagnostic versionDiagnostic = versionDiagnostic(smithyFile);
            if (versionDiagnostic != null) {
                diagnostics.add(versionDiagnostic);
            }

            if (project.type() == Project.Type.DETACHED) {
                diagnostics.add(detachedDiagnostic(smithyFile));
            }
        }


        private static Diagnostic versionDiagnostic(SmithyFile smithyFile) {
            if (!(smithyFile instanceof IdlFile idlFile)) {
                return null;
            }

            Syntax.IdlParseResult syntaxInfo = idlFile.getParse();
            if (syntaxInfo.version().version().startsWith("2")) {
                return null;
            } else if (!LspAdapter.isEmpty(syntaxInfo.version().range())) {
                var diagnostic = createDiagnostic(
                        syntaxInfo.version().range(), "You can upgrade to idl version 2.", UPDATE_VERSION);
                diagnostic.setCodeDescription(UPDATE_VERSION_DESCRIPTION);
                return diagnostic;
            } else {
                // lineEnd is inclusive on the last line, so use length() for a one-line document.
                var document = smithyFile.document();
                int end = document.lastLine() == 0 ? document.length() : document.lineEnd(0);
                Range range = LspAdapter.lineSpan(0, 0, end);
                return createDiagnostic(range, "You should define a version for your Smithy file", DEFINE_VERSION);
            }
        }

        private static Diagnostic detachedDiagnostic(SmithyFile smithyFile) {
            Range range;
            if (smithyFile.document() == null) {
                range = LspAdapter.origin();
            } else {
                // lineEnd is inclusive on the last line, so use length() for a one-line document.
                var document = smithyFile.document();
                int end = document.lastLine() == 0 ? document.length() : document.lineEnd(0);
                range = LspAdapter.lineSpan(0, 0, end);
            }

            return createDiagnostic(range, "This file isn't attached to a project", DETACHED_FILE);
        }
    }

    private record DiagnoseBuild(BuildFile buildFile, Project project) implements Diagnose {
        @Override
        public List<ValidationEvent> getValidationEvents() {
            return project().configEvents();
        }

        @Override
        public EventToDiagnostic getEventToDiagnostic() {
            return new Simple();
        }

        @Override
        public void addExtraDiagnostics(List<Diagnostic> diagnostics) {
            switch (buildFile.type()) {
                case SMITHY_BUILD_EXT_0, SMITHY_BUILD_EXT_1 -> diagnostics.add(useSmithyBuild());
                default -> {
                }
            }
        }

        private Diagnostic useSmithyBuild() {
            Range range = LspAdapter.origin();
            Diagnostic diagnostic = createDiagnostic(
                    range,
                    String.format("""
                            You should use smithy-build.json as your build configuration file for Smithy.
                            The %s file is not supported by Smithy, and support from the language server
                            will be removed in a later version.
                            """, buildFile.type().filename()),
                    USE_SMITHY_BUILD
            );
            diagnostic.setCodeDescription(USE_SMITHY_BUILD_DESCRIPTION);
            return diagnostic;
        }
    }

    private static Diagnostic createDiagnostic(Range range, String title, String code) {
        return new Diagnostic(range, title, DiagnosticSeverity.Warning, "smithy-language-server", code);
    }

    private sealed interface EventToDiagnostic {
        String HINT_PREFIX = System.lineSeparator() + System.lineSeparator() + "Hint: ";

        default Range getDiagnosticRange(ValidationEvent event) {
            var start = LspAdapter.toPosition(event.getSourceLocation());
            var end = LspAdapter.toPosition(event.getSourceLocation());
            end.setCharacter(end.getCharacter() + 1); // Range is exclusive

            return new Range(start, end);
        }

        default Diagnostic toDiagnostic(ValidationEvent event) {
            var diagnosticSeverity = switch (event.getSeverity()) {
                case ERROR, DANGER -> DiagnosticSeverity.Error;
                case WARNING -> DiagnosticSeverity.Warning;
                case NOTE -> DiagnosticSeverity.Information;
                default -> DiagnosticSeverity.Hint;
            };
            var diagnosticRange = getDiagnosticRange(event);
            var message = getMessage(event);
            return new Diagnostic(diagnosticRange, message, diagnosticSeverity, "Smithy");
        }

        private static String getMessage(ValidationEvent event) {
            var hint = event.getHint().orElse(null);
            if (hint == null) {
                return event.getId() + ": " + event.getMessage();
            }

            return event.getId() + ": " + event.getMessage() + HINT_PREFIX + hint;
        }
    }

    private record Simple() implements EventToDiagnostic {}

    private record Idl(StatementView view, DocumentParser parser) implements EventToDiagnostic {
        @Override
        public Range getDiagnosticRange(ValidationEvent event) {
            Position eventStart = LspAdapter.toPosition(event.getSourceLocation());
            final Range defaultRange = EventToDiagnostic.super.getDiagnosticRange(event);

            if (event.getShapeId().isPresent()) {
                int eventStartIndex = parser.getDocument().indexOfPosition(eventStart);
                Syntax.Statement statement = view.getStatementAt(eventStartIndex).orElse(null);

                if (statement instanceof Syntax.Statement.MemberDef def
                    && event.containsId("Target")
                    && def.target() != null) {
                    Range targetRange = targetRange(def.target(), eventStartIndex, event);
                    if (targetRange != null) {
                        return targetRange;
                    }
                } else if (statement instanceof Syntax.Statement.TraitApplication app) {
                    Range traitIdRange = LspAdapter.identRange(app.id(), parser.getDocument());
                    if (traitIdRange != null) {
                        traitIdRange.getStart().setCharacter(traitIdRange.getStart().getCharacter() - 1); // include @
                    }
                    return Objects.requireNonNullElse(traitIdRange, defaultRange);
                }
            }

            return Objects.requireNonNullElse(parser.findContiguousRange(event.getSourceLocation()), defaultRange);
        }

        private Range targetRange(Syntax.TargetExpr target, int eventStartIndex, ValidationEvent event) {
            Syntax.TargetExpr eventTarget = Objects.requireNonNullElse(
                    findSyntheticMemberTarget(target, eventStartIndex, event), target);
            return switch (eventTarget) {
                case Syntax.Ident ident when ident.isEmpty() -> null;
                case Syntax.Ident ident -> LspAdapter.identRange(ident, parser.getDocument());
                default -> parser.getDocument().rangeBetween(eventTarget.start(), eventTarget.end());
            };
        }

        // Members of the synthetic shapes created for inline collections are located
        // at the collection's opening '[' or '{', so find the corresponding piece.
        private static Syntax.TargetExpr findSyntheticMemberTarget(
                Syntax.TargetExpr target,
                int eventStartIndex,
                ValidationEvent event
        ) {
            return switch (target) {
                case Syntax.InlineList list when list.start() == eventStartIndex -> list.element();
                case Syntax.InlineList list -> findSyntheticMemberTarget(list.element(), eventStartIndex, event);
                case Syntax.InlineMap map when map.start() == eventStartIndex ->
                        isMapKey(event) ? map.key() : map.value();
                case Syntax.InlineMap map -> {
                    var inKey = findSyntheticMemberTarget(map.key(), eventStartIndex, event);
                    yield inKey != null ? inKey : findSyntheticMemberTarget(map.value(), eventStartIndex, event);
                }
                case Syntax.Ident ignored -> null;
            };
        }

        // Target events are on the `key` or `value` member, except a non-string
        // key, which is reported on the map itself.
        private static boolean isMapKey(ValidationEvent event) {
            return event.getShapeId()
                    .map(id -> id.getMember().orElse("key").equals("key"))
                    .orElse(false);
        }
    }
}

/*
 * Copyright 2023 Amazon.com, Inc. or its affiliates. All Rights Reserved.
 *
 * Licensed under the Apache License, Version 2.0 (the "License").
 * You may not use this file except in compliance with the License.
 * A copy of the License is located at
 *
 *  http://aws.amazon.com/apache2.0
 *
 * or in the "license" file accompanying this file. This file is distributed
 * on an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either
 * express or implied. See the License for the specific language governing
 * permissions and limitations under the License.
 */

package software.amazon.smithy.lsp.codeactions;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.eclipse.lsp4j.CodeAction;
import org.eclipse.lsp4j.CodeActionParams;
import org.eclipse.lsp4j.Diagnostic;
import software.amazon.smithy.lsp.diagnostics.SmithyDiagnostics;
import software.amazon.smithy.lsp.project.IdlFile;
import software.amazon.smithy.lsp.project.ProjectFile;
import software.amazon.smithy.lsp.syntax.Syntax;

public final class SmithyCodeActions {
    public static final String SMITHY_UPDATE_VERSION = "smithyUpdateVersion";
    public static final String SMITHY_DEFINE_VERSION = "smithyDefineVersion";

    private SmithyCodeActions() {

    }

    public static List<String> all() {
        return Arrays.asList(SMITHY_UPDATE_VERSION, SMITHY_DEFINE_VERSION);
    }

    /**
     * Given the `CodeActionParams` argument, compute a list of {@link CodeAction} that
     * are available related to the `$version` statement.
     *
     * Actions include:
     * * defining the version
     * * updating the version
     *
     * This particular implementation relies on specific {@link Diagnostic} to be available through the
     * {@link CodeActionParams}.
     * @param params {@link CodeActionParams} coming from
     * {@link org.eclipse.lsp4j.services.TextDocumentService#codeAction(CodeActionParams)}
     * @param file the file the code actions are requested for, or null if it isn't known
     * @return a list of {@link CodeAction} that can be applied
     */
    public static List<CodeAction> versionCodeActions(CodeActionParams params, ProjectFile file) {
        ArrayList<CodeAction> actions = new ArrayList<>();

        String fileUri = params.getTextDocument().getUri();
        boolean defineVersion = false;
        Diagnostic updateVersionDiagnostic = null;
        for (Diagnostic diagnostic : params.getContext().getDiagnostics()) {
            if (hasCode(diagnostic, SmithyDiagnostics.DEFINE_VERSION)) {
                defineVersion = true;
            } else if (updateVersionDiagnostic == null && hasCode(diagnostic, SmithyDiagnostics.UPDATE_VERSION)) {
                updateVersionDiagnostic = diagnostic;
            }
        }
        if (defineVersion) {
            actions.add(DefineVersionCodeAction.build(fileUri, hasShapeOrApply(file)));
        }
        if (updateVersionDiagnostic != null) {
            actions.add(UpdateVersionCodeAction.build(fileUri, updateVersionDiagnostic.getRange()));
        }
        return actions;
    }

    private static boolean hasShapeOrApply(ProjectFile file) {
        if (!(file instanceof IdlFile idlFile)) {
            return true;
        }
        for (Syntax.Statement statement : idlFile.getParse().statements()) {
            if (statement instanceof Syntax.Statement.ShapeDef || statement instanceof Syntax.Statement.Apply) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasCode(Diagnostic diagnostic, String code) {
        return diagnostic.getCode() != null
                && diagnostic.getCode().isLeft()
                && diagnostic.getCode().getLeft().equals(code);
    }
}

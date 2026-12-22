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

import java.util.List;
import java.util.Map;
import org.eclipse.lsp4j.CodeAction;
import org.eclipse.lsp4j.TextEdit;
import org.eclipse.lsp4j.WorkspaceEdit;
import software.amazon.smithy.lsp.protocol.LspAdapter;

public final class DefineVersionCodeAction {
    private static final int DEFAULT_VERSION = 1;
    private static final int EMPTY_FILE_VERSION = 2;

    private DefineVersionCodeAction() {

    }

    /**
     * Build a CodeAction instance that will add a $version statement at
     * the top of the file.
     *
     * <p>A file without a $version is parsed as IDL 1, so the inserted version
     * is 1 unless the file has no shape or apply statements.
     *
     * @param fileUri path to the file to update
     * @param hasShapeOrApply whether the file may contain shape or apply statements
     * @return a CodeAction with a single TextEdit in it
     */
    public static CodeAction build(String fileUri, boolean hasShapeOrApply) {
        int version = hasShapeOrApply ? DEFAULT_VERSION : EMPTY_FILE_VERSION;
        CodeAction codeAction = new CodeAction("Define the Smithy version as " + version);
        codeAction.setKind(SmithyCodeActions.SMITHY_DEFINE_VERSION);
        WorkspaceEdit wEdit = new WorkspaceEdit();
        TextEdit edit = new TextEdit(
                LspAdapter.origin(),
                String.format("$version: \"%s\"%n%n", version));
        Map<String, List<TextEdit>> changes = Map.of(fileUri, List.of(edit));
        wEdit.setChanges(changes);
        codeAction.setEdit(wEdit);
        return codeAction;
    }
}

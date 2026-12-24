/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */

package software.amazon.smithy.lsp.project;

import java.io.UncheckedIOException;
import java.util.concurrent.locks.ReentrantLock;
import software.amazon.smithy.lsp.document.Document;
import software.amazon.smithy.lsp.syntax.Syntax;
import software.amazon.smithy.utils.IoUtils;

/**
 * The language server's representation of a smithy-build.json
 * .smithy-project.json file.
 */
public final class BuildFile implements ProjectFile {
    private final String path;
    private final Document document;
    private final BuildFileType type;
    // The text the project was loaded with, which edits to the document don't change
    private final String loadedText;
    private final ReentrantLock parseLock = new ReentrantLock();
    private Syntax.NodeParseResult parseResult;

    private BuildFile(
            String path,
            Document document,
            BuildFileType type,
            Syntax.NodeParseResult parseResult
    ) {
        this.path = path;
        this.document = document;
        this.type = type;
        this.loadedText = document.copyText();
        this.parseResult = parseResult;
    }

    static BuildFile create(String path, Document document, BuildFileType type) {
        Syntax.NodeParseResult parseResult = Syntax.parseNode(document);
        return new BuildFile(path, document, type, parseResult);
    }

    @Override
    public String path() {
        return path;
    }

    @Override
    public Document document() {
        return document;
    }

    @Override
    public void reparse() {
        Syntax.NodeParseResult updatedParse = Syntax.parseNode(document());

        parseLock.lock();
        try {
            this.parseResult = updatedParse;
        } finally {
            parseLock.unlock();
        }
    }

    /**
     * @return The type of this build file
     */
    public BuildFileType type() {
        return type;
    }

    /**
     * @return Whether the file on disk has the text the project was loaded with
     */
    public boolean isUnchangedOnDisk() {
        try {
            return loadedText.equals(IoUtils.readUtf8File(path));
        } catch (UncheckedIOException e) {
            return false;
        }
    }

    /**
     * @return Whether the document has the text on disk, but the project was loaded with other text
     */
    public boolean isDocumentNewerThanLoadedText() {
        try {
            String diskText = IoUtils.readUtf8File(path);
            return !loadedText.equals(diskText) && document.copyText().equals(diskText);
        } catch (UncheckedIOException e) {
            return false;
        }
    }

    /**
     * @return The latest computed {@link Syntax.NodeParseResult} of this build file
     * @apiNote Don't call this method over and over. {@link Syntax.NodeParseResult}
     *  is immutable so just call this once and use the returned value.
     */
    public Syntax.NodeParseResult getParse() {
        parseLock.lock();
        try {
            return parseResult;
        } finally {
            parseLock.unlock();
        }
    }
}

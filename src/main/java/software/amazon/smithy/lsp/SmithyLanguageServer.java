/*
 * Copyright 2020 Amazon.com, Inc. or its affiliates. All Rights Reserved.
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

package software.amazon.smithy.lsp;

import static java.util.concurrent.CompletableFuture.completedFuture;
import static java.util.concurrent.CompletableFuture.supplyAsync;
import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static org.eclipse.lsp4j.jsonrpc.CompletableFutures.computeAsync;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.logging.Logger;
import org.eclipse.lsp4j.ClientCapabilities;
import org.eclipse.lsp4j.CodeAction;
import org.eclipse.lsp4j.CodeActionOptions;
import org.eclipse.lsp4j.CodeActionParams;
import org.eclipse.lsp4j.Command;
import org.eclipse.lsp4j.CompletionItem;
import org.eclipse.lsp4j.CompletionList;
import org.eclipse.lsp4j.CompletionOptions;
import org.eclipse.lsp4j.CompletionParams;
import org.eclipse.lsp4j.DeclarationParams;
import org.eclipse.lsp4j.DefinitionParams;
import org.eclipse.lsp4j.Diagnostic;
import org.eclipse.lsp4j.DidChangeConfigurationParams;
import org.eclipse.lsp4j.DidChangeTextDocumentParams;
import org.eclipse.lsp4j.DidChangeWatchedFilesParams;
import org.eclipse.lsp4j.DidChangeWorkspaceFoldersParams;
import org.eclipse.lsp4j.DidCloseTextDocumentParams;
import org.eclipse.lsp4j.DidOpenTextDocumentParams;
import org.eclipse.lsp4j.DidSaveTextDocumentParams;
import org.eclipse.lsp4j.DocumentFilter;
import org.eclipse.lsp4j.DocumentFormattingParams;
import org.eclipse.lsp4j.DocumentSymbol;
import org.eclipse.lsp4j.DocumentSymbolParams;
import org.eclipse.lsp4j.DynamicRegistrationCapabilities;
import org.eclipse.lsp4j.FoldingRange;
import org.eclipse.lsp4j.FoldingRangeRequestParams;
import org.eclipse.lsp4j.Hover;
import org.eclipse.lsp4j.HoverParams;
import org.eclipse.lsp4j.InitializeParams;
import org.eclipse.lsp4j.InitializeResult;
import org.eclipse.lsp4j.InitializedParams;
import org.eclipse.lsp4j.InlayHint;
import org.eclipse.lsp4j.InlayHintParams;
import org.eclipse.lsp4j.Location;
import org.eclipse.lsp4j.LocationLink;
import org.eclipse.lsp4j.PrepareRenameDefaultBehavior;
import org.eclipse.lsp4j.PrepareRenameParams;
import org.eclipse.lsp4j.PrepareRenameResult;
import org.eclipse.lsp4j.ProgressParams;
import org.eclipse.lsp4j.PublishDiagnosticsParams;
import org.eclipse.lsp4j.Range;
import org.eclipse.lsp4j.ReferenceParams;
import org.eclipse.lsp4j.Registration;
import org.eclipse.lsp4j.RegistrationParams;
import org.eclipse.lsp4j.RenameOptions;
import org.eclipse.lsp4j.RenameParams;
import org.eclipse.lsp4j.ServerCapabilities;
import org.eclipse.lsp4j.ServerInfo;
import org.eclipse.lsp4j.SetTraceParams;
import org.eclipse.lsp4j.SymbolInformation;
import org.eclipse.lsp4j.TextDocumentChangeRegistrationOptions;
import org.eclipse.lsp4j.TextDocumentClientCapabilities;
import org.eclipse.lsp4j.TextDocumentContentChangeEvent;
import org.eclipse.lsp4j.TextDocumentIdentifier;
import org.eclipse.lsp4j.TextDocumentRegistrationOptions;
import org.eclipse.lsp4j.TextDocumentSaveRegistrationOptions;
import org.eclipse.lsp4j.TextDocumentSyncKind;
import org.eclipse.lsp4j.TextEdit;
import org.eclipse.lsp4j.Unregistration;
import org.eclipse.lsp4j.UnregistrationParams;
import org.eclipse.lsp4j.WorkDoneProgressBegin;
import org.eclipse.lsp4j.WorkDoneProgressCancelParams;
import org.eclipse.lsp4j.WorkDoneProgressEnd;
import org.eclipse.lsp4j.WorkspaceEdit;
import org.eclipse.lsp4j.WorkspaceFolder;
import org.eclipse.lsp4j.WorkspaceFoldersOptions;
import org.eclipse.lsp4j.WorkspaceServerCapabilities;
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.eclipse.lsp4j.jsonrpc.messages.Either3;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseError;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseErrorCode;
import org.eclipse.lsp4j.services.LanguageClient;
import org.eclipse.lsp4j.services.LanguageClientAware;
import org.eclipse.lsp4j.services.LanguageServer;
import org.eclipse.lsp4j.services.TextDocumentService;
import org.eclipse.lsp4j.services.WorkspaceService;
import software.amazon.smithy.lsp.codeactions.SmithyCodeActions;
import software.amazon.smithy.lsp.diagnostics.SmithyDiagnostics;
import software.amazon.smithy.lsp.document.Document;
import software.amazon.smithy.lsp.ext.OpenProject;
import software.amazon.smithy.lsp.ext.SelectorParams;
import software.amazon.smithy.lsp.ext.ServerStatus;
import software.amazon.smithy.lsp.ext.SmithyProtocolExtensions;
import software.amazon.smithy.lsp.language.BuildCompletionHandler;
import software.amazon.smithy.lsp.language.BuildHoverHandler;
import software.amazon.smithy.lsp.language.CompletionHandler;
import software.amazon.smithy.lsp.language.DefinitionHandler;
import software.amazon.smithy.lsp.language.DocumentSymbolHandler;
import software.amazon.smithy.lsp.language.FoldingRangeHandler;
import software.amazon.smithy.lsp.language.HoverHandler;
import software.amazon.smithy.lsp.language.InlayHintHandler;
import software.amazon.smithy.lsp.language.ReferencesHandler;
import software.amazon.smithy.lsp.language.RenameHandler;
import software.amazon.smithy.lsp.project.BuildFile;
import software.amazon.smithy.lsp.project.IdlFile;
import software.amazon.smithy.lsp.project.Project;
import software.amazon.smithy.lsp.project.ProjectAndFile;
import software.amazon.smithy.lsp.project.ProjectFile;
import software.amazon.smithy.lsp.project.SmithyFile;
import software.amazon.smithy.lsp.protocol.LspAdapter;
import software.amazon.smithy.lsp.syntax.StatementView;
import software.amazon.smithy.lsp.syntax.Syntax;
import software.amazon.smithy.model.Model;
import software.amazon.smithy.model.loader.IdlTokenizer;
import software.amazon.smithy.model.selector.Selector;
import software.amazon.smithy.model.shapes.Shape;
import software.amazon.smithy.model.validation.Severity;
import software.amazon.smithy.syntax.Formatter;
import software.amazon.smithy.syntax.TokenTree;
import software.amazon.smithy.utils.IoUtils;

public class SmithyLanguageServer implements
        LanguageServer, LanguageClientAware, SmithyProtocolExtensions, WorkspaceService, TextDocumentService {
    private static final Logger LOGGER = Logger.getLogger(SmithyLanguageServer.class.getName());
    private static final ServerCapabilities CAPABILITIES;
    private static final long DID_CHANGE_REBUILD_DELAY_MILLIS = 200;

    static {
        ServerCapabilities capabilities = new ServerCapabilities();
        capabilities.setCodeActionProvider(new CodeActionOptions(SmithyCodeActions.all()));
        capabilities.setDefinitionProvider(true);
        capabilities.setDeclarationProvider(true);
        capabilities.setCompletionProvider(new CompletionOptions(true, null));
        capabilities.setHoverProvider(true);
        capabilities.setDocumentFormattingProvider(true);
        capabilities.setDocumentSymbolProvider(true);
        capabilities.setFoldingRangeProvider(true);
        capabilities.setInlayHintProvider(true);
        capabilities.setReferencesProvider(true);
        capabilities.setRenameProvider(new RenameOptions(true));

        WorkspaceFoldersOptions workspaceFoldersOptions = new WorkspaceFoldersOptions();
        workspaceFoldersOptions.setSupported(true);
        capabilities.setWorkspace(new WorkspaceServerCapabilities(workspaceFoldersOptions));

        CAPABILITIES = capabilities;
    }

    private SmithyLanguageClient client;
    private final ServerState state;
    private ClientCapabilities clientCapabilities;
    private ServerOptions serverOptions;
    private String version;
    private volatile boolean shutdownRequested;

    SmithyLanguageServer() {
        this(new ServerState());
    }

    SmithyLanguageServer(ServerState state) {
        this.state = state;
    }

    ServerState getState() {
        return state;
    }

    Severity getMinimumSeverity() {
        return this.serverOptions.getMinimumSeverity();
    }

    @Override
    public void connect(LanguageClient client) {
        LOGGER.finest("Connect");
        this.client = new SmithyLanguageClient(client);
        String message = "smithy-language-server";
        try {
            Properties props = new Properties();
            props.load(Objects.requireNonNull(getClass().getClassLoader().getResourceAsStream("version.properties")));
            this.version = props.getProperty("version");
            message += " version " + version;
        } catch (IOException e) {
            this.client.error("Failed to load smithy-language-server version: " + e);
        }
        this.client.info(message + " started.");
    }

    @Override
    public CompletableFuture<InitializeResult> initialize(InitializeParams params) {
        LOGGER.finest("Initialize");

        Optional.ofNullable(params.getProcessId())
                .flatMap(ProcessHandle::of)
                .ifPresent(processHandle -> processHandle.onExit().thenRun(this::exit));

        this.serverOptions = ServerOptions.fromInitializeParams(params, client);
        // TODO: Replace with a Gson Type Adapter if more config options are added beyond `logToFile`.

        if (params.getWorkspaceFolders() != null && !params.getWorkspaceFolders().isEmpty()) {
            Either<String, Integer> workDoneProgressToken = params.getWorkDoneToken();
            if (workDoneProgressToken != null) {
                WorkDoneProgressBegin notification = new WorkDoneProgressBegin();
                notification.setTitle("Initializing");
                client.notifyProgress(new ProgressParams(workDoneProgressToken, Either.forLeft(notification)));
            }

            for (WorkspaceFolder workspaceFolder : params.getWorkspaceFolders()) {
                reportProjectLoadErrors(state.loadWorkspace(workspaceFolder));
            }

            if (workDoneProgressToken != null) {
                WorkDoneProgressEnd notification = new WorkDoneProgressEnd();
                client.notifyProgress(new ProgressParams(workDoneProgressToken, Either.forLeft(notification)));
            }
        }

        this.clientCapabilities = params.getCapabilities();

        // We register for this capability dynamically otherwise
        if (!isDynamicSyncRegistrationSupported()) {
            CAPABILITIES.setTextDocumentSync(TextDocumentSyncKind.Incremental);
        }

        LOGGER.finest("Done initialize");
        return completedFuture(new InitializeResult(CAPABILITIES, new ServerInfo("smithy-language-server", version)));
    }

    private void reportProjectLoadErrors(List<Exception> errors) {
        if (!errors.isEmpty()) {
            StringBuilder errorMessage = new StringBuilder("Failed to load Smithy projects").append(":");
            for (Exception error : errors) {
                errorMessage.append(System.lineSeparator());
                errorMessage.append('\t');
                errorMessage.append(error.getMessage());
            }
            client.error(errorMessage.toString());
        }
    }

    private CompletableFuture<Void> registerSmithyFileWatchers() {
        List<Registration> registrations = FileWatcherRegistrations.getSmithyFileWatcherRegistrations(
                state.getAllProjects());
        return client.registerCapability(new RegistrationParams(registrations));
    }

    private CompletableFuture<Void> unregisterSmithyFileWatchers() {
        List<Unregistration> unregistrations = FileWatcherRegistrations.getSmithyFileWatcherUnregistrations();
        return client.unregisterCapability(new UnregistrationParams(unregistrations));
    }

    private CompletableFuture<Void> registerWorkspaceBuildFileWatchers() {
        var registrations = FileWatcherRegistrations.getBuildFileWatcherRegistrations(state.workspacePaths());
        return client.registerCapability(new RegistrationParams(registrations));
    }

    private CompletableFuture<Void> unregisterWorkspaceBuildFileWatchers() {
        var unregistrations = FileWatcherRegistrations.getBuildFileWatcherUnregistrations();
        return client.unregisterCapability(new UnregistrationParams(unregistrations));
    }

    @Override
    public void initialized(InitializedParams params) {
        // We have to do this in `initialized` because we can't send dynamic registrations in `initialize`.
        if (isDynamicSyncRegistrationSupported()) {
            registerDocumentSynchronization();
        }

        registerWorkspaceBuildFileWatchers();
        registerSmithyFileWatchers();
    }

    private boolean isDynamicSyncRegistrationSupported() {
        return Optional.ofNullable(clientCapabilities)
                .map(ClientCapabilities::getTextDocument)
                .map(TextDocumentClientCapabilities::getSynchronization)
                .map(DynamicRegistrationCapabilities::getDynamicRegistration)
                .orElse(false);
    }

    private void registerDocumentSynchronization() {
        List<DocumentFilter> buildDocumentSelector = List.of(
                new DocumentFilter("json", "file",
                        Either.forLeft("**/{smithy-build,.smithy-project}.json")));

        var openCloseBuildOpts = new TextDocumentRegistrationOptions(buildDocumentSelector);
        var changeBuildOpts = new TextDocumentChangeRegistrationOptions(TextDocumentSyncKind.Incremental);
        changeBuildOpts.setDocumentSelector(buildDocumentSelector);
        var saveBuildOpts = new TextDocumentSaveRegistrationOptions();
        saveBuildOpts.setDocumentSelector(buildDocumentSelector);
        saveBuildOpts.setIncludeText(true);

        client.registerCapability(new RegistrationParams(List.of(
                new Registration("SyncSmithyBuildFiles/Open", "textDocument/didOpen", openCloseBuildOpts),
                new Registration("SyncSmithyBuildFiles/Close", "textDocument/didClose", openCloseBuildOpts),
                new Registration("SyncSmithyBuildFiles/Change", "textDocument/didChange", changeBuildOpts),
                new Registration("SyncSmithyBuildFiles/Save", "textDocument/didSave", saveBuildOpts))));

        DocumentFilter smithyFilter = new DocumentFilter();
        smithyFilter.setLanguage("smithy");
        smithyFilter.setScheme("file");

        DocumentFilter smithyJarFilter = new DocumentFilter();
        smithyJarFilter.setLanguage("smithy");
        smithyJarFilter.setScheme("smithyjar");

        List<DocumentFilter> smithyDocumentSelector = List.of(smithyFilter);

        var openCloseSmithyOpts = new TextDocumentRegistrationOptions(List.of(smithyFilter, smithyJarFilter));
        var changeSmithyOpts = new TextDocumentChangeRegistrationOptions(TextDocumentSyncKind.Incremental);
        changeSmithyOpts.setDocumentSelector(smithyDocumentSelector);
        var saveSmithyOpts = new TextDocumentSaveRegistrationOptions();
        saveSmithyOpts.setDocumentSelector(smithyDocumentSelector);
        saveSmithyOpts.setIncludeText(true);

        client.registerCapability(new RegistrationParams(List.of(
                new Registration("SyncSmithyFiles/Open", "textDocument/didOpen", openCloseSmithyOpts),
                new Registration("SyncSmithyFiles/Close", "textDocument/didClose", openCloseSmithyOpts),
                new Registration("SyncSmithyFiles/Change", "textDocument/didChange", changeSmithyOpts),
                new Registration("SyncSmithyFiles/Save", "textDocument/didSave", saveSmithyOpts))));
    }

    @Override
    public WorkspaceService getWorkspaceService() {
        return this;
    }

    @Override
    public TextDocumentService getTextDocumentService() {
        return this;
    }

    @Override
    public CompletableFuture<Object> shutdown() {
        // TODO: Cancel all in-progress requests
        shutdownRequested = true;
        return completedFuture(new Object());
    }

    boolean isShutdownRequested() {
        return shutdownRequested;
    }

    @Override
    public void exit() {
        // The LSP spec asks for exit code 1 when the client never sent a shutdown request.
        System.exit(shutdownRequested ? 0 : 1);
    }

    @Override
    public void cancelProgress(WorkDoneProgressCancelParams params) {
        // TODO: Right now this stub just avoids a possible runtime error from the default
        //  impl in lsp4j. If we start using work done tokens, we will want to support canceling
        //  them here.
        LOGGER.warning("window/workDoneProgress/cancel not implemented");
    }

    @Override
    public void setTrace(SetTraceParams params) {
        // TODO: Eventually when we set up better logging, maybe there's something to do here.
        //  For now, this stub just avoids a runtime error from the default impl in lsp4j.
        LOGGER.warning("$/setTrace not implemented");
    }

    @Override
    public CompletableFuture<String> jarFileContents(TextDocumentIdentifier textDocumentIdentifier) {
        LOGGER.finest("JarFileContents");

        String uri = textDocumentIdentifier.getUri();
        ProjectAndFile projectAndFile = state.findProjectAndFile(uri);
        if (projectAndFile != null) {
            return completedFuture(projectAndFile.file().document().copyText());
        } else {
            // Technically this can throw if the uri is invalid
            return completedFuture(IoUtils.readUtf8Url(LspAdapter.smithyJarUriToReadableUrl(uri)));
        }
    }

    @Override
    public CompletableFuture<List<? extends Location>> selectorCommand(SelectorParams selectorParams) {
        LOGGER.finest("SelectorCommand");
        Selector selector;
        try {
            selector = Selector.parse(selectorParams.expression());
        } catch (Exception e) {
            LOGGER.info("Invalid selector");
            var error = new ResponseError();
            error.setCode(ResponseErrorCode.RequestFailed);
            error.setMessage("Invalid selector: " + e.getMessage());
            return CompletableFuture.failedFuture(new ResponseErrorException(error));
        }

        List<Location> locations = new ArrayList<>();
        for (Project project : state.getAllProjects()) {
            Optional<Model> model = project.modelResult().getResult();
            if (model.isPresent()) {
                for (Shape shape : selector.select(model.get())) {
                    locations.add(toSelectedLocation(project, shape));
                }
            }
        }
        return completedFuture(locations);
    }

    // The shape's source location is just a point, so use the range of the shape or member name
    // when it's defined in an IDL file of the project.
    private static Location toSelectedLocation(Project project, Shape shape) {
        Location location = LspAdapter.toLocation(shape);
        if (project.getProjectFile(location.getUri()) instanceof IdlFile idl) {
            Document document = idl.document();
            int index = document.indexOfPosition(location.getRange().getStart());
            StatementView.createAt(idl.getParse(), index)
                    .map(view -> switch (view.getStatement()) {
                        case Syntax.Statement.ShapeDef def -> def.shapeName();
                        case Syntax.Statement.MemberDef def -> def.name();
                        case Syntax.Statement.EnumMemberDef def -> def.name();
                        case Syntax.Statement.ElidedMemberDef def -> def.name();
                        default -> null;
                    })
                    // The text can be newer than the model, so the name there may be another shape's.
                    .filter(name -> name.stringValue().equals(
                            shape.getId().getMember().orElse(shape.getId().getName())))
                    .map(document::rangeOfValue)
                    .ifPresent(location::setRange);
        }
        return location;
    }

    @Override
    public CompletableFuture<ServerStatus> serverStatus() {
        List<OpenProject> openProjects = new ArrayList<>();
        for (Project project : state.getAllProjects()) {
            List<String> files = new ArrayList<>();
            for (String path : project.getAllSmithyFilePaths()) {
                files.add(LspAdapter.toUri(path));
            }
            openProjects.add(new OpenProject(
                    LspAdapter.toUri(project.root().toString()),
                    files,
                    project.type() == Project.Type.DETACHED));
        }
        return completedFuture(new ServerStatus(openProjects));
    }

    @Override
    public void didChangeWatchedFiles(DidChangeWatchedFilesParams params) {
        LOGGER.finest("DidChangeWatchedFiles");

        // Smithy files were added or deleted to watched sources/imports (specified by smithy-build.json),
        // the smithy-build.json itself was changed, added, or deleted.
        reportProjectLoadErrors(state.applyFileEvents(params.getChanges()));

        // TODO: Update watchers based on specific changes
        // Note: We don't update build file watchers here - only on workspace changes
        unregisterSmithyFileWatchers().thenRun(this::registerSmithyFileWatchers);

        sendFileDiagnosticsForManagedDocuments();
    }

    @Override
    public void didChangeWorkspaceFolders(DidChangeWorkspaceFoldersParams params) {
        LOGGER.finest("DidChangeWorkspaceFolders");

        for (WorkspaceFolder folder : params.getEvent().getAdded()) {
            reportProjectLoadErrors(state.loadWorkspace(folder));
        }

        for (WorkspaceFolder folder : params.getEvent().getRemoved()) {
            state.removeWorkspace(folder);
        }

        unregisterSmithyFileWatchers().thenRun(this::registerSmithyFileWatchers);
        unregisterWorkspaceBuildFileWatchers().thenRun(this::registerWorkspaceBuildFileWatchers);
        sendFileDiagnosticsForManagedDocuments();
    }

    @Override
    public void didChangeConfiguration(DidChangeConfigurationParams params) {
    }

    @Override
    public void didChange(DidChangeTextDocumentParams params) {
        LOGGER.finest("DidChange");

        if (params.getContentChanges().isEmpty()) {
            LOGGER.info("Received empty DidChange");
            return;
        }

        String uri = params.getTextDocument().getUri();

        state.lifecycleTasks().cancelTask(uri);

        ProjectAndFile projectAndFile = state.findManaged(uri);
        if (projectAndFile == null) {
            client.unknownFileError(uri, "change");
            return;
        }

        Document document = projectAndFile.file().document();
        for (TextDocumentContentChangeEvent contentChangeEvent : params.getContentChanges()) {
            if (contentChangeEvent.getRange() != null) {
                document.applyEdit(contentChangeEvent.getRange(), contentChangeEvent.getText());
            } else {
                document.applyEdit(document.fullRange(), contentChangeEvent.getText());
            }
        }

        projectAndFile.file().reparse();

        Project project = projectAndFile.project();
        switch (projectAndFile.file()) {
            case SmithyFile ignored -> {
                if (this.serverOptions.getOnlyReloadOnSave()) {
                    return;
                }

                // TODO: A consequence of this is that any existing validation events are cleared, which
                //  is kinda annoying.
                // Report any parse/shape/trait loading errors
                // The rebuild waits for the user to stop typing. A later didChange or didSave of the
                // file supersedes it, so it's skipped.
                BooleanSupplier isSuperseded = state.lifecycleTasks().startRebuild(uri);
                CompletableFuture<Void> rebuild = CompletableFuture
                        .runAsync(rebuildTask(projectAndFile,
                                () -> project.updateModelWithoutValidating(uri, isSuperseded)),
                                CompletableFuture.delayedExecutor(DID_CHANGE_REBUILD_DELAY_MILLIS, MILLISECONDS));
                CompletableFuture<Void> future = rebuild.thenRunAsync(() -> {
                    if (!isSuperseded.getAsBoolean()) {
                        publishFileDiagnostics(projectAndFile);
                    }
                });

                state.lifecycleTasks().putTask(uri, future);
                state.lifecycleTasks().putRebuild(uri, CompletableFuture.allOf(rebuild, future));
            }
            // The buffer now has the text on disk, which the project wasn't loaded with, for example
            // because the client reloaded the buffer after the watched-file Changed event's reload
            // read the old text
            case BuildFile buildFile when buildFile.isDocumentNewerThanLoadedText() -> {
                reportProjectLoadErrors(state.tryInitProject(project.root()));
                unregisterSmithyFileWatchers().thenRun(this::registerSmithyFileWatchers);
                sendFileDiagnosticsForManagedDocuments();
            }
            case BuildFile ignored -> {
                CompletableFuture<Void> future = CompletableFuture
                        .runAsync(project::validateConfig)
                        .thenRunAsync(() -> publishFileDiagnostics(projectAndFile));

                state.lifecycleTasks().putTask(uri, future);
            }
        }
    }

    @Override
    public void didOpen(DidOpenTextDocumentParams params) {
        LOGGER.finest("DidOpen");

        String uri = params.getTextDocument().getUri();

        state.lifecycleTasks().cancelTask(uri);

        // A file in a project has the parse, and model or config, of its current text, which is the
        // file on disk if it wasn't open. If it's opened with other text, like unsaved changes or
        // other line endings, it needs to be reparsed, and the model rebuilt or the config validated.
        String text = params.getTextDocument().getText();
        ProjectAndFile current = state.findProjectAndFile(uri);
        boolean textChanged = current != null
                && !current.file().document().copyText().equals(text);

        ProjectAndFile projectAndFile = state.open(uri, text);

        if (state.shouldRetryDependencyResolution(projectAndFile.project())) {
            // The reload has the opened file's text
            reportProjectLoadErrors(state.retryDependencyResolution(projectAndFile.project()));
            sendFileDiagnosticsForManagedDocuments();
            return;
        }

        if (textChanged) {
            projectAndFile.file().reparse();
            if (projectAndFile.file() instanceof BuildFile) {
                CompletableFuture<Void> future = CompletableFuture
                        .runAsync(projectAndFile.project()::validateConfig)
                        .thenRunAsync(() -> publishFileDiagnostics(projectAndFile));
                state.lifecycleTasks().putTask(uri, future);
                return;
            }
            if (!this.serverOptions.getOnlyReloadOnSave()) {
                Project project = projectAndFile.project();
                BooleanSupplier isSuperseded = state.lifecycleTasks().startRebuild(uri);
                CompletableFuture<Void> future = rebuildProject(projectAndFile,
                        () -> project.updateAndValidateModel(uri, isSuperseded))
                        .thenRunAsync(() -> publishFileDiagnostics(projectAndFile));
                state.lifecycleTasks().putTask(uri, future);
                return;
            }
        }

        // A pending rebuild of another file in the project took its list of open files before this
        // one was opened, so it won't send this file's diagnostics if it changes them
        List<CompletableFuture<Void>> pendingRebuilds = new ArrayList<>();
        state.lifecycleTasks().rebuilds().forEach((rebuildUri, rebuild) -> {
            ProjectAndFile rebuilt = state.findProjectAndFile(rebuildUri);
            if (rebuilt != null && rebuilt.project() == projectAndFile.project()) {
                pendingRebuilds.add(rebuild);
            }
        });
        CompletableFuture<Void> future = CompletableFuture
                .allOf(pendingRebuilds.toArray(CompletableFuture[]::new))
                .handle((unused, e) -> null)
                .thenRunAsync(() -> publishFileDiagnostics(projectAndFile));
        state.lifecycleTasks().putTask(uri, future);
    }

    @Override
    public void didClose(DidCloseTextDocumentParams params) {
        LOGGER.finest("DidClose");

        String uri = params.getTextDocument().getUri();
        ProjectAndFile reverted = state.close(uri);
        if (reverted != null) {
            // The model has the discarded changes, and if they failed to load, every update would
            // load them again and fail
            state.lifecycleTasks().cancelTask(uri);
            Project project = reverted.project();
            if (reverted.file() instanceof BuildFile) {
                state.lifecycleTasks().putTask(uri, CompletableFuture.runAsync(project::validateConfig));
                return;
            }
            BooleanSupplier isSuperseded = state.lifecycleTasks().startRebuild(uri);
            state.lifecycleTasks().putTask(uri, rebuildProject(reverted,
                    () -> project.updateAndValidateModel(uri, isSuperseded)));
        }
    }

    @Override
    public void didSave(DidSaveTextDocumentParams params) {
        LOGGER.finest("DidSave");

        String uri = params.getTextDocument().getUri();
        state.lifecycleTasks().cancelTask(uri);

        ProjectAndFile projectAndFile = state.findManaged(uri);
        if (projectAndFile == null) {
            client.unknownFileError(uri, "save");
            return;
        }

        if (params.getText() != null) {
            projectAndFile.file().document().applyEdit(null, params.getText());
        }

        Project project = projectAndFile.project();
        if (projectAndFile.file() instanceof BuildFile) {
            var root = project.root();
            // An unresolved project's root is its build file. If the build file's directory is
            // already a project root, for example of a project whose load failed, reload that project.
            if (project.type() == Project.Type.UNRESOLVED
                    && state.findProjectByRoot(root.getParent().toString()) != null) {
                root = root.getParent();
            }
            reportProjectLoadErrors(state.tryInitProject(root));
            unregisterSmithyFileWatchers().thenRun(this::registerSmithyFileWatchers);
            sendFileDiagnosticsForManagedDocuments();
        } else if (state.shouldRetryDependencyResolution(project)) {
            reportProjectLoadErrors(state.retryDependencyResolution(project));
            sendFileDiagnosticsForManagedDocuments();
        } else {
            BooleanSupplier isSuperseded = state.lifecycleTasks().startRebuild(uri);
            CompletableFuture<Void> future = rebuildProject(projectAndFile,
                    () -> project.updateAndValidateModel(uri, isSuperseded))
                    .thenRunAsync(() -> publishFileDiagnostics(projectAndFile));
            state.lifecycleTasks().putTask(uri, future);
        }
    }

    @Override
    public CompletableFuture<Either<List<CompletionItem>, CompletionList>> completion(CompletionParams params) {
        LOGGER.finest("Completion");

        String uri = params.getTextDocument().getUri();
        ProjectAndFile projectAndFile = state.findProjectAndFile(uri);
        if (projectAndFile == null) {
            client.unknownFileError(uri, "completion");
            return completedFuture(Either.forLeft(Collections.emptyList()));
        }

        Project project = projectAndFile.project();
        return switch (projectAndFile.file()) {
            case IdlFile idlFile -> {
                var handler = new CompletionHandler(project, idlFile);
                yield computeAsync((cc) -> Either.forLeft(handler.handle(params, cc)));
            }
            case BuildFile buildFile -> {
                var handler = new BuildCompletionHandler(project, buildFile);
                yield supplyAsync(() -> Either.forLeft(handler.handle(params)));
            }
            default -> completedFuture(Either.forLeft(List.of()));
        };
    }

    @Override
    public CompletableFuture<CompletionItem> resolveCompletionItem(CompletionItem unresolved) {
        LOGGER.finest("ResolveCompletion");
        // TODO: Use this to add the import when a completion item is selected, if its expensive
        return completedFuture(unresolved);
    }

    // A client that registers document sync dynamically may request a file before it sends
    // didOpen, so a Smithy file that isn't tracked is read from disk.
    private ProjectFile findFileOrReadFromDisk(String uri) {
        ProjectAndFile projectAndFile = state.findProjectAndFile(uri);
        if (projectAndFile != null) {
            return projectAndFile.file();
        }

        if (!uri.startsWith("file:")) {
            return null;
        }
        String path = LspAdapter.toPath(uri);
        if (!path.endsWith(".smithy")) {
            return null;
        }
        try {
            return SmithyFile.create(path, Document.of(IoUtils.readUtf8File(path)));
        } catch (UncheckedIOException e) {
            return null;
        }
    }

    @Override
    public CompletableFuture<List<Either<SymbolInformation, DocumentSymbol>>>
    documentSymbol(DocumentSymbolParams params) {
        LOGGER.finest("DocumentSymbol");

        String uri = params.getTextDocument().getUri();
        ProjectFile file = findFileOrReadFromDisk(uri);
        if (file == null) {
            client.unknownFileError(uri, "document symbol");
            return completedFuture(Collections.emptyList());
        }

        if (!(file instanceof IdlFile idlFile)) {
            return completedFuture(List.of());
        }

        List<Syntax.Statement> statements = idlFile.getParse().statements();
        var handler = new DocumentSymbolHandler(idlFile.document(), statements);
        return CompletableFuture.supplyAsync(handler::handle);
    }

    @Override
    public CompletableFuture<List<FoldingRange>> foldingRange(FoldingRangeRequestParams params) {
        LOGGER.finest("FoldingRange");

        String uri = params.getTextDocument().getUri();
        ProjectFile file = findFileOrReadFromDisk(uri);
        if (file == null) {
            client.unknownFileError(uri, "folding range");
            return completedFuture(Collections.emptyList());
        }

        if (!(file instanceof IdlFile idlFile)) {
            return completedFuture(List.of());
        }

        List<Syntax.Statement> statements = idlFile.getParse().statements();
        var handler = new FoldingRangeHandler(idlFile.document(), idlFile.getParse().imports(), statements);
        return CompletableFuture.supplyAsync(handler::handle);
    }

    @Override
    public CompletableFuture<List<InlayHint>> inlayHint(InlayHintParams params) {
        LOGGER.finest("InlayHint");

        String uri = params.getTextDocument().getUri();
        ProjectFile file = findFileOrReadFromDisk(uri);
        if (file == null) {
            client.unknownFileError(uri, "inlay hint");
            return completedFuture(Collections.emptyList());
        }

        if (!(file instanceof IdlFile idlFile)) {
            return completedFuture(List.of());
        }

        List<Syntax.Statement> statements = idlFile.getParse().statements();
        var handler = new InlayHintHandler(idlFile.document(), statements, params.getRange());
        return CompletableFuture.supplyAsync(handler::handle);
    }

    @Override
    public CompletableFuture<Either<List<? extends Location>, List<? extends LocationLink>>>
    definition(DefinitionParams params) {
        LOGGER.finest("Definition");

        String uri = params.getTextDocument().getUri();
        ProjectAndFile projectAndFile = state.findProjectAndFile(uri);
        if (projectAndFile == null) {
            client.unknownFileError(uri, "definition");
            return completedFuture(null);
        }

        if (!(projectAndFile.file() instanceof IdlFile smithyFile)) {
            return completedFuture(null);
        }

        Project project = projectAndFile.project();
        var handler = new DefinitionHandler(project, smithyFile);
        return CompletableFuture.supplyAsync(() -> Either.forLeft(handler.handle(params)));
    }

    @Override
    public CompletableFuture<Either<List<? extends Location>, List<? extends LocationLink>>>
    declaration(DeclarationParams params) {
        // Smithy shapes have no declaration separate from their definition.
        return definition(new DefinitionParams(params.getTextDocument(), params.getPosition()));
    }

    @Override
    public CompletableFuture<Hover> hover(HoverParams params) {
        LOGGER.finest("Hover");

        String uri = params.getTextDocument().getUri();
        ProjectAndFile projectAndFile = state.findProjectAndFile(uri);
        if (projectAndFile == null) {
            client.unknownFileError(uri, "hover");
            return completedFuture(null);
        }

        return switch (projectAndFile.file()) {
            case IdlFile idlFile -> {
                Project project = projectAndFile.project();

                var handler = new HoverHandler(project, idlFile);
                yield CompletableFuture.supplyAsync(() -> handler.handle(params));
            }
            case BuildFile buildFile -> {
                var handler = new BuildHoverHandler(buildFile);
                yield CompletableFuture.supplyAsync(() -> handler.handle(params));
            }
            default -> completedFuture(null);
        };
    }

    @Override
    public CompletableFuture<List<Either<Command, CodeAction>>> codeAction(CodeActionParams params) {
        ProjectAndFile projectAndFile = state.findProjectAndFile(params.getTextDocument().getUri());
        ProjectFile file = projectAndFile == null ? null : projectAndFile.file();
        List<Either<Command, CodeAction>> versionCodeActions = new ArrayList<>();
        for (CodeAction codeAction : SmithyCodeActions.versionCodeActions(params, file)) {
            versionCodeActions.add(Either.forRight(codeAction));
        }
        return completedFuture(versionCodeActions);
    }

    @Override
    public CompletableFuture<List<? extends TextEdit>> formatting(DocumentFormattingParams params) {
        LOGGER.finest("Formatting");

        String uri = params.getTextDocument().getUri();
        ProjectAndFile projectAndFile = state.findProjectAndFile(uri);
        if (projectAndFile == null) {
            client.unknownFileError(uri, "format");
            return completedFuture(null);
        }

        if (!(projectAndFile.file() instanceof SmithyFile smithyFile)) {
            return completedFuture(null);
        }

        Document document = smithyFile.document();

        IdlTokenizer tokenizer = IdlTokenizer.create(uri, document.borrowText());
        TokenTree tokenTree = TokenTree.of(tokenizer);
        String formatted = Formatter.format(tokenTree);
        Range range = document.fullRange();
        TextEdit edit = new TextEdit(range, formatted);
        return completedFuture(Collections.singletonList(edit));
    }

    @Override
    public CompletableFuture<List<? extends Location>> references(ReferenceParams params) {
        LOGGER.finest("References");
        String uri = params.getTextDocument().getUri();
        ProjectAndFile projectAndFile = state.findProjectAndFile(uri);
        if (projectAndFile == null) {
            client.unknownFileError(uri, "references");
            return completedFuture(null);
        }

        if (!(projectAndFile.file() instanceof IdlFile idlFile)) {
            return completedFuture(null);
        }

        var handler = new ReferencesHandler(projectAndFile.project(), idlFile);
        return supplyAsync(() -> handler.handle(params));
    }

    @Override
    public CompletableFuture<WorkspaceEdit> rename(RenameParams params) {
        LOGGER.finest("Rename");
        String uri = params.getTextDocument().getUri();
        ProjectAndFile projectAndFile = state.findProjectAndFile(uri);
        if (projectAndFile == null) {
            client.unknownFileError(uri, "rename");
            return completedFuture(null);
        }

        if (!(projectAndFile.file() instanceof IdlFile idlFile)) {
            return completedFuture(null);
        }

        var handler = new RenameHandler(projectAndFile.project(), idlFile);
        return supplyAsync(() -> handler.handle(params));
    }

    @Override
    public CompletableFuture<Either3<Range, PrepareRenameResult, PrepareRenameDefaultBehavior>>
    prepareRename(PrepareRenameParams params) {
        LOGGER.finest("PrepareRename");
        String uri = params.getTextDocument().getUri();
        ProjectAndFile projectAndFile = state.findProjectAndFile(uri);
        if (projectAndFile == null) {
            client.unknownFileError(uri, "prepareRename");
            return completedFuture(null);
        }

        if (!(projectAndFile.file() instanceof IdlFile idlFile)) {
            return completedFuture(null);
        }

        var handler = new RenameHandler(projectAndFile.project(), idlFile);
        return supplyAsync(() -> Either3.forFirst(handler.prepare(params)));
    }

    private void sendFileDiagnosticsForManagedDocuments() {
        for (ProjectAndFile managed : state.getAllManaged()) {
            state.lifecycleTasks().putOrComposeTask(managed.uri(), sendFileDiagnostics(managed));
        }
    }

    // Runs update, which rebuilds the project of a Smithy file, then sends the diagnostics of the other
    // open files in the project whose diagnostics a load failure changed. They're sent in the same
    // stage as update, not a later one, since a later didChange of the file cancels the stages that
    // haven't run yet, and the next rebuild won't report those files again.
    private CompletableFuture<Void> rebuildProject(ProjectAndFile projectAndFile, Supplier<Set<String>> update) {
        CompletableFuture<Void> rebuild = CompletableFuture.runAsync(rebuildTask(projectAndFile, update));
        state.lifecycleTasks().putRebuild(projectAndFile.uri(), rebuild);
        return rebuild;
    }

    private Runnable rebuildTask(ProjectAndFile projectAndFile, Supplier<Set<String>> update) {
        // The managed files are only read on this thread
        List<ProjectAndFile> otherManaged = new ArrayList<>();
        for (ProjectAndFile managed : state.getAllManaged()) {
            if (managed != null
                    && managed.project() == projectAndFile.project()
                    && !managed.uri().equals(projectAndFile.uri())) {
                otherManaged.add(managed);
            }
        }
        // A rebuild that's already running when the project is reloaded isn't skipped, so it mustn't
        // send the old project's diagnostics after the reload's. A later rebuild of the file doesn't
        // skip them, since it may not send them again.
        BooleanSupplier isReloaded = state.lifecycleTasks().reloadCheck(projectAndFile.project().root().toString());
        return () -> {
            Set<String> changedPaths = update.get();
            for (ProjectAndFile managed : otherManaged) {
                if (changedPaths.contains(managed.file().path()) && !isReloaded.getAsBoolean()) {
                    publishFileDiagnostics(managed);
                }
            }
        };
    }

    private CompletableFuture<Void> sendFileDiagnostics(ProjectAndFile projectAndFile) {
        return CompletableFuture.runAsync(() -> publishFileDiagnostics(projectAndFile));
    }

    private void publishFileDiagnostics(ProjectAndFile projectAndFile) {
        List<Diagnostic> diagnostics = SmithyDiagnostics.getFileDiagnostics(
                projectAndFile, this.serverOptions.getMinimumSeverity());
        var publishDiagnosticsParams = new PublishDiagnosticsParams(projectAndFile.uri(), diagnostics);
        client.publishDiagnostics(publishDiagnosticsParams);
    }
}

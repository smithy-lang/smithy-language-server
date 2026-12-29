package software.amazon.smithy.lsp;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.endsWith;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasKey;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.instanceOf;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;
import static org.hamcrest.Matchers.sameInstance;
import static org.hamcrest.Matchers.startsWith;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static software.amazon.smithy.lsp.LspMatchers.diagnosticWithMessage;
import static software.amazon.smithy.lsp.LspMatchers.hasLabel;
import static software.amazon.smithy.lsp.LspMatchers.hasText;
import static software.amazon.smithy.lsp.LspMatchers.makesEditedDocument;
import static software.amazon.smithy.lsp.SmithyMatchers.eventWithMessage;
import static software.amazon.smithy.lsp.SmithyMatchers.hasShapeWithId;
import static software.amazon.smithy.lsp.SmithyMatchers.hasValue;
import static software.amazon.smithy.lsp.UtilMatchers.anOptionalOf;
import static software.amazon.smithy.lsp.document.DocumentTest.safeString;

import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.jar.JarOutputStream;
import java.util.zip.ZipEntry;
import org.eclipse.lsp4j.CompletionItem;
import org.eclipse.lsp4j.CompletionParams;
import org.eclipse.lsp4j.DeclarationParams;
import org.eclipse.lsp4j.Diagnostic;
import org.eclipse.lsp4j.DidChangeTextDocumentParams;
import org.eclipse.lsp4j.DidChangeWatchedFilesRegistrationOptions;
import org.eclipse.lsp4j.DidOpenTextDocumentParams;
import org.eclipse.lsp4j.DidSaveTextDocumentParams;
import org.eclipse.lsp4j.DocumentFormattingParams;
import org.eclipse.lsp4j.DocumentSymbolParams;
import org.eclipse.lsp4j.FileChangeType;
import org.eclipse.lsp4j.FileSystemWatcher;
import org.eclipse.lsp4j.FoldingRangeRequestParams;
import org.eclipse.lsp4j.FormattingOptions;
import org.eclipse.lsp4j.Hover;
import org.eclipse.lsp4j.InitializeParams;
import org.eclipse.lsp4j.InitializeResult;
import org.eclipse.lsp4j.InitializedParams;
import org.eclipse.lsp4j.InlayHintParams;
import org.eclipse.lsp4j.Location;
import org.eclipse.lsp4j.MessageParams;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.PublishDiagnosticsParams;
import org.eclipse.lsp4j.Range;
import org.eclipse.lsp4j.Registration;
import org.eclipse.lsp4j.RegistrationParams;
import org.eclipse.lsp4j.TextDocumentIdentifier;
import org.eclipse.lsp4j.TextEdit;
import org.eclipse.lsp4j.Unregistration;
import org.eclipse.lsp4j.UnregistrationParams;
import org.eclipse.lsp4j.WatchKind;
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseError;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseErrorCode;
import org.eclipse.lsp4j.services.LanguageClient;
import org.junit.jupiter.api.Test;
import software.amazon.smithy.build.model.MavenConfig;
import software.amazon.smithy.build.model.MavenRepository;
import software.amazon.smithy.build.model.SmithyBuildConfig;
import software.amazon.smithy.lsp.diagnostics.SmithyDiagnostics;
import software.amazon.smithy.lsp.document.Document;
import software.amazon.smithy.lsp.ext.SelectorParams;
import software.amazon.smithy.lsp.project.Project;
import software.amazon.smithy.lsp.project.ProjectAndFile;
import software.amazon.smithy.lsp.protocol.LspAdapter;
import software.amazon.smithy.lsp.protocol.RangeBuilder;
import software.amazon.smithy.model.node.ArrayNode;
import software.amazon.smithy.model.node.Node;
import software.amazon.smithy.model.shapes.Shape;
import software.amazon.smithy.model.shapes.ShapeId;
import software.amazon.smithy.model.traits.LengthTrait;
import software.amazon.smithy.model.validation.Severity;

public class SmithyLanguageServerTest {
    @Test
    public void initializeReturnsServerInfo() throws Exception {
        SmithyLanguageServer server = new SmithyLanguageServer();
        server.connect(new StubClient());
        InitializeResult result = server.initialize(RequestBuilders.initialize().build()).get();

        assertThat(result.getServerInfo().getName(), equalTo("smithy-language-server"));
        assertThat(result.getServerInfo().getVersion(), equalTo(Files.readString(Path.of("VERSION")).trim()));
    }

    @Test
    public void runsSelector() throws Exception {
        String model = safeString("""
                $version: "2"
                namespace com.foo

                string Foo
                """);
        TestWorkspace workspace = TestWorkspace.singleModel(model);
        SmithyLanguageServer server = initFromWorkspace(workspace);

        SelectorParams params = new SelectorParams("string");
        List<? extends Location> locations = server.selectorCommand(params).get();

        assertThat(locations, not(empty()));
    }

    @Test
    public void selectorRespondsWithErrorForInvalidExpression() {
        String model = safeString("""
                $version: "2"
                namespace com.foo
                operation GetCity {}
                """);
        TestWorkspace workspace = TestWorkspace.singleModel(model);
        SmithyLanguageServer server = initFromWorkspace(workspace);

        SelectorParams params = new SelectorParams("operaton");
        ExecutionException e = assertThrows(ExecutionException.class, () -> server.selectorCommand(params).get());

        assertThat(e.getCause(), instanceOf(ResponseErrorException.class));
        ResponseError error = ((ResponseErrorException) e.getCause()).getResponseError();
        assertThat(error.getCode(), equalTo(ResponseErrorCode.RequestFailed.getValue()));
        assertThat(error.getMessage(), allOf(
                startsWith("Invalid selector: "),
                containsString("Unknown shape type: operaton")));
    }

    @Test
    public void selectorReturnsRangesOfShapeAndMemberNames() throws Exception {
        String model = safeString("""
                $version: "2"
                namespace com.foo

                @readonly
                operation GetCity {
                    input: GetCityInput
                }

                structure GetCityInput {
                    cityId: String
                }
                """);
        TestWorkspace workspace = TestWorkspace.singleModel(model);
        SmithyLanguageServer server = initFromWorkspace(workspace);

        SelectorParams params = new SelectorParams("[id|namespace = 'com.foo']");
        List<? extends Location> locations = server.selectorCommand(params).get();

        assertThat(locations.stream().map(Location::getRange).toList(), containsInAnyOrder(
                new Range(new Position(4, 10), new Position(4, 17)),
                new Range(new Position(8, 10), new Position(8, 22)),
                new Range(new Position(9, 4), new Position(9, 10))));
    }

    @Test
    public void selectorDoesNotReturnOtherNamesWhenModelIsOutOfDate() throws Exception {
        String model = safeString("""
                $version: "2"
                namespace com.foo

                structure A {}
                """);
        TestWorkspace workspace = TestWorkspace.singleModel(model);
        SmithyLanguageServer server = new SmithyLanguageServer();
        server.connect(new StubClient());
        JsonObject opts = new JsonObject();
        opts.add("onlyReloadOnSave", new JsonPrimitive(true));
        server.initialize(RequestBuilders.initialize()
                .workspaceFolder(workspace.getRoot().toUri().toString(), workspace.getName())
                .initializationOptions(opts)
                .build())
                .get();
        String uri = workspace.getUri("main.smithy");
        server.didOpen(RequestBuilders.didOpen()
                .uri(uri)
                .text(model)
                .build());
        server.didChange(RequestBuilders.didChange()
                .uri(uri)
                .range(new Range(new Position(3, 0), new Position(3, 0)))
                .text(safeString("structure Z {}\n"))
                .build());

        SelectorParams params = new SelectorParams("[id|namespace = 'com.foo']");
        List<? extends Location> locations = server.selectorCommand(params).get();

        assertThat(locations, hasSize(1));
        assertThat(locations.get(0).getRange(), not(equalTo(new Range(new Position(3, 10), new Position(3, 11)))));
    }

    @Test
    public void formatting() throws Exception {
        String model = safeString("""
                $version: "2"
                namespace com.foo

                structure Foo{
                bar:    Baz}

                @tags(
                ["a",
                    "b"])
                string Baz
                """);
        TestWorkspace workspace = TestWorkspace.singleModel(model);
        SmithyLanguageServer server = initFromWorkspace(workspace);

        String uri = workspace.getUri("main.smithy");

        server.didOpen(RequestBuilders.didOpen()
                .uri(uri)
                .text(model)
                .build());

        TextDocumentIdentifier id = new TextDocumentIdentifier(uri);
        DocumentFormattingParams params = new DocumentFormattingParams(id, new FormattingOptions());
        List<? extends TextEdit> edits = server.formatting(params).get();

        Document document = server.getState().getManagedDocument(uri);
        assertThat(edits, containsInAnyOrder(makesEditedDocument(document, safeString("""
                $version: "2"

                namespace com.foo

                structure Foo {
                    bar: Baz
                }

                @tags(["a", "b"])
                string Baz
                """))));
    }

    @Test
    public void didChange() throws Exception {
        String model = safeString("""
                $version: "2"

                namespace com.foo

                structure GetFooInput {
                }

                operation GetFoo {
                }
                """);
        TestWorkspace workspace = TestWorkspace.singleModel(model);
        SmithyLanguageServer server = initFromWorkspace(workspace);

        String uri = workspace.getUri("main.smithy");

        DidOpenTextDocumentParams openParams = new RequestBuilders.DidOpen()
                .uri(uri)
                .text(model)
                .build();
        server.didOpen(openParams);

        RangeBuilder rangeBuilder = new RangeBuilder()
                .startLine(7)
                .startCharacter(18)
                .endLine(7)
                .endCharacter(18);
        RequestBuilders.DidChange changeBuilder = new RequestBuilders.DidChange().uri(uri);

        // Add new line and leading spaces
        server.didChange(changeBuilder.range(rangeBuilder.build()).text(safeString("\n    ")).build());
        // add 'input: G'
        server.didChange(changeBuilder.range(rangeBuilder.shiftNewLine().shiftRight(4).build()).text("i").build());
        server.didChange(changeBuilder.range(rangeBuilder.shiftRight().build()).text("n").build());
        server.didChange(changeBuilder.range(rangeBuilder.shiftRight().build()).text("p").build());
        server.didChange(changeBuilder.range(rangeBuilder.shiftRight().build()).text("u").build());
        server.didChange(changeBuilder.range(rangeBuilder.shiftRight().build()).text("t").build());
        server.didChange(changeBuilder.range(rangeBuilder.shiftRight().build()).text(":").build());
        server.didChange(changeBuilder.range(rangeBuilder.shiftRight().build()).text(" ").build());
        server.didChange(changeBuilder.range(rangeBuilder.shiftRight().build()).text("G").build());

        server.getState().lifecycleTasks().waitForAllTasks();

        // mostly so you can see what it looks like
        assertThat(server.getState().getManagedDocument(uri).copyText(), equalTo(safeString("""
                $version: "2"

                namespace com.foo

                structure GetFooInput {
                }

                operation GetFoo {
                    input: G
                }
                """)));

        // input: G
        CompletionParams completionParams = new RequestBuilders.PositionRequest()
                .uri(uri)
                .position(rangeBuilder.shiftRight().build().getStart())
                .buildCompletion();
        List<CompletionItem> completions = server.completion(completionParams).get().getLeft();

        assertThat(completions, hasItem(hasLabel("GetFooInput")));
    }

    @Test
    public void didChangeReloadsModel() throws Exception {
        String model = safeString("""
                $version: "2"
                namespace com.foo

                operation Foo {}
                """);
        TestWorkspace workspace = TestWorkspace.singleModel(model);
        SmithyLanguageServer server = initFromWorkspace(workspace);

        String uri = workspace.getUri("main.smithy");

        DidOpenTextDocumentParams openParams = new RequestBuilders.DidOpen()
                .uri(uri)
                .text(model)
                .build();
        server.didOpen(openParams);
        assertThat(server.getState().findProjectAndFile(uri).project().modelResult().getValidationEvents(), empty());

        DidChangeTextDocumentParams didChangeParams = new RequestBuilders.DidChange()
                .uri(uri)
                .text("@http(method:\"\", uri: \"\")\n")
                .range(LspAdapter.point(3, 0))
                .build();
        server.didChange(didChangeParams);

        server.getState().lifecycleTasks().getTask(uri).get();

        assertThat(server.getState().findProjectAndFile(uri).project().modelResult().getValidationEvents(),
                containsInAnyOrder(eventWithMessage(containsString("Error creating trait"))));

        DidSaveTextDocumentParams didSaveParams = new RequestBuilders.DidSave().uri(uri).build();
        server.didSave(didSaveParams);

        assertThat(server.getState().findProjectAndFile(uri).project().modelResult().getValidationEvents(),
                containsInAnyOrder(eventWithMessage(containsString("Error creating trait"))));
    }

    @Test
    public void diagnosticsOnMemberTarget() {
        String model = safeString("""
                $version: "2"
                namespace com.foo

                structure Foo {
                    bar: Bar
                }
                """);
        TestWorkspace workspace = TestWorkspace.singleModel(model);
        SmithyLanguageServer server = initFromWorkspace(workspace);
        String uri = workspace.getUri("main.smithy");

        List<Diagnostic> diagnostics = SmithyDiagnostics.getFileDiagnostics(
                server.getState().findProjectAndFile(uri), server.getMinimumSeverity());

        assertThat(diagnostics, hasSize(1));
        Diagnostic diagnostic = diagnostics.get(0);
        assertThat(diagnostic.getMessage().getLeft(), startsWith("Target.UnresolvedShape"));

        Document document = server.getState().findProjectAndFile(uri).file().document();
        assertThat(diagnostic.getRange(), hasText(document, equalTo("Bar")));
    }

    @Test
    public void sendsDiagnosticsWhenLoadingTheModelThrows() throws Exception {
        String model = safeString("""
                $version: "2.1"
                namespace com.foo

                structure Foo {
                    data: Blob = #hex "ab"
                }
                """);
        TestWorkspace workspace = TestWorkspace.singleModel(model);
        StubClient client = new StubClient();
        SmithyLanguageServer server = initFromWorkspace(workspace, client);
        String uri = workspace.getUri("main.smithy");
        server.didOpen(new RequestBuilders.DidOpen()
                .uri(uri)
                .text(model)
                .build());

        // smithy-model throws on an odd number of hex digits
        server.didChange(new RequestBuilders.DidChange()
                .uri(uri)
                .range(new RangeBuilder().startLine(4).startCharacter(24).endLine(4).endCharacter(24).build())
                .text("c")
                .build());
        server.getState().lifecycleTasks().waitForAllTasks();

        assertThat(lastDiagnostics(client, uri), hasItem(diagnosticWithMessage(
                containsString("Failed to load model, so changes to this file aren't loaded: Odd number of hex"))));

        server.didChange(new RequestBuilders.DidChange()
                .uri(uri)
                .range(new RangeBuilder().startLine(4).startCharacter(24).endLine(4).endCharacter(25).build())
                .text("")
                .build());
        server.getState().lifecycleTasks().waitForAllTasks();

        assertThat(lastDiagnostics(client, uri),
                not(hasItem(diagnosticWithMessage(containsString("Failed to load model")))));
    }

    @Test
    public void diagnosticsOfOtherOpenFilesAreSentWhenTheModelLoadsAgain() throws Exception {
        String modelA = safeString("""
                $version: "2.1"
                namespace com.foo

                structure Foo {
                    data: Blob = #hex "ab"
                }
                """);
        String modelB = safeString("""
                $version: "2.1"
                namespace com.foo

                @unknown
                string Bar
                """);
        TestWorkspace workspace = TestWorkspace.multipleModels(modelA, modelB);
        StubClient client = new StubClient();
        SmithyLanguageServer server = initFromWorkspace(workspace, client);
        String uriA = workspace.getUri("model-0.smithy");
        String uriB = workspace.getUri("model-1.smithy");
        server.didOpen(new RequestBuilders.DidOpen().uri(uriA).text(modelA).build());
        server.didOpen(new RequestBuilders.DidOpen().uri(uriB).text(modelB).build());

        // Loading A throws on an odd number of hex digits, so B's change is lost with A's
        server.didChange(new RequestBuilders.DidChange()
                .uri(uriA)
                .range(new RangeBuilder().startLine(4).startCharacter(24).endLine(4).endCharacter(24).build())
                .text("c")
                .build());
        server.getState().lifecycleTasks().waitForAllTasks();
        server.didChange(new RequestBuilders.DidChange()
                .uri(uriB)
                .range(new RangeBuilder().startLine(5).startCharacter(0).endLine(5).endCharacter(0).build())
                .text("string Baz\n")
                .build());
        server.getState().lifecycleTasks().waitForAllTasks();
        client.clear();

        server.didChange(new RequestBuilders.DidChange()
                .uri(uriA)
                .range(new RangeBuilder().startLine(4).startCharacter(24).endLine(4).endCharacter(25).build())
                .text("")
                .build());
        server.getState().lifecycleTasks().waitForAllTasks();

        // B's change loads with A's, so B's diagnostics are sent again, with its events from the new model
        List<Diagnostic> diagnosticsB = lastDiagnostics(client, uriB);
        assertThat(diagnosticsB, hasItem(diagnosticWithMessage(containsString("Model.UnresolvedTrait"))));
        assertThat(diagnosticsB, not(hasItem(diagnosticWithMessage(containsString("Failed to load model")))));
    }

    @Test
    public void fileOpenedBeforeRebuildOfEditRunsGetsDiagnosticsFromTheRebuild() throws Exception {
        assertFileOpenedDuringRebuildGetsDiagnosticsFromTheRebuild((server, uriA, modelA) -> {
            server.didChange(new RequestBuilders.DidChange()
                    .uri(uriA)
                    .range(new RangeBuilder().startLine(4).startCharacter(24).endLine(4).endCharacter(25).build())
                    .text("")
                    .build());
        });
    }

    @Test
    public void fileOpenedDuringRebuildOfSaveGetsDiagnosticsFromTheRebuild() throws Exception {
        assertFileOpenedDuringRebuildGetsDiagnosticsFromTheRebuild((server, uriA, modelA) -> {
            server.didSave(new DidSaveTextDocumentParams(new TextDocumentIdentifier(uriA), modelA));
        });
    }

    @Test
    public void fileOpenedDuringRebuildOfCloseGetsDiagnosticsFromTheRebuild() throws Exception {
        // Closing A reverts it to the text on disk
        assertFileOpenedDuringRebuildGetsDiagnosticsFromTheRebuild((server, uriA, modelA) -> {
            server.didClose(RequestBuilders.didClose().uri(uriA).build());
        });
    }

    private interface FixA {
        void run(SmithyLanguageServer server, String uriA, String modelA) throws Exception;
    }

    private static void assertFileOpenedDuringRebuildGetsDiagnosticsFromTheRebuild(FixA fixA) throws Exception {
        String modelA = safeString("""
                $version: "2.1"
                namespace com.foo

                structure Foo {
                    data: Blob = #hex "ab"
                }
                """);
        String modelB = safeString("""
                $version: "2.1"
                namespace com.foo

                string Bar
                """);
        TestWorkspace workspace = TestWorkspace.emptyWithDirSource();
        workspace.addModel("model/a.smithy", modelA);
        StubClient client = new StubClient();
        SmithyLanguageServer server = initFromWorkspace(workspace, client);
        String uriA = workspace.getUri("model/a.smithy");
        String uriB = workspace.getUri("model/b.smithy");
        server.didOpen(new RequestBuilders.DidOpen().uri(uriA).text(modelA).build());

        // Loading A throws on an odd number of hex digits
        server.didChange(new RequestBuilders.DidChange()
                .uri(uriA)
                .range(new RangeBuilder().startLine(4).startCharacter(24).endLine(4).endCharacter(24).build())
                .text("c")
                .build());
        server.getState().lifecycleTasks().waitForAllTasks();

        // B is created while the model fails to load, so it gets the load failure error
        workspace.addModel("model/b.smithy", modelB);
        server.didChangeWatchedFiles(RequestBuilders.didChangeWatchedFiles()
                .event(uriB, FileChangeType.Created)
                .build());
        server.getState().lifecycleTasks().waitForAllTasks();

        // Fixing A starts a rebuild, and B is opened before it finishes
        fixA.run(server, uriA, modelA);
        server.didOpen(new RequestBuilders.DidOpen().uri(uriB).text(modelB).build());
        server.getState().lifecycleTasks().waitForAllTasks();
        server.getState().lifecycleTasks().waitForAllRebuilds();

        assertThat(lastDiagnostics(client, uriB), empty());
    }

    @Test
    public void reloadingAProjectSupersedesItsPendingRebuilds() throws Exception {
        String modelA = safeString("""
                $version: "2.1"
                namespace com.foo

                structure Foo {
                    data: Blob = #hex "ab"
                }
                """);
        String modelB = safeString("""
                $version: "2.1"
                namespace com.foo

                @unknown
                string Bar
                """);
        TestWorkspace workspace = TestWorkspace.multipleModels(modelA, modelB);
        StubClient client = new StubClient();
        SmithyLanguageServer server = initFromWorkspace(workspace, client);
        String uriA = workspace.getUri("model-0.smithy");
        String uriB = workspace.getUri("model-1.smithy");
        server.didOpen(new RequestBuilders.DidOpen().uri(uriA).text(modelA).build());
        server.didOpen(new RequestBuilders.DidOpen().uri(uriB).text(modelB).build());

        // Loading A throws on an odd number of hex digits, so B's change is lost with A's
        server.didChange(new RequestBuilders.DidChange()
                .uri(uriA)
                .range(new RangeBuilder().startLine(4).startCharacter(24).endLine(4).endCharacter(24).build())
                .text("c")
                .build());
        server.getState().lifecycleTasks().waitForAllTasks();
        server.didChange(new RequestBuilders.DidChange()
                .uri(uriB)
                .range(new RangeBuilder().startLine(5).startCharacter(0).endLine(5).endCharacter(0).build())
                .text("string Baz\n")
                .build());
        server.getState().lifecycleTasks().waitForAllTasks();

        // Fixing A schedules a rebuild that would send B's diagnostics. Before it runs, the
        // project is reloaded with a file that defines B's trait.
        server.didChange(new RequestBuilders.DidChange()
                .uri(uriA)
                .range(new RangeBuilder().startLine(4).startCharacter(24).endLine(4).endCharacter(25).build())
                .text("")
                .build());
        workspace.addModel("trait.smithy", safeString("""
                $version: "2.1"
                namespace com.foo

                @trait
                structure unknown {}
                """));
        List<String> sources = new ArrayList<>(workspace.getConfig().getSources());
        sources.add("trait.smithy");
        workspace.updateConfig(workspace.getConfig().toBuilder().sources(sources).build());
        server.didChangeWatchedFiles(RequestBuilders.didChangeWatchedFiles()
                .event(workspace.getUri("smithy-build.json"), FileChangeType.Changed)
                .build());
        server.getState().lifecycleTasks().waitForAllTasks();
        // The reload cancels the rebuild's task, so wait for the rebuild itself
        server.getState().lifecycleTasks().waitForAllRebuilds();

        assertThat(lastDiagnostics(client, uriB),
                not(hasItem(diagnosticWithMessage(containsString("Model.UnresolvedTrait")))));
    }

    @Test
    public void pendingRebuildDoesNotSendDiagnosticsAfterAReload() throws Exception {
        String model = safeString("""
                $version: "2.1"
                namespace com.foo

                @unknown
                string Bar
                """);
        TestWorkspace workspace = TestWorkspace.singleModel(model);
        StubClient client = new StubClient();
        SmithyLanguageServer server = initFromWorkspace(workspace, client);
        String uri = workspace.getUri("main.smithy");
        server.didOpen(new RequestBuilders.DidOpen().uri(uri).text(model).build());
        server.getState().lifecycleTasks().waitForAllTasks();

        server.didChange(new RequestBuilders.DidChange()
                .uri(uri)
                .range(new RangeBuilder().startLine(5).startCharacter(0).endLine(5).endCharacter(0).build())
                .text("string Baz\n")
                .build());
        // Before the rebuild runs, a watched file event composes a task onto the rebuild's task,
        // so the reload cancels the composed task, not the rebuild's.
        workspace.addModel("other.smithy", safeString("""
                $version: "2.1"
                namespace com.foo
                """));
        server.didChangeWatchedFiles(RequestBuilders.didChangeWatchedFiles()
                .event(workspace.getUri("other.smithy"), FileChangeType.Created)
                .build());
        workspace.addModel("trait.smithy", safeString("""
                $version: "2.1"
                namespace com.foo

                @trait
                structure unknown {}
                """));
        List<String> sources = new ArrayList<>(workspace.getConfig().getSources());
        sources.add("trait.smithy");
        workspace.updateConfig(workspace.getConfig().toBuilder().sources(sources).build());
        server.didChangeWatchedFiles(RequestBuilders.didChangeWatchedFiles()
                .event(workspace.getUri("smithy-build.json"), FileChangeType.Changed)
                .build());
        server.getState().lifecycleTasks().waitForAllTasks();
        // The reload cancels the rebuild's task, so wait for the rebuild itself
        server.getState().lifecycleTasks().waitForAllRebuilds();

        assertThat(lastDiagnostics(client, uri),
                not(hasItem(diagnosticWithMessage(containsString("Model.UnresolvedTrait")))));
    }

    @Test
    public void runningRebuildDoesNotSendDiagnosticsOfOtherFilesAfterAReload() throws Exception {
        assertRunningRebuildDoesNotSendDiagnosticsOfOtherFilesAfterAReload((server, editedUri) -> {
        });
    }

    @Test
    public void runningRebuildOfClosedFileDoesNotSendDiagnosticsOfOtherFilesAfterAReload() throws Exception {
        assertRunningRebuildDoesNotSendDiagnosticsOfOtherFilesAfterAReload((server, editedUri) -> {
            server.didClose(RequestBuilders.didClose().uri(editedUri).build());
        });
    }

    private interface WhileRebuildRuns {
        void run(SmithyLanguageServer server, String editedUri) throws Exception;
    }

    private static void assertRunningRebuildDoesNotSendDiagnosticsOfOtherFilesAfterAReload(
            WhileRebuildRuns whileRebuildRuns
    ) throws Exception {
        String modelA = safeString("""
                $version: "2.1"
                namespace com.foo

                structure Foo {
                    data: Blob = #hex "ab"
                }
                """);
        String modelB = safeString("""
                $version: "2.1"
                namespace com.foo

                @unknown
                string Bar
                """);
        String modelC = safeString("""
                $version: "2.1"
                namespace com.foo

                @unknown
                string Baz
                """);
        TestWorkspace workspace = TestWorkspace.multipleModels(modelA, modelB, modelC);
        BlockingClient client = new BlockingClient();
        SmithyLanguageServer server = initFromWorkspace(workspace, client);
        String uriA = workspace.getUri("model-0.smithy");
        String uriB = workspace.getUri("model-1.smithy");
        String uriC = workspace.getUri("model-2.smithy");
        server.didOpen(new RequestBuilders.DidOpen().uri(uriA).text(modelA).build());
        server.didOpen(new RequestBuilders.DidOpen().uri(uriB).text(modelB).build());
        server.didOpen(new RequestBuilders.DidOpen().uri(uriC).text(modelC).build());

        // Loading A throws on an odd number of hex digits, so B's and C's changes are lost with A's
        server.didChange(new RequestBuilders.DidChange()
                .uri(uriA)
                .range(new RangeBuilder().startLine(4).startCharacter(24).endLine(4).endCharacter(24).build())
                .text("c")
                .build());
        server.getState().lifecycleTasks().waitForAllTasks();
        server.getState().lifecycleTasks().waitForAllRebuilds();
        for (String uri : List.of(uriB, uriC)) {
            server.didChange(new RequestBuilders.DidChange()
                    .uri(uri)
                    .range(new RangeBuilder().startLine(5).startCharacter(0).endLine(5).endCharacter(0).build())
                    .text("\n")
                    .build());
            server.getState().lifecycleTasks().waitForAllTasks();
            server.getState().lifecycleTasks().waitForAllRebuilds();
        }

        // The rebuild that fixes A sends B's and C's diagnostics. It's held at the first one while
        // the project is reloaded with a file that defines their trait.
        client.blockNextPublish();
        server.didChange(new RequestBuilders.DidChange()
                .uri(uriA)
                .range(new RangeBuilder().startLine(4).startCharacter(24).endLine(4).endCharacter(25).build())
                .text("")
                .build());
        client.awaitBlocked();
        whileRebuildRuns.run(server, uriA);
        workspace.addModel("trait.smithy", safeString("""
                $version: "2.1"
                namespace com.foo

                @trait
                structure unknown {}
                """));
        List<String> sources = new ArrayList<>(workspace.getConfig().getSources());
        sources.add("trait.smithy");
        workspace.updateConfig(workspace.getConfig().toBuilder().sources(sources).build());
        server.didChangeWatchedFiles(RequestBuilders.didChangeWatchedFiles()
                .event(workspace.getUri("smithy-build.json"), FileChangeType.Changed)
                .build());
        server.getState().lifecycleTasks().waitForAllTasks();
        client.release();
        server.getState().lifecycleTasks().waitForAllRebuilds();

        for (String uri : List.of(uriB, uriC)) {
            assertThat(lastDiagnostics(client, uri),
                    not(hasItem(diagnosticWithMessage(containsString("Model.UnresolvedTrait")))));
        }
    }

    @Test
    public void removingAWorkspaceFolderSupersedesPendingRebuildsOfItsFiles() throws Exception {
        String modelA = safeString("""
                $version: "2.1"
                namespace com.foo

                structure Foo {
                    data: Blob = #hex "ab"
                }
                """);
        String modelB = safeString("""
                $version: "2.1"
                namespace com.foo

                string Bar
                """);
        TestWorkspace workspace = TestWorkspace.multipleModels(modelA, modelB);
        StubClient client = new StubClient();
        SmithyLanguageServer server = initFromWorkspace(workspace, client);
        String uriA = workspace.getUri("model-0.smithy");
        String uriB = workspace.getUri("model-1.smithy");
        server.didOpen(new RequestBuilders.DidOpen().uri(uriA).text(modelA).build());
        server.didOpen(new RequestBuilders.DidOpen().uri(uriB).text(modelB).build());

        // Loading A throws on an odd number of hex digits, so B's change is lost with A's
        server.didChange(new RequestBuilders.DidChange()
                .uri(uriA)
                .range(new RangeBuilder().startLine(4).startCharacter(24).endLine(4).endCharacter(24).build())
                .text("c")
                .build());
        server.getState().lifecycleTasks().waitForAllTasks();
        server.getState().lifecycleTasks().waitForAllRebuilds();
        server.didChange(new RequestBuilders.DidChange()
                .uri(uriB)
                .range(new RangeBuilder().startLine(4).startCharacter(0).endLine(4).endCharacter(0).build())
                .text("\n")
                .build());
        server.getState().lifecycleTasks().waitForAllTasks();
        server.getState().lifecycleTasks().waitForAllRebuilds();

        // Fixing A schedules a rebuild that would send A's and B's diagnostics. Before it runs, a
        // watched file event composes a task onto the rebuild's task, so the removal cancels the
        // composed task, not the rebuild's, and then the workspace folder is removed.
        server.didChange(new RequestBuilders.DidChange()
                .uri(uriA)
                .range(new RangeBuilder().startLine(4).startCharacter(24).endLine(4).endCharacter(25).build())
                .text("")
                .build());
        workspace.addModel("other.smithy", safeString("""
                $version: "2.1"
                namespace com.foo
                """));
        server.didChangeWatchedFiles(RequestBuilders.didChangeWatchedFiles()
                .event(workspace.getUri("other.smithy"), FileChangeType.Created)
                .build());
        server.didChangeWorkspaceFolders(RequestBuilders.didChangeWorkspaceFolders()
                .removed(workspace.getRoot().toUri().toString(), workspace.getName())
                .build());
        server.getState().lifecycleTasks().waitForAllTasks();
        // The removal cancels the rebuild's task, so wait for the rebuild itself
        server.getState().lifecycleTasks().waitForAllRebuilds();

        for (String uri : List.of(uriA, uriB)) {
            assertThat(lastDiagnostics(client, uri),
                    hasItem(diagnosticWithMessage(containsString("This file isn't attached to a project"))));
        }
    }

    @Test
    public void runningRebuildDoesNotSendDiagnosticsAfterTheWorkspaceFolderIsRemoved() throws Exception {
        String modelA = safeString("""
                $version: "2.1"
                namespace com.foo

                structure Foo {
                    data: Blob = #hex "ab"
                }
                """);
        String modelB = safeString("""
                $version: "2.1"
                namespace com.foo

                string Bar
                """);
        String modelC = safeString("""
                $version: "2.1"
                namespace com.foo

                string Baz
                """);
        TestWorkspace workspace = TestWorkspace.multipleModels(modelA, modelB, modelC);
        BlockingClient client = new BlockingClient();
        SmithyLanguageServer server = initFromWorkspace(workspace, client);
        String uriA = workspace.getUri("model-0.smithy");
        String uriB = workspace.getUri("model-1.smithy");
        String uriC = workspace.getUri("model-2.smithy");
        server.didOpen(new RequestBuilders.DidOpen().uri(uriA).text(modelA).build());
        server.didOpen(new RequestBuilders.DidOpen().uri(uriB).text(modelB).build());
        server.didOpen(new RequestBuilders.DidOpen().uri(uriC).text(modelC).build());

        // Loading A throws on an odd number of hex digits, so B's and C's changes are lost with A's
        server.didChange(new RequestBuilders.DidChange()
                .uri(uriA)
                .range(new RangeBuilder().startLine(4).startCharacter(24).endLine(4).endCharacter(24).build())
                .text("c")
                .build());
        server.getState().lifecycleTasks().waitForAllTasks();
        server.getState().lifecycleTasks().waitForAllRebuilds();
        for (String uri : List.of(uriB, uriC)) {
            server.didChange(new RequestBuilders.DidChange()
                    .uri(uri)
                    .range(new RangeBuilder().startLine(4).startCharacter(0).endLine(4).endCharacter(0).build())
                    .text("\n")
                    .build());
            server.getState().lifecycleTasks().waitForAllTasks();
            server.getState().lifecycleTasks().waitForAllRebuilds();
        }

        // Saving A after fixing it rebuilds the project right away, and the rebuild sends B's and
        // C's diagnostics, then A's. It's held at the first one while the workspace folder is removed.
        client.blockNextPublish();
        server.didChange(new RequestBuilders.DidChange()
                .uri(uriA)
                .range(new RangeBuilder().startLine(4).startCharacter(24).endLine(4).endCharacter(25).build())
                .text("")
                .build());
        server.didSave(RequestBuilders.didSave().uri(uriA).build());
        client.awaitBlocked();
        server.didChangeWorkspaceFolders(RequestBuilders.didChangeWorkspaceFolders()
                .removed(workspace.getRoot().toUri().toString(), workspace.getName())
                .build());
        server.getState().lifecycleTasks().waitForAllTasks();
        client.release();
        server.getState().lifecycleTasks().waitForAllRebuilds();

        for (String uri : List.of(uriA, uriB, uriC)) {
            assertThat(lastDiagnostics(client, uri),
                    hasItem(diagnosticWithMessage(containsString("This file isn't attached to a project"))));
        }
    }

    // Holds the next publishDiagnostics, after recording it, until it's released
    private static final class BlockingClient extends StubClient {
        private final AtomicBoolean blockNext = new AtomicBoolean();
        private final CountDownLatch blocked = new CountDownLatch(1);
        private final CountDownLatch released = new CountDownLatch(1);

        void blockNextPublish() {
            blockNext.set(true);
        }

        void awaitBlocked() throws InterruptedException {
            assertThat(blocked.await(10, TimeUnit.SECONDS), is(true));
        }

        void release() {
            released.countDown();
        }

        @Override
        public void publishDiagnostics(PublishDiagnosticsParams diagnostics) {
            super.publishDiagnostics(diagnostics);
            if (blockNext.compareAndSet(true, false)) {
                blocked.countDown();
                try {
                    released.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        }
    }

    @Test
    public void closingAFileWhoseUnsavedChangesFailToLoadLoadsItFromDisk() throws Exception {
        String modelA = safeString("""
                $version: "2.1"
                namespace com.foo

                structure Foo {
                    data: Blob = #hex "ab"
                }
                """);
        String modelB = safeString("""
                $version: "2.1"
                namespace com.foo

                string Bar
                """);
        TestWorkspace workspace = TestWorkspace.multipleModels(modelA, modelB);
        StubClient client = new StubClient();
        SmithyLanguageServer server = initFromWorkspace(workspace, client);
        String uriA = workspace.getUri("model-0.smithy");
        String uriB = workspace.getUri("model-1.smithy");
        server.didOpen(new RequestBuilders.DidOpen().uri(uriA).text(modelA).build());
        server.didOpen(new RequestBuilders.DidOpen().uri(uriB).text(modelB).build());
        server.didChange(new RequestBuilders.DidChange()
                .uri(uriA)
                .range(new RangeBuilder().startLine(4).startCharacter(24).endLine(4).endCharacter(24).build())
                .text("c")
                .build());
        server.getState().lifecycleTasks().waitForAllTasks();
        server.didChange(new RequestBuilders.DidChange()
                .uri(uriB)
                .range(new RangeBuilder().startLine(4).startCharacter(0).endLine(4).endCharacter(0).build())
                .text("string Baz\n")
                .build());
        server.getState().lifecycleTasks().waitForAllTasks();

        // Closing A discards its unsaved change, so the model loads with A as it is on disk, and
        // B's lost change
        server.didClose(RequestBuilders.didClose().uri(uriA).build());
        server.getState().lifecycleTasks().waitForAllTasks();

        Project project = server.getState().findProjectAndFile(uriB).project();
        assertThat(project.getProjectFile(uriA).document().copyText(), equalTo(modelA));
        assertThat(project.modelResult(), hasValue(hasShapeWithId("com.foo#Baz")));
        assertThat(lastDiagnostics(client, uriB),
                not(hasItem(diagnosticWithMessage(containsString("Failed to load model")))));
    }

    @Test
    public void closingAFileRemovesItsUnsavedChangesFromTheModel() throws Exception {
        String model = safeString("""
                $version: "2"
                namespace com.foo

                string Foo
                """);
        TestWorkspace workspace = TestWorkspace.singleModel(model);
        SmithyLanguageServer server = initFromWorkspace(workspace);
        String uri = workspace.getUri("main.smithy");
        server.didOpen(new RequestBuilders.DidOpen().uri(uri).text(model).build());
        server.didChange(new RequestBuilders.DidChange()
                .uri(uri)
                .range(new RangeBuilder().startLine(4).startCharacter(0).endLine(4).endCharacter(0).build())
                .text("string Unsaved\n")
                .build());
        server.getState().lifecycleTasks().waitForAllTasks();

        assertThat(server.getState().findProjectAndFile(uri).project().modelResult(),
                hasValue(hasShapeWithId("com.foo#Unsaved")));

        server.didClose(RequestBuilders.didClose().uri(uri).build());
        server.getState().lifecycleTasks().waitForAllTasks();

        assertThat(server.getState().findProjectAndFile(uri).project().modelResult(),
                hasValue(not(hasShapeWithId("com.foo#Unsaved"))));
    }

    private static final String OPENED_MODEL = """
            $version: "2"

            namespace com.foo

            structure Foo {
                bar: Bar
            }

            string Bar
            """;

    @Test
    public void openingAFileWithUnsavedChangesUpdatesTheModel() throws Exception {
        // The namespace was renamed in the editor but not saved
        TestWorkspace workspace = workspaceWithModelOnDisk(
                OPENED_MODEL.replace("namespace com.foo", "namespace com.example"));
        String uri = workspace.getUri("model/main.smithy");
        SmithyLanguageServer server = initAndOpen(workspace, uri, new JsonObject());

        assertThat(server.getState().findProjectAndFile(uri).project().modelResult(),
                hasValue(hasShapeWithId("com.foo#Bar")));
        assertHoverOnBar(server, uri);
    }

    @Test
    public void openingAFileWithOtherLineEndingsThanOnDisk() throws Exception {
        TestWorkspace workspace = workspaceWithModelOnDisk(OPENED_MODEL.replace("\n", "\r\n"));
        String uri = workspace.getUri("model/main.smithy");
        SmithyLanguageServer server = initAndOpen(workspace, uri, new JsonObject());

        assertHoverOnBar(server, uri);
    }

    @Test
    public void openingAFileWithOtherLineEndingsThanOnDiskWithOnlyReloadOnSave() throws Exception {
        TestWorkspace workspace = workspaceWithModelOnDisk(OPENED_MODEL.replace("\n", "\r\n"));
        String uri = workspace.getUri("model/main.smithy");
        JsonObject opts = new JsonObject();
        opts.add("onlyReloadOnSave", new JsonPrimitive(true));
        SmithyLanguageServer server = initAndOpen(workspace, uri, opts);

        assertHoverOnBar(server, uri);
    }

    private static final String INVALID_LENGTH_MODEL = """
            $version: "2"

            namespace com.foo

            @length(min: 5, max: 1)
            string Bar
            """;

    @Test
    public void openingAFileWithUnsavedChangesPublishesValidationEvents() throws Exception {
        TestWorkspace workspace = workspaceWithModelOnDisk(
                INVALID_LENGTH_MODEL.replace("@length(min: 5, max: 1)\n", ""));

        assertThat(diagnosticsAfterOpening(workspace, INVALID_LENGTH_MODEL),
                hasItem(diagnosticWithMessage(containsString("`min` value greater than its `max` value"))));
    }

    @Test
    public void openingAFileWithOtherLineEndingsThanOnDiskPublishesValidationEvents() throws Exception {
        TestWorkspace workspace = workspaceWithModelOnDisk(INVALID_LENGTH_MODEL.replace("\n", "\r\n"));

        assertThat(diagnosticsAfterOpening(workspace, INVALID_LENGTH_MODEL),
                hasItem(diagnosticWithMessage(containsString("`min` value greater than its `max` value"))));
    }

    // Opens model/main.smithy with text, and returns the diagnostics last sent for it
    private static List<Diagnostic> diagnosticsAfterOpening(TestWorkspace workspace, String text)
            throws Exception {
        String uri = workspace.getUri("model/main.smithy");
        StubClient client = new StubClient();
        SmithyLanguageServer server = new SmithyLanguageServer();
        server.connect(client);
        server.initialize(RequestBuilders.initialize()
                .workspaceFolder(workspace.getRoot().toUri().toString(), workspace.getName())
                .build())
                .get();
        server.didOpen(RequestBuilders.didOpen().uri(uri).text(text).build());
        server.getState().lifecycleTasks().waitForAllTasks();
        return lastDiagnostics(client, uri);
    }

    private static TestWorkspace workspaceWithModelOnDisk(String onDisk) {
        TestWorkspace workspace = TestWorkspace.emptyWithDirSource();
        workspace.addModel("model/main.smithy", onDisk);
        return workspace;
    }

    // Opens uri with OPENED_MODEL
    private static SmithyLanguageServer initAndOpen(TestWorkspace workspace, String uri, JsonObject opts)
            throws Exception {
        SmithyLanguageServer server = new SmithyLanguageServer();
        server.connect(new StubClient());
        server.initialize(RequestBuilders.initialize()
                .workspaceFolder(workspace.getRoot().toUri().toString(), workspace.getName())
                .initializationOptions(opts)
                .build())
                .get();
        server.didOpen(RequestBuilders.didOpen().uri(uri).text(OPENED_MODEL).build());
        server.getState().lifecycleTasks().waitForAllTasks();
        return server;
    }

    // Hovers over the `Bar` in `bar: Bar`
    private static void assertHoverOnBar(SmithyLanguageServer server, String uri) throws Exception {
        Hover hover = server.hover(RequestBuilders.positionRequest()
                .uri(uri)
                .line(5)
                .character(10)
                .buildHover())
                .get();

        assertThat(hover.getContents().getRight().getValue(), containsString("string Bar"));
    }

    @Test
    public void quickSuccessiveChangesRebuildOnce() throws Exception {
        String model = safeString("""
                $version: "2"
                namespace com.foo

                string Foo
                """);
        TestWorkspace workspace = TestWorkspace.singleModel(model);
        StubClient client = new StubClient();
        SmithyLanguageServer server = initFromWorkspace(workspace, client);
        String uri = workspace.getUri("main.smithy");
        server.didOpen(new RequestBuilders.DidOpen().uri(uri).text(model).build());
        server.getState().lifecycleTasks().waitForAllTasks();
        client.clear();

        for (String name : List.of("A", "B", "C")) {
            server.didChange(new RequestBuilders.DidChange()
                    .uri(uri)
                    .range(LspAdapter.point(4, 0))
                    .text(safeString("string " + name + "\n"))
                    .build());
            Thread.sleep(10);
        }
        server.getState().lifecycleTasks().waitForAllTasks();

        assertThat(client.diagnostics.stream().filter(params -> params.getUri().equals(uri)).count(),
                equalTo(1L));
        assertThat(server.getState().findProjectAndFile(uri).project().modelResult(), hasValue(allOf(
                hasShapeWithId("com.foo#A"),
                hasShapeWithId("com.foo#B"),
                hasShapeWithId("com.foo#C"))));
    }

    private static final String OPENED_BUILD_FILE = """
            {
                "version": "1.0",
                "outputDirectory": "build",
                "imports": [],
                "sources": ["model/"]
            }
            """;

    @Test
    public void openingABuildFileWithUnsavedChanges() throws Exception {
        // The imports were removed in the editor but not saved
        assertHoverOnSourcesAfterOpening(OPENED_BUILD_FILE.replace("    \"imports\": [],\n", ""));
    }

    @Test
    public void openingABuildFileWithOtherLineEndingsThanOnDisk() throws Exception {
        assertHoverOnSourcesAfterOpening(OPENED_BUILD_FILE.replace("\n", "\r\n"));
    }

    @Test
    public void closingABuildFileRevertsItsUnsavedChanges() throws Exception {
        TestWorkspace workspace = workspaceWithBuildFileOnDisk(OPENED_BUILD_FILE);
        SmithyLanguageServer server = initFromWorkspace(workspace);
        String uri = workspace.getUri("smithy-build.json");
        server.didOpen(RequestBuilders.didOpen()
                .uri(uri)
                .text(OPENED_BUILD_FILE.replace("\"build\"", "\"out\""))
                .build());
        server.didClose(RequestBuilders.didClose().uri(uri).build());
        server.getState().lifecycleTasks().waitForAllTasks();

        assertThat(server.getState().findProjectAndFile(uri).file().document().copyText(),
                equalTo(OPENED_BUILD_FILE));
    }

    private static final String BUILD_FILE_WITHOUT_VERSION = OPENED_BUILD_FILE
            .replace("    \"version\": \"1.0\",\n", "");

    @Test
    public void openingABuildFileWithUnsavedChangesValidatesThem() throws Exception {
        TestWorkspace workspace = workspaceWithBuildFileOnDisk(OPENED_BUILD_FILE);
        StubClient client = new StubClient();
        SmithyLanguageServer server = initFromWorkspace(workspace, client);
        String uri = workspace.getUri("smithy-build.json");
        server.didOpen(RequestBuilders.didOpen().uri(uri).text(BUILD_FILE_WITHOUT_VERSION).build());
        server.getState().lifecycleTasks().waitForAllTasks();

        assertThat(lastDiagnostics(client, uri),
                hasItem(diagnosticWithMessage(containsString("Missing expected member `version`"))));
    }

    @Test
    public void closingABuildFileRemovesTheDiagnosticsOfItsUnsavedChanges() throws Exception {
        TestWorkspace workspace = workspaceWithBuildFileOnDisk(OPENED_BUILD_FILE);
        StubClient client = new StubClient();
        SmithyLanguageServer server = initFromWorkspace(workspace, client);
        String uri = workspace.getUri("smithy-build.json");
        server.didOpen(RequestBuilders.didOpen().uri(uri).text(BUILD_FILE_WITHOUT_VERSION).build());
        server.didClose(RequestBuilders.didClose().uri(uri).build());
        server.getState().lifecycleTasks().waitForAllTasks();
        server.didOpen(RequestBuilders.didOpen().uri(uri).text(OPENED_BUILD_FILE).build());
        server.getState().lifecycleTasks().waitForAllTasks();

        assertThat(lastDiagnostics(client, uri),
                not(hasItem(diagnosticWithMessage(containsString("Missing expected member `version`")))));
    }

    private static TestWorkspace workspaceWithBuildFileOnDisk(String onDisk) {
        TestWorkspace workspace = TestWorkspace.emptyWithDirSource();
        workspace.addModel("model/main.smithy", "$version: \"2\"\nnamespace com.foo\n");
        workspace.addModel("smithy-build.json", onDisk);
        return workspace;
    }

    // Opens smithy-build.json with OPENED_BUILD_FILE and hovers over the `sources` key
    private static void assertHoverOnSourcesAfterOpening(String onDisk) throws Exception {
        TestWorkspace workspace = workspaceWithBuildFileOnDisk(onDisk);
        SmithyLanguageServer server = initFromWorkspace(workspace);
        String uri = workspace.getUri("smithy-build.json");
        server.didOpen(RequestBuilders.didOpen().uri(uri).text(OPENED_BUILD_FILE).build());
        server.getState().lifecycleTasks().waitForAllTasks();

        Hover hover = server.hover(RequestBuilders.positionRequest()
                .uri(uri)
                .line(4)
                .character(6)
                .buildHover())
                .get();

        assertThat(hover, notNullValue());
        assertThat(hover.getContents().getRight().getValue(), containsString("source models"));
    }

    // The diagnostics last sent to the client for uri
    private static List<Diagnostic> lastDiagnostics(StubClient client, String uri) {
        return client.diagnostics.stream()
                .filter(params -> params.getUri().equals(uri))
                .reduce((earlier, later) -> later)
                .orElseThrow()
                .getDiagnostics();
    }

    @Test
    public void diagnosticsOnEmptyFile() {
        TestWorkspace workspace = TestWorkspace.singleModel("");
        SmithyLanguageServer server = initFromWorkspace(workspace);
        String uri = workspace.getUri("main.smithy");
        server.didOpen(RequestBuilders.didOpen().uri(uri).text("").build());

        List<Diagnostic> diagnostics = SmithyDiagnostics.getFileDiagnostics(
                server.getState().findProjectAndFile(uri), server.getMinimumSeverity());

        assertThat(diagnostics.stream().map(d -> d.getCode().getLeft()).toList(),
                contains(SmithyDiagnostics.DEFINE_VERSION));
        assertThat(diagnostics.get(0).getRange(), equalTo(LspAdapter.origin()));
    }

    @Test
    public void diagnosticsOnEmptyDetachedFile() {
        TestWorkspace workspace = TestWorkspace.emptyWithDirSource();
        SmithyLanguageServer server = initFromWorkspace(workspace);
        String uri = workspace.getUri("main.smithy");
        server.didOpen(RequestBuilders.didOpen().uri(uri).text("").build());

        List<Diagnostic> diagnostics = SmithyDiagnostics.getFileDiagnostics(
                server.getState().findProjectAndFile(uri), server.getMinimumSeverity());

        assertThat(diagnostics.stream().map(d -> d.getCode().getLeft()).toList(),
                containsInAnyOrder(SmithyDiagnostics.DEFINE_VERSION, SmithyDiagnostics.DETACHED_FILE));
        for (Diagnostic diagnostic : diagnostics) {
            assertThat(diagnostic.getRange(), equalTo(LspAdapter.origin()));
        }
    }

    @Test
    public void diagnosticsOnOneLineFileWithoutTrailingNewline() {
        TestWorkspace workspace = TestWorkspace.singleModel("namespace foo");
        SmithyLanguageServer server = initFromWorkspace(workspace);
        String uri = workspace.getUri("main.smithy");
        server.didOpen(RequestBuilders.didOpen().uri(uri).text("namespace foo").build());

        List<Diagnostic> diagnostics = SmithyDiagnostics.getFileDiagnostics(
                server.getState().findProjectAndFile(uri), server.getMinimumSeverity());

        assertThat(diagnostics.stream().map(d -> d.getCode().getLeft()).toList(),
                contains(SmithyDiagnostics.DEFINE_VERSION));
        assertThat(diagnostics.get(0).getRange(), equalTo(LspAdapter.lineSpan(0, 0, 13)));
    }

    @Test
    public void diagnosticsOnOneLineDetachedFileWithoutTrailingNewline() {
        TestWorkspace workspace = TestWorkspace.emptyWithDirSource();
        SmithyLanguageServer server = initFromWorkspace(workspace);
        String uri = workspace.getUri("main.smithy");
        server.didOpen(RequestBuilders.didOpen().uri(uri).text("namespace foo").build());

        List<Diagnostic> diagnostics = SmithyDiagnostics.getFileDiagnostics(
                server.getState().findProjectAndFile(uri), server.getMinimumSeverity());

        assertThat(diagnostics.stream().map(d -> d.getCode().getLeft()).toList(),
                containsInAnyOrder(SmithyDiagnostics.DEFINE_VERSION, SmithyDiagnostics.DETACHED_FILE));
        for (Diagnostic diagnostic : diagnostics) {
            assertThat(diagnostic.getRange(), equalTo(LspAdapter.lineSpan(0, 0, 13)));
        }
    }

    @Test
    public void diagnosticsOnOneLineFileWithTrailingNewline() {
        TestWorkspace workspace = TestWorkspace.singleModel("namespace foo\n");
        SmithyLanguageServer server = initFromWorkspace(workspace);
        String uri = workspace.getUri("main.smithy");
        server.didOpen(RequestBuilders.didOpen().uri(uri).text("namespace foo\n").build());

        List<Diagnostic> diagnostics = SmithyDiagnostics.getFileDiagnostics(
                server.getState().findProjectAndFile(uri), server.getMinimumSeverity());

        assertThat(diagnostics.stream().map(d -> d.getCode().getLeft()).toList(),
                contains(SmithyDiagnostics.DEFINE_VERSION));
        assertThat(diagnostics.get(0).getRange(), equalTo(LspAdapter.lineSpan(0, 0, 13)));
    }

    @Test
    public void diagnosticsOnOneCharacterFile() {
        TestWorkspace workspace = TestWorkspace.singleModel("a");
        SmithyLanguageServer server = initFromWorkspace(workspace);
        String uri = workspace.getUri("main.smithy");
        server.didOpen(RequestBuilders.didOpen().uri(uri).text("a").build());

        List<Diagnostic> diagnostics = SmithyDiagnostics.getFileDiagnostics(
                server.getState().findProjectAndFile(uri), server.getMinimumSeverity());

        List<Diagnostic> defineVersion = diagnostics.stream()
                .filter(d -> d.getCode() != null && SmithyDiagnostics.DEFINE_VERSION.equals(d.getCode().getLeft()))
                .toList();
        assertThat(defineVersion, hasSize(1));
        assertThat(defineVersion.get(0).getRange(), equalTo(LspAdapter.lineSpan(0, 0, 1)));
    }

    @Test
    public void diagnosticsOnInvalidStructureMember() {
        String model = safeString("""
                $version: "2"
                namespace com.foo
                
                structure Foo {
                    abc
                }
                """);
        TestWorkspace workspace = TestWorkspace.singleModel(model);
        SmithyLanguageServer server = initFromWorkspace(workspace);
        String uri = workspace.getUri("main.smithy");

        List<Diagnostic> diagnostics = SmithyDiagnostics.getFileDiagnostics(
                server.getState().findProjectAndFile(uri), server.getMinimumSeverity());
        assertThat(diagnostics, hasSize(1));

        Diagnostic diagnostic = diagnostics.getFirst();

        assertThat(diagnostic.getRange(), equalTo(
                new Range(
                        new Position(4, 7),
                        new Position(4, 8)
                    )
                )
        );
    }

    @Test
    public void diagnosticsOnUse() {
        String model = safeString("""
                $version: "2"
                namespace com.foo
                
                use mything#SomeUnknownThing
                """);
        TestWorkspace workspace = TestWorkspace.singleModel(model);
        SmithyLanguageServer server = initFromWorkspace(workspace);
        String uri = workspace.getUri("main.smithy");

        List<Diagnostic> diagnostics = SmithyDiagnostics.getFileDiagnostics(
                server.getState().findProjectAndFile(uri), server.getMinimumSeverity());

        Diagnostic diagnostic = diagnostics.getFirst();
        Document document = server.getState().findProjectAndFile(uri).file().document();

        assertThat(diagnostic.getRange(), hasText(document, equalTo("mything#SomeUnknownThing")));

    }

    @Test
    public void diagnosticOnTrait() {
        String model = safeString("""
                $version: "2"
                namespace com.foo

                structure Foo {
                    @bar
                    bar: String
                }
                """);
        TestWorkspace workspace = TestWorkspace.singleModel(model);
        SmithyLanguageServer server = initFromWorkspace(workspace);
        String uri = workspace.getUri("main.smithy");

        server.didOpen(new RequestBuilders.DidOpen()
                .uri(uri)
                .text(model)
                .build());

        List<Diagnostic> diagnostics = SmithyDiagnostics.getFileDiagnostics(
                server.getState().findProjectAndFile(uri), server.getMinimumSeverity());

        assertThat(diagnostics, hasSize(1));
        Diagnostic diagnostic = diagnostics.get(0);
        assertThat(diagnostic.getMessage().getLeft(), startsWith("Model.UnresolvedTrait"));

        Document document = server.getState().findProjectAndFile(uri).file().document();
        assertThat(diagnostic.getRange(), hasText(document, equalTo("@bar")));
    }

    @Test
    public void diagnosticsOnShape() throws Exception {
        String model = safeString("""
                $version: "2"
                namespace com.foo

                list Foo {
                   \s
                }
                """);
        TestWorkspace workspace = TestWorkspace.singleModel(model);
        StubClient client = new StubClient();
        SmithyLanguageServer server = new SmithyLanguageServer();
        server.connect(client);

        JsonObject opts = new JsonObject();
        opts.add("diagnostics.minimumSeverity", new JsonPrimitive("NOTE"));
        server.initialize(new RequestBuilders.Initialize()
                .workspaceFolder(workspace.getRoot().toUri().toString(), "test")
                .initializationOptions(opts)
                .build())
                .get();

        String uri = workspace.getUri("main.smithy");

        server.didOpen(new RequestBuilders.DidOpen()
                .uri(uri)
                .text(model)
                .build());

        server.didSave(new RequestBuilders.DidSave()
                .uri(uri)
                .build());

        List<Diagnostic> diagnostics = SmithyDiagnostics.getFileDiagnostics(
                server.getState().findProjectAndFile(uri), server.getMinimumSeverity());

        assertThat(diagnostics, hasSize(1));
        Diagnostic diagnostic = diagnostics.get(0);
        assertThat(diagnostic.getMessage().getLeft(), containsString("Missing required member"));
        // TODO: In this case, the event is attachedProjects to the shape, but the shape isn't in the model
        //  because it could not be successfully created. So we can't know the actual position of
        //  the shape, because determining it depends on where its defined in the model.
        // assertThat(diagnostic.getRange().getStart(), equalTo(new Position(3, 5)));
        // assertThat(diagnostic.getRange().getEnd(), equalTo(new Position(3, 8)));
    }

    @Test
    public void insideJar() throws Exception {
        String model = safeString("""
                $version: "2"
                namespace com.foo

                structure Foo {
                    bar: PrimitiveInteger
                }
                """);
        TestWorkspace workspace = TestWorkspace.singleModel(model);
        SmithyLanguageServer server = initFromWorkspace(workspace);

        String uri = workspace.getUri("main.smithy");

        server.didOpen(RequestBuilders.didOpen()
                .uri(uri)
                .text(model)
                .build());

        Location preludeLocation = server.definition(RequestBuilders.positionRequest()
                .uri(uri)
                .line(4)
                .character(9)
                .buildDefinition())
                .get()
                .getLeft()
                .get(0);

        String preludeUri = preludeLocation.getUri();
        assertThat(preludeUri, startsWith("smithyjar"));

        Hover appliedTraitInPreludeHover = server.hover(RequestBuilders.positionRequest()
                .uri(preludeUri)
                .line(preludeLocation.getRange().getStart().getLine() - 1) // trait applied above 'PrimitiveInteger'
                .character(1)
                .buildHover())
                .get();
        String content = appliedTraitInPreludeHover.getContents().getRight().getValue();
        assertThat(content, containsString("document default"));
    }

    @Test
    public void declarationReturnsDefinition() throws Exception {
        String model = safeString("""
                $version: "2"
                namespace com.foo

                structure GetCityInput {
                    cityId: CityId
                }

                string CityId
                """);
        TestWorkspace workspace = TestWorkspace.singleModel(model);
        SmithyLanguageServer server = initFromWorkspace(workspace);

        String uri = workspace.getUri("main.smithy");

        server.didOpen(RequestBuilders.didOpen()
                .uri(uri)
                .text(model)
                .build());

        List<? extends Location> definition = server.definition(RequestBuilders.positionRequest()
                .uri(uri)
                .line(4)
                .character(12)
                .buildDefinition())
                .get()
                .getLeft();
        List<? extends Location> declaration = server.declaration(new DeclarationParams(
                new TextDocumentIdentifier(uri), new Position(4, 12)))
                .get()
                .getLeft();

        assertThat(definition, hasSize(1));
        assertThat(definition.get(0).getRange().getStart(), equalTo(new Position(7, 0)));
        assertThat(declaration, equalTo(definition));
    }

    @Test
    public void addingWatchedFile() throws Exception {
        TestWorkspace workspace = TestWorkspace.emptyWithDirSource();
        SmithyLanguageServer server = initFromWorkspace(workspace);

        String filename = "model/main.smithy";
        String modelText = "";
        workspace.addModel(filename, modelText);
        String uri = workspace.getUri(filename);

        // The file may be opened before the client notifies the server it's been created
        server.didOpen(RequestBuilders.didOpen()
                .uri(uri)
                .text(modelText)
                .build());

        server.documentSymbol(new DocumentSymbolParams(new TextDocumentIdentifier(uri)));
        server.didChangeWatchedFiles(RequestBuilders.didChangeWatchedFiles()
                .event(uri, FileChangeType.Created)
                .build());
        server.didChange(RequestBuilders.didChange()
                .uri(uri)
                .range(LspAdapter.origin())
                .text("$")
                .build());

        // Make sure the task is running, then wait for it
        CompletableFuture<Void> future = server.getState().lifecycleTasks().getTask(uri);
        assertThat(future, notNullValue());
        future.get();

        assertManagedMatches(server, uri, Project.Type.NORMAL, workspace.getRoot());
        assertThat(server.getState().findManaged(uri).file().document().copyText(), equalTo("$"));
    }

    @Test
    public void documentSymbolForUntrackedFileBeforeDidOpen() throws Exception {
        TestWorkspace workspace = untrackedFileWorkspace();
        SmithyLanguageServer server = initFromWorkspace(workspace);
        var id = new TextDocumentIdentifier(workspace.getUri("main.smithy"));

        var symbols = server.documentSymbol(new DocumentSymbolParams(id)).get();

        assertThat(symbols, not(empty()));
    }

    @Test
    public void foldingRangeForUntrackedFileBeforeDidOpen() throws Exception {
        TestWorkspace workspace = untrackedFileWorkspace();
        SmithyLanguageServer server = initFromWorkspace(workspace);
        var id = new TextDocumentIdentifier(workspace.getUri("main.smithy"));

        var foldingRanges = server.foldingRange(new FoldingRangeRequestParams(id)).get();

        assertThat(foldingRanges, not(empty()));
    }

    @Test
    public void inlayHintForUntrackedFileBeforeDidOpen() throws Exception {
        TestWorkspace workspace = untrackedFileWorkspace();
        SmithyLanguageServer server = initFromWorkspace(workspace);
        var id = new TextDocumentIdentifier(workspace.getUri("main.smithy"));
        var range = new Range(new Position(0, 0), new Position(7, 0));

        var inlayHints = server.inlayHint(new InlayHintParams(id, range)).get();

        assertThat(inlayHints, contains(LspMatchers.inlayHint("GetFooInput", new Position(3, 12))));
    }

    // A file that isn't in a project is only tracked once it's opened
    private static TestWorkspace untrackedFileWorkspace() {
        TestWorkspace workspace = TestWorkspace.emptyWithNoConfig("test");
        workspace.addModel("main.smithy", safeString("""
                $version: "2"
                namespace com.foo
                operation GetFoo {
                    input := {
                        id: String
                    }
                }
                """));
        return workspace;
    }

    @Test
    public void removingWatchedFile() {
        TestWorkspace workspace = TestWorkspace.emptyWithDirSource();
        String filename = "model/main.smithy";
        String modelText = safeString("""
                $version: "2"
                namespace com.foo
                string Foo
                """);
        workspace.addModel(filename, modelText);
        SmithyLanguageServer server = initFromWorkspace(workspace);

        String uri = workspace.getUri(filename);

        server.didOpen(RequestBuilders.didOpen()
                .uri(uri)
                .text(modelText)
                .build());
        server.didClose(RequestBuilders.didClose()
                .uri(uri)
                .build());
        workspace.deleteModel(filename);
        server.didChangeWatchedFiles(RequestBuilders.didChangeWatchedFiles()
                .event(uri, FileChangeType.Deleted)
                .build());

        assertThat(server.getState().findManaged(uri), nullValue());
    }

    @Test
    public void addingDetachedFile() {
        TestWorkspace workspace = TestWorkspace.emptyWithDirSource();
        String filename = "main.smithy";
        String modelText = safeString("""
                $version: "2"
                namespace com.foo
                string Foo
                """);
        workspace.addModel(filename, modelText);
        SmithyLanguageServer server = initFromWorkspace(workspace);

        String uri = workspace.getUri(filename);

        server.didOpen(RequestBuilders.didOpen()
                .uri(uri)
                .text(modelText)
                .build());

        assertManagedMatches(server, uri, Project.Type.DETACHED, uri);

        String movedFilename = "model/main.smithy";
        workspace.moveModel(filename, movedFilename);
        String movedUri = workspace.getUri(movedFilename);
        server.didClose(RequestBuilders.didClose()
                .uri(uri)
                .build());
        server.didOpen(RequestBuilders.didOpen()
                .uri(movedUri)
                .text(modelText)
                .build());
        server.didChangeWatchedFiles(RequestBuilders.didChangeWatchedFiles()
                .event(movedUri, FileChangeType.Created)
                .build());

        assertThat(server.getState().findManaged(uri), nullValue());
        assertManagedMatches(server, movedUri, Project.Type.NORMAL, workspace.getRoot());
    }

    @Test
    public void removingAttachedFile() {
        TestWorkspace workspace = TestWorkspace.emptyWithDirSource();
        String filename = "model/main.smithy";
        String modelText = safeString("""
                $version: "2"
                namespace com.foo
                string Foo
                """);
        workspace.addModel(filename, modelText);
        SmithyLanguageServer server = initFromWorkspace(workspace);

        String uri = workspace.getUri(filename);

        server.didOpen(RequestBuilders.didOpen()
                .uri(uri)
                .text(modelText)
                .build());

        assertManagedMatches(server, uri, Project.Type.NORMAL, workspace.getRoot());

        String movedFilename = "main.smithy";
        workspace.moveModel(filename, movedFilename);
        String movedUri = workspace.getUri(movedFilename);

        server.didClose(RequestBuilders.didClose()
                .uri(uri)
                .build());
        server.didOpen(RequestBuilders.didOpen()
                .uri(movedUri)
                .text(modelText)
                .build());
        server.didChangeWatchedFiles(RequestBuilders.didChangeWatchedFiles()
                .event(uri, FileChangeType.Deleted)
                .build());

        assertThat(server.getState().findManaged(uri), nullValue());
        assertManagedMatches(server, movedUri, Project.Type.DETACHED, movedUri);
    }

    @Test
    public void loadsProjectWithUnNormalizedSourcesDirs() {
        SmithyBuildConfig config = SmithyBuildConfig.builder()
                .version("1")
                .sources(Collections.singletonList("./././smithy"))
                .build();
        String filename = "smithy/main.smithy";
        String modelText = safeString("""
                $version: "2"
                namespace com.foo

                string Foo
                """);
        TestWorkspace workspace = TestWorkspace.builder()
                .withSourceDir(TestWorkspace.dir()
                        .withPath("./smithy")
                        .withSourceFile("main.smithy", modelText))
                .withConfig(config)
                .build();
        SmithyLanguageServer server = initFromWorkspace(workspace);

        String uri = workspace.getUri(filename);

        server.didOpen(RequestBuilders.didOpen()
                .uri(uri)
                .text(modelText)
                .build());

        assertManagedMatches(server, uri, Project.Type.NORMAL, workspace.getRoot());
    }

    @Test
    public void reloadingProjectWithArrayMetadataValues() throws Exception {
        String modelText1 = safeString("""
                $version: "2"

                metadata foo = [1]
                metadata foo = [2]
                metadata bar = {a: [1]}

                namespace com.foo

                string Foo
                """);
        String modelText2 = safeString("""
                $version: "2"

                metadata foo = [3]

                namespace com.foo

                string Bar
                """);
        TestWorkspace workspace = TestWorkspace.multipleModels(modelText1, modelText2);
        SmithyLanguageServer server = initFromWorkspace(workspace);

        Map<String, Node> metadataBefore = server.getState().findProjectByRoot(workspace.getRoot().toString()).modelResult().unwrap().getMetadata();
        assertThat(metadataBefore, hasKey("foo"));
        assertThat(metadataBefore, hasKey("bar"));
        assertThat(metadataBefore.get("foo"), instanceOf(ArrayNode.class));
        assertThat(metadataBefore.get("foo").expectArrayNode().size(), equalTo(3));

        String uri = workspace.getUri("model-0.smithy");
        server.didOpen(RequestBuilders.didOpen()
                .uri(uri)
                .text(modelText1)
                .build());
        server.didChange(RequestBuilders.didChange()
                .uri(uri)
                .range(LspAdapter.lineSpan(8, 0, 0))
                .text(safeString("\nstring Baz\n"))
                .build());
        server.didSave(RequestBuilders.didSave()
                .uri(uri)
                .build());

        server.getState().lifecycleTasks().getTask(uri).get();

        Map<String, Node> metadataAfter = server.getState().findProjectByRoot(workspace.getRoot().toString()).modelResult().unwrap().getMetadata();
        assertThat(metadataAfter, hasKey("foo"));
        assertThat(metadataAfter, hasKey("bar"));
        assertThat(metadataAfter.get("foo"), instanceOf(ArrayNode.class));
        assertThat(metadataAfter.get("foo").expectArrayNode().size(), equalTo(3));

        server.didChange(RequestBuilders.didChange()
                .uri(uri)
                .range(LspAdapter.of(2, 0, 3, 0)) // removing the first 'foo' metadata
                .text("")
                .build());

        server.getState().lifecycleTasks().getTask(uri).get();

        Map<String, Node> metadataAfter2 = server.getState().findProjectByRoot(workspace.getRoot().toString()).modelResult().unwrap().getMetadata();
        assertThat(metadataAfter2, hasKey("foo"));
        assertThat(metadataAfter2, hasKey("bar"));
        assertThat(metadataAfter2.get("foo"), instanceOf(ArrayNode.class));
        assertThat(metadataAfter2.get("foo").expectArrayNode().size(), equalTo(2));
    }

    @Test
    public void changingWatchedFilesWithMetadata() throws Exception {
        String modelText1 = safeString("""
                $version: "2"

                metadata foo = [1]
                metadata foo = [2]
                metadata bar = {a: [1]}

                namespace com.foo

                string Foo
                """);
        String modelText2 = safeString("""
                $version: "2"

                metadata foo = [3]

                namespace com.foo

                string Bar
                """);
        TestWorkspace workspace = TestWorkspace.multipleModels(modelText1, modelText2);
        SmithyLanguageServer server = initFromWorkspace(workspace);

        Map<String, Node> metadataBefore = server.getState().findProjectByRoot(workspace.getRoot().toString()).modelResult().unwrap().getMetadata();
        assertThat(metadataBefore, hasKey("foo"));
        assertThat(metadataBefore, hasKey("bar"));
        assertThat(metadataBefore.get("foo"), instanceOf(ArrayNode.class));
        assertThat(metadataBefore.get("foo").expectArrayNode().size(), equalTo(3));

        String uri = workspace.getUri("model-1.smithy");

        workspace.deleteModel("model-1.smithy");
        server.didChangeWatchedFiles(RequestBuilders.didChangeWatchedFiles()
                .event(uri, FileChangeType.Deleted)
                .build());

        server.getState().lifecycleTasks().waitForAllTasks();

        Map<String, Node> metadataAfter = server.getState().findProjectByRoot(workspace.getRoot().toString()).modelResult().unwrap().getMetadata();
        assertThat(metadataAfter, hasKey("foo"));
        assertThat(metadataAfter, hasKey("bar"));
        assertThat(metadataAfter.get("foo"), instanceOf(ArrayNode.class));
        assertThat(metadataAfter.get("foo").expectArrayNode().size(), equalTo(2));
    }

    @Test
    public void addingOpenedDetachedFile() throws Exception {
        TestWorkspace workspace = TestWorkspace.emptyWithDirSource();
        String filename = "main.smithy";
        String modelText = safeString("""
                $version: "2"

                namespace com.foo

                string Foo
                """);
        workspace.addModel(filename, modelText);
        SmithyLanguageServer server = initFromWorkspace(workspace);

        String uri = workspace.getUri("main.smithy");

        assertThat(server.getState().findManaged(uri), nullValue());

        server.didOpen(RequestBuilders.didOpen()
                .uri(uri)
                .text(modelText)
                .build());

        assertManagedMatches(server, uri, Project.Type.DETACHED, uri);

        server.didChange(RequestBuilders.didChange()
                .uri(uri)
                .range(LspAdapter.point(3, 0))
                .text(safeString("string Bar\n"))
                .build());

        // Add the already-opened file to the project
        List<String> updatedSources = new ArrayList<>(workspace.getConfig().getSources());
        updatedSources.add("main.smithy");
        workspace.updateConfig(workspace.getConfig()
                .toBuilder()
                .sources(updatedSources)
                .build());

        server.didChangeWatchedFiles(RequestBuilders.didChangeWatchedFiles()
                .event(workspace.getUri("smithy-build.json"), FileChangeType.Changed)
                .build());

        server.getState().lifecycleTasks().waitForAllTasks();

        assertManagedMatches(server, uri, Project.Type.NORMAL, workspace.getRoot());
        assertThat(server.getState().findManaged(uri).project().modelResult().unwrap(), allOf(
                hasShapeWithId("com.foo#Foo"),
                hasShapeWithId("com.foo#Bar")
        ));
    }

    @Test
    public void detachingOpenedFile() throws Exception {
        String modelText = safeString("""
                $version: "2"
                namespace com.foo
                string Foo
                """);
        TestWorkspace workspace = TestWorkspace.singleModel(modelText);
        SmithyLanguageServer server = initFromWorkspace(workspace);

        String uri = workspace.getUri("main.smithy");

        server.didOpen(RequestBuilders.didOpen()
                .uri(uri)
                .text(modelText)
                .build());
        server.didChange(RequestBuilders.didChange()
                .uri(uri)
                .range(LspAdapter.point(3, 0))
                .text(safeString("string Bar\n"))
                .build());

        workspace.updateConfig(workspace.getConfig()
                .toBuilder()
                .sources(new ArrayList<>())
                .build());

        server.didChangeWatchedFiles(RequestBuilders.didChangeWatchedFiles()
                .event(workspace.getUri("smithy-build.json"), FileChangeType.Changed)
                .build());

        server.getState().lifecycleTasks().waitForAllTasks();

        assertManagedMatches(server, uri, Project.Type.DETACHED, uri);
        assertThat(server.getState().findManaged(uri).project().modelResult(), hasValue(allOf(
                hasShapeWithId("com.foo#Foo"),
                hasShapeWithId("com.foo#Bar")
        )));
    }

    @Test
    public void movingDetachedFile() throws Exception {
        TestWorkspace workspace = TestWorkspace.emptyWithDirSource();
        String filename = "main.smithy";
        String modelText = safeString("""
                $version: "2"

                namespace com.foo

                string Foo
                """);
        workspace.addModel(filename, modelText);
        SmithyLanguageServer server = initFromWorkspace(workspace);

        String uri = workspace.getUri(filename);

        server.didOpen(RequestBuilders.didOpen()
                .uri(uri)
                .text(modelText)
                .build());

        // Moving to an also detachedProjects file - the server doesn't send DidChangeWatchedFiles
        String movedFilename = "main-2.smithy";
        workspace.moveModel(filename, movedFilename);
        String movedUri = workspace.getUri(movedFilename);

        server.didClose(RequestBuilders.didClose()
                .uri(uri)
                .build());
        server.didOpen(RequestBuilders.didOpen()
                .uri(movedUri)
                .text(modelText)
                .build());

        server.getState().lifecycleTasks().waitForAllTasks();

        assertThat(server.getState().findManaged(uri), nullValue());
        assertManagedMatches(server, movedUri, Project.Type.DETACHED, movedUri);
    }

    @Test
    public void updatesDiagnosticsAfterReload() throws Exception {
        TestWorkspace workspace = TestWorkspace.emptyWithDirSource();

        String filename1 = "model/main.smithy";
        String modelText1 = safeString("""
                $version: "2"

                namespace com.foo

                // using an unknown trait
                @foo
                string Bar
                """);
        workspace.addModel(filename1, modelText1);

        StubClient client = new StubClient();
        SmithyLanguageServer server = initFromWorkspace(workspace, client);

        String uri1 = workspace.getUri(filename1);

        server.didOpen(RequestBuilders.didOpen()
                .uri(uri1)
                .text(modelText1)
                .build());

        server.getState().lifecycleTasks().waitForAllTasks();

        List<PublishDiagnosticsParams> publishedDiagnostics1 = client.diagnostics;
        assertThat(publishedDiagnostics1, hasSize(1));
        assertThat(publishedDiagnostics1.get(0).getUri(), equalTo(uri1));
        assertThat(publishedDiagnostics1.get(0).getDiagnostics(), containsInAnyOrder(
                diagnosticWithMessage(containsString("Model.UnresolvedTrait"))));

        String filename2 = "model/trait.smithy";
        String modelText2 = safeString("""
                $version: "2"

                namespace com.foo

                // adding the missing trait
                @trait
                structure foo {}
                """);
        workspace.addModel(filename2, modelText2);

        String uri2 = workspace.getUri(filename2);

        server.didChangeWatchedFiles(RequestBuilders.didChangeWatchedFiles()
                .event(uri2, FileChangeType.Created)
                .build());

        server.getState().lifecycleTasks().waitForAllTasks();

        List<PublishDiagnosticsParams> publishedDiagnostics2 = client.diagnostics;
        assertThat(publishedDiagnostics2, hasSize(2)); // sent more diagnostics
        assertThat(publishedDiagnostics2.get(1).getUri(), equalTo(uri1)); // sent diagnostics for opened file
        assertThat(publishedDiagnostics2.get(1).getDiagnostics(), empty()); // adding the trait cleared the event
    }

    @Test
    public void invalidSyntaxModelPartiallyLoads() {
        String modelText1 = safeString("""
                $version: "2"
                namespace com.foo
                string Foo
                """);
        String modelText2 = safeString("string Bar\n");
        TestWorkspace workspace = TestWorkspace.multipleModels(modelText1, modelText2);
        SmithyLanguageServer server = initFromWorkspace(workspace);

        Project project = server.getState().findProjectByRoot(workspace.getRoot().toString());
        assertThat(project, notNullValue());
        assertThat(project.modelResult().isBroken(), is(true));
        assertThat(project.modelResult().getResult().isPresent(), is(true));
        assertThat(project.modelResult().getResult().get(), hasShapeWithId("com.foo#Foo"));

        String uri = workspace.getUri("model-1.smithy");
        server.didOpen(RequestBuilders.didOpen()
                .uri(uri)
                .text(modelText2)
                .build());

        assertManagedMatches(server, uri, Project.Type.NORMAL, workspace.getRoot());
    }

    @Test
    public void invalidSyntaxDetachedProjectBecomesValid() throws Exception {
        TestWorkspace workspace = TestWorkspace.emptyWithDirSource();
        SmithyLanguageServer server = initFromWorkspace(workspace);

        String filename = "main.smithy";
        String modelText = safeString("string Foo\n");
        workspace.addModel(filename, modelText);

        String uri = workspace.getUri(filename);
        server.didOpen(RequestBuilders.didOpen()
                .uri(uri)
                .text(modelText)
                .build());

        server.getState().lifecycleTasks().waitForAllTasks();

        assertManagedMatches(server, uri, Project.Type.DETACHED, uri);
        ProjectAndFile projectAndFile = server.getState().findProjectAndFile(uri);
        assertThat(projectAndFile, notNullValue());
        assertThat(projectAndFile.project().modelResult().isBroken(), is(true));
        assertThat(projectAndFile.project().modelResult().getResult().isPresent(), is(true));
        assertThat(projectAndFile.project().getAllSmithyFilePaths(), hasItem(endsWith(filename)));

        server.didChange(RequestBuilders.didChange()
                .uri(uri)
                .range(LspAdapter.origin())
                .text(safeString("""
                        $version: "2"
                        namespace com.foo
                        """))
                .build());

        server.getState().lifecycleTasks().waitForAllTasks();

        assertManagedMatches(server, uri, Project.Type.DETACHED, uri);
        ProjectAndFile projectAndFile1 = server.getState().findProjectAndFile(uri);
        assertThat(projectAndFile1, notNullValue());
        assertThat(projectAndFile1.project().modelResult().isBroken(), is(false));
        assertThat(projectAndFile1.project().modelResult().getResult().isPresent(), is(true));
        assertThat(projectAndFile1.project().getAllSmithyFilePaths(), hasItem(endsWith(filename)));
        assertThat(projectAndFile1.project().modelResult().unwrap(), hasShapeWithId("com.foo#Foo"));
    }

    @Test
    public void addingDetachedFileWithInvalidSyntax() throws Exception {
        TestWorkspace workspace = TestWorkspace.emptyWithDirSource();
        SmithyLanguageServer server = initFromWorkspace(workspace);

        String filename = "main.smithy";
        workspace.addModel(filename, "");

        String uri = workspace.getUri(filename);

        server.didOpen(RequestBuilders.didOpen()
                .uri(uri)
                .text("")
                .build());

        server.getState().lifecycleTasks().waitForAllTasks();

        assertManagedMatches(server, uri, Project.Type.DETACHED, uri);

        List<String> updatedSources = new ArrayList<>(workspace.getConfig().getSources());
        updatedSources.add(filename);
        workspace.updateConfig(workspace.getConfig()
                .toBuilder()
                .sources(updatedSources)
                .build());

        server.didChangeWatchedFiles(RequestBuilders.didChangeWatchedFiles()
                .event(workspace.getUri("smithy-build.json"), FileChangeType.Changed)
                .build());

        server.didChange(RequestBuilders.didChange()
                .uri(uri)
                .text(safeString("$version: \"2\"\n"))
                .range(LspAdapter.origin())
                .build());
        server.didChange(RequestBuilders.didChange()
                .uri(uri)
                .text(safeString("namespace com.foo\n"))
                .range(LspAdapter.point(1, 0))
                .build());
        server.didChange(RequestBuilders.didChange()
                .uri(uri)
                .text(safeString("string Foo\n"))
                .range(LspAdapter.point(2, 0))
                .build());

        server.getState().lifecycleTasks().waitForAllTasks();

        assertManagedMatches(server, uri, Project.Type.NORMAL, workspace.getRoot());
        assertThat(server.getState().findManaged(uri).project().modelResult(), hasValue(hasShapeWithId("com.foo#Foo")));
    }

    @Test
    public void appliedTraitsAreMaintainedInPartialLoad() throws Exception {
        String modelText1 = safeString("""
                $version: "2"
                namespace com.foo
                string Foo
                """);
        String modelText2 = safeString("""
                $version: "2"
                namespace com.foo
                string Bar
                apply Foo @length(min: 1)
                """);
        TestWorkspace workspace = TestWorkspace.multipleModels(modelText1, modelText2);
        SmithyLanguageServer server = initFromWorkspace(workspace);

        String uri2 = workspace.getUri("model-1.smithy");

        server.didOpen(RequestBuilders.didOpen()
                .uri(uri2)
                .text(modelText2)
                .build());
        server.didChange(RequestBuilders.didChange()
                .uri(uri2)
                .range(LspAdapter.of(3, 23, 3, 24))
                .text("2")
                .build());

        server.getState().lifecycleTasks().waitForAllTasks();

        ProjectAndFile projectAndFile = server.getState().findProjectAndFile(uri2);
        assertThat(projectAndFile, notNullValue());
        assertThat(projectAndFile.project().modelResult(), hasValue(hasShapeWithId("com.foo#Foo")));
        assertThat(projectAndFile.project().modelResult(), hasValue(hasShapeWithId("com.foo#Bar")));

        Shape foo = projectAndFile.project().modelResult().getResult().get().expectShape(ShapeId.from("com.foo#Foo"));
        assertThat(foo.getIntroducedTraits().keySet(), containsInAnyOrder(LengthTrait.ID));
        assertThat(foo.expectTrait(LengthTrait.class).getMin(), anOptionalOf(equalTo(2L)));

        String uri1 = workspace.getUri("model-0.smithy");

        server.didOpen(RequestBuilders.didOpen()
                .uri(uri1)
                .text(modelText1)
                .build());
        server.didChange(RequestBuilders.didChange()
                .uri(uri1)
                .range(LspAdapter.point(3, 0))
                .text(safeString("string Another\n"))
                .build());

        server.getState().lifecycleTasks().waitForAllTasks();

        projectAndFile = server.getState().findProjectAndFile(uri1);
        assertThat(projectAndFile, notNullValue());
        assertThat(projectAndFile.project().modelResult(), hasValue(hasShapeWithId("com.foo#Foo")));
        assertThat(projectAndFile.project().modelResult(), hasValue(hasShapeWithId("com.foo#Bar")));
        assertThat(projectAndFile.project().modelResult(), hasValue(hasShapeWithId("com.foo#Another")));

        foo = projectAndFile.project().modelResult().getResult().get().expectShape(ShapeId.from("com.foo#Foo"));
        assertThat(foo.getIntroducedTraits().keySet(), containsInAnyOrder(LengthTrait.ID));
        assertThat(foo.expectTrait(LengthTrait.class).getMin(), anOptionalOf(equalTo(2L)));
    }

    @Test
    public void brokenBuildFileEventuallyConsistent() throws Exception {
        TestWorkspace workspace = TestWorkspace.emptyWithDirSource();
        SmithyLanguageServer server = initFromWorkspace(workspace);

        workspace.addModel("model/main.smithy", "");
        String uri = workspace.getUri("model/main.smithy");
        server.didOpen(RequestBuilders.didOpen()
                .uri(uri)
                .text("")
                .build());
        server.didChangeWatchedFiles(RequestBuilders.didChangeWatchedFiles()
                .event(uri, FileChangeType.Created)
                .build());

        String buildJson = workspace.readFile("smithy-build.json");
        server.didOpen(RequestBuilders.didOpen()
                .uri(workspace.getUri("smithy-build.json"))
                .text(buildJson)
                .build());

        String invalidDependency = "software.amazon.smithy:smithy-smoke-test-traits:[1.0, 2.0[";
        workspace.updateConfig(workspace.getConfig().toBuilder()
                .maven(MavenConfig.builder()
                        .dependencies(Collections.singletonList(invalidDependency))
                        .build())
                .build());
        buildJson = workspace.readFile("smithy-build.json");
        server.didChange(RequestBuilders.didChange()
                .uri(workspace.getUri("smithy-build.json"))
                .text(buildJson)
                .build());
        server.didSave(RequestBuilders.didSave()
                .uri(workspace.getUri("smithy-build.json"))
                .build());

        String fixed = "software.amazon.smithy:smithy-smoke-test-traits:1.49.0";
        workspace.updateConfig(workspace.getConfig().toBuilder()
                .maven(MavenConfig.builder()
                        .dependencies(Collections.singletonList(fixed))
                        .build())
                .build());
        buildJson = workspace.readFile("smithy-build.json");
        server.didChange(RequestBuilders.didChange()
                .uri(workspace.getUri("smithy-build.json"))
                .text(buildJson)
                .build());
        server.didSave(RequestBuilders.didSave()
                .uri(workspace.getUri("smithy-build.json"))
                .build());

        server.didChange(RequestBuilders.didChange()
                .uri(uri)
                .text(safeString("""
                        $version: "2"
                        namespace com.foo
                        string Foo
                        """))
                .range(LspAdapter.origin())
                .build());
        server.getState().lifecycleTasks().waitForAllTasks();

        ProjectAndFile projectAndFile = server.getState().findProjectAndFile(uri);
        assertThat(projectAndFile, notNullValue());
        assertThat(projectAndFile.project().modelResult(), hasValue(hasShapeWithId("com.foo#Foo")));
    }

    @Test
    public void loadsMultipleRoots() {
        TestWorkspace workspaceFoo = TestWorkspace.builder()
                .withPath("foo")
                .withSourceFile("foo.smithy", """
                        $version: "2"
                        namespace com.foo
                        structure Foo {}
                        """)
                .build();

        TestWorkspace workspaceBar = TestWorkspace.builder()
                .withPath("bar")
                .withSourceFile("bar.smithy", """
                        $version: "2"
                        namespace com.bar
                        structure Bar {}
                        """)
                .build();

        SmithyLanguageServer server = initFromWorkspaces(workspaceFoo, workspaceBar);

        Project projectFoo = server.getState().findProjectByRoot(workspaceFoo.getName());
        Project projectBar = server.getState().findProjectByRoot(workspaceBar.getName());

        assertThat(projectFoo, notNullValue());
        assertThat(projectBar, notNullValue());

        assertThat(projectFoo.getAllSmithyFilePaths(), hasItem(endsWith("foo.smithy")));
        assertThat(projectBar.getAllSmithyFilePaths(), hasItem(endsWith("bar.smithy")));

        assertThat(projectFoo.modelResult(), SmithyMatchers.hasValue(SmithyMatchers.hasShapeWithId("com.foo#Foo")));
        assertThat(projectBar.modelResult(), SmithyMatchers.hasValue(SmithyMatchers.hasShapeWithId("com.bar#Bar")));
    }

    @Test
    public void multiRootLifecycleManagement() throws Exception {
        TestWorkspace workspaceFoo = TestWorkspace.builder()
                .withPath("foo")
                .withSourceFile("foo.smithy", """
                        $version: "2"
                        namespace com.foo
                        structure Foo {}
                        """)
                .build();

        TestWorkspace workspaceBar = TestWorkspace.builder()
                .withPath("bar")
                .withSourceFile("bar.smithy", """
                        $version: "2"
                        namespace com.bar
                        structure Bar {}
                        """)
                .build();

        SmithyLanguageServer server = initFromWorkspaces(workspaceFoo, workspaceBar);

        String fooUri = workspaceFoo.getUri("foo.smithy");
        String barUri = workspaceBar.getUri("bar.smithy");

        server.didOpen(RequestBuilders.didOpen()
                .uri(fooUri)
                .build());
        server.didOpen(RequestBuilders.didOpen()
                .uri(barUri)
                .build());

        server.didChange(RequestBuilders.didChange()
                .uri(fooUri)
                .text("\nstructure Bar {}")
                .range(LspAdapter.point(server.getState().findProjectAndFile(fooUri).file().document().end()))
                .build());
        server.didChange(RequestBuilders.didChange()
                .uri(barUri)
                .text("\nstructure Foo {}")
                .range(LspAdapter.point(server.getState().findProjectAndFile(barUri).file().document().end()))
                .build());

        server.didSave(RequestBuilders.didSave()
                .uri(fooUri)
                .build());
        server.didSave(RequestBuilders.didSave()
                .uri(barUri)
                .build());

        server.getState().lifecycleTasks().waitForAllTasks();

        Project projectFoo = server.getState().findProjectByRoot(workspaceFoo.getName());
        Project projectBar = server.getState().findProjectByRoot(workspaceBar.getName());

        assertThat(projectFoo.modelResult(), SmithyMatchers.hasValue(SmithyMatchers.hasShapeWithId("com.foo#Foo")));
        assertThat(projectFoo.modelResult(), SmithyMatchers.hasValue(SmithyMatchers.hasShapeWithId("com.foo#Bar")));

        assertThat(projectBar.modelResult(), SmithyMatchers.hasValue(SmithyMatchers.hasShapeWithId("com.bar#Bar")));
        assertThat(projectBar.modelResult(), SmithyMatchers.hasValue(SmithyMatchers.hasShapeWithId("com.bar#Foo")));
    }

    @Test
    public void multiRootAddingWatchedFile() throws Exception {
        TestWorkspace workspaceFoo = TestWorkspace.builder()
                .withPath("foo")
                .withSourceDir(new TestWorkspace.Dir()
                        .withPath("model")
                        .withSourceFile("main.smithy", ""))
                .build();
        TestWorkspace workspaceBar = TestWorkspace.builder()
                .withPath("bar")
                .withSourceDir(new TestWorkspace.Dir()
                        .withPath("model")
                        .withSourceFile("main.smithy", ""))
                .build();

        SmithyLanguageServer server = initFromWorkspaces(workspaceFoo, workspaceBar);

        String fooUri = workspaceFoo.getUri("model/main.smithy");
        String barUri = workspaceBar.getUri("model/main.smithy");

        String newFilename = "model/other.smithy";
        String newText = """
                $version: "2"
                namespace com.bar
                structure Bar {}
                """;
        workspaceBar.addModel(newFilename, newText);

        String newUri = workspaceBar.getUri(newFilename);

        server.didOpen(RequestBuilders.didOpen()
                .uri(fooUri)
                .build());
        server.didOpen(RequestBuilders.didOpen()
                .uri(barUri)
                .build());

        server.didChange(RequestBuilders.didChange()
                .uri(fooUri)
                .text("""
                        $version: "2"
                        namespace com.foo
                        structure Foo {}
                        """)
                .range(LspAdapter.origin())
                .build());

        server.didChangeWatchedFiles(RequestBuilders.didChangeWatchedFiles()
                .event(newUri, FileChangeType.Created)
                .build());

        server.didChange(RequestBuilders.didChange()
                .uri(fooUri)
                .text("""
                        
                        structure Bar {}""")
                .range(LspAdapter.point(3, 0))
                .build());

        server.getState().lifecycleTasks().waitForAllTasks();

        Project projectFoo = server.getState().findProjectByRoot(workspaceFoo.getName());
        Project projectBar = server.getState().findProjectByRoot(workspaceBar.getName());

        assertThat(projectFoo.getAllSmithyFilePaths(), hasItem(endsWith("main.smithy")));
        assertThat(projectBar.getAllSmithyFilePaths(), hasItem(endsWith("main.smithy")));
        assertThat(projectBar.getAllSmithyFilePaths(), hasItem(endsWith("other.smithy")));

        assertThat(projectFoo.modelResult(), SmithyMatchers.hasValue(SmithyMatchers.hasShapeWithId("com.foo#Foo")));
        assertThat(projectFoo.modelResult(), SmithyMatchers.hasValue(SmithyMatchers.hasShapeWithId("com.foo#Bar")));
        assertThat(projectBar.modelResult(), SmithyMatchers.hasValue(SmithyMatchers.hasShapeWithId("com.bar#Bar")));
    }

    @Test
    public void multiRootChangingBuildFile() throws Exception {
        TestWorkspace workspaceFoo = TestWorkspace.builder()
                .withPath("foo")
                .withSourceDir(new TestWorkspace.Dir()
                        .withPath("model")
                        .withSourceFile("main.smithy", ""))
                .build();
        TestWorkspace workspaceBar = TestWorkspace.builder()
                .withPath("bar")
                .withSourceDir(new TestWorkspace.Dir()
                        .withPath("model")
                        .withSourceFile("main.smithy", ""))
                .build();

        SmithyLanguageServer server = initFromWorkspaces(workspaceFoo, workspaceBar);

        String newFilename = "other.smithy";
        String newText = """
                $version: "2"
                namespace com.other
                structure Other {}
                """;
        workspaceBar.addModel(newFilename, newText);
        String newUri = workspaceBar.getUri(newFilename);

        server.didOpen(RequestBuilders.didOpen()
                .uri(newUri)
                .text(newText)
                .build());

        List<String> updatedSources = new ArrayList<>(workspaceBar.getConfig().getSources());
        updatedSources.add(newFilename);
        workspaceBar.updateConfig(workspaceBar.getConfig().toBuilder()
                .sources(updatedSources)
                .build());

        server.didOpen(RequestBuilders.didOpen()
                .uri(workspaceFoo.getUri("model/main.smithy"))
                .build());
        server.didChange(RequestBuilders.didChange()
                .uri(workspaceFoo.getUri("model/main.smithy"))
                .text("""
                        $version: "2"
                        namespace com.foo
                        structure Foo {}
                        """)
                .range(LspAdapter.origin())
                .build());

        server.didChangeWatchedFiles(RequestBuilders.didChangeWatchedFiles()
                .event(workspaceBar.getUri("smithy-build.json"), FileChangeType.Changed)
                .build());

        server.didOpen(RequestBuilders.didOpen()
                .uri(workspaceBar.getUri("model/main.smithy"))
                .build());
        server.didChange(RequestBuilders.didChange()
                .uri(workspaceBar.getUri("model/main.smithy"))
                .text("""
                        $version: "2"
                        namespace com.bar
                        structure Bar {
                            other: com.other#Other
                        }
                        """)
                .range(LspAdapter.origin())
                .build());

        server.getState().lifecycleTasks().waitForAllTasks();

        assertThat(server.getState().findProjectAndFile(newUri), notNullValue());
        assertThat(server.getState().findProjectAndFile(workspaceBar.getUri("model/main.smithy")), notNullValue());
        assertThat(server.getState().findProjectAndFile(workspaceFoo.getUri("model/main.smithy")), notNullValue());

        Project projectFoo = server.getState().findProjectByRoot(workspaceFoo.getName());
        Project projectBar = server.getState().findProjectByRoot(workspaceBar.getName());

        assertThat(projectFoo.getAllSmithyFilePaths(), hasItem(endsWith("main.smithy")));
        assertThat(projectBar.getAllSmithyFilePaths(), hasItem(endsWith("main.smithy")));
        assertThat(projectBar.getAllSmithyFilePaths(), hasItem(endsWith("other.smithy")));

        assertThat(projectFoo.modelResult(), hasValue(hasShapeWithId("com.foo#Foo")));
        assertThat(projectBar.modelResult(), hasValue(hasShapeWithId("com.bar#Bar")));
        assertThat(projectBar.modelResult(), hasValue(hasShapeWithId("com.bar#Bar$other")));
        assertThat(projectBar.modelResult(), hasValue(hasShapeWithId("com.other#Other")));
    }

    @Test
    public void publishesDiagnosticsOfEditWhenOtherProjectBuildFileChanges() throws Exception {
        assertPublishesDiagnosticsOfEditWhenOtherProjectReloads((server, workspaceBar) -> {
            server.didChangeWatchedFiles(RequestBuilders.didChangeWatchedFiles()
                    .event(workspaceBar.getUri("smithy-build.json"), FileChangeType.Changed)
                    .build());
        });
    }

    @Test
    public void publishesDiagnosticsOfEditWhenOtherProjectBuildFileIsSaved() throws Exception {
        assertPublishesDiagnosticsOfEditWhenOtherProjectReloads((server, workspaceBar) -> {
            String buildFileUri = workspaceBar.getUri("smithy-build.json");
            server.didOpen(RequestBuilders.didOpen()
                    .uri(buildFileUri)
                    .text(Files.readString(workspaceBar.getRoot().resolve("smithy-build.json")))
                    .build());
            server.didSave(RequestBuilders.didSave()
                    .uri(buildFileUri)
                    .build());
        });
    }

    @Test
    public void publishesDiagnosticsOfEditWhenProjectIsCreated() throws Exception {
        assertPublishesDiagnosticsOfEditWhenOtherProjectReloads((server, workspaceBar) -> {
            Path buildFile = workspaceBar.getRoot().resolve("baz/smithy-build.json");
            Files.createDirectories(buildFile.getParent());
            Files.writeString(buildFile, "{\"version\": \"1.0\"}");
            server.didChangeWatchedFiles(RequestBuilders.didChangeWatchedFiles()
                    .event(buildFile.toUri().toString(), FileChangeType.Created)
                    .build());
        });
    }

    @Test
    public void publishesDiagnosticsOfEditWhenWorkspaceFolderIsAdded() throws Exception {
        TestWorkspace workspaceBaz = TestWorkspace.emptyWithDirSource();
        assertPublishesDiagnosticsOfEditWhenOtherProjectReloads((server, workspaceBar) -> {
            server.didChangeWorkspaceFolders(RequestBuilders.didChangeWorkspaceFolders()
                    .added(workspaceBaz.getRoot().toUri().toString(), workspaceBaz.getName())
                    .build());
        });
    }

    @Test
    public void editOfDetachedFileDoesNotPublishDiagnosticsAfterItJoinsProject() throws Exception {
        TestWorkspace workspace = TestWorkspace.emptyWithNoConfig("test");
        String fooModel = """
                $version: "2"
                namespace com.foo
                structure Foo {}
                """;
        workspace.addModel("foo.smithy", fooModel);
        StubClient client = new StubClient();
        SmithyLanguageServer server = new SmithyLanguageServer();
        server.connect(client);
        server.initialize(RequestBuilders.initialize()
                .workspaceFolder(workspace.getRoot().toUri().toString(), workspace.getName())
                .build()).get();
        String uri = workspace.getUri("foo.smithy");
        server.didOpen(RequestBuilders.didOpen().uri(uri).text(fooModel).build());
        server.getState().lifecycleTasks().waitForAllTasks();

        server.didChange(RequestBuilders.didChange()
                .uri(uri)
                .text(fooModel.replace("structure Foo {}", "structure Foo { bar: String }"))
                .build());
        workspace.addModel("smithy-build.json", """
                {"version": "1.0", "sources": ["foo.smithy"]}""");
        server.didChangeWatchedFiles(RequestBuilders.didChangeWatchedFiles()
                .event(workspace.getUri("smithy-build.json"), FileChangeType.Created)
                .build());
        server.getState().lifecycleTasks().waitForAllTasks();
        server.getState().lifecycleTasks().waitForAllRebuilds();

        assertManagedMatches(server, uri, Project.Type.NORMAL, workspace.getRoot());
        assertThat(lastDiagnostics(client, uri), not(hasItem(diagnosticWithMessage(containsString("attached")))));
    }

    @Test
    public void editOfDetachedFileDoesNotPublishDiagnosticsAfterUnrelatedReloadAndJoiningProject()
            throws Exception {
        TestWorkspace workspace = TestWorkspace.emptyWithNoConfig("test");
        TestWorkspace workspaceBar = TestWorkspace.builder()
                .withRoot(workspace.getRoot())
                .withPath("bar")
                .withSourceFile("bar.smithy", "")
                .build();
        String fooModel = """
                $version: "2"
                namespace com.foo
                structure Foo {}
                """;
        workspace.addModel("foo.smithy", fooModel);
        StubClient client = new StubClient();
        SmithyLanguageServer server = new SmithyLanguageServer();
        server.connect(client);
        server.initialize(RequestBuilders.initialize()
                .workspaceFolder(workspace.getRoot().toUri().toString(), workspace.getName())
                .build()).get();
        String uri = workspace.getUri("foo.smithy");
        server.didOpen(RequestBuilders.didOpen().uri(uri).text(fooModel).build());
        server.getState().lifecycleTasks().waitForAllTasks();

        server.didChange(RequestBuilders.didChange()
                .uri(uri)
                .text(fooModel.replace("structure Foo {}", "structure Foo { bar: String }"))
                .build());
        server.didChangeWatchedFiles(RequestBuilders.didChangeWatchedFiles()
                .event(workspaceBar.getUri("smithy-build.json"), FileChangeType.Changed)
                .build());
        workspace.addModel("smithy-build.json", """
                {"version": "1.0", "sources": ["foo.smithy"]}""");
        server.didChangeWatchedFiles(RequestBuilders.didChangeWatchedFiles()
                .event(workspace.getUri("smithy-build.json"), FileChangeType.Created)
                .build());
        server.getState().lifecycleTasks().waitForAllTasks();
        server.getState().lifecycleTasks().waitForAllRebuilds();

        assertManagedMatches(server, uri, Project.Type.NORMAL, workspace.getRoot());
        assertThat(lastDiagnostics(client, uri), not(hasItem(diagnosticWithMessage(containsString("attached")))));
    }

    private interface OtherProjectReload {
        void reload(SmithyLanguageServer server, TestWorkspace workspaceBar) throws Exception;
    }

    private static void assertPublishesDiagnosticsOfEditWhenOtherProjectReloads(OtherProjectReload reload)
            throws Exception {
        String fooModel = """
                $version: "2"
                namespace com.foo
                structure Foo {}
                """;
        TestWorkspace workspaceFoo = TestWorkspace.builder()
                .withPath("foo")
                .withSourceFile("main.smithy", fooModel)
                .build();
        TestWorkspace workspaceBar = TestWorkspace.builder()
                .withPath("bar")
                .withSourceFile("main.smithy", "")
                .build();
        StubClient client = new StubClient();
        SmithyLanguageServer server = new SmithyLanguageServer();
        server.connect(client);
        server.initialize(RequestBuilders.initialize()
                .workspaceFolder(workspaceFoo.getRoot().toUri().toString(), workspaceFoo.getName())
                .workspaceFolder(workspaceBar.getRoot().toUri().toString(), workspaceBar.getName())
                .build()).get();
        String uri = workspaceFoo.getUri("main.smithy");
        server.didOpen(RequestBuilders.didOpen().uri(uri).text(fooModel).build());
        server.getState().lifecycleTasks().waitForAllTasks();

        server.didChange(RequestBuilders.didChange()
                .uri(uri)
                .text(fooModel.replace("structure Foo {}", "structure Foo {"))
                .build());
        reload.reload(server, workspaceBar);
        server.getState().lifecycleTasks().waitForAllTasks();
        server.getState().lifecycleTasks().waitForAllRebuilds();

        assertThat(lastDiagnostics(client, uri), hasItem(diagnosticWithMessage(containsString("Syntax error"))));
    }

    @Test
    public void addingWorkspaceFolder() throws Exception {
        String fooModel = """
                        $version: "2"
                        namespace com.foo
                        structure Foo {}
                        """;
        TestWorkspace workspaceFoo = TestWorkspace.builder()
                .withPath("foo")
                .withSourceFile("foo.smithy", fooModel)
                .build();

        SmithyLanguageServer server = initFromWorkspace(workspaceFoo);

        String barModel = """
                        $version: "2"
                        namespace com.bar
                        structure Bar {}
                        """;
        TestWorkspace workspaceBar = TestWorkspace.builder()
                .withPath("bar")
                .withSourceFile("bar.smithy", barModel)
                .build();

        server.didOpen(RequestBuilders.didOpen()
                .uri(workspaceFoo.getUri("foo.smithy"))
                .text(fooModel)
                .build());

        server.didChangeWorkspaceFolders(RequestBuilders.didChangeWorkspaceFolders()
                .added(workspaceBar.getRoot().toUri().toString(), "bar")
                .build());

        server.didOpen(RequestBuilders.didOpen()
                .uri(workspaceBar.getUri("bar.smithy"))
                .text(barModel)
                .build());

        server.getState().lifecycleTasks().waitForAllTasks();

        assertManagedMatches(server, workspaceFoo.getUri("foo.smithy"), Project.Type.NORMAL, workspaceFoo.getRoot());
        assertManagedMatches(server, workspaceBar.getUri("bar.smithy"), Project.Type.NORMAL, workspaceBar.getRoot());

        Project projectFoo = server.getState().findProjectByRoot(workspaceFoo.getName());
        Project projectBar = server.getState().findProjectByRoot(workspaceBar.getName());

        assertThat(projectFoo.getAllSmithyFilePaths(), hasItem(endsWith("foo.smithy")));
        assertThat(projectBar.getAllSmithyFilePaths(), hasItem(endsWith("bar.smithy")));

        assertThat(projectFoo.modelResult(), SmithyMatchers.hasValue(SmithyMatchers.hasShapeWithId("com.foo#Foo")));
        assertThat(projectBar.modelResult(), SmithyMatchers.hasValue(SmithyMatchers.hasShapeWithId("com.bar#Bar")));
    }

    @Test
    public void removingWorkspaceFolder() {
        String fooModel = """
                        $version: "2"
                        namespace com.foo
                        structure Foo {}
                        """;
        TestWorkspace workspaceFoo = TestWorkspace.builder()
                .withPath("foo")
                .withSourceFile("foo.smithy", fooModel)
                .build();

        String barModel = """
                        $version: "2"
                        namespace com.bar
                        structure Bar {}
                        """;
        TestWorkspace workspaceBar = TestWorkspace.builder()
                .withPath("bar")
                .withSourceFile("bar.smithy", barModel)
                .build();

        SmithyLanguageServer server = initFromWorkspaces(workspaceFoo, workspaceBar);

        String fooUri = workspaceFoo.getUri("foo.smithy");
        server.didOpen(RequestBuilders.didOpen()
                .uri(fooUri)
                .text(fooModel)
                .build());

        String barUri = workspaceBar.getUri("bar.smithy");
        server.didOpen(RequestBuilders.didOpen()
                .uri(barUri)
                .text(barModel)
                .build());

        server.didChangeWorkspaceFolders(RequestBuilders.didChangeWorkspaceFolders()
                .removed(workspaceBar.getRoot().toUri().toString(), "bar")
                .build());

        assertManagedMatches(server, fooUri, Project.Type.NORMAL, workspaceFoo.getRoot());
        assertManagedMatches(server, barUri, Project.Type.DETACHED, barUri);

        Project projectFoo = server.getState().findProjectByRoot(workspaceFoo.getName());
        Project projectBar = server.getState().findProjectByRoot(barUri);

        assertThat(projectFoo.getAllSmithyFilePaths(), hasItem(endsWith("foo.smithy")));
        assertThat(projectBar.getAllSmithyFilePaths(), hasItem(endsWith("bar.smithy")));

        assertThat(projectFoo.modelResult(), hasValue(hasShapeWithId("com.foo#Foo")));
        assertThat(projectBar.modelResult(), hasValue(hasShapeWithId("com.bar#Bar")));
    }

    @Test
    public void singleWorkspaceMultiRoot() throws Exception {
        Path root = Files.createTempDirectory("test");
        root.toFile().deleteOnExit();

        String fooModel = """
                        $version: "2"
                        namespace com.foo
                        structure Foo {}
                        """;
        TestWorkspace workspaceFoo = TestWorkspace.builder()
                .withRoot(root)
                .withPath("foo")
                .withSourceFile("foo.smithy", fooModel)
                .build();

        String barModel = """
                        $version: "2"
                        namespace com.bar
                        structure Bar {}
                        """;
        TestWorkspace workspaceBar = TestWorkspace.builder()
                .withRoot(root)
                .withPath("bar")
                .withSourceFile("bar.smithy", barModel)
                .build();

        SmithyLanguageServer server = initFromRoot(root);

        assertThat(server.getState().findProjectByRoot(workspaceFoo.getName()), notNullValue());
        assertThat(server.getState().findProjectByRoot(workspaceBar.getName()), notNullValue());
        assertThat(server.getState().workspacePaths(), contains(root));
    }

    @Test
    public void addingRootsToWorkspace() throws Exception {
        Path root = Files.createTempDirectory("test");
        root.toFile().deleteOnExit();

        SmithyLanguageServer server = initFromRoot(root);

        String fooModel = """
                        $version: "2"
                        namespace com.foo
                        structure Foo {}
                        """;
        TestWorkspace workspaceFoo = TestWorkspace.builder()
                .withRoot(root)
                .withPath("foo")
                .withSourceFile("foo.smithy", fooModel)
                .build();

        String barModel = """
                        $version: "2"
                        namespace com.bar
                        structure Bar {}
                        """;
        TestWorkspace workspaceBar = TestWorkspace.builder()
                .withRoot(root)
                .withPath("bar")
                .withSourceFile("bar.smithy", barModel)
                .build();

        server.didChangeWatchedFiles(RequestBuilders.didChangeWatchedFiles()
                .event(workspaceFoo.getUri("smithy-build.json"), FileChangeType.Created)
                .event(workspaceBar.getUri("smithy-build.json"), FileChangeType.Created)
                .build());

        assertThat(server.getState().workspacePaths(), contains(root));
        assertThat(server.getState().findProjectByRoot(workspaceFoo.getName()), notNullValue());
        assertThat(server.getState().findProjectByRoot(workspaceBar.getName()), notNullValue());
    }

    @Test
    public void removingRootsFromWorkspace() throws Exception {
        Path root = Files.createTempDirectory("test");
        root.toFile().deleteOnExit();

        String fooModel = """
                        $version: "2"
                        namespace com.foo
                        structure Foo {}
                        """;
        TestWorkspace workspaceFoo = TestWorkspace.builder()
                .withRoot(root)
                .withPath("foo")
                .withSourceFile("foo.smithy", fooModel)
                .build();

        String barModel = """
                        $version: "2"
                        namespace com.bar
                        structure Bar {}
                        """;
        TestWorkspace workspaceBar = TestWorkspace.builder()
                .withRoot(root)
                .withPath("bar")
                .withSourceFile("bar.smithy", barModel)
                .build();

        SmithyLanguageServer server = initFromRoot(root);

        assertThat(server.getState().workspacePaths(), contains(root));
        assertThat(server.getState().findProjectByRoot(workspaceFoo.getName()), notNullValue());
        assertThat(server.getState().findProjectByRoot(workspaceBar.getName()), notNullValue());

        workspaceFoo.deleteModel("smithy-build.json");

        server.didChangeWatchedFiles(RequestBuilders.didChangeWatchedFiles()
                .event(workspaceFoo.getUri("smithy-build.json"), FileChangeType.Deleted)
                .build());

        assertThat(server.getState().workspacePaths(), contains(root));
        assertThat(server.getState().findProjectByRoot(workspaceFoo.getName()), nullValue());
        assertThat(server.getState().findProjectByRoot(workspaceBar.getName()), notNullValue());
    }

    @Test
    public void addingConfigFile() throws Exception {
        Path root = Files.createTempDirectory("test");
        root.toFile().deleteOnExit();

        String fooModel = """
                        $version: "2"
                        namespace com.foo
                        structure Foo {}
                        """;
        TestWorkspace workspaceFoo = TestWorkspace.builder()
                .withRoot(root)
                .withPath("foo")
                .withSourceFile("foo.smithy", fooModel)
                .build();

        String barModel = """
                        $version: "2"
                        namespace com.bar
                        structure Bar {}
                        """;
        TestWorkspace workspaceBar = TestWorkspace.builder()
                .withRoot(root)
                .withPath("bar")
                .withSourceFile("bar.smithy", barModel)
                .build();

        SmithyLanguageServer server = initFromRoot(root);

        String fooUri = workspaceFoo.getUri("foo.smithy");
        server.didOpen(RequestBuilders.didOpen()
                .uri(fooUri)
                .text(fooModel)
                .build());

        String barUri = workspaceBar.getUri("bar.smithy");
        server.didOpen(RequestBuilders.didOpen()
                .uri(barUri)
                .text(barModel)
                .build());

        String bazModel = """
                        $version: "2"
                        namespace com.baz
                        structure Baz {}
                        """;
        workspaceFoo.addModel("baz.smithy", bazModel);
        String bazUri = workspaceFoo.getUri("baz.smithy");
        server.didOpen(RequestBuilders.didOpen()
                .uri(bazUri)
                .text(bazModel)
                .build());

        assertThat(server.getState().workspacePaths(), contains(root));
        assertManagedMatches(server, fooUri, Project.Type.NORMAL, workspaceFoo.getRoot());
        assertManagedMatches(server, barUri, Project.Type.NORMAL, workspaceBar.getRoot());
        assertManagedMatches(server, bazUri, Project.Type.DETACHED, bazUri);

        workspaceFoo.addModel(".smithy-project.json", """
                {
                    "sources": ["baz.smithy"]
                }""");
        server.didChangeWatchedFiles(RequestBuilders.didChangeWatchedFiles()
                .event(workspaceFoo.getUri(".smithy-project.json"), FileChangeType.Created)
                .build());

        assertManagedMatches(server, fooUri, Project.Type.NORMAL, workspaceFoo.getRoot());
        assertManagedMatches(server, barUri, Project.Type.NORMAL, workspaceBar.getRoot());
        assertManagedMatches(server, bazUri, Project.Type.NORMAL, workspaceFoo.getRoot());
    }

    @Test
    public void removingConfigFile() throws Exception {
        Path root = Files.createTempDirectory("test");
        root.toFile().deleteOnExit();

        String fooModel = """
                        $version: "2"
                        namespace com.foo
                        structure Foo {}
                        """;
        TestWorkspace workspaceFoo = TestWorkspace.builder()
                .withRoot(root)
                .withPath("foo")
                .withSourceFile("foo.smithy", fooModel)
                .build();
        String bazModel = """
                        $version: "2"
                        namespace com.baz
                        structure Baz {}
                        """;
        workspaceFoo.addModel("baz.smithy", bazModel);
        workspaceFoo.addModel(".smithy-project.json", """
                {
                    "sources": ["baz.smithy"]
                }""");

        String barModel = """
                        $version: "2"
                        namespace com.bar
                        structure Bar {}
                        """;
        TestWorkspace workspaceBar = TestWorkspace.builder()
                .withRoot(root)
                .withPath("bar")
                .withSourceFile("bar.smithy", barModel)
                .build();

        SmithyLanguageServer server = initFromRoot(root);

        String fooUri = workspaceFoo.getUri("foo.smithy");
        server.didOpen(RequestBuilders.didOpen()
                .uri(fooUri)
                .text(fooModel)
                .build());

        String barUri = workspaceBar.getUri("bar.smithy");
        server.didOpen(RequestBuilders.didOpen()
                .uri(barUri)
                .text(barModel)
                .build());

        String bazUri = workspaceFoo.getUri("baz.smithy");
        server.didOpen(RequestBuilders.didOpen()
                .uri(bazUri)
                .text(bazModel)
                .build());

        assertThat(server.getState().workspacePaths(), contains(root));
        assertManagedMatches(server, fooUri, Project.Type.NORMAL, workspaceFoo.getRoot());
        assertManagedMatches(server, barUri, Project.Type.NORMAL, workspaceBar.getRoot());
        assertManagedMatches(server, bazUri, Project.Type.NORMAL, workspaceFoo.getRoot());

        workspaceFoo.deleteModel(".smithy-project.json");
        server.didChangeWatchedFiles(RequestBuilders.didChangeWatchedFiles()
                .event(workspaceFoo.getUri(".smithy-project.json"), FileChangeType.Deleted)
                .build());

        assertManagedMatches(server, fooUri, Project.Type.NORMAL, workspaceFoo.getRoot());
        assertManagedMatches(server, barUri, Project.Type.NORMAL, workspaceBar.getRoot());
        assertManagedMatches(server, bazUri, Project.Type.DETACHED, bazUri);
    }

    @Test
    public void tracksJsonFiles() {
        TestWorkspace workspace = TestWorkspace.emptyWithDirSource();
        workspace.addModel("model/main.json","""
                {
                    "smithy": "2.0",
                    "shapes": {
                        "com.foo#Foo": {
                            "type": "structure"
                        }
                    }
                }
                """);
        SmithyLanguageServer server = initFromWorkspaces(workspace);

        Project project = server.getState().findProjectByRoot(workspace.getName());
        assertThat(project.modelResult(), hasValue(hasShapeWithId("com.foo#Foo")));
    }

    @Test
    public void tracksBuildFileChanges() {
        TestWorkspace workspace = TestWorkspace.emptyWithDirSource();
        SmithyLanguageServer server = initFromWorkspaces(workspace);

        String smithyBuildJson = workspace.readFile("smithy-build.json");
        String uri = workspace.getUri("smithy-build.json");

        server.didOpen(RequestBuilders.didOpen()
                .uri(uri)
                .text(smithyBuildJson)
                .build());

        assertManagedMatches(server, uri, Project.Type.NORMAL, workspace.getRoot());
        assertThat(server.getState().getManagedDocument(uri).copyText(), equalTo(smithyBuildJson));

        String updatedSmithyBuildJson = """
                {
                    "version": "1.0",
                    "sources": ["foo.smithy"]
                }
                """;
        server.didChange(RequestBuilders.didChange()
                .uri(uri)
                .text(updatedSmithyBuildJson)
                .build());
        assertThat(server.getState().getManagedDocument(uri).copyText(), equalTo(updatedSmithyBuildJson));

        server.didSave(RequestBuilders.didSave()
                .uri(uri)
                .build());
        server.didClose(RequestBuilders.didClose()
                .uri(uri)
                .build());

        assertThat(server.getState().findManaged(uri), nullValue());
    }

    @Test
    public void reloadsProjectOnBuildFileSave() {
        TestWorkspace workspace = TestWorkspace.emptyWithDirSource();
        SmithyLanguageServer server = initFromWorkspaces(workspace);

        String buildJson = workspace.readFile("smithy-build.json");
        String buildJsonUri = workspace.getUri("smithy-build.json");

        server.didOpen(RequestBuilders.didOpen()
                .uri(buildJsonUri)
                .text(buildJson)
                .build());

        String model = """
                namespace com.foo
                string Foo
                """;
        workspace.addModel("foo.smithy", model);
        String fooUri = workspace.getUri("foo.smithy");
        server.didOpen(RequestBuilders.didOpen()
                .uri(fooUri)
                .text(model)
                .build());

        assertManagedMatches(server, fooUri, Project.Type.DETACHED, fooUri);

        String updatedBuildJson = """
                {
                    "version": "1.0",
                    "sources": ["foo.smithy"]
                }
                """;
        server.didChange(RequestBuilders.didChange()
                .uri(buildJsonUri)
                .text(updatedBuildJson)
                .build());
        server.didSave(RequestBuilders.didSave()
                .uri(buildJsonUri)
                .build());

        assertManagedMatches(server, fooUri, Project.Type.NORMAL, workspace.getRoot());
    }

    @Test
    public void reregistersSmithyFileWatchersOnBuildFileSave() {
        TestWorkspace workspace = TestWorkspace.builder()
                .withSourceDir(TestWorkspace.dir()
                        .withPath("model")
                        .withSourceFile("main.smithy", "namespace com.foo\n"))
                .withSourceDir(TestWorkspace.dir()
                        .withPath("extra")
                        .withSourceFile("extra.smithy", "namespace com.bar\n"))
                .withConfig(SmithyBuildConfig.builder()
                        .version("1")
                        .sources(List.of("model"))
                        .build())
                .build();
        StubClient client = new StubClient();
        SmithyLanguageServer server = initFromWorkspace(workspace, client);
        server.initialized(new InitializedParams());

        String buildJsonUri = workspace.getUri("smithy-build.json");
        server.didOpen(RequestBuilders.didOpen()
                .uri(buildJsonUri)
                .text(workspace.readFile("smithy-build.json"))
                .build());

        List<String> globsBeforeSave = client.registrations.stream()
                .flatMap(params -> params.getRegistrations().stream())
                .filter(registration -> registration.getId().equals("WatchSmithyFiles"))
                .flatMap(registration -> ((DidChangeWatchedFilesRegistrationOptions) registration
                        .getRegisterOptions()).getWatchers().stream())
                .map(watcher -> watcher.getGlobPattern().getLeft())
                .toList();
        assertThat(globsBeforeSave, hasItem(containsString("model")));
        assertThat(globsBeforeSave, not(hasItem(containsString("extra"))));

        client.clear();
        server.didChange(RequestBuilders.didChange()
                .uri(buildJsonUri)
                .text("""
                        {
                            "version": "1.0",
                            "sources": ["model", "extra"]
                        }
                        """)
                .build());
        server.didSave(RequestBuilders.didSave()
                .uri(buildJsonUri)
                .build());

        assertThat(client.capabilityRequests, contains(
                instanceOf(UnregistrationParams.class),
                instanceOf(RegistrationParams.class)));
        List<String> unregisteredIds = client.unregistrations.stream()
                .flatMap(params -> params.getUnregisterations().stream())
                .map(Unregistration::getId)
                .toList();
        assertThat(unregisteredIds, contains("WatchSmithyFiles"));

        List<Registration> registrations = client.registrations.stream()
                .flatMap(params -> params.getRegistrations().stream())
                .toList();
        assertThat(registrations, hasSize(1));
        assertThat(registrations.getFirst().getId(), equalTo("WatchSmithyFiles"));
        List<String> globsAfterSave = ((DidChangeWatchedFilesRegistrationOptions) registrations.getFirst()
                .getRegisterOptions()).getWatchers().stream()
                .map(watcher -> watcher.getGlobPattern().getLeft())
                .toList();
        assertThat(globsAfterSave, hasItem(containsString("extra")));
    }

    @Test
    public void watchesBuildFilesForChanges() {
        TestWorkspace workspace = TestWorkspace.emptyWithDirSource();
        StubClient client = new StubClient();
        SmithyLanguageServer server = initFromWorkspace(workspace, client);
        server.initialized(new InitializedParams());

        List<Integer> buildFileWatchKinds = client.registrations.stream()
                .flatMap(params -> params.getRegistrations().stream())
                .filter(registration -> registration.getId().equals("WatchSmithyBuildFiles"))
                .flatMap(registration -> ((DidChangeWatchedFilesRegistrationOptions) registration
                        .getRegisterOptions()).getWatchers().stream())
                .map(FileSystemWatcher::getKind)
                .toList();
        assertThat(buildFileWatchKinds, not(empty()));
        assertThat(buildFileWatchKinds, everyItem(equalTo(WatchKind.Create | WatchKind.Change | WatchKind.Delete)));
    }

    @Test
    public void buildFileChangeFromSaveDoesNotReloadAgain() {
        TestWorkspace workspace = TestWorkspace.builder()
                .withSourceDir(TestWorkspace.dir()
                        .withPath("model")
                        .withSourceFile("main.smithy", "namespace com.foo\n"))
                .withSourceDir(TestWorkspace.dir()
                        .withPath("extra")
                        .withSourceFile("extra.smithy", "namespace com.bar\n"))
                .withConfig(SmithyBuildConfig.builder()
                        .version("1")
                        .sources(List.of("model"))
                        .build())
                .build();
        SmithyLanguageServer server = initFromWorkspace(workspace);
        String buildJsonUri = workspace.getUri("smithy-build.json");
        server.didOpen(RequestBuilders.didOpen()
                .uri(buildJsonUri)
                .text(workspace.readFile("smithy-build.json"))
                .build());

        workspace.updateConfig(workspace.getConfig().toBuilder().sources(List.of("model", "extra")).build());
        server.didChange(RequestBuilders.didChange()
                .uri(buildJsonUri)
                .text(workspace.readFile("smithy-build.json"))
                .build());
        server.didSave(RequestBuilders.didSave()
                .uri(buildJsonUri)
                .build());
        Project savedProject = server.getState().findProjectByRoot(workspace.getName());

        server.didChangeWatchedFiles(RequestBuilders.didChangeWatchedFiles()
                .event(buildJsonUri, FileChangeType.Changed)
                .build());

        assertThat(server.getState().findProjectByRoot(workspace.getName()), sameInstance(savedProject));
    }

    @Test
    public void buildFileChangeFromSaveDoesNotLoadLaterUnsavedEdits() {
        TestWorkspace workspace = TestWorkspace.builder()
                .withSourceDir(TestWorkspace.dir()
                        .withPath("model")
                        .withSourceFile("main.smithy", "namespace com.foo\n"))
                .withSourceDir(TestWorkspace.dir()
                        .withPath("extra")
                        .withSourceFile("extra.smithy", "namespace com.bar\n"))
                .withConfig(SmithyBuildConfig.builder()
                        .version("1")
                        .sources(List.of("model"))
                        .build())
                .build();
        SmithyLanguageServer server = initFromWorkspace(workspace);
        String buildJsonUri = workspace.getUri("smithy-build.json");
        String unsavedText = workspace.readFile("smithy-build.json");
        server.didOpen(RequestBuilders.didOpen()
                .uri(buildJsonUri)
                .text(unsavedText)
                .build());

        workspace.updateConfig(workspace.getConfig().toBuilder().sources(List.of("model", "extra")).build());
        server.didChange(RequestBuilders.didChange()
                .uri(buildJsonUri)
                .text(workspace.readFile("smithy-build.json"))
                .build());
        server.didSave(RequestBuilders.didSave()
                .uri(buildJsonUri)
                .build());
        server.didChange(RequestBuilders.didChange()
                .uri(buildJsonUri)
                .text(unsavedText)
                .build());
        server.didChangeWatchedFiles(RequestBuilders.didChangeWatchedFiles()
                .event(buildJsonUri, FileChangeType.Changed)
                .build());

        Project project = server.getState().findProjectByRoot(workspace.getName());
        assertThat(project.getAllSmithyFilePaths(), hasItem(endsWith("extra.smithy")));
    }

    @Test
    public void reloadsWhenOpenBuildFileChangesOnDisk() {
        TestWorkspace workspace = TestWorkspace.builder()
                .withSourceDir(TestWorkspace.dir()
                        .withPath("model")
                        .withSourceFile("main.smithy", "namespace com.foo\n"))
                .withSourceDir(TestWorkspace.dir()
                        .withPath("extra")
                        .withSourceFile("extra.smithy", "namespace com.bar\n"))
                .withConfig(SmithyBuildConfig.builder()
                        .version("1")
                        .sources(List.of("model"))
                        .build())
                .build();
        SmithyLanguageServer server = initFromWorkspace(workspace);
        String buildJsonUri = workspace.getUri("smithy-build.json");
        server.didOpen(RequestBuilders.didOpen()
                .uri(buildJsonUri)
                .text(workspace.readFile("smithy-build.json"))
                .build());

        // Like git checkout with the file open: the client reloads the clean buffer, which sends
        // only didChange, and the watcher reports the change
        workspace.updateConfig(workspace.getConfig().toBuilder().sources(List.of("model", "extra")).build());
        server.didChange(RequestBuilders.didChange()
                .uri(buildJsonUri)
                .text(workspace.readFile("smithy-build.json"))
                .build());
        server.didChangeWatchedFiles(RequestBuilders.didChangeWatchedFiles()
                .event(buildJsonUri, FileChangeType.Changed)
                .build());

        Project project = server.getState().findProjectByRoot(workspace.getName());
        assertThat(project.getAllSmithyFilePaths(), hasItem(endsWith("extra.smithy")));
    }

    @Test
    public void reloadsWhenOpenBuildFileChangesOnDiskAndChangedEventComesFirst() {
        TestWorkspace workspace = TestWorkspace.builder()
                .withSourceDir(TestWorkspace.dir()
                        .withPath("model")
                        .withSourceFile("main.smithy", "namespace com.foo\n"))
                .withSourceDir(TestWorkspace.dir()
                        .withPath("extra")
                        .withSourceFile("extra.smithy", "namespace com.bar\n"))
                .withConfig(SmithyBuildConfig.builder()
                        .version("1")
                        .sources(List.of("model"))
                        .build())
                .build();
        SmithyLanguageServer server = initFromWorkspace(workspace);
        String buildJsonUri = workspace.getUri("smithy-build.json");
        server.didOpen(RequestBuilders.didOpen()
                .uri(buildJsonUri)
                .text(workspace.readFile("smithy-build.json"))
                .build());

        // The watcher reports the change before the client reloads the clean buffer, so the
        // Changed event's reload reads the old buffer
        workspace.updateConfig(workspace.getConfig().toBuilder().sources(List.of("model", "extra")).build());
        server.didChangeWatchedFiles(RequestBuilders.didChangeWatchedFiles()
                .event(buildJsonUri, FileChangeType.Changed)
                .build());
        server.didChange(RequestBuilders.didChange()
                .uri(buildJsonUri)
                .text(workspace.readFile("smithy-build.json"))
                .build());

        Project project = server.getState().findProjectByRoot(workspace.getName());
        assertThat(project.getAllSmithyFilePaths(), hasItem(endsWith("extra.smithy")));
    }

    @Test
    public void registersWatchersForNewSourcesWhenChangedEventComesBeforeDidChange() {
        TestWorkspace workspace = TestWorkspace.builder()
                .withSourceDir(TestWorkspace.dir()
                        .withPath("model")
                        .withSourceFile("main.smithy", "namespace com.foo\n"))
                .withSourceDir(TestWorkspace.dir()
                        .withPath("extra")
                        .withSourceFile("extra.smithy", "namespace com.bar\n"))
                .withConfig(SmithyBuildConfig.builder()
                        .version("1")
                        .sources(List.of("model"))
                        .build())
                .build();
        StubClient client = new StubClient();
        SmithyLanguageServer server = initFromWorkspace(workspace, client);
        server.initialized(new InitializedParams());
        String buildJsonUri = workspace.getUri("smithy-build.json");
        server.didOpen(RequestBuilders.didOpen()
                .uri(buildJsonUri)
                .text(workspace.readFile("smithy-build.json"))
                .build());

        workspace.updateConfig(workspace.getConfig().toBuilder().sources(List.of("model", "extra")).build());
        server.didChangeWatchedFiles(RequestBuilders.didChangeWatchedFiles()
                .event(buildJsonUri, FileChangeType.Changed)
                .build());
        client.clear();
        server.didChange(RequestBuilders.didChange()
                .uri(buildJsonUri)
                .text(workspace.readFile("smithy-build.json"))
                .build());

        assertThat(client.capabilityRequests, contains(
                instanceOf(UnregistrationParams.class),
                instanceOf(RegistrationParams.class)));
        List<String> globs = client.registrations.stream()
                .flatMap(params -> params.getRegistrations().stream())
                .filter(registration -> registration.getId().equals("WatchSmithyFiles"))
                .flatMap(registration -> ((DidChangeWatchedFilesRegistrationOptions) registration
                        .getRegisterOptions()).getWatchers().stream())
                .map(watcher -> watcher.getGlobPattern().getLeft())
                .toList();
        assertThat(globs, hasItem(containsString("extra")));
    }

    @Test
    public void sendsDiagnosticsOfNewlyAttachedFileWhenChangedEventComesBeforeDidChange() throws Exception {
        TestWorkspace workspace = TestWorkspace.builder()
                .withSourceDir(TestWorkspace.dir()
                        .withPath("model")
                        .withSourceFile("main.smithy", "namespace com.foo\n"))
                .withSourceDir(TestWorkspace.dir()
                        .withPath("extra")
                        .withSourceFile("extra.smithy", "$version: \"2\"\nnamespace com.bar\n"))
                .withConfig(SmithyBuildConfig.builder()
                        .version("1")
                        .sources(List.of("model"))
                        .build())
                .build();
        StubClient client = new StubClient();
        SmithyLanguageServer server = initFromWorkspace(workspace, client);
        String buildJsonUri = workspace.getUri("smithy-build.json");
        String extraUri = workspace.getUri("extra/extra.smithy");
        server.didOpen(RequestBuilders.didOpen()
                .uri(buildJsonUri)
                .text(workspace.readFile("smithy-build.json"))
                .build());
        server.didOpen(RequestBuilders.didOpen()
                .uri(extraUri)
                .text(workspace.readFile("extra/extra.smithy"))
                .build());

        workspace.updateConfig(workspace.getConfig().toBuilder().sources(List.of("model", "extra")).build());
        server.didChangeWatchedFiles(RequestBuilders.didChangeWatchedFiles()
                .event(buildJsonUri, FileChangeType.Changed)
                .build());
        server.getState().lifecycleTasks().waitForAllTasks();
        assertThat(lastDiagnostics(client, extraUri).stream().map(d -> d.getCode().getLeft()).toList(),
                hasItem(SmithyDiagnostics.DETACHED_FILE));

        server.didChange(RequestBuilders.didChange()
                .uri(buildJsonUri)
                .text(workspace.readFile("smithy-build.json"))
                .build());
        server.getState().lifecycleTasks().waitForAllTasks();

        assertThat(lastDiagnostics(client, extraUri).stream().map(d -> d.getCode().getLeft()).toList(),
                not(hasItem(SmithyDiagnostics.DETACHED_FILE)));
    }

    @Test
    public void undoingBuildFileEditDoesNotReload() {
        TestWorkspace workspace = TestWorkspace.builder()
                .withSourceDir(TestWorkspace.dir()
                        .withPath("model")
                        .withSourceFile("main.smithy", "namespace com.foo\n"))
                .withConfig(SmithyBuildConfig.builder()
                        .version("1")
                        .sources(List.of("model"))
                        .build())
                .build();
        SmithyLanguageServer server = initFromWorkspace(workspace);
        String buildJsonUri = workspace.getUri("smithy-build.json");
        String savedText = workspace.readFile("smithy-build.json");
        server.didOpen(RequestBuilders.didOpen()
                .uri(buildJsonUri)
                .text(savedText)
                .build());
        Project project = server.getState().findProjectByRoot(workspace.getName());

        server.didChange(RequestBuilders.didChange()
                .uri(buildJsonUri)
                .text("""
                        {
                            "version": "1.0",
                            "sources": ["model", "extra"]
                        }
                        """)
                .build());
        server.didChange(RequestBuilders.didChange()
                .uri(buildJsonUri)
                .text(savedText)
                .build());

        assertThat(server.getState().findProjectByRoot(workspace.getName()), sameInstance(project));
    }

    @Test
    public void reloadsProjectWhoseFirstLoadFailedWhenBuildFileChanges() {
        TestWorkspace workspace = TestWorkspace.singleModel("namespace com.foo\n");
        File buildFile = workspace.getRoot().resolve("smithy-build.json").toFile();
        SmithyLanguageServer server;
        try {
            assumeTrue(buildFile.setReadable(false), "Can't make files unreadable on this file system");
            server = initFromWorkspace(workspace);
        } finally {
            buildFile.setReadable(true);
        }
        assertThat(server.getState().findProjectByRoot(workspace.getName()).type(), equalTo(Project.Type.EMPTY));

        server.didChangeWatchedFiles(RequestBuilders.didChangeWatchedFiles()
                .event(workspace.getUri("smithy-build.json"), FileChangeType.Changed)
                .build());

        Project project = server.getState().findProjectByRoot(workspace.getName());
        assertThat(project.type(), equalTo(Project.Type.NORMAL));
        assertThat(project.getAllSmithyFilePaths(), hasItem(endsWith("main.smithy")));
    }

    @Test
    public void reloadsProjectWhoseFirstLoadFailedWhenBuildFileIsSaved() {
        TestWorkspace workspace = TestWorkspace.singleModel("namespace com.foo\n");
        File buildFile = workspace.getRoot().resolve("smithy-build.json").toFile();
        SmithyLanguageServer server;
        try {
            assumeTrue(buildFile.setReadable(false), "Can't make files unreadable on this file system");
            server = initFromWorkspace(workspace);
        } finally {
            buildFile.setReadable(true);
        }
        assertThat(server.getState().findProjectByRoot(workspace.getName()).type(), equalTo(Project.Type.EMPTY));
        String buildJsonUri = workspace.getUri("smithy-build.json");
        server.didOpen(RequestBuilders.didOpen()
                .uri(buildJsonUri)
                .text(workspace.readFile("smithy-build.json"))
                .build());
        server.didSave(RequestBuilders.didSave()
                .uri(buildJsonUri)
                .build());
        Project project = server.getState().findProjectByRoot(workspace.getName());
        assertThat(project.type(), equalTo(Project.Type.NORMAL));
        assertThat(project.getAllSmithyFilePaths(), hasItem(endsWith("main.smithy")));
        assertThat(server.getState().findManaged(buildJsonUri).project(), sameInstance(project));
    }
    @Test
    public void removesProjectWhoseFirstLoadFailedWhenBuildFileIsDeleted() throws Exception {
        TestWorkspace workspace = TestWorkspace.singleModel("namespace com.foo\n");
        File buildFile = workspace.getRoot().resolve("smithy-build.json").toFile();
        SmithyLanguageServer server;
        try {
            assumeTrue(buildFile.setReadable(false), "Can't make files unreadable on this file system");
            server = initFromWorkspace(workspace);
        } finally {
            buildFile.setReadable(true);
        }
        assertThat(server.getState().findProjectByRoot(workspace.getName()).type(), equalTo(Project.Type.EMPTY));
        Files.delete(buildFile.toPath());

        server.didChangeWatchedFiles(RequestBuilders.didChangeWatchedFiles()
                .event(workspace.getUri("smithy-build.json"), FileChangeType.Deleted)
                .build());

        assertThat(server.getState().findProjectByRoot(workspace.getName()), nullValue());
    }

    @Test
    public void removesProjectWhoseFirstLoadFailedWhenWorkspaceIsRemoved() {
        TestWorkspace workspace = TestWorkspace.singleModel("namespace com.foo\n");
        File buildFile = workspace.getRoot().resolve("smithy-build.json").toFile();
        SmithyLanguageServer server;
        try {
            assumeTrue(buildFile.setReadable(false), "Can't make files unreadable on this file system");
            server = initFromWorkspace(workspace);
        } finally {
            buildFile.setReadable(true);
        }
        assertThat(server.getState().findProjectByRoot(workspace.getName()).type(), equalTo(Project.Type.EMPTY));

        server.didChangeWorkspaceFolders(RequestBuilders.didChangeWorkspaceFolders()
                .removed(workspace.getRoot().toUri().toString(), workspace.getName())
                .build());

        assertThat(server.getState().findProjectByRoot(workspace.getName()), nullValue());
    }

    @Test
    public void openFileWithEncodedUriJoinsProjectWhoseFirstLoadFailedWithUnsavedChangesWhenBuildFileIsFixed() throws Exception {
        String mainModel = """
                $version: "2"
                namespace com.foo
                structure Foo {
                    bar: Bar
                }
                """;
        TestWorkspace workspace = TestWorkspace.builder()
                .withPath("project+1")
                .withSourceDir(TestWorkspace.dir()
                        .withPath("model")
                        .withSourceFile("main.smithy", mainModel)
                        .withSourceFile("types.smithy", """
                                $version: "2"
                                namespace com.foo
                                string Bar
                                """))
                .withConfig(SmithyBuildConfig.builder()
                        .version("1")
                        .sources(List.of("model", "not-a-jar.jar"))
                        .build())
                .build();
        workspace.addModel("not-a-jar.jar", "This file is not a zip archive.");
        SmithyLanguageServer server = initFromWorkspace(workspace);
        assertThat(server.getState().findProjectByRoot(workspace.getName()).type(), equalTo(Project.Type.EMPTY));

        String uri = encodeLikeVsCode(workspace.getUri("model/main.smithy"));
        server.didOpen(RequestBuilders.didOpen()
                .uri(uri)
                .text(mainModel)
                .build());
        assertManagedMatches(server, uri, Project.Type.DETACHED, uri);
        server.didChange(RequestBuilders.didChange()
                .uri(uri)
                .range(LspAdapter.point(5, 0))
                .text("string Baz\n")
                .build());

        workspace.updateConfig(workspace.getConfig().toBuilder()
                .sources(List.of("model"))
                .build());
        server.didChangeWatchedFiles(RequestBuilders.didChangeWatchedFiles()
                .event(encodeLikeVsCode(workspace.getUri("smithy-build.json")), FileChangeType.Changed)
                .build());
        server.getState().lifecycleTasks().waitForAllTasks();

        // While the detached project is kept, the file is in two projects, and which one is
        // found depends on the order of the projects map
        assertThat(server.getState().findProjectByRoot(uri), nullValue());
        assertManagedMatches(server, uri, Project.Type.NORMAL, workspace.getRoot());
        assertThat(server.getState().findManaged(uri).project().modelResult().unwrap(), allOf(
                hasShapeWithId("com.foo#Foo"),
                hasShapeWithId("com.foo#Bar"),
                hasShapeWithId("com.foo#Baz")
        ));
    }

    @Test
    public void openFileWithEncodedUriJoinsProjectWhenBuildFileIsCreated() throws Exception {
        String model = """
                $version: "2"
                namespace com.foo
                string Foo
                """;
        TestWorkspace workspace = TestWorkspace.emptyWithNoConfig("project+1");
        workspace.addModel("main.smithy", model);
        SmithyLanguageServer server = initFromRoot(workspace.getRoot());

        String uri = encodeLikeVsCode(workspace.getUri("main.smithy"));
        server.didOpen(RequestBuilders.didOpen()
                .uri(uri)
                .text(model)
                .build());
        assertManagedMatches(server, uri, Project.Type.DETACHED, uri);

        workspace.updateConfig(SmithyBuildConfig.builder()
                .version("1")
                .sources(List.of("main.smithy"))
                .build());
        server.didChangeWatchedFiles(RequestBuilders.didChangeWatchedFiles()
                .event(encodeLikeVsCode(workspace.getUri("smithy-build.json")), FileChangeType.Created)
                .build());
        server.getState().lifecycleTasks().waitForAllTasks();

        assertThat(server.getState().findProjectByRoot(uri), nullValue());
        assertManagedMatches(server, uri, Project.Type.NORMAL, workspace.getRoot());
    }

    @Test
    public void reloadKeepsUnsavedChangesOfOpenFileWithEncodedUri() throws Exception {
        String model = """
                $version: "2"
                namespace com.foo
                string Foo
                """;
        TestWorkspace workspace = TestWorkspace.builder()
                .withPath("project+1")
                .withSourceFile("main.smithy", model)
                .build();
        SmithyLanguageServer server = initFromWorkspace(workspace);

        String uri = encodeLikeVsCode(workspace.getUri("main.smithy"));
        server.didOpen(RequestBuilders.didOpen()
                .uri(uri)
                .text(model)
                .build());
        server.didChange(RequestBuilders.didChange()
                .uri(uri)
                .range(LspAdapter.point(3, 0))
                .text("string Bar\n")
                .build());
        String buildFileUri = encodeLikeVsCode(workspace.getUri("smithy-build.json"));
        server.didOpen(RequestBuilders.didOpen()
                .uri(buildFileUri)
                .text(workspace.readFile("smithy-build.json"))
                .build());
        Project project = server.getState().findProjectByRoot(workspace.getName());
        server.didSave(RequestBuilders.didSave()
                .uri(buildFileUri)
                .build());
        server.getState().lifecycleTasks().waitForAllTasks();

        assertThat(server.getState().findProjectByRoot(workspace.getName()), not(sameInstance(project)));
        assertThat(server.getState().getManagedDocument(uri).copyText(), equalTo(model + "string Bar\n"));
        assertThat(server.getState().findManaged(uri).project().modelResult().unwrap(), allOf(
                hasShapeWithId("com.foo#Foo"),
                hasShapeWithId("com.foo#Bar")
        ));
    }

    @Test
    public void reloadUsesUnsavedChangesOfOpenBuildFileWithEncodedUri() throws Exception {
        TestWorkspace workspace = TestWorkspace.builder()
                .withPath("project+1")
                .withSourceDir(TestWorkspace.dir().withPath("model"))
                .build();
        String model = """
                $version: "2"
                namespace com.foo
                string Foo
                """;
        workspace.addModel("foo.smithy", model);
        SmithyLanguageServer server = initFromWorkspace(workspace);

        String buildFileUri = encodeLikeVsCode(workspace.getUri("smithy-build.json"));
        server.didOpen(RequestBuilders.didOpen()
                .uri(buildFileUri)
                .text(workspace.readFile("smithy-build.json"))
                .build());
        String unsavedBuildFile = """
                {
                    "version": "1.0",
                    "sources": ["foo.smithy"]
                }
                """;
        server.didChange(RequestBuilders.didChange()
                .uri(buildFileUri)
                .text(unsavedBuildFile)
                .build());
        String fooUri = encodeLikeVsCode(workspace.getUri("foo.smithy"));
        server.didOpen(RequestBuilders.didOpen()
                .uri(fooUri)
                .text(model)
                .build());
        assertManagedMatches(server, fooUri, Project.Type.DETACHED, fooUri);

        // Another build file of the project changes on disk, like after a git checkout
        workspace.addModel(".smithy-project.json", "{}");
        server.didChangeWatchedFiles(RequestBuilders.didChangeWatchedFiles()
                .event(encodeLikeVsCode(workspace.getUri(".smithy-project.json")), FileChangeType.Created)
                .build());
        server.getState().lifecycleTasks().waitForAllTasks();

        assertThat(server.getState().getManagedDocument(buildFileUri).copyText(), equalTo(unsavedBuildFile));
        assertManagedMatches(server, fooUri, Project.Type.NORMAL, workspace.getRoot());
    }

    @Test
    public void openingDetachedFileWithEncodedUriUsesItsUnsavedChanges() {
        TestWorkspace workspace = TestWorkspace.emptyWithNoConfig("project+1");
        workspace.addModel("main.smithy", """
                $version: "2"
                namespace com.foo
                string Foo
                """);
        SmithyLanguageServer server = initFromRoot(workspace.getRoot());

        String uri = encodeLikeVsCode(workspace.getUri("main.smithy"));
        server.didOpen(RequestBuilders.didOpen()
                .uri(uri)
                .text("""
                        $version: "2"
                        namespace com.foo
                        string Bar
                        """)
                .build());

        assertManagedMatches(server, uri, Project.Type.DETACHED, uri);
        assertThat(server.getState().findManaged(uri).project().modelResult(), hasValue(allOf(
                hasShapeWithId("com.foo#Bar"),
                not(hasShapeWithId("com.foo#Foo"))
        )));
    }

    @Test
    public void openFileWithEncodedUriBecomesDetachedWhenRemovedFromSources() throws Exception {
        String model = """
                $version: "2"
                namespace com.foo
                string Foo
                """;
        TestWorkspace workspace = TestWorkspace.builder()
                .withPath("project+1")
                .withSourceFile("main.smithy", model)
                .build();
        SmithyLanguageServer server = initFromWorkspace(workspace);

        String uri = encodeLikeVsCode(workspace.getUri("main.smithy"));
        server.didOpen(RequestBuilders.didOpen()
                .uri(uri)
                .text(model)
                .build());
        server.didChange(RequestBuilders.didChange()
                .uri(uri)
                .range(LspAdapter.point(3, 0))
                .text("string Bar\n")
                .build());
        workspace.updateConfig(workspace.getConfig().toBuilder()
                .sources(List.of())
                .build());
        server.didChangeWatchedFiles(RequestBuilders.didChangeWatchedFiles()
                .event(encodeLikeVsCode(workspace.getUri("smithy-build.json")), FileChangeType.Changed)
                .build());
        server.getState().lifecycleTasks().waitForAllTasks();

        assertManagedMatches(server, uri, Project.Type.DETACHED, uri);
        assertThat(server.getState().findManaged(uri).project().modelResult(), hasValue(allOf(
                hasShapeWithId("com.foo#Foo"),
                hasShapeWithId("com.foo#Bar")
        )));
    }

    @Test
    public void openFileJoinsProjectWhenCreatedEventEncodesItsUriDifferently() {
        TestWorkspace workspace = TestWorkspace.builder()
                .withPath("project+1")
                .withSourceDir(TestWorkspace.dir().withPath("model"))
                .build();
        SmithyLanguageServer server = initFromWorkspace(workspace);
        String model = """
                $version: "2"
                namespace com.foo
                string Foo
                """;
        workspace.addModel("model/main.smithy", model);

        String uri = encodeLikeVsCode(workspace.getUri("model/main.smithy"));
        server.didOpen(RequestBuilders.didOpen()
                .uri(uri)
                .text(model)
                .build());
        assertManagedMatches(server, uri, Project.Type.DETACHED, uri);
        // Unlike didOpen, the event has the URI that Path.toUri gives
        server.didChangeWatchedFiles(RequestBuilders.didChangeWatchedFiles()
                .event(workspace.getUri("model/main.smithy"), FileChangeType.Created)
                .build());

        assertThat(server.getState().findProjectByRoot(uri), nullValue());
        assertManagedMatches(server, uri, Project.Type.NORMAL, workspace.getRoot());
    }

    // Like VS Code, which percent-encodes characters that Path.toUri doesn't, such as "+",
    // and the ":" of a Windows drive letter
    private static String encodeLikeVsCode(String uri) {
        String scheme = "file://";
        return scheme + uri.substring(scheme.length()).replace(":", "%3A").replace("+", "%2B");
    }

    @Test
    public void testCustomServerOptions() {
        ServerOptions options = ServerOptions.builder()
                .setMinimumSeverity(Severity.NOTE)
                .setOnlyReloadOnSave(true)
                .build();

        assertThat(options.getMinimumSeverity(), equalTo(Severity.NOTE));
        assertThat(options.getOnlyReloadOnSave(), equalTo(true));
    }

    @Test
    public void testFromInitializeParamsWithValidOptions() {
        StubClient client = new StubClient();
        // Create initialization options
        JsonObject opts = new JsonObject();
        opts.add("diagnostics.minimumSeverity", new JsonPrimitive("ERROR"));
        opts.add("onlyReloadOnSave", new JsonPrimitive(true));

        // Create InitializeParams with the options
        InitializeParams params = new InitializeParams();
        params.setInitializationOptions(opts);

        // Call the method being tested
        ServerOptions options = ServerOptions.fromInitializeParams(params, new SmithyLanguageClient(client));

        assertThat(options.getMinimumSeverity(), equalTo(Severity.ERROR));
        assertThat(options.getOnlyReloadOnSave(), equalTo(true));
    }

    @Test
    public void testFromInitializeParamsWithPartialOptions() {
        StubClient client = new StubClient();
        JsonObject opts = new JsonObject();
        opts.add("onlyReloadOnSave", new JsonPrimitive(true));
        // Not setting minimumSeverity

        // Create InitializeParams with the options
        InitializeParams params = new InitializeParams();
        params.setInitializationOptions(opts);

        ServerOptions options = ServerOptions.fromInitializeParams(params, new SmithyLanguageClient(client));

        assertThat(options.getMinimumSeverity(), equalTo(Severity.WARNING)); // Default value
        assertThat(options.getOnlyReloadOnSave(), equalTo(true)); // Explicitly set value
    }

    @Test
    public void openingNewBuildFileInExistingProjectBeforeDidChangeWatchedFiles() {
        TestWorkspace workspace = TestWorkspace.emptyWithNoConfig("test");

        String fooModel = """
                        $version: "2"
                        namespace com.foo
                        structure Foo {}
                        """;
        TestWorkspace workspaceFoo = TestWorkspace.builder()
                .withRoot(workspace.getRoot())
                .withPath("foo")
                .withSourceFile("foo.smithy", fooModel)
                .build();

        SmithyLanguageServer server = initFromRoot(workspace.getRoot());

        String fooUri = workspaceFoo.getUri("foo.smithy");
        server.didOpen(RequestBuilders.didOpen()
                .uri(fooUri)
                .text(fooModel)
                .build());

        String bazModel = """
                        $version: "2"
                        namespace com.baz
                        structure Baz {}
                        """;
        workspaceFoo.addModel("baz.smithy", bazModel);
        String bazUri = workspaceFoo.getUri("baz.smithy");
        server.didOpen(RequestBuilders.didOpen()
                .uri(bazUri)
                .text(bazModel)
                .build());

        assertThat(server.getState().workspacePaths(), contains(workspace.getRoot()));
        assertManagedMatches(server, fooUri, Project.Type.NORMAL, workspaceFoo.getRoot());
        assertManagedMatches(server, bazUri, Project.Type.DETACHED, bazUri);

        String smithyProjectJson = """
                {
                    "sources": ["baz.smithy"]
                }""";
        workspaceFoo.addModel(".smithy-project.json", smithyProjectJson);
        String smithyProjectJsonUri = workspaceFoo.getUri(".smithy-project.json");
        server.didOpen(RequestBuilders.didOpen()
                .uri(smithyProjectJsonUri)
                .text(smithyProjectJson)
                .build());

        assertManagedMatches(server, fooUri, Project.Type.NORMAL, workspaceFoo.getRoot());
        assertManagedMatches(server, bazUri, Project.Type.DETACHED, bazUri);
        assertManagedMatches(server, smithyProjectJsonUri, Project.Type.UNRESOLVED, smithyProjectJsonUri);

        server.didChangeWatchedFiles(RequestBuilders.didChangeWatchedFiles()
                .event(smithyProjectJsonUri, FileChangeType.Created)
                .build());

        assertManagedMatches(server, fooUri, Project.Type.NORMAL, workspaceFoo.getRoot());
        assertManagedMatches(server, bazUri, Project.Type.NORMAL, workspaceFoo.getRoot());
        assertManagedMatches(server, smithyProjectJsonUri, Project.Type.NORMAL, workspaceFoo.getRoot());
        assertThat(server.getState().getAllProjects().size(), is(1));
    }

    @Test
    public void openingNewBuildFileInNewProjectBeforeDidChangeWatchedFiles() {
        TestWorkspace workspace = TestWorkspace.emptyWithNoConfig("test");
        String fooModel = """
                        $version: "2"
                        namespace com.foo
                        structure Foo {}
                        """;
        TestWorkspace workspaceFoo = TestWorkspace.builder()
                .withRoot(workspace.getRoot())
                .withPath("foo")
                .withSourceFile("foo.smithy", fooModel)
                .build();

        SmithyLanguageServer server = initFromRoot(workspace.getRoot());

        String fooUri = workspaceFoo.getUri("foo.smithy");
        server.didOpen(RequestBuilders.didOpen()
                .uri(fooUri)
                .text(fooModel)
                .build());

        String barModel = """
                $version: "2"
                namespace com.bar
                structure Bar {}
                """;
        TestWorkspace workspaceBar = TestWorkspace.builder()
                .withRoot(workspace.getRoot())
                .withPath("bar")
                .withSourceFile("bar.smithy", barModel)
                .build();
        String barUri = workspaceBar.getUri("bar.smithy");
        server.didOpen(RequestBuilders.didOpen()
                .uri(barUri)
                .text(barModel)
                .build());

        assertThat(server.getState().workspacePaths(), contains(workspace.getRoot()));
        assertManagedMatches(server, fooUri, Project.Type.NORMAL, workspaceFoo.getRoot());
        assertManagedMatches(server, barUri, Project.Type.DETACHED, barUri);

        String barSmithyBuildJson = """
                {
                    "version": "1",
                    "sources": ["bar.smithy"]
                }""";
        workspaceBar.addModel("smithy-build.json", barSmithyBuildJson);
        String barSmithyBuildUri = workspaceBar.getUri("smithy-build.json");
        server.didOpen(RequestBuilders.didOpen()
                .uri(barSmithyBuildUri)
                .text(barSmithyBuildJson)
                .build());

        assertManagedMatches(server, fooUri, Project.Type.NORMAL, workspaceFoo.getRoot());
        assertManagedMatches(server, barUri, Project.Type.DETACHED, barUri);
        assertManagedMatches(server, barSmithyBuildUri, Project.Type.UNRESOLVED, barSmithyBuildUri);

        server.didChangeWatchedFiles(RequestBuilders.didChangeWatchedFiles()
                .event(barSmithyBuildUri, FileChangeType.Created)
                .build());

        assertManagedMatches(server, fooUri, Project.Type.NORMAL, workspaceFoo.getRoot());
        assertManagedMatches(server, barUri, Project.Type.NORMAL, workspaceBar.getRoot());
        assertManagedMatches(server, barSmithyBuildUri, Project.Type.NORMAL, workspaceBar.getRoot());
    }

    @Test
    public void openingConfigFileInEmptyWorkspaceBeforeDidChangeWatchedFiles() {
        String fooModel = """
                        $version: "2"
                        namespace com.foo
                        structure Foo {}
                        """;
        TestWorkspace workspaceFoo = TestWorkspace.singleModel(fooModel);

        SmithyLanguageServer server = initFromWorkspace(workspaceFoo);

        TestWorkspace workspaceBar = TestWorkspace.emptyWithNoConfig("bar");
        server.didChangeWorkspaceFolders(RequestBuilders.didChangeWorkspaceFolders()
                .added(workspaceBar.getRoot().toUri().toString(), "bar")
                .build());

        assertThat(server.getState().workspacePaths(), containsInAnyOrder(
                workspaceFoo.getRoot(),
                workspaceBar.getRoot()));

        String barModel = """
                        $version: "2"
                        namespace com.bar
                        structure Bar {}
                        """;
        workspaceBar.addModel("bar.smithy", barModel);
        String barUri = workspaceBar.getUri("bar.smithy");
        server.didOpen(RequestBuilders.didOpen()
                .uri(barUri)
                .text(barModel)
                .build());

        String fooUri = workspaceFoo.getUri("main.smithy");
        server.didOpen(RequestBuilders.didOpen()
                .uri(fooUri)
                .text(fooModel)
                .build());

        assertManagedMatches(server, fooUri, Project.Type.NORMAL, workspaceFoo.getRoot());
        assertManagedMatches(server, barUri, Project.Type.DETACHED, barUri);

        String barSmithyBuildJson = """
                {
                    "version": "1",
                    "sources": ["bar.smithy"]
                }""";
        workspaceBar.addModel("smithy-build.json", barSmithyBuildJson);
        String barSmithyBuildUri = workspaceBar.getUri("smithy-build.json");
        server.didOpen(RequestBuilders.didOpen()
                .uri(barSmithyBuildUri)
                .text(barSmithyBuildJson)
                .build());

        assertManagedMatches(server, fooUri, Project.Type.NORMAL, workspaceFoo.getRoot());
        assertManagedMatches(server, barUri, Project.Type.DETACHED, barUri);
        assertManagedMatches(server, barSmithyBuildUri, Project.Type.UNRESOLVED, barSmithyBuildUri);

        server.didChangeWatchedFiles(RequestBuilders.didChangeWatchedFiles()
                .event(barSmithyBuildUri, FileChangeType.Created)
                .build());

        assertManagedMatches(server, fooUri, Project.Type.NORMAL, workspaceFoo.getRoot());
        assertManagedMatches(server, barUri, Project.Type.NORMAL, workspaceBar.getRoot());
        assertManagedMatches(server, barSmithyBuildUri, Project.Type.NORMAL, workspaceBar.getRoot());
    }

    @Test
    public void openingConfigFileInEmptyWorkspaceAfterDidChangeWatchedFiles() {
        String fooModel = """
                        $version: "2"
                        namespace com.foo
                        structure Foo {}
                        """;
        TestWorkspace workspaceFoo = TestWorkspace.singleModel(fooModel);

        SmithyLanguageServer server = initFromWorkspace(workspaceFoo);

        TestWorkspace workspaceBar = TestWorkspace.emptyWithNoConfig("bar");
        server.didChangeWorkspaceFolders(RequestBuilders.didChangeWorkspaceFolders()
                .added(workspaceBar.getRoot().toUri().toString(), "bar")
                .build());

        assertThat(server.getState().workspacePaths(), containsInAnyOrder(
                workspaceFoo.getRoot(),
                workspaceBar.getRoot()));

        String barModel = """
                        $version: "2"
                        namespace com.bar
                        structure Bar {}
                        """;
        workspaceBar.addModel("bar.smithy", barModel);
        String barUri = workspaceBar.getUri("bar.smithy");
        server.didOpen(RequestBuilders.didOpen()
                .uri(barUri)
                .text(barModel)
                .build());

        String fooUri = workspaceFoo.getUri("main.smithy");
        server.didOpen(RequestBuilders.didOpen()
                .uri(fooUri)
                .text(fooModel)
                .build());

        assertManagedMatches(server, fooUri, Project.Type.NORMAL, workspaceFoo.getRoot());
        assertManagedMatches(server, barUri, Project.Type.DETACHED, barUri);

        String barSmithyBuildJson = """
                {
                    "version": "1",
                    "sources": ["bar.smithy"]
                }""";
        workspaceBar.addModel("smithy-build.json", barSmithyBuildJson);
        String barSmithyBuildUri = workspaceBar.getUri("smithy-build.json");
        server.didChangeWatchedFiles(RequestBuilders.didChangeWatchedFiles()
                .event(barSmithyBuildUri, FileChangeType.Created)
                .build());

        server.didOpen(RequestBuilders.didOpen()
                .uri(barSmithyBuildUri)
                .text(barSmithyBuildJson)
                .build());

        assertManagedMatches(server, fooUri, Project.Type.NORMAL, workspaceFoo.getRoot());
        assertManagedMatches(server, barUri, Project.Type.NORMAL, workspaceBar.getRoot());
        assertManagedMatches(server, barSmithyBuildUri, Project.Type.NORMAL, workspaceBar.getRoot());
    }

    @Test
    public void foo() {
        TestWorkspace workspace = TestWorkspace.emptyWithNoConfig("foo");
        SmithyLanguageServer server = initFromRoot(workspace.getRoot());

        String fooModel = """
                $version: "2"
                namespace com.foo
                structure Foo {}
                """;
        workspace.addModel("foo.smithy", fooModel);
        String fooUri = workspace.getUri("foo.smithy");
        server.didOpen(RequestBuilders.didOpen()
                .uri(fooUri)
                .text(fooModel)
                .build());

        assertManagedMatches(server, fooUri, Project.Type.DETACHED, fooUri);
    }

    private void assertManagedMatches(
            SmithyLanguageServer server,
            String uri,
            Project.Type expectedType,
            String expectedRootUri
    ) {
        ProjectAndFile projectAndFile = server.getState().findManaged(uri);
        assertThat(projectAndFile, notNullValue());
        assertThat(projectAndFile.project().type(), equalTo(expectedType));
        assertThat(projectAndFile.project().root().toString(), equalTo(LspAdapter.toPath(expectedRootUri)));
    }

    private void assertManagedMatches(
            SmithyLanguageServer server,
            String uri,
            Project.Type expectedType,
            Path expectedRootPath
    ) {
        ProjectAndFile projectAndFile = server.getState().findManaged(uri);
        assertThat(projectAndFile, notNullValue());
        assertThat(projectAndFile.project().type(), equalTo(expectedType));
        assertThat(projectAndFile.project().root(), equalTo(expectedRootPath));
    }

    @Test
    public void reportsDependencyResolutionFailureOnInitialize() {
        TestWorkspace workspace = TestWorkspace.builder()
                .withSourceFile("main.smithy", """
                        $version: "2"
                        namespace com.foo
                        string Foo
                        """)
                .withConfig(SmithyBuildConfig.builder()
                        .version("1")
                        .sources(List.of("main.smithy"))
                        .maven(MavenConfig.builder()
                                .repositories(Set.of(MavenRepository.builder()
                                        .url("http://localhost:1/")
                                        .build()))
                                .dependencies(List.of("com.example:does-not-exist:1.0.0"))
                                .build())
                        .build())
                .build();
        StubClient client = new StubClient();

        initFromWorkspace(workspace, client);

        assertThat(client.logged.stream().map(MessageParams::getMessage).toList(), hasItem(allOf(
                containsString("Failed to load Smithy projects"),
                containsString("Dependency resolution failed"))));
    }

    @Test
    public void reportsDependencyResolutionFailureOnceForMultipleBuildFiles() throws Exception {
        MavenConfig maven = MavenConfig.builder()
                .repositories(Set.of(MavenRepository.builder()
                        .url("http://localhost:1/")
                        .build()))
                .dependencies(List.of("com.example:does-not-exist:1.0.0"))
                .build();
        TestWorkspace workspace = TestWorkspace.builder()
                .withSourceFile("main.smithy", """
                        $version: "2"
                        namespace com.foo
                        string Foo
                        """)
                .withConfig(SmithyBuildConfig.builder()
                        .version("1")
                        .sources(List.of("main.smithy"))
                        .maven(maven)
                        .build())
                .build();
        Files.writeString(workspace.getRoot().resolve(".smithy.json"), """
                {
                    "maven": {
                        "dependencies": ["com.example:does-not-exist:1.0.0"],
                        "repositories": [{"url": "http://localhost:1/"}]
                    }
                }
                """);
        StubClient client = new StubClient();

        initFromWorkspace(workspace, client);

        List<String> loadErrors = client.logged.stream()
                .map(MessageParams::getMessage)
                .filter(message -> message.startsWith("Failed to load Smithy projects"))
                .toList();
        assertThat(loadErrors, hasSize(1));
        assertThat(loadErrors.get(0).split("Dependency resolution failed", -1).length - 1, equalTo(1));
    }

    @Test
    public void reportsDependencyResolutionFailureOnAddedWorkspaceFolder() {
        TestWorkspace workspaceFoo = TestWorkspace.builder()
                .withPath("foo")
                .withSourceFile("foo.smithy", """
                        $version: "2"
                        namespace com.foo
                        string Foo
                        """)
                .build();
        TestWorkspace workspaceBar = TestWorkspace.builder()
                .withPath("bar")
                .withSourceFile("bar.smithy", """
                        $version: "2"
                        namespace com.bar
                        string Bar
                        """)
                .withConfig(SmithyBuildConfig.builder()
                        .version("1")
                        .sources(List.of("bar.smithy"))
                        .maven(MavenConfig.builder()
                                .repositories(Set.of(MavenRepository.builder()
                                        .url("http://localhost:1/")
                                        .build()))
                                .dependencies(List.of("com.example:does-not-exist:1.0.0"))
                                .build())
                        .build())
                .build();
        StubClient client = new StubClient();
        SmithyLanguageServer server = initFromWorkspace(workspaceFoo, client);
        client.clear();

        server.didChangeWorkspaceFolders(RequestBuilders.didChangeWorkspaceFolders()
                .added(workspaceBar.getRoot().toUri().toString(), "bar")
                .build());

        assertThat(client.logged.stream().map(MessageParams::getMessage).toList(), hasItem(allOf(
                containsString("Failed to load Smithy projects"),
                containsString("Dependency resolution failed"))));
    }

    @Test
    public void retriesDependencyResolutionOnSaveOnlyAfterCooldown() throws Exception {
        int port = freePort();
        TestWorkspace workspace = dependencyRetryWorkspace(port);
        String uri = workspace.getUri("main.smithy");
        AtomicLong nanoTime = new AtomicLong();
        StubClient client = new StubClient();
        withMavenCache(() -> {
            SmithyLanguageServer server = initWithNanoTime(workspace, client, nanoTime);
            server.didOpen(RequestBuilders.didOpen().uri(uri).text(DEPENDENCY_RETRY_MODEL).build());
            HttpServer repository = startMavenRepository(port);
            try {
                nanoTime.set(seconds(30) - 1);
                server.didSave(RequestBuilders.didSave().uri(uri).build());
                server.getState().lifecycleTasks().waitForAllTasks();
                assertThat(server.getState().findProjectAndFile(uri).project().modelResult(),
                        hasValue(not(hasShapeWithId("com.example#retried"))));

                client.clear();
                nanoTime.set(seconds(30));
                server.didSave(RequestBuilders.didSave().uri(uri).build());
                server.getState().lifecycleTasks().waitForAllTasks();
                assertThat(server.getState().findProjectAndFile(uri).project().modelResult(),
                        hasValue(hasShapeWithId("com.example#retried")));
                assertThat(client.logged.stream().map(MessageParams::getMessage).toList(),
                        not(hasItem(containsString("Failed to load Smithy projects"))));
                assertThat(lastDiagnostics(client, uri), empty());
            } finally {
                repository.stop(0);
            }
        });
    }

    @Test
    public void retriesDependencyResolutionOnOpenAfterCooldown() throws Exception {
        int port = freePort();
        TestWorkspace workspace = dependencyRetryWorkspace(port);
        String uri = workspace.getUri("main.smithy");
        AtomicLong nanoTime = new AtomicLong();
        StubClient client = new StubClient();
        withMavenCache(() -> {
            SmithyLanguageServer server = initWithNanoTime(workspace, client, nanoTime);
            client.clear();
            nanoTime.set(seconds(30));
            server.didOpen(RequestBuilders.didOpen().uri(uri).text(DEPENDENCY_RETRY_MODEL).build());
            assertThat(client.logged.stream().map(MessageParams::getMessage).toList(), hasItem(allOf(
                    containsString("Failed to load Smithy projects"),
                    containsString("Dependency resolution failed"))));
            server.didClose(RequestBuilders.didClose().uri(uri).build());
            HttpServer repository = startMavenRepository(port);
            try {
                nanoTime.set(seconds(90) - 1);
                server.didOpen(RequestBuilders.didOpen().uri(uri).text(DEPENDENCY_RETRY_MODEL).build());
                server.getState().lifecycleTasks().waitForAllTasks();
                assertThat(server.getState().findProjectAndFile(uri).project().modelResult(),
                        hasValue(not(hasShapeWithId("com.example#retried"))));
                server.didClose(RequestBuilders.didClose().uri(uri).build());

                client.clear();
                nanoTime.set(seconds(90));
                server.didOpen(RequestBuilders.didOpen().uri(uri).text(DEPENDENCY_RETRY_MODEL).build());
                server.getState().lifecycleTasks().waitForAllTasks();
                assertThat(server.getState().findProjectAndFile(uri).project().modelResult(),
                        hasValue(hasShapeWithId("com.example#retried")));
                assertThat(client.logged.stream().map(MessageParams::getMessage).toList(),
                        not(hasItem(containsString("Failed to load Smithy projects"))));
                assertThat(lastDiagnostics(client, uri), empty());
            } finally {
                repository.stop(0);
            }
        });
    }

    @Test
    public void retriesDependencyResolutionOnlyAfterCooldownWhenReloadThrows() throws Exception {
        int port = freePort();
        TestWorkspace workspace = TestWorkspace.builder()
                .withSourceFile("main.smithy", DEPENDENCY_RETRY_MODEL)
                .withSourceFile("other.smithy", """
                        $version: "2"
                        namespace com.foo
                        string Other
                        """)
                .withConfig(SmithyBuildConfig.builder()
                        .version("1")
                        .sources(List.of("main.smithy", "other.smithy"))
                        .maven(MavenConfig.builder()
                                .repositories(Set.of(MavenRepository.builder()
                                        .url("http://localhost:" + port + "/")
                                        .build()))
                                .dependencies(List.of("com.example:retried:1.0.0"))
                                .build())
                        .build())
                .build();
        String uri = workspace.getUri("main.smithy");
        File otherFile = workspace.getRoot().resolve("other.smithy").toFile();
        AtomicLong nanoTime = new AtomicLong();
        StubClient client = new StubClient();
        withMavenCache(() -> {
            SmithyLanguageServer server = initWithNanoTime(workspace, client, nanoTime);
            server.didOpen(RequestBuilders.didOpen().uri(uri).text(DEPENDENCY_RETRY_MODEL).build());
            assertSaveRetriesDependencyResolution(server, client, uri, nanoTime, seconds(30));
            try {
                assumeTrue(otherFile.setReadable(false), "Can't make files unreadable on this file system");
                client.clear();
                nanoTime.set(seconds(90));
                server.didSave(RequestBuilders.didSave().uri(uri).build());
                assertThat(client.logged.stream().map(MessageParams::getMessage).toList(), hasItem(allOf(
                        containsString("Failed to load Smithy projects"),
                        containsString("AccessDeniedException"))));
            } finally {
                otherFile.setReadable(true);
            }
            HttpServer repository = startMavenRepository(port);
            try {
                nanoTime.set(seconds(210) - 1);
                server.didSave(RequestBuilders.didSave().uri(uri).build());
                server.getState().lifecycleTasks().waitForAllTasks();
                assertThat(server.getState().findProjectAndFile(uri).project().modelResult(),
                        hasValue(not(hasShapeWithId("com.example#retried"))));

                nanoTime.set(seconds(210));
                server.didSave(RequestBuilders.didSave().uri(uri).build());
                server.getState().lifecycleTasks().waitForAllTasks();
                assertThat(server.getState().findProjectAndFile(uri).project().modelResult(),
                        hasValue(hasShapeWithId("com.example#retried")));
            } finally {
                repository.stop(0);
            }
        });
    }

    @Test
    public void retriesDependencyResolutionAfterLongerCooldownWhenRetryFails() throws Exception {
        int port = freePort();
        TestWorkspace workspace = dependencyRetryWorkspace(port);
        String uri = workspace.getUri("main.smithy");
        AtomicLong nanoTime = new AtomicLong();
        StubClient client = new StubClient();
        withMavenCache(() -> {
            SmithyLanguageServer server = initWithNanoTime(workspace, client, nanoTime);
            server.didOpen(RequestBuilders.didOpen().uri(uri).text(DEPENDENCY_RETRY_MODEL).build());
            assertSaveRetriesDependencyResolution(server, client, uri, nanoTime, seconds(30));
            HttpServer repository = startMavenRepository(port);
            try {
                nanoTime.set(seconds(90) - 1);
                server.didSave(RequestBuilders.didSave().uri(uri).build());
                server.getState().lifecycleTasks().waitForAllTasks();
                assertThat(server.getState().findProjectAndFile(uri).project().modelResult(),
                        hasValue(not(hasShapeWithId("com.example#retried"))));

                nanoTime.set(seconds(90));
                server.didSave(RequestBuilders.didSave().uri(uri).build());
                server.getState().lifecycleTasks().waitForAllTasks();
                assertThat(server.getState().findProjectAndFile(uri).project().modelResult(),
                        hasValue(hasShapeWithId("com.example#retried")));
            } finally {
                repository.stop(0);
            }
        });
    }

    @Test
    public void retriesDependencyResolutionAtMostEveryTenMinutes() throws Exception {
        int port = freePort();
        TestWorkspace workspace = dependencyRetryWorkspace(port);
        String uri = workspace.getUri("main.smithy");
        AtomicLong nanoTime = new AtomicLong();
        StubClient client = new StubClient();
        withMavenCache(() -> {
            SmithyLanguageServer server = initWithNanoTime(workspace, client, nanoTime);
            server.didOpen(RequestBuilders.didOpen().uri(uri).text(DEPENDENCY_RETRY_MODEL).build());
            // Cooldowns of 30 seconds, then 1, 2, 4, 8 and 10 minutes
            for (long retryAt : List.of(30L, 90L, 210L, 450L, 930L, 1530L)) {
                assertSaveRetriesDependencyResolution(server, client, uri, nanoTime, seconds(retryAt));
            }
            HttpServer repository = startMavenRepository(port);
            try {
                nanoTime.set(seconds(2130) - 1);
                server.didSave(RequestBuilders.didSave().uri(uri).build());
                server.getState().lifecycleTasks().waitForAllTasks();
                assertThat(server.getState().findProjectAndFile(uri).project().modelResult(),
                        hasValue(not(hasShapeWithId("com.example#retried"))));

                nanoTime.set(seconds(2130));
                server.didSave(RequestBuilders.didSave().uri(uri).build());
                server.getState().lifecycleTasks().waitForAllTasks();
                assertThat(server.getState().findProjectAndFile(uri).project().modelResult(),
                        hasValue(hasShapeWithId("com.example#retried")));
            } finally {
                repository.stop(0);
            }
        });
    }

    @Test
    public void failedBuildFileReloadRestartsDependencyRetryCooldownWithoutDoubling() throws Exception {
        int port = freePort();
        TestWorkspace workspace = dependencyRetryWorkspace(port);
        String uri = workspace.getUri("main.smithy");
        String buildFileUri = workspace.getUri("smithy-build.json");
        AtomicLong nanoTime = new AtomicLong();
        StubClient client = new StubClient();
        withMavenCache(() -> {
            SmithyLanguageServer server = initWithNanoTime(workspace, client, nanoTime);
            server.didOpen(RequestBuilders.didOpen().uri(uri).text(DEPENDENCY_RETRY_MODEL).build());
            server.didOpen(RequestBuilders.didOpen()
                    .uri(buildFileUri)
                    .text(Files.readString(workspace.getRoot().resolve("smithy-build.json")))
                    .build());
            client.clear();
            nanoTime.set(seconds(10));
            server.didSave(RequestBuilders.didSave().uri(buildFileUri).build());
            assertThat(client.logged.stream().map(MessageParams::getMessage).toList(), hasItem(allOf(
                    containsString("Failed to load Smithy projects"),
                    containsString("Dependency resolution failed"))));
            HttpServer repository = startMavenRepository(port);
            try {
                nanoTime.set(seconds(40) - 1);
                server.didSave(RequestBuilders.didSave().uri(uri).build());
                server.getState().lifecycleTasks().waitForAllTasks();
                assertThat(server.getState().findProjectAndFile(uri).project().modelResult(),
                        hasValue(not(hasShapeWithId("com.example#retried"))));

                nanoTime.set(seconds(40));
                server.didSave(RequestBuilders.didSave().uri(uri).build());
                server.getState().lifecycleTasks().waitForAllTasks();
                assertThat(server.getState().findProjectAndFile(uri).project().modelResult(),
                        hasValue(hasShapeWithId("com.example#retried")));
            } finally {
                repository.stop(0);
            }
        });
    }

    @Test
    public void failedReloadWithChangedMavenConfigRestartsDependencyRetryBackoff() throws Exception {
        int port = freePort();
        int newPort = freePort();
        TestWorkspace workspace = dependencyRetryWorkspace(port);
        String uri = workspace.getUri("main.smithy");
        AtomicLong nanoTime = new AtomicLong();
        StubClient client = new StubClient();
        withMavenCache(() -> {
            SmithyLanguageServer server = initWithNanoTime(workspace, client, nanoTime);
            server.didOpen(RequestBuilders.didOpen().uri(uri).text(DEPENDENCY_RETRY_MODEL).build());
            assertSaveRetriesDependencyResolution(server, client, uri, nanoTime, seconds(30));
            assertSaveRetriesDependencyResolution(server, client, uri, nanoTime, seconds(90));
            nanoTime.set(seconds(100));
            saveDependencyRetryBuildFile(server, workspace, client, "\"main.smithy\"", newPort);
            HttpServer repository = startMavenRepository(newPort);
            try {
                nanoTime.set(seconds(130) - 1);
                server.didSave(RequestBuilders.didSave().uri(uri).build());
                server.getState().lifecycleTasks().waitForAllTasks();
                assertThat(server.getState().findProjectAndFile(uri).project().modelResult(),
                        hasValue(not(hasShapeWithId("com.example#retried"))));

                nanoTime.set(seconds(130));
                server.didSave(RequestBuilders.didSave().uri(uri).build());
                server.getState().lifecycleTasks().waitForAllTasks();
                assertThat(server.getState().findProjectAndFile(uri).project().modelResult(),
                        hasValue(hasShapeWithId("com.example#retried")));
            } finally {
                repository.stop(0);
            }
        });
    }

    @Test
    public void failedReloadWithSameMavenConfigKeepsDependencyRetryBackoff() throws Exception {
        int port = freePort();
        TestWorkspace workspace = dependencyRetryWorkspace(port);
        String uri = workspace.getUri("main.smithy");
        AtomicLong nanoTime = new AtomicLong();
        StubClient client = new StubClient();
        withMavenCache(() -> {
            SmithyLanguageServer server = initWithNanoTime(workspace, client, nanoTime);
            server.didOpen(RequestBuilders.didOpen().uri(uri).text(DEPENDENCY_RETRY_MODEL).build());
            assertSaveRetriesDependencyResolution(server, client, uri, nanoTime, seconds(30));
            assertSaveRetriesDependencyResolution(server, client, uri, nanoTime, seconds(90));
            nanoTime.set(seconds(100));
            saveDependencyRetryBuildFile(server, workspace, client, "\".\"", port);
            HttpServer repository = startMavenRepository(port);
            try {
                nanoTime.set(seconds(220) - 1);
                server.didSave(RequestBuilders.didSave().uri(uri).build());
                server.getState().lifecycleTasks().waitForAllTasks();
                assertThat(server.getState().findProjectAndFile(uri).project().modelResult(),
                        hasValue(not(hasShapeWithId("com.example#retried"))));

                nanoTime.set(seconds(220));
                server.didSave(RequestBuilders.didSave().uri(uri).build());
                server.getState().lifecycleTasks().waitForAllTasks();
                assertThat(server.getState().findProjectAndFile(uri).project().modelResult(),
                        hasValue(hasShapeWithId("com.example#retried")));
            } finally {
                repository.stop(0);
            }
        });
    }

    // Saves smithy-build.json with the given source and repository port, which nothing listens on yet
    private static void saveDependencyRetryBuildFile(
            SmithyLanguageServer server,
            TestWorkspace workspace,
            StubClient client,
            String source,
            int port
    ) throws IOException {
        String text = """
                {
                    "version": "1.0",
                    "sources": [%s],
                    "maven": {
                        "dependencies": ["com.example:retried:1.0.0"],
                        "repositories": [{"url": "http://localhost:%d/"}]
                    }
                }
                """.formatted(source, port);
        Files.writeString(workspace.getRoot().resolve("smithy-build.json"), text);
        String buildFileUri = workspace.getUri("smithy-build.json");
        server.didOpen(RequestBuilders.didOpen().uri(buildFileUri).text(text).build());
        client.clear();
        server.didSave(RequestBuilders.didSave().uri(buildFileUri).build());
        assertThat(client.logged.stream().map(MessageParams::getMessage).toList(), hasItem(allOf(
                containsString("Failed to load Smithy projects"),
                containsString("Dependency resolution failed"))));
    }

    // Checks that a save 1 ns before retryAt doesn't retry, and a save at retryAt retries and fails
    private static void assertSaveRetriesDependencyResolution(
            SmithyLanguageServer server,
            StubClient client,
            String uri,
            AtomicLong nanoTime,
            long retryAt
    ) {
        client.clear();
        nanoTime.set(retryAt - 1);
        server.didSave(RequestBuilders.didSave().uri(uri).build());
        assertThat(client.logged.stream().map(MessageParams::getMessage).toList(),
                not(hasItem(containsString("Failed to load Smithy projects"))));

        nanoTime.set(retryAt);
        server.didSave(RequestBuilders.didSave().uri(uri).build());
        assertThat(client.logged.stream().map(MessageParams::getMessage).toList(), hasItem(allOf(
                containsString("Failed to load Smithy projects"),
                containsString("Dependency resolution failed"))));
    }

    private static long seconds(long seconds) {
        return TimeUnit.SECONDS.toNanos(seconds);
    }

    private static final String DEPENDENCY_RETRY_MODEL = safeString("""
            $version: "2"
            namespace com.foo
            use com.example#retried
            @retried
            string Foo
            """);

    private static TestWorkspace dependencyRetryWorkspace(int port) {
        return TestWorkspace.builder()
                .withSourceFile("main.smithy", DEPENDENCY_RETRY_MODEL)
                .withConfig(SmithyBuildConfig.builder()
                        .version("1")
                        .sources(List.of("main.smithy"))
                        .maven(MavenConfig.builder()
                                .repositories(Set.of(MavenRepository.builder()
                                        .url("http://localhost:" + port + "/")
                                        .build()))
                                .dependencies(List.of("com.example:retried:1.0.0"))
                                .build())
                        .build())
                .build();
    }

    private static SmithyLanguageServer initWithNanoTime(
            TestWorkspace workspace,
            StubClient client,
            AtomicLong nanoTime
    ) throws Exception {
        SmithyLanguageServer server = new SmithyLanguageServer(new ServerState(nanoTime::get));
        server.connect(client);
        server.initialize(RequestBuilders.initialize()
                .workspaceFolder(workspace.getRoot().toUri().toString(), workspace.getName())
                .build())
                .get();
        // Nothing listens on the port yet, so the first load fails to resolve the dependency
        assertThat(client.logged.stream().map(MessageParams::getMessage).toList(), hasItem(allOf(
                containsString("Failed to load Smithy projects"),
                containsString("Dependency resolution failed"))));
        return server;
    }

    private interface ThrowingRunnable {
        void run() throws Exception;
    }

    // Resolves into an empty cache, so the dependency isn't already cached in ~/.m2
    private static void withMavenCache(ThrowingRunnable runnable) throws Exception {
        String property = "SMITHY_MAVEN_CACHE";
        Path cache = Files.createTempDirectory("maven-cache");
        String previous = System.setProperty(property, cache.toString());
        try {
            runnable.run();
        } finally {
            if (previous == null) {
                System.clearProperty(property);
            } else {
                System.setProperty(property, previous);
            }
        }
    }

    private static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }

    // Serves com.example:retried:1.0.0, a jar with a Smithy model that defines the com.example#retried trait
    private static HttpServer startMavenRepository(int port) throws IOException {
        String pom = """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                    <modelVersion>4.0.0</modelVersion>
                    <groupId>com.example</groupId>
                    <artifactId>retried</artifactId>
                    <version>1.0.0</version>
                </project>
                """;
        ByteArrayOutputStream jar = new ByteArrayOutputStream();
        try (JarOutputStream out = new JarOutputStream(jar)) {
            out.putNextEntry(new ZipEntry("META-INF/smithy/manifest"));
            out.write("retried.smithy\n".getBytes(StandardCharsets.UTF_8));
            out.putNextEntry(new ZipEntry("META-INF/smithy/retried.smithy"));
            out.write("""
                    $version: "2"
                    namespace com.example
                    @trait
                    structure retried {}
                    """.getBytes(StandardCharsets.UTF_8));
        }
        Map<String, byte[]> files = Map.of(
                "/com/example/retried/1.0.0/retried-1.0.0.pom", pom.getBytes(StandardCharsets.UTF_8),
                "/com/example/retried/1.0.0/retried-1.0.0.jar", jar.toByteArray());
        HttpServer server = HttpServer.create(new InetSocketAddress("localhost", port), 0);
        server.createContext("/", exchange -> {
            byte[] body = files.get(exchange.getRequestURI().getPath());
            if (body == null) {
                exchange.sendResponseHeaders(404, -1);
            } else {
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
            exchange.close();
        });
        server.start();
        return server;
    }

    public static SmithyLanguageServer initFromWorkspace(TestWorkspace workspace) {
        return initFromWorkspace(workspace, new StubClient());
    }

    public static SmithyLanguageServer initFromWorkspace(TestWorkspace workspace, LanguageClient client) {
        try {
            SmithyLanguageServer server = new SmithyLanguageServer();
            server.connect(client);

            server.initialize(RequestBuilders.initialize()
                    .workspaceFolder(workspace.getRoot().toUri().toString(), workspace.getName())
                    .build())
                    .get();

            return server;
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public static SmithyLanguageServer initFromWorkspaces(TestWorkspace... workspaces) {
        LanguageClient client = new StubClient();
        SmithyLanguageServer server = new SmithyLanguageServer();
        server.connect(client);

        RequestBuilders.Initialize initialize = RequestBuilders.initialize();
        for (TestWorkspace workspace : workspaces) {
            initialize.workspaceFolder(workspace.getRoot().toUri().toString(), workspace.getName());
        }

        try {
            server.initialize(initialize.build()).get();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }

        return server;
    }

    public static SmithyLanguageServer initFromRoot(Path root) {
        try {
            LanguageClient client = new StubClient();
            SmithyLanguageServer server = new SmithyLanguageServer();
            server.connect(client);

            server.initialize(new RequestBuilders.Initialize()
                    .workspaceFolder(root.toUri().toString(), "test")
                    .build())
                    .get();

            return server;
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }
}

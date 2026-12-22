package software.amazon.smithy.lsp;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import org.eclipse.lsp4j.FileChangeType;
import org.junit.jupiter.api.Test;

public class SmithyFilesRaceTest {
    @Test
    public void referencesDuringFileCreateDelete() throws Exception {
        TestWorkspace workspace = TestWorkspace.emptyWithDirSource();
        String mainText = "$version: \"2\"\nnamespace com.foo\n\nstructure Foo {}\n";
        workspace.addModel("model/main.smithy", mainText);
        for (int i = 0; i < 200; i++) {
            workspace.addModel("model/f" + i + ".smithy",
                    "$version: \"2\"\nnamespace com.foo\n\nstructure S" + i + " {\n    a: Foo\n}\n");
        }
        SmithyLanguageServer server = SmithyLanguageServerTest.initFromWorkspace(workspace);
        String uri = workspace.getUri("model/main.smithy");
        server.didOpen(RequestBuilders.didOpen().uri(uri).text(mainText).build());
        String extraUri = workspace.getUri("model/extra.smithy");

        List<CompletableFuture<?>> requests = new ArrayList<>();
        for (int i = 0; i < 500; i++) {
            requests.add(server.references(RequestBuilders.positionRequest()
                    .uri(uri).line(3).character(11).buildReference()));
            FileChangeType type;
            if (i % 2 == 0) {
                workspace.addModel("model/extra.smithy", "$version: \"2\"\nnamespace com.foo\n");
                type = FileChangeType.Created;
            } else {
                workspace.deleteModel("model/extra.smithy");
                type = FileChangeType.Deleted;
            }
            server.didChangeWatchedFiles(RequestBuilders.didChangeWatchedFiles()
                    .event(extraUri, type).build());
        }

        int failed = 0;
        Throwable first = null;
        for (CompletableFuture<?> request : requests) {
            try {
                request.get();
            } catch (ExecutionException e) {
                failed++;
                first = first == null ? e.getCause() : first;
            }
        }
        if (failed > 0) {
            throw new AssertionError(failed + " of 500 references requests failed", first);
        }
    }
}

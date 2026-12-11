/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */

package software.amazon.smithy.lsp.project;

import static org.hamcrest.CoreMatchers.equalTo;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.arrayWithSize;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.emptyArray;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.startsWith;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static software.amazon.smithy.lsp.UtilMatchers.anOptionalOf;

import java.io.IOException;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.hamcrest.Matcher;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import software.amazon.smithy.lsp.ServerState;
import software.amazon.smithy.lsp.SmithyMatchers;
import software.amazon.smithy.lsp.TestWorkspace;
import software.amazon.smithy.lsp.document.Document;
import software.amazon.smithy.lsp.protocol.LspAdapter;
import software.amazon.smithy.model.Model;
import software.amazon.smithy.model.SourceLocation;
import software.amazon.smithy.model.loader.ModelAssembler;
import software.amazon.smithy.model.loader.ModelImportException;
import software.amazon.smithy.model.shapes.Shape;
import software.amazon.smithy.model.shapes.ShapeId;
import software.amazon.smithy.model.shapes.StringShape;
import software.amazon.smithy.model.traits.LengthTrait;
import software.amazon.smithy.model.traits.PatternTrait;
import software.amazon.smithy.model.traits.TagsTrait;
import software.amazon.smithy.model.validation.Severity;
import software.amazon.smithy.model.validation.ValidatedResult;
import software.amazon.smithy.model.validation.ValidationEvent;
import software.amazon.smithy.model.validation.Validator;

public class ProjectTest {
    @Test
    public void changeFileApplyingSimpleTrait() {
        String m1 = """
                $version: "2"
                namespace com.foo
                string Foo
                apply Bar @length(min: 1)
                """;
        String m2 = """
                $version: "2"
                namespace com.foo
                string Bar
                """;
        TestWorkspace workspace = TestWorkspace.multipleModels(m1, m2);
        Project project = load(workspace.getRoot());

        Shape bar = project.modelResult().unwrap().expectShape(ShapeId.from("com.foo#Bar"));
        assertThat(bar.hasTrait("length"), is(true));
        assertThat(bar.expectTrait(LengthTrait.class).getMin(), anOptionalOf(equalTo(1L)));

        String uri = workspace.getUri("model-0.smithy");
        Document document = project.getProjectFile(uri).document();
        document.applyEdit(LspAdapter.point(document.end()), "\n");

        project.updateModelWithoutValidating(uri);

        bar = project.modelResult().unwrap().expectShape(ShapeId.from("com.foo#Bar"));
        assertThat(bar.hasTrait("length"), is(true));
        assertThat(bar.expectTrait(LengthTrait.class).getMin(), anOptionalOf(equalTo(1L)));
    }

    @Test
    public void changeFileApplyingListTrait() {
        String m1 = """
                $version: "2"
                namespace com.foo
                string Foo
                apply Bar @tags(["foo"])
                """;
        String m2 = """
                $version: "2"
                namespace com.foo
                string Bar
                """;
        TestWorkspace workspace = TestWorkspace.multipleModels(m1, m2);
        Project project = load(workspace.getRoot());

        Shape bar = project.modelResult().unwrap().expectShape(ShapeId.from("com.foo#Bar"));
        assertThat(bar.hasTrait("tags"), is(true));
        assertThat(bar.expectTrait(TagsTrait.class).getTags(), containsInAnyOrder("foo"));

        String uri = workspace.getUri("model-0.smithy");
        Document document = project.getProjectFile(uri).document();
        document.applyEdit(LspAdapter.point(document.end()), "\n");

        project.updateModelWithoutValidating(uri);

        bar = project.modelResult().unwrap().expectShape(ShapeId.from("com.foo#Bar"));
        assertThat(bar.hasTrait("tags"), is(true));
        assertThat(bar.expectTrait(TagsTrait.class).getTags(), containsInAnyOrder("foo"));
    }

    @Test
    public void changeFileApplyingListTraitWithUnrelatedDependencies() {
        String m1 = """
                $version: "2"
                namespace com.foo
                string Foo
                apply Bar @tags(["foo"])
                """;
        String m2 = """
                $version: "2"
                namespace com.foo
                string Bar
                string Baz
                """;
        String m3 = """
                $version: "2"
                namespace com.foo
                apply Baz @length(min: 1)
                """;
        TestWorkspace workspace = TestWorkspace.multipleModels(m1, m2, m3);
        Project project = load(workspace.getRoot());

        Shape bar = project.modelResult().unwrap().expectShape(ShapeId.from("com.foo#Bar"));
        Shape baz = project.modelResult().unwrap().expectShape(ShapeId.from("com.foo#Baz"));
        assertThat(bar.hasTrait("tags"), is(true));
        assertThat(bar.expectTrait(TagsTrait.class).getTags(), containsInAnyOrder("foo"));
        assertThat(baz.hasTrait("length"), is(true));
        assertThat(baz.expectTrait(LengthTrait.class).getMin(), anOptionalOf(equalTo(1L)));

        String uri = workspace.getUri("model-0.smithy");
        Document document = project.getProjectFile(uri).document();
        document.applyEdit(LspAdapter.point(document.end()), "\n");

        project.updateModelWithoutValidating(uri);

        bar = project.modelResult().unwrap().expectShape(ShapeId.from("com.foo#Bar"));
        baz = project.modelResult().unwrap().expectShape(ShapeId.from("com.foo#Baz"));
        assertThat(bar.hasTrait("tags"), is(true));
        assertThat(bar.expectTrait(TagsTrait.class).getTags(), containsInAnyOrder("foo"));
        assertThat(baz.hasTrait("length"), is(true));
        assertThat(baz.expectTrait(LengthTrait.class).getMin(), anOptionalOf(equalTo(1L)));
    }

    @Test
    public void changingFileApplyingListTraitWithRelatedDependencies() {
        String m1 = """
                $version: "2"
                namespace com.foo
                string Foo
                apply Bar @tags(["foo"])
                """;
        String m2 = """
                $version: "2"
                namespace com.foo
                string Bar
                """;
        String m3 = """
                $version: "2"
                namespace com.foo
                apply Bar @length(min: 1)
                """;
        TestWorkspace workspace = TestWorkspace.multipleModels(m1, m2, m3);
        Project project = load(workspace.getRoot());

        Shape bar = project.modelResult().unwrap().expectShape(ShapeId.from("com.foo#Bar"));
        assertThat(bar.hasTrait("tags"), is(true));
        assertThat(bar.expectTrait(TagsTrait.class).getTags(), containsInAnyOrder("foo"));
        assertThat(bar.hasTrait("length"), is(true));
        assertThat(bar.expectTrait(LengthTrait.class).getMin(), anOptionalOf(equalTo(1L)));

        String uri = workspace.getUri("model-0.smithy");
        Document document = project.getProjectFile(uri).document();
        document.applyEdit(LspAdapter.point(document.end()), "\n");

        project.updateModelWithoutValidating(uri);

        bar = project.modelResult().unwrap().expectShape(ShapeId.from("com.foo#Bar"));
        assertThat(bar.hasTrait("tags"), is(true));
        assertThat(bar.expectTrait(TagsTrait.class).getTags(), containsInAnyOrder("foo"));
        assertThat(bar.hasTrait("length"), is(true));
        assertThat(bar.expectTrait(LengthTrait.class).getMin(), anOptionalOf(equalTo(1L)));
    }

    @Test
    public void changingFileApplyingListTraitWithRelatedArrayTraitDependencies() {
        String m1 = """
                $version: "2"
                namespace com.foo
                string Foo
                apply Bar @tags(["foo"])
                """;
        String m2 = """
                $version: "2"
                namespace com.foo
                string Bar
                """;
        String m3 = """
                $version: "2"
                namespace com.foo
                apply Bar @tags(["bar"])
                """;
        TestWorkspace workspace = TestWorkspace.multipleModels(m1, m2, m3);
        Project project = load(workspace.getRoot());

        Shape bar = project.modelResult().unwrap().expectShape(ShapeId.from("com.foo#Bar"));
        assertThat(bar.hasTrait("tags"), is(true));
        assertThat(bar.expectTrait(TagsTrait.class).getTags(), containsInAnyOrder("foo", "bar"));

        String uri = workspace.getUri("model-0.smithy");
        Document document = project.getProjectFile(uri).document();
        document.applyEdit(LspAdapter.point(document.end()), "\n");

        project.updateModelWithoutValidating(uri);

        bar = project.modelResult().unwrap().expectShape(ShapeId.from("com.foo#Bar"));
        assertThat(bar.hasTrait("tags"), is(true));
        assertThat(bar.expectTrait(TagsTrait.class).getTags(), containsInAnyOrder("foo", "bar"));
    }

    @Test
    public void changingFileWithDependencies() {
        String m1 = """
                $version: "2"
                namespace com.foo
                string Foo
                """;
        String m2 = """
                $version: "2"
                namespace com.foo
                string Bar
                apply Foo @length(min: 1)
                """;
        TestWorkspace workspace = TestWorkspace.multipleModels(m1, m2);
        Project project = load(workspace.getRoot());

        Shape foo = project.modelResult().unwrap().expectShape(ShapeId.from("com.foo#Foo"));
        assertThat(foo.hasTrait("length"), is(true));
        assertThat(foo.expectTrait(LengthTrait.class).getMin(), anOptionalOf(equalTo(1L)));

        String uri = workspace.getUri("model-0.smithy");
        Document document = project.getProjectFile(uri).document();
        document.applyEdit(LspAdapter.point(document.end()), "\n");

        project.updateModelWithoutValidating(uri);

        foo = project.modelResult().unwrap().expectShape(ShapeId.from("com.foo#Foo"));
        assertThat(foo.hasTrait("length"), is(true));
        assertThat(foo.expectTrait(LengthTrait.class).getMin(), anOptionalOf(equalTo(1L)));
    }

    @Test
    public void changingFileWithArrayDependencies() {
        String m1 = """
                $version: "2"
                namespace com.foo
                string Foo
                """;
        String m2 = """
                $version: "2"
                namespace com.foo
                string Bar
                apply Foo @tags(["foo"])
                """;
        TestWorkspace workspace = TestWorkspace.multipleModels(m1, m2);
        Project project = load(workspace.getRoot());

        Shape foo = project.modelResult().unwrap().expectShape(ShapeId.from("com.foo#Foo"));
        assertThat(foo.hasTrait("tags"), is(true));
        assertThat(foo.expectTrait(TagsTrait.class).getTags(), containsInAnyOrder("foo"));

        String uri = workspace.getUri("model-0.smithy");
        Document document = project.getProjectFile(uri).document();
        document.applyEdit(LspAdapter.point(document.end()), "\n");

        project.updateModelWithoutValidating(uri);

        foo = project.modelResult().unwrap().expectShape(ShapeId.from("com.foo#Foo"));
        assertThat(foo.hasTrait("tags"), is(true));
        assertThat(foo.expectTrait(TagsTrait.class).getTags(), containsInAnyOrder("foo"));
    }

    @Test
    public void changingFileWithMixedArrayDependencies() {
        String m1 = """
                $version: "2"
                namespace com.foo
                @tags(["foo"])
                string Foo
                """;
        String m2 = """
                $version: "2"
                namespace com.foo
                string Bar
                apply Foo @tags(["foo"])
                """;
        TestWorkspace workspace = TestWorkspace.multipleModels(m1, m2);
        Project project = load(workspace.getRoot());

        Shape foo = project.modelResult().unwrap().expectShape(ShapeId.from("com.foo#Foo"));
        assertThat(foo.hasTrait("tags"), is(true));
        assertThat(foo.expectTrait(TagsTrait.class).getTags(), containsInAnyOrder("foo", "foo"));

        String uri = workspace.getUri("model-0.smithy");
        Document document = project.getProjectFile(uri).document();
        document.applyEdit(LspAdapter.point(document.end()), "\n");

        project.updateModelWithoutValidating(uri);

        foo = project.modelResult().unwrap().expectShape(ShapeId.from("com.foo#Foo"));
        assertThat(foo.hasTrait("tags"), is(true));
        assertThat(foo.expectTrait(TagsTrait.class).getTags(), containsInAnyOrder("foo", "foo"));
    }

    @Test
    public void changingFileWithArrayDependenciesWithDependencies() {
        String m1 = """
                $version: "2"
                namespace com.foo
                string Foo
                """;
        String m2 = """
                $version: "2"
                namespace com.foo
                string Bar
                apply Foo @tags(["foo"])
                """;
        String m3 = """
                $version: "2"
                namespace com.foo
                apply Bar @length(min: 1)
                """;
        TestWorkspace workspace = TestWorkspace.multipleModels(m1, m2, m3);
        Project project = load(workspace.getRoot());

        Shape foo = project.modelResult().unwrap().expectShape(ShapeId.from("com.foo#Foo"));
        Shape bar = project.modelResult().unwrap().expectShape(ShapeId.from("com.foo#Bar"));
        assertThat(foo.hasTrait("tags"), is(true));
        assertThat(foo.expectTrait(TagsTrait.class).getTags(), containsInAnyOrder("foo"));
        assertThat(bar.hasTrait("length"), is(true));
        assertThat(bar.expectTrait(LengthTrait.class).getMin(), anOptionalOf(equalTo(1L)));

        String uri = workspace.getUri("model-0.smithy");
        Document document = project.getProjectFile(uri).document();
        document.applyEdit(LspAdapter.point(document.end()), "\n");

        project.updateModelWithoutValidating(uri);

        foo = project.modelResult().unwrap().expectShape(ShapeId.from("com.foo#Foo"));
        bar = project.modelResult().unwrap().expectShape(ShapeId.from("com.foo#Bar"));
        assertThat(foo.hasTrait("tags"), is(true));
        assertThat(foo.expectTrait(TagsTrait.class).getTags(), containsInAnyOrder("foo"));
        assertThat(bar.hasTrait("length"), is(true));
        assertThat(bar.expectTrait(LengthTrait.class).getMin(), anOptionalOf(equalTo(1L)));
    }

    @Test
    public void removingSimpleApply() {
        String m1 = """
                $version: "2"
                namespace com.foo
                apply Bar @length(min: 1)
                """;
        String m2 = """
                $version: "2"
                namespace com.foo
                string Bar
                """;
        String m3 = """
                $version: "2"
                namespace com.foo
                apply Bar @pattern("a")
                """;
        TestWorkspace workspace = TestWorkspace.multipleModels(m1, m2, m3);
        Project project = load(workspace.getRoot());

        Shape bar = project.modelResult().unwrap().expectShape(ShapeId.from("com.foo#Bar"));
        assertThat(bar.hasTrait("pattern"), is(true));
        assertThat(bar.expectTrait(PatternTrait.class).getPattern().pattern(), equalTo("a"));
        assertThat(bar.hasTrait("length"), is(true));
        assertThat(bar.expectTrait(LengthTrait.class).getMin(), anOptionalOf(equalTo(1L)));

        String uri = workspace.getUri("model-0.smithy");
        Document document = project.getProjectFile(uri).document();
        document.applyEdit(LspAdapter.lineSpan(2, 0, document.lineEnd(2)), "");

        project.updateModelWithoutValidating(uri);

        bar = project.modelResult().unwrap().expectShape(ShapeId.from("com.foo#Bar"));
        assertThat(bar.hasTrait("pattern"), is(true));
        assertThat(bar.expectTrait(PatternTrait.class).getPattern().pattern(), equalTo("a"));
        assertThat(bar.hasTrait("length"), is(false));
    }

    @Test
    public void removingArrayApply() {
        String m1 = """
                $version: "2"
                namespace com.foo
                apply Bar @tags(["foo"])
                """;
        String m2 = """
                $version: "2"
                namespace com.foo
                string Bar
                """;
        String m3 = """
                $version: "2"
                namespace com.foo
                apply Bar @tags(["bar"])
                """;
        TestWorkspace workspace = TestWorkspace.multipleModels(m1, m2, m3);
        Project project = load(workspace.getRoot());

        Shape bar = project.modelResult().unwrap().expectShape(ShapeId.from("com.foo#Bar"));
        assertThat(bar.hasTrait("tags"), is(true));
        assertThat(bar.expectTrait(TagsTrait.class).getTags(), containsInAnyOrder("foo", "bar"));

        String uri = workspace.getUri("model-0.smithy");
        Document document = project.getProjectFile(uri).document();
        document.applyEdit(LspAdapter.lineSpan(2, 0, document.lineEnd(2)), "");

        project.updateModelWithoutValidating(uri);

        bar = project.modelResult().unwrap().expectShape(ShapeId.from("com.foo#Bar"));
        assertThat(bar.hasTrait("tags"), is(true));
        assertThat(bar.expectTrait(TagsTrait.class).getTags(), containsInAnyOrder("bar"));
    }

    @Test
    public void loadsEmptyProjectWhenThereAreNoConfigFiles() throws Exception {
        Path root = Files.createTempDirectory("foo");
        Project project = load(root);

        assertThat(project.type(), equalTo(Project.Type.EMPTY));
    }

    @Test
    public void changingTraitWithSourceLocationNone() {
        // Manually construct a Project with a model containing a trait with SourceLocation.NONE,
        // since this test can't rely on any specific trait always having SourceLocation.NONE, as
        // it may be fixed upstream.
        Path root = Path.of("foo").toAbsolutePath();
        String fooPath = root.resolve("foo.smithy").toString();
        SmithyFile fooSmithyFile = SmithyFile.create(fooPath, Document.of("""
                $version: "2"
                namespace com.foo
                @length(max: 10)
                string Foo
                """));
        Map<String, SmithyFile> smithyFiles = new HashMap<>();
        smithyFiles.put(fooPath, fooSmithyFile);
        Model model = Model.builder()
                .addShape(StringShape.builder()
                        .id("com.foo#Foo")
                        .source(fooPath, 4, 1)
                        .addTrait(LengthTrait.builder()
                                .sourceLocation(SourceLocation.NONE)
                                .min(1L)
                                .build())
                        .build())
                .build();
        ValidatedResult<Model> modelResult = ValidatedResult.fromValue(model);
        Project.RebuildIndex rebuildIndex = Project.RebuildIndex.create(modelResult);

        Project project = new Project(
                root,
                ProjectConfig.empty(),
                BuildFiles.of(List.of()),
                smithyFiles,
                Model::assembler,
                Project.Type.DETACHED,
                modelResult,
                rebuildIndex,
                LoadFailures.NONE,
                List.of()
        );

        assertThat(project.modelResult(), SmithyMatchers.hasValue(SmithyMatchers.hasShapeWithId("com.foo#Foo")));
        assertThat(project.modelResult().getValidationEvents(), empty());

        String fooUri = LspAdapter.toUri(fooPath);
        project.updateModelWithoutValidating(fooUri);

        assertThat(project.modelResult(), SmithyMatchers.hasValue(SmithyMatchers.hasShapeWithId("com.foo#Foo")));
        assertThat(project.modelResult().getValidationEvents(), empty());
    }

    @Test
    public void removingSharedInlineCollectionFromItsDefiningFileKeepsItForOtherFiles() {
        String m1 = """
                $version: "2.1"
                namespace com.foo
                structure A {
                    a: [String]
                    nested: {String: [String]}
                }
                """;
        String m2 = """
                $version: "2.1"
                namespace com.foo
                structure B {
                    b: [String]
                    nested: {String: [String]}
                }
                """;
        // Identical inline collections share a synthetic shape, which is defined in only
        // one of the files, depending on load order.
        List<ShapeId> syntheticIds = List.of(
                ShapeId.from("com.foo#_SyntheticListOf__String"),
                ShapeId.from("com.foo#_SyntheticMapOf__String_To___SyntheticListOf__String"));
        for (ShapeId syntheticId : syntheticIds) {
            TestWorkspace workspace = TestWorkspace.multipleModels(m1, m2);
            Project project = load(workspace.getRoot());
            assertThat(errors(project.modelResult()), empty());

            String definingPath = project.modelResult().unwrap().expectShape(syntheticId)
                    .getSourceLocation().getFilename();
            String uri = LspAdapter.toUri(definingPath);
            Document document = project.getProjectFile(uri).document();
            document.applyEdit(null, """
                    $version: "2.1"
                    namespace com.foo
                    string Other
                    """);
            project.updateAndValidateModel(uri);

            assertThat(errors(project.modelResult()), empty());
            assertThat(project.modelResult().unwrap().getShape(syntheticId).isPresent(), is(true));
        }
    }

    @Test
    public void keepsPreviousModelWhenLoadingThrows() {
        Path root = Path.of("foo").toAbsolutePath();
        String path = root.resolve("main.smithy").toString();
        AtomicBoolean failing = new AtomicBoolean();
        Project project = projectFailingToLoad(failing::get, root, Map.of(path, """
                $version: "2.1"
                namespace com.foo
                @unknown
                string A
                """));
        String uri = LspAdapter.toUri(path);

        failing.set(true);
        setText(project, uri, """
                $version: "2.1"
                namespace com.foo
                @unknown
                string A
                structure B {}
                """);
        project.updateModelWithoutValidating(uri);

        // The exception has no location, so the error is at the start of the file, and the file's
        // events from the previous model are left out, since they're located in its previous text
        Matcher<ValidationEvent> failure = allOf(
                SmithyMatchers.eventWithMessage(
                        startsWith("Failed to load model, so changes to this file aren't loaded: Odd number of hex")),
                SmithyMatchers.eventWithSourceLocation(equalTo(new SourceLocation(path, 1, 1))));
        assertThat(project.modelResult().getValidationEvents(), contains(failure));
        assertThat(project.modelResult(), SmithyMatchers.hasValue(SmithyMatchers.hasShapeWithId("com.foo#A")));
        assertThat(hasShape(project, "com.foo#B"), is(false));

        // A failure that lasts keeps a single error
        project.updateModelWithoutValidating(uri);

        assertThat(project.modelResult().getValidationEvents(), contains(failure));

        failing.set(false);
        project.updateModelWithoutValidating(uri);

        assertThat(project.modelResult().getValidationEvents(), contains(
                SmithyMatchers.eventWithId(equalTo("Model.UnresolvedTrait"))));
        assertThat(hasShape(project, "com.foo#B"), is(true));
    }

    @Test
    public void fileUpdatedWhileTheModelFailsToLoadGetsTheErrorToo() {
        Path root = Path.of("foo").toAbsolutePath();
        String pathA = root.resolve("a.smithy").toString();
        String pathB = root.resolve("b.smithy").toString();
        AtomicBoolean failing = new AtomicBoolean();
        Project project = projectFailingToLoad(failing::get, root, Map.of(
                pathA, """
                        $version: "2.1"
                        namespace com.foo
                        string A
                        """,
                pathB, """
                        $version: "2.1"
                        namespace com.foo
                        @unknown
                        string B
                        """));
        String uriA = LspAdapter.toUri(pathA);
        String uriB = LspAdapter.toUri(pathB);

        failing.set(true);
        setText(project, uriA, """
                $version: "2.1"
                namespace com.foo
                structure A {}
                """);
        project.updateModelWithoutValidating(uriA);
        setText(project, uriB, """
                $version: "2.1"
                namespace com.foo
                @unknown
                string B
                string NewB
                """);
        Set<String> changedPaths = project.updateModelWithoutValidating(uriB, () -> false);

        // Loading still throws, so B's update is lost too, and B gets the error instead of its
        // events from the previous model. A's diagnostics are unchanged.
        assertThat(project.modelResult().getValidationEvents(), containsInAnyOrder(
                SmithyMatchers.eventWithSourceLocation(equalTo(new SourceLocation(pathA, 1, 1))),
                SmithyMatchers.eventWithSourceLocation(equalTo(new SourceLocation(pathB, 1, 1)))));
        assertThat(hasShape(project, "com.foo#NewB"), is(false));
        assertThat(changedPaths, contains(pathB));

        failing.set(false);
        changedPaths = project.updateModelWithoutValidating(uriA, () -> false);

        // B's lost update is made with A's
        assertThat(project.modelResult().getValidationEvents(), contains(allOf(
                SmithyMatchers.eventWithId(equalTo("Model.UnresolvedTrait")),
                SmithyMatchers.eventWithSourceLocation(equalTo(new SourceLocation(pathB, 3, 1))))));
        assertThat(hasShape(project, "com.foo#NewB"), is(true));
        assertThat(changedPaths, containsInAnyOrder(pathA, pathB));
    }

    @Test
    public void fileThatStillFailsToLoadKeepsTheErrorWhenAnotherIsFixed() {
        Path root = Path.of("foo").toAbsolutePath();
        String pathA = root.resolve("a.smithy").toString();
        String pathB = root.resolve("b.smithy").toString();
        Project project = projectOf(root, Map.of(
                pathA, """
                        $version: "2.1"
                        namespace com.foo
                        string A
                        """,
                pathB, """
                        $version: "2.1"
                        namespace com.foo
                        string B
                        """));
        String uriA = LspAdapter.toUri(pathA);
        String uriB = LspAdapter.toUri(pathB);

        setText(project, uriA, """
                $version: "2.1"
                namespace com.foo
                structure A {
                    data: Blob = #hex "a"
                }
                """);
        project.updateModelWithoutValidating(uriA);
        setText(project, uriB, """
                $version: "2.1"
                namespace com.foo
                structure B {
                    data: Blob = #hex "b"
                }
                """);
        project.updateModelWithoutValidating(uriB);
        setText(project, uriA, """
                $version: "2.1"
                namespace com.foo
                string A
                string FixedA
                """);
        project.updateModelWithoutValidating(uriA);

        // B's literal still fails to decode, so B keeps the error at it, and A's fix is loaded
        assertThat(project.modelResult().getValidationEvents(), contains(
                SmithyMatchers.eventWithSourceLocation(equalTo(new SourceLocation(pathB, 4, 18)))));
        assertThat(hasShape(project, "com.foo#FixedA"), is(true));
    }

    @Test
    public void addedFileLostToAFailureIsReloadedFromItsDocument() throws Exception {
        Path root = Files.createTempDirectory("lost-add");
        String pathA = root.resolve("a.smithy").toString();
        String pathC = root.resolve("c.smithy").toString();
        AtomicBoolean failing = new AtomicBoolean();
        Project project = projectFailingToLoad(failing::get, root, Map.of(pathA, """
                $version: "2.1"
                namespace com.foo
                string A
                """));
        Files.writeString(Path.of(pathC), """
                $version: "2.1"
                namespace com.foo
                structure C {}
                """);
        String uriC = LspAdapter.toUri(pathC);

        failing.set(true);
        project.updateFiles(Set.of(uriC), Set.of());

        assertThat(project.modelResult().getValidationEvents(), contains(
                SmithyMatchers.eventWithSourceLocation(equalTo(new SourceLocation(pathC, 1, 1)))));
        assertThat(hasShape(project, "com.foo#C"), is(false));

        // The added file is in the project, so its lost update is made from its document, not from disk
        Files.delete(Path.of(pathC));
        setText(project, uriC, """
                $version: "2.1"
                namespace com.foo
                structure C {
                    c: String
                }
                """);
        failing.set(false);
        project.updateModelWithoutValidating(LspAdapter.toUri(pathA));

        assertThat(project.modelResult().getValidationEvents(), empty());
        assertThat(hasShape(project, "com.foo#C$c"), is(true));
    }

    @Test
    public void updatesLostToAFailureBeforeAssemblingAreMadeAgain() {
        Path root = Path.of("foo").toAbsolutePath();
        String pathA = root.resolve("a.smithy").toString();
        String pathB = root.resolve("b.smithy").toString();
        Project project = projectOf(root, Map.of(
                pathA, """
                        $version: "2"
                        namespace com.foo
                        string A
                        """,
                pathB, """
                        $version: "2"
                        namespace com.foo
                        string B
                        """));

        // Reading the added file throws after b.smithy is removed from the project. With no file
        // left to report it on, the failure is only logged.
        project.updateFiles(Set.of(LspAdapter.toUri(root.resolve("missing.smithy").toString())),
                Set.of(LspAdapter.toUri(pathB)));

        assertThat(project.modelResult().getValidationEvents(), empty());
        assertThat(hasShape(project, "com.foo#B"), is(true));

        project.updateModelWithoutValidating(LspAdapter.toUri(pathA));

        assertThat(hasShape(project, "com.foo#B"), is(false));
    }

    @Test
    public void keepsModelLoadedWithoutValidationWhenValidationThrows() {
        Path root = Path.of("foo").toAbsolutePath();
        String path = root.resolve("main.smithy").toString();
        AtomicReference<RuntimeException> failure = new AtomicReference<>();
        Project project = projectWithFailingValidator(failure, root, Map.of(path, """
                $version: "2"
                namespace com.foo
                string A
                """));
        String uri = LspAdapter.toUri(path);

        failure.set(new NullPointerException());
        setText(project, uri, """
                $version: "2"
                namespace com.foo
                string A
                string NewShape
                """);
        project.updateAndValidateModel(uri);

        // An exception without a message is described by its type
        assertThat(project.modelResult().getValidationEvents(), contains(allOf(
                SmithyMatchers.eventWithMessage(equalTo("Failed to validate model: java.lang.NullPointerException")),
                SmithyMatchers.eventWithSourceLocation(equalTo(new SourceLocation(path, 1, 1))))));
        assertThat(hasShape(project, "com.foo#NewShape"), is(true));
    }

    @Test
    public void appliesRemovalWhenValidationThrows() {
        Path root = Path.of("foo").toAbsolutePath();
        String pathA = root.resolve("a.smithy").toString();
        String pathB = root.resolve("b.smithy").toString();
        AtomicReference<RuntimeException> failure = new AtomicReference<>();
        Project project = projectWithFailingValidator(failure, root, Map.of(
                pathA, """
                        $version: "2"
                        namespace com.foo
                        string A
                        """,
                pathB, """
                        $version: "2"
                        namespace com.foo
                        string B
                        """));

        failure.set(new IllegalStateException("boom"));
        project.updateFiles(Set.of(), Set.of(LspAdapter.toUri(pathB)));

        // The removed file isn't in the project, so the failure is only logged
        assertThat(project.modelResult().getValidationEvents(), empty());
        assertThat(hasShape(project, "com.foo#B"), is(false));
    }

    @Test
    public void logsAFailureThatKeepsHappeningAtSevereOnce() {
        Path root = Path.of("foo").toAbsolutePath();
        String path = root.resolve("main.smithy").toString();
        AtomicReference<RuntimeException> failure = new AtomicReference<>();
        Project project = projectWithFailingValidator(failure, root, Map.of(path, """
                $version: "2"
                namespace com.foo
                string A
                """));
        String uri = LspAdapter.toUri(path);
        // Like the copy that the parallel stream validators run in rethrows from another thread
        failure.set(new IllegalStateException(new IllegalStateException("boom")));
        // Records are published on the thread that logs them, so other tests' rebuilds are left out
        Thread testThread = Thread.currentThread();
        List<Level> levels = new ArrayList<>();
        Handler handler = new Handler() {
            @Override
            public void publish(LogRecord record) {
                if (Thread.currentThread() == testThread && record.getThrown() != null) {
                    levels.add(record.getLevel());
                }
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        Logger logger = Logger.getLogger(Project.class.getName());
        Level previousLevel = logger.getLevel();
        logger.setLevel(Level.ALL);
        logger.addHandler(handler);
        try {
            // Unvalidated updates in between succeed, which doesn't make the failure new again
            project.updateAndValidateModel(uri);
            project.updateModelWithoutValidating(uri);
            project.updateAndValidateModel(uri);
        } finally {
            logger.removeHandler(handler);
            logger.setLevel(previousLevel);
        }

        assertThat(levels, contains(Level.SEVERE, Level.FINE));
        assertThat(project.modelResult().getValidationEvents(), contains(
                SmithyMatchers.eventWithMessage(equalTo("Failed to validate model: boom"))));
    }

    @Test
    public void modelAssemblyExceptionsBecomeErrorEvents() {
        String m1 = """
                $version: "2.1"
                namespace com.foo
                structure Foo {
                    data: Blob
                }
                """;
        TestWorkspace workspace = TestWorkspace.multipleModels(m1);
        Project project = load(workspace.getRoot());
        String uri = workspace.getUri("model-0.smithy");

        Document document = project.getProjectFile(uri).document();
        document.applyEdit(null, """
                $version: "2.1"
                namespace com.foo
                structure Foo {
                    data: Blob = #hex "a"
                }
                """);
        project.updateAndValidateModel(uri);

        // The previous model is kept
        assertThat(project.modelResult().getResult().isPresent(), is(true));
        assertThat(project.modelResult().getResult().get().getShape(ShapeId.from("com.foo#Foo")).isPresent(),
                is(true));
        List<ValidationEvent> errors = errors(project.modelResult());
        assertThat(errors.size(), is(1));
        assertThat(errors.getFirst().getSourceLocation(),
                equalTo(new SourceLocation(LspAdapter.toPath(uri), 4, 18)));

        document.applyEdit(null, """
                $version: "2.1"
                namespace com.foo
                structure Foo {
                    data: Blob = #hex "ab"
                }
                """);
        project.updateAndValidateModel(uri);

        assertThat(errors(project.modelResult()), empty());
    }

    @Test
    public void modelAssemblyExceptionsOnLoadBecomeErrorEvents() {
        String m1 = """
                $version: "2.1"
                namespace com.foo
                @documentation(#b "\\q")
                string Foo
                """;
        TestWorkspace workspace = TestWorkspace.multipleModels(m1);
        Project project = load(workspace.getRoot());

        List<ValidationEvent> errors = errors(project.modelResult());
        assertThat(errors.size(), is(1));
        assertThat(errors.getFirst().getSourceLocation().getLine(), is(3));
    }

    @Test
    public void modelAssemblyExceptionsAreKeptUntilTheFileIsReloaded() {
        String m0 = """
                $version: "2.1"
                namespace com.foo
                structure A {
                    d: Blob = #hex "00"
                }
                """;
        String m1 = """
                $version: "2.1"
                namespace com.foo
                structure B {
                    b: String
                }
                """;
        TestWorkspace workspace = TestWorkspace.multipleModels(m0, m1);
        Project project = load(workspace.getRoot());
        String uri0 = workspace.getUri("model-0.smithy");
        String uri1 = workspace.getUri("model-1.smithy");
        String path0 = LspAdapter.toPath(uri0);

        project.getProjectFile(uri0).document().applyEdit(null, m0.replace("\"00\"", "\"0\""));
        project.updateAndValidateModel(uri0);
        assertThat(errors(project.modelResult()).stream().map(e -> e.getSourceLocation().getFilename()).toList(),
                contains(path0));

        project.getProjectFile(uri1).document().applyEdit(null, m1 + "structure NewShape {}\n");
        project.updateAndValidateModel(uri1);

        // The other file's change is applied, and the failure is still reported
        assertThat(project.modelResult().getResult().get().getShape(ShapeId.from("com.foo#NewShape")).isPresent(),
                is(true));
        List<ValidationEvent> errors = errors(project.modelResult());
        assertThat(errors.stream().map(e -> e.getSourceLocation().getFilename()).toList(), contains(path0));
        assertThat(errors.getFirst().getMessage(), containsString("Odd number of hex digits"));

        project.getProjectFile(uri0).document().applyEdit(null, m0);
        project.updateAndValidateModel(uri0);

        assertThat(errors(project.modelResult()), empty());
    }

    @Test
    public void modelAssemblyExceptionsAreLocatedAtTheInvalidLiteral() {
        String m0 = """
                $version: "2.1"
                namespace com.foo
                // #hex "a"
                /// #b "\\q"
                structure Foo {
                    valid: Blob = #hex "00"
                    pattern: String = #re ""\"
                        abc
                        ""\"
                    unresolved: Unknown
                }
                """;
        TestWorkspace workspace = TestWorkspace.multipleModels(m0);
        Project project = load(workspace.getRoot());
        String uri = workspace.getUri("model-0.smithy");
        String path = LspAdapter.toPath(uri);
        assertThat(errors(project.modelResult()).size(), is(1));

        // #re text blocks must start with a new line. The file's other errors are left out, since
        // they're from its last successful load, located in its text then.
        project.getProjectFile(uri).document().applyEdit(null, m0.replace("#re \"\"\"\n", "#re \"\"\"x\n"));
        project.updateAndValidateModel(uri);

        List<ValidationEvent> errors = errors(project.modelResult());
        assertThat(errors.stream().map(ValidationEvent::getSourceLocation).toList(),
                contains(new SourceLocation(path, 7, 23)));
        assertThat(errors, hasItem(SmithyMatchers.eventWithMessage(containsString("Text block must start"))));
    }

    @Test
    public void modelAssemblyExceptionsAreLocatedAtElidedMemberDefaults() {
        String m0 = """
                $version: "2.1"
                namespace com.foo
                @mixin
                structure M {
                    data: Blob
                }
                structure A with [M] {
                    $data = #hex "00"
                }
                """;
        TestWorkspace workspace = TestWorkspace.multipleModels(m0);
        Project project = load(workspace.getRoot());
        String uri = workspace.getUri("model-0.smithy");
        assertThat(errors(project.modelResult()), empty());

        project.getProjectFile(uri).document().applyEdit(null, m0.replace("\"00\"", "\"0\""));
        project.updateAndValidateModel(uri);

        List<ValidationEvent> errors = errors(project.modelResult());
        assertThat(errors.stream().map(ValidationEvent::getSourceLocation).toList(),
                contains(new SourceLocation(LspAdapter.toPath(uri), 8, 13)));
        assertThat(errors, hasItem(SmithyMatchers.eventWithMessage(containsString("Odd number of hex digits"))));
    }

    @Test
    public void modelAssemblyExceptionsBlameReloadedDependents() {
        String m0 = """
                $version: "2.1"
                metadata valid = #hex "00"
                namespace com.foo
                @tags(["a"])
                structure A {}
                """;
        String m1 = """
                $version: "2.1"
                namespace com.foo
                apply A @tags(["b"])
                structure B {
                    d: Blob = #hex "00"
                }
                """;
        TestWorkspace workspace = TestWorkspace.multipleModels(m0, m1);
        Project project = load(workspace.getRoot());
        String uri0 = workspace.getUri("model-0.smithy");
        String uri1 = workspace.getUri("model-1.smithy");
        String path1 = LspAdapter.toPath(uri1);

        project.getProjectFile(uri1).document().applyEdit(null, m1.replace("\"00\"", "\"0\""));
        project.updateAndValidateModel(uri1);

        // Reloading model-0 reloads model-1, which still fails, so it's left out instead
        project.getProjectFile(uri0).document().applyEdit(null, m0 + "structure NewShape {}\n");
        project.updateAndValidateModel(uri0);

        // Not model-0's valid literal
        assertThat(errors(project.modelResult()).stream().map(ValidationEvent::getSourceLocation).toList(),
                contains(new SourceLocation(path1, 5, 15)));
        assertThat(project.modelResult(), SmithyMatchers.hasValue(SmithyMatchers.hasShapeWithId("com.foo#NewShape")));
        assertThat(project.modelResult().getResult().get().getShape(ShapeId.from("com.foo#B")).isPresent(), is(false));

        project.getProjectFile(uri1).document().applyEdit(null, m1);
        project.updateAndValidateModel(uri1);

        assertThat(errors(project.modelResult()), empty());
        assertThat(project.modelResult(), SmithyMatchers.hasValue(allOf(
                SmithyMatchers.hasShapeWithId("com.foo#NewShape"),
                SmithyMatchers.hasShapeWithId("com.foo#B"))));
        assertThat(project.modelResult().unwrap().expectShape(ShapeId.from("com.foo#A"))
                .expectTrait(TagsTrait.class).getTags(), containsInAnyOrder("a", "b"));
    }

    @Test
    public void loadingLeavesOutFilesThatFailToLoad() {
        String m0 = """
                $version: "2.1"
                namespace com.foo
                structure A {
                    data: Blob = #hex "a"
                }
                """;
        String m1 = """
                $version: "2.1"
                namespace com.foo
                structure B {}
                """;
        TestWorkspace workspace = TestWorkspace.multipleModels(m0, m1);
        Project project = load(workspace.getRoot());
        String uri0 = workspace.getUri("model-0.smithy");

        assertThat(project.modelResult(), SmithyMatchers.hasValue(SmithyMatchers.hasShapeWithId("com.foo#B")));
        assertThat(errors(project.modelResult()).stream().map(ValidationEvent::getSourceLocation).toList(),
                contains(new SourceLocation(LspAdapter.toPath(uri0), 4, 18)));

        project.getProjectFile(uri0).document().applyEdit(null, m0.replace("\"a\"", "\"ab\""));
        project.updateAndValidateModel(uri0);

        assertThat(errors(project.modelResult()), empty());
        assertThat(project.modelResult(), SmithyMatchers.hasValue(allOf(
                SmithyMatchers.hasShapeWithId("com.foo#A"),
                SmithyMatchers.hasShapeWithId("com.foo#B"))));
    }

    @Test
    public void fixingFileLeftOutOfLoadingReloadsItsDependents() {
        String m0 = """
                $version: "2.1"
                namespace com.foo
                @mixin
                structure Mix {
                    m: String
                }
                resource R {
                    identifiers: { id: String }
                }
                structure A {
                    data: Blob = #hex "a"
                }
                """;
        String m1 = """
                $version: "2.1"
                namespace com.foo
                structure B with [Mix] {
                    b: String
                }
                structure C for R {
                    $id
                }
                """;
        TestWorkspace workspace = TestWorkspace.multipleModels(m0, m1);
        Project project = load(workspace.getRoot());
        String uri0 = workspace.getUri("model-0.smithy");
        String path0 = LspAdapter.toPath(uri0);
        String path1 = LspAdapter.toPath(workspace.getUri("model-1.smithy"));

        // model-1's shapes depend on model-0's, which are left out
        assertThat(project.modelResult().getResult().get().getShape(ShapeId.from("com.foo#B")).isPresent(), is(false));
        assertThat(project.modelResult().getResult().get().getShape(ShapeId.from("com.foo#C")).isPresent(), is(false));

        project.getProjectFile(uri0).document().applyEdit(null, m0.replace("\"a\"", "\"ab\""));
        Set<String> changedPaths = project.updateAndValidateModel(uri0, () -> false);

        // model-1 is reloaded with it, so its diagnostics changed too
        assertThat(changedPaths, containsInAnyOrder(path0, path1));
        assertThat(errors(project.modelResult()), empty());
        assertThat(project.modelResult(), SmithyMatchers.hasValue(allOf(
                SmithyMatchers.hasShapeWithId("com.foo#B$m"),
                SmithyMatchers.hasShapeWithId("com.foo#C$id"))));
    }

    @Test
    public void fixingOneOfTheFilesLeftOutOfLoading() {
        String m0 = """
                $version: "2.1"
                namespace com.foo
                @mixin
                structure Mix {
                    m: String
                }
                structure A {
                    data: Blob = #hex "a"
                }
                """;
        String m1 = """
                $version: "2.1"
                namespace com.foo
                structure B {
                    data: Blob = #hex "b"
                }
                """;
        String m2 = """
                $version: "2.1"
                namespace com.foo
                structure C with [Mix] {}
                """;
        TestWorkspace workspace = TestWorkspace.multipleModels(m0, m1, m2);
        Project project = load(workspace.getRoot());
        String uri0 = workspace.getUri("model-0.smithy");
        String uri2 = workspace.getUri("model-2.smithy");
        String path1 = LspAdapter.toPath(workspace.getUri("model-1.smithy"));

        project.getProjectFile(uri0).document().applyEdit(null, m0.replace("\"a\"", "\"ab\""));
        project.updateAndValidateModel(uri0);

        // The fixed file and its dependents are loaded, and the file that still fails stays left out
        assertThat(project.modelResult(), SmithyMatchers.hasValue(allOf(
                SmithyMatchers.hasShapeWithId("com.foo#A"),
                SmithyMatchers.hasShapeWithId("com.foo#C$m"))));
        assertThat(project.modelResult().getResult().get().getShape(ShapeId.from("com.foo#B")).isPresent(), is(false));
        assertThat(errors(project.modelResult()).stream().map(ValidationEvent::getSourceLocation).toList(),
                contains(new SourceLocation(path1, 4, 18)));

        project.getProjectFile(uri2).document().applyEdit(null, m2 + "structure NewShape {}\n");
        project.updateAndValidateModel(uri2);

        assertThat(project.modelResult(), SmithyMatchers.hasValue(SmithyMatchers.hasShapeWithId("com.foo#NewShape")));
        assertThat(errors(project.modelResult()).stream().map(ValidationEvent::getSourceLocation).toList(),
                contains(new SourceLocation(path1, 4, 18)));
    }

    @Test
    public void changingFileLeftOutOfLoadingThatStillFailsOnlyUpdatesItsErrors() {
        String m0 = """
                $version: "2.1"
                namespace com.foo
                structure A {
                    data: Blob = #hex "a"
                }
                """;
        String m1 = """
                $version: "2.1"
                namespace com.foo
                structure B {}
                """;
        TestWorkspace workspace = TestWorkspace.multipleModels(m0, m1);
        Project project = load(workspace.getRoot());
        String uri0 = workspace.getUri("model-0.smithy");
        String uri1 = workspace.getUri("model-1.smithy");

        // A change that only reloading every file would load
        project.getProjectFile(uri1).document().applyEdit(null, m1 + "structure NewShape {}\n");

        String moved = m0.replace("structure A {", "structure A {\n    other: String");
        project.getProjectFile(uri0).document().applyEdit(null, moved);
        project.updateAndValidateModel(uri0);

        assertThat(errors(project.modelResult()).stream().map(ValidationEvent::getSourceLocation).toList(),
                contains(new SourceLocation(LspAdapter.toPath(uri0), 5, 18)));
        assertThat(project.modelResult().getResult().get().getShape(ShapeId.from("com.foo#NewShape")).isPresent(),
                is(false));

        project.getProjectFile(uri0).document().applyEdit(null, moved.replace("\"a\"", "\"ab\""));
        project.updateAndValidateModel(uri0);

        assertThat(errors(project.modelResult()), empty());
        assertThat(project.modelResult(), SmithyMatchers.hasValue(allOf(
                SmithyMatchers.hasShapeWithId("com.foo#A$other"),
                SmithyMatchers.hasShapeWithId("com.foo#NewShape"))));
    }

    @Test
    public void modelAssemblyExceptionsBlameEveryInvalidLiteral() {
        String m0 = """
                $version: "2.1"
                namespace com.foo
                structure Foo {
                    a: Blob = #hex "a"
                    b: Blob = #hex "00"
                    c: Blob = #b "\\q"
                }
                """;
        TestWorkspace workspace = TestWorkspace.multipleModels(m0);
        Project project = load(workspace.getRoot());
        String path = LspAdapter.toPath(workspace.getUri("model-0.smithy"));

        List<ValidationEvent> errors = errors(project.modelResult());
        assertThat(errors.stream().map(ValidationEvent::getSourceLocation).toList(), containsInAnyOrder(
                new SourceLocation(path, 4, 15),
                new SourceLocation(path, 6, 15)));
        assertThat(errors, hasItem(SmithyMatchers.eventWithMessage(containsString("Odd number of hex digits"))));
        assertThat(errors, hasItem(SmithyMatchers.eventWithMessage(containsString("Invalid escape"))));
    }

    @Test
    public void modelAssemblyExceptionsAreLocatedAtRawStringsThatDontEndOnTheirLine() {
        // smithy-model reads a raw string to its closing quote, even on another line
        String m0 = """
                $version: "2.1"
                namespace com.foo
                structure Foo {
                    a: Blob = #hex "0
                    00"
                    b: Blob = #hex "00"
                }
                """;
        // Or to the next quote, so the literal that seems to follow it is part of it
        String m1 = """
                $version: "2.1"
                namespace com.foo
                structure Bar {
                    a: Blob = #hex "a
                    @documentation(#hex "zz")
                    b: String
                }
                """;
        TestWorkspace workspace = TestWorkspace.multipleModels(m0, m1);
        Project project = load(workspace.getRoot());

        assertThat(errors(project.modelResult()).stream().map(ValidationEvent::getSourceLocation).toList(),
                containsInAnyOrder(
                        new SourceLocation(LspAdapter.toPath(workspace.getUri("model-0.smithy")), 4, 15),
                        new SourceLocation(LspAdapter.toPath(workspace.getUri("model-1.smithy")), 4, 15)));
    }

    @Test
    public void modelAssemblyExceptionsAreLocatedAtRawStringsThatDontEndOnTheirLineInNodeValues() {
        // The parser leaves a value it fails to parse out of its object, array, or trait value
        String m0 = """
                $version: "2.1"
                namespace com.foo
                metadata obj = {
                    data: #hex "0
                    00"
                }
                metadata arr = [#hex "0
                    00"]
                """;
        String m1 = """
                $version: "2.1"
                namespace com.foo
                @trait
                structure foo {
                    data: Blob
                }
                @foo(data: #hex "0
                    00")
                string A
                """;
        String m2 = """
                $version: "2.1"
                namespace com.foo
                string B
                """;
        TestWorkspace workspace = TestWorkspace.multipleModels(m0, m1, m2);
        Project project = load(workspace.getRoot());
        String path0 = LspAdapter.toPath(workspace.getUri("model-0.smithy"));
        String path1 = LspAdapter.toPath(workspace.getUri("model-1.smithy"));

        assertThat(project.modelResult(), SmithyMatchers.hasValue(SmithyMatchers.hasShapeWithId("com.foo#B")));
        assertThat(errors(project.modelResult()).stream().map(ValidationEvent::getSourceLocation).toList(),
                containsInAnyOrder(
                        new SourceLocation(path0, 4, 11),
                        new SourceLocation(path0, 7, 17),
                        new SourceLocation(path1, 7, 12)));
    }

    @Test
    public void loadingFailsWhenNoFileCanBeBlamed() throws Exception {
        TestWorkspace workspace = TestWorkspace.multipleModels("""
                $version: "2.1"
                namespace com.foo
                structure A {}
                """);
        addDependencyWithMissingModel(workspace);

        ModelImportException e = assertThrows(ModelImportException.class,
                () -> ProjectLoader.load(workspace.getRoot(), new ServerState()));
        // Not assembled again, since there's no file to leave out
        assertThat(e.getSuppressed(), emptyArray());
    }

    @Test
    public void loadingFailsWhenItFailsWithoutTheFilesToBlame() throws Exception {
        TestWorkspace workspace = TestWorkspace.multipleModels("""
                $version: "2.1"
                namespace com.foo
                structure A {
                    data: Blob = #hex "a"
                }
                """);
        addDependencyWithMissingModel(workspace);

        // Assembling it again without the file to blame fails too, with the first failure suppressed
        ModelImportException e = assertThrows(ModelImportException.class,
                () -> ProjectLoader.load(workspace.getRoot(), new ServerState()));
        assertThat(e.getSuppressed(), arrayWithSize(1));
    }

    @Test
    public void removingFileWhenModelAssemblyThrows() {
        String m0 = """
                $version: "2.1"
                namespace com.foo
                @tags(["a"])
                structure A {}
                """;
        String m1 = """
                $version: "2.1"
                namespace com.foo
                apply A @tags(["b"])
                structure B {
                    d: Blob = #hex "00"
                }
                """;
        TestWorkspace workspace = TestWorkspace.multipleModels(m0, m1);
        Project project = load(workspace.getRoot());
        String uri0 = workspace.getUri("model-0.smithy");
        String uri1 = workspace.getUri("model-1.smithy");

        project.getProjectFile(uri1).document().applyEdit(null, m1.replace("\"00\"", "\"0\""));
        project.updateAndValidateModel(uri1);

        // Removing model-0 reloads model-1, which still fails, so it's left out instead
        workspace.deleteModel("model-0.smithy");
        project.updateFiles(Set.of(), Set.of(uri0));
        assertThat(project.getAllSmithyFilePaths(), not(hasItem(LspAdapter.toPath(uri0))));
        assertThat(project.modelResult().getResult().get().getShape(ShapeId.from("com.foo#A")).isPresent(), is(false));
        assertThat(project.modelResult().getResult().get().getShape(ShapeId.from("com.foo#B")).isPresent(), is(false));

        project.getProjectFile(uri1).document().applyEdit(null, m1);
        project.updateAndValidateModel(uri1);

        assertThat(errors(project.modelResult()), contains(
                SmithyMatchers.eventWithMessage(containsString("com.foo#A"))));
        assertThat(project.modelResult().getResult().get().getShape(ShapeId.from("com.foo#A")).isPresent(), is(false));
        assertThat(project.modelResult(), SmithyMatchers.hasValue(SmithyMatchers.hasShapeWithId("com.foo#B")));
    }

    @Test
    public void failingWithoutTheFilesToBlameKeepsThePreviousModel() {
        Path root = Path.of("foo").toAbsolutePath();
        String path0 = root.resolve("model-0.smithy").toString();
        String path1 = root.resolve("model-1.smithy").toString();
        String m0 = """
                $version: "2.1"
                namespace com.foo
                apply B @tags(["a"])
                structure A {
                    d: Blob = #hex "00"
                }
                """;
        String m1 = """
                $version: "2.1"
                namespace com.foo
                @tags(["b"])
                structure B {}
                """;
        AtomicBoolean failing = new AtomicBoolean();
        Project project = projectFailingToLoad(failing::get, root, Map.of(path0, m0, path1, m1));
        String uri0 = LspAdapter.toUri(path0);
        String uri1 = LspAdapter.toUri(path1);

        project.getProjectFile(uri0).document().applyEdit(null, m0.replace("\"00\"", "\"0\""));
        project.updateAndValidateModel(uri0);

        // Reloading model-1 reloads model-0, which fails, and the model fails without it too
        failing.set(true);
        project.getProjectFile(uri1).document().applyEdit(null, m1 + "structure NewShape {}\n");
        project.updateAndValidateModel(uri1);

        assertThat(project.modelResult(), SmithyMatchers.hasValue(SmithyMatchers.hasShapeWithId("com.foo#A")));
        assertThat(project.modelResult().getResult().get().getShape(ShapeId.from("com.foo#NewShape")).isPresent(),
                is(false));
        assertThat(errors(project.modelResult()).stream().map(ValidationEvent::getSourceLocation).toList(),
                containsInAnyOrder(new SourceLocation(path0, 5, 15), new SourceLocation(path1, 1, 1)));

        // The lost update is made on the next update, without the file that still fails
        failing.set(false);
        project.updateAndValidateModel(uri0);

        assertThat(project.modelResult(), SmithyMatchers.hasValue(SmithyMatchers.hasShapeWithId("com.foo#NewShape")));
        assertThat(project.modelResult().getResult().get().getShape(ShapeId.from("com.foo#A")).isPresent(), is(false));
        assertThat(errors(project.modelResult()).stream().map(ValidationEvent::getSourceLocation).toList(),
                contains(new SourceLocation(path0, 5, 15)));
    }

    @Test
    public void fileThatFailsToRejoinTheModelIsLeftOutAgain() {
        Path root = Path.of("foo").toAbsolutePath();
        String path0 = root.resolve("model-0.smithy").toString();
        String path1 = root.resolve("model-1.smithy").toString();
        String m0 = """
                $version: "2.1"
                namespace com.foo
                apply B @tags(["a"])
                structure A {
                    d: Blob = #hex "00"
                }
                """;
        String m1 = """
                $version: "2.1"
                namespace com.foo
                @tags(["b"])
                structure B {}
                """;
        AtomicBoolean failNext = new AtomicBoolean();
        Project project = projectFailingToLoad(() -> failNext.getAndSet(false), root, Map.of(path0, m0, path1, m1));
        String uri0 = LspAdapter.toUri(path0);
        String uri1 = LspAdapter.toUri(path1);

        // Reloading model-1 reloads model-0, which fails, so it's left out
        setText(project, uri0, m0.replace("\"00\"", "\"0\""));
        project.updateAndValidateModel(uri0);
        setText(project, uri1, m1 + "structure B1 {}\n");
        project.updateAndValidateModel(uri1);

        assertThat(hasShape(project, "com.foo#A"), is(false));

        // model-0's literals decode, but the model fails once it rejoins, with nothing to blame,
        // like when a literal the parser doesn't find fails, so it's left out again
        failNext.set(true);
        setText(project, uri0, m0);
        project.updateAndValidateModel(uri0);

        assertThat(hasShape(project, "com.foo#A"), is(false));
        assertThat(errors(project.modelResult()), contains(allOf(
                SmithyMatchers.eventWithMessage(
                        startsWith("Failed to load model, so changes to this file aren't loaded: Odd number of hex")),
                SmithyMatchers.eventWithSourceLocation(equalTo(new SourceLocation(path0, 1, 1))))));

        // model-0 isn't reloaded until it changes, so the other files' updates aren't lost with it
        setText(project, uri1, m1 + "structure B2 {}\n");
        project.updateAndValidateModel(uri1);

        assertThat(hasShape(project, "com.foo#B2"), is(true));
        assertThat(hasShape(project, "com.foo#A"), is(false));

        setText(project, uri0, m0 + "structure A2 {}\n");
        project.updateAndValidateModel(uri0);

        assertThat(errors(project.modelResult()), empty());
        assertThat(hasShape(project, "com.foo#A2"), is(true));
    }

    private static Project projectOf(Path root, Map<String, String> files) {
        return projectOf(Model::assembler, root, files);
    }

    // A project whose validation throws failure, when it's set
    private static Project projectWithFailingValidator(
            AtomicReference<RuntimeException> failure,
            Path root,
            Map<String, String> files
    ) {
        return projectOf(() -> Model.assembler().addValidator(model -> {
            if (failure.get() != null) {
                throw failure.get();
            }
            return List.of();
        }), root, files);
    }

    // A project whose model throws when failing returns true, which it's checked for once per
    // assembly, on invalid tagged literal content in a model that isn't one of the project's
    // files, like one in a dependency, so no file can be blamed
    private static Project projectFailingToLoad(BooleanSupplier failing, Path root, Map<String, String> files) {
        return projectOf(() -> {
            ModelAssembler assembler = Model.assembler();
            if (failing.getAsBoolean()) {
                assembler.addUnparsedModel("dependency.smithy", """
                        $version: "2.1"
                        metadata data = #hex "a"
                        """);
            }
            return assembler;
        }, root, files);
    }

    private static Project projectOf(Supplier<ModelAssembler> assemblerFactory, Path root, Map<String, String> files) {
        Map<String, SmithyFile> smithyFiles = new HashMap<>();
        files.forEach((path, text) -> smithyFiles.put(path, SmithyFile.create(path, Document.of(text))));
        ModelAssembler assembler = assemblerFactory.get();
        files.forEach(assembler::addUnparsedModel);
        ValidatedResult<Model> modelResult = assembler.assemble();
        return new Project(
                root,
                ProjectConfig.empty(),
                BuildFiles.of(List.of()),
                smithyFiles,
                assemblerFactory,
                Project.Type.DETACHED,
                modelResult,
                Project.RebuildIndex.create(modelResult),
                LoadFailures.NONE,
                List.of());
    }

    // A dependency whose manifest lists a model it doesn't have, which smithy-model
    // throws on when assembling the model, with no file to blame
    public static void addDependencyWithMissingModel(TestWorkspace workspace) throws IOException {
        workspace.addJar("missing-model.jar", Map.of("META-INF/smithy/manifest", "missing.smithy\n"));
        Files.writeString(workspace.getRoot().resolve(".smithy-project.json"), """
                {
                    "dependencies": [{"name": "missing-model", "path": "./missing-model.jar"}]
                }
                """);
    }


    private static void setText(Project project, String uri, String text) {
        project.getProjectFile(uri).document().applyEdit(null, text);
    }

    private static boolean hasShape(Project project, String id) {
        return project.modelResult().getResult().get().getShape(ShapeId.from(id)).isPresent();
    }

    private static List<ValidationEvent> errors(ValidatedResult<Model> result) {
        return result.getValidationEvents().stream()
                .filter(event -> event.getSeverity() == Severity.ERROR)
                .toList();
    }

    public static Project load(Path root) {
        try {
            return ProjectLoader.load(root, new ServerState());
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public static Path toPath(URL url) {
        try {
            return Paths.get(url.toURI());
        } catch (URISyntaxException e) {
            throw new RuntimeException(e);
        }
    }

    @Test
    @Timeout(10)
    public void earlierRebuildDoesNotOverwriteLaterRebuild() throws Exception {
        String uri = LspAdapter.toUri(Paths.get(System.getProperty("java.io.tmpdir"), "main.smithy").toString());
        Project loaded = ProjectLoader.loadDetached(uri, "$version: \"2\"\nnamespace com.foo\n");

        // Pause the first rebuild inside assemble(), after it has copied the document text.
        CountDownLatch firstRebuildPaused = new CountDownLatch(1);
        CountDownLatch releaseFirstRebuild = new CountDownLatch(1);
        AtomicBoolean isFirstRebuild = new AtomicBoolean(true);
        Validator pauseFirstRebuild = model -> {
            if (isFirstRebuild.compareAndSet(true, false)) {
                firstRebuildPaused.countDown();
                try {
                    releaseFirstRebuild.await();
                } catch (InterruptedException e) {
                    throw new RuntimeException(e);
                }
            }
            return List.of();
        };
        Map<String, SmithyFile> smithyFiles = new HashMap<>();
        for (SmithyFile smithyFile : loaded.getAllSmithyFiles()) {
            smithyFiles.put(smithyFile.path(), smithyFile);
        }
        Project project = new Project(
                loaded.root(),
                loaded.config(),
                BuildFiles.of(List.of()),
                smithyFiles,
                () -> Model.assembler()
                        .putProperty(ModelAssembler.ALLOW_UNKNOWN_TRAITS, true)
                        .addValidator(pauseFirstRebuild),
                Project.Type.DETACHED,
                loaded.modelResult(),
                Project.RebuildIndex.create(loaded.modelResult()),
                LoadFailures.NONE,
                List.of());

        Thread firstRebuild = new Thread(() -> project.updateAndValidateModel(uri));
        firstRebuild.start();
        firstRebuildPaused.await();

        Document document = project.getProjectFile(uri).document();
        document.applyEdit(document.fullRange(), "$version: \"2\"\nnamespace com.foo\nstring Foo\n");
        Thread secondRebuild = new Thread(() -> project.updateAndValidateModel(uri));
        secondRebuild.start();
        while (secondRebuild.getState() == Thread.State.NEW || secondRebuild.getState() == Thread.State.RUNNABLE) {
            Thread.sleep(10);
        }

        releaseFirstRebuild.countDown();
        firstRebuild.join();
        secondRebuild.join();

        assertThat(project.modelResult(), SmithyMatchers.hasValue(SmithyMatchers.hasShapeWithId("com.foo#Foo")));
    }

    @Test
    public void supersededRebuildDoesNotDropValidationEvents() {
        String uri = LspAdapter.toUri(Paths.get(System.getProperty("java.io.tmpdir"), "main.smithy").toString());
        Project project = ProjectLoader.loadDetached(uri, "$version: \"2\"\nnamespace com.foo\n");

        // A keystroke starts a rebuild without validation, then a save starts one with validation.
        Document document = project.getProjectFile(uri).document();
        document.applyEdit(document.fullRange(), "$version: \"2\"\nnamespace com.foo\n@pattern(\"a\")\ninteger Foo\n");
        AtomicLong latestRebuild = new AtomicLong();
        long keystrokeRebuild = latestRebuild.incrementAndGet();
        long saveRebuild = latestRebuild.incrementAndGet();

        // The save's rebuild takes the lock first, then the keystroke's.
        project.updateAndValidateModel(uri, () -> latestRebuild.get() != saveRebuild);
        project.updateModelWithoutValidating(uri, () -> latestRebuild.get() != keystrokeRebuild);

        assertThat(project.modelResult().getValidationEvents(),
                hasItem(SmithyMatchers.eventWithId(equalTo("TraitTarget"))));
    }
}

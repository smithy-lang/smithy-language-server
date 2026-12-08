/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */

package software.amazon.smithy.lsp.project;

import static org.hamcrest.CoreMatchers.equalTo;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.startsWith;
import static software.amazon.smithy.lsp.UtilMatchers.anOptionalOf;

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
import software.amazon.smithy.model.shapes.Shape;
import software.amazon.smithy.model.shapes.ShapeId;
import software.amazon.smithy.model.shapes.StringShape;
import software.amazon.smithy.model.traits.LengthTrait;
import software.amazon.smithy.model.traits.PatternTrait;
import software.amazon.smithy.model.traits.TagsTrait;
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
    public void keepsPreviousModelWhenLoadingThrows() {
        Path root = Path.of("foo").toAbsolutePath();
        String path = root.resolve("main.smithy").toString();
        Project project = projectOf(root, Map.of(path, """
                $version: "2.1"
                namespace com.foo
                @unknown
                string A
                """));
        String uri = LspAdapter.toUri(path);

        // smithy-model throws on an odd number of hex digits
        setText(project, uri, """
                $version: "2.1"
                namespace com.foo
                @unknown
                string A
                structure B {
                    data: Blob = #hex "a"
                }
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

        setText(project, uri, """
                $version: "2.1"
                namespace com.foo
                @unknown
                string A
                structure B {
                    data: Blob = #hex "ab"
                }
                """);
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
        Project project = projectOf(root, Map.of(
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
                @unknown
                string B
                string NewB
                """);
        Set<String> changedPaths = project.updateModelWithoutValidating(uriB, () -> false);

        // Loading A still throws, so B's update is lost too, and B gets the error instead of its
        // events from the previous model. A's diagnostics are unchanged.
        assertThat(project.modelResult().getValidationEvents(), containsInAnyOrder(
                SmithyMatchers.eventWithSourceLocation(equalTo(new SourceLocation(pathA, 1, 1))),
                SmithyMatchers.eventWithSourceLocation(equalTo(new SourceLocation(pathB, 1, 1)))));
        assertThat(hasShape(project, "com.foo#NewB"), is(false));
        assertThat(changedPaths, contains(pathB));

        setText(project, uriA, """
                $version: "2.1"
                namespace com.foo
                structure A {
                    data: Blob = #hex "ab"
                }
                """);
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
                """);
        project.updateModelWithoutValidating(uriA);

        // Loading B still throws, so B, which caused it, has the error, and so does A, whose fix
        // isn't loaded
        assertThat(project.modelResult().getValidationEvents(), containsInAnyOrder(
                SmithyMatchers.eventWithSourceLocation(equalTo(new SourceLocation(pathA, 1, 1))),
                SmithyMatchers.eventWithSourceLocation(equalTo(new SourceLocation(pathB, 1, 1)))));
    }

    @Test
    public void addedFileLostToAFailureIsReloadedFromItsDocument() throws Exception {
        Path root = Files.createTempDirectory("lost-add");
        String pathA = root.resolve("a.smithy").toString();
        String pathC = root.resolve("c.smithy").toString();
        Project project = projectOf(root, Map.of(pathA, """
                $version: "2.1"
                namespace com.foo
                string A
                """));
        Files.writeString(Path.of(pathC), """
                $version: "2.1"
                namespace com.foo
                structure C {
                    data: Blob = #hex "a"
                }
                """);
        String uriC = LspAdapter.toUri(pathC);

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
                    data: Blob = #hex "ab"
                }
                """);
        project.updateModelWithoutValidating(LspAdapter.toUri(pathA));

        assertThat(project.modelResult().getValidationEvents(), empty());
        assertThat(hasShape(project, "com.foo#C"), is(true));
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

    private static Project projectOf(Path root, Map<String, String> files) {
        return projectWithFailingValidator(new AtomicReference<>(), root, files);
    }

    // A project whose validation throws failure, when it's set
    private static Project projectWithFailingValidator(
            AtomicReference<RuntimeException> failure,
            Path root,
            Map<String, String> files
    ) {
        Map<String, SmithyFile> smithyFiles = new HashMap<>();
        files.forEach((path, text) -> smithyFiles.put(path, SmithyFile.create(path, Document.of(text))));
        Supplier<ModelAssembler> assemblerFactory = () -> Model.assembler().addValidator(model -> {
            if (failure.get() != null) {
                throw failure.get();
            }
            return List.of();
        });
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
                List.of());
    }

    private static void setText(Project project, String uri, String text) {
        project.getProjectFile(uri).document().applyEdit(null, text);
    }

    private static boolean hasShape(Project project, String id) {
        return project.modelResult().getResult().get().getShape(ShapeId.from(id)).isPresent();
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

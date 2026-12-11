/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */

package software.amazon.smithy.lsp.project;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Collectors;
import software.amazon.smithy.lsp.document.Document;
import software.amazon.smithy.lsp.protocol.LspAdapter;
import software.amazon.smithy.model.Model;
import software.amazon.smithy.model.SourceLocation;
import software.amazon.smithy.model.loader.ModelAssembler;
import software.amazon.smithy.model.node.ArrayNode;
import software.amazon.smithy.model.node.Node;
import software.amazon.smithy.model.shapes.AbstractShapeBuilder;
import software.amazon.smithy.model.shapes.MemberShape;
import software.amazon.smithy.model.shapes.Shape;
import software.amazon.smithy.model.shapes.ShapeId;
import software.amazon.smithy.model.shapes.ToShapeId;
import software.amazon.smithy.model.traits.Trait;
import software.amazon.smithy.model.traits.synthetic.SyntheticShapeTrait;
import software.amazon.smithy.model.validation.ValidatedResult;
import software.amazon.smithy.model.validation.ValidationEvent;
import software.amazon.smithy.utils.IoUtils;

/**
 * A Smithy project open on the client. It keeps track of its Smithy files and
 * dependencies, and the currently loaded model.
 */
public final class Project {
    private static final Logger LOGGER = Logger.getLogger(Project.class.getName());

    private final Path root;
    private final ProjectConfig config;
    private final BuildFiles buildFiles;
    private final Map<String, SmithyFile> smithyFiles;
    private final Supplier<ModelAssembler> assemblerFactory;
    private final Type type;
    // Held for a whole rebuild so rebuilds run one at a time. A rebuild reads the document text, and
    // reads and writes modelResult, rebuildIndex, assembledResult, loadFailures, loggedFailure, and
    // smithyFiles. Only rebuilds access assembledResult, loadFailures, and loggedFailure, so they
    // aren't volatile.
    private final Object rebuildLock = new Object();
    private volatile ValidatedResult<Model> modelResult;
    private volatile RebuildIndex rebuildIndex;
    // The result of the last successful assembly, which modelResult is with loadFailures applied
    private ValidatedResult<Model> assembledResult;
    private LoadFailures loadFailures;
    // The message of the last failure that was logged
    private String loggedFailure = "";
    private volatile List<ValidationEvent> configEvents;

    Project(
            Path root,
            ProjectConfig config,
            BuildFiles buildFiles,
            Map<String, SmithyFile> smithyFiles,
            Supplier<ModelAssembler> assemblerFactory,
            Type type,
            ValidatedResult<Model> assembledResult,
            RebuildIndex rebuildIndex,
            LoadFailures loadFailures,
            List<ValidationEvent> configEvents
    ) {
        this.root = root;
        this.config = config;
        this.buildFiles = buildFiles;
        this.smithyFiles = smithyFiles;
        this.assemblerFactory = assemblerFactory;
        this.type = type;
        this.modelResult = loadFailures.applyTo(assembledResult);
        this.rebuildIndex = rebuildIndex;
        this.assembledResult = assembledResult;
        this.loadFailures = loadFailures;
        this.configEvents = configEvents;
    }

    /**
     * The type of project, which depends on how it was loaded.
     */
    public enum Type {
        /**
         * A project loaded using some build configuration files, i.e. smithy-build.json.
         */
        NORMAL,

        /**
         * A project loaded from a single source file, without any build configuration files.
         */
        DETACHED,

        /**
         * A project loaded from a single build file.
         *
         * <p>This occurs when a newly created build file is opened before we
         * receive its `didChangeWatchedFiles` notification, which takes care
         * of both adding new build files to an existing project, and creating
         * a new project in a new root.
         */
        UNRESOLVED,

        /**
         * A project loaded with no source or build configuration files.
         */
        EMPTY;
    }

    /**
     * Create an empty project with no Smithy files, dependencies, or loaded model.
     *
     * @param root Root path of the project
     * @return The empty project
     */
    public static Project empty(Path root) {
        return new Project(root,
                ProjectConfig.empty(),
                BuildFiles.of(List.of()),
                new HashMap<>(),
                Model::assembler,
                Type.EMPTY,
                ValidatedResult.empty(),
                new RebuildIndex(),
                LoadFailures.NONE,
                List.of());
    }

    /**
     * @return The path of the root directory of the project
     */
    public Path root() {
        return root;
    }

    ProjectConfig config() {
        return config;
    }

    public List<ValidationEvent> configEvents() {
        return configEvents;
    }

    /**
     * @return The paths of all Smithy sources specified
     *  in this project's smithy build configuration files,
     *  normalized and resolved against {@link #root()}.
     */
    public List<Path> sources() {
        return config.sources().stream()
                .map(root::resolve)
                .map(Path::normalize)
                .collect(Collectors.toList());
    }

    /**
     * @return The paths of all Smithy imports specified
     *  in this project's smithy build configuration files,
     *  normalized and resolved against {@link #root()}.
     */
    public List<Path> imports() {
        return config.imports().stream()
                .map(root::resolve)
                .map(Path::normalize)
                .collect(Collectors.toList());
    }

    /**
     * @return The paths of all Smithy files loaded in the project.
     */
    public Set<String> getAllSmithyFilePaths() {
        return this.smithyFiles.keySet();
    }

    public Set<String> getAllBuildFilePaths() {
        return this.buildFiles.getAllPaths();
    }

    /**
     * @return All the Smithy files loaded in the project.
     */
    public Collection<SmithyFile> getAllSmithyFiles() {
        return this.smithyFiles.values();
    }

    public Type type() {
        return type;
    }

    /**
     * @return The latest result of loading this project
     */
    public ValidatedResult<Model> modelResult() {
        return modelResult;
    }

    /**
     * @param uri The uri of the {@link ProjectFile} to get
     * @return The {@link ProjectFile} corresponding to {@code path} if
     *  it exists in this project, otherwise {@code null}.
     */
    public ProjectFile getProjectFile(String uri) {
        String path = LspAdapter.toPath(uri);
        SmithyFile smithyFile = smithyFiles.get(path);
        if (smithyFile != null) {
            return smithyFile;
        }

        return buildFiles.getByPath(path);
    }

    /**
     * @param shape The shape to get the definition file of
     * @return The file the shape is defined in, or {@code null} if the file
     *  isn't in this project
     */
    public SmithyFile getDefinitionFile(Shape shape) {
        return smithyFiles.get(shape.getSourceLocation().getFilename());
    }

    public synchronized void validateConfig() {
        this.configEvents = ProjectConfigLoader.validateBuildFiles(buildFiles);
    }

    /**
     * Update this project's model without running validation.
     *
     * @param uri The URI of the Smithy file to update
     */
    public void updateModelWithoutValidating(String uri) {
        updateModelWithoutValidating(uri, () -> false);
    }

    /**
     * Update this project's model without running validation, unless a later update
     * of the same file has superseded this one.
     *
     * @param uri The URI of the Smithy file to update
     * @param isSuperseded Checked once no other rebuild is running. If it returns
     *                     {@code true}, the model isn't updated.
     * @return The paths of the files, possibly other than {@code uri}'s, whose
     *  diagnostics changed because a load failure started, changed, or ended.
     *  See {@link LoadFailures}.
     */
    public Set<String> updateModelWithoutValidating(String uri, BooleanSupplier isSuperseded) {
        return updateFiles(Collections.emptySet(), Collections.emptySet(), Collections.singleton(uri), false, false,
                isSuperseded);
    }

    /**
     * Update this project's model and run validation.
     *
     * @param uri The URI of the Smithy file to update
     */
    public void updateAndValidateModel(String uri) {
        updateAndValidateModel(uri, () -> false);
    }

    /**
     * Update this project's model and run validation, unless a later update of the
     * same file has superseded this one.
     *
     * @param uri The URI of the Smithy file to update
     * @param isSuperseded Checked once no other rebuild is running. If it returns
     *                     {@code true}, the model isn't updated.
     * @return The paths of the files, possibly other than {@code uri}'s, whose
     *  diagnostics changed because a load failure started, changed, or ended.
     *  See {@link LoadFailures}.
     */
    public Set<String> updateAndValidateModel(String uri, BooleanSupplier isSuperseded) {
        return updateFiles(Collections.emptySet(), Collections.emptySet(), Collections.singleton(uri), true, false,
                isSuperseded);
    }

    /**
     * Update this project's model with a file whose unsaved changes were
     * discarded, like when it's closed without saving, and run validation,
     * unless a later update of the same file has superseded this one.
     *
     * <p>If the file fails to load, it's left out of the model, rather than
     * the shapes from its discarded changes standing in for it.
     *
     * @param uri The URI of the Smithy file to update
     * @param isSuperseded Checked once no other rebuild is running. If it returns
     *                     {@code true}, the model isn't updated.
     * @return The paths of the files, possibly other than {@code uri}'s, whose
     *  diagnostics changed because a load failure started, changed, or ended.
     *  See {@link LoadFailures}.
     */
    public Set<String> updateAndValidateRevertedFile(String uri, BooleanSupplier isSuperseded) {
        return updateFiles(Collections.emptySet(), Collections.emptySet(), Collections.singleton(uri), true, true,
                isSuperseded);
    }

    /**
     * Updates this project by adding and removing files. Runs model validation.
     *
     * <p>Added files are assumed to not be managed by the client, and are loaded from disk.
     *
     * @param addUris URIs of files to add
     * @param removeUris URIs of files to remove
     */
    public void updateFiles(Set<String> addUris, Set<String> removeUris) {
        updateFiles(addUris, removeUris, Collections.emptySet(), true, false, () -> false);
        // Config has to be re-validated because it may be reporting missing files
        validateConfig();
    }

    /**
     * Updates this project by adding, removing, and changing files. Can optionally run validation.
     *
     * <p>Added files are assumed to not be managed by the client, and are loaded from disk.
     *
     * <p>If assembling the model throws, but the model loads without validation,
     * it's kept unvalidated. Otherwise the files with invalid tagged literals, or
     * if there are none, the files that rejoined the model, are blamed, and the
     * model is assembled again without them, unless they're the only files that
     * were updated, and their changes weren't discarded, so the previous model is
     * kept. If no file can be blamed, or the model still fails without them, the
     * previous model is kept, and the updates are made again on the next update.
     * Either way, errors for the failure are reported; see {@link LoadFailures}
     * for which files get them.
     *
     * @param addUris URIs of files to add
     * @param removeUris URIs of files to remove
     * @param changeUris URIs of files that changed
     * @param validate Whether to run model validation.
     * @param discardedChanges Whether the changed files' unsaved changes were
     *                         discarded, so the shapes in the model are from
     *                         text that's gone, and can't stand in for them.
     * @param isSuperseded Checked once no other rebuild is running. If it returns
     *                     {@code true}, the model isn't updated.
     * @return The paths of the files whose diagnostics changed because a load
     *  failure started, changed, or ended, including the files reloaded when a
     *  file is left out of the model or rejoins it.
     */
    private Set<String> updateFiles(
            Set<String> addUris,
            Set<String> removeUris,
            Set<String> changeUris,
            boolean validate,
            boolean discardedChanges,
            BooleanSupplier isSuperseded
    ) {
        synchronized (rebuildLock) {
            if (isSuperseded.getAsBoolean()) {
                LOGGER.finest("Skipping superseded update of " + changeUris);
                return Set.of();
            }
            if (modelResult.getResult().isEmpty()) {
                // TODO: If there's no model, we didn't collect the smithy files (so no document), so I'm thinking
                //  maybe we do nothing here. But we could also still update the document, and
                //  just compute the shapes later?
                LOGGER.severe("Attempted to update files in project with no model: "
                              + addUris + " " + removeUris + " " + changeUris);
                return Set.of();
            }

            if (addUris.isEmpty() && removeUris.isEmpty() && changeUris.isEmpty()) {
                LOGGER.info("No files provided to update");
                return Set.of();
            }

            Model currentModel = modelResult.getResult().get(); // unwrap would throw if the model is broken

            // So we don't have to recompute the paths later
            Set<String> removedPaths = toPaths(removeUris);
            Set<String> changedPaths = toPaths(changeUris);
            Set<String> addedPaths = toPaths(addUris);

            // Updates lost when the model last failed to load are made again
            LoadFailures previousFailures = this.loadFailures;
            for (String stalePath : previousFailures.stalePaths()) {
                (smithyFiles.containsKey(stalePath) ? changedPaths : removedPaths).add(stalePath);
            }

            // Each file's text is copied once, so a failure is blamed on the text that was assembled
            Map<String, String> texts = new HashMap<>();
            Map<String, List<ValidationEvent>> blamedErrors = new HashMap<>(previousFailures.blamedErrors());
            blamedErrors.keySet().removeAll(removedPaths);
            Set<String> leftOutPaths = new HashSet<>(previousFailures.leftOutPaths());
            leftOutPaths.removeAll(removedPaths);

            // A file left out of the model would fail again, so it's only reloaded once its own literals decode
            Set<String> rejoinedPaths = new HashSet<>();
            for (String path : changedPaths) {
                if (leftOutPaths.contains(path)) {
                    List<ValidationEvent> errors = LoadFailures.invalidTaggedLiterals(path, textOf(path, texts));
                    if (errors.isEmpty()) {
                        rejoinedPaths.add(path);
                    } else {
                        blamedErrors.put(path, errors);
                    }
                }
            }
            leftOutPaths.removeAll(rejoinedPaths);
            changedPaths.removeAll(leftOutPaths);
            // The changed files are blamed again if they still fail
            blamedErrors.keySet().removeAll(changedPaths);

            Set<String> updatedPaths = new HashSet<>(changedPaths);
            updatedPaths.addAll(removedPaths);
            updatedPaths.addAll(addedPaths);

            // Shapes in other files that depend on a left out file's shapes, like by mixin, were
            // left out too, so once it rejoins, every file is reloaded, except those that would
            // fail again, whose shapes from their last successful load stay
            if (!rejoinedPaths.isEmpty()) {
                for (String path : smithyFiles.keySet()) {
                    if (!LspAdapter.isJarFile(path) && !LspAdapter.isSmithyJarFile(path)
                            && !removedPaths.contains(path) && !leftOutPaths.contains(path)
                            && !blamedErrors.containsKey(path)) {
                        changedPaths.add(path);
                    }
                }
            }

            // The updates count as lost until the model is assembled, so if anything below throws,
            // even an Error, which isn't caught, they're made again on the next update
            this.loadFailures = previousFailures.withStalePaths(updatedPaths);

            LoadFailures failures;
            RuntimeException failure = null;
            Set<String> reloadedPaths = Set.of();
            try {
                PreparedReload reload = prepareReload(
                        currentModel, removedPaths, changedPaths, addedPaths, leftOutPaths, texts);
                Assembly assembly = null;
                try {
                    assembly = assemble(reload.assembler(), validate);
                } catch (RuntimeException e) {
                    Map<String, List<ValidationEvent>> blamed = LoadFailures.blame(e, reload.texts());
                    if (blamed.isEmpty() && !rejoinedPaths.isEmpty()) {
                        // The model loaded before the files that rejoined it did, so they're left out
                        // again, though none of their literals fails to decode
                        blamed = LoadFailures.blameRejoined(e, rejoinedPaths);
                    }
                    if (blamed.isEmpty()) {
                        throw e;
                    }
                    blamedErrors.putAll(blamed);
                    if (rejoinedPaths.isEmpty() && !discardedChanges && blamed.keySet().containsAll(updatedPaths)) {
                        // Only the files to blame were updated, so the shapes from their last successful
                        // load stand in for them. Added files have none, so they're left out.
                        leftOutPaths.addAll(addedPaths);
                    } else {
                        // The files to blame are left out, so the other updates aren't lost with theirs
                        leftOutPaths.addAll(blamed.keySet());
                        reload = prepareReload(
                                currentModel, removedPaths, changedPaths, addedPaths, leftOutPaths, texts);
                        try {
                            assembly = assemble(reload.assembler(), validate);
                        } catch (RuntimeException retryException) {
                            retryException.addSuppressed(e);
                            throw retryException;
                        }
                    }
                }
                if (assembly != null) {
                    RebuildIndex index = this.rebuildIndex.recompute(assembly.result());
                    this.assembledResult = assembly.result();
                    this.rebuildIndex = index;
                    failure = assembly.validationFailure();
                    reloadedPaths = reload.texts().keySet();
                }
                failures = (failure == null
                        ? LoadFailures.NONE
                        : LoadFailures.validationFailed(failure, updatedPaths, smithyFiles.keySet()))
                        .withBlame(blamedErrors, leftOutPaths);
            } catch (RuntimeException e) {
                // The previous model is kept, along with the files left out of it
                failure = e;
                failures = LoadFailures.loadFailed(e, updatedPaths, smithyFiles.keySet())
                        .withBlame(blamedErrors, previousFailures.leftOutPaths());
            }
            if (failure != null) {
                // The model is rebuilt on every change, so a failure that lasts is logged at SEVERE once
                Level level = failures.message().equals(loggedFailure) ? Level.FINE : Level.SEVERE;
                LOGGER.log(level, "Failed to assemble the model of the project at " + root, failure);
                loggedFailure = failures.message();
            }
            this.loadFailures = failures;
            this.modelResult = failures.applyTo(assembledResult);

            Set<String> changedDiagnosticsPaths = failures.pathsChangedSince(previousFailures);
            if (!failures.leftOutPaths().equals(previousFailures.leftOutPaths())) {
                // The shapes of the reloaded files may depend on those of the files left out or rejoined
                changedDiagnosticsPaths.addAll(reloadedPaths);
            }
            return changedDiagnosticsPaths;
        }
    }

    // Assembles the model, with validation if validate. If validating throws, but the model loads
    // without it, which keeps the updates, the unvalidated result is kept with the exception.
    private static Assembly assemble(ModelAssembler assembler, boolean validate) {
        RuntimeException validationFailure = null;
        if (validate) {
            try {
                return new Assembly(assembler.assemble(), null);
            } catch (RuntimeException e) {
                validationFailure = e;
            }
        }
        // Validation is off, or assembling with it threw, maybe in a validator, so the model may
        // still load without it. A validated update, like on save or on a file event, that fails
        // to load assembles twice.
        return new Assembly(assembler.disableValidation().assemble(), validationFailure);
    }

    private record Assembly(ValidatedResult<Model> result, RuntimeException validationFailure) {
    }

    // An assembler with the files to reload, and the text of each
    private record PreparedReload(ModelAssembler assembler, Map<String, String> texts) {
    }

    // Prepares an assembler that reloads the changed and added files into the current model,
    // without the removed files, and updates smithyFiles to match. The files left out have their
    // shapes removed, but aren't reloaded. texts has the text of each file read so far, so a
    // retry reloads the same text.
    private PreparedReload prepareReload(
            Model currentModel,
            Set<String> removedPaths,
            Set<String> changedPaths,
            Set<String> addedPaths,
            Set<String> leftOutPaths,
            Map<String, String> texts
    ) {
        ModelAssembler assembler = assemblerFactory.get();
        Set<String> visited = new HashSet<>();

        if (!removedPaths.isEmpty() || !changedPaths.isEmpty()) {
            Model.Builder builder = prepBuilderForReload(currentModel);

            for (String path : removedPaths) {
                removeFileForReload(assembler, builder, path, visited);
                removeDependentsForReload(assembler, builder, path, visited);

                // Note: no need to remove anything from sources/imports, since they're
                //  based on what's in the build files.
                smithyFiles.remove(path);
            }

            for (String path : changedPaths) {
                removeFileForReload(assembler, builder, path, visited);
                removeDependentsForReload(assembler, builder, path, visited);
            }

            // visited will be a superset of removePaths
            addRemainingMetadataForReload(builder, visited);

            assembler.addModel(builder.build());
        } else {
            assembler.addModel(currentModel);
        }

        for (String path : addedPaths) {
            if (!texts.containsKey(path)) {
                String text = IoUtils.readUtf8File(path);

                // TODO: Inefficient ?
                Document document = Document.of(text);
                SmithyFile smithyFile = SmithyFile.create(path, document);
                this.smithyFiles.put(path, smithyFile);
                texts.put(path, text);
            }
        }

        // Only add back stuff we aren't trying to remove, or leave out.
        // Only removed paths will have had their SmithyFile removed.
        Set<String> reloadedPaths = new HashSet<>(visited);
        reloadedPaths.addAll(addedPaths);
        reloadedPaths.removeAll(removedPaths);
        reloadedPaths.removeAll(leftOutPaths);
        Map<String, String> reloadedTexts = new HashMap<>();
        for (String path : reloadedPaths) {
            String text = textOf(path, texts);
            assembler.addUnparsedModel(path, text);
            reloadedTexts.put(path, text);
        }

        return new PreparedReload(assembler, reloadedTexts);
    }

    private String textOf(String path, Map<String, String> texts) {
        return texts.computeIfAbsent(path, p -> smithyFiles.get(p).document().copyText());
    }

    private static Set<String> toPaths(Set<String> uris) {
        Set<String> paths = new LinkedHashSet<>(uris.size());
        for (String uri : uris) {
            paths.add(LspAdapter.toPath(uri));
        }
        return paths;
    }

    // This mainly exists to explain why we remove the metadata
    private Model.Builder prepBuilderForReload(Model model) {
        return model.toBuilder()
                // clearing the metadata here, and adding back only metadata from other files
                // is the only sure-fire way to make sure everything is truly removed, and we
                // don't lose anything
                .clearMetadata();
    }

    private void removeFileForReload(
            ModelAssembler assembler,
            Model.Builder builder,
            String path,
            Set<String> visited
    ) {
        if (path == null || visited.contains(path) || path.equals(SourceLocation.none().getFilename())) {
            return;
        }

        visited.add(path);

        for (ToShapeId toShapeId : this.rebuildIndex.getDefinedShapes(path)) {
            builder.removeShape(toShapeId.toShapeId());

            // This shape may have traits applied to it in other files,
            // so simply removing the shape loses the information about
            // those traits.

            // This shape's dependencies files will be removed and re-loaded
            for (String depPath : this.rebuildIndex.getDependenciesFiles(toShapeId)) {
                removeFileForReload(assembler, builder, depPath, visited);
            }

            // Traits applied in other files are re-added to the assembler so if/when the shape
            // is reloaded, it will have those traits
            for (Trait trait : this.rebuildIndex.getTraitsAppliedInOtherFiles(toShapeId)) {
                assembler.addTrait(toShapeId.toShapeId(), trait);
            }
        }
    }

    private void removeDependentsForReload(
            ModelAssembler assembler,
            Model.Builder builder,
            String path,
            Set<String> visited
    ) {
        // This file may apply traits to shapes in other files. Normally, letting the assembler simply reparse
        // the file would be fine because it would ignore the duplicated trait application coming from the same
        // source location. But if the apply statement is changed/removed, the old trait isn't removed, so we
        // could get a duplicate application, or a merged array application.
        this.rebuildIndex.getDependentFiles(path).forEach((depPath) ->
                removeFileForReload(assembler, builder, depPath, visited));
        this.rebuildIndex.getAppliedTraitsInFile(path).forEach((shapeId, traits) -> {
            Shape shape = builder.getCurrentShapes().get(shapeId);
            if (shape != null) {
                builder.removeShape(shapeId);
                AbstractShapeBuilder<?, ?> b = Shape.shapeToBuilder(shape);
                for (Trait trait : traits) {
                    b.removeTrait(trait.toShapeId());
                }
                builder.addShape(b.build());
            }
        });
    }

    private void addRemainingMetadataForReload(Model.Builder builder, Set<String> filesToSkip) {
        for (Map.Entry<String, Map<String, Node>> e : this.rebuildIndex.filesToMetadata().entrySet()) {
            if (!filesToSkip.contains(e.getKey())) {
                e.getValue().forEach(builder::putMetadataProperty);
            }
        }
    }

    /**
     * An index that caches rebuild dependency relationships between Smithy files,
     * shapes, traits, and metadata.
     *
     * <p>This is specifically for the following scenarios:
     * <dl>
     *   <dt>A file applies traits to shapes in other files</dt>
     *   <dd>If that file changes, the applied traits need to be removed before the
     *   file is reloaded, so there aren't duplicate traits.</dd>
     *   <dt>A file has shapes with traits applied in other files</dt>
     *   <dd>If that file changes, the traits need to be re-applied when the model is
     *   re-assembled, so they aren't lost.</dd>
     *   <dt>Either 1 or 2, but specifically with list traits</dt>
     *   <dd>List traits are merged via <a href="https://smithy.io/2.0/spec/model.html#trait-conflict-resolution">
     *   trait conflict resolution </a>. For these traits, all files that contain
     *   parts of the list trait must be fully reloaded, since we can only remove
     *   the whole trait, not parts of it.</dd>
     *   <dt>A file has metadata</dt>
     *   <dd>Metadata for a specific file has to be removed before reloading that
     *   file, but since array nodes are merged, we also need to keep track of
     *   other files' metadata that may also need to be reloaded.</dd>
     *   <dt>A file has members that target an inline collection</dt>
     *   <dd>Identical inline collections in different files share a single
     *   synthetic shape, defined in only one of them. If that file changes, the
     *   other files must be reloaded too, so the shape is re-created if the
     *   changed file no longer has the collection.</dd>
     * </dl>
     */
    record RebuildIndex(
            Map<String, Set<String>> filesToDependentFiles,
            Map<ShapeId, Set<String>> shapeIdsToDependenciesFiles,
            Map<String, Map<ShapeId, List<Trait>>> filesToTraitsTheyApply,
            Map<ShapeId, List<Trait>> shapesToAppliedTraitsInOtherFiles,
            Map<String, Map<String, Node>> filesToMetadata,
            Map<String, Set<ToShapeId>> filesToDefinedShapes
    ) {
        private RebuildIndex() {
            this(
                    new HashMap<>(0),
                    new HashMap<>(0),
                    new HashMap<>(0),
                    new HashMap<>(0),
                    new HashMap<>(0),
                    new HashMap<>(0)
            );
        }

        static RebuildIndex create(ValidatedResult<Model> modelResult) {
            return new RebuildIndex().recompute(modelResult);
        }

        Set<String> getDependentFiles(String path) {
            return filesToDependentFiles.getOrDefault(path, Collections.emptySet());
        }

        Set<String> getDependenciesFiles(ToShapeId toShapeId) {
            return shapeIdsToDependenciesFiles.getOrDefault(toShapeId.toShapeId(), Collections.emptySet());
        }

        Map<ShapeId, List<Trait>> getAppliedTraitsInFile(String path) {
            return filesToTraitsTheyApply.getOrDefault(path, Collections.emptyMap());
        }

        List<Trait> getTraitsAppliedInOtherFiles(ToShapeId toShapeId) {
            return shapesToAppliedTraitsInOtherFiles.getOrDefault(toShapeId.toShapeId(), Collections.emptyList());
        }

        Set<ToShapeId> getDefinedShapes(String path) {
            return filesToDefinedShapes.getOrDefault(path, Collections.emptySet());
        }

        RebuildIndex recompute(ValidatedResult<Model> modelResult) {
            var newIndex = new RebuildIndex(
                    new HashMap<>(filesToDependentFiles.size()),
                    new HashMap<>(shapeIdsToDependenciesFiles.size()),
                    new HashMap<>(filesToTraitsTheyApply.size()),
                    new HashMap<>(shapesToAppliedTraitsInOtherFiles.size()),
                    new HashMap<>(filesToMetadata.size()),
                    new HashMap<>(filesToDefinedShapes.size())
            );

            if (modelResult.getResult().isEmpty()) {
                return newIndex;
            }

            Model model =  modelResult.getResult().get();

            // This is gross, but necessary to deal with the way that array metadata gets merged.
            // When we try to reload a single file, we need to make sure we remove the metadata for
            // that file. But if there's array metadata, a single key contains merged elements from
            // other files. This splits up the metadata by source file, creating an artificial array
            // node for elements that are merged.
            for (var metadataEntry : model.getMetadata().entrySet()) {
                if (metadataEntry.getValue().isArrayNode()) {
                    Map<String, ArrayNode.Builder> arrayByFile = new HashMap<>();
                    for (Node node : metadataEntry.getValue().expectArrayNode()) {
                        String filename = node.getSourceLocation().getFilename();
                        arrayByFile.computeIfAbsent(filename, (f) -> ArrayNode.builder()).withValue(node);
                    }
                    for (var arrayByFileEntry : arrayByFile.entrySet()) {
                        newIndex.filesToMetadata.computeIfAbsent(arrayByFileEntry.getKey(), (f) -> new HashMap<>())
                                .put(metadataEntry.getKey(), arrayByFileEntry.getValue().build());
                    }
                } else {
                    String filename = metadataEntry.getValue().getSourceLocation().getFilename();
                    newIndex.filesToMetadata.computeIfAbsent(filename, (f) -> new HashMap<>())
                            .put(metadataEntry.getKey(), metadataEntry.getValue());
                }
            }

            for (Shape shape : model.toSet()) {
                String shapeSourceFilename = shape.getSourceLocation().getFilename();
                newIndex.filesToDefinedShapes.computeIfAbsent(shapeSourceFilename, (f) -> new HashSet<>())
                        .add(shape);

                // Identical inline collections in different files share a single synthetic
                // shape, defined in only one of them. If that file is reloaded without the
                // collection, the shape would disappear, so the other files must be reloaded
                // too, to re-create it.
                if (shape instanceof MemberShape member) {
                    model.getShape(member.getTarget())
                            .filter(target -> target.hasTrait(SyntheticShapeTrait.ID)
                                    && !target.getSourceLocation().getFilename().equals(shapeSourceFilename))
                            .ifPresent(target -> newIndex.shapeIdsToDependenciesFiles
                                    .computeIfAbsent(target.getId(), (i) -> new HashSet<>())
                                    .add(shapeSourceFilename));
                }

                for (Trait traitApplication : shape.getAllTraits().values()) {
                    // We only care about trait applications in the source files
                    if (traitApplication.isSynthetic()) {
                        continue;
                    }

                    Node traitNode = traitApplication.toNode();
                    if (traitNode.isArrayNode()) {
                        for (Node element : traitNode.expectArrayNode()) {
                            SourceLocation elementSourceLocation = element.getSourceLocation();
                            String elementSourceFilename = elementSourceLocation.getFilename();
                            if (!isNone(elementSourceLocation) && !elementSourceFilename.equals(shapeSourceFilename)) {
                                newIndex.filesToDependentFiles
                                        .computeIfAbsent(elementSourceFilename, (f) -> new HashSet<>())
                                        .add(shapeSourceFilename);
                                newIndex.shapeIdsToDependenciesFiles
                                        .computeIfAbsent(shape.getId(), (i) -> new HashSet<>())
                                        .add(elementSourceFilename);
                            }
                        }
                    } else {
                        SourceLocation traitSourceLocation = traitNode.getSourceLocation();
                        String traitSourceFilename = traitSourceLocation.getFilename();
                        if (!isNone(traitSourceLocation) && !traitSourceFilename.equals(shapeSourceFilename)) {
                            newIndex.shapesToAppliedTraitsInOtherFiles
                                    .computeIfAbsent(shape.getId(), (i) -> new ArrayList<>())
                                    .add(traitApplication);
                            newIndex.filesToTraitsTheyApply
                                    .computeIfAbsent(traitSourceFilename, (f) -> new HashMap<>())
                                    .computeIfAbsent(shape.getId(), (i) -> new ArrayList<>())
                                    .add(traitApplication);
                        }
                    }
                }
            }

            return newIndex;
        }

        private static boolean isNone(SourceLocation sourceLocation) {
            return sourceLocation.getFilename().equals(SourceLocation.NONE.getFilename());
        }
    }
}

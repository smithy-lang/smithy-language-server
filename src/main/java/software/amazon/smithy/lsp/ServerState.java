/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */

package software.amazon.smithy.lsp;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import java.util.logging.Logger;
import org.eclipse.lsp4j.FileEvent;
import org.eclipse.lsp4j.WorkspaceFolder;
import software.amazon.smithy.build.model.MavenConfig;
import software.amazon.smithy.lsp.document.Document;
import software.amazon.smithy.lsp.project.Project;
import software.amazon.smithy.lsp.project.ProjectAndFile;
import software.amazon.smithy.lsp.project.ProjectChange;
import software.amazon.smithy.lsp.project.ProjectFile;
import software.amazon.smithy.lsp.project.ProjectLoader;
import software.amazon.smithy.lsp.protocol.LspAdapter;
import software.amazon.smithy.model.validation.ValidationEvent;
import software.amazon.smithy.utils.IoUtils;

/**
 * Keeps track of the state of the server.
 */
public final class ServerState implements ManagedFiles {
    private static final Logger LOGGER = Logger.getLogger(ServerState.class.getName());
    private static final long INITIAL_DEPENDENCY_RESOLUTION_RETRY_COOLDOWN_NANOS = TimeUnit.SECONDS.toNanos(30);
    private static final long MAX_DEPENDENCY_RESOLUTION_RETRY_COOLDOWN_NANOS = TimeUnit.MINUTES.toNanos(10);

    private final Map<String, Project> projects;
    private final Set<Path> workspacePaths;
    // The paths of open files, to the URIs the client sent for them. Clients may encode a path
    // differently than LspAdapter.toUri, such as file:///c%3A/... on Windows
    private final Map<String, String> managedUris;
    private final FileTasks lifecycleTasks;
    private final Map<String, DependencyResolutionFailure> dependencyResolutionFailures;
    private final LongSupplier nanoTime;

    /**
     * Create a new, empty server state.
     */
    public ServerState() {
        this(System::nanoTime);
    }

    ServerState(LongSupplier nanoTime) {
        this.projects = new HashMap<>();
        this.workspacePaths = new HashSet<>();
        this.managedUris = new HashMap<>();
        this.lifecycleTasks = new FileTasks();
        this.dependencyResolutionFailures = new HashMap<>();
        this.nanoTime = nanoTime;
    }

    /**
     * @return All projects tracked by the server.
     */
    public Collection<Project> getAllProjects() {
        return projects.values();
    }

    /**
     * @return All files managed by the server, including their projects.
     */
    public Collection<ProjectAndFile> getAllManaged() {
        List<ProjectAndFile> allManaged = new ArrayList<>(managedUris.size());
        for (String uri : managedUris.values()) {
            allManaged.add(findManaged(uri));
        }
        return allManaged;
    }

    /**
     * @return All workspace paths tracked by the server.
     */
    public Set<Path> workspacePaths() {
        return workspacePaths;
    }

    @Override
    public Document getManagedDocument(String uri) {
        if (managedUris.containsKey(LspAdapter.toPath(uri))) {
            ProjectAndFile projectAndFile = findProjectAndFile(uri);
            if (projectAndFile != null) {
                return projectAndFile.file().document();
            }
        }

        return null;
    }

    FileTasks lifecycleTasks() {
        return lifecycleTasks;
    }

    Project findProjectByRoot(String root) {
        return projects.get(root);
    }

    ProjectAndFile findProjectAndFile(String uri) {
        for (Project project : projects.values()) {
            ProjectFile projectFile = project.getProjectFile(uri);
            if (projectFile != null) {
                return new ProjectAndFile(uri, project, projectFile);
            }
        }

        return null;
    }

    ProjectAndFile findManaged(String uri) {
        if (managedUris.containsKey(LspAdapter.toPath(uri))) {
            return findProjectAndFile(uri);
        }
        return null;
    }

    ProjectAndFile open(String uri, String text) {
        managedUris.put(LspAdapter.toPath(uri), uri);

        ProjectAndFile projectAndFile = findProjectAndFile(uri);
        if (projectAndFile != null) {
            projectAndFile.file().document().applyEdit(null, text);
        } else {
            // A newly created build file or smithy file may be opened before we receive the
            // `didChangeWatchedFiles` notification, so we either need to load an unresolved
            // project (build file), or load a detached project (smithy file). When we receive
            // `didChangeWatchedFiles` we will move the file into a regular project, if applicable.
            Path path = Path.of(LspAdapter.toPath(uri));
            if (FilePatterns.GLOBAL_BUILD_FILES_MATCHER.matches(path)) {
                Project project = ProjectLoader.loadUnresolved(path, text);
                projects.put(uri, project);
                return findProjectAndFile(uri);
            }

            createDetachedProject(uri, text);
            projectAndFile = findProjectAndFile(uri); // Note: This will always be present
        }

        return projectAndFile;
    }

    /**
     * Closes a file, which drops its project if it's detached or unresolved.
     * The text of a closed file is what's on disk, so if a file in a project
     * has unsaved changes, its document is reverted to the file.
     *
     * @param uri The URI of the file to close.
     * @return The file, if its document was reverted, so its project needs a
     *  rebuild, or its config a validation, otherwise {@code null}.
     */
    ProjectAndFile close(String uri) {
        managedUris.remove(LspAdapter.toPath(uri));

        ProjectAndFile projectAndFile = findProjectAndFile(uri);
        if (projectAndFile == null) {
            return null;
        }
        if (shouldDropOnClose(projectAndFile.project())) {
            lifecycleTasks.cancelTask(uri);
            projects.remove(uri);
            return null;
        }
        if (revertToDisk(projectAndFile.file())) {
            return projectAndFile;
        }
        return null;
    }

    // Returns whether the document had unsaved changes
    private static boolean revertToDisk(ProjectFile projectFile) {
        // The model stores the paths of files in jars as URIs, and they're read-only
        String path = projectFile.path();
        if (LspAdapter.isJarFile(path) || LspAdapter.isSmithyJarFile(path)) {
            return false;
        }
        String text;
        try {
            text = IoUtils.readUtf8File(path);
        } catch (UncheckedIOException e) {
            // The file was moved or deleted, which a file event reports
            return false;
        }
        Document document = projectFile.document();
        if (document.copyText().equals(text)) {
            return false;
        }
        document.applyEdit(null, text);
        projectFile.reparse();
        return true;
    }

    private static boolean shouldDropOnClose(Project project) {
        return project.type() == Project.Type.DETACHED || project.type() == Project.Type.UNRESOLVED;
    }

    List<Exception> tryInitProject(Path root) {
        LOGGER.finest("Initializing project at " + root);
        String projectName = root.toString();
        Project oldProject = projects.get(projectName);
        try {
            Project updatedProject = ProjectLoader.load(root, this);

            // The reload has the current text of open files, so pending tasks and rebuilds of
            // the files it loaded, or that were in the old project, are superseded. Otherwise,
            // they could send diagnostics of the project they started in after the reload's.
            // Files in other projects keep their pending tasks.
            for (String uri : managedUris.values()) {
                if ((oldProject != null && oldProject.getProjectFile(uri) != null)
                        || updatedProject.getProjectFile(uri) != null) {
                    lifecycleTasks.cancelTask(uri);
                    lifecycleTasks.startRebuild(uri);
                }
            }
            lifecycleTasks.reload(projectName);

            if (updatedProject.type() == Project.Type.EMPTY) {
                removeProjectAndResolve(projectName);
            } else {
                resolveProjects(projects.get(projectName), updatedProject);
                projects.put(projectName, updatedProject);
            }

            LOGGER.finest("Initialized project at " + root);
            Set<String> errorMessages = new LinkedHashSet<>();
            for (ValidationEvent event : updatedProject.configEvents()) {
                if (event.getId().equals("DependencyResolver")) {
                    errorMessages.add(event.getMessage());
                }
            }
            List<Exception> errors = new ArrayList<>(errorMessages.size());
            for (String message : errorMessages) {
                errors.add(new RuntimeException(message));
            }
            if (errors.isEmpty()) {
                dependencyResolutionFailures.remove(projectName);
            } else {
                // Retries of a different Maven config don't say anything about this one
                MavenConfig maven = updatedProject.mavenConfig();
                DependencyResolutionFailure previous = dependencyResolutionFailures.get(projectName);
                int failedRetries = previous != null && previous.maven().equals(maven)
                        ? previous.failedRetries()
                        : 0;
                dependencyResolutionFailures.put(projectName,
                        new DependencyResolutionFailure(nanoTime.getAsLong(), failedRetries, maven));
            }
            return errors;
        } catch (Exception e) {
            LOGGER.severe("Failed to load project at " + root);

            // If we overwrite an existing project with an empty one, we lose track of the state of tracked
            // files. Instead, we will just keep the original project before the reload failure.
            projects.computeIfAbsent(projectName, ignored -> Project.empty(root));
            dependencyResolutionFailures.computeIfPresent(projectName, (name, failure) ->
                    new DependencyResolutionFailure(nanoTime.getAsLong(), failure.failedRetries(), failure.maven()));

            return List.of(e);
        }
    }

    /**
     * Whether to reload a project because its last load failed to resolve Maven dependencies,
     * for example because a repository wasn't reachable. Each failed attempt can block the
     * server for as long as the repository takes to time out, so a project isn't retried until
     * a cooldown after the last failed attempt finished. The cooldown starts at 30 seconds, and
     * doubles with each failed retry, up to 10 minutes.
     *
     * @param project The project to check.
     * @return Whether to reload the project.
     */
    boolean shouldRetryDependencyResolution(Project project) {
        String projectName = project.root().toString();
        DependencyResolutionFailure failure = dependencyResolutionFailures.get(projectName);
        if (failure == null || projects.get(projectName) != project) {
            return false;
        }
        long cooldown = INITIAL_DEPENDENCY_RESOLUTION_RETRY_COOLDOWN_NANOS;
        for (int i = 0; i < failure.failedRetries() && cooldown < MAX_DEPENDENCY_RESOLUTION_RETRY_COOLDOWN_NANOS; i++) {
            cooldown *= 2;
        }
        cooldown = Math.min(cooldown, MAX_DEPENDENCY_RESOLUTION_RETRY_COOLDOWN_NANOS);
        return nanoTime.getAsLong() - failure.finishedAt() >= cooldown;
    }

    /**
     * Reloads a project that {@link #shouldRetryDependencyResolution} says to retry. Unlike other
     * reloads, like after a build file changes, a failed retry makes the next cooldown longer.
     *
     * @param project The project to reload.
     * @return The errors from loading the project.
     */
    List<Exception> retryDependencyResolution(Project project) {
        List<Exception> errors = tryInitProject(project.root());
        dependencyResolutionFailures.computeIfPresent(project.root().toString(), (name, failure) ->
                new DependencyResolutionFailure(failure.finishedAt(), failure.failedRetries() + 1, failure.maven()));
        return errors;
    }

    List<Exception> loadWorkspace(WorkspaceFolder workspaceFolder) {
        Path workspaceRoot = Paths.get(URI.create(workspaceFolder.getUri()));
        workspacePaths.add(workspaceRoot);
        List<Exception> errors = new ArrayList<>();
        try {
            List<Path> projectRoots = ProjectRootVisitor.findProjectRoots(workspaceRoot);
            for (Path root : projectRoots) {
                errors.addAll(tryInitProject(root));
            }
        } catch (IOException e) {
            LOGGER.severe(e.getMessage());
        }
        return errors;
    }

    void removeWorkspace(WorkspaceFolder folder) {
        Path workspaceRoot = Paths.get(URI.create(folder.getUri()));
        workspacePaths.remove(workspaceRoot);

        // Have to do the removal separately, so we don't modify project.attachedProjects()
        // while iterating through it
        List<String> projectsToRemove = new ArrayList<>();
        for (var entry : projects.entrySet()) {
            Project.Type type = entry.getValue().type();
            // An empty project is one whose load failed, and isn't tied to an open file
            if ((type == Project.Type.NORMAL || type == Project.Type.EMPTY)
                    && entry.getValue().root().startsWith(workspaceRoot)) {
                projectsToRemove.add(entry.getKey());
            }
        }

        for (String projectName : projectsToRemove) {
            // Like a reload, the removal supersedes pending tasks and rebuilds of the project's files
            Project project = projects.get(projectName);
            for (String uri : managedUris.values()) {
                if (project.getProjectFile(uri) != null) {
                    lifecycleTasks.cancelTask(uri);
                    lifecycleTasks.startRebuild(uri);
                }
            }
            lifecycleTasks.reload(projectName);
            removeProjectAndResolve(projectName);
        }
    }

    List<Exception> applyFileEvents(List<FileEvent> events) {
        List<Exception> errors = new ArrayList<>();

        var changes = WorkspaceChanges.computeWorkspaceChanges(events, this);

        for (var entry : changes.byProject().entrySet()) {
            String projectRoot = entry.getKey();
            ProjectChange projectChange = entry.getValue();

            Project project = findProjectByRoot(projectRoot);

            if (!projectChange.changedBuildFileUris().isEmpty()) {
                // Note: this will take care of removing projects when build files are
                // deleted
                errors.addAll(tryInitProject(project.root()));
            } else {
                Set<String> createdUris = projectChange.createdSmithyFileUris();
                Set<String> deletedUris = projectChange.deletedSmithyFileUris();

                project.updateFiles(createdUris, deletedUris);

                // If any file was previously opened and created a detached project, remove them
                Set<String> createdPaths = new HashSet<>(createdUris.size());
                for (String createdUri : createdUris) {
                    createdPaths.add(LspAdapter.toPath(createdUri));
                }
                removeDetachedOrUnresolvedProjects(createdPaths);
            }
        }

        for (var newProjectRoot : changes.newProjectRoots()) {
            errors.addAll(tryInitProject(newProjectRoot));
        }

        return errors;
    }

    private void removeProjectAndResolve(String projectName) {
        Project removedProject = projects.remove(projectName);
        if (removedProject != null) {
            resolveProjects(removedProject, Project.empty(removedProject.root()));
        }
    }

    private void resolveProjects(Project oldProject, Project updatedProject) {
        // There may be unresolved projects that have been resolved by the updated project, so
        // we need to remove them here.
        removeDetachedOrUnresolvedProjects(updatedProject.getAllBuildFilePaths());

        // This is a project reload, so we need to resolve any added/removed files
        // that need to be moved to or from detachedProjects projects.
        if (oldProject != null) {
            Set<String> currentProjectSmithyPaths = oldProject.getAllSmithyFilePaths();
            Set<String> updatedProjectSmithyPaths = updatedProject.getAllSmithyFilePaths();

            Set<String> addedPaths = new HashSet<>(updatedProjectSmithyPaths);
            addedPaths.removeAll(currentProjectSmithyPaths);
            removeDetachedOrUnresolvedProjects(addedPaths);

            Set<String> removedPaths = new HashSet<>(currentProjectSmithyPaths);
            removedPaths.removeAll(updatedProjectSmithyPaths);
            for (String removedPath : removedPaths) {
                String removedUri = managedUris.get(removedPath);
                // Only move to a detached project if the file is managed
                if (removedUri != null) {
                    Document removedDocument = oldProject.getProjectFile(removedUri).document();
                    createDetachedProject(removedUri, removedDocument.copyText());
                }
            }
        } else {
            // This is a new project, so there may be detached projects that are resolved by
            // this new project.
            removeDetachedOrUnresolvedProjects(updatedProject.getAllSmithyFilePaths());
        }
    }

    private void removeDetachedOrUnresolvedProjects(Set<String> filePaths) {
        for (String filePath : filePaths) {
            // Detached and unresolved projects are only kept for open files
            String uri = managedUris.get(filePath);
            if (uri != null) {
                projects.remove(uri);
            }
        }
    }

    private void createDetachedProject(String uri, String text) {
        Project project = ProjectLoader.loadDetached(uri, text);
        projects.put(uri, project);
    }

    // When a project's last load that failed to resolve Maven dependencies finished, how many
    // retries of it in a row failed, and the Maven config they failed with
    private record DependencyResolutionFailure(long finishedAt, int failedRetries, MavenConfig maven) {
    }
}

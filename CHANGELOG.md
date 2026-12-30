# Smithy Language Server Changelog

## 0.11.4 (2026-12-30)

### Bug fixes

* Fixed document symbols, hover, Go to Definition, Find References and Rename missing shapes after an object or array value, like in a trait, metadata or a member default, that closes on the same line as a quoted string in it that has an escaped line break (`\` at the end of a line) or ends with an escaped backslash, like `@tags(["C:\\"])` ([#371](https://github.com/smithy-lang/smithy-language-server/pull/371))
* Fixed document symbols, hover, Go to Definition, Find References and Rename missing shapes after an object or array value, like in a trait, metadata or a member default, that closes on the same line where a quoted string in it that spans multiple lines ends, unless another value or key follows that string on its last line without a comma, like `["a` and `b" "c"]` on two lines ([#259](https://github.com/smithy-lang/smithy-language-server/pull/259))
* Fixed document symbols listing words from the later lines of a quoted string that spans multiple lines as shapes or members, unless another member follows that string on its last line without a comma, or another statement follows it on that line ([#259](https://github.com/smithy-lang/smithy-language-server/pull/259))
* Fixed hover, Go to Definition, Find References and Rename doing nothing when the cursor is on a quoted `@idRef` value that uses a string escape, like `"com.example#F\u006Fo"`, unless the escape is a `#` or `$` ([#379](https://github.com/smithy-lang/smithy-language-server/pull/379))
* Fixed build files, like `smithy-build.json`, dropping or garbling a string that ends with an escaped backslash, like `"build\\"`, and sometimes the keys and values after it, which could leave model files out of the project ([#371](https://github.com/smithy-lang/smithy-language-server/pull/371))
* Fixed a project whose Maven dependencies failed to resolve, for example because a repository wasn't reachable, staying without them until a build file was saved or the editor restarted. The project now loads again when one of its files is opened or saved, waiting 30 seconds after a failed attempt, and twice as long after each failed retry, up to 10 minutes ([#372](https://github.com/smithy-lang/smithy-language-server/pull/372))
* Fixed a project whose first load failed, for example because `smithy-build.json` couldn't be read, staying open after its workspace folder was removed ([#376](https://github.com/smithy-lang/smithy-language-server/pull/376))
* Fixed open Smithy files missing the "This file isn't attached to a project" warning, or keeping diagnostics from their removed project, when their workspace folder was removed within 200 ms after one of them was edited, or while their project was being rebuilt after an edit or save ([#378](https://github.com/smithy-lang/smithy-language-server/pull/378))
* Fixed a project whose first load failed, for example because `smithy-build.json` couldn't be read, not reloading when its build file is saved in the editor ([#377](https://github.com/smithy-lang/smithy-language-server/pull/377))
* Fixed completions for `namespace` in `metadata suppressions` and `severityOverrides`, and for `namespaces` in `metadata validators`, failing with an internal error when two Smithy files in the project or its dependencies have the same namespace ([#375](https://github.com/smithy-lang/smithy-language-server/pull/375))
* Fixed an open Smithy file keeping the "This file isn't attached to a project" warning, and Go to Definition not finding shapes in other files of its project, until the editor restarted, when its project loaded after the file was opened, like after fixing a `smithy-build.json` whose first load failed, creating `smithy-build.json` next to the file, or adding the file to the project's sources, and the editor's URI for the file encodes its path differently than the server, like VS Code on Windows, which encodes the drive letter's colon (`file:///c%3A/...`) ([#374](https://github.com/smithy-lang/smithy-language-server/pull/374))
* Fixed the server ignoring unsaved changes of open files when the editor's URI for a file encodes its path differently than the server, like VS Code on Windows. Project reloads, like after saving `smithy-build.json`, used the saved text of open Smithy and build files, and a Smithy file outside a project that was opened with unsaved changes was loaded from its saved text. The server's text of those files then differed from the editor's until they were closed ([#374](https://github.com/smithy-lang/smithy-language-server/pull/374))
* Fixed an open Smithy file removed from its project's sources, like by editing `smithy-build.json`, being left out of every project when the editor's URI for the file encodes its path differently than the server, like VS Code on Windows. Until that file was closed, other open files could miss updated diagnostics after a project reload, like after saving `smithy-build.json`, and requests on that file, like hover, failed with "attempted to get file for hover that isn't tracked" ([#374](https://github.com/smithy-lang/smithy-language-server/pull/374))

## 0.11.3 (2026-12-28)

### Bug fixes

* Fixed the project not reloading when a build file, like `smithy-build.json`, changes outside the editor, for example after `git checkout` or `git pull` ([#354](https://github.com/smithy-lang/smithy-language-server/pull/354))
* Fixed a project whose first load failed, for example because `smithy-build.json` couldn't be read, not reloading when its build file changes outside the editor ([#359](https://github.com/smithy-lang/smithy-language-server/pull/359))
* Fixed the project keeping the old config when a build file that's open and unmodified in the editor changes outside the editor, and the client sends the watched-file change before reloading the editor buffer ([#369](https://github.com/smithy-lang/smithy-language-server/pull/369))
* Fixed other open Smithy files in a project showing diagnostics from before a project reload, like after saving `smithy-build.json`, when the reload happened while the project was being rebuilt after a change to a Smithy file that started, changed or ended a model load failure, like an invalid `#hex` value ([#366](https://github.com/smithy-lang/smithy-language-server/pull/366))
* Fixed a Smithy file keeping the "Failed to load model" error until it was edited or saved when it was opened before its project finished rebuilding after another file was edited, saved, or closed with unsaved changes, and the rebuild ended a model load failure, like after fixing an invalid `#hex` value ([#368](https://github.com/smithy-lang/smithy-language-server/pull/368))
* Fixed Find References and Rename sometimes failing with an internal error when a Smithy file is created or deleted while the request runs ([#357](https://github.com/smithy-lang/smithy-language-server/pull/357))
* Fixed Find References and Rename skipping quoted `@idRef` values that use a string escape, like `"com.example#F\u006Fo"`, unless the escape is a `#` or `$` ([#365](https://github.com/smithy-lang/smithy-language-server/pull/365))
* Fixed the "Define the Smithy version" quick fix inserting `$version: "1"` in files without shape or `apply` statements, which then needed a second quick fix to update to IDL 2. It now inserts `$version: "2"` there, and its title shows the version it inserts ([#358](https://github.com/smithy-lang/smithy-language-server/pull/358))
* Fixed the server taking about 60 seconds to exit after an error, like running out of memory while loading a project during `initialize`, stopped it from receiving messages. It now exits with code 1 right away ([#362](https://github.com/smithy-lang/smithy-language-server/pull/362))
* Fixed the server exiting with code 0 when the client closes its input stream, stdin or the socket with `--port`, without sending a `shutdown` request first. It now exits with code 1, like it does for `exit` without `shutdown` ([#362](https://github.com/smithy-lang/smithy-language-server/pull/362))

## 0.11.2 (2026-12-22)

### Bug fixes

* Fixed hover and completion in a build file finding the wrong key after opening it with text that differs from the file on disk, and closing a build file not discarding its unsaved changes ([#338](https://github.com/smithy-lang/smithy-language-server/pull/338))
* Fixed Find References and Rename skipping `apply` statements that target the shape or one of its members ([#343](https://github.com/smithy-lang/smithy-language-server/pull/343))
* Fixed Find References and Rename skipping `@idRef` values that name a member the shape doesn't have, like `Foo$baz` ([#346](https://github.com/smithy-lang/smithy-language-server/pull/346))
* Fixed Find References including the `$member` suffix in the range of a reference written as a member ID, like `Foo$bar` ([#347](https://github.com/smithy-lang/smithy-language-server/pull/347))
* Fixed hover, definition, references, rename, and completion requests failing with an internal error before the first statement of a file, like in a license header comment or in a file with only comments ([#339](https://github.com/smithy-lang/smithy-language-server/pull/339))
* Fixed the server exiting with code 0 when the client sends `exit` without a `shutdown` request first. It now exits with code 1, as the LSP spec requires ([#348](https://github.com/smithy-lang/smithy-language-server/pull/348))
* Fixed diagnostics not updating after a change to a Smithy file when, within 200 ms, another project's build file changes, a new project's build file is created, or a workspace folder is added ([#351](https://github.com/smithy-lang/smithy-language-server/pull/351))

## 0.11.1 (2026-12-18)

### Features

* Added a 200 ms delay before rebuilding the model after a change to a Smithy file, restarted by each change, so quick edits rebuild once. Saving still rebuilds right away. ([#329](https://github.com/smithy-lang/smithy-language-server/pull/329))

### Bug fixes

* Fixed document symbols, folding ranges, and inlay hints being empty for an open Smithy file that isn't in a project when the server starts ([#335](https://github.com/smithy-lang/smithy-language-server/pull/335))
* Fixed hover and other requests landing on the wrong shape after opening a Smithy file whose text differs from the file on disk, like unsaved changes or other line endings ([#337](https://github.com/smithy-lang/smithy-language-server/pull/337))

### Other

* Bumped lsp4j to 1.0.0 ([#328](https://github.com/smithy-lang/smithy-language-server/pull/328))

## 0.11.0 (2026-12-10)

### Features

* Added `serverInfo` with the server name and version to the `initialize` response ([#317](https://github.com/smithy-lang/smithy-language-server/pull/317))

### Bug fixes

* Fixed hover failing on shapes with members that target shapes that don't exist. ([#322](https://github.com/smithy-lang/smithy-language-server/pull/322))
* Fixed the default value of an elided member, like `$id = "foo"`, being parsed as another member, which showed up in document symbols. ([#321](https://github.com/smithy-lang/smithy-language-server/pull/321))
* Fixed members of IDL 1.0 `set` shapes not being parsed. ([#319](https://github.com/smithy-lang/smithy-language-server/pull/319))
* Fixed an invalid token in a shape's body, like `structure Foo {?}`, causing the shape's closing brace to be skipped and the following shapes to be parsed as its members ([#323](https://github.com/smithy-lang/smithy-language-server/pull/323))
* Fixed document symbols failing on an operation, service, or resource member that doesn't have a name yet, like `: Foo`. Members without a name are left out of document symbols. ([#324](https://github.com/smithy-lang/smithy-language-server/pull/324))
* Fixed document symbols failing when a shape is left unclosed at the end of the file.
* Fixed textDocument/declaration requests failing with an internal error ([#278](https://github.com/smithy-lang/smithy-language-server/pull/278))
* Fixed textDocument/definition and textDocument/hover requests failing with an internal error on comments in shape bodies in files with `use` statements ([#318](https://github.com/smithy-lang/smithy-language-server/pull/318))
* Fixed inlay hints missing when the requested range ends at the end of the document ([#279](https://github.com/smithy-lang/smithy-language-server/pull/279))
* Fixed inlay hints ignoring the requested range when the range start is out of bounds ([#286](https://github.com/smithy-lang/smithy-language-server/pull/286))
* Fixed diagnostics on an empty Smithy file having a negative end character ([#282](https://github.com/smithy-lang/smithy-language-server/pull/282))
* Fixed diagnostics on a one-line Smithy file without a trailing newline omitting the last character ([#289](https://github.com/smithy-lang/smithy-language-server/pull/289))
* Fixed the model and diagnostics sometimes reflecting an earlier version of a Smithy file after several quick edits ([#307](https://github.com/smithy-lang/smithy-language-server/pull/307))
* Fixed smithy/selectorCommand returning empty ranges instead of the ranges of shape and member names ([#287](https://github.com/smithy-lang/smithy-language-server/pull/287))
* Fixed smithy/selectorCommand returning an empty list instead of an error for an invalid selector expression ([#290](https://github.com/smithy-lang/smithy-language-server/pull/290))
* Fixed the server waiting 60 seconds to exit after its input stream closes ([#291](https://github.com/smithy-lang/smithy-language-server/pull/291))
* Fixed diagnostics silently no longer updating when a change to a loaded project makes loading the model throw, such as for `#hex "a"`, which now reports an error on each file whose changes aren't loaded ([#325](https://github.com/smithy-lang/smithy-language-server/pull/325))
* Fixed unsaved changes to a Smithy file staying in the model after the file is closed without saving them ([#325](https://github.com/smithy-lang/smithy-language-server/pull/325))
* Fixed file watchers never reporting created or deleted files on Windows ([#315](https://github.com/smithy-lang/smithy-language-server/pull/315))

### Other

* Bumped minimum Smithy version to 1.75.1. ([#288](https://github.com/smithy-lang/smithy-language-server/pull/288))

## 0.10.0 (2026-11-24)

### Bug fixes

* Fixed project load errors, such as Maven dependency resolution failures, not being reported on initial workspace load ([#269](https://github.com/smithy-lang/smithy-language-server/pull/269))

### Other

* Updated the bundled runtime images to include the latest Amazon Corretto 21 fixes.
* Bumped minimum Smithy version to 1.75.0. ([#267](https://github.com/smithy-lang/smithy-language-server/pull/267))

## 0.9.0 (2026-06-04)

### Other

* Bump to update to the latest Smithy version.

## 0.8.0 (2025-10-08)

### Breaking
* Changed file layout of GitHub release zips, so contents are not in a nested directory ([#234](https://github.com/smithy-lang/smithy-language-server/pull/234))
* Changed Maven artifact to no longer be an uber jar ([#235](https://github.com/smithy-lang/smithy-language-server/pull/235))

### Features
* Added validation event hints to diagnostics, when present ([#230](https://github.com/smithy-lang/smithy-language-server/pull/230))

### Bug fixes
* Fixed loading projects when dependency paths have special characters ([#233](https://github.com/smithy-lang/smithy-language-server/pull/233))
* Fixed possible `NoSuchMethod` error in model validation with Smithy 1.62.0 ([#238](https://github.com/smithy-lang/smithy-language-server/pull/238))

### Documentation
* Added installation instructions to README ([#232](https://github.com/smithy-lang/smithy-language-server/pull/232))

## 0.7.0 (2025-04-15)

### Features
* Added standalone runtime images to GitHub release, to run the language server without a local Java installation. ([#159](https://github.com/smithy-lang/smithy-language-server/pull/159))
* Improved how the language server is launched from the CLI. ([#218](https://github.com/smithy-lang/smithy-language-server/pull/218))
* Added textDocument/rename support. ([#213](https://github.com/smithy-lang/smithy-language-server/pull/213))
* Added textDocument/references support. ([#213](https://github.com/smithy-lang/smithy-language-server/pull/213))
* Made textDocument/documentSymbol return hierarchical symbols. ([#206](https://github.com/smithy-lang/smithy-language-server/pull/206))

### Bug fixes
* Fixed possible crash on initialization. ([#216](https://github.com/smithy-lang/smithy-language-server/pull/216))
* Removed extraneous validation events from hover content. ([#214](https://github.com/smithy-lang/smithy-language-server/pull/214))

## 0.6.0 (2025-03-10)

### Features
* Improved completions, definition, and hover for everything in the IDL. ([#166](https://github.com/smithy-lang/smithy-language-server/pull/166))
* Diagnostics for smithy-build.json. ([#188](https://github.com/smithy-lang/smithy-language-server/pull/188))
* Completions for smithy-build.json. ([#193](https://github.com/smithy-lang/smithy-language-server/pull/193))
* Hover for smithy-build.json. ([#202](https://github.com/smithy-lang/smithy-language-server/pull/202))
* Folding range for traits and shape blocks. ([#190](https://github.com/smithy-lang/smithy-language-server/pull/190))
* Inlay hints of the name of inline operation input/output. ([#200](https://github.com/smithy-lang/smithy-language-server/pull/200))

### Bug fixes
* Fixed crash when calling setTrace or cancelProgress. ([#183](https://github.com/smithy-lang/smithy-language-server/pull/183))
* Fixed potential conflicting trait definition when rebuilding. ([#196](https://github.com/smithy-lang/smithy-language-server/pull/196))

## 0.5.0 (2024-11-06)

### Features
* Added support for projects nested in subdirectories of a workspace. The server can now load multiple projects within the same workspace. ([#167](https://github.com/smithy-lang/smithy-language-server/pull/167))
* Improved location of diagnostics. Diagnostics now appear only on the token, rather than including a bunch of whitespace. ([#179](https://github.com/smithy-lang/smithy-language-server/pull/179))

### Bug fixes
* Fixed potential deadlock in `didChangeWorkspaceFolders`. ([#167](https://github.com/smithy-lang/smithy-language-server/pull/167))

## 0.4.1 (2024-09-09)

### Features
* Added support for multiple workspaces. ([#160](https://github.com/smithy-lang/smithy-language-server/pull/160))

### Bug fixes
* Fixed file patterns for `didChangeWatchedFiles` on Windows. ([#160](https://github.com/smithy-lang/smithy-language-server/pull/160))

## 0.4.0 (2024-07-30)

### Breaking
* Upgraded JDK version to 21 ([#157](https://github.com/smithy-lang/smithy-language-server/pull/157))

### Features
* Made various performance improvements ([#146](https://github.com/smithy-lang/smithy-language-server/pull/146))
* Added support for using build-system agnostic .smithy-project.json to tell the server where project files and locally dependencies are ([#146](https://github.com/smithy-lang/smithy-language-server/pull/146))
* Added configuration option for minimum severity of validation events ([#146](https://github.com/smithy-lang/smithy-language-server/pull/146))
* Switched to smithy-syntax formatter ([#146](https://github.com/smithy-lang/smithy-language-server/pull/146))
* Added progress reporting on load ([#146](https://github.com/smithy-lang/smithy-language-server/pull/146))

### Removed/Replaced
* Removed generation of smithy.lsp.log file in favor of smithyLsp.trace.server and sending client logMessage notifications ([#146](https://github.com/smithy-lang/smithy-language-server/pull/146))
* Removed loading of every .smithy file found in all subdirectories of root path. Instead, server loads single files as separate models, or any files specified in smithy-build.json as a project ([#146](https://github.com/smithy-lang/smithy-language-server/pull/146))

### Bug fixes
* Fixed erroneously loading files in build directories, which could cause conflicting shape definitions ([#146](https://github.com/smithy-lang/smithy-language-server/pull/146))

## 0.2.4 (2024-11-08)

### Features
* Upgraded Smithy version to 1.40.0 ([#128](https://github.com/awslabs/smithy-language-server/pull/128))
* Added setting to enable LspLog ([#125](https://github.com/awslabs/smithy-language-server/pull/125))
* Added formatting with smithytranslate-formatter ([#117](https://github.com/awslabs/smithy-language-server/pull/117))
* Added Smithy CLI maven resolution ([#113](https://github.com/awslabs/smithy-language-server/pull/113))
* Added basic textDocument/documentSymbol ([#99](https://github.com/awslabs/smithy-language-server/pull/99))

### Bug fixes
* Fixed matching inline inputs and outputs with operations ([#111](https://github.com/awslabs/smithy-language-server/pull/111))
* Fixed loading of workspaces ([#101](https://github.com/awslabs/smithy-language-server/pull/101))
* Fixed location of elided members ([#98](https://github.com/awslabs/smithy-language-server/pull/98))

## 0.2.3 (2023-03-15)

### Features
* Added formatter to apply style guide to model files ([#89](https://github.com/awslabs/smithy-language-server/pull/89))
* Added diagnostic and code action to define or update to IDL 2 ([#86](https://github.com/awslabs/smithy-language-server/pull/86))

## 0.2.2 (2022-12-27)

### Bug fixes
* Fix bug where validators from external jars were not being used ([#82](https://github.com/awslabs/smithy-language-server/pull/82))

## 0.2.1 (2022-09-29)

### Features
* Display error message in hover content when hovering on a shape with unknown traits ([#74](https://github.com/awslabs/smithy-language-server/pull/74))
* Allow definition and hover to continue working in a model with unknown traits ([#74](https://github.com/awslabs/smithy-language-server/pull/74))

### Bug fixes
* Fix crashes when trying to hover in a model with unknown traits ([#74](https://github.com/awslabs/smithy-language-server/pull/74))
* Fix crashes caused by using an apply statement on mixed in members from another namespace ([#70](https://github.com/awslabs/smithy-language-server/pull/70))

## 0.2.0 (2022-08-29)

### Features
* Added Smithy IDL 2 support ([#61](https://github.com/awslabs/smithy-language-server/pull/61))
* Added support for hovering over shapes to show their definitions ([#63](https://github.com/awslabs/smithy-language-server/pull/63))

## 0.1.0 (2022-06-08)

### Features
* Initial Language Server implementation handling server initialization and shutdown. ([#1](https://github.com/awslabs/smithy-language-server/pull/1))
* Added auto-completions, including context aware trait completions. ([#1](https://github.com/awslabs/smithy-language-server/pull/1), [#45](https://github.com/awslabs/smithy-language-server/pull/45))
* Added jump to definition for shapes defined within a workspace. ([#1](https://github.com/awslabs/smithy-language-server/pull/1), [#35](https://github.com/awslabs/smithy-language-server/pull/35))
* Added returning model validation events as code diagnostics. ([#1](https://github.com/awslabs/smithy-language-server/pull/1))
* Added jump to definition for shapes defined in dependency jar. ([#7](https://github.com/awslabs/smithy-language-server/pull/7))
* Maven configuration for smithy-build.json to make model dependencies available to Language Server. (([#32](https://github.com/awslabs/smithy-language-server/pull/32), [#34](https://github.com/awslabs/smithy-language-server/pull/34)
* Added Language Server extension to allow language client to run selector expression on a model. ([#36](https://github.com/awslabs/smithy-language-server/pull/36) 

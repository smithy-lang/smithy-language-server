/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */

package software.amazon.smithy.lsp.language;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import org.eclipse.lsp4j.Hover;
import org.eclipse.lsp4j.HoverParams;
import org.eclipse.lsp4j.MarkupContent;
import org.eclipse.lsp4j.Position;
import software.amazon.smithy.lsp.document.DocumentId;
import software.amazon.smithy.lsp.project.IdlFile;
import software.amazon.smithy.lsp.project.Project;
import software.amazon.smithy.lsp.syntax.NodeCursor;
import software.amazon.smithy.lsp.syntax.StatementView;
import software.amazon.smithy.lsp.syntax.Syntax;
import software.amazon.smithy.model.Model;
import software.amazon.smithy.model.node.Node;
import software.amazon.smithy.model.shapes.ListShape;
import software.amazon.smithy.model.shapes.MapShape;
import software.amazon.smithy.model.shapes.MemberShape;
import software.amazon.smithy.model.shapes.Shape;
import software.amazon.smithy.model.shapes.ShapeId;
import software.amazon.smithy.model.shapes.SmithyIdlModelSerializer;
import software.amazon.smithy.model.shapes.StructureShape;
import software.amazon.smithy.model.traits.DocumentationTrait;
import software.amazon.smithy.model.traits.ExternalDocumentationTrait;
import software.amazon.smithy.model.traits.synthetic.SyntheticShapeTrait;
import software.amazon.smithy.model.validation.ValidatedResult;

/**
 * Handles hover requests for the Smithy IDL.
 */
public final class HoverHandler {
    /**
     * Empty markdown hover content.
     */
    public static final Hover EMPTY = new Hover(new MarkupContent("markdown", ""));

    private static final Logger LOGGER = Logger.getLogger(HoverHandler.class.getName());

    private final Project project;
    private final IdlFile smithyFile;

    /**
     * @param project Project the hover is in
     * @param smithyFile Smithy file the hover is in
     */
    public HoverHandler(Project project, IdlFile smithyFile) {
        this.project = project;
        this.smithyFile = smithyFile;
    }

    /**
     * @param params The request params
     * @return The hover content
     */
    public Hover handle(HoverParams params) {
        Position position = params.getPosition();
        DocumentId id = smithyFile.document().copyDocumentId(position);
        if (id == null || id.idSlice().isEmpty()) {
            return EMPTY;
        }

        Syntax.IdlParseResult parseResult = smithyFile.getParse();
        int documentIndex = smithyFile.document().indexOfPosition(position);
        IdlPosition idlPosition = StatementView.createAt(parseResult, documentIndex)
                .map(IdlPosition::of)
                .orElse(null);

        return switch (idlPosition) {
            case IdlPosition.ControlKey ignored -> Builtins.CONTROL.getMember(id.copyIdValueForElidedMember())
                    .flatMap(HoverHandler::withBuiltinShapeDocs)
                    .orElse(EMPTY);

            case IdlPosition.MetadataKey ignored -> Builtins.METADATA.getMember(id.copyIdValue())
                    .flatMap(HoverHandler::withBuiltinShapeDocs)
                    .orElse(EMPTY);

            case IdlPosition.MetadataValue metadataValue -> takeShapeReference(
                            ShapeSearch.searchMetadataValue(metadataValue))
                    .flatMap(HoverHandler::withBuiltinShapeDocs)
                    .orElse(EMPTY);

            case IdlPosition.StatementKeyword ignored -> Builtins.SHAPE_MEMBER_TARGETS.getMember(id.copyIdValue())
                    .or(() -> Builtins.NON_SHAPE_KEYWORDS.getMember(id.copyIdValue()))
                    .flatMap(HoverHandler::withBuiltinShapeDocs)
                    .orElse(EMPTY);

            case IdlPosition.MemberName memberName -> getBuiltinMember(memberName)
                    .flatMap(HoverHandler::withBuiltinShapeDocs)
                    // Fall back to user model hover, since we didn't find a matching builtin shape with docs
                    .orElseGet(() -> modelSensitiveHover(id, memberName));

            case null -> EMPTY;

            default -> modelSensitiveHover(id, idlPosition);
        };
    }

    private static Optional<? extends Shape> takeShapeReference(NodeSearch.Result result) {
        return switch (result) {
            case NodeSearch.Result.TerminalShape terminalShape
                    when terminalShape.isIdRef() -> Optional.of(terminalShape.shape());

            case NodeSearch.Result.ObjectKey(NodeCursor.Key key, Shape containerShape, var ignored)
                    when !containerShape.isMapShape() -> containerShape.getMember(key.name());

            default -> Optional.empty();
        };
    }

    private static Optional<MemberShape> getBuiltinMember(IdlPosition.MemberName memberName) {
        var shapeDef = memberName.view().nearestShapeDefBefore();
        if (shapeDef == null) {
            return Optional.empty();
        }

        String shapeType = shapeDef.shapeType().stringValue();
        StructureShape shapeMembersDef = Builtins.getMembersForShapeType(shapeType);
        if (shapeMembersDef == null) {
            return Optional.empty();
        }

        return shapeMembersDef.getMember(memberName.name());
    }

    private Hover modelSensitiveHover(DocumentId id, IdlPosition idlPosition) {
        ValidatedResult<Model> validatedModel = project.modelResult();
        if (validatedModel.getResult().isEmpty()) {
            return EMPTY;
        }

        Model model = validatedModel.getResult().get();
        Optional<? extends Shape> matchingShape = switch (idlPosition) {
            // TODO: Handle resource ids and properties. This only works for mixins right now.
            case IdlPosition.ElidedMember elidedMember ->
                    ShapeSearch.findElidedMemberParent(elidedMember, id, model)
                            .flatMap(shape -> shape.getMember(id.copyIdValueForElidedMember()));

            default -> ShapeSearch.findShapeDefinition(idlPosition, id, model);
        };

        if (matchingShape.isEmpty()) {
            return EMPTY;
        }

        return withShape(matchingShape.get(), model);
    }

    private Hover withShape(Shape shape, Model model) {
        String serializedShape = switch (shape) {
            case MemberShape memberShape -> serializeMember(model, memberShape);
            default -> serializeShape(model, shape);
        };

        if (serializedShape == null) {
            return EMPTY;
        }

        String hoverContent = String.format("""
                ```smithy
                %s
                ```
                """, serializedShape);

        // TODO: Add docs to a separate section of the hover content
        // if (shapeToSerialize.hasTrait(DocumentationTrait.class)) {
        //     String docs = shapeToSerialize.expectTrait(DocumentationTrait.class).getValue();
        //     hoverContent.append("\n---\n").append(docs);
        // }

        return withMarkupContents(hoverContent);
    }

    // Note: This isn't used for user-defined shapes because we include docs
    // in the serialized hover content.
    static Optional<Hover> withBuiltinShapeDocs(Shape shape) {
        StringBuilder builder = new StringBuilder();

        var builtinShapeDocs = BuiltinShapeDocs.forShape(shape);

        if (!builtinShapeDocs.shapeDocs.isEmpty()) {
            builder.append(builtinShapeDocs.shapeDocs);

            if (!builtinShapeDocs.externalDocs.isEmpty()) {
                // Space out regular docs and external docs so they're easier to read.
                builder.append(System.lineSeparator()).append(System.lineSeparator());
            }
        }

        builtinShapeDocs.externalDocs
                .forEach((url, doc) -> builder.append(String.format("[%s](%s)%n", url, doc)));

        if (builder.isEmpty()) {
            return Optional.empty();
        }

        return Optional.of(new Hover(new MarkupContent("markdown", builder.toString())));
    }

    private record BuiltinShapeDocs(String shapeDocs, Map<String, String> externalDocs) {
        private static BuiltinShapeDocs forShape(Shape shape) {
            var shapeDocs = shape.getTrait(DocumentationTrait.class)
                    .map(DocumentationTrait::getValue)
                    .orElse("");

            Map<String, String> externalDocs = new HashMap<>();

            shape.getTrait(ExternalDocumentationTrait.class)
                    .map(ExternalDocumentationTrait::getUrls)
                    .ifPresent(externalDocs::putAll);

            // The builtins model defines some external docs on root shapes, which are meant to be
            // included in the hover content for all members so we can always provide a link to
            // Smithy's docs, even if the member itself doesn't have a specific link that would
            // make sense.
            shape.asMemberShape()
                    .map(MemberShape::getContainer)
                    .flatMap(Builtins.MODEL::getShape)
                    .flatMap(container -> container.getTrait(ExternalDocumentationTrait.class))
                    .map(ExternalDocumentationTrait::getUrls)
                    .ifPresent(externalDocs::putAll);

            return new BuiltinShapeDocs(shapeDocs, externalDocs);
        }
    }

    private static Hover withMarkupContents(String text) {
        return new Hover(new MarkupContent("markdown", text));
    }

    private static String serializeMember(Model model, MemberShape memberShape) {
        StringBuilder contents = new StringBuilder();
        contents.append("namespace")
                .append(" ")
                .append(memberShape.getId().getNamespace())
                .append(System.lineSeparator())
                .append(System.lineSeparator());

        memberShape.getTrait(DocumentationTrait.class)
                .map(DocumentationTrait::getValue)
                .ifPresent(docs -> addMemberDocs(contents, docs));

        for (var trait : memberShape.getAllTraits().values()) {
            if (trait.toShapeId().equals(DocumentationTrait.ID)) {
                continue;
            }

            contents.append("@")
                    .append(trait.toShapeId().getName())
                    .append("(")
                    .append(Node.printJson(trait.toNode()))
                    .append(")")
                    .append(System.lineSeparator());
        }

        contents.append(memberShape.getMemberName())
                .append(": ")
                .append(renderTarget(model, memberShape.getTarget()))
                .append(System.lineSeparator());
        return contents.toString();
    }

    // Synthetic shapes are created for inline collections, and should be rendered
    // using the inline syntax, the same as SmithyIdlModelSerializer does.
    private static String renderTarget(Model model, ShapeId target) {
        Shape synthetic = model.getShape(target)
                .filter(shape -> shape.hasTrait(SyntheticShapeTrait.ID))
                .orElse(null);
        return switch (synthetic) {
            case ListShape list -> "[" + renderTarget(model, list.getMember().getTarget()) + "]";
            case MapShape map -> "{" + renderTarget(model, map.getKey().getTarget())
                                 + ": " + renderTarget(model, map.getValue().getTarget()) + "}";
            case null, default -> target.getName();
        };
    }

    private static void addMemberDocs(StringBuilder builder, String docs) {
        builder.append("/// ")
                // Replace newline literals in the doc string with actual newlines, and /// so we can render
                // an IDL doc comment.
                .append(docs.replaceAll(
                                Matcher.quoteReplacement(System.lineSeparator()), System.lineSeparator() + "/// ")
                        .trim())
                .append(System.lineSeparator());

    }

    private static String serializeShape(Model model, Shape shape) {
        SmithyIdlModelSerializer serializer = SmithyIdlModelSerializer.builder()
                .metadataFilter(key -> false)
                .shapeFilter(s -> s.getId().equals(shape.getId()))
                // TODO: If we remove the documentation trait in the serializer,
                //  it also gets removed from members. This causes weird behavior if
                //  there are applied traits (such as through mixins), where you get
                //  an empty apply because the documentation trait was removed
                // .traitFilter(trait -> !trait.toShapeId().equals(DocumentationTrait.ID))
                .serializePrelude()
                .build();
        Map<Path, String> serialized;
        try {
            serialized = serializer.serialize(model);
        } catch (RuntimeException e) {
            // The serializer may fail on models that are invalid, for example
            // because a member targets a shape that doesn't exist yet.
            LOGGER.fine(() -> "Failed to serialize " + shape.getId() + " for hover: " + e);
            return null;
        }
        Path path = Paths.get(shape.getId().getNamespace() + ".smithy");
        if (!serialized.containsKey(path)) {
            return null;
        }

        String serializedShape = serialized.get(path)
                .replaceFirst("^\\$version: \"[^\"]*\"", "")
                .trim()
                .replaceAll(Matcher.quoteReplacement(
                        // Replace newline literals with actual newlines
                        System.lineSeparator() + System.lineSeparator()), System.lineSeparator());
        return serializedShape;
    }
}

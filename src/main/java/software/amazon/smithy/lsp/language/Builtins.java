/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */

package software.amazon.smithy.lsp.language;

import java.util.HashMap;
import java.util.Map;
import software.amazon.smithy.lsp.project.BuildFileType;
import software.amazon.smithy.model.Model;
import software.amazon.smithy.model.shapes.MemberShape;
import software.amazon.smithy.model.shapes.Shape;
import software.amazon.smithy.model.shapes.ShapeId;
import software.amazon.smithy.model.shapes.StructureShape;

/**
 * Provides access to a Smithy model used to model various builtin constructs
 * of the Smithy language, such as metadata validators.
 *
 * <p>As a modeling language, Smithy is, unsurprisingly, good at modeling stuff.
 * Instead of building a whole separate abstraction to provide completions and
 * hover information for stuff like metadata validators, the language server uses
 * a Smithy model for the structure and documentation. This means we can re-use the
 * same mechanisms of model/node-traversal we do for regular models.</p>
 *
 * <p>See the Smithy model for docs on the specific shapes.</p>
 */
final class Builtins {
    static final String NAMESPACE = "smithy.lang.server";

    static final Model MODEL = Model.assembler()
            .disableValidation()
            .addImport(Builtins.class.getResource("builtins.smithy"))
            .addImport(Builtins.class.getResource("control.smithy"))
            .addImport(Builtins.class.getResource("metadata.smithy"))
            .addImport(Builtins.class.getResource("members.smithy"))
            .addImport(Builtins.class.getResource("build.smithy"))
            .addImport(Builtins.class.getResource("keywords.smithy"))
            .assemble()
            .unwrap();

    static final Map<ShapeId, BuiltinShape> BUILTIN_SHAPES = builtinShapes();

    static final Shape CONTROL = MODEL.expectShape(id("BuiltinControl"));

    static final Shape METADATA = MODEL.expectShape(id("BuiltinMetadata"));

    static final Shape VALIDATORS = MODEL.expectShape(id("BuiltinValidators"));

    static final Shape SHAPE_MEMBER_TARGETS = MODEL.expectShape(id("ShapeMemberTargets"));

    static final Shape SMITHY_BUILD_JSON = MODEL.expectShape(id("SmithyBuildJson"));

    static final Shape SMITHY_PROJECT_JSON = MODEL.expectShape(id("SmithyProjectJson"));

    static final Shape NON_SHAPE_KEYWORDS = MODEL.expectShape(id("NonShapeKeywords"));

    static final Map<String, ShapeId> VALIDATOR_CONFIG_MAPPING = validatorConfigMapping();

    static final ShapeId SERVICE_RENAME_ID = id("Rename");

    private Builtins() {
    }

    private static Map<ShapeId, BuiltinShape> builtinShapes() {
        Map<ShapeId, BuiltinShape> builtinShapes = new HashMap<>();
        for (BuiltinShape builtinShape : BuiltinShape.values()) {
            builtinShapes.put(id(builtinShape.name()), builtinShape);
        }
        return builtinShapes;
    }

    private static Map<String, ShapeId> validatorConfigMapping() {
        Map<String, ShapeId> mapping = new HashMap<>();
        for (MemberShape memberShape : VALIDATORS.members()) {
            mapping.put(memberShape.getMemberName(), memberShape.getTarget());
        }
        return mapping;
    }

    /**
     * Shapes in the builtin model that require some custom processing by consumers.
     *
     * <p>Some values are special - they don't correspond to a specific shape type,
     * can't be represented by a Smithy model, or have some known constraints that
     * aren't as efficient to model. These values get their own dedicated shape in
     * the builtin model, corresponding to the names of this enum.</p>
     */
    enum BuiltinShape {
        SmithyIdlVersion,
        AnyNamespace,
        ValidatorName,
        AnyShape,
        AnyTrait,
        AnyMixin,
        AnyString,
        AnyError,
        AnyOperation,
        AnyResource,
        AnyMemberTarget
    }

    static Shape getMetadataValue(String metadataKey) {
        return METADATA.getMember(metadataKey)
                .map(memberShape -> MODEL.expectShape(memberShape.getTarget()))
                .orElse(null);
    }

    static StructureShape getMembersForShapeType(String shapeType) {
        return SHAPE_MEMBER_TARGETS.getMember(shapeType)
                .map(memberShape -> MODEL.expectShape(memberShape.getTarget(), StructureShape.class))
                .orElse(null);
    }

    static Shape getMemberTargetForShapeType(String shapeType, String memberName) {
        StructureShape memberTargets = getMembersForShapeType(shapeType);
        if (memberTargets == null) {
            return null;
        }

        return memberTargets.getMember(memberName)
                .map(memberShape -> MODEL.expectShape(memberShape.getTarget()))
                .orElse(null);
    }

    static Shape getBuildFileShape(BuildFileType type) {
        return switch (type) {
            case SMITHY_BUILD -> SMITHY_BUILD_JSON;
            case SMITHY_PROJECT -> SMITHY_PROJECT_JSON;
            default -> null;
        };
    }

    private static ShapeId id(String name) {
        return ShapeId.fromParts(NAMESPACE, name);
    }
}

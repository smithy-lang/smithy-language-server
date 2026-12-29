/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */

package software.amazon.smithy.lsp.project;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import software.amazon.smithy.model.node.ArrayNode;
import software.amazon.smithy.model.node.Node;
import software.amazon.smithy.model.node.ObjectNode;
import software.amazon.smithy.model.node.StringNode;

record SmithyProjectJson(
        List<String> sources,
        List<String> imports,
        List<ProjectDependency> dependencies,
        String outputDirectory
) {
    static SmithyProjectJson empty() {
        return new SmithyProjectJson(List.of(), List.of(), List.of(), null);
    }

    static SmithyProjectJson fromNode(Node node) {
        ObjectNode objectNode = node.expectObjectNode();

        List<String> sources = getStringValues(objectNode, "sources");

        List<String> imports = getStringValues(objectNode, "imports");

        List<ProjectDependency> dependencies = new ArrayList<>();
        Optional<ArrayNode> dependenciesNode = objectNode.getArrayMember("dependencies");
        if (dependenciesNode.isPresent()) {
            for (Node dependency : dependenciesNode.get().getElements()) {
                dependencies.add(ProjectDependency.fromNode(dependency));
            }
        }

        String outputDirectory = objectNode.getStringMemberOrDefault("outputDirectory", null);

        return new SmithyProjectJson(sources, imports, dependencies, outputDirectory);
    }

    private static List<String> getStringValues(ObjectNode objectNode, String memberName) {
        List<String> values = new ArrayList<>();
        Optional<ArrayNode> arrayNode = objectNode.getArrayMember(memberName);
        if (arrayNode.isPresent()) {
            for (StringNode stringNode : arrayNode.get().getElementsAs(StringNode.class)) {
                values.add(stringNode.getValue());
            }
        }
        return values;
    }

    /**
     * An arbitrary project dependency, used to specify non-maven projectDependencies
     * that exist locally.
     *
     * @param name The name of the dependency
     * @param path The path of the dependency
     */
    record ProjectDependency(String name, String path) {
        static ProjectDependency fromNode(Node node) {
            ObjectNode objectNode = node.expectObjectNode();
            String name = objectNode.expectStringMember("name").getValue();
            String path = objectNode.expectStringMember("path").getValue();
            return new ProjectDependency(name, path);
        }
    }
}

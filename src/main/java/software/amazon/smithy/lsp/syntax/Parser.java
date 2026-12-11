/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 * SPDX-License-Identifier: Apache-2.0
 */

package software.amazon.smithy.lsp.syntax;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import software.amazon.smithy.lsp.document.Document;
import software.amazon.smithy.utils.SimpleParser;

/**
 * Parser for {@link Syntax.Node} and {@link Syntax.Statement}. See
 * {@link Syntax} for more details on the design of the parser.
 *
 * <p>This parser can be used to parse a single {@link Syntax.Node} by itself,
 * or to parse a list of {@link Syntax.Statement} in a Smithy file.
 */
final class Parser extends SimpleParser {
    private static final Set<String> STATEMENT_KEYWORDS_AFTER_SHAPE = Stream.concat(
            Syntax.SHAPE_TYPE_KEYWORDS.stream(), Stream.of("apply")).collect(Collectors.toSet());

    final List<Syntax.Err> errors = new ArrayList<>();
    final List<Syntax.Statement> statements = new ArrayList<>();
    private final Document document;
    private final boolean isJson;

    // Positions of `}`s, or -1 if none. See shapeBlock()
    private int lastDedentedBrace = -1;
    private int braceClosingShape = -1;

    private Parser(Document document, boolean isJson) {
        super(document.borrowText());
        this.document = document;
        this.isJson = isJson;
    }

    static Parser forIdl(Document document) {
        return new Parser(document, false);
    }

    static Parser forJson(Document document) {
        return new Parser(document, true);
    }

    Syntax.Node parseNode() {
        ws();
        return switch (peek()) {
            case '{' -> obj();
            case '"' -> str();
            case '[' -> arr();
            case '-' -> num();
            default -> {
                if (isDigit()) {
                    yield num();
                } else if (isIdentStart()) {
                    yield ident();
                } else if (is('#') && !isJson) {
                    yield tagged();
                }

                int start = position();
                do {
                    skip();
                } while (!isWs() && !isNodeStructuralBreakpoint() && !eof() && is(','));
                int end = position();
                Syntax.Node.Err err = new Syntax.Node.Err("unexpected token " + document.copySpan(start, end));
                err.start = start;
                err.end = end;
                yield err;
            }
        };
    }

    void parseIdl() {
        try {
            ws();
            while (!eof()) {
                statement();
                ws();
            }
        } catch (Parser.Eof e) {
            // This is used to stop parsing when eof is encountered even if we're
            // within many layers of method calls.
            Syntax.Statement.Err err = new Syntax.Statement.Err(e.message);
            err.start = position();
            err.end = position();
            addError(err);
        }
    }

    void parseIdlBetween(int start, int end) {
        try {
            rewindTo(start);
            ws();
            while (!eof() && position() < end) {
                statement();
                ws();
            }
        } catch (Parser.Eof e) {
            Syntax.Statement.Err err = new Syntax.Statement.Err(e.message);
            err.start = position();
            err.end = position();
            addError(err);
        }
    }

    private void addStatement(Syntax.Statement statement) {
        statements.add(statement);
    }

    private void addError(Syntax.Err err) {
        errors.add(err);
    }

    private void setStart(Syntax.Item item) {
        if (eof()) {
            item.start = position() - 1;
        } else {
            item.start = position();
        }
    }

    private int positionForStart() {
        if (eof()) {
            return position() - 1;
        } else {
            return position();
        }
    }

    private void setEnd(Syntax.Item item) {
        item.end = position();
    }

    private void rewindTo(int pos) {
        int line = document.lineOfIndex(pos);
        int lineIndex = document.indexOfLine(line);
        this.rewind(pos, line + 1, pos - lineIndex + 1);
    }

    private int currentLine() {
        return line() - 1;
    }

    private Syntax.Node traitNode() {
        skip(); // '('
        ws();
        return switch (peek()) {
            case '{' -> obj();
            case '"' -> {
                int pos = position();
                Syntax.Node str = str();
                ws();
                if (is(':')) {
                    yield traitValueKvps(pos);
                } else {
                    yield str;
                }
            }
            case '[' -> arr();
            case '-' -> num();
            default -> {
                if (isDigit()) {
                    yield num();
                } else if (isIdentStart()) {
                    int pos = position();
                    Syntax.Node ident = nodeIdent();
                    ws();
                    if (is(':')) {
                        yield traitValueKvps(pos);
                    } else {
                        yield ident;
                    }
                } else if (is(')')) {
                    Syntax.Node.Kvps kvps = new Syntax.Node.Kvps();
                    setStart(kvps);
                    setEnd(kvps);
                    yield kvps;
                } else if (is('#')) {
                    // Can't be a key, so no need to check for kvps
                    yield tagged();
                }

                int start = position();
                do {
                    skip();
                } while (!isWs() && !isStructuralBreakpoint() && !eof());
                int end = position();
                Syntax.Node.Err err;
                if (eof()) {
                    err = new Syntax.Node.Err("unexpected eof");
                } else {
                    err = new Syntax.Node.Err("unexpected token " + document.copySpan(start, end));
                }
                err.start = start;
                err.end = end;
                yield err;
            }
        };
    }

    private Syntax.Node traitValueKvps(int from) {
        rewindTo(from);
        Syntax.Node.Kvps kvps = new Syntax.Node.Kvps();
        setStart(kvps);
        while (!eof()) {
            if (is(')')) {
                setEnd(kvps);
                return kvps;
            }

            Syntax.Node.Err kvpErr = kvp(kvps, ')');
            if (kvpErr != null) {
                addError(kvpErr);
            }

            ws();
        }
        kvps.end = position() - 1;
        return kvps;
    }

    private Syntax.Node nodeIdent() {
        int start = position();
        // assume there's _something_ here
        do {
            skip();
        } while (!isWs() && !isStructuralBreakpoint() && !eof());
        int end = position();
        return new Syntax.Ident(currentLine(), start, end, document.copySpan(start, end));
    }

    private Syntax.Node.Obj obj() {
        Syntax.Node.Obj obj = new Syntax.Node.Obj();
        setStart(obj);
        skip();
        ws();
        while (!eof()) {
            if (is('}')) {
                skip();
                setEnd(obj);
                obj.kvps.start = obj.start;
                obj.kvps.end = obj.end;
                return obj;
            }

            if (isJson && is(',')) {
                Syntax.Node.Err err = new Syntax.Node.Err("expected key");
                setStart(err);
                skip();
                setEnd(err);
                ws();
                continue;
            }

            Syntax.Err kvpErr = kvp(obj.kvps, '}');
            if (kvpErr != null) {
                addError(kvpErr);
            }

            ws();
            if (isJson && is(',')) {
                skip();
                ws();
            }
        }
        Syntax.Node.Err err = new Syntax.Node.Err("missing }");
        setStart(err);
        setEnd(err);
        addError(err);

        setEnd(obj);
        return obj;
    }

    private Syntax.Node.Err kvp(Syntax.Node.Kvps kvps, char close) {
        int start = positionForStart();
        Syntax.Node keyValue = parseNode();
        Syntax.Node.Err err = null;
        Syntax.Node.Str key = null;
        switch (keyValue) {
            case Syntax.Node.Str s -> {
                key = s;
            }
            case Syntax.Node.Err e -> {
                err = e;
            }
            default -> {
                err = nodeErr(keyValue, "unexpected " + keyValue.type());
            }
        }

        ws();

        Syntax.Node.Kvp kvp = null;
        if (key != null) {
            kvp = new Syntax.Node.Kvp(key);
            kvp.start = start;
            kvps.add(kvp);
        }

        if (is(':')) {
            if (kvp != null) {
                kvp.colonPos = position();
            }
            skip();
            ws();
        } else if (eof()) {
            return nodeErr("unexpected eof");
        } else {
            if (err != null) {
                addError(err);
            }

            err = nodeErr("expected :");
        }

        if (is(close)) {
            if (err != null) {
                addError(err);
            }
            if (kvp != null) {
                setEnd(kvp);
            }
            return nodeErr("expected value");
        }

        if (is(',')) {
            skip();
            if (kvp != null) {
                setEnd(kvp);
            }
            if (err != null) {
                addError(err);
            }

            return nodeErr("expected value");
        }

        Syntax.Node value = parseNode();
        if (value instanceof Syntax.Node.Err e) {
            if (err != null) {
                addError(err);
            }
            err = e;
        } else if (err == null) {
            kvp.value = value;
            kvp.end = value.end;
            if (is(',')) {
                skip();
            }
            return null;
        }

        return err;
    }

    private Syntax.Node.Arr arr() {
        Syntax.Node.Arr arr = new Syntax.Node.Arr();
        setStart(arr);
        skip();
        ws();
        while (!eof()) {
            if (is(']')) {
                skip();
                setEnd(arr);
                return arr;
            }

            Syntax.Node elem = parseNode();
            if (elem instanceof Syntax.Node.Err e) {
                addError(e);
            } else {
                arr.elements.add(elem);
            }
            ws();
            if (is(',')) {
                skip();
            }
            ws();
        }

        Syntax.Node.Err err = nodeErr("missing ]");
        addError(err);

        setEnd(arr);
        return arr;
    }

    private Syntax.Node str() {
        int start = position();
        skip(); // '"'
        if (is('"')) {
            skip();

            if (is('"')) {
                skip();

                // text block
                int end = document.nextIndexOf("\"\"\"", position());
                if (end == -1) {
                    rewindTo(document.length() - 1);
                    Syntax.Node.Err err = new Syntax.Node.Err("unclosed text block");
                    err.start = start;
                    err.end = document.length();
                    return err;
                }

                rewindTo(end + 3);
                int strEnd = position();
                return new Syntax.Node.Str(currentLine(), start, strEnd, document.copySpan(start + 3, strEnd - 3));
            }

            // Empty string
            int strEnd = position();
            return new Syntax.Node.Str(currentLine(), start, strEnd, "");
        }

        int last = '"';

        // Potential micro-optimization - only loop while position < line end
        while (!isNl() && !eof()) {
            if (is('"') && last != '\\') {
                skip(); // '"'
                int strEnd = position();
                return new Syntax.Node.Str(currentLine(), start, strEnd, document.copySpan(start + 1, strEnd - 1));
            }
            last = peek();
            skip();
        }

        Syntax.Node.Err err = new Syntax.Node.Err("unclosed string literal");
        err.start = start;
        setEnd(err);
        return err;
    }

    // IDL 2.1 tagged string literal, i.e. `#` identifier, optional spaces, then a
    // raw string or text block. Any tag name is accepted, leaving validation of
    // the tag and its content to smithy-model.
    private Syntax.Node tagged() {
        int start = position();
        skip(); // '#'
        int tagStart = position();
        if (isIdentStart()) {
            do {
                skip();
            } while (Character.isLetterOrDigit(peek()) || is('_'));
        }
        int tagEnd = position();

        if (tagStart < tagEnd) {
            sp();
            if (is('"')) {
                Syntax.Ident tag = new Syntax.Ident(currentLine(), tagStart, tagEnd,
                        document.copySpan(tagStart, tagEnd));
                Syntax.Node value = rawStr();
                if (value instanceof Syntax.Node.Str str) {
                    value = new Syntax.Node.Tagged(tag, str);
                    value.end = str.end;
                }
                value.start = start;
                return value;
            }
        }

        // Not a tagged literal, so make an error out of the rest of the token,
        // and any string that follows it without a comma in between, so it
        // isn't parsed as something else.
        while (!isWs() && !isStructuralBreakpoint() && !isNodeStructuralBreakpoint() && !is('"') && !eof()) {
            skip();
        }
        int mark = position();
        while (isWs() && !is(',')) {
            skip();
        }
        if (is('"')) {
            rawStr();
        } else {
            rewindTo(mark);
        }
        Syntax.Node.Err err = new Syntax.Node.Err("expected tagged string literal");
        err.start = start;
        setEnd(err);
        return err;
    }

    // Raw strings and text blocks are like regular ones, but there are no
    // escapes, other than a `\` preventing the next character from closing
    // the string. Like str(), and unlike the grammar, a raw string ends at a
    // newline, so an unclosed string being typed doesn't consume the members
    // that follow it.
    private Syntax.Node rawStr() {
        int start = position();
        skip(); // '"'
        boolean isTextBlock = is('"') && peek(1) == '"';
        if (isTextBlock) {
            skip();
            skip();
        }

        while (!eof() && (isTextBlock || !isNl())) {
            if (is('\\')) {
                skip();
                if (!eof() && (isTextBlock || !isNl())) {
                    skip();
                }
            } else if (is('"') && (!isTextBlock || (peek(1) == '"' && peek(2) == '"'))) {
                int delimiter = isTextBlock ? 3 : 1;
                for (int i = 0; i < delimiter; i++) {
                    skip();
                }
                int end = position();
                return new Syntax.Node.Str(currentLine(), start, end,
                        document.copySpan(start + delimiter, end - delimiter));
            } else {
                skip();
            }
        }

        Syntax.Node.Err err = new Syntax.Node.Err(isTextBlock ? "unclosed text block" : "unclosed string literal");
        err.start = start;
        setEnd(err);
        return err;
    }

    private Syntax.Node num() {
        int start = position();
        while (!isWs() && !isNodeStructuralBreakpoint() && !eof()) {
            skip();
        }

        String token = document.copySpan(start, position());
        if (token == null) {
            throw new RuntimeException("unhandled eof in node num");
        }

        Syntax.Node value;
        try {
            BigDecimal numValue = new BigDecimal(token);
            value = new Syntax.Node.Num(numValue);
        } catch (NumberFormatException e) {
            value = new Syntax.Node.Err(String.format("%s is not a valid number", token));
        }
        value.start = start;
        setEnd(value);
        return value;
    }

    private boolean isNodeStructuralBreakpoint() {
        return switch (peek()) {
            case '{', '[', '}', ']', ',', ':', ')' -> true;
            default -> false;
        };
    }

    private Syntax.Node.Err nodeErr(Syntax.Node from, String message) {
        Syntax.Node.Err err = new Syntax.Node.Err(message);
        err.start = from.start;
        err.end = from.end;
        return err;
    }

    private Syntax.Node.Err nodeErr(String message) {
        Syntax.Node.Err err = new Syntax.Node.Err(message);
        setStart(err);
        setEnd(err);
        return err;
    }

    private void skipUntilStatementStart() {
        while (!is('@') && !is('$') && !isIdentStart() && !eof()) {
            skip();
        }
    }

    private void skipUntilIdentifierOrBreakpoint() {
        while (!isIdentStart() && !isStructuralBreakpoint() && !eof()) {
            skip();
        }
    }

    private void statement() {
        if (is('@')) {
            traitApplication(null);
        } else if (is('$')) {
            control();
        } else {
            // Shape, apply
            int start = position();
            Syntax.Ident ident = ident();
            if (ident.isEmpty()) {
                if (!isWs()) {
                    // TODO: Capture all this in an error
                    skipUntilStatementStart();
                }
                return;
            }

            sp();
            Syntax.Ident name = ident();
            if (name.isEmpty()) {
                Syntax.Statement.Incomplete incomplete = new Syntax.Statement.Incomplete(ident);
                incomplete.start = start;
                incomplete.end = position();
                addStatement(incomplete);

                if (!isWs()) {
                    skip();
                }
                return;
            }

            String identCopy = ident.stringValue();

            switch (identCopy) {
                case "apply" -> {
                    apply(start, name);
                    return;
                }
                case "metadata" -> {
                    metadata(start, name);
                    return;
                }
                case "use" -> {
                    use(start, name);
                    return;
                }
                case "namespace" -> {
                    namespace(start, name);
                    return;
                }
                default -> {
                }
            }

            Syntax.Statement.ShapeDef shapeDef = new Syntax.Statement.ShapeDef(ident, name);
            shapeDef.start = start;
            setEnd(shapeDef);
            addStatement(shapeDef);

            sp();
            optionalForResourceAndMixins();
            ws();

            switch (identCopy) {
                case "enum", "intEnum" -> {
                    var block = startBlock(null);

                    ws();
                    while (!is('}') && !eof()) {
                        enumMember(block);
                        ws();
                    }

                    endBlock(block);
                }
                case "structure", "list", "set", "map", "union" -> shapeBlock(() -> memberBlock(null));
                case "resource", "service" -> {
                    var block = startBlock(null);

                    ws();
                    while (!is('}') && !eof()) {
                        nodeMember(block);
                        ws();
                    }

                    endBlock(block);
                }
                case "operation" -> shapeBlock(() -> {
                    var block = startBlock(null);
                    // This is different from the other member parsing because it needs more fine-grained loop/branch
                    // control to deal with inline structures
                    operationMembers(block);
                    endBlock(block);
                });
                default -> {
                }
            }
        }
    }

    /*
     * Parses the block of a shape that may have inline map member targets.
     *
     * A `}` on a later line than its map's member can close the map, or, if
     * the map is incomplete, like while typing `m: {String: Foo`, the shape.
     * The grammar says the map, so the block is parsed that way first. If a
     * `}` indented less than its member's line was taken that way, and then
     * the shape ends up unclosed, at eof or another statement, the last such
     * `}` was more likely meant to close the shape. So the block is parsed
     * again with that `}` closing the shape, and its map left unclosed. Maps
     * before it are still parsed per the grammar. Valid syntax always
     * closes, so it is never parsed again. A shape that is only missing its
     * own `}`, like while typing a member after such a map, is misread this
     * way, but without that `}` either reading is a guess.
     */
    private void shapeBlock(Runnable parseBlock) {
        int start = position();
        int statementCount = statements.size();
        int errorCount = errors.size();
        lastDedentedBrace = -1;
        try {
            parseBlock.run();
            return;
        } catch (Eof | UnclosedShape e) {
            if (lastDedentedBrace < 0) {
                throw e;
            }
        }

        rewindTo(start);
        statements.subList(statementCount, statements.size()).clear();
        errors.subList(errorCount, errors.size()).clear();
        braceClosingShape = lastDedentedBrace;
        try {
            parseBlock.run();
        } finally {
            braceClosingShape = -1;
        }
    }

    private void memberBlock(Syntax.Statement.Block parent) {
        var block = startBlock(parent);
        ws();
        while (!is('}') && !eof()) {
            throwIfUnclosedShape();
            member(block);
            ws();
        }
        endBlock(block);
    }

    // When the shape is parsed per the grammar after taking a dedented `}`,
    // a statement where a member is expected means the shape is unclosed.
    private void throwIfUnclosedShape() {
        if (lastDedentedBrace >= 0 && braceClosingShape < 0 && isShapeStatementStart()) {
            throw new UnclosedShape();
        }
    }

    // Whether the next tokens are a shape type or `apply`, followed by spaces
    // and a name, which can't be a member. Only shape and apply statements,
    // optionally preceded by traits and doc comments, can follow a shape, and
    // each is checked once it is reached.
    private boolean isShapeStatementStart() {
        int keywordEnd = 0;
        while (Character.isLetter(peek(keywordEnd))) {
            keywordEnd++;
        }
        int nameStart = keywordEnd;
        while (peek(nameStart) == ' ' || peek(nameStart) == '\t') {
            nameStart++;
        }
        char nameChar = peek(nameStart);
        return nameStart > keywordEnd
               && (Character.isLetter(nameChar) || nameChar == '_')
               && STATEMENT_KEYWORDS_AFTER_SHAPE.contains(document.copySpan(position(), position() + keywordEnd));
    }

    private Syntax.Statement.Block startBlock(Syntax.Statement.Block parent) {
        Syntax.Statement.Block block = new Syntax.Statement.Block(parent, statements.size());
        setStart(block);
        addStatement(block);
        if (is('{')) {
            skip();
        } else {
            addErr(position(), position(), "expected {");
            recoverToMemberStart();
        }
        return block;
    }

    private void endBlock(Syntax.Statement.Block block) {
        block.lastStatementIndex = statements.size() - 1;
        throwIfEofAndFinish("expected }", block); // This will stop execution
        skip(); // '}'
        setEnd(block);
    }

    private void operationMembers(Syntax.Statement.Block parent) {
        ws();
        while (!is('}') && !eof()) {
            throwIfUnclosedShape();
            int opMemberStart = position();
            Syntax.Ident memberName = ident();

            int colonPos = -1;
            sp();
            if (is(':')) {
                colonPos = position();
                skip(); // ':'
            } else {
                addErr(position(), position(), "expected :");
                if (isWs()) {
                    var memberDef = new Syntax.Statement.MemberDef(parent, memberName);
                    memberDef.start = opMemberStart;
                    setEnd(memberDef);
                    addStatement(memberDef);
                    ws();
                    continue;
                }
            }

            if (is('=')) {
                skip(); // '='
                inlineMember(parent, opMemberStart, memberName);
                ws();
                continue;
            }

            ws();

            var nodeMemberDef = new Syntax.Statement.NodeMemberDef(parent, memberName);
            nodeMemberDef.start = opMemberStart;
            nodeMemberDef.colonPos = colonPos;
            nodeMemberDef.value = parseNode();
            setEnd(nodeMemberDef);
            addStatement(nodeMemberDef);

            ws();
        }
    }

    private void control() {
        int start = position();
        skip(); // '$'
        Syntax.Ident ident = ident();
        Syntax.Statement.Control control = new Syntax.Statement.Control(ident);
        control.start = start;
        addStatement(control);
        sp();

        if (!is(':')) {
            addErr(position(), position(), "expected :");
            if (isWs()) {
                setEnd(control);
                return;
            }
        } else {
            skip();
        }

        control.value = parseNode();
        setEnd(control);
    }

    private void apply(int start, Syntax.Ident name) {
        Syntax.Statement.Apply apply = new Syntax.Statement.Apply(name);
        apply.start = start;
        setEnd(apply);
        addStatement(apply);

        sp();
        if (is('@')) {
            traitApplication(null);
        } else if (is('{')) {
            var block = startBlock(null);

            ws();
            while (!is('}') && !eof()) {
                if (!is('@')) {
                    addErr(position(), position(), "expected trait");
                    return;
                }
                traitApplication(block);
                ws();
            }

            endBlock(block);
        } else {
            addErr(position(), position(), "expected trait or block");
        }
    }

    private void metadata(int start, Syntax.Ident name) {
        Syntax.Statement.Metadata metadata = new Syntax.Statement.Metadata(name);
        metadata.start = start;
        addStatement(metadata);

        sp();
        if (!is('=')) {
            addErr(position(), position(), "expected =");
            if (isWs()) {
                setEnd(metadata);
                return;
            }
        } else {
            skip();
        }
        metadata.value = parseNode();
        setEnd(metadata);
    }

    private void use(int start, Syntax.Ident name) {
        Syntax.Statement.Use use = new Syntax.Statement.Use(name);
        use.start = start;
        setEnd(use);
        addStatement(use);
    }

    private void namespace(int start, Syntax.Ident name) {
        Syntax.Statement.Namespace namespace = new Syntax.Statement.Namespace(name);
        namespace.start = start;
        setEnd(namespace);
        addStatement(namespace);
    }

    private void optionalForResourceAndMixins() {
        int maybeStart = position();
        Syntax.Ident maybe = optIdent();

        if (maybe.stringValue().equals("for")) {
            sp();
            Syntax.Ident resource = ident();
            Syntax.Statement.ForResource forResource = new Syntax.Statement.ForResource(resource);
            forResource.start = maybeStart;
            addStatement(forResource);
            ws();
            setEnd(forResource);
            maybeStart = position();
            maybe = optIdent();
        }

        if (maybe.stringValue().equals("with")) {
            sp();
            Syntax.Statement.Mixins mixins = new Syntax.Statement.Mixins();
            mixins.start = maybeStart;

            if (!is('[')) {
                addErr(position(), position(), "expected [");
            } else {
                skip();
            }

            ws();
            while (!isStructuralBreakpoint() && !eof()) {
                if (!isIdentStart()) {
                    var errStart = position();
                    skipUntilIdentifierOrBreakpoint();
                    var errEnd = position();
                    addErr(errStart, errEnd, "expected identifier");
                    continue;
                }

                mixins.mixins.add(ident());
                ws();
            }

            if (is(']')) {
                skip(); // ']'
            } else {
                // We either have another structural breakpoint, or eof
                addErr(position(), position(), "expected ]");
            }

            setEnd(mixins);
            addStatement(mixins);
        }
    }

    private void member(Syntax.Statement.Block parent) {
        if (is('@')) {
            traitApplication(parent);
        } else if (is('$')) {
            elidedMember(parent, positionForStart());
        } else if (isIdentStart()) {
            namedMember(parent, positionForStart());
        } else if (isDigit()) {
            indexedMember(parent);
        } else {
            addErr(position(), position(),
                    "unexpected token " + peekSingleCharForMessage() + " expected trait or member");
            recoverToMemberStart();
        }
    }

    // IDL 2.1 member index shorthand, i.e. `1. foo: String`. The member's
    // statement starts at the index. Validating the index value is left to
    // smithy-model.
    private void indexedMember(Syntax.Statement.Block parent) {
        int start = position();
        while (isDigit()) {
            skip();
        }

        if (is('.') && (peek(1) == ' ' || peek(1) == '\t')) {
            skip(); // '.'
            sp();
            if (is('$')) {
                elidedMember(parent, start);
                return;
            } else if (isIdentStart()) {
                namedMember(parent, start);
                return;
            }
        }

        addErr(start, position(), "invalid member index");
        recoverToMemberStart();
    }

    private void namedMember(Syntax.Statement.Block parent, int start) {
        int indent = lineIndent(start);
        Syntax.Ident name = ident();
        Syntax.Statement.MemberDef memberDef = new Syntax.Statement.MemberDef(parent, name);
        memberDef.start = start;
        addStatement(memberDef);

        sp();
        if (is(':')) {
            memberDef.colonPos = position();
            skip();
        } else {
            addErr(position(), position(), "expected :");
            if (isWs() || is('}')) {
                setEnd(memberDef);
                return;
            }
        }
        ws();

        memberDef.target = memberTarget(indent);
        setEnd(memberDef);
        ws();

        if (is('=')) {
            skip();
            memberDef.value = parseNode();
            ws();
        }
    }

    // The column of the first non-whitespace character on the line of `pos`
    private int lineIndent(int pos) {
        CharSequence text = document.borrowText();
        int lineStart = document.indexOfLine(document.lineOfIndex(pos));
        int i = lineStart;
        while (i < pos && (text.charAt(i) == ' ' || text.charAt(i) == '\t')) {
            i++;
        }
        return i - lineStart;
    }

    /*
     * Member targets are a shape id, or an IDL 2.1 inline collection, like
     * `[Foo]` or `{String: [Foo]}`, which may span multiple lines. Nesting
     * depth is left to smithy-model to validate.
     *
     * Incomplete collections are common while typing, and the text after
     * them is usually the next member, or the end of the shape. So recovery
     * stays within the collection's own line where it can, and avoids
     * claiming the next member or the shape's closing brace:
     * - An identifier on a later line that is followed by `:` where the
     *   collection expects `]` or `}` is the next member.
     * - A map key on a later line, followed by `:`, may be either the next
     *   member or a map entry. It is the next member if the map isn't closed,
     *   and the key is indented no more than the member's line.
     * - If an expected delimiter is missing, but the collection's closer is
     *   later on the same line, everything up to and including it is skipped.
     *   Otherwise, the collection ends where the last piece ended.
     * - A `}` on a later line that is indented less than the member's line
     *   closes the enclosing shape, not an inline map, if the shape would
     *   otherwise be left unclosed. See shapeBlock().
     *
     * None of these apply to valid syntax.
     *
     * `indent` is the column of the first non-whitespace character on the
     * member's line.
     */
    private Syntax.TargetExpr memberTarget(int indent) {
        return switch (peek()) {
            case '[' -> inlineList(indent);
            case '{' -> inlineMap(indent);
            default -> ident();
        };
    }

    private Syntax.InlineList inlineList(int indent) {
        Syntax.InlineList list = new Syntax.InlineList();
        setStart(list);
        skip(); // '['
        list.element = targetPiece(indent, ']');
        list.closerPos = closeTarget(list, indent, ']');
        return list;
    }

    private Syntax.InlineMap inlineMap(int indent) {
        Syntax.InlineMap map = new Syntax.InlineMap();
        setStart(map);
        skip(); // '{'
        int afterOpen = position();
        int errorCount = errors.size();
        int lastDedentedBraceBefore = lastDedentedBrace;

        map.key = targetPiece(indent, ':');
        if (!skipDelimiter(':', indent)) {
            map.closerPos = missingDelimiter(map, indent, ':', '}');
            return map;
        }
        map.value = targetPiece(indent, '}');
        map.closerPos = closeTarget(map, indent, '}');
        if (map.closerPos >= 0 || !mayBeNextMember(map.key, afterOpen, indent)) {
            return map;
        }

        // The key is the next member, so leave it for the enclosing block
        errors.subList(errorCount, errors.size()).clear();
        lastDedentedBrace = lastDedentedBraceBefore;
        rewindTo(afterOpen);
        map.key = Syntax.Ident.EMPTY;
        map.value = Syntax.Ident.EMPTY;
        addErr(afterOpen, afterOpen, "expected member target");
        map.closerPos = missingDelimiter(map, indent, ':', '}');
        return map;
    }

    // Whether `piece` starts a later line than `pos`, indented no more than
    // the member's line, so it could be the name of the next member.
    private boolean mayBeNextMember(Syntax.TargetExpr piece, int pos, int indent) {
        return piece instanceof Syntax.Ident ident
               && !ident.isEmpty()
               && document.lineOfIndex(ident.start) > document.lineOfIndex(pos)
               && lineIndent(ident.start) <= indent;
    }

    private Syntax.TargetExpr targetPiece(int indent, char next) {
        int mark = position();
        int markLine = currentLine();
        ws();
        if (is('[') || is('{') || isIdentStart()) {
            boolean onLaterLine = currentLine() > markLine;
            Syntax.TargetExpr piece = memberTarget(indent);
            int pieceEnd = position();
            ws();
            // Like `b: String` after `a: [` was typed above it
            boolean isNextMember = onLaterLine && piece instanceof Syntax.Ident && next != ':' && is(':');
            if (!isNextMember) {
                rewindTo(pieceEnd);
                return piece;
            }
        }

        addErr(mark, mark, "expected member target");
        rewindTo(mark);
        return Syntax.Ident.EMPTY;
    }

    // Returns the position of the closer, or -1 if it is missing
    private int closeTarget(Syntax.Item target, int indent, char closer) {
        if (skipDelimiter(closer, indent)) {
            setEnd(target);
            return target.end - 1;
        }
        return missingDelimiter(target, indent, closer, closer);
    }

    // Skips whitespace followed by `delimiter`, or nothing if `delimiter`
    // isn't next, or is the `}` that closes the enclosing shape.
    private boolean skipDelimiter(char delimiter, int indent) {
        int mark = position();
        int markLine = currentLine();
        ws();
        if (is(delimiter) && position() != braceClosingShape) {
            if (delimiter == '}' && currentLine() > markLine && column() - 1 < indent) {
                lastDedentedBrace = position();
            }
            skip();
            return true;
        }
        rewindTo(mark);
        return false;
    }

    // Reports a missing delimiter, and ends `target` past its closer, if that
    // can be found, or the spaces following the last piece. The spaces are
    // included so a position after `[ ` is still within the target. Returns
    // the position of the closer, or -1 if it wasn't found.
    private int missingDelimiter(Syntax.Item target, int indent, char expected, char closer) {
        addErr(position(), position(), "expected " + expected);
        boolean closed = skipPastCloserOnLine(closer)
                         || (expected != closer && skipDelimiter(closer, indent));
        if (!closed) {
            sp();
        }
        setEnd(target);
        return closed ? target.end - 1 : -1;
    }

    private boolean skipPastCloserOnLine(char closer) {
        int start = position();
        int depth = 0;
        while (!isNl() && !eof() && !is('/')) {
            char c = peek();
            skip();
            if (c == '[' || c == '{') {
                depth++;
            } else if (c == ']' || c == '}') {
                if (depth == 0) {
                    if (c == closer) {
                        return true;
                    }
                    break;
                }
                depth--;
            }
        }
        rewindTo(start);
        return false;
    }

    private void enumMember(Syntax.Statement.Block parent) {
        if (is('@')) {
            traitApplication(parent);
        } else if (isIdentStart()) {
            int start = positionForStart();
            Syntax.Ident name = ident();
            var enumMemberDef = new Syntax.Statement.EnumMemberDef(parent, name);
            enumMemberDef.start = start;
            setEnd(enumMemberDef); // Set the enumMember end right after ident processed for simple enum member.
            addStatement(enumMemberDef);

            ws();
            if (is('=')) {
                skip(); // '='
                ws();
                enumMemberDef.value = parseNode();
                setEnd(enumMemberDef); // Override the previous enumMember end if assignment exists.
            }
        } else {
            addErr(position(), position(),
                    "unexpected token " + peekSingleCharForMessage() + " expected trait or member");
            recoverToMemberStart();
        }
    }

    private void elidedMember(Syntax.Statement.Block parent, int start) {
        skip(); // '$'
        Syntax.Ident name = ident();
        var elidedMemberDef = new Syntax.Statement.ElidedMemberDef(parent, name);
        elidedMemberDef.start = start;
        setEnd(elidedMemberDef);
        addStatement(elidedMemberDef);
        ws();

        if (is('=')) {
            skip();
            elidedMemberDef.value = parseNode();
            ws();
        }
    }

    private void inlineMember(Syntax.Statement.Block parent, int start, Syntax.Ident name) {
        var inlineMemberDef = new Syntax.Statement.InlineMemberDef(parent, name);
        inlineMemberDef.start = start;
        setEnd(inlineMemberDef);
        addStatement(inlineMemberDef);

        ws();
        while (is('@')) {
            traitApplication(parent);
            ws();
        }
        throwIfEof("expected {");

        optionalForResourceAndMixins();
        ws();
        memberBlock(parent);
    }

    private void nodeMember(Syntax.Statement.Block parent) {
        int start = positionForStart();
        Syntax.Ident name = ident();
        var nodeMemberDef = new Syntax.Statement.NodeMemberDef(parent, name);
        nodeMemberDef.start = start;

        sp();
        if (is(':')) {
            nodeMemberDef.colonPos = position();
            skip(); // ':'
        } else {
            addErr(position(), position(), "expected :");
            if (isWs() || is('}')) {
                setEnd(nodeMemberDef);
                addStatement(nodeMemberDef);
                return;
            }
        }

        ws();
        if (is('}')) {
            addErr(nodeMemberDef.colonPos, nodeMemberDef.colonPos, "expected node");
        } else {
            nodeMemberDef.value = parseNode();
        }
        setEnd(nodeMemberDef);
        addStatement(nodeMemberDef);
    }

    private void traitApplication(Syntax.Statement.Block parent) {
        int startPos = position();
        skip(); // '@'
        Syntax.Ident id = ident();
        var application = new Syntax.Statement.TraitApplication(parent, id);
        application.start = startPos;
        addStatement(application);

        if (is('(')) {
            int start = position();
            application.value = traitNode();
            application.value.start = start;
            ws();
            if (is(')')) {
                setEnd(application.value);
                skip(); // ')'
            }
            // Otherwise, traitNode() probably ate it.
        }
        setEnd(application);
    }

    private Syntax.Ident optIdent() {
        if (!isIdentStart()) {
            return Syntax.Ident.EMPTY;
        }
        return ident();
    }

    private Syntax.Ident ident() {
        int start = position();
        if (!isIdentStart()) {
            addErr(start, start, "expected identifier");
            return Syntax.Ident.EMPTY;
        }

        do {
            skip();
        } while (isIdentChar());

        int end = position();

        if (start == end) {
            addErr(start, end, "expected identifier");
            return Syntax.Ident.EMPTY;
        }
        return new Syntax.Ident(currentLine(), start, end, document.copySpan(start, end));
    }

    private void addErr(int start, int end, String message) {
        Syntax.Statement.Err err = new Syntax.Statement.Err(message);
        err.start = start;
        err.end = end;
        addError(err);
    }

    private void recoverToMemberStart() {
        ws();
        // Stopping at '}' or eof leaves the end of the enclosing block to the caller
        while (!isIdentStart() && !is('@') && !is('$') && !is('}') && !eof()) {
            skip();
            ws();
        }
    }

    private boolean isStructuralBreakpoint() {
        return switch (peek()) {
            case '{', '[', '(', '}', ']', ')', ':', '=', '@' -> true;
            default -> false;
        };
    }

    private boolean isIdentStart() {
        char peeked = peek();
        return Character.isLetter(peeked) || peeked == '_';
    }

    private boolean isIdentChar() {
        char peeked = peek();
        return Character.isLetterOrDigit(peeked) || peeked == '_' || peeked == '$' || peeked == '.' || peeked == '#';
    }

    private boolean isDigit() {
        return Character.isDigit(peek());
    }

    private boolean isNl() {
        return switch (peek()) {
            case '\n', '\r' -> true;
            default -> false;
        };
    }

    private boolean isWs() {
        return switch (peek()) {
            case '\n', '\r', ' ', '\t' -> true;
            case ',' -> !isJson;
            default -> false;
        };
    }

    private boolean is(char c) {
        return peek() == c;
    }

    private void throwIfEof(String message) {
        if (eof()) {
            throw new Eof(message);
        }
    }

    private void throwIfEofAndFinish(String message, Syntax.Item item) {
        if (eof()) {
            setEnd(item);
            throw new Eof(message);
        }
    }

    /**
     * Used to halt parsing when we reach the end of the file,
     * without having to bubble up multiple layers.
     */
    private static final class Eof extends RuntimeException {
        final String message;

        Eof(String message) {
            this.message = message;
        }
    }

    /**
     * Used to stop parsing a shape's block per the grammar when it ends up
     * unclosed, so it can be parsed again. See {@link #shapeBlock}.
     */
    private static final class UnclosedShape extends RuntimeException {
        UnclosedShape() {
            super(null, null, false, false);
        }
    }

    @Override
    public void ws() {
        while (this.isWs() || is('/')) {
            if (is('/')) {
                while (!isNl() && !eof()) {
                    this.skip();
                }
            } else {
                this.skip();
            }
        }
    }
}

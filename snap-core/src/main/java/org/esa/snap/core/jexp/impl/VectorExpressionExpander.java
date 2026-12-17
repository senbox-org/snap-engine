package org.esa.snap.core.jexp.impl;

import org.esa.snap.core.jexp.Namespace;
import org.esa.snap.core.jexp.ParseException;
import org.esa.snap.core.jexp.Symbol;
import org.esa.snap.core.jexp.VectorSymbol;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;


/**
 * Expands vector literals and registered vector symbols into scalar expressions.
 */
final class VectorExpressionExpander {


    private final String source;
    private final Namespace namespace;


    VectorExpressionExpander(String source, Namespace namespace) {
        this.source = source;
        this.namespace = namespace;
    }


    List<String> expand() throws ParseException {
        Tokenizer tokens = new Tokenizer(source);
        List<StringBuilder> results = null;
        int copied = 0;

        for (int type = tokens.next(); type != Tokenizer.TT_EOS; type = tokens.next()) {
            if (type == Tokenizer.TT_UNKNOWN) {
                break; // Let the scalar parser report the error.
            }

            int start = tokens.getTokenStart();
            int end = tokens.getTokenEnd();
            List<String> components = null;

            if (type == '[') {
                components = readLiteral(tokens);
                end = tokens.getTokenEnd();
            } else {
                VectorSymbol symbol = vectorReference(type, tokens);
                if (symbol != null) {
                    components = symbol.resolveComponentExpressions(namespace);
                    if (components == null || components.isEmpty()) {
                        throw new ParseException("A vector must contain at least one component");
                    }
                    for (String component : components) {
                        if (component == null || component.isBlank()) {
                            throw new ParseException("A vector cannot contain an empty component");
                        }
                    }
                }
            }

            if (components == null) {
                continue;
            }

            if (results == null) {
                results = new ArrayList<>(components.size());
                for (int i = 0; i < components.size(); i++) {
                    results.add(new StringBuilder());
                }
            } else if (results.size() != components.size()) {
                throw new ParseException("Vector lengths do not match: " + results.size() + " and " + components.size());
            }

            for (int i = 0; i < results.size(); i++) {
                results.get(i).append(source, copied, start).append('(').append(components.get(i)).append(')');
            }
            copied = end;
        }

        if (results == null) {
            return Collections.emptyList();
        }

        List<String> expressions = new ArrayList<>(results.size());
        for (StringBuilder result : results) {
            expressions.add(result.append(source, copied, source.length()).toString());
        }

        return expressions;
    }

    private List<String> readLiteral(Tokenizer tokens) throws ParseException {
        List<String> components = new ArrayList<>();
        int start = tokens.getTokenEnd();
        int depth = 0;

        while (true) {
            int type = tokens.next();
            if (type == Tokenizer.TT_EOS || type == Tokenizer.TT_UNKNOWN) {
                throw new ParseException("Unterminated or invalid vector literal");
            }

            if (type == '[') {
                throw new ParseException("Nested vectors are not supported");
            }

            if (type == '(') {
                depth++;
            }

            if (type == ')') {
                if (depth == 0) {
                    throw new ParseException("Unmatched ')' in vector literal");
                }
                depth--;
            }

            if (type == ']' || (type == ',' && depth == 0)) {
                if (type == ']' && depth != 0) {
                    throw new ParseException("Unmatched '(' in vector literal");
                }

                String component = source.substring(start, tokens.getTokenStart()).trim();
                if (component.isEmpty()) {
                    throw new ParseException("A vector cannot contain an empty component");
                }
                components.add(component);

                if (type == ']') {
                    return components;
                }

                start = tokens.getTokenEnd();
            } else if (vectorReference(type, tokens) != null) {
                throw new ParseException("Nested vectors are not supported");
            }
        }
    }

    private VectorSymbol vectorReference(int type, Tokenizer tokens) {
        if (type != Tokenizer.TT_NAME && type != Tokenizer.TT_ESCAPED_NAME) {
            return null;
        }

        if (namespace == null) {
            return null;
        }

        // A function and a symbol may share a name. Function calls remain scalar calls.
        String name = tokens.getToken();
        if ("NaN".equals(name)) {
            return null;
        }

        int next = tokens.next();
        tokens.pushBack();

        if (next == '(') {
            return null;
        }

        Symbol symbol = namespace.resolveSymbol(name);
        return symbol instanceof VectorSymbol ? (VectorSymbol) symbol : null;
    }
}

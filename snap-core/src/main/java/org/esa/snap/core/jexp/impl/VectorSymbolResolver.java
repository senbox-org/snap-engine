package org.esa.snap.core.jexp.impl;

import org.esa.snap.core.jexp.Namespace;
import org.esa.snap.core.jexp.ParseException;
import org.esa.snap.core.jexp.Symbol;
import org.esa.snap.core.jexp.Term;
import org.esa.snap.core.jexp.VectorSymbol;

import java.util.List;


/**
 * Resolves the scalar symbol references contained in a named vector.
 */
public final class VectorSymbolResolver {


    private VectorSymbolResolver() {
    }


    public static Term[] resolve(VectorSymbol vector, Namespace namespace) throws ParseException {
        List<String> names = vector.getComponentNames();
        if (names == null || names.isEmpty()) {
            throw new ParseException("A vector must contain at least one component");
        }

        Term[] components = new Term[names.size()];
        for (int i = 0; i < names.size(); i++) {
            String name = names.get(i);
            if (name == null) {
                throw new ParseException("A vector component must name a scalar symbol");
            }

            Tokenizer token = new Tokenizer(name);
            int type = token.next();
            String symbolName = token.getToken();

            if ((type != Tokenizer.TT_NAME && type != Tokenizer.TT_ESCAPED_NAME) || token.next() != Tokenizer.TT_EOS) {
                throw new ParseException("Invalid vector component reference '" + name + "'");
            }

            Symbol symbol = namespace.resolveSymbol(symbolName);
            if (symbol == null || symbol.getRetType() == Term.TYPE_V) {
                throw new ParseException("Undefined or vector-valued component '" + name + "'");
            }
            components[i] = new Term.Ref(symbol);
        }
        return components;
    }
}

package org.esa.snap.core.dataop.barithm;

import org.esa.snap.core.jexp.Function;
import org.esa.snap.core.jexp.Namespace;
import org.esa.snap.core.jexp.Symbol;
import org.esa.snap.core.jexp.Term;
import org.esa.snap.core.jexp.impl.SymbolFactory;

import java.util.List;
import java.util.Set;

/**
 * Resolves unqualified vector components against their product's prefixed symbols.
 */
public final class ProductVectorNamespace implements Namespace {


    private final Namespace namespace;
    private final String prefix;
    private final List<String> productPrefixes;
    private final Set<String> defaultProductSymbols;
    private final boolean allowDeferred;


    public ProductVectorNamespace(Namespace namespace, String prefix, List<String> productPrefixes, Set<String> defaultProductSymbols, boolean allowDeferred) {
        this.namespace = namespace;
        this.prefix = prefix;
        this.productPrefixes = productPrefixes;
        this.defaultProductSymbols = defaultProductSymbols;
        this.allowDeferred = allowDeferred;
    }

    @Override
    public Symbol resolveSymbol(String name) {
        for (String productPrefix : productPrefixes) {
            if (name.startsWith(productPrefix)) {
                Symbol qualified = namespace.resolveSymbol(name);
                return qualified != null ? qualified : deferred(name);
            }
        }

        Symbol scoped = namespace.resolveSymbol(prefix + name);
        if (scoped != null) {
            return scoped;
        }

        Symbol fallback = namespace.resolveSymbol(name);
        if (!prefix.isEmpty() && defaultProductSymbols.contains(name)) {
            return deferred(prefix + name);
        }
        return fallback != null ? fallback : deferred(name);
    }

    @Override
    public Function resolveFunction(String name, Term[] args) {
        return namespace.resolveFunction(name, args);
    }

    // Unknown names may be variables declared in the surrounding expression.
    // The complete scalar expression is parsed again and resolves them for real.
    private Symbol deferred(String name) {
        return allowDeferred ? SymbolFactory.createVariable(name, 0.0) : null;
    }
}

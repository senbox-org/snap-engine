package org.esa.snap.core.jexp.impl;

import org.esa.snap.core.dataop.barithm.ProductVectorNamespace;
import org.esa.snap.core.jexp.EvalEnv;
import org.esa.snap.core.jexp.EvalException;
import org.esa.snap.core.jexp.Namespace;
import org.esa.snap.core.jexp.ParseException;
import org.esa.snap.core.jexp.Term;
import org.esa.snap.core.jexp.VectorEvalEnv;
import org.esa.snap.core.jexp.VectorSymbol;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Set;


public class VectorNodeSymbol implements VectorSymbol {


    private final String name;
    private final List<String> components;
    private final String prefix;
    private final List<String> productPrefixes;
    private final Set<String> defaultProductSymbols;


    public VectorNodeSymbol(String name, String[] values) {
        this(name, Arrays.asList(values), "", List.of(), Set.of());
    }

    public VectorNodeSymbol(String name, List<String> values, String prefix, List<String> productPrefixes, Set<String> defaultProductSymbols) {
        this.name = Objects.requireNonNull(name, "name");
        if (name.isBlank()) {
            throw new IllegalArgumentException("Vector name must not be empty");
        }

        Objects.requireNonNull(values, "values");
        if (values.isEmpty()) {
            throw new IllegalArgumentException("A vector must contain at least one component");
        }

        for (String value : values) {
            if (value == null || value.trim().isEmpty()) {
                throw new IllegalArgumentException("Vector components must not be empty");
            }
        }
        components = values;
        this.prefix = prefix;
        this.productPrefixes = productPrefixes;
        this.defaultProductSymbols = defaultProductSymbols;
    }


    @Override
    public List<String> resolveComponentExpressions(Namespace namespace) throws ParseException {
        Term[] terms = parseComponents(namespace, true);
        List<String> result = new ArrayList<>(terms.length);
        TermDecompiler decompiler = new TermDecompiler();

        for (Term term : terms) {
            result.add(decompiler.decompile(term));
        }
        return result;
    }

    private Term[] parseComponents(Namespace namespace, boolean allowDeferred) throws ParseException {
        Namespace scoped = new ProductVectorNamespace(namespace, prefix, productPrefixes, defaultProductSymbols, allowDeferred);
        Term[] result = new Term[components.size()];

        for (int i = 0; i < components.size(); i++) {
            try {
                result[i] = new ParserImpl(new NamespaceImpl(scoped), false).parseVectorComponent(components.get(i));
            } catch (ParseException e) {
                ParseException failure = new ParseException("Vector '" + name + "', component " + (i + 1) + ": " + e.getMessage());
                failure.initCause(e);
                throw failure;
            }
        }
        return result;
    }

    @Override
    public String getName() {
        return name;
    }

    @Override
    public int getRetType() {
        return Term.TYPE_V;
    }

    @Override
    public boolean evalB(EvalEnv env) throws EvalException {
        throw new EvalException("A vector cannot be evaluated as a scalar boolean");
    }

    @Override
    public int evalI(EvalEnv env) throws EvalException {
        throw new EvalException("A vector cannot be evaluated as a scalar integer");
    }

    @Override
    public double evalD(EvalEnv env) throws EvalException {
        throw new EvalException("A vector cannot be evaluated as a scalar number");
    }

    @Override
    public String evalS(EvalEnv env) throws EvalException {
        throw new EvalException("A vector cannot be evaluated as a scalar string");
    }

    @Override
    public Term[] evalV(EvalEnv env) throws EvalException {
        if (!(env instanceof VectorEvalEnv)) {
            throw new EvalException("A namespace is required to resolve vector components");
        }

        Namespace namespace = ((VectorEvalEnv) env).getNamespace();
        if (namespace == null) {
            throw new EvalException("A namespace is required to resolve vector components");
        }

        try {
            return parseComponents(namespace, false);
        } catch (ParseException e) {
            throw new EvalException(e.getMessage(), e);
        }
    }

    @Override
    public boolean isConst() {
        return false;
    }
}

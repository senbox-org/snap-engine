package org.esa.snap.core.dataop.barithm;

import org.esa.snap.core.jexp.EvalEnv;
import org.esa.snap.core.jexp.EvalException;
import org.esa.snap.core.jexp.Namespace;
import org.esa.snap.core.jexp.ParseException;
import org.esa.snap.core.jexp.Term;
import org.esa.snap.core.jexp.VectorEvalEnv;
import org.esa.snap.core.jexp.VectorSymbol;
import org.esa.snap.core.jexp.impl.VectorSymbolResolver;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;


public class VectorNodeSymbol implements VectorSymbol {


    private final String name;
    private final List<String> componentNames;


    public VectorNodeSymbol(String name, String[] values) {
        this.name = Objects.requireNonNull(name, "name");
        if (name.isBlank()) {
            throw new IllegalArgumentException("Vector name must not be empty");
        }

        Objects.requireNonNull(values, "values");
        if (values.length == 0) {
            throw new IllegalArgumentException("A vector must contain at least one component");
        }

        for (String value : values) {
            if (value == null || value.trim().isEmpty()) {
                throw new IllegalArgumentException("Vector component names must not be empty");
            }
        }
        componentNames = Arrays.asList(values);
    }

    @Override
    public List<String> getComponentNames() {
        return componentNames;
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
            return VectorSymbolResolver.resolve(this, namespace);
        } catch (ParseException e) {
            throw new EvalException(e.getMessage(), e);
        }
    }

    @Override
    public boolean isConst() {
        return false;
    }
}

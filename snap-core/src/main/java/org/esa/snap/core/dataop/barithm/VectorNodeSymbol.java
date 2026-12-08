package org.esa.snap.core.dataop.barithm;

import org.esa.snap.core.jexp.EvalEnv;
import org.esa.snap.core.jexp.EvalException;
import org.esa.snap.core.jexp.Symbol;
import org.esa.snap.core.jexp.Term;

public class VectorNodeSymbol implements Symbol {

    private final String name;

    public VectorNodeSymbol(String name, String[] values) {
        this.name = name;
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
        throw new RuntimeException("not implemented");
    }

    @Override
    public int evalI(EvalEnv env) throws EvalException {
        throw new RuntimeException("not implemented");
    }

    @Override
    public double evalD(EvalEnv env) throws EvalException {
        throw new RuntimeException("not implemented");
    }

    @Override
    public String evalS(EvalEnv env) throws EvalException {
        throw new RuntimeException("not implemented");
    }

    @Override
    public boolean isConst() {
        throw new RuntimeException("not implemented");
    }
}

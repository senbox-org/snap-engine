package org.esa.snap.core.jexp;


/**
 * Supplies the namespace needed to resolve the component names of a vector symbol.
 */
@FunctionalInterface
public interface VectorEvalEnv extends EvalEnv {

    Namespace getNamespace();
}

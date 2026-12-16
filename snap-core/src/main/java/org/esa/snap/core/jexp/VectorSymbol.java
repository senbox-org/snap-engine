package org.esa.snap.core.jexp;

import java.util.List;


/**
 * A named, ordered vector of scalar symbol references in the parser namespace.
 */
public interface VectorSymbol extends Symbol {

    List<String> getComponentNames();
}

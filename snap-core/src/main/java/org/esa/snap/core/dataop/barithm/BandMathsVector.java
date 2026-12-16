package org.esa.snap.core.dataop.barithm;

import java.util.List;


/**
 * A user-defined, ordered vector of scalar band-maths expressions.
 */
public final class BandMathsVector {


    private final String name;
    private final List<String> components;


    public BandMathsVector(String name, List<String> components) {
        if (name == null || name.isBlank() || "NaN".equals(name)) {
            throw new IllegalArgumentException("Vector name must be non-empty and cannot be NaN");
        }
        if (components == null || components.isEmpty()) {
            throw new IllegalArgumentException("A vector must contain at least one component");
        }
        for (String component : components) {
            if (component == null || component.isBlank()) {
                throw new IllegalArgumentException("Vector components must not be empty");
            }
        }
        this.name = name;
        this.components = List.copyOf(components);
    }

    public String getName() {
        return name;
    }

    public List<String> getComponents() {
        return components;
    }
}

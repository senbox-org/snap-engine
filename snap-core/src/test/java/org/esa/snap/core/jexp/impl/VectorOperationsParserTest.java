package org.esa.snap.core.jexp.impl;

import com.bc.ceres.annotation.STTM;
import org.esa.snap.core.jexp.ParseException;
import org.esa.snap.core.jexp.Term;
import org.esa.snap.core.jexp.Function;
import org.esa.snap.core.jexp.EvalException;
import org.esa.snap.core.jexp.Term.VectorTerm;
import org.junit.Test;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;


public class VectorOperationsParserTest {


    @Test
    @STTM("SNAP-4335")
    public void broadcastsAndAppliesOperatorsInOrder() throws ParseException {
        assertValues("10 - [1, 2] * 2", 8, 6);
        assertValues("[4, 8] / [2, 4]", 2, 2);
        assertValues("[5, 6] % 2", 1, 0);
        assertValues("-[1, 2] + +[3, 5]", 2, 3);
        assertValues("([1, 2] | 2) ^ [1, 1]", 2, 3);
        assertValues("~[0, 1]", -1, -2);
        assertValues("[1, 3] & 1", 1, 1);
    }

    @Test
    @STTM("SNAP-4335")
    public void handlesComparisonsLogicAndConditionals() throws ParseException {
        assertValues("[1, 2] < 2", 1, 0);
        assertValues("[1, 2] <= [1, 1]", 1, 0);
        assertValues("[1, 2] > 1", 0, 1);
        assertValues("[1, 2] >= 2", 0, 1);
        assertValues("[1, 2] == 1", 1, 0);
        assertValues("[true, false] != true", 0, 1);
        assertValues("![true, false] || [false, false]", 0, 1);
        assertValues("[true, false] && true", 1, 0);
        assertValues("[1, 2] > 1 ? [10, 20] : 0", 0, 20);
        assertValues("if [1, 2] > 1 then 1 else [3, 4]", 3, 1);
    }

    @Test
    @STTM("SNAP-4335")
    public void appliesFixedAndVariableArityFunctionsComponentWise() throws ParseException {
        assertValues("pow([2, 3], 2) + sqrt([4, 9])", 6, 12);
        assertValues("avg([1, 3], [2, 4])", 1.5, 3.5);
        assertValues("avg([1, 3]) + [10, 20]", 11, 23);
        assertEquals(2.0, new ParserImpl().parse("avg(1, 3)").evalD(null), 0.0);
        assertValues("[1, 2] * atan(1) + sqrt([3, 4] * [3, 4])", Math.atan(1) + 3, 2 * Math.atan(1) + 4);
    }

    @Test
    @STTM("SNAP-4335")
    public void validatesShapesAndComponentTypes() {
        for (String expression : new String[]{"[1, 2] + [1]", "pow([1, 2], [3])", "[true, false] + 1",
                "[1, 2] && true", "[1, 2] ? 1 : 0", "avg([1, 2]) + [3, 4, 5] + [1, 2]",
                "var(\"x\", 1) = [1, 2]", "[(var(\"x\", 1) = 2), x]"}) {
            assertThrows(expression, ParseException.class, () -> new ParserImpl().parse(expression));
        }
    }

    @Test
    @STTM("SNAP-4335")
    public void scalarAssignmentsKeepTheirExistingBehaviour() throws ParseException {
        Term assignment = new ParserImpl().parse("var(\"x\", 1) = 2");

        assertTrue(assignment instanceof Term.Assign);
        assertThrows(EvalException.class, () -> assignment.evalI(null));
        assertThrows(ParseException.class, () -> new ParserImpl().parse("sum([(var(\"x\", 1) = 2), x])"));
    }

    @Test
    @STTM("SNAP-4335")
    public void rejectsNestedVectorResultsFromExternalFunctions() {
        Function function = mock(Function.class);
        when(function.getName()).thenReturn("vector_result");
        when(function.getNumArgs()).thenReturn(1);
        when(function.getRetType()).thenReturn(Term.TYPE_V);
        when(function.getArgType(0)).thenReturn(Term.TYPE_D);

        DefaultNamespace namespace = new DefaultNamespace();
        namespace.registerFunction(function);

        assertThrows(ParseException.class, () -> new ParserImpl(namespace).parse("vector_result([1, 2])"));
    }

    @Test
    @STTM("SNAP-4335")
    public void usesCustomVariableArityFunctionsAndAllowsRandomValues() throws ParseException {
        Function customDistance = mock(Function.class);
        when(customDistance.getName()).thenReturn("distance");
        when(customDistance.getNumArgs()).thenReturn(-1);
        when(customDistance.getRetType()).thenReturn(Term.TYPE_D);
        when(customDistance.getArgType(anyInt())).thenReturn(Term.TYPE_D);

        NamespaceImpl namespace = new NamespaceImpl(new DefaultNamespace());
        namespace.registerFunction(customDistance);
        ParserImpl parser = new ParserImpl(namespace);

        assertNotNull(parser.parse("distance([random_uniform()], [1])"));
        assertNotNull(parser.parse("distance([1], [2])"));
        assertNotNull(parser.parse("distance(random_uniform(), 1)"));
    }

    @Test
    @STTM("SNAP-4335")
    public void componentVariablesAreIndependentAndStringsAreNotVectorSyntax() throws ParseException {
        assertValues("[var(\"x\", 1) + x, var(\"x\", 2) + x]", 2, 4);
        assertValues("var(\"[x]\", 1) + [1, 2]", 2, 3);
        assertValues("[avg(1, 3), (2 + 3) * 2]", 2, 10);
    }

    @Test
    @STTM("SNAP-4335")
    public void evaluatesStatefulScalarFunctionsIndependentlyPerComponent() throws ParseException {
        Function sample = mock(Function.class);
        when(sample.getName()).thenReturn("sample");
        when(sample.getNumArgs()).thenReturn(0);
        when(sample.getRetType()).thenReturn(Term.TYPE_D);
        when(sample.evalD(isNull(), any(Term[].class))).thenReturn(0.25, 0.75);

        DefaultNamespace namespace = new DefaultNamespace();
        namespace.registerFunction(sample);
        VectorTerm vector = (VectorTerm) new ParserImpl(namespace).parse("sample() + [1, 2]");

        assertEquals(1.25, vector.getComponents().get(0).evalD(null), 0.0);
        assertEquals(2.75, vector.getComponents().get(1).evalD(null), 0.0);
        verify(sample, times(2)).evalD(isNull(), any(Term[].class));
    }

    private static void assertValues(String expression, double... expected) throws ParseException {
        Term term = new ParserImpl().parse(expression);
        assertTrue(expression, term.isV());

        VectorTerm vector = (VectorTerm) term;
        assertEquals(expression, expected.length, vector.getComponents().size());

        for (int i = 0; i < expected.length; i++) {
            assertEquals(expression, expected[i], vector.getComponents().get(i).evalD(null), 1.0e-12);
        }
    }
}

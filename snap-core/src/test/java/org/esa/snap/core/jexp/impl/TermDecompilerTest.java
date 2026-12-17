package org.esa.snap.core.jexp.impl;

import com.bc.ceres.annotation.STTM;
import org.esa.snap.core.jexp.EvalEnv;
import org.esa.snap.core.jexp.EvalException;
import org.esa.snap.core.jexp.ParseException;
import org.esa.snap.core.jexp.Symbol;
import org.esa.snap.core.jexp.Term;
import org.junit.Before;
import org.junit.Test;

import static org.junit.Assert.*;

/**
 * @author Norman
 */
public class TermDecompilerTest {

    @Test
    public void testAssign() throws Exception {
        //assertEquals("v = 3", decompile("v=3"));
    }

    @Test
    public void testCond() throws Exception {
        assertEquals("C ? A : B", decompile("C?A:B"));
        assertEquals("C ? A + 1 : B - 1", decompile("C? A+1 : B-1"));
        assertEquals("C ? A + 1 : true ? 1 : 2", decompile("C? A+1 : true ? 1:2"));
        assertEquals("C ? true ? 1 : 2 : B - 1", decompile("C? true ? 1:2 : B-1"));
        assertEquals("(C ? true : false) ? true ? 1 : 2 : B - 1", decompile("(C?true:false)? true ? 1:2 : B-1"));
    }

    @Test
    public void testOrB() throws Exception {
        assertEquals("C || true", decompile(" C|| true"));
        assertEquals("C || true || false", decompile(" C|| true||false"));
        assertEquals("C || true || false", decompile(" C|| (true||false)"));
        assertEquals("C || true || false", decompile(" (C|| true)||false"));
    }

    @Test
    public void testAndB() throws Exception {
        assertEquals("C && true", decompile(" C&& true"));
        assertEquals("C && true && false", decompile(" C&& true&&false"));
        assertEquals("C && true && false", decompile(" C&& (true&&false)"));
        assertEquals("C && true && false", decompile(" (C&& true)&&false"));
    }

    @Test
    public void testXOrI() throws Exception {
        assertEquals("B ^ 2", decompile(" B^ 2"));
        assertEquals("B ^ 2 ^ 4", decompile(" B^ 2^4"));
        assertEquals("B ^ 2 ^ 4", decompile(" B^ (2^4)"));
        assertEquals("B ^ 2 ^ 4", decompile(" (B^ 2)^4"));
    }
    @Test
    public void testAndI() throws Exception {
        assertEquals("B & 2", decompile(" B& 2"));
        assertEquals("B & 2 & 4", decompile(" B& 2&4"));
        assertEquals("B & 2 & 4", decompile(" B& (2&4)"));
        assertEquals("B & 2 & 4", decompile(" (B& 2)&4"));
    }

    @Test
    public void testOrI() throws Exception {
        assertEquals("B | 2", decompile(" B| 2"));
        assertEquals("B | 2 | 4", decompile(" B| 2|4"));
        assertEquals("B | 2 | 4", decompile(" B| (2|4)"));
        assertEquals("B | 2 | 4", decompile(" (B| 2)|4"));
    }

    @Test
    public void testAdd() throws Exception {
        assertEquals("A + 2", decompile(" A +2"));
        assertEquals("A + 2 + B", decompile(" A +2 +B"));
        assertEquals("A + 2 + B", decompile("( A +2) +B"));
        assertEquals("A + 2 + B", decompile(" A +(2 +B)"));
        assertEquals("A + 2 + B + 1", decompile(" A +(2 +(B +1))"));
        assertEquals("A + 2 + B + 1", decompile("((A +2) +  B) +1"));
    }

    @Test
    public void testSub() throws Exception {
        assertEquals("A - 2", decompile(" A -2"));
        assertEquals("A - 2 - B", decompile(" A -2 -B"));
        assertEquals("A - 2 - B", decompile("( A -2) -B"));
        assertEquals("A - 2 - B - 1", decompile("(( A -2)-B) -1"));
        assertEquals("A - (2 - B)", decompile(" A -(2 -B)"));
        assertEquals("A - (2 - B)", decompile(" A -(2 -B)"));
        assertEquals("A - 2 - (B - 1)", decompile(" A -2 -(B -1)"));
        assertEquals("A - 2 - (B - 1)", decompile("( A -2) -(B -1)"));
        assertEquals("A - (2 - (B - 1))", decompile(" A -(2 -(B -1))"));
    }

    @Test
    public void testMul() throws Exception {
        assertEquals("A * 2", decompile(" A *2"));
        assertEquals("A * 2 * B", decompile(" A *2 *B"));
        assertEquals("A * 2 * B", decompile("( A *2) *B"));
        assertEquals("A * 2 * B", decompile(" A *(2 *B)"));
        assertEquals("A * 2 * B * 1", decompile(" A *(2 *(B *1))"));
        assertEquals("A * 2 * B * 1", decompile("((A *2) *  B) *1"));
    }

    @Test
    public void testDiv() throws Exception {
        assertEquals("A / 2", decompile(" A /2"));
        assertEquals("A / 2 / B", decompile(" A /2 /B"));
        assertEquals("A / 2 / B", decompile("( A /2) /B"));
        assertEquals("A / 2 / B / 1", decompile("(( A /2)/B) /1"));
        assertEquals("A / (2 / B)", decompile(" A /(2 /B)"));
        assertEquals("A / (2 / B)", decompile(" A /(2 /B)"));
        assertEquals("A / 2 / (B / 1)", decompile(" A /2 /(B /1)"));
        assertEquals("A / 2 / (B / 1)", decompile("( A /2) /(B /1)"));
        assertEquals("A / (2 / (B / 1))", decompile(" A /(2 /(B /1))"));
    }

    @Test
    public void testMod() throws Exception {
        assertEquals("A % 2", decompile(" A %2"));
        assertEquals("A % 2 % B", decompile(" A %2 %B"));
        assertEquals("A % 2 % B", decompile("( A %2) %B"));
        assertEquals("A % 2 % B % 1", decompile("(( A %2)%B) %1"));
        assertEquals("A % (2 % B)", decompile(" A %(2 %B)"));
        assertEquals("A % (2 % B)", decompile(" A %(2 %B)"));
        assertEquals("A % 2 % (B % 1)", decompile(" A %2 %(B %1)"));
        assertEquals("A % 2 % (B % 1)", decompile("( A %2) %(B %1)"));
        assertEquals("A % (2 % (B % 1))", decompile(" A %(2 %(B %1))"));
    }

    @Test
    public void testComp() throws Exception {

        assertEquals("A == 2", decompile("A==2"));
        assertEquals("A == 2 == false", decompile("A==2==false"));
        assertEquals("A == (2 == false)", decompile("A==(2==false)"));
        assertEquals("A == 2 == false", decompile("(A==2)==false"));

        assertEquals("A != 2", decompile("A!=2"));
        assertEquals("A != 2 != false", decompile("A!=2!=false"));
        assertEquals("A != (2 != false)", decompile("A!=(2!=false)"));
        assertEquals("A != 2 != false", decompile("(A!=2)!=false"));

        assertEquals("A >= 2", decompile("A>=2"));
        assertEquals("A >= 2 == false", decompile("A>=2==false"));

        assertEquals("A <= 2", decompile("A<=2"));
        assertEquals("A <= 2 == false", decompile("A<=2==false"));

        assertEquals("A < 2", decompile("A<2"));
        assertEquals("A < 2 == false", decompile("A<2==false"));

        assertEquals("A > 2", decompile("A>2"));
        assertEquals("A > 2 == false", decompile("A>2==false"));
    }

    @Test
    public void testUnary() throws Exception {
        assertEquals("-A", decompile("-A"));
        assertEquals("--A", decompile("--A"));
        assertEquals("--A", decompile("-(-A)"));

        assertEquals("~A", decompile("~A"));
        assertEquals("~~A", decompile("~~A"));
        assertEquals("~~A", decompile("~(~A)"));

        assertEquals("!C", decompile("!C"));
        assertEquals("!!C", decompile("!!C"));
        assertEquals("!!C", decompile("!(!C)"));

        assertEquals("!(~A > -1)", decompile("!(~A > -1)"));
    }

    @Test
    public void testCall() throws Exception {
        assertEquals("sin(x)", decompile("sin(x)"));
        assertEquals("min(2, x)", decompile("min( 2,  x)"));
        assertEquals("max(2, x + 1.5)", decompile("max( 2,  x + 1.5)"));
    }

    @Test
    public void testSymbol() throws Exception {
        assertEquals("x", decompile("x"));
        assertEquals("A", decompile("A"));
        assertEquals("PI", decompile("PI"));
        assertEquals("E", decompile("E"));
    }

    @Test
    @STTM("SNAP-4335")
    public void preservesSymbolNamesWhenDecompiledAndParsedAgain() throws ParseException {
        String[][] names = {
                {"B1", "B1"},
                {"$1.B1", "$1.B1"},
                {"blue band", "'blue band'"},
                {"1band", "'1band'"},
                {"blue-band", "'blue-band'"},
                {"if", "'if'"},
                {"band's flag", "'band''s flag'"},
                {"'blue'", "'''blue'''"}
        };
        DefaultNamespace namespace = new DefaultNamespace();
        ParserImpl parser = new ParserImpl(namespace);
        TermDecompiler decompiler = new TermDecompiler();

        for (String[] name : names) {
            Symbol symbol = SymbolFactory.createConstant(name[0], 3.0);
            namespace.registerSymbol(symbol);
            String expression = decompiler.decompile(new Term.Ref(symbol));

            assertEquals(name[0], name[1], expression);
            assertSame(name[0], symbol, ((Term.Ref) parser.parse(expression)).getSymbol());
        }
    }

    @Test
    @STTM("SNAP-4335")
    public void preservesEscapedReferencesInsideVectorExpressions() throws ParseException {
        DefaultNamespace namespace = new DefaultNamespace();
        namespace.registerSymbol(SymbolFactory.createConstant("blue band", 2.0));
        namespace.registerSymbol(SymbolFactory.createConstant("'red'", 3.0));
        ParserImpl parser = new ParserImpl(namespace);
        Term original = parser.parse("['blue band', '''red'''] * 2");

        String expression = new TermDecompiler().decompile(original);
        Term.VectorTerm restored = (Term.VectorTerm) parser.parse(expression);

        assertEquals("['blue band' * 2, '''red''' * 2]", expression);
        assertEquals(4.0, restored.getComponents().get(0).evalD(null), 0.0);
        assertEquals(6.0, restored.getComponents().get(1).evalD(null), 0.0);
    }

    @Test
    @STTM("SNAP-4335")
    public void preservesVectorComparisonComponentsWhenParsedAgain() throws ParseException {
        TermDecompiler decompiler = new TermDecompiler();

        for (String expression : new String[]{"[1, 2] == 1", "[1, 2] != 1", "[1, 2] <= 1", "[1, 2] >= 1"}) {
            Term.VectorTerm vector = (Term.VectorTerm) new ParserImpl().parse(expression);

            for (Term component : vector.getComponents()) {
                String scalarExpression = decompiler.decompile(component);
                Term restored = new ParserImpl().parse(scalarExpression);

                assertEquals(expression, component.evalB(null), restored.evalB(null));
            }
        }
    }

    @Test
    @STTM("SNAP-4335")
    public void preservesVariableDeclarationsAndTheirArguments() throws ParseException {
        String[] expressions = {
                "var(\"scale\", 2.0, 0.0, 10.0, 0.5) * 3 + scale",
                "var(\"count\", 2, 0, 10, 2) + count",
                "var(\"flag\", true) && flag",
                "var(\"value\", 1.5, 0.0, 3.0) + value"
        };
        TermDecompiler decompiler = new TermDecompiler();

        for (String expression : expressions) {
            Term original = new ParserImpl().parse(expression);
            String decompiled = decompiler.decompile(original);
            Term restored = new ParserImpl().parse(decompiled);

            assertEquals(expression, decompiled);
            assertEquals(expression, original.getRetType(), restored.getRetType());

            if (original.isB()) {
                assertEquals(expression, original.evalB(null), restored.evalB(null));
            } else {
                assertEquals(expression, original.evalD(null), restored.evalD(null), 0.0);
            }
        }
    }

    @Test
    @STTM("SNAP-4335")
    public void preservesDistinctDeclarationsWithTheSameName() throws ParseException {
        String expression = "var(\"x\", 1) + var(\"x\", 2) + x";
        Term original = new ParserImpl().parse(expression);
        String decompiled = new TermDecompiler().decompile(original);
        Term restored = new ParserImpl().parse(decompiled);

        assertEquals(expression, decompiled);
        assertEquals(5, original.evalI(null));
        assertEquals(5, restored.evalI(null));
    }

    @Test
    @STTM("SNAP-4335")
    public void leavesReferencesToExternalVariablesUnchanged() throws ParseException {
        DefaultNamespace namespace = new DefaultNamespace();
        namespace.registerSymbol(SymbolFactory.createVariable("scale", 3.0));
        Term original = new ParserImpl(namespace).parse("scale + scale");
        String decompiled = new TermDecompiler().decompile(original);
        Term restored = new ParserImpl(namespace).parse(decompiled);

        assertEquals("scale + scale", decompiled);
        assertEquals(6.0, restored.evalD(null), 0.0);
    }

    @Test
    public void testConst() throws Exception {
        assertEquals("0", decompile("0"));
        assertEquals("1", decompile("1"));
        assertEquals("10.3", decompile("10.3"));
        assertEquals("true", decompile("true"));
        assertEquals("NaN", decompile("NaN"));
    }

    @Test
    public void testMixed() throws Exception {
        assertEquals("A * (B + A) * B / (x * B) / (-7 - x + A - x)",
                     decompile("A*(B+A)*B/(x*B)/(-7-x+A-x)"));

        assertEquals("C && (B >= 4 || A == 2 * B) ? (x - 1) / (x + 2) : pow(2, -x - (A - 1))",
                     decompile("C&&(B>=4||A==2*B)?(x-1)/(x+2):pow(2, -x-(A-1))"));
    }

    @Test
    @STTM("SNAP-4335")
    public void preservesFloatingPointGrouping() throws ParseException {
        for (String expression : new String[]{"1.0e16 + (-1.0e16 + 1.0)", "1.0e308 * (1.0e-308 * 1.0e-308)"}) {
            Term original = parser.parse(expression);
            Term restored = parser.parse(new TermDecompiler().decompile(original));
            assertEquals(expression, original.evalD(null), restored.evalD(null), 0.0);
        }
    }

    @Test
    @STTM("SNAP-4335")
    public void preservesGroupingWithIntegerDivisionAndNestedComparisons() throws ParseException {
        Term integer = parser.parse("3 * (5 / 2)");
        assertEquals(6, integer.evalI(null));
        assertEquals(6, parser.parse(new TermDecompiler().decompile(integer)).evalI(null));

        ParserImpl relaxedParser = new ParserImpl(false);
        Term comparison = relaxedParser.parse("1 < (2 < 3)");
        Term restored = relaxedParser.parse(new TermDecompiler().decompile(comparison));
        assertEquals(comparison.evalB(null), restored.evalB(null));
    }

    private ParserImpl parser;

    @Before
    public void setUp() throws Exception {
        DefaultNamespace namespace = new DefaultNamespace();
        namespace.registerSymbol(new AbstractSymbol.D("x") {
            @Override
            public double evalD(EvalEnv env) throws EvalException {
                return Math.random();
            }
        });
        namespace.registerSymbol(new AbstractSymbol.I("A") {
            @Override
            public int evalI(EvalEnv env) throws EvalException {
                return (int) (100 * Math.random());
            }
        });
        namespace.registerSymbol(new AbstractSymbol.I("B") {
            @Override
            public int evalI(EvalEnv env) throws EvalException {
                return (int) (200 * Math.random());
            }
        });
        namespace.registerSymbol(new AbstractSymbol.B("C") {

            @Override
            public boolean evalB(EvalEnv env) throws EvalException {
                return Math.random() > 0.5;
            }
        });
        parser = new ParserImpl(namespace);
    }

    private String decompile(String code) throws ParseException {
        return new TermDecompiler().decompile(parser.parse(code));
    }

}

package org.esa.snap.core.jexp.impl;

import org.esa.snap.core.jexp.Term;
import org.junit.Test;

import java.util.ArrayList;

import static org.junit.Assert.assertEquals;

public class TermFactoryTest {

    @Test
    public void test_c_boolean() {
        final Term trueTerm = TermFactory.c(true);
        assertEquals("true", trueTerm.toString());

        final Term falseTerm = TermFactory.c(false);
        assertEquals("false", falseTerm.toString());
    }

    @Test
    public void test_c_int() {
        Term intTerm = TermFactory.c(198);
        assertEquals("198", intTerm.toString());

        // and check with a lookup term that is already pre-defined
        intTerm = TermFactory.c(1);
        assertEquals("1", intTerm.toString());
    }

    @Test
    public void test_c_double() {
        final Term doubleTerm = TermFactory.c(0.6705);
        assertEquals("0.6705", doubleTerm.toString());
    }

    // @todo 3 tb/** add tests for derivative methods

    @Test
    public void testSimplify() {
        final Term.ConstD constD = new Term.ConstD(108.34);
        final Term sqrt = TermFactory.sqrt(constD);

        final Term simplified = TermFactory.simplify(sqrt);
        assertEquals("sqrt(108.34)", simplified.toString());
        assertEquals(10.408650248711405, simplified.evalD(null), 1e-8);
    }

    @Test
    public void testOptimize() {
        final Term.ConstD constD = new Term.ConstD(-56.087);
        final Term sq = TermFactory.sq(constD);
        final Term sqrt = TermFactory.sqrt(sq);

        final Term optimized = TermFactory.optimize(sqrt);
        assertEquals("abs(-56.087)", optimized.toString());
        assertEquals(56.087, optimized.evalD(null), 1e-8);
    }

    @Test
    public void testMagnitude() {
        final ArrayList<Term> terms = new ArrayList<>();
        terms.add(new Term.ConstI(14));
        terms.add(new Term.ConstI(15));
        terms.add(new Term.ConstI(16));
        terms.add(new Term.ConstI(22));

        final Term magnitude = TermFactory.magnitude(terms);
        assertEquals("sqrt(Add(Add(Add(sq(14),sq(15)),sq(16)),sq(22)))", magnitude.toString());
        assertEquals(34.07345007480164, magnitude.evalD(null), 1e-8);
    }

    @Test
    public void testSqrt() {
        final Term.ConstD constD = new Term.ConstD(16.067);

        final Term sqrt = TermFactory.sqrt(constD);
        assertEquals("sqrt(16.067)", sqrt.toString());
        assertEquals(4.008366250731088, sqrt.evalD(null), 1e-8);
    }

    @Test
    public void testRef() {
        final Term ref = TermFactory.ref(Symbols.PI);
        assertEquals("PI", ref.toString());
        assertEquals(3.141592653589793, ref.evalD(null), 1e-8);
    }

    @Test
    public void testSq() {
        final Term.ConstD constD = new Term.ConstD(4.024);

        final Term sq = TermFactory.sq(constD);
        assertEquals("sq(4.024)", sq.toString());
        assertEquals(16.192576, sq.evalD(null), 1e-8);
    }

    @Test
    public void testNeg() {
        final Term.ConstD constD = new Term.ConstD(6.06);

        final Term neg = TermFactory.neg(constD);
        assertEquals("Neg(6.06)", neg.toString());
        assertEquals(-6.06, neg.evalD(null), 1e-8);
    }

    @Test
    public void testAdd() {
        Term.ConstI term_1 = new Term.ConstI(12);
        Term.ConstI term_2 = new Term.ConstI(8);

        final Term add = TermFactory.add(term_1, term_2);
        assertEquals("Add(12,8)", add.toString());
        assertEquals(20, add.evalI(null));
    }

    @Test
    public void testSub() {
        Term.ConstI term_1 = new Term.ConstI(12);
        Term.ConstI term_2 = new Term.ConstI(8);

        final Term sub = TermFactory.sub(term_1, term_2);
        assertEquals("Sub(12,8)", sub.toString());
        assertEquals(4, sub.evalI(null));
    }

    @Test
    public void testMul() {
        Term.ConstI term_1 = new Term.ConstI(12);
        Term.ConstI term_2 = new Term.ConstI(8);

        final Term mul = TermFactory.mul(term_1, term_2);
        assertEquals("Mul(12,8)", mul.toString());
        assertEquals(96, mul.evalI(null));
    }

    @Test
    public void testDiv() {
        Term.ConstD term_1 = new Term.ConstD(3.09);
        Term.ConstD term_2 = new Term.ConstD(-0.7726);

        final Term mul = TermFactory.mul(term_1, term_2);
        assertEquals("Mul(3.09,-0.7726)", mul.toString());
        assertEquals(-2.387334, mul.evalD(null), 1e-8);
    }

    @Test
    public void testMod() {
        Term.ConstI term_1 = new Term.ConstI(14);
        Term.ConstI term_2 = new Term.ConstI(3);

        final Term mod = TermFactory.mod(term_1, term_2);
        assertEquals("Mod(14,3)", mod.toString());
        assertEquals(2, mod.evalI(null));
    }

    @Test
    public void testAbs() {
        Term.ConstD term_1 = new Term.ConstD(3.09);

        final Term abs = TermFactory.abs(term_1);
        assertEquals("abs(3.09)", abs.toString());
        assertEquals(3.09, abs.evalD(null), 1e-8);
    }

    @Test
    public void testSin() {
        Term.ConstD term_1 = new Term.ConstD(3.08);

        final Term sin = TermFactory.sin(term_1);
        assertEquals("sin(3.08)", sin.toString());
        assertEquals(0.06155371742991315, sin.evalD(null), 1e-8);
    }

    @Test
    public void testCos() {
        Term.ConstD term_1 = new Term.ConstD(3.07);

        final Term cos = TermFactory.cos(term_1);
        assertEquals("cos(3.07)", cos.toString());
        assertEquals(-0.9974383404070185, cos.evalD(null), 1e-8);
    }

    @Test
    public void testTan() {
        Term.ConstD term_1 = new Term.ConstD(3.06);

        final Term tan = TermFactory.tan(term_1);
        assertEquals("tan(3.06)", tan.toString());
        assertEquals(-0.0817742009756177, tan.evalD(null), 1e-8);
    }

    @Test
    public void testPow() {
        Term.ConstD term_1 = new Term.ConstD(3.1);
        Term.ConstD term_2 = new Term.ConstD(-0.7725);

        final Term pow = TermFactory.pow(term_1, term_2);
        assertEquals("pow(3.1,-0.7725)", pow.toString());
        assertEquals(0.4172756972632606, pow.evalD(null), 1e-8);
    }

    // @todo 2 tb/** test for cond

    @Test
    public void testInferType() {
        assertEquals(Term.TYPE_S, TermFactory.inferType(Term.TYPE_S, Term.TYPE_S));

        assertEquals(Term.TYPE_D, TermFactory.inferType(Term.TYPE_D, Term.TYPE_S));
        assertEquals(Term.TYPE_D, TermFactory.inferType(Term.TYPE_S, Term.TYPE_D));

        assertEquals(Term.TYPE_I, TermFactory.inferType(Term.TYPE_I, Term.TYPE_S));
        assertEquals(Term.TYPE_I, TermFactory.inferType(Term.TYPE_S, Term.TYPE_I));

        assertEquals(Term.TYPE_B, TermFactory.inferType(Term.TYPE_B, Term.TYPE_S));
        assertEquals(Term.TYPE_B, TermFactory.inferType(Term.TYPE_S, Term.TYPE_B));
    }
}

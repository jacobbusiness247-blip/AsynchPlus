package io.asyncplus.processor;

import com.sun.source.tree.BinaryTree;
import com.sun.source.tree.BlockTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.ExpressionStatementTree;
import com.sun.source.tree.AssignmentTree;
import com.sun.source.tree.CompoundAssignmentTree;
import com.sun.source.tree.EnhancedForLoopTree;
import com.sun.source.tree.ExpressionTree;
import com.sun.source.tree.ForLoopTree;
import com.sun.source.tree.IfTree;
import com.sun.source.tree.UnaryTree;
import com.sun.source.tree.VariableTree;
import com.sun.source.tree.WhileLoopTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.ImportTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.ParenthesizedTree;
import com.sun.source.tree.StatementTree;
import com.sun.source.tree.Tree;
import com.sun.source.util.SourcePositions;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreeScanner;
import com.sun.source.util.Trees;
import java.io.IOException;
import java.io.Writer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.annotation.processing.AbstractProcessor;
import javax.annotation.processing.RoundEnvironment;
import javax.annotation.processing.SupportedAnnotationTypes;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.TypeKind;
import javax.tools.Diagnostic;

/**
 * The AsyncPlus compiler step. For every class with {@code @Parallel} methods it generates
 * {@code <Class>Par}: the same methods, with independent calls rewritten into {@code Par}
 * parallel opportunities. The developer writes and tests the plain sequential method and calls
 * the generated one.
 *
 * <p>Rewrites (syntactic, on the method's own source):</p>
 * <ol>
 *   <li>{@code f(x) OP g(y)} for an arithmetic or bitwise operator: both calls become one
 *       opportunity. When both are the same {@code @Parallel} method of one argument returning
 *       {@code long}, the allocation-free form {@code Par.bothLong(Par::f, x, y, op)} is used.</li>
 *   <li>{@code h(..., f(x), ..., g(y), ...)}: the first two argument calls to {@code @Parallel}
 *       methods become one opportunity, then {@code h} is applied.</li>
 *   <li>Two consecutive statements that are calls to {@code @Parallel} methods.</li>
 * </ol>
 *
 * Calls inside a rewritten region are left as they are (they call the generated, parallel
 * method, so recursion is parallel at every level).
 */
@SupportedAnnotationTypes("io.asyncplus.Parallel")
public final class ParallelProcessor extends AbstractProcessor {
    @Override
    public SourceVersion getSupportedSourceVersion() {
        return SourceVersion.latestSupported();
    }

    @Override
    public boolean process(Set<? extends TypeElement> annotations, RoundEnvironment env) {
        Map<TypeElement, List<ExecutableElement>> byClass = new LinkedHashMap<>();
        for (TypeElement a : annotations) {
            for (Element e : env.getElementsAnnotatedWith(a)) {
                if (e.getKind() != ElementKind.METHOD || !e.getModifiers().contains(Modifier.STATIC)) {
                    processingEnv.getMessager().printMessage(Diagnostic.Kind.ERROR,
                            "@Parallel goes on static methods", e);
                    continue;
                }
                byClass.computeIfAbsent((TypeElement) e.getEnclosingElement(), k -> new ArrayList<>())
                        .add((ExecutableElement) e);
            }
        }
        for (var entry : byClass.entrySet()) {
            try {
                generate(entry.getKey(), entry.getValue());
            } catch (IOException | RuntimeException ex) {
                processingEnv.getMessager().printMessage(Diagnostic.Kind.ERROR,
                        "AsyncPlus compiler step failed: " + ex, entry.getKey());
            }
        }
        return true;
    }

    private record Edit(long start, long end, String text) {
    }

    private void generate(TypeElement cls, List<ExecutableElement> methods) throws IOException {
        Trees trees = Trees.instance(processingEnv);
        SourcePositions pos = trees.getSourcePositions();
        TreePath clsPath = trees.getPath(cls);
        CompilationUnitTree cu = clsPath.getCompilationUnit();
        String src = cu.getSourceFile().getCharContent(true).toString();
        String pkg = processingEnv.getElementUtils().getPackageOf(cls).getQualifiedName().toString();
        String orig = cls.getQualifiedName().toString();
        String parName = cls.getSimpleName() + "Par";

        Map<String, ExecutableElement> parallel = new HashMap<>();
        for (ExecutableElement m : methods) {
            parallel.put(m.getSimpleName().toString(), m);
        }
        Map<String, ExecutableElement> all = new HashMap<>();
        for (Element e : cls.getEnclosedElements()) {
            if (e.getKind() == ElementKind.METHOD) {
                all.putIfAbsent(e.getSimpleName().toString(), (ExecutableElement) e);
            }
        }

        StringBuilder out = new StringBuilder();
        if (!pkg.isEmpty()) {
            out.append("package ").append(pkg).append(";\n\n");
        }
        for (ImportTree imp : cu.getImports()) {
            out.append(src, (int) pos.getStartPosition(cu, imp), (int) pos.getEndPosition(cu, imp)).append('\n');
        }
        out.append("import static ").append(orig).append(".*;\n");
        out.append("import ").append(orig).append(".*;\n\n");
        out.append("/** Generated by the AsyncPlus compiler step from {@link ").append(cls.getSimpleName())
                .append("}: the same methods, with independent calls running in parallel. */\n");
        out.append("@javax.annotation.processing.Generated(\"io.asyncplus.processor.ParallelProcessor\")\n");
        out.append("public final class ").append(parName).append(" {\n    private ").append(parName)
                .append("() {\n    }\n\n");
        int rewrites = 0;
        for (ExecutableElement m : methods) {
            MethodTree mt = trees.getTree(m);
            List<Edit> edits = new ArrayList<>();
            int[] counter = {0};
            Rewriter rw = new Rewriter(cu, pos, src, parallel, all, parName, edits, counter,
                    m.getReturnType().getKind() == TypeKind.LONG);
            for (VariableTree prm : mt.getParameters()) {
                rw.varTypes.put(prm.getName().toString(), rw.text(prm.getType()));
            }
            new TreeScanner<Void, Void>() {
                @Override
                public Void visitVariable(VariableTree vt, Void x) {
                    rw.varTypes.putIfAbsent(vt.getName().toString(), rw.text(vt.getType()));
                    return super.visitVariable(vt, x);
                }
            }.scan(mt.getBody(), null);
            rw.scan(mt.getBody(), null);
            rewrites += edits.size();
            if (!edits.isEmpty() && !m.getModifiers().contains(Modifier.PRIVATE)) {
                // Sequential clone: deep inside a worker's stack of unpromoted opportunities, run the
                // original method (zero overhead). Thieves start with an empty stack, so every stolen
                // piece gets its own parallel budget again.
                StringBuilder args = new StringBuilder();
                for (var prm : m.getParameters()) {
                    args.append(args.length() == 0 ? "" : ", ").append(prm.getSimpleName());
                }
                String call = orig + "." + m.getSimpleName() + "(" + args + ")";
                String guard = m.getReturnType().getKind() == TypeKind.VOID
                        ? "if (io.asyncplus.Par.deep()) { " + call + "; return; } "
                        : "if (io.asyncplus.Par.deep()) { return " + call + "; } ";
                long at = pos.getStartPosition(cu, mt.getBody()) + 1;
                edits.add(new Edit(at, at, " " + guard));
            }
            // drop the annotation itself from the copy
            for (var ann : mt.getModifiers().getAnnotations()) {
                if (ann.getAnnotationType().toString().endsWith("Parallel")) {
                    edits.add(new Edit(pos.getStartPosition(cu, ann), pos.getEndPosition(cu, ann), ""));
                }
            }
            long start = pos.getStartPosition(cu, mt);
            long end = pos.getEndPosition(cu, mt);
            String text = apply(src, start, end, edits);
            if (!text.contains("public ")) {
                text = "public " + text.stripLeading();
            }
            out.append("    ").append(text.strip()).append("\n\n");
        }
        out.append("}\n");
        try (Writer w = processingEnv.getFiler().createSourceFile((pkg.isEmpty() ? "" : pkg + ".") + parName, cls)
                .openWriter()) {
            w.write(out.toString());
        }
        processingEnv.getMessager().printMessage(Diagnostic.Kind.NOTE,
                "AsyncPlus: generated " + parName + " with " + rewrites + " parallel opportunities", cls);
    }

    private static String apply(String src, long start, long end, List<Edit> edits) {
        edits.sort(Comparator.comparingLong(Edit::start).reversed());
        StringBuilder b = new StringBuilder(src.substring((int) start, (int) end));
        long lastStart = Long.MAX_VALUE;
        for (Edit e : edits) {
            if (e.end > lastStart) {
                continue; // overlaps an edit already applied
            }
            b.replace((int) (e.start - start), (int) (e.end - start), e.text);
            lastStart = e.start;
        }
        return b.toString();
    }

    /** Finds the three patterns; does not look inside a region it has rewritten. */
    private static final class Rewriter extends TreeScanner<Void, Void> {
        private final CompilationUnitTree cu;
        private final SourcePositions pos;
        private final String src;
        private final Map<String, ExecutableElement> parallel;
        private final Map<String, ExecutableElement> all;
        private final String parName;
        private final List<Edit> edits;
        private final int[] counter;
        private final boolean methodReturnsLong;
        /** Declared types of the method's parameters and locals, by name (first declaration wins). */
        final Map<String, String> varTypes = new HashMap<>();

        Rewriter(CompilationUnitTree cu, SourcePositions pos, String src, Map<String, ExecutableElement> parallel,
                 Map<String, ExecutableElement> all, String parName, List<Edit> edits, int[] counter,
                 boolean methodReturnsLong) {
            this.methodReturnsLong = methodReturnsLong;
            this.cu = cu;
            this.pos = pos;
            this.src = src;
            this.parallel = parallel;
            this.all = all;
            this.parName = parName;
            this.edits = edits;
            this.counter = counter;
        }

        private String text(Tree t) {
            return src.substring((int) pos.getStartPosition(cu, t), (int) pos.getEndPosition(cu, t));
        }

        private static ExpressionTree unparen(ExpressionTree e) {
            while (e instanceof ParenthesizedTree p) {
                e = p.getExpression();
            }
            return e;
        }

        /** The @Parallel method a call invokes (by simple name), or null. */
        private ExecutableElement parallelCallee(ExpressionTree e) {
            if (unparen(e) instanceof MethodInvocationTree mi && mi.getMethodSelect() instanceof IdentifierTree id) {
                return parallel.get(id.getName().toString());
            }
            return null;
        }

        private boolean returnsLong(ExecutableElement m) {
            return m != null && m.getReturnType().getKind() == TypeKind.LONG;
        }

        private String op(Tree.Kind k) {
            return switch (k) {
                case PLUS -> "+";
                case MINUS -> "-";
                case MULTIPLY -> "*";
                case DIVIDE -> "/";
                case REMAINDER -> "%";
                case AND -> "&";
                case OR -> "|";
                case XOR -> "^";
                default -> null;
            };
        }

        @Override
        public Void visitBinary(BinaryTree t, Void v) {
            String op = op(t.getKind());
            ExecutableElement a = parallelCallee(t.getLeftOperand());
            ExecutableElement b = parallelCallee(t.getRightOperand());
            if (op == null || a == null || b == null) {
                return super.visitBinary(t, v);
            }
            int n = counter[0]++;
            String x = "a$" + n;
            String y = "b$" + n;
            MethodInvocationTree l = (MethodInvocationTree) unparen(t.getLeftOperand());
            MethodInvocationTree r = (MethodInvocationTree) unparen(t.getRightOperand());
            String repl;
            if (a == b && returnsLong(a) && a.getParameters().size() == 1) {
                repl = "io.asyncplus.Par.bothLong(" + parName + "::" + a.getSimpleName() + ", "
                        + text(l.getArguments().get(0)) + ", " + text(r.getArguments().get(0)) + ", (" + x + ", " + y
                        + ") -> " + x + " " + op + " " + y + ")";
            } else if (returnsLong(a) && returnsLong(b)) {
                repl = "io.asyncplus.Par.bothLong(() -> " + text(l) + ", () -> " + text(r) + ", (" + x + ", " + y
                        + ") -> " + x + " " + op + " " + y + ")";
            } else {
                repl = "io.asyncplus.Par.both(() -> " + text(l) + ", () -> " + text(r) + ", (" + x + ", " + y
                        + ") -> " + x + " " + op + " " + y + ")";
            }
            edits.add(new Edit(pos.getStartPosition(cu, t), pos.getEndPosition(cu, t), "(" + repl + ")"));
            return null;
        }

        @Override
        public Void visitMethodInvocation(MethodInvocationTree t, Void v) {
            List<? extends ExpressionTree> args = t.getArguments();
            int i = -1;
            int j = -1;
            for (int k = 0; k < args.size(); k++) {
                if (parallelCallee(args.get(k)) != null) {
                    if (i < 0) {
                        i = k;
                    } else {
                        j = k;
                        break;
                    }
                }
            }
            if (j < 0) {
                return super.visitMethodInvocation(t, v);
            }
            int n = counter[0]++;
            String x = "a$" + n;
            String y = "b$" + n;
            StringBuilder call = new StringBuilder(text(t.getMethodSelect())).append('(');
            for (int k = 0; k < args.size(); k++) {
                call.append(k == 0 ? "" : ", ").append(k == i ? x : k == j ? y : text(args.get(k)));
            }
            call.append(')');
            ExecutableElement a = parallelCallee(args.get(i));
            ExecutableElement b = parallelCallee(args.get(j));
            ExecutableElement outer = t.getMethodSelect() instanceof IdentifierTree id
                    ? all.get(id.getName().toString()) : null;
            // A call we cannot resolve without type attribution (e.g. Other.combine(...)) is
            // treated as long when the enclosing method returns long; a wrong guess is a
            // compile error in the generated class, never wrong behaviour.
            boolean outerLong = returnsLong(outer) || (outer == null && methodReturnsLong);
            String repl;
            if (a == b && returnsLong(a) && outerLong && a.getParameters().size() == 1) {
                MethodInvocationTree ai = (MethodInvocationTree) unparen(args.get(i));
                MethodInvocationTree bj = (MethodInvocationTree) unparen(args.get(j));
                repl = "io.asyncplus.Par.bothLong(" + parName + "::" + a.getSimpleName() + ", "
                        + text(ai.getArguments().get(0)) + ", " + text(bj.getArguments().get(0)) + ", (" + x + ", " + y
                        + ") -> " + call + ")";
            } else if (returnsLong(a) && returnsLong(b) && outerLong) {
                repl = "io.asyncplus.Par.bothLong(() -> " + text(args.get(i)) + ", () -> " + text(args.get(j))
                        + ", (" + x + ", " + y + ") -> " + call + ")";
            } else {
                repl = "io.asyncplus.Par.both(() -> " + text(args.get(i)) + ", () -> " + text(args.get(j))
                        + ", (" + x + ", " + y + ") -> " + call + ")";
            }
            edits.add(new Edit(pos.getStartPosition(cu, t), pos.getEndPosition(cu, t), repl));
            return null;
        }

        /** True if the subtree calls a @Parallel method. */
        private boolean callsParallel(Tree t) {
            boolean[] found = {false};
            new TreeScanner<Void, Void>() {
                @Override
                public Void visitMethodInvocation(MethodInvocationTree mi, Void v) {
                    if (mi.getMethodSelect() instanceof IdentifierTree id && parallel.containsKey(id.getName().toString())) {
                        found[0] = true;
                    }
                    return super.visitMethodInvocation(mi, v);
                }
            }.scan(t, null);
            return found[0];
        }

        /** True if the subtree assigns anything (other than declaring new locals). */
        private static boolean assigns(Tree t) {
            boolean[] found = {false};
            new TreeScanner<Void, Void>() {
                @Override
                public Void visitAssignment(AssignmentTree a, Void v) {
                    found[0] = true;
                    return null;
                }

                @Override
                public Void visitCompoundAssignment(CompoundAssignmentTree a, Void v) {
                    found[0] = true;
                    return null;
                }

                @Override
                public Void visitUnary(UnaryTree u, Void v) {
                    switch (u.getKind()) {
                        case PREFIX_INCREMENT, POSTFIX_INCREMENT, PREFIX_DECREMENT, POSTFIX_DECREMENT -> found[0] = true;
                        default -> {
                        }
                    }
                    return super.visitUnary(u, v);
                }
            }.scan(t, null);
            return found[0];
        }

        /**
         * {@code for (int i = A; i < B; i++) { locals...; [if (C)] acc += E; }} where E calls a
         * {@code @Parallel} method and nothing else is assigned: every iteration becomes a
         * parallel opportunity, {@code acc += Par.sumLong(A, B, i -> ...)}.
         */
        @Override
        public Void visitForLoop(ForLoopTree t, Void v) {
            String repl = loopRewrite(t);
            if (repl == null) {
                return super.visitForLoop(t, v);
            }
            edits.add(new Edit(pos.getStartPosition(cu, t), pos.getEndPosition(cu, t), repl));
            return null;
        }

        private String loopRewrite(ForLoopTree t) {
            if (t.getInitializer().size() != 1 || !(t.getInitializer().get(0) instanceof VariableTree init)
                    || init.getInitializer() == null || t.getUpdate().size() != 1 || t.getCondition() == null) {
                return null;
            }
            String i = init.getName().toString();
            if (!(t.getCondition() instanceof BinaryTree cond) || cond.getKind() != Tree.Kind.LESS_THAN
                    || !(cond.getLeftOperand() instanceof IdentifierTree ci) || !ci.getName().contentEquals(i)) {
                return null;
            }
            ExpressionTree upd = t.getUpdate().get(0).getExpression();
            if (!(upd instanceof UnaryTree u && (u.getKind() == Tree.Kind.POSTFIX_INCREMENT
                    || u.getKind() == Tree.Kind.PREFIX_INCREMENT) && u.getExpression() instanceof IdentifierTree ui
                    && ui.getName().contentEquals(i))) {
                return null;
            }
            List<StatementTree> body = new ArrayList<>();
            if (t.getStatement() instanceof BlockTree b) {
                body.addAll(b.getStatements());
            } else {
                body.add(t.getStatement());
            }
            if (body.isEmpty()) {
                return null;
            }
            return loopBody(body, text(init.getInitializer()), text(cond.getRightOperand()), i, "");
        }

        /**
         * The shared part of the loop patterns. The body is {@code locals...; [if (C)] S;} where S
         * is {@code acc += E} (E calls a {@code @Parallel} method) or a call statement to a
         * {@code @Parallel} method (a parallel for-each). Nothing else may be assigned.
         * {@code prefix} declares the loop variable inside the lambda, for for-each loops.
         */
        private String loopBody(List<StatementTree> body, String lo, String hi, String i, String prefix) {
            if (body.isEmpty()) {
                return null;
            }
            StringBuilder locals = new StringBuilder(prefix);
            for (int k = 0; k < body.size() - 1; k++) {
                if (!(body.get(k) instanceof VariableTree local) || local.getInitializer() == null
                        || assigns(local.getInitializer())) {
                    return null;
                }
                locals.append(text(local)).append(' ');
            }
            StatementTree last = body.get(body.size() - 1);
            String guard = null;
            if (last instanceof IfTree it && it.getElseStatement() == null) {
                guard = text(it.getCondition());
                if (assigns(it.getCondition())) {
                    return null;
                }
                last = it.getThenStatement() instanceof BlockTree tb && tb.getStatements().size() == 1
                        ? tb.getStatements().get(0) : it.getThenStatement();
            }
            if (!(last instanceof ExpressionStatementTree es)) {
                return null;
            }
            if (es.getExpression() instanceof MethodInvocationTree call && parallelCallee(call) != null
                    && !assigns(call)) {
                // parallel for-each: every iteration's call is an opportunity
                String run = guard == null ? text(call) + "; " : "if (" + guard + ") { " + text(call) + "; } ";
                return "io.asyncplus.Par.sumLong(" + lo + ", " + hi + ", " + i + " -> { " + locals + run
                        + "return 0L; });";
            }
            if (!(es.getExpression() instanceof CompoundAssignmentTree ca)
                    || ca.getKind() != Tree.Kind.PLUS_ASSIGNMENT || !(ca.getVariable() instanceof IdentifierTree acc)
                    || assigns(ca.getExpression()) || !callsParallel(ca.getExpression())
                    || mentions(ca.getExpression(), acc.getName().toString())) {
                return null;
            }
            String value = "(long) (" + text(ca.getExpression()) + ")";
            String result = guard == null ? value : "(" + guard + ") ? " + value + " : 0L";
            return acc.getName() + " += io.asyncplus.Par.sumLong(" + lo + ", " + hi + ", " + i + " -> { " + locals
                    + "return " + result + "; });";
        }

        /**
         * {@code for (T x : arr) ...} and {@code for (T x : list) ...} over a local or parameter
         * declared as an array or a {@code List}: the same as the indexed loop.
         */
        @Override
        public Void visitEnhancedForLoop(EnhancedForLoopTree t, Void v) {
            String repl = forEachRewrite(t);
            if (repl == null) {
                return super.visitEnhancedForLoop(t, v);
            }
            edits.add(new Edit(pos.getStartPosition(cu, t), pos.getEndPosition(cu, t), repl));
            return null;
        }

        private String forEachRewrite(EnhancedForLoopTree t) {
            if (!(t.getExpression() instanceof IdentifierTree src)) {
                return null;
            }
            String type = varTypes.get(src.getName().toString());
            if (type == null || "var".equals(text(t.getVariable().getType()))) {
                return null;
            }
            String name = src.getName().toString();
            int n = counter[0]++;
            String i = "i$" + n;
            String element;
            String size;
            if (type.endsWith("[]")) {
                element = name + "[" + i + "]";
                size = name + ".length";
            } else if (type.matches("(java\\.util\\.)?(List|ArrayList)(<.*>)?")) {
                element = name + ".get(" + i + ")";
                size = name + ".size()";
            } else {
                return null;
            }
            List<StatementTree> body = new ArrayList<>();
            if (t.getStatement() instanceof BlockTree b) {
                body.addAll(b.getStatements());
            } else {
                body.add(t.getStatement());
            }
            String prefix = text(t.getVariable().getType()) + " " + t.getVariable().getName() + " = " + element + "; ";
            return loopBody(body, "0", size, i, prefix);
        }

        /**
         * {@code while (C) { T x = ..; v -= ..; acc += E; }}: a loop whose header statements walk
         * some state (here {@code v}) and whose last statement adds up a {@code @Parallel} call
         * that does not read that state. The walk runs first, sequentially, recording each
         * iteration's locals; then all iterations run as one self-splitting {@code Par.sumLong}.
         * The classic bitmask loop {@code while (avail != 0) { int bit = avail & -avail; ... }}
         * has this shape.
         */
        @Override
        public Void visitWhileLoop(WhileLoopTree t, Void v) {
            String repl = whileRewrite(t);
            if (repl == null) {
                return super.visitWhileLoop(t, v);
            }
            edits.add(new Edit(pos.getStartPosition(cu, t), pos.getEndPosition(cu, t), repl));
            return null;
        }

        private String whileRewrite(WhileLoopTree t) {
            if (!(t.getStatement() instanceof BlockTree b) || b.getStatements().size() < 2) {
                return null;
            }
            List<? extends StatementTree> body = b.getStatements();
            StatementTree last = body.get(body.size() - 1);
            if (!(last instanceof ExpressionStatementTree es) || !(es.getExpression() instanceof CompoundAssignmentTree ca)
                    || ca.getKind() != Tree.Kind.PLUS_ASSIGNMENT || !(ca.getVariable() instanceof IdentifierTree acc)
                    || assigns(ca.getExpression()) || !callsParallel(ca.getExpression())
                    || callsParallel(t.getCondition())) {
                return null;
            }
            List<VariableTree> locals = new ArrayList<>();
            List<String> walked = new ArrayList<>(); // loop state changed by the header statements
            for (int k = 0; k < body.size() - 1; k++) {
                StatementTree st = body.get(k);
                if (callsParallel(st)) {
                    return null;
                }
                if (st instanceof VariableTree local && local.getInitializer() != null
                        && !"var".equals(text(local.getType()))) {
                    locals.add(local);
                } else if (st instanceof ExpressionStatementTree e) {
                    ExpressionTree x = e.getExpression();
                    ExpressionTree target = x instanceof AssignmentTree a ? a.getVariable()
                            : x instanceof CompoundAssignmentTree c ? c.getVariable()
                            : x instanceof UnaryTree u ? u.getExpression() : null;
                    if (!(target instanceof IdentifierTree id) || id.getName().contentEquals(acc.getName())) {
                        return null;
                    }
                    walked.add(id.getName().toString());
                } else {
                    return null;
                }
            }
            for (String w : walked) {
                if (mentions(ca.getExpression(), w)) {
                    return null;
                }
            }
            if (mentions(ca.getExpression(), acc.getName().toString())) {
                return null;
            }
            int n = counter[0]++;
            String cnt = "n$" + n;
            StringBuilder pre = new StringBuilder("{ int " + cnt + " = 0; ");
            StringBuilder record = new StringBuilder();
            StringBuilder grow = new StringBuilder();
            StringBuilder freeze = new StringBuilder();
            StringBuilder unpack = new StringBuilder();
            for (int k = 0; k < locals.size(); k++) {
                VariableTree l = locals.get(k);
                String type = text(l.getType());
                boolean prim = l.getType().getKind() == Tree.Kind.PRIMITIVE_TYPE;
                String arr = prim ? type + "[]" : "Object[]";
                String a = "v" + k + "$" + n;
                pre.append(arr).append(' ').append(a).append(" = new ").append(prim ? type : "Object").append("[8]; ");
                grow.append(a).append(" = java.util.Arrays.copyOf(").append(a).append(", ").append(cnt).append(" * 2); ");
                record.append(a).append('[').append(cnt).append("] = ").append(l.getName()).append("; ");
                freeze.append("final ").append(arr).append(" f").append(k).append('$').append(n).append(" = ").append(a).append("; ");
                unpack.append(type).append(' ').append(l.getName()).append(" = ").append(prim ? "" : "(" + type + ") ")
                        .append('f').append(k).append('$').append(n).append("[j$").append(n).append("]; ");
            }
            StringBuilder header = new StringBuilder();
            for (int k = 0; k < body.size() - 1; k++) {
                header.append(text(body.get(k))).append(' ');
            }
            String grower = locals.isEmpty() ? "" : "if (" + cnt + " == v0$" + n + ".length) { " + grow + "} ";
            return pre + "while " + text(t.getCondition()) + " { " + header + grower + record + cnt + "++; } "
                    + freeze + "final int c$" + n + " = " + cnt + "; "
                    + acc.getName() + " += io.asyncplus.Par.sumLong(0, c$" + n + ", j$" + n + " -> { " + unpack
                    + "return (long) (" + text(ca.getExpression()) + "); }); }";
        }

        /**
         * Two independent local declarations, {@code T a = f(..); U b = g(..);}, where both
         * initializers call {@code @Parallel} methods and g's does not read {@code a}: f runs here
         * while g is a parallel opportunity, and its result comes back through a one-slot array.
         */
        private boolean localPair(StatementTree s1, StatementTree s2) {
            if (!(s1 instanceof VariableTree a) || !(s2 instanceof VariableTree b) || a.getInitializer() == null
                    || b.getInitializer() == null || parallelCallee(a.getInitializer()) == null
                    || parallelCallee(b.getInitializer()) == null || assigns(a.getInitializer())
                    || assigns(b.getInitializer()) || mentions(b.getInitializer(), a.getName().toString())
                    || a.getType().getKind() == Tree.Kind.VARIABLE || "var".equals(text(a.getType()))
                    || "var".equals(text(b.getType()))) {
                return false;
            }
            int n = counter[0]++;
            String r = "r$" + n;
            String ta = text(a.getType());
            String tb = text(b.getType());
            boolean primB = b.getType().getKind() == Tree.Kind.PRIMITIVE_TYPE;
            String slot = primB ? tb + "[] " + r + " = new " + tb + "[1]; " : "Object[] " + r + " = new Object[1]; ";
            String read = primB ? r + "[0]" : "(" + tb + ") " + r + "[0]";
            String first;
            if ("long".equals(ta)) {
                first = "io.asyncplus.Par.bothLong(() -> " + text(a.getInitializer()) + ", () -> { " + r + "[0] = "
                        + text(b.getInitializer()) + "; return 0L; }, (x$" + n + ", y$" + n + ") -> x$" + n + ")";
            } else {
                first = "io.asyncplus.Par.both(() -> " + text(a.getInitializer()) + ", () -> { " + r + "[0] = "
                        + text(b.getInitializer()) + "; return null; }, (x$" + n + ", y$" + n + ") -> x$" + n + ")";
            }
            String repl = slot + ta + " " + a.getName() + " = " + first + "; "
                    + (primB ? "" : "@SuppressWarnings(\"unchecked\") ") + tb + " " + b.getName() + " = " + read + ";";
            edits.add(new Edit(pos.getStartPosition(cu, s1), pos.getEndPosition(cu, s2), repl));
            return true;
        }

        /** True if {@code s} is {@code T x = f(..);} with f a {@code @Parallel} method and no side effects. */
        private boolean parallelLocal(StatementTree s) {
            return s instanceof VariableTree vt && vt.getInitializer() != null
                    && parallelCallee(vt.getInitializer()) != null && !assigns(vt.getInitializer())
                    && !"var".equals(text(vt.getType()));
        }

        private int groupSize(List<? extends StatementTree> st, int k) {
            int end = k;
            List<String> names = new ArrayList<>();
            while (end < st.size() && parallelLocal(st.get(end))) {
                VariableTree vt = (VariableTree) st.get(end);
                for (String nm : names) {
                    if (mentions(vt.getInitializer(), nm)) {
                        return end - k;
                    }
                }
                names.add(vt.getName().toString());
                end++;
            }
            return end - k;
        }

        /**
         * Three or more consecutive independent local declarations, each initialized by a
         * {@code @Parallel} call that reads none of the earlier ones (for example the seven
         * products of Strassen's algorithm): all of them become opportunities in a balanced tree
         * of {@code Par.both}. Returns how many statements were rewritten, or 0.
         */
        private int localGroup(List<? extends StatementTree> st, int k) {
            int size = groupSize(st, k);
            if (size < 3) {
                return 0;
            }
            int n = counter[0]++;
            StringBuilder slots = new StringBuilder();
            StringBuilder reads = new StringBuilder();
            List<String> thunks = new ArrayList<>();
            for (int j = 0; j < size; j++) {
                VariableTree vt = (VariableTree) st.get(k + j);
                String type = text(vt.getType());
                boolean prim = vt.getType().getKind() == Tree.Kind.PRIMITIVE_TYPE;
                String slot = "s" + j + "$" + n;
                slots.append(prim ? type + "[] " + slot + " = new " + type + "[1]; "
                        : "Object[] " + slot + " = new Object[1]; ");
                thunks.add("() -> { " + slot + "[0] = " + text(vt.getInitializer()) + "; return null; }");
                reads.append(prim ? "" : "@SuppressWarnings(\"unchecked\") ").append(type).append(' ')
                        .append(vt.getName()).append(" = ").append(prim ? "" : "(" + type + ") ").append(slot)
                        .append("[0]; ");
            }
            int[] lam = {0};
            String tree = bothTree(thunks, 0, size, n, lam);
            String repl = slots + tree + "; " + reads;
            edits.add(new Edit(pos.getStartPosition(cu, st.get(k)), pos.getEndPosition(cu, st.get(k + size - 1)),
                    repl.strip()));
            return size;
        }

        /** {@code Par.both} over thunks [lo, hi), as a statement-level expression. */
        private static String bothTree(List<String> thunks, int lo, int hi, int n, int[] lam) {
            int mid = (lo + hi) >>> 1;
            String a = mid - lo == 1 ? thunks.get(lo) : "() -> " + bothTree(thunks, lo, mid, n, lam);
            String b = hi - mid == 1 ? thunks.get(mid) : "() -> " + bothTree(thunks, mid, hi, n, lam);
            int id = lam[0]++;
            return "io.asyncplus.Par.both(" + a + ", " + b + ", (p" + id + "$" + n + ", q" + id + "$" + n + ") -> null)";
        }

        private static boolean mentions(Tree t, String name) {
            boolean[] found = {false};
            new TreeScanner<Void, Void>() {
                @Override
                public Void visitIdentifier(IdentifierTree id, Void v) {
                    if (id.getName().contentEquals(name)) {
                        found[0] = true;
                    }
                    return null;
                }
            }.scan(t, null);
            return found[0];
        }

        @Override
        public Void visitBlock(BlockTree t, Void v) {
            List<? extends StatementTree> st = t.getStatements();
            for (int k = 0; k + 1 < st.size(); k++) {
                if (st.get(k) instanceof ExpressionStatementTree s1 && st.get(k + 1) instanceof ExpressionStatementTree s2
                        && parallelCallee(s1.getExpression()) != null && parallelCallee(s2.getExpression()) != null) {
                    int n = counter[0]++;
                    String repl = "io.asyncplus.Par.both(() -> { " + text(s1.getExpression()) + "; return null; }, () -> { "
                            + text(s2.getExpression()) + "; return null; }, (a$" + n + ", b$" + n + ") -> null);";
                    edits.add(new Edit(pos.getStartPosition(cu, s1), pos.getEndPosition(cu, s2), repl));
                    k++;
                } else if (localGroup(st, k) > 0) {
                    k += localGroup(st, k) - 1;
                } else if (localPair(st.get(k), st.get(k + 1))) {
                    k++;
                } else {
                    scan(st.get(k), v);
                }
            }
            if (!st.isEmpty()) {
                StatementTree lastSt = st.get(st.size() - 1);
                boolean covered = edits.stream().anyMatch(e -> e.end >= pos.getEndPosition(cu, lastSt)
                        && e.start <= pos.getStartPosition(cu, lastSt));
                if (!covered) {
                    scan(lastSt, v);
                }
            }
            return null;
        }
    }
}

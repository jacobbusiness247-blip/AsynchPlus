package io.asyncplus.processor;

import com.sun.source.tree.BinaryTree;
import com.sun.source.tree.BlockTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.ExpressionStatementTree;
import com.sun.source.tree.ExpressionTree;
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
            new Rewriter(cu, pos, src, parallel, all, parName, edits, counter, m.getReturnType().getKind() == TypeKind.LONG)
                    .scan(mt.getBody(), null);
            rewrites += edits.size();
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

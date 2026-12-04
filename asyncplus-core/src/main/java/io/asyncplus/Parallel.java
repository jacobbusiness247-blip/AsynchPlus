package io.asyncplus;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a plain, sequential static method for the AsyncPlus compiler step. The annotation
 * processor in {@code asyncplus-processor} generates a class {@code <Class>Par} with the same
 * method, in which independent calls run as {@link Par} parallel opportunities:
 *
 * <ul>
 *   <li>{@code f(x) + f(y)} and other binary operators on two calls;</li>
 *   <li>a call whose arguments include two calls, such as {@code combine(op, eval(l), eval(r))};</li>
 *   <li>two consecutive call statements, such as {@code sort(lo, mid); sort(mid, hi);}.</li>
 * </ul>
 *
 * The contract: the annotated method, and everything it calls, must not write shared mutable
 * state, because either side of a parallel opportunity may run on another core. Members of the
 * class that the method uses must not be private (the generated class calls them).
 */
@Retention(RetentionPolicy.SOURCE)
@Target(ElementType.METHOD)
public @interface Parallel {
}

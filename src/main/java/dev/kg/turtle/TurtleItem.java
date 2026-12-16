package dev.kg.turtle;

/** One item of a parsed Turtle document: trivia, a directive, or a statement. */
public sealed interface TurtleItem permits Trivia, Directive, Statement {
}

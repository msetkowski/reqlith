/*
 * SpecTest 0.5 - ANTLR 4 lexer
 *
 * Target-agnostic: no embedded actions or predicates, so the same
 * grammar works with the Java target (Kotlin/JVM) and with the
 * antlr-kotlin target (Kotlin Multiplatform).
 *
 * Input must be preprocessed first (P1-P4 in SpecTest_MVP_0.5.txt):
 * CRLF -> LF, final LF appended, blank and comment-only lines removed.
 *
 * Indentation: a line break and the next line's indentation form
 * ONE token (NL, NL1, NL2). Any other indentation is BAD_INDENT,
 * which no parser rule accepts.
 *
 * Free text (intent lines, when-actions) is lexed in dedicated modes,
 * so "#", keywords and operators inside it are ordinary text.
 *
 * Reqlith: trailing comments go to the HIDDEN channel instead of being
 * skipped. The parser never sees them either way, but the formatter can
 * keep the notes on table rows.
 *
 * Reqlith: natural language. Rule statements, given and expect lines,
 * checks and if / then / else parts may be sentences. Lines that do not
 * parse as formal SpecTest are marked before lexing (see NaturalLanguage)
 * with U+E000, which starts a TEXT token running to the end of the line.
 * Column titles of a cases table may be words too: U+E001 starts a
 * CELL_TEXT token running to the next "|".
 */
lexer grammar SpecTestLexer;

// ------------------------------------------------------------------
// Natural language (marked before lexing, see the header)
// ------------------------------------------------------------------
TEXT      : '\uE000' ~[\n]* ;
CELL_TEXT : '\uE001' ~[|\n]* ;

// ------------------------------------------------------------------
// Line breaks with indentation
// ------------------------------------------------------------------
NL2        : '\n    ' ;
NL1        : '\n  ' ;
NL         : '\n' ;
BAD_INDENT : '\n' ( ' ' | '   ' | '     ' ' '* ) ;

// ------------------------------------------------------------------
// Section headers that open free-text modes
// ------------------------------------------------------------------
INTENT : 'intent:' -> pushMode(INTENT_HEAD) ;
WHEN   : 'when:'   -> pushMode(WHEN_HEAD) ;

GIVEN  : 'given:' ;
EXPECT : 'expect:' ;
CASES  : 'cases:' ;

// ------------------------------------------------------------------
// Contextual keywords (also allowed as identifiers by the parser)
// ------------------------------------------------------------------
SPEC    : 'spec' ;
VERSION : 'version' ;
RULE    : 'rule' ;
EXAMPLE : 'example' ;
PROBE   : 'probe' ;
COVERS  : 'covers' ;
VARY    : 'vary' ;
CHECK   : 'check' ;
RULES   : 'rules' ;

// ------------------------------------------------------------------
// Reserved keywords (never identifiers or units)
// ------------------------------------------------------------------
TRUE      : 'true' ;
FALSE     : 'false' ;
NULL      : 'null' ;
AND       : 'and' ;
OR        : 'or' ;
NOT       : 'not' ;
IN        : 'in' ;
EXISTS    : 'exists' ;
MISSING   : 'missing' ;
CHANGED   : 'changed' ;
UNCHANGED : 'unchanged' ;
IF        : 'if' ;
THEN      : 'then' ;
ELSE      : 'else' ;
WITHIN    : 'within' ;
FROM      : 'from' ;
TO        : 'to' ;
STEP      : 'step' ;
AROUND    : 'around' ;
BY        : 'by' ;

// ------------------------------------------------------------------
// Operators and punctuation
// ------------------------------------------------------------------
EQ      : '==' ;
NEQ     : '!=' ;
GE      : '>=' ;
LE      : '<=' ;
GT      : '>' ;
LT      : '<' ;
ASSIGN  : '=' ;
PLUS    : '+' ;
MINUS   : '-' ;
STAR    : '*' ;
SLASH   : '/' ;
PERCENT : '%' ;
DPIPE   : '||' ;
PIPE    : '|' ;
LPAREN  : '(' ;
RPAREN  : ')' ;
LBRACK  : '[' ;
RBRACK  : ']' ;
COMMA   : ',' ;
COLON   : ':' ;

// ------------------------------------------------------------------
// Literals
// ------------------------------------------------------------------
STRING
    : '"' ( ~["\\\t\r\n] | '\\' ["\\nrt] | '\\u' HEX HEX HEX HEX )* '"'
    ;

VERSION3 : INT '.' INT '.' INT ;
NUMBER   : '-'? INT ( '.' [0-9]+ )? ;

// ------------------------------------------------------------------
// Names. Order matters when two rules match the same length:
// the rule listed first wins.
// ------------------------------------------------------------------
IDENT      : IDF ;                       // order, user_id, userId, in-progress
PATH       : SEG ( '.' SEG )* ;          // order.items[0].price, items[*]
SYMBOL     : [A-Z] [A-Z0-9_]* ;          // GOLD, EUR, NEW_ORDER
REQID      : [A-Z] [A-Z0-9_]* ( [-.] [A-Z0-9_]+ )+ ;  // REQ-101, US-12.3
MIXED_WORD : [A-Z] [a-zA-Z]* ;           // Hz, Pa (units)
UNIT_PATH  : [a-zA-Z]+ ( '/' [a-zA-Z]+ )+ ;  // km/h, m/s

// ------------------------------------------------------------------
// Whitespace and comments
// ------------------------------------------------------------------
WS      : ' '+ -> skip ;
COMMENT : '#' ~[\n]* -> channel(HIDDEN) ;
TAB     : '\t' ;          // never accepted; reported as a syntax error

fragment INT : '0' | [1-9] [0-9]* ;
fragment HEX : [0-9a-fA-F] ;
fragment IDF : [a-z] [a-zA-Z0-9]* ( [-_] [a-zA-Z0-9]+ )* ;
fragment SEG : IDF ( '[' ( [0-9]+ | '*' ) ']' )* ;

// ==================================================================
// intent:  (lines at indent 1)
// ==================================================================
mode INTENT_HEAD;
IH_WS      : ' '+ -> skip ;
IH_COMMENT : '#' ~[\n]* -> type(COMMENT), channel(HIDDEN) ;
IH_NL1     : '\n  ' -> type(NL1), mode(INTENT_LINE) ;

mode INTENT_LINE;
IL_TEXT    : ~[ \t\n] ~[\t\n]* -> type(FREE_TEXT), mode(INTENT_END) ;

mode INTENT_END;
IE_NL1     : '\n  ' -> type(NL1), mode(INTENT_LINE) ;
IE_NL      : '\n'   -> type(NL), popMode ;

// ==================================================================
// when:  (action lines at indent 2)
// ==================================================================
mode WHEN_HEAD;
WH_WS      : ' '+ -> skip ;
WH_COMMENT : '#' ~[\n]* -> type(COMMENT), channel(HIDDEN) ;
WH_NL2     : '\n    ' -> type(NL2), mode(ACTION_LINE) ;

mode ACTION_LINE;
FREE_TEXT  : ~[ \t\n] ~[\t\n]* -> mode(ACTION_END) ;

mode ACTION_END;
AE_NL2     : '\n    ' -> type(NL2), mode(ACTION_LINE) ;
AE_NL1     : '\n  '   -> type(NL1), popMode ;
AE_NL      : '\n'     -> type(NL), popMode ;

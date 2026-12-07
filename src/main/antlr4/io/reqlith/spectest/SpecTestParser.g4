/*
 * SpecTest 0.5 - ANTLR 4 parser
 *
 * Every NL / NL1 / NL2 token carries the indentation of the line that
 * FOLLOWS it, so a statement at indent 1 is written "NL1 statement".
 * Every top-level section ends with NL (the break before column 0,
 * or the final LF guaranteed by preprocessing).
 *
 * Static semantics S1-S11 (SpecTest_MVP_0.5.txt) are checked on the
 * parse tree, not here.
 */
parser grammar SpecTestParser;

options { tokenVocab = SpecTestLexer; }

// ==================================================================
// Document
// ==================================================================
document
    : specDeclaration intentSection? bodyElement+ EOF
    ;

bodyElement
    : ruleSection
    | exampleSection
    | probeSection
    ;

specDeclaration
    : SPEC STRING ( VERSION versionNumber )? NL
    ;

versionNumber
    : NUMBER          // 0.5
    | VERSION3        // 0.5.1
    ;

intentSection
    : INTENT ( NL1 FREE_TEXT )+ NL
    ;

// ==================================================================
// Traceability
// ==================================================================
traceClause
    : COVERS traceRef ( COMMA traceRef )*
    ;

traceRef
    : REQID           // REQ-101
    | SYMBOL          // REQ101
    | identifier      // name of a rule
    ;

// ==================================================================
// Sections
// ==================================================================
ruleSection
    : RULE identifier traceClause? COLON statementL1+ NL
    ;

exampleSection
    : EXAMPLE STRING traceClause? COLON
      givenBlock? whenBlock ( expectBlock | casesBlock )
      NL
    ;

probeSection
    : PROBE identifier traceClause? COLON
      givenBlock? whenBlock?
      varyInstruction+
      checkInstruction+
      NL
    ;

// ==================================================================
// Example blocks
// ==================================================================
givenBlock
    : NL1 GIVEN assignment+
    ;

assignment
    : NL2 path ASSIGN value
    ;

whenBlock
    : NL1 WHEN ( NL2 FREE_TEXT )+       // FREE_TEXT may contain <path>
    ;

expectBlock
    : NL1 EXPECT statementL2+
    ;

casesBlock
    : NL1 CASES tableHeader tableRow+
    ;

tableHeader
    : NL2 PIPE inputs=headerCells DPIPE outputs=headerCells PIPE
    ;

headerCells
    : path ( PIPE path )*
    ;

tableRow
    : NL2 PIPE inputs=valueCells DPIPE outputs=valueCells PIPE
    ;

valueCells
    : tableValue ( PIPE tableValue )*
    ;

tableValue
    : value
    | STAR            // wildcard: not set / not checked
    ;

// ==================================================================
// Probe instructions
// ==================================================================
varyInstruction
    : NL1 VARY path variation
    ;

variation
    : FROM low=probeValue TO high=probeValue ( STEP step=numericValue )?   # rangeVariation
    | AROUND center=probeValue BY delta=numericValue
      ( STEP step=numericValue )?                                         # aroundVariation
    | IN list                                                             # listVariation
    ;

probeValue
    : scalarValue
    | path
    ;

checkInstruction
    : NL1 CHECK RULES identifier ( COMMA identifier )*                    # checkRules
    | NL1 CHECK expression                                                # checkExpression
    ;

// ==================================================================
// Statements
// ==================================================================
statementL1
    : NL1 expression                                                      # assertionL1
    | NL1 IF cond=expression NL1 THEN thenE=expression
      ( NL1 ELSE elseE=expression )?                                      # conditionalL1
    ;

statementL2
    : NL2 expression                                                      # assertionL2
    | NL2 IF cond=expression NL2 THEN thenE=expression
      ( NL2 ELSE elseE=expression )?                                      # conditionalL2
    ;

// ==================================================================
// Logical expressions  (precedence: not > and > or)
// ==================================================================
expression
    : NOT expression                                                      # notExpression
    | expression AND expression                                           # andExpression
    | expression OR expression                                            # orExpression
    | LPAREN expression RPAREN                                            # parenExpression
    | condition                                                           # conditionExpression
    ;

condition
    : left=arithmetic relationalOperator right=arithmetic
      ( WITHIN tolerance=numericValue )?                                  # relationalCondition
    | arithmetic NOT? IN ( list | path )                                  # membershipCondition
    | path ( EXISTS | MISSING )                                           # existenceCondition
    | path ( CHANGED | UNCHANGED )                                        # changeCondition
    ;

relationalOperator
    : EQ | NEQ | GE | LE | GT | LT
    ;

// ==================================================================
// Arithmetic
// ==================================================================
arithmetic
    : arithmetic ( STAR | SLASH ) arithmetic                              # multiplicative
    | arithmetic ( PLUS | MINUS ) arithmetic                              # additive
    | LPAREN arithmetic RPAREN                                            # parenArithmetic
    | functionCall                                                        # functionArithmetic
    | scalarValue                                                         # literalArithmetic
    | path                                                                # pathArithmetic
    ;

// Built-in names (count, sum, min, max, abs, length) are checked
// semantically, so new functions need no grammar change.
functionCall
    : IDENT LPAREN ( arithmetic ( COMMA arithmetic )* )? RPAREN
    ;

// ==================================================================
// Values
// ==================================================================
value
    : scalarValue
    | list
    ;

scalarValue
    : STRING                                                              # stringValue
    | numericValue                                                        # numberValue
    | ( TRUE | FALSE )                                                    # booleanValue
    | SYMBOL                                                              # symbolValue
    | NULL                                                                # nullValue
    ;

numericValue
    : NUMBER unit?
    ;

unit
    : PERCENT
    | IDENT           // kg, ms
    | SYMBOL          // EUR, PLN
    | MIXED_WORD      // Hz
    | UNIT_PATH       // km/h
    ;

list
    : LBRACK ( scalarValue ( COMMA scalarValue )* )? RBRACK
    ;

// ==================================================================
// Names
// ==================================================================
path
    : identifier
    | PATH
    ;

identifier
    : IDENT
    | SPEC | VERSION | RULE | EXAMPLE | PROBE
    | COVERS | VARY | CHECK | RULES
    ;

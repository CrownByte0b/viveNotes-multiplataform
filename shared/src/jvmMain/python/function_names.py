"""Function names that ``parse_latex`` does not know, rewritten so that it reads them.

The grammar takes an unknown macro for a variable and nothing complains: ``\\coth x`` was the
product of ``coth`` and ``x``, so its derivative was the letter ``coth``, and
``\\operatorname{arctan} x`` was the product of its letters. SymPy's printer writes
``\\operatorname{atan}`` itself, so the app could not read back its own answers.

A single letter in ``\mathrm`` or ``\text`` loses the macro.
A name the grammar has under another spelling is respelled. It has no command at all for ``coth``,
``sech``, ``csch`` or their inverses, so those are read as a logarithm to a stand-in base and turned
into the function after parsing.
"""

import re

import sympy as sp
from sympy.matrices.matrixbase import MatrixBase

#: Mirrors ``math_engine.ParsedInput``; see ``greeks``.
ParsedInput = sp.Expr | MatrixBase | sp.Tuple


class UnreadableName(ValueError):
    """A function name which would otherwise be read as a product."""


#: Name -> the macro the grammar knows it by.
_GRAMMAR: dict[str, str] = {
    **{
        name: name
        for name in (
            "exp log ln lg sin cos tan cot sec csc sinh cosh tanh "
            "arcsin arccos arctan arccot arcsec arccsc arsinh arcosh artanh"
        ).split()
    },
    "cosec": "csc",
    "asin": "arcsin",
    "acos": "arccos",
    "atan": "arctan",
    "acot": "arccot",
    "asec": "arcsec",
    "acsc": "arccsc",
    "asinh": "arsinh",
    "arcsinh": "arsinh",
    "acosh": "arcosh",
    "arccosh": "arcosh",
    "atanh": "artanh",
    "arctanh": "artanh",
}

#: Name -> the SymPy function, for those the grammar has no macro for.
_MISSING: dict[str, sp.FunctionClass] = {
    "coth": sp.coth,
    "sech": sp.sech,
    "csch": sp.csch,
    "cosech": sp.csch,
    "acoth": sp.acoth,
    "arcoth": sp.acoth,
    "arccoth": sp.acoth,
    "asech": sp.asech,
    "arsech": sp.asech,
    "arcsech": sp.asech,
    "acsch": sp.acsch,
    "arcsch": sp.acsch,
    "arccsch": sp.acsch,
}

#: What ``f^{-1}`` means for the functions above.
_INVERSES: dict[sp.FunctionClass, sp.FunctionClass] = {
    sp.coth: sp.acoth,
    sp.sech: sp.asech,
    sp.csch: sp.acsch,
}

#: The base which stands for each function. No recognized formula has a logarithm to such a base.
_STAND_INS: dict[sp.FunctionClass, str] = {
    function: f"q_{{{number}}}"
    for number, function in enumerate(
        (sp.coth, sp.sech, sp.csch, sp.acoth, sp.asech, sp.acsch), start=90001
    )
}

#: A name in ``\operatorname``, ``\mathrm`` or ``\text``, or a macro of its own which the grammar
#: lacks, with the ``^{-1}`` after it.
_NAME = re.compile(
    r"\\(?:(?P<wrapper>operatorname\*?|mathrm|text)\s*\{(?P<wrapped>[^{}]*)\}"
    r"|(?P<macro>coth|sech|csch|cosech|cosec|arcsinh|arccosh|arctanh"
    r"|arcoth|arccoth|arsech|arcsech|arcsch|arccsch)(?![A-Za-z]))"
    r"(?P<inverse>\s*\^\s*(?:\{\s*-\s*1\s*\}|-\s*1))?"
)

_SUBSCRIPT = re.compile(r"\s*_")


def _respell(match: re.Match[str]) -> str:
    # Recognizers space the letters of a name apart.
    name = match["macro"] or "".join(match["wrapped"].split())
    inverse = match["inverse"] or ""
    if name not in _GRAMMAR and name not in _MISSING:
        operator = (match["wrapper"] or "").startswith("operatorname")
        # An upright single letter is that letter: the d of a differential, or e. Left alone, the
        # macro was read as a variable, and ``\int x\,\mathrm{d}x`` gave ``d mathrm x^3 / 3``.
        if len(name) == 1 and name.isalpha() and (not operator or name == "d"):
            return f" {name} {inverse}"
        if operator:
            raise UnreadableName(f"The function {name} is not supported.")
        # Longer text in ``\mathrm`` or ``\text`` is left to the grammar as before.
        return match[0]
    # The grammar drops the subscript of anything but a logarithm, so ``atan_2(y, x)`` would be
    # read as ``atan(y)``.
    if name not in ("log", "lg", "ln") and _SUBSCRIPT.match(match.string, match.end()):
        raise UnreadableName(f"The function {name} with a subscript is not supported.")
    if name in _GRAMMAR:
        return f"\\{_GRAMMAR[name]}{inverse} "
    function = _MISSING[name]
    if inverse and function in _INVERSES:
        function, inverse = _INVERSES[function], ""
    return rf"\log_{{{_STAND_INS[function]}}}{inverse} "


def respell(source: str) -> str:
    """Rewrite every function name the grammar would read as a product."""
    return _NAME.sub(_respell, source)


def bind_stand_ins(expression: ParsedInput) -> ParsedInput:
    """Turn each logarithm to a stand-in base into the function it stands for.

    The new calls are left unevaluated, as ``parse_latex`` leaves the ones it builds itself.
    """
    functions = {sp.Symbol(base): function for function, base in _STAND_INS.items()}

    def is_stand_in(node: sp.Basic) -> bool:
        return isinstance(node, sp.log) and len(node.args) == 2 and node.args[1] in functions

    def to_function(argument: sp.Expr, base: sp.Symbol) -> sp.Expr:
        return functions[base](argument)

    with sp.evaluate(False):
        return expression.replace(is_stand_in, lambda node: to_function(*node.args))

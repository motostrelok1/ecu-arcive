"""Ограниченный локальный калькулятор: числа, + − × ÷ и скобки; без eval."""
import ast
from decimal import Decimal, localcontext
from fractions import Fraction
import re

SMALL = dict(zip('ноль один два три четыре пять шесть семь восемь девять десять одиннадцать двенадцать тринадцать четырнадцать пятнадцать шестнадцать семнадцать восемнадцать девятнадцать'.split(), range(20)))
SMALL.update({'одна': 1, 'одно': 1, 'две': 2})
TENS = dict(zip('двадцать тридцать сорок пятьдесят шестьдесят семьдесят восемьдесят девяносто'.split(), range(20, 100, 10)))
HUNDREDS = dict(zip('сто двести триста четыреста пятьсот шестьсот семьсот восемьсот девятьсот'.split(), range(100, 1000, 100)))
WORDS = SMALL | TENS | HUNDREDS


class IncompleteArithmetic(ValueError):
    pass


SCALES = {
    'тысяча':1000,'тысячи':1000,'тысяч':1000,
    'миллион':10**6,'миллиона':10**6,'миллионов':10**6,
    'миллиард':10**9,'миллиарда':10**9,'миллиардов':10**9,
    'триллион':10**12,'триллиона':10**12,'триллионов':10**12,
    'квадриллион':10**15,'квадриллиона':10**15,'квадриллионов':10**15,
}
NUMERIC = re.compile(r'\d{1,16}(?:[.,]\d{1,8})?')


def group_number(tokens):
    tokens=list(tokens)
    if len(tokens)==1 and NUMERIC.fullmatch(tokens[0]):
        return Decimal(tokens[0].replace(',','.'))
    # Written/STT digit groups, such as 256 000; reject adjacent bare 2 2.
    if (len(tokens)>1 and re.fullmatch(r'[1-9]\d{0,2}',tokens[0]) and
        all(re.fullmatch(r'\d{3}',t) for t in tokens[1:])):
        value=''.join(tokens)
        if len(value)>16:raise ValueError
        return Decimal(value)
    result=0
    if tokens and tokens[0] in HUNDREDS:result+=HUNDREDS[tokens.pop(0)]
    if tokens and tokens[0] in TENS:
        result+=TENS[tokens.pop(0)]
        if tokens:
            if len(tokens)!=1 or not 1<=SMALL.get(tokens[0],-1)<=9:raise ValueError
            result+=SMALL[tokens.pop(0)]
    elif tokens:
        if len(tokens)!=1 or tokens[0] not in SMALL:raise ValueError
        result+=SMALL[tokens.pop(0)]
    if not result and not tokens:return Decimal(0)
    return Decimal(result)


def number(tokens):
    total=Decimal(0);group=[];last_scale=10**18;had_scale=False
    for token in tokens:
        if token not in SCALES:
            group.append(token);continue
        scale=SCALES[token]
        if scale>=last_scale or (not group and had_scale):raise ValueError
        coefficient=group_number(group) if group else Decimal(1)
        if coefficient<=0:raise ValueError
        total+=coefficient*scale
        group=[];last_scale=scale;had_scale=True
    if group:
        tail=group_number(group)
        if had_scale and tail>=last_scale:raise ValueError
        total+=tail
    elif not had_scale:raise ValueError
    if total>10**15:raise ValueError
    return format(total,'f')


def expression(text):
    text = text.lower().replace('ё', 'е').strip().rstrip('?! .')
    text=re.sub(r'^(?:(?:а|ну|скажи|пожалуйста)\s+)+','',text)
    text=re.sub(r'[, ]+пожалуйста$','',text)
    explicit_question = bool(re.match(r'^(сколько будет|посчитай|вычисли)\s+', text))
    text = re.sub(r'^(сколько будет|чему равно|посчитай|вычисли)\s+', '', text)
    for phrase, symbol in [('умножить на', '*'), ('умноженное на', '*'), ('умножь на', '*'), ('помножить на', '*'),
                           ('разделить на', '/'), ('деленное на', '/'),
                           ('открыть скобку', '('), ('закрыть скобку', ')'),
                           ('скобка открывается', '('), ('скобка закрывается', ')'),
                           ('плюс', '+'), ('минус', '-'), ('×', '*'), ('÷', '/'), ('−', '-')]:
        text = text.replace(phrase, ' '+symbol+' ')
    tokens = re.findall(r'\d+(?:[.,]\d+)?|[а-я]+|[^\s]', text)
    result, words = [], []
    for token in tokens + ['END']:
        if token in WORDS or token in SCALES or NUMERIC.fullmatch(token):
            words.append(token)
            continue
        if words:
            result.append(number(words))
            words = []
        if token == 'END':
            break
        if token in '+-*/()' or re.fullmatch(r'\d{1,13}(?:[.,]\d{1,8})?', token):
            result.append(token.replace(',', '.'))
        else:
            raise ValueError
    # A lone number is usually part of an ordinary question, not a calculation.
    if not any(token in '+-*/' for token in result):
        if explicit_question and len(result) == 1:
            raise IncompleteArithmetic
        raise ValueError
    if result and result[-1] in '+-*/(':
        raise IncompleteArithmetic
    return ' '.join(result)


def calculate(text, assistant_name=''):
    """Return a Russian answer for supported arithmetic, or None for other requests."""
    if len(text) > 200:
        return None
    if assistant_name:
        text=re.sub(r'^\s*'+re.escape(assistant_name)+r'(?=[\s,:!])[, :!]*','',text,flags=re.IGNORECASE)
    arithmetic_request=bool(re.match(r'^\s*(?:(?:а|ну|скажи|пожалуйста)\s+)*(?:сколько будет|чему равно|посчитай|вычисли)\b',text,flags=re.IGNORECASE))
    try:
        source = expression(text)
        tree = ast.parse(source, mode='eval')
        if sum(1 for _ in ast.walk(tree)) > 64:
            return None

        def visit(node, depth=0):
            if depth > 16:
                raise ValueError
            if isinstance(node, ast.Constant) and type(node.value) in (int, float):
                value = Fraction(Decimal(ast.get_source_segment(source, node)))
            elif isinstance(node, ast.UnaryOp) and isinstance(node.op, (ast.UAdd, ast.USub)):
                value = visit(node.operand, depth+1) * (-1 if isinstance(node.op, ast.USub) else 1)
            elif isinstance(node, ast.BinOp) and isinstance(node.op, (ast.Add, ast.Sub, ast.Mult, ast.Div)):
                left, right = visit(node.left, depth+1), visit(node.right, depth+1)
                if isinstance(node.op, ast.Add): value = left + right
                elif isinstance(node.op, ast.Sub): value = left - right
                elif isinstance(node.op, ast.Mult): value = left * right
                else: value = left / right
            else:
                raise ValueError
            if abs(value) > 10**15 or value.denominator > 10**24:
                raise ValueError
            return value

        result = visit(tree.body)
        if result.denominator == 1:
            return 'Результат: '+str(result.numerator)+'.'
        with localcontext() as context:
            context.prec = 40
            rounded = format(Decimal(result.numerator)/Decimal(result.denominator), '.6f').rstrip('0').rstrip('.')
        approximate = Fraction(Decimal(rounded)) != result
        return ('Приблизительно ' if approximate else 'Результат: ')+rounded.replace('.', ',')+'.'
    except IncompleteArithmetic:
        return 'Я расслышал неполный пример. Повторите выражение полностью.'
    except ZeroDivisionError:
        return 'На ноль делить нельзя.'
    except (ValueError, SyntaxError, ArithmeticError, RecursionError):
        return 'Не удалось однозначно разобрать пример. Повторите выражение полностью.' if arithmetic_request else None

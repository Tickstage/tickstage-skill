export type Comparison = ">" | ">=" | "<" | "<=" | "==" | "!=";
export type Formula = string | number;
declare const validated: unique symbol;
export type Condition = string & { readonly [validated]: true };

// Check the Java arithmetic grammar without evaluating user expressions.
function operand(value: Formula): string {
  if (typeof value !== "number" && typeof value !== "string") throw new TypeError("Invalid operand");
  const text = String(value).trim();
  if (text.length > 256) throw new RangeError("Formula exceeds 256 characters");
  let at = 0;
  const token = /skill\.level|(?:caster|target)\.[a-z][a-z0-9_]*|[0-9]+(?:\.[0-9]+)?/y;
  function peek() {
    while (at < text.length && /[ \r\n\t]/.test(text[at])) at++;
    return text[at];
  }
  function expression(depth: number) {
    for (;;) {
      let level = depth;
      while (peek() === "-") { at++; level++; }
      if (level > 24) throw new RangeError("Formula nesting exceeds 24");
      if (peek() === "(") {
        at++;
        expression(level + 1);
        if (peek() !== ")") throw new SyntaxError("Expected closing parenthesis");
        at++;
      } else {
        token.lastIndex = at;
        if (!token.test(text)) throw new SyntaxError("Invalid operand at " + (at + 1));
        at = token.lastIndex;
      }
      if (!["+", "-", "*", "/"].includes(peek())) break;
      at++;
    }
  }
  expression(0);
  if (at !== text.length) throw new SyntaxError("Unexpected token at " + (at + 1));
  return text;
}

export function compare(left: Formula, op: Comparison, right: Formula): Condition {
  if (![">", ">=", "<", "<=", "==", "!="].includes(op)) throw new TypeError("Invalid comparison");
  return checked(operand(left) + " " + op + " " + operand(right));
}

function checked(text: string): Condition {
  if (text.length > 512) throw new RangeError("Condition exceeds 512 characters");
  let depth = 0;
  const levels: number[] = [];
  for (let i = 0; i < text.length; i++) {
    if (text[i] === "(") {
      levels.push(depth);
      depth += text[i - 1] === "!" ? 2 : 1;
      if (depth > 24) throw new RangeError("Condition nesting exceeds 24");
    } else if (text[i] === ")") {
      depth = levels.pop()!;
    }
  }
  return text as Condition;
}

export function and(first: Condition, second: Condition, ...more: Condition[]): Condition {
  return checked([first, second, ...more].map(value => "(" + value + ")").join(" && "));
}

export function or(first: Condition, second: Condition, ...more: Condition[]): Condition {
  return checked([first, second, ...more].map(value => "(" + value + ")").join(" || "));
}

export function not(condition: Condition): Condition {
  return checked("!(" + condition + ")");
}

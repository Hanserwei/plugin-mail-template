import type { CompletionContext, CompletionResult } from '@codemirror/autocomplete';
import type { Property } from './api';

export function expression(name: string) {
  return '${' + name + '}';
}

// Thymeleaf attributes accept an expression. Body text requires an inline wrapper.
export function insertion(name: string, html: boolean, prefix = '') {
  const value = expression(name);
  if (
    /\[(?:\[|\()$/.test(prefix) ||
    (html && /(?:th:|data-th-)[\w-]+\s*=\s*(?:"[^"]*|'[^']*)$/i.test(prefix))
  ) {
    return value;
  }
  return html ? '[[' + value + ']]' : '[(' + value + ')]';
}

export function variableCompletions(
  context: CompletionContext,
  variables: Property[],
  html: boolean,
): CompletionResult | null {
  if (context.state.readOnly) return null;
  const match = context.matchBefore(/\$\{[\w.]*$/);
  if (!match && !context.explicit) return null;
  const from = match?.from ?? context.pos;
  const prefix = context.state.sliceDoc(Math.max(0, from - 512), from);
  const closed = match && context.state.sliceDoc(context.pos, context.pos + 1) === '}';
  return {
    from: match ? from + 2 : from,
    validFor: /^[\w.]*$/,
    options: variables.map(({ name, type, description }) => ({
      label: name,
      type: 'variable',
      detail: type,
      info: description,
      apply(view, _, start, end) {
        if (view.state.readOnly) return;
        const insert = insertion(name, html, prefix);
        const left = match ? start - 2 : start;
        view.dispatch({
          changes: { from: left, to: closed ? end + 1 : end, insert },
          selection: { anchor: left + insert.length },
          userEvent: 'input.complete',
        });
      },
    })),
  };
}

export function parseSamples(text: string) {
  try {
    const value: unknown = JSON.parse(text.trim() || '{}');
    if (value && typeof value === 'object' && !Array.isArray(value))
      return value as Record<string, unknown>;
  } catch {
    // An incomplete object is normal while editing.
  }
}

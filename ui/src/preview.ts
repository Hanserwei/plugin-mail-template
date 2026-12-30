import DOMPurify from 'dompurify';

const policy =
  "default-src 'none'; script-src 'none'; style-src 'unsafe-inline'; base-uri 'none'; form-action 'none'";
const cssResource = /@import|url\s*\(|image-set\s*\(|\\/i;

export function previewDocument(html: string) {
  // Only presentation markup is needed. No navigation, resource attributes, forms or nested frames.
  const body = DOMPurify.sanitize(html, {
    FORCE_BODY: true,
    RETURN_DOM: true,
    ALLOW_ARIA_ATTR: false,
    ALLOW_DATA_ATTR: false,
    ALLOWED_TAGS: [
      'a',
      'abbr',
      'article',
      'aside',
      'b',
      'blockquote',
      'br',
      'caption',
      'center',
      'code',
      'col',
      'colgroup',
      'dd',
      'del',
      'div',
      'dl',
      'dt',
      'em',
      'figure',
      'figcaption',
      'font',
      'footer',
      'h1',
      'h2',
      'h3',
      'h4',
      'h5',
      'h6',
      'header',
      'hr',
      'i',
      'img',
      'ins',
      'li',
      'main',
      'mark',
      'ol',
      'p',
      'pre',
      's',
      'section',
      'small',
      'span',
      'strong',
      'style',
      'sub',
      'sup',
      'table',
      'tbody',
      'td',
      'tfoot',
      'th',
      'thead',
      'tr',
      'u',
      'ul',
      'wbr',
    ],
    ALLOWED_ATTR: [
      'align',
      'alt',
      'bgcolor',
      'border',
      'cellpadding',
      'cellspacing',
      'class',
      'color',
      'colspan',
      'dir',
      'face',
      'height',
      'id',
      'lang',
      'rowspan',
      'size',
      'style',
      'title',
      'valign',
      'width',
    ],
  });
  if (!body) return '';
  for (const element of body.querySelectorAll('[style]')) {
    if (cssResource.test(element.getAttribute('style') ?? '')) element.removeAttribute('style');
  }
  for (const style of body.querySelectorAll('style')) {
    if (cssResource.test(style.textContent ?? '')) style.remove();
  }
  return `<!doctype html><html><head><meta charset="utf-8"><meta http-equiv="Content-Security-Policy" content="${policy}"><meta name="referrer" content="no-referrer"></head><body>${body.innerHTML}</body></html>`;
}

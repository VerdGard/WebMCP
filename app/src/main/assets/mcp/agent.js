/*
 * WebMCP page agent.
 *
 * Injected into every frame at document start. Provides window.__webmcp, the
 * single entry point the native side talks to. Every function returns a JSON
 * string (or a plain value) and never throws: errors come back as
 * {"error":"..."} so Kotlin can surface them as tool failures.
 *
 * Refs (e12) are the contract between `snapshot` and `click`/`type_text`/
 * `select_option`: an element keeps its ref for the lifetime of the document, so
 * a model can snapshot once and act many times.
 */
(function () {
  'use strict';
  if (window.__webmcp && window.__webmcp.version >= 1) return;

  var MAX_TEXT = 200000;

  function makeRegistry() {
    var refs = Object.create(null);
    var counter = 0;
    var docId = Math.random().toString(36).slice(2, 8);
    return {
      docId: docId,
      assign: function (el) {
        if (el.__wmRef && refs[el.__wmRef] === el) return el.__wmRef;
        counter += 1;
        var ref = 'e' + counter;
        el.__wmRef = ref;
        refs[ref] = el;
        return ref;
      },
      get: function (ref) {
        var el = refs[ref];
        if (el && el.isConnected) return el;
        delete refs[ref];
        return null;
      },
      clear: function () {
        refs = Object.create(null);
        counter = 0;
      }
    };
  }

  var registry = makeRegistry();

  function ok(value) {
    return JSON.stringify({ ok: true, value: value });
  }
  function fail(message) {
    return JSON.stringify({ ok: false, error: String(message) });
  }
  function clip(text, limit) {
    if (typeof text !== 'string') return '';
    var max = limit || MAX_TEXT;
    return text.length > max ? text.slice(0, max) : text;
  }

  function isVisible(el) {
    if (!el || !el.isConnected) return false;
    var style = window.getComputedStyle(el);
    if (!style) return false;
    if (style.visibility === 'hidden' || style.display === 'none') return false;
    if (parseFloat(style.opacity) === 0) return false;
    var rect = el.getBoundingClientRect();
    if (rect.width < 1 || rect.height < 1) return false;
    return rect.bottom > -1000 && rect.top < (window.innerHeight || 0) + 1000;
  }

  function rectOf(el) {
    var r = el.getBoundingClientRect();
    return {
      x: Math.round(r.left + window.scrollX),
      y: Math.round(r.top + window.scrollY),
      w: Math.round(r.width),
      h: Math.round(r.height)
    };
  }

  function accessibleName(el) {
    var name = '';
    if (el.getAttribute) {
      name = el.getAttribute('aria-label') || '';
      if (!name && el.getAttribute('aria-labelledby')) {
        var ids = el.getAttribute('aria-labelledby').split(/\s+/);
        name = ids.map(function (id) {
          var n = document.getElementById(id);
          return n ? (n.innerText || n.textContent || '').trim() : '';
        }).join(' ').trim();
      }
      if (!name && el.getAttribute('title')) name = el.getAttribute('title');
      if (!name && el.getAttribute('placeholder')) name = el.getAttribute('placeholder');
      if (!name && el.getAttribute('alt')) name = el.getAttribute('alt');
    }
    if (!name) name = (el.innerText || el.textContent || '').trim();
    if (!name && el.value) name = String(el.value);
    name = name.replace(/\s+/g, ' ').trim();
    return name.length > 120 ? name.slice(0, 117) + '...' : name;
  }

  function roleOf(el) {
    var explicit = el.getAttribute && el.getAttribute('role');
    if (explicit) return explicit;
    var tag = el.tagName.toLowerCase();
    switch (tag) {
      case 'a': return 'link';
      case 'button': return 'button';
      case 'select': return 'combobox';
      case 'textarea': return 'textbox';
      case 'summary': return 'button';
      case 'img': return 'image';
      case 'h1': case 'h2': case 'h3': case 'h4': case 'h5': case 'h6': return 'heading';
      case 'input':
        var type = (el.getAttribute('type') || 'text').toLowerCase();
        if (type === 'checkbox') return 'checkbox';
        if (type === 'radio') return 'radio';
        if (type === 'submit' || type === 'button') return 'button';
        if (type === 'search') return 'searchbox';
        return 'textbox';
      default:
        if (el.isContentEditable) return 'textbox';
        return 'generic';
    }
  }

  var INTERACTIVE = [
    'a[href]', 'button', 'input:not([type=hidden])', 'select', 'textarea', 'summary',
    '[role=button]', '[role=link]', '[role=tab]', '[role=checkbox]', '[role=radio]',
    '[role=combobox]', '[role=menuitem]', '[role=switch]', '[contenteditable=true]',
    '[tabindex]:not([tabindex="-1"])', '[onclick]', 'label[for]'
  ].join(',');

  function describe(el) {
    var role = roleOf(el);
    var node = {
      ref: registry.assign(el),
      role: role,
      name: accessibleName(el)
    };
    if (el.disabled) node.disabled = true;
    if (el.tagName === 'A' && el.href) node.href = el.href;
    if (el.tagName === 'IMG') {
      node.src = el.currentSrc || el.src;
      node.alt = el.alt || '';
      return node;
    }
    if (el.tagName === 'INPUT') {
      var type = (el.getAttribute('type') || 'text').toLowerCase();
      node.inputType = type;
      if (type === 'checkbox' || type === 'radio') node.checked = !!el.checked;
      else if (type !== 'password') node.value = clip(el.value, 200);
      if (type === 'password') node.value = '********';
    } else if (el.tagName === 'TEXTAREA') {
      node.value = clip(el.value, 200);
    } else if (el.tagName === 'SELECT') {
      node.value = el.value;
      node.options = Array.prototype.slice.call(el.options, 0, 40).map(function (o) {
        return { value: o.value, label: (o.label || o.text || '').trim(), selected: o.selected };
      });
    } else if (el.isContentEditable) {
      node.value = clip((el.innerText || '').trim(), 200);
    }
    var rect = rectOf(el);
    node.bounds = rect;
    return node;
  }

  function snapshot(opts) {
    try {
      opts = opts || {};
      var maxNodes = opts.maxNodes || 400;
      var includeText = opts.includeText !== false;
      var nodes = [];
      var seen = 0;
      var elements = document.querySelectorAll(INTERACTIVE);
      for (var i = 0; i < elements.length && nodes.length < maxNodes; i++) {
        var el = elements[i];
        if (!isVisible(el)) continue;
        // Skip wrappers with no name and no role value.
        var node = describe(el);
        if (!node.name && node.role === 'generic') continue;
        nodes.push(node);
        seen++;
      }

      var texts = [];
      if (includeText) {
        var body = document.body;
        if (body) {
          var text = (body.innerText || '').replace(/\n{3,}/g, '\n\n').trim();
          if (text) texts.push(clip(text, 4000));
        }
      }

      return ok({
        url: location.href,
        title: document.title || '',
        docId: registry.docId,
        lang: document.documentElement.lang || '',
        truncated: nodes.length >= maxNodes,
        interactiveCount: elements.length,
        nodes: nodes,
        outline: texts,
        viewport: {
          width: window.innerWidth,
          height: window.innerHeight,
          scrollX: Math.round(window.scrollX),
          scrollY: Math.round(window.scrollY),
          docHeight: document.documentElement.scrollHeight
        }
      });
    } catch (e) {
      return fail(e && e.message ? e.message : e);
    }
  }

  function resolveTarget(opts) {
    if (opts && opts.ref) {
      var byRef = registry.get(String(opts.ref));
      if (byRef) return byRef;
      return null;
    }
    if (opts && opts.selector) {
      try {
        return document.querySelector(opts.selector);
      } catch (e) {
        return null;
      }
    }
    return null;
  }

  function scrollIntoViewIfNeeded(el) {
    try {
      el.scrollIntoView({ block: 'center', inline: 'center', behavior: 'instant' });
    } catch (e) {
      el.scrollIntoView();
    }
  }

  function click(opts) {
    try {
      opts = opts || {};
      if (typeof opts.x === 'number' && typeof opts.y === 'number') {
        var hit = document.elementFromPoint(opts.x, opts.y);
        if (!hit) return fail('nothing at (' + opts.x + ',' + opts.y + ')');
        dispatchClick(hit, opts.x, opts.y);
        return ok({ clicked: true, target: described(hit) });
      }
      var el = resolveTarget(opts);
      if (!el) return fail('element not found; take a fresh snapshot and use its ref');
      scrollIntoViewIfNeeded(el);
      dispatchClick(el);
      return ok({ clicked: true, target: described(el) });
    } catch (e) {
      return fail(e && e.message ? e.message : e);
    }
  }

  function described(el) {
    return {
      ref: el.__wmRef || null,
      role: roleOf(el),
      name: accessibleName(el),
      tag: el.tagName.toLowerCase()
    };
  }

  function dispatchClick(el, x, y) {
    var rect = el.getBoundingClientRect();
    var cx = typeof x === 'number' ? x : rect.left + rect.width / 2;
    var cy = typeof y === 'number' ? y : rect.top + rect.height / 2;
    var base = {
      bubbles: true, cancelable: true, view: window,
      clientX: cx, clientY: cy, button: 0
    };
    try {
      el.dispatchEvent(new PointerEvent('pointerdown', base));
      el.dispatchEvent(new MouseEvent('mousedown', base));
      el.dispatchEvent(new PointerEvent('pointerup', base));
      el.dispatchEvent(new MouseEvent('mouseup', base));
      el.dispatchEvent(new MouseEvent('click', base));
    } catch (e) {
      el.click();
    }
    if (el.tagName === 'LABEL' && el.control) {
      try { el.control.click(); } catch (e) { /* ignore */ }
    }
  }

  function typeText(opts) {
    try {
      opts = opts || {};
      var el = resolveTarget(opts);
      if (!el) return fail('field not found; take a fresh snapshot and use its ref');
      var text = String(opts.text == null ? '' : opts.text);
      var clear = opts.clear !== false;
      el.focus();
      if (el.isContentEditable) {
        if (clear) el.innerHTML = '';
        el.textContent = text;
        el.dispatchEvent(new InputEvent('input', { bubbles: true, data: text }));
      } else {
        var proto = Object.getPrototypeOf(el);
        var setter = Object.getOwnPropertyDescriptor(proto, 'value');
        if (clear) {
          if (setter && setter.set) setter.set.call(el, '');
          else el.value = '';
          el.dispatchEvent(new Event('input', { bubbles: true }));
        }
        if (setter && setter.set) setter.set.call(el, text);
        else el.value = text;
      }
      el.dispatchEvent(new Event('input', { bubbles: true }));
      el.dispatchEvent(new Event('change', { bubbles: true }));
      if (opts.submit) {
        el.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', keyCode: 13, bubbles: true }));
        el.dispatchEvent(new KeyboardEvent('keyup', { key: 'Enter', keyCode: 13, bubbles: true }));
        if (el.form && el.form.requestSubmit) {
          try { el.form.requestSubmit(); } catch (e) { el.form.submit(); }
        } else {
          enterOn(el);
        }
      }
      return ok({ typed: true, target: described(el), length: text.length });
    } catch (e) {
      return fail(e && e.message ? e.message : e);
    }
  }

  function enterOn(el) {
    var opts = { key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true, cancelable: true };
    el.dispatchEvent(new KeyboardEvent('keydown', opts));
    el.dispatchEvent(new KeyboardEvent('keypress', opts));
    el.dispatchEvent(new KeyboardEvent('keyup', opts));
  }

  function selectOption(opts) {
    try {
      opts = opts || {};
      var el = resolveTarget(opts);
      if (!el) return fail('select not found; take a fresh snapshot and use its ref');
      if (el.tagName !== 'SELECT') return fail('element ' + el.tagName + ' is not a <select>');
      var wanted = opts.values || [];
      var picked = [];
      Array.prototype.forEach.call(el.options, function (o) {
        var match = wanted.indexOf(o.value) >= 0 || wanted.indexOf((o.label || o.text || '').trim()) >= 0;
        if (match) {
          o.selected = true;
          picked.push(o.value);
        } else if (!el.multiple) {
          o.selected = false;
        }
      });
      if (!picked.length) {
        return fail('no option matched; options are: ' +
          Array.prototype.slice.call(el.options).map(function (o) {
            return o.value;
          }).join(', '));
      }
      el.dispatchEvent(new Event('input', { bubbles: true }));
      el.dispatchEvent(new Event('change', { bubbles: true }));
      return ok({ selected: picked, target: described(el) });
    } catch (e) {
      return fail(e && e.message ? e.message : e);
    }
  }

  function pressKey(opts) {
    try {
      opts = opts || {};
      var key = String(opts.key || 'Enter');
      var codes = {
        Enter: 13, Tab: 9, Escape: 27, Backspace: 8, Delete: 46,
        ArrowUp: 38, ArrowDown: 40, ArrowLeft: 37, ArrowRight: 39, ' ': 32
      };
      var keyCode = codes[key] || (key.length === 1 ? key.toUpperCase().charCodeAt(0) : 0);
      var el = document.activeElement || document.body;
      var props = { key: key, keyCode: keyCode, which: keyCode, bubbles: true, cancelable: true };
      el.dispatchEvent(new KeyboardEvent('keydown', props));
      el.dispatchEvent(new KeyboardEvent('keypress', props));
      el.dispatchEvent(new KeyboardEvent('keyup', props));
      if (key === 'Enter' && el.form) {
        try { el.form.requestSubmit ? el.form.requestSubmit() : el.form.submit(); } catch (e) { /* ignore */ }
      }
      return ok({ pressed: key, target: described(el) });
    } catch (e) {
      return fail(e && e.message ? e.message : e);
    }
  }

  function scroll(opts) {
    try {
      opts = opts || {};
      var direction = opts.direction || 'down';
      var amount = opts.amount || Math.max(200, Math.floor((window.innerHeight || 600) * 0.85));
      var el = opts.ref || opts.selector ? resolveTarget(opts) : null;
      var target = el || window;
      var before = {
        x: el ? el.scrollLeft : Math.round(window.scrollX),
        y: el ? el.scrollTop : Math.round(window.scrollY)
      };
      if (direction === 'top') {
        if (el) el.scrollTop = 0; else window.scrollTo(window.scrollX, 0);
      } else if (direction === 'bottom') {
        if (el) el.scrollTop = el.scrollHeight;
        else window.scrollTo(window.scrollX, document.documentElement.scrollHeight);
      } else if (direction === 'left') {
        target.scrollBy ? (el ? el.scrollBy(-amount, 0) : window.scrollBy(-amount, 0)) : null;
      } else if (direction === 'right') {
        el ? el.scrollBy(amount, 0) : window.scrollBy(amount, 0);
      } else if (direction === 'up') {
        el ? el.scrollBy(0, -amount) : window.scrollBy(0, -amount);
      } else {
        el ? el.scrollBy(0, amount) : window.scrollBy(0, amount);
      }
      var after = {
        x: el ? el.scrollLeft : Math.round(window.scrollX),
        y: el ? el.scrollTop : Math.round(window.scrollY)
      };
      return ok({
        direction: direction,
        before: before,
        after: after,
        atBottom: (after.y + window.innerHeight) >= document.documentElement.scrollHeight - 4
      });
    } catch (e) {
      return fail(e && e.message ? e.message : e);
    }
  }

  function extractText(opts) {
    try {
      opts = opts || {};
      var max = opts.maxChars || 20000;
      var scope = document.body;
      if (opts.ref) {
        var el = registry.get(String(opts.ref));
        if (el) scope = el;
      }
      if (!scope) return fail('page has no body');
      var text = (scope.innerText || scope.textContent || '').replace(/\n{3,}/g, '\n\n').trim();
      return ok({
        url: location.href,
        title: document.title || '',
        length: text.length,
        truncated: text.length > max,
        text: clip(text, max)
      });
    } catch (e) {
      return fail(e && e.message ? e.message : e);
    }
  }

  function extractHtml(opts) {
    try {
      opts = opts || {};
      var max = opts.maxChars || 20000;
      var html = document.documentElement ? document.documentElement.outerHTML : '';
      var cleaned = html
        .replace(/<script[\s\S]*?<\/script>/gi, '')
        .replace(/<style[\s\S]*?<\/style>/gi, '')
        .replace(/<!--[\s\S]*?-->/g, '');
      return ok({
        url: location.href,
        title: document.title || '',
        length: cleaned.length,
        truncated: cleaned.length > max,
        html: clip(cleaned, max)
      });
    } catch (e) {
      return fail(e && e.message ? e.message : e);
    }
  }

  function toMarkdown() {
    var lines = [];
    var seen = 0;
    var MAX_BLOCKS = 1500;
    function textOf(el) {
      return (el.innerText || el.textContent || '').replace(/\s+/g, ' ').trim();
    }
    function walk(el, depth) {
      if (seen > MAX_BLOCKS || !el) return;
      var tag = (el.tagName || '').toLowerCase();
      if (!tag || tag === 'script' || tag === 'style' || tag === 'noscript' ||
          tag === 'svg' || tag === 'iframe') return;
      if (!isVisible(el) && tag !== 'body' && tag !== 'html') {
        var style = window.getComputedStyle(el);
        if (style && (style.display === 'none' || style.visibility === 'hidden')) return;
      }
      seen++;
      var prefix = '';
      if (/^h[1-6]$/.test(tag)) {
        prefix = new Array(parseInt(tag.charAt(1), 10) + 1).join('#') + ' ';
        lines.push('', prefix + textOf(el), '');
        return;
      }
      if (tag === 'p' || tag === 'blockquote' || tag === 'pre') {
        var t = textOf(el);
        if (t) lines.push(tag === 'blockquote' ? '> ' + t : t, '');
        return;
      }
      if (tag === 'li') {
        var li = textOf(el);
        if (li) lines.push('- ' + li);
        return;
      }
      if (tag === 'a' && el.href && el.textContent.trim()) {
        lines.push('[' + textOf(el) + '](' + el.href + ')');
        return;
      }
      if (tag === 'img' && el.alt) {
        lines.push('![' + el.alt + '](' + (el.currentSrc || el.src) + ')');
        return;
      }
      if (tag === 'table') {
        lines.push('', '[table with ' + el.rows.length + ' rows]', '');
        return;
      }
      if (tag === 'hr') {
        lines.push('', '---', '');
        return;
      }
      for (var i = 0; i < el.children.length && seen <= MAX_BLOCKS; i++) {
        walk(el.children[i], depth + 1);
      }
    }
    walk(document.body, 0);
    var md = lines.join('\n').replace(/\n{3,}/g, '\n\n').trim();
    return { title: document.title || '', markdown: md };
  }

  function extractMarkdown(opts) {
    try {
      opts = opts || {};
      var max = opts.maxChars || 20000;
      var r = toMarkdown();
      return ok({
        url: location.href,
        title: r.title,
        length: r.markdown.length,
        truncated: r.markdown.length > max,
        markdown: clip(r.markdown, max)
      });
    } catch (e) {
      return fail(e && e.message ? e.message : e);
    }
  }

  function extractLinks(opts) {
    try {
      opts = opts || {};
      var limit = opts.limit || 100;
      var sameOriginOnly = !!opts.sameOriginOnly;
      var origin = location.origin;
      var out = [];
      var anchors = document.querySelectorAll('a[href]');
      for (var i = 0; i < anchors.length && out.length < limit; i++) {
        var a = anchors[i];
        if (!isVisible(a)) continue;
        var href = a.href;
        if (!href || href.indexOf('javascript:') === 0) continue;
        if (sameOriginOnly) {
          try {
            if (new URL(href).origin !== origin) continue;
          } catch (e) { continue; }
        }
        out.push({
          ref: registry.assign(a),
          href: href,
          text: clip((a.innerText || a.textContent || '').replace(/\s+/g, ' ').trim(), 120),
          title: a.title || ''
        });
      }
      return ok({ url: location.href, count: out.length, links: out });
    } catch (e) {
      return fail(e && e.message ? e.message : e);
    }
  }

  var lastFind = [];
  function findInPage(opts) {
    try {
      opts = opts || {};
      var needle = String(opts.text || '');
      if (!needle) return fail('text is required');
      clearFind();
      var caseSensitive = !!opts.caseSensitive;
      var haystack = document.body ? document.body.innerText : '';
      if (!haystack) return ok({ matches: 0, text: needle });
      var hay = caseSensitive ? haystack : haystack.toLowerCase();
      var pin = caseSensitive ? needle : needle.toLowerCase();
      var count = 0;
      var idx = hay.indexOf(pin);
      while (idx >= 0 && count < 500) {
        count++;
        idx = hay.indexOf(pin, idx + pin.length);
      }
      highlight(needle, caseSensitive);
      return ok({ matches: count, text: needle });
    } catch (e) {
      return fail(e && e.message ? e.message : e);
    }
  }

  function highlight(needle, caseSensitive) {
    if (!document.body) return;
    var matcher = caseSensitive ? needle : needle.toLowerCase();
    var walker = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT, {
      acceptNode: function (node) {
        if (!node.nodeValue || !node.nodeValue.trim()) return NodeFilter.FILTER_REJECT;
        var parent = node.parentElement;
        if (!parent) return NodeFilter.FILTER_REJECT;
        var tag = parent.tagName.toLowerCase();
        if (tag === 'script' || tag === 'style' || tag === 'textarea') return NodeFilter.FILTER_REJECT;
        var hay = caseSensitive ? node.nodeValue : node.nodeValue.toLowerCase();
        return hay.indexOf(matcher) >= 0 ? NodeFilter.FILTER_ACCEPT : NodeFilter.FILTER_REJECT;
      }
    });
    var nodes = [];
    while (walker.nextNode()) nodes.push(walker.currentNode);
    nodes.slice(0, 200).forEach(function (node) {
      var text = node.nodeValue;
      var hay = caseSensitive ? text : text.toLowerCase();
      var pos = hay.indexOf(matcher);
      if (pos < 0) return;
      var mark = document.createElement('mark');
      mark.setAttribute('data-wm-find', '1');
      mark.textContent = text.slice(pos, pos + needle.length);
      var after = node.splitText(pos);
      after.nodeValue = after.nodeValue.slice(needle.length);
      node.parentNode.insertBefore(mark, after);
      lastFind.push(mark);
    });
    if (lastFind.length) {
      try {
        lastFind[0].scrollIntoView({ block: 'center', behavior: 'instant' });
      } catch (e) { /* ignore */ }
    }
  }

  function clearFind() {
    lastFind.forEach(function (mark) {
      var parent = mark.parentNode;
      if (!parent) return;
      parent.replaceChild(document.createTextNode(mark.textContent), mark);
      parent.normalize();
    });
    lastFind = [];
  }

  function readerMode() {
    try {
      var candidates = document.querySelectorAll('article, main, [role=main], .post, .article, #content');
      var best = null;
      var bestScore = 0;
      for (var i = 0; i < candidates.length; i++) {
        var c = candidates[i];
        var score = (c.innerText || '').length;
        if (score > bestScore) {
          bestScore = score;
          best = c;
        }
      }
      if (!best) best = document.body;
      if (!best) return fail('page has no content');
      var clone = best.cloneNode(true);
      clone.querySelectorAll('script,style,nav,aside,footer,header,form,iframe,noscript,button')
        .forEach(function (n) { n.remove(); });
      var text = (clone.innerText || clone.textContent || '').replace(/\n{3,}/g, '\n\n').trim();
      return ok({ title: document.title || '', characters: text.length, text: clip(text, 60000) });
    } catch (e) {
      return fail(e && e.message ? e.message : e);
    }
  }

  function applyAdblock() {
    try {
      var selectors = [
        'ins.adsbygoogle', '[id^=google_ads]', '[id^=div-gpt-ad]', '.advertisement',
        '[class*="ad-slot"]', '[class*="ad-banner"]', '[class*="sponsored"]',
        'iframe[src*="doubleclick"]', 'iframe[src*="googlesyndication"]',
        '[aria-label="advertisement"]'
      ];
      var removed = 0;
      selectors.forEach(function (sel) {
        var found;
        try { found = document.querySelectorAll(sel); } catch (e) { return; }
        Array.prototype.forEach.call(found, function (n) {
          if (!n || n.__wmRemoved) return;
          n.__wmRemoved = true;
          n.style.setProperty('display', 'none', 'important');
          removed++;
        });
      });
      return ok({ removed: removed });
    } catch (e) {
      return fail(e && e.message ? e.message : e);
    }
  }

  function setDesktop(enabled) {
    try {
      var meta = document.querySelector('meta[name=viewport]');
      if (enabled) {
        if (!meta) {
          meta = document.createElement('meta');
          meta.name = 'viewport';
          document.head && document.head.appendChild(meta);
        }
        meta.content = 'width=1280';
        document.documentElement.style.setProperty('min-width', '1280px', 'important');
      } else if (meta) {
        meta.content = 'width=device-width, initial-scale=1';
        document.documentElement.style.removeProperty('min-width');
      }
      return ok({ desktop: !!enabled });
    } catch (e) {
      return fail(e && e.message ? e.message : e);
    }
  }

  function pageState() {
    try {
      return ok({
        url: location.href,
        title: document.title || '',
        readyState: document.readyState,
        scrollY: Math.round(window.scrollY),
        docHeight: document.documentElement ? document.documentElement.scrollHeight : 0,
        viewportHeight: window.innerHeight,
        selection: String(window.getSelection ? window.getSelection() : '').slice(0, 500),
        hasForms: document.forms.length,
        images: document.images.length,
        links: document.links.length,
        docId: registry.docId
      });
    } catch (e) {
      return fail(e && e.message ? e.message : e);
    }
  }

  function hasSelector(selector) {
    try {
      return !!document.querySelector(selector);
    } catch (e) {
      return false;
    }
  }

  function hasText(text) {
    if (!text) return false;
    var body = document.body;
    if (!body) return false;
    return (body.innerText || '').indexOf(text) >= 0;
  }

  function networkIdle() {
    return document.readyState === 'complete';
  }

  function reset() {
    registry.clear();
    return ok({ reset: true });
  }

  window.__webmcp = {
    version: 1,
    docId: function () { return registry.docId; },
    snapshot: snapshot,
    click: click,
    typeText: typeText,
    selectOption: selectOption,
    pressKey: pressKey,
    scroll: scroll,
    text: extractText,
    html: extractHtml,
    markdown: extractMarkdown,
    links: extractLinks,
    find: findInPage,
    clearFind: clearFind,
    reader: readerMode,
    adblock: applyAdblock,
    desktop: setDesktop,
    state: pageState,
    hasSelector: hasSelector,
    hasText: hasText,
    networkIdle: networkIdle,
    reset: reset
  };
})();

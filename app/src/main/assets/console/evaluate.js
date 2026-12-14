(function(source, key) {
  const root = window;
  function preview(value, depth, seen) {
    const type = typeof value;
    if (value === null) return 'null';
    if (type === 'string') return JSON.stringify(value.length > 4000 ? value.slice(0, 4000) + '…' : value);
    if (type === 'function') return '[Function]';
    if (type === 'bigint') return String(value) + 'n';
    if (type !== 'object') return String(value);
    if (seen.includes(value)) return '[Circular]';
    if (depth > 1) return Array.isArray(value) ? '[Array]' : '[Object]';
    seen.push(value);
    const names = Object.getOwnPropertyNames(value).slice(0, 20), parts = [];
    for (const name of names) {
      if (Array.isArray(value) && name === 'length') continue;
      const descriptor = Object.getOwnPropertyDescriptor(value, name);
      if (!descriptor) continue;
      parts.push(name + ': ' + ('value' in descriptor ? preview(descriptor.value, depth + 1, seen) : '[Accessor]'));
    }
    seen.pop();
    return (Array.isArray(value) ? '[' : '{') + parts.join(', ') + (names.length === 20 ? ', …' : '') + (Array.isArray(value) ? ']' : '}');
  }
  function result(value, error) {
    let text;
    try { text = error ? String(value && value.stack || value) : preview(value, 0, []); }
    catch (_) { text = error ? 'JavaScript error' : '[Value could not be displayed]'; }
    return {ok: !error, text: String(text).slice(0, 8000)};
  }
  try {
    const value = (0, eval)(source);
    if (value instanceof Promise) {
      const holder = {done: false, result: null};
      Object.defineProperty(root, key, {value: holder, configurable: true});
      Promise.resolve(value).then(value => {holder.result = result(value, false);holder.done = true;}, error => {holder.result = result(error, true);holder.done = true;});
      return JSON.stringify({pending: true});
    }
    return JSON.stringify(result(value, false));
  } catch (error) { return JSON.stringify(result(error, true)); }
})

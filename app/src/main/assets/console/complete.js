(function(path) {
  try {
    const root = window, parts = path.split('.'), prefix = parts.pop(), visited = [];
    function descriptor(object, name) {
      for (let depth = 0; object != null && depth < 8; depth++, object = Object.getPrototypeOf(object)) {
        const item = Object.getOwnPropertyDescriptor(object, name);
        if (item) return item;
      }
      return null;
    }
    let target = root;
    if (parts.length) {
      const first = parts.shift();
      if (first === 'window' || first === 'globalThis') target = root;
      else {
        const item = descriptor(root, first);
        // The browser's non-configurable document accessor is needed for document.*.
        if (first === 'document' && item && item.get && !item.configurable) target = item.get.call(root);
        else if (item && 'value' in item) target = item.value;
        else return JSON.stringify([]);
      }
      for (const part of parts) {
        if (target == null) return JSON.stringify([]);
        const item = descriptor(Object(target), part);
        if (target === root && part === 'document' && item && item.get && !item.configurable) target = item.get.call(root);
        else if (item && 'value' in item) target = item.value;
        else return JSON.stringify([]);
      }
    }
    if (target == null) return JSON.stringify([]);
    const names = new Set(), result = [];
    for (let object = Object(target), depth = 0; object != null && depth < 8 && result.length < 100; object = Object.getPrototypeOf(object), depth++) {
      if (visited.includes(object)) break;
      visited.push(object);
      for (const name of Object.getOwnPropertyNames(object).slice(0, 1000)) {
        if (name.length > 128 || name.startsWith('__gingersnap_console_') || names.has(name) || !/^[A-Za-z_$][A-Za-z0-9_$]*$/.test(name)) continue;
        names.add(name);
        if (!name.toLowerCase().startsWith(prefix.toLowerCase())) continue;
        const item = Object.getOwnPropertyDescriptor(object, name);
        result.push({name: name, method: !!item && 'value' in item && typeof item.value === 'function'});
        if (result.length >= 100) break;
      }
    }
    return JSON.stringify(result.sort((a, b) => a.name.localeCompare(b.name)));
  } catch (_) { return JSON.stringify([]); }
})

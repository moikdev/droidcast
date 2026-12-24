// Android host adapter. The upstream generated Tinycast runtime is loaded separately, unchanged.
(function () {
  // WebView supplies browser fetch, but this headless page restricts browser
  // networking. Let the unchanged portable runtime install its native-host
  // transport and matching body/stream types as one coherent implementation.
  for (const name of ["fetch", "Headers", "Request", "Response", "Blob", "File", "FormData",
                      "ReadableStream", "WritableStream", "TransformStream",
                      // Node has none. Libraries such as axios prefer it when it is there, and this page blocks it.
                      "XMLHttpRequest"]) {
    Object.defineProperty(globalThis, name, {value: undefined, writable: true, configurable: true, enumerable: true});
  }
  // Node always has SharedArrayBuffer, and libraries such as webidl-conversions read it while they
  // load. WebView hides only the name: the type is still there behind shared WebAssembly memory.
  if (typeof globalThis.SharedArrayBuffer === "undefined") try {
    const value = new WebAssembly.Memory({initial: 0, maximum: 0, shared: true}).buffer.constructor;
    if (value !== ArrayBuffer) Object.defineProperty(globalThis, "SharedArrayBuffer", {value, writable: true, configurable: true});
  } catch {} // An older WebView without shared memory.
  // Node may wait on its main thread and a web page may not. One thread runs everything here, so
  // nothing can end a wait early: it lasts until its time is over.
  if (typeof Atomics !== "undefined") Atomics.wait = (array, index, value, timeout) => {
    if (Atomics.load(array, index) !== value) return "not-equal";
    const limit = timeout === undefined ? NaN : Number(timeout);
    if (!Number.isFinite(limit)) throw new Error("Atomics.wait needs a time limit on Android");
    const end = performance.now() + limit;
    while (performance.now() < end) {}
    return "timed-out";
  };
  const timers = new Map();
  const later = window.setTimeout.bind(window), cancel = window.clearTimeout.bind(window);
  const every = window.setInterval.bind(window), cancelEvery = window.clearInterval.bind(window);
  // HTTP phrases: Node.js v20.7.0, a71037ee5618c32c7c9e76d55f7d0640ab7f5e96, lib/_http_server.js.
  // Copyright Joyent, Inc. and other Node contributors.
  //
  // Permission is hereby granted, free of charge, to any person obtaining a
  // copy of this software and associated documentation files (the
  // "Software"), to deal in the Software without restriction, including
  // without limitation the rights to use, copy, modify, merge, publish,
  // distribute, sublicense, and/or sell copies of the Software, and to permit
  // persons to whom the Software is furnished to do so, subject to the
  // following conditions:
  //
  // The above copyright notice and this permission notice shall be included
  // in all copies or substantial portions of the Software.
  //
  // THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS
  // OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF
  // MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN
  // NO EVENT SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM,
  // DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR
  // OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE
  // USE OR OTHER DEALINGS IN THE SOFTWARE.
  const httpStatusCodes = {"100":"Continue","101":"Switching Protocols","102":"Processing","103":"Early Hints","200":"OK","201":"Created","202":"Accepted","203":"Non-Authoritative Information","204":"No Content","205":"Reset Content","206":"Partial Content","207":"Multi-Status","208":"Already Reported","226":"IM Used","300":"Multiple Choices","301":"Moved Permanently","302":"Found","303":"See Other","304":"Not Modified","305":"Use Proxy","307":"Temporary Redirect","308":"Permanent Redirect","400":"Bad Request","401":"Unauthorized","402":"Payment Required","403":"Forbidden","404":"Not Found","405":"Method Not Allowed","406":"Not Acceptable","407":"Proxy Authentication Required","408":"Request Timeout","409":"Conflict","410":"Gone","411":"Length Required","412":"Precondition Failed","413":"Payload Too Large","414":"URI Too Long","415":"Unsupported Media Type","416":"Range Not Satisfiable","417":"Expectation Failed","418":"I'm a Teapot","421":"Misdirected Request","422":"Unprocessable Entity","423":"Locked","424":"Failed Dependency","425":"Too Early","426":"Upgrade Required","428":"Precondition Required","429":"Too Many Requests","431":"Request Header Fields Too Large","451":"Unavailable For Legal Reasons","500":"Internal Server Error","501":"Not Implemented","502":"Bad Gateway","503":"Service Unavailable","504":"Gateway Timeout","505":"HTTP Version Not Supported","506":"Variant Also Negotiates","507":"Insufficient Storage","508":"Loop Detected","509":"Bandwidth Limit Exceeded","510":"Not Extended","511":"Network Authentication Required"};
  const hydratedHttp = new WeakSet();
  const nativeApis = new WeakMap(), nativeForms = new WeakMap(), nativeFields = new WeakMap();
  const nativeActions = new WeakMap(), nativeSubmits = new WeakMap(), nativeSearches = new WeakMap(), nativeQuickLooks = new WeakMap(), nativeLabels = new WeakMap();
  const inputFields = new Set(["TextField", "PasswordField", "TextArea", "Checkbox", "Dropdown", "DatePicker", "TagPicker", "FilePicker"]);
  let focusEvent = null;
  // Values that fields with storeValue asked to keep, and the draft this run was opened from.
  let storedValues = {}, draftValues = {};
  function reviveDate(key, value) {
    if (value && typeof value === "object" && !Array.isArray(value) &&
        Object.keys(value).length === 1 && typeof value.$date === "string") {
      const date = new Date(value.$date);
      if (!Number.isFinite(date.getTime())) throw new TypeError("Invalid Form date value");
      return date;
    }
    return value;
  }
  globalThis.__androidFormStored = encoded => { storedValues = JSON.parse(encoded, reviveDate); };
  // The generated start() reads its launch props with JSON.parse, which leaves a draft's dates as
  // text wrappers. Revive that one call; the extension itself never sees the replaced function.
  globalThis.__androidStart = (...args) => {
    const parse = JSON.parse;
    draftValues = parse(args[args.length - 1], reviveDate).launchProps?.draftValues ?? {};
    JSON.parse = text => { JSON.parse = parse; return parse(text, reviveDate); };
    try { return globalThis.__tinycast.start(...args); } finally { JSON.parse = parse; }
  };
  // An update of the extension can give a field's name to another kind of field. Its old value is no value for it.
  const isText = value => typeof value === "string";
  const fits = (kind, value) => kind === "Checkbox" ? typeof value === "boolean" : kind === "DatePicker" ? value === null || value instanceof Date
    : kind === "TagPicker" || kind === "FilePicker" ? Array.isArray(value) && value.every(isText) : isText(value);
  // Replaces only defaultValue, and stays the value reset() returns to. A value the extension controls
  // always wins. A draft fills a field once: a later screen may reuse the name for something else.
  // Extensions should fill in the draft themselves, but some only ask for it to be kept.
  function keptValue(props, kind) {
    if (kind === "PasswordField" || props.value !== undefined) return {};
    if (Object.hasOwn(draftValues, props.id)) {
      const defaultValue = draftValues[props.id];
      delete draftValues[props.id];
      if (fits(kind, defaultValue)) return {defaultValue};
    }
    return props.storeValue === true && Object.hasOwn(storedValues, props.id) && fits(kind, storedValues[props.id]) ? {defaultValue: storedValues[props.id]} : {};
  }
  // The generated wrapper captures a React value. Android's native editor may
  // have received another edit before that asynchronous render is published.
  // Supply only the matching field callback's event-time target.value; retain
  // the original API functions, props, static members and other event data.
  const fullDayDate = date => !!date && date.getMilliseconds() === 1;
  function nativeField(field, react, kind) {
    if (!nativeFields.has(field)) nativeFields.set(field, new Proxy(field, {
      get(target, name, receiver) {
        const value = Reflect.get(target, name, receiver);
        return kind === "DatePicker" && name === "isFullDay" && value === undefined ? fullDayDate : value;
      },
      apply(target, receiver, args) {
        const props = args[0];
        const [, publish] = react.useReducer(version => version + 1, 0), field = react.useRef(null);
        if (!props || typeof props !== "object") return Reflect.apply(target, receiver, args);
        const state = field.current ??= {edits: 0, initial: keptValue(props, kind)};
        // A controlled onChange can intentionally retain its previous value.
        // Publish that decision even without an application state update, so
        // the native optimistic editor can restore the authoritative value.
        // The count goes up only after the callback: a tree published halfway
        // through it, or for an earlier edit, says it is not the answer yet.
        const change = function (value) {
          try { return typeof props.onChange === "function" ? Reflect.apply(props.onChange, this, [value]) : undefined; }
          finally { state.edits++; publish(); }
        };
        const callback = (kind, original) => typeof original !== "function" ? original : function (event) {
          const current = focusEvent;
          if (!current || current.id !== props.id || current.kind !== kind) return Reflect.apply(original, this, [event]);
          return Reflect.apply(original, this, [{...event, target: {...event?.target, value: current.value}}]);
        };
        return Reflect.apply(target, receiver, [{...props, ...state.initial, __androidEdits: state.edits,
          onChange: change,
          onFocus: callback("focus", props.onFocus), onBlur: callback("blur", props.onBlur)}, ...args.slice(1)]);
      }
    }));
    return nativeFields.get(field);
  }
  // Lists and grids repeat a controlled searchText. Saying which text the
  // extension last received lets the native field tell a late answer from a new one.
  function nativeSearch(view, react) {
    if (!nativeSearches.has(view)) nativeSearches.set(view, new Proxy(view, {
      apply(target, receiver, args) {
        const props = args[0], received = react.useRef(undefined), [, publish] = react.useReducer(version => version + 1, 0);
        if (typeof props?.onSearchTextChange !== "function") return Reflect.apply(target, receiver, args);
        // Giving two searches the same answer changes no state. The native field
        // still has to learn that the answer covers the newer one.
        return Reflect.apply(target, receiver, [{...props, __androidSearchReceived: received.current,
          onSearchTextChange(text) {
            received.current = text;
            try { return Reflect.apply(props.onSearchTextChange, this, [text]); }
            finally { if (props.searchText !== undefined) publish(); }
          }}, ...args.slice(1)]);
      }
    }));
    return nativeSearches.get(view);
  }
  // SubmitForm loses its type in the generated generic Action projection.
  // Keep an Android-owned identity and validate after a fresh committed tree.
  // The returned Promise preserves the generated dispatcher's error handling.
  let submitSequence = 0, submitRevision = 0, submitView = null, submitDrainQueued = false;
  const pendingSubmits = new Set();
  function treeNodes(root) {
    const result = [], stack = root ? [root] : [];
    while (stack.length) {
      if (result.length >= 16384) return null;
      const node = stack.pop();
      if (!node || typeof node !== "object") continue;
      result.push(node);
      const children = Array.isArray(node.children) ? node.children : [];
      for (let index = children.length - 1; index >= 0; index--) stack.push(children[index]);
    }
    return result;
  }
  function readSubmitView(session, encodedTree) {
    const revision = ++submitRevision;
    if (!encodedTree.includes('"__tinycastFormSubmit"')) return null;
    try {
      const tree = JSON.parse(encodedTree), all = treeNodes(tree);
      if (!all) return null;
      const screens = all.filter(node => node.type === "__screen" && node.props?.active);
      const visible = treeNodes(screens.at(-1) || tree);
      const root = visible?.find(node => ["List", "Grid", "Detail", "Form"].includes(node.type));
      if (!root || root.id == null) return null;
      const actions = treeNodes(root.props?.actions), fields = treeNodes(root);
      if (!actions || !fields) return null;
      const owners = new Map();
      for (const action of actions) {
        const p = action.props || {}, token = p.__tinycastSubmitOwner;
        if (action.type !== "Action" || p.__tinycastFormSubmit !== true || typeof token !== "string") continue;
        const binding = {nativeId: String(action.id), signature: p.__tinycastSubmitSignature};
        owners.set(token, owners.has(token) ? null : binding);
      }
      const errors = root.type === "Form" && fields.some(node =>
        inputFields.has(String(node.type).replace(/^Form\./, "")) &&
        typeof node.props?.error === "string" && node.props.error.trim().length > 0);
      return {session, revision, rootId: String(root.id), type: root.type, owners, errors};
    } catch { return null; }
  }
  // Parsed on Android, the panels of a long list take ten times the memory of their text, and
  // people open one of them. A large view therefore sends the panel of each item as text.
  function packActions(encodedTree) {
    if (encodedTree.length < 500000) return encodedTree;
    const tree = JSON.parse(encodedTree);
    const visit = node => {
      if (node.type === "List.Item" || node.type === "Grid.Item") {
        if (node.props?.actions) node.props.actions = JSON.stringify(node.props.actions);
      } else node.children?.forEach(visit);
    };
    visit(tree);
    return JSON.stringify(tree);
  }
  function cancelSubmit(owner) {
    const ticket = owner.pending;
    owner.pending = null; pendingSubmits.delete(owner);
    ticket?.resolve(undefined);
  }
  function queueSubmitDrain() {
    if (submitDrainQueued || !pendingSubmits.size) return;
    submitDrainQueued = true;
    Promise.resolve().then(() => {
      submitDrainQueued = false;
      for (const owner of [...pendingSubmits]) {
        const ticket = owner.pending, view = submitView, binding = view?.owners.get(owner.token);
        if (!ticket) { pendingSubmits.delete(owner); continue; }
        if (view && view.revision <= ticket.revision) continue;
        owner.pending = null; pendingSubmits.delete(owner);
        if (!owner.active || !binding || !view || view.session !== ticket.session || view.rootId !== ticket.rootId ||
            view.type !== ticket.type || binding.nativeId !== ticket.nativeId || binding.signature !== ticket.signature ||
            owner.signature !== ticket.signature || view.errors || typeof owner.action !== "function") {
          ticket.resolve(undefined); continue;
        }
        if (view.type === "Form") AndroidHost.formSubmitted?.();
        try { ticket.resolve(Reflect.apply(owner.action, undefined, [])); }
        catch (error) { ticket.reject(error); }
      }
    });
  }
  function requestSubmit(owner) {
    if (owner.pending) return owner.pending.promise;
    const view = submitView, binding = view?.owners.get(owner.token);
    if (!owner.active || !view || !binding || binding.signature !== owner.signature) return Promise.resolve(undefined);
    const ticket = {...binding, session: view.session, rootId: view.rootId, type: view.type, revision: view.revision};
    ticket.promise = new Promise((resolve, reject) => { ticket.resolve = resolve; ticket.reject = reject; });
    owner.pending = ticket; pendingSubmits.add(owner);
    try { owner.publish(); queueSubmitDrain(); }
    catch (error) { owner.pending = null; pendingSubmits.delete(owner); ticket.reject(error); }
    return ticket.promise;
  }
  function nativeSubmit(submit, react) {
    if (!nativeSubmits.has(submit)) nativeSubmits.set(submit, new Proxy(submit, {
      apply(target, receiver, args) {
        const [, publish] = react.useReducer(version => version + 1, 0), reference = react.useRef(null);
        if (!reference.current) reference.current = {token: "android-submit-" + (++submitSequence), active: false, pending: null, publish};
        const owner = reference.current, element = Reflect.apply(target, receiver, args);
        const valid = react.isValidElement(element) && typeof element.props?.onAction === "function";
        const p = valid ? element.props : {};
        const signature = JSON.stringify([p.title ?? null, p.icon ?? null, p.shortcut ?? null, p.style ?? null, p.autoFocus ?? null]);
        react.useLayoutEffect(() => {
          owner.active = true;
          return () => { owner.active = false; cancelSubmit(owner); };
        }, [owner]);
        react.useLayoutEffect(() => { owner.action = valid ? p.onAction : null; owner.signature = signature; }, [owner, p.onAction, signature]);
        if (!valid) return element;
        return react.cloneElement(element, {__tinycastFormSubmit: true, __tinycastSubmitOwner: owner.token,
          __tinycastSubmitSignature: signature, onAction: () => requestSubmit(owner)});
      }
    }));
    return nativeSubmits.get(submit);
  }
  // The generated runtime turns Quick Look into an unnamed action that calls a desktop API. Name it,
  // so that Android opens its own preview, and give it Raycast's usual keys.
  function nativeQuickLook(action, react) {
    if (!nativeQuickLooks.has(action)) nativeQuickLooks.set(action, new Proxy(action, {
      apply(target, receiver, args) {
        const element = Reflect.apply(target, receiver, args);
        return react.cloneElement(element, {__androidQuickLook: true, shortcut: element.props.shortcut ?? {modifiers: ["cmd"], key: "y"}});
      }
    }));
    return nativeQuickLooks.get(action);
  }
  // The generated runtime writes an English title when the extension gives an action none. Name the
  // action, so that Android can show the title in the language of the launcher.
  const labelledActions = ["CopyToClipboard", "Paste", "OpenInBrowser", "OpenWith", "ShowInFinder", "Trash", "SubmitForm",
    "CreateSnippet", "CreateQuicklink", "ToggleQuickLook", "InstallMCPServer"];
  function nativeLabel(action, react, name) {
    if (!labelledActions.includes(name) || typeof action !== "function") return action;
    if (!nativeLabels.has(action)) nativeLabels.set(action, new Proxy(action, {
      apply(target, receiver, args) {
        const element = Reflect.apply(target, receiver, args);
        return args[0]?.title == null ? react.cloneElement(element, {__androidDefaultTitle: name}) : element;
      }
    }));
    return nativeLabels.get(action);
  }
  function nativeAction(action, react) {
    if (!nativeActions.has(action)) nativeActions.set(action, new Proxy(action, {
      get(target, name, receiver) {
        const value = nativeLabel(Reflect.get(target, name, receiver), react, name);
        if (name === "ToggleQuickLook" && typeof value === "function") return nativeQuickLook(value, react);
        return name === "SubmitForm" && typeof value === "function" ? nativeSubmit(value, react) : value;
      }
    }));
    return nativeActions.get(action);
  }
  // The generated AI namespace only rejects. `ask` goes to the provider set up in Droidcast instead.
  // Raycast's model names mean nothing to that provider, so it always uses the model chosen there.
  const nativeAis = new WeakMap(), asks = new Map();
  let askSequence = 0;
  function nativeAi(ai, load) {
    if (!nativeAis.has(ai)) nativeAis.set(ai, {...ai, ask(prompt, options) {
      const id = "ai-" + ++askSequence, events = new (load("events"))(), signal = options?.signal;
      const answer = new Promise((resolve, reject) => {
        const abort = () => {
          if (asks.delete(id)) AndroidHost.invoke(id + "-abort", "ai", "abort", JSON.stringify([id]));
          reject(Object.assign(new Error("The operation was aborted."), {name: "AbortError"}));
        };
        if (signal?.aborted) return abort();
        signal?.addEventListener("abort", abort);
        asks.set(id, {text: "", events, resolve, reject, done: () => signal?.removeEventListener("abort", abort)});
        AndroidHost.invoke(id, "ai", "ask", JSON.stringify([id, String(prompt ?? ""), options?.creativity ?? null]));
      });
      // Raycast returns a promise that is an event emitter as well.
      for (const name of ["on", "once", "off", "addListener", "prependListener", "removeListener", "removeAllListeners", "emit", "listenerCount"])
        answer[name] = (...args) => { const result = events[name](...args); return result === events ? answer : result; };
      return answer;
    }});
    return nativeAis.get(ai);
  }
  globalThis.__androidAi = {
    data(id, text) {
      const ask = asks.get(id);
      if (!ask) return;
      ask.text += text;
      try { ask.events.emit("data", text); } catch (error) { AndroidHost.failed(String(error?.stack || error)); }
    },
    settle(id, ok, payload) {
      const ask = asks.get(id);
      if (!asks.delete(id)) return;
      ask.done();
      if (ok) ask.resolve(ask.text); else ask.reject(new Error(payload));
    }
  };
  const environments = new WeakMap();
  function nativeEnvironment(environment, api) {
    if (!environments.has(environment)) environments.set(environment, new Proxy(environment, {
      get(target, name, receiver) {
        const value = Reflect.get(target, name, receiver);
        return name !== "canAccess" || typeof value !== "function" ? value : feature => {
          if (!feature || feature !== nativeAis.get(api.AI)) return value(feature);
          return JSON.parse(AndroidHost.invokeSync("ai", "canAccess", "[]")).value === true;
        };
      }
    }));
    return environments.get(environment);
  }
  function nativeApi(api, react, load) {
    if (!nativeApis.has(api)) nativeApis.set(api, new Proxy(api, {
      get(target, name, receiver) {
        const value = Reflect.get(target, name, receiver);
        if (name === "default" && value === target) return nativeApis.get(target);
        if (name === "AI" && value) return nativeAi(value, load);
        if (name === "environment" && value) return nativeEnvironment(value, target);
        if (name === "Action" && typeof value === "function") return nativeAction(value, react);
        if ((name === "List" || name === "Grid") && typeof value === "function") return nativeSearch(value, react);
        if (name === "SubmitFormAction" && typeof value === "function") return nativeSubmit(nativeLabel(value, react, "SubmitForm"), react);
        if (typeof name === "string" && name.endsWith("Action")) return nativeLabel(value, react, name.slice(0, -6));
        if (typeof name === "string" && name.startsWith("Form") && inputFields.has(name.slice(4)) && typeof value === "function")
          return nativeField(value, react, name.slice(4));
        if (name !== "Form" || typeof value !== "function") return value;
        if (!nativeForms.has(value)) nativeForms.set(value, new Proxy(value, {
          get(form, member, formReceiver) {
            const item = Reflect.get(form, member, formReceiver);
            return inputFields.has(member) && typeof item === "function" ? nativeField(item, react, member) : item;
          }
        }));
        return nativeForms.get(value);
      }
    }));
    return nativeApis.get(api);
  }
  globalThis.__androidDispatchFormFocus = (session, handle, id, kind, encodedValue) => {
    const previous = focusEvent;
    // Native trees encode Date values; callbacks still receive JavaScript Date.
    // Arrays of tag values/file paths retain their ordered string values.
    const values = JSON.parse(encodedValue, reviveDate);
    focusEvent = {id, kind, value: values[0]};
    try { return globalThis.__tinycast.dispatch(session, handle, "[]"); }
    finally { focusEvent = previous; }
  };
  // Raycast hands a toast's button the live toast, so the handler can hide or change it. The
  // generated runtime hands it a stand-in. An error there must stop the command, not vanish.
  const adapted = new WeakSet();
  function adaptToast(Toast) {
    adapted.add(Toast);
    const serialize = Toast.prototype._serialize;
    Toast.prototype._serialize = function () {
      const options = this._options;
      const live = action => typeof action?.onAction !== "function" ? action : {...action, onAction: () =>
        Promise.resolve().then(() => action.onAction(this)).catch(error => AndroidHost.failed(String(error?.stack || error)))};
      this._options = {...options, primaryAction: live(options.primaryAction), secondaryAction: live(options.secondaryAction)};
      try { return serialize.call(this); } finally { this._options = options; }
    };
  }
  // The generated zlib module refuses Brotli itself. Decoding is available on Android.
  function adaptZlib(zlib, load) {
    adapted.add(zlib);
    const {Buffer} = load("buffer"), {Transform} = load("stream");
    const decode = data => {
      const answer = JSON.parse(AndroidHost.invokeSync("zlib", "brotliDecompress", JSON.stringify([Buffer.from(data).toString("base64")])));
      if (answer.ok) return Buffer.from(answer.value, "base64");
      throw Object.assign(new Error(answer.error), {code: answer.code});
    };
    const members = {
      brotliDecompressSync: decode,
      brotliDecompress: (data, options, callback = options) => {
        let result, failure = null;
        try { result = decode(data); } catch (error) { failure = error; }
        Promise.resolve().then(() => callback(failure, result));
      },
      createBrotliDecompress: () => {
        const chunks = [];
        return new Transform({
          transform(chunk, encoding, done) { chunks.push(Buffer.from(chunk)); done(); },
          flush(done) { let result; try { result = decode(Buffer.concat(chunks)); } catch (error) { return done(error); } done(null, result); }
        });
      }
    };
    for (const name of Object.keys(members)) Object.defineProperty(zlib, name, {value: members[name], writable: true, enumerable: true, configurable: true});
  }
  // There are no sockets, but telling an address from a host name needs none.
  function adaptNet(net) {
    adapted.add(net);
    const isIPv4 = value => /^(?:(?:25[0-5]|2[0-4]\d|1\d\d|[1-9]?\d)(?:\.(?!$)|$)){4}$/.test(value);
    const isIPv6 = value => {
      const address = /^([^%]*)(?:%[\da-z.:-]+)?$/i.exec(value)?.[1];
      if (address === undefined) return false;
      const halves = address.split("::"), groups = halves.flatMap(half => half ? half.split(":") : []);
      let count = groups.length; // "::" stands for one or more groups of zeros, a trailing IPv4 address for two.
      if (halves.at(-1) && isIPv4(groups.at(-1))) { groups.pop(); count++; }
      return groups.every(group => /^[\da-f]{1,4}$/i.test(group)) && (halves.length === 1 ? count === 8 : halves.length === 2 && count < 8);
    };
    const members = {isIPv4, isIPv6, isIP: value => isIPv4(value) ? 4 : isIPv6(value) ? 6 : 0};
    for (const name of Object.keys(members)) Object.defineProperty(net, name, {value: members[name], writable: true, enumerable: true, configurable: true});
  }
  globalThis.__tinycastCompile = (code, filename) => {
    const compiled = new Function("exports", "require", "module", "__filename", "__dirname", code + "\n//# sourceURL=" + filename);
    return function (exports, require, module, path, directory) {
      "use strict";
      const androidRequire = new Proxy(require, {
        apply(target, receiver, args) {
          const value = Reflect.apply(target, receiver, args);
          const load = name => Reflect.apply(target, receiver, [name]);
          if (args[0] === "@raycast/api") {
            if (!adapted.has(value.Toast)) adaptToast(value.Toast);
            return nativeApi(value, load("react"), load);
          }
          if ((args[0] === "zlib" || args[0] === "node:zlib") && !adapted.has(value)) adaptZlib(value, load);
          if ((args[0] === "net" || args[0] === "node:net") && !adapted.has(value)) adaptNet(value);
          if ((args[0] === "http" || args[0] === "node:http") && !hydratedHttp.has(value)) {
            if (Object.keys(value.STATUS_CODES).length === 0) Object.assign(value.STATUS_CODES, httpStatusCodes);
            hydratedHttp.add(value);
          }
          return value;
        }
      });
      return Reflect.apply(compiled, this, [exports, androidRequire, module, path, directory]);
    };
  };
  globalThis.__tinycastHost = {
    invoke: (id, api, method, args) => AndroidHost.invoke(id, api, method, args),
    invokeSync: (api, method, args) => AndroidHost.invokeSync(api, method, args),
    render: (id, tree) => {
      submitView = readSubmitView(id, tree);
      AndroidHost.render(packActions(tree));
      queueSubmitDrain();
    },
    failed: (id, error) => {
      submitView = null;
      for (const owner of [...pendingSubmits]) cancelSubmit(owner);
      AndroidHost.failed(error);
    },
    finished: () => AndroidHost.finished(),
    navigationDepthChanged: (id, depth) => AndroidHost.depth(depth),
    fieldCommand: (command, id) => { if (command === "focus") AndroidHost.focusField?.(id); },
    log: (level, message) => { if (level === "error") AndroidHost.log(message); },
    startTimer: (id, delay, repeats) => {
      const tick = () => { if (!repeats) timers.delete(id); globalThis.__tinycast?.fireTimer(id); };
      timers.set(id, {handle: repeats ? every(tick, Math.max(4, delay)) : later(tick, delay), repeats});
    },
    clearTimer: id => { const t = timers.get(id); if (t) (t.repeats ? cancelEvery : cancel)(t.handle); timers.delete(id); }
  };
  globalThis.__androidStopTimers = () => { for (const id of [...timers.keys()]) __tinycastHost.clearTimer(id); };
})();

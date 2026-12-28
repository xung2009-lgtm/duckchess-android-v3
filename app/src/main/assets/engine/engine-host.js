/*
 * duckchess air-gapped Stockfish WebView host.
 * Engine binaries: bundled Stockfish 19 Lite WASM (stockfish.js 19.0.2, GPLv3),
 * automatically overridden when a newer verified Lite/Full build is saved in
 * filesDir/engine/; stockfish-asm.js is the last-resort ASM.JS fallback.
 *
 * Boot strategy (streaming-first for Android WebView memory safety):
 *   1) Launch direct streaming Worker("/stockfish.js") first. stockfish.js
 *      natively resolves /stockfish.wasm and stream-compiles it via
 *      WebAssembly.instantiateStreaming() without duplicating 99 MB in RAM.
 *   2) If direct streaming fails or times out, fall back to Blob URLs
 *      (fetch /stockfish.js + /stockfish.wasm -> Worker(jsBlobUrl + "#" + wasmBlobUrl)).
 *   3) Only if both WASM attempts fail or time out, fall back to /stockfish-asm.js
 *      and emit the exact diagnostic reason via DuckEngineBridge.onFallback().
 *
 * https://github.com/nmrugg/stockfish.js
 */
(function() {
  "use strict";

  var bridgeToken = typeof window.__DUCK_BRIDGE_TOKEN__ === "string" ? window.__DUCK_BRIDGE_TOKEN__ : "";
  var lastBridgeIssue = null;
  try {
    delete window.__DUCK_BRIDGE_TOKEN__;
  } catch (e) {
    window.__DUCK_BRIDGE_TOKEN__ = undefined;
    lastBridgeIssue = e;
  }

  var MAX_MSG_CHARS = 4096;
  var WASM_TIMEOUT_MS = 35000;

  var worker = null;
  var blobUrls = [];
  var mode = "init"; // "stream" | "blob" | "asm"
  var gotAnyUci = false;
  var terminated = false;
  var pendingCmds = [];
  var wasmFallbackTimer = null;
  var failureReasons = [];

  function clampText(val) {
    var s = typeof val === "string" ? val : String(val == null ? "" : val);
    return s.length <= MAX_MSG_CHARS ? s : s.slice(0, MAX_MSG_CHARS);
  }

  function recordFailure(tag, reason) {
    var clean = tag + ": " + String(reason || "unknown").slice(0, 180);
    failureReasons.push(clean);
    if (failureReasons.length > 4) failureReasons.shift();
  }

  function emitBooted() {
    if (terminated) return;
    try {
      if (window.DuckEngineBridge && typeof window.DuckEngineBridge.onBooted === "function") {
        window.DuckEngineBridge.onBooted(bridgeToken);
      }
    } catch (err) {
      lastBridgeIssue = err;
    }
  }

  function emitLine(line) {
    if (terminated) return;
    try {
      if (window.DuckEngineBridge && typeof window.DuckEngineBridge.onUciLine === "function") {
        window.DuckEngineBridge.onUciLine(bridgeToken, clampText(line));
      }
    } catch (err) {
      lastBridgeIssue = err;
    }
  }

  function emitFallback(reason) {
    if (terminated) return;
    try {
      if (window.DuckEngineBridge && typeof window.DuckEngineBridge.onFallback === "function") {
        window.DuckEngineBridge.onFallback(bridgeToken, clampText(reason));
      }
    } catch (err) {
      lastBridgeIssue = err;
    }
  }

  function emitError(msg) {
    if (terminated) return;
    try {
      if (window.DuckEngineBridge && typeof window.DuckEngineBridge.onEngineError === "function") {
        window.DuckEngineBridge.onEngineError(bridgeToken, clampText(msg));
      }
    } catch (err) {
      lastBridgeIssue = err;
    }
  }

  function clearWasmFallbackTimer() {
    if (wasmFallbackTimer !== null) {
      clearTimeout(wasmFallbackTimer);
      wasmFallbackTimer = null;
    }
  }

  function revokeBlobs() {
    while (blobUrls.length > 0) {
      var u = blobUrls.pop();
      try {
        URL.revokeObjectURL(u);
      } catch (err) {
        lastBridgeIssue = err;
      }
    }
  }

  function terminateCurrentWorker() {
    if (worker) {
      try {
        worker.terminate();
      } catch (err) {
        lastBridgeIssue = err;
      }
      worker = null;
    }
  }

  function flushUnsentPending() {
    if (terminated || !worker || pendingCmds.length === 0) return;
    for (var i = 0; i < pendingCmds.length; i++) {
      if (!pendingCmds[i].sent) {
        try {
          worker.postMessage(pendingCmds[i].cmd);
          pendingCmds[i].sent = true;
        } catch (err) {
          lastBridgeIssue = err;
        }
      }
    }
  }

  function replayAllPending() {
    if (terminated || !worker || pendingCmds.length === 0) return;
    for (var i = 0; i < pendingCmds.length; i++) {
      try {
        worker.postMessage(pendingCmds[i].cmd);
        pendingCmds[i].sent = true;
      } catch (err) {
        lastBridgeIssue = err;
      }
    }
  }

  function flushPendingOnFirstUci() {
    if (gotAnyUci || terminated) return;
    gotAnyUci = true;
    clearWasmFallbackTimer();
    flushUnsentPending();
    pendingCmds.length = 0;
  }

  function armWasmTimeout() {
    clearWasmFallbackTimer();
    if (terminated || gotAnyUci || mode === "asm") return;
    wasmFallbackTimer = setTimeout(function() {
      wasmFallbackTimer = null;
      if (!terminated && !gotAnyUci && mode !== "asm") {
        advanceFallback("startup timeout " + Math.round(WASM_TIMEOUT_MS / 1000) + "s");
      }
    }, WASM_TIMEOUT_MS);
  }

  function createWorkerWithHandlers(scriptUrl) {
    if (terminated) return null;
    var w = new Worker(scriptUrl);
    w.onmessage = function(ev) {
      if (terminated || worker !== w) return;
      var line = typeof ev.data === "string" ? ev.data : String(ev.data || "");
      flushPendingOnFirstUci();
      emitLine(line);
    };
    w.onerror = function(err) {
      if (terminated || worker !== w) return;
      var msg = (err && err.message) ? err.message : "worker error";
      if (err && typeof err.preventDefault === "function") err.preventDefault();
      if (mode !== "asm" && !gotAnyUci) {
        advanceFallback(msg);
      } else {
        emitError(msg);
      }
    };
    w.onmessageerror = function() {
      if (terminated || worker !== w) return;
      if (mode !== "asm" && !gotAnyUci) {
        advanceFallback("worker message error");
      } else {
        emitError("worker message error");
      }
    };
    return w;
  }

  function startAsmFallback(reason) {
    if (terminated || gotAnyUci || mode === "asm") return false;
    mode = "asm";
    clearWasmFallbackTimer();
    terminateCurrentWorker();
    revokeBlobs();
    var summary = failureReasons.length > 0 ? failureReasons.join(" | ") : String(reason || "wasm failed");
    emitFallback(summary);
    try {
      worker = createWorkerWithHandlers("/stockfish-asm.js");
      replayAllPending();
      return true;
    } catch (e) {
      emitError(e && e.message ? e.message : String(e));
      return false;
    }
  }

  function makeWasmShimCode(wasmFetchUrl) {
    return "(function(){if(typeof WebAssembly==='object'&&typeof WebAssembly.instantiateStreaming==='function'){var orig=WebAssembly.instantiateStreaming;WebAssembly.instantiateStreaming=function(src,imp){return Promise.resolve(src).then(function(r){var c=r&&typeof r.clone==='function'?r.clone():null;return orig(r,imp).catch(function(){if(c)return c.arrayBuffer().then(function(b){return WebAssembly.instantiate(b,imp);});return fetch(" + JSON.stringify(wasmFetchUrl) + ").then(function(fr){return fr.arrayBuffer();}).then(function(b){return WebAssembly.instantiate(b,imp);});});});};}})();\n";
  }

  function startStreamWasm() {
    if (terminated || gotAnyUci || mode === "stream" || mode === "asm") return false;
    mode = "stream";
    clearWasmFallbackTimer();
    terminateCurrentWorker();
    revokeBlobs();
    try {
      var workerUrl = "/stockfish.js";
      if (hasBlob && typeof location === "object" && location.origin && location.origin !== "null") {
        var absJs = location.origin + "/stockfish.js";
        var absWasm = location.origin + "/stockfish.wasm";
        var shimJs = makeWasmShimCode(absWasm) + "importScripts(" + JSON.stringify(absJs) + ");\n";
        var shimUrl = URL.createObjectURL(new Blob([shimJs], { type: "application/javascript" }));
        blobUrls.push(shimUrl);
        workerUrl = shimUrl + "#" + encodeURIComponent(absWasm);
      }
      worker = createWorkerWithHandlers(workerUrl);
      replayAllPending();
      if (pendingCmds.length > 0) armWasmTimeout();
      return true;
    } catch (e) {
      return advanceFallback(e && e.message ? e.message : "stream worker failed");
    }
  }

  function advanceFallback(reason) {
    if (terminated || gotAnyUci) return false;
    if (mode === "stream") {
      recordFailure("stream", reason);
      if (hasBlob && typeof fetch === "function") {
        return startBlobWasm();
      }
      recordFailure("blob", "Blob/fetch unsupported");
      return startAsmFallback(reason);
    }
    if (mode === "blob") {
      recordFailure("blob", reason);
      return startAsmFallback(reason);
    }
    return false;
  }

  function startBlobWasm() {
    if (terminated || gotAnyUci || mode === "blob" || mode === "asm") return false;
    mode = "blob";
    clearWasmFallbackTimer();
    terminateCurrentWorker();
    revokeBlobs();
    if (pendingCmds.length > 0) armWasmTimeout();
    var jsText = null;
    Promise.all([
      fetch("/stockfish.js", { credentials: "same-origin" }).then(function(r) {
        if (!r.ok) throw new Error("fetch js HTTP " + r.status);
        return r.text();
      }),
      fetch("/stockfish.wasm", { credentials: "same-origin" }).then(function(r) {
        if (!r.ok) throw new Error("fetch wasm HTTP " + r.status);
        return r.arrayBuffer();
      })
    ]).then(function(parts) {
      if (terminated || gotAnyUci || mode !== "blob") return;
      jsText = parts[0];
      var wasmBuf = parts[1];
      parts[0] = null;
      parts[1] = null;

      var wasmUrl = URL.createObjectURL(new Blob([wasmBuf], { type: "application/wasm" }));
      wasmBuf = null;
      blobUrls.push(wasmUrl);

      var shim = makeWasmShimCode(wasmUrl);
      var jsUrl = URL.createObjectURL(new Blob([shim, jsText], { type: "application/javascript" }));
      jsText = null;
      blobUrls.push(jsUrl);

      var workerUrl = jsUrl + "#" + encodeURIComponent(wasmUrl);
      worker = createWorkerWithHandlers(workerUrl);
      replayAllPending();
      if (pendingCmds.length > 0) armWasmTimeout();
    }).catch(function(e) {
      if (terminated || gotAnyUci || mode !== "blob") return;
      var msg = e && e.message ? e.message : String(e);
      advanceFallback(msg);
    });
    return true;
  }

  window.addEventListener("unhandledrejection", function(ev) {
    if (terminated) return;
    var msg = ev && ev.reason ? (ev.reason.message || String(ev.reason)) : "unhandledrejection";
    if (!gotAnyUci && mode !== "asm") {
      if (ev && typeof ev.preventDefault === "function") ev.preventDefault();
      advanceFallback(msg);
      return;
    }
    if (!gotAnyUci) {
      emitError(msg);
    }
  });

  window.__terminateEngine = function() {
    terminated = true;
    clearWasmFallbackTimer();
    pendingCmds.length = 0;
    terminateCurrentWorker();
    revokeBlobs();
    return lastBridgeIssue === null;
  };

  window.sendUci = function(cmd) {
    if (terminated || typeof cmd !== "string" || cmd.length === 0 || cmd.length > 256) return;
    var sentNow = false;
    if (worker) {
      try {
        worker.postMessage(cmd);
        sentNow = true;
      } catch (err) {
        lastBridgeIssue = err;
      }
    }
    if (!gotAnyUci) {
      if (pendingCmds.length < 32) {
        pendingCmds.push({ cmd: cmd, sent: sentNow });
      }
      if (mode !== "asm" && wasmFallbackTimer === null) {
        armWasmTimeout();
      }
    }
  };

  var hasWasm = typeof WebAssembly === "object" && typeof WebAssembly.instantiate === "function";
  var hasBlob = typeof Blob === "function" && typeof URL === "function" && typeof URL.createObjectURL === "function";
  if (!hasWasm) {
    recordFailure("wasm", "WebAssembly unsupported");
    startAsmFallback("WebAssembly unsupported");
  } else {
    startStreamWasm();
  }

  emitBooted();
})();

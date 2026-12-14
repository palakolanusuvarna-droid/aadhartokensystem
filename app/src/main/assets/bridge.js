// యాప్ లోపల: ఫైల్ డౌన్‌లోడ్ (blob/data) మరియు window.print() ను Android కి పంపుతుంది.
(function () {
  if (window.__aadharBridge) return;
  window.__aadharBridge = true;
  if (typeof AndroidApp === 'undefined') return;

  function send(o) {
    try { AndroidApp.postMessage(JSON.stringify(o)); } catch (e) {}
  }

  var blobs = {};
  var origCreate = URL.createObjectURL;
  URL.createObjectURL = function (obj) {
    var u = origCreate.apply(URL, arguments);
    try { if (obj instanceof Blob) blobs[u] = obj; } catch (e) {}
    return u;
  };

  function saveBlob(blob, name) {
    var r = new FileReader();
    r.onload = function () {
      var s = String(r.result);
      send({ type: 'save', name: name || '', mime: blob.type || 'application/octet-stream', b64: s.slice(s.indexOf(',') + 1) });
    };
    r.readAsDataURL(blob);
  }

  function handleHref(href, name) {
    if (!href) return false;
    if (href.indexOf('blob:') === 0) {
      if (blobs[href]) { saveBlob(blobs[href], name); return true; }
      fetch(href).then(function (r) { return r.blob(); }).then(function (b) { saveBlob(b, name); });
      return true;
    }
    if (href.indexOf('data:') === 0) {
      var m = href.match(/^data:([^;,]*)?((?:;[^;,]*)*?)(;base64)?,([\s\S]*)$/);
      if (!m) return false;
      var b64 = m[3] ? m[4] : btoa(unescape(encodeURIComponent(decodeURIComponent(m[4]))));
      send({ type: 'save', name: name || '', mime: m[1] || 'application/octet-stream', b64: b64 });
      return true;
    }
    return false;
  }

  function isDownload(a) {
    if (!a || !a.getAttribute) return false;
    var h = a.getAttribute('href') || '';
    return a.hasAttribute('download') || /^(blob:|data:)/.test(h);
  }

  var origClick = HTMLAnchorElement.prototype.click;
  HTMLAnchorElement.prototype.click = function () {
    if (isDownload(this) && handleHref(this.href, this.getAttribute('download'))) return;
    return origClick.apply(this, arguments);
  };

  document.addEventListener('click', function (ev) {
    var t = ev.target;
    var a = t && t.closest ? t.closest('a') : null;
    if (isDownload(a) && handleHref(a.href, a.getAttribute('download'))) {
      ev.preventDefault();
      ev.stopPropagation();
    }
  }, true);

  var origOpen = window.open;
  window.open = function (u) {
    if (typeof u === 'string' && /^(blob:|data:)/.test(u) && handleHref(u, '')) return null;
    return origOpen.apply(window, arguments);
  };

  window.print = function () { send({ type: 'print' }); };
})();

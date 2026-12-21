package app.barebone.webview

/** The document-start script of agent-made apps: page errors go to the console, and the blocking dialogs do nothing. */
object LocalPageHook {
    /** Texts are cut in the page, so a huge console string is never built. */
    val JS = """
(function(){
  function clip(v) {
    var s = (v && typeof v === 'object' && v.stack) ? String(v.stack) : String(v == null ? '' : v);
    return s.length > 400 ? s.slice(0, 400) : s;
  }
  window.addEventListener('error', function(e) {
    var loc = (e.filename || '') + ':' + (e.lineno || 0);
    console.error('[uncaught] ' + clip(e.message || 'error') + ' @' + clip(loc));
  });
  window.addEventListener('unhandledrejection', function(e) {
    console.error('[uncaught] unhandled ' + clip(e.reason));
  });
  window.addEventListener('securitypolicyviolation', function(e) {
    console.error('[csp] ' + clip((e.effectiveDirective || '') + ' ' + (e.blockedURI || '') + ' ' + (e.sourceFile || '')));
  });
  try { window.alert = function(){ console.warn('alert is disabled; use dialog()'); }; } catch (e) {}
  try { window.confirm = function(){ console.warn('confirm is disabled; use dialog()'); return false; }; } catch (e) {}
  try { window.prompt = function(){ console.warn('prompt is disabled; use dialog()'); return null; }; } catch (e) {}
})();
"""
}

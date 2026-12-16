package app.deft.webview

/**
 * Theme variables for a website on its own origin: the launcher's `--deft-*` custom properties, nothing else
 * (no `/_deft/v1/` components, no color-scheme, no theme-color). Injected at document start and again when the
 * theme changes. Pure.
 */
object RemoteTheme {
    const val STYLE_ID = "deft-theme-vars"
    private val NAME = Regex("^--deft-[a-z0-9-]+$")

    /** `:root{--deft-x:v;...}`; a name that is not `--deft-*` or a value with `;{}<` is dropped. */
    fun css(vars: List<Pair<String, String>>): String =
        vars.filter { (name, value) -> NAME.matches(name) && value.none { it in ";{}<\\" } }
            .joinToString(separator = "", prefix = ":root{", postfix = "}") { (n, v) -> "$n:$v;" }

    /**
     * A script that puts [css] in `<style id="deft-theme-vars">`, replacing an earlier one. When the site's own CSP
     * forbids inline styles, the variables go on the root element's style through the CSSOM instead, which the CSP
     * does not govern.
     */
    fun js(vars: List<Pair<String, String>>): String {
        val text = css(vars)
        val pairs = vars.filter { (n, v) -> NAME.matches(n) && v.none { it in ";{}<\\" } }
            .joinToString(",", "[", "]") { (n, v) -> "[${quote(n)},${quote(v)}]" }
        return """
            (function(){try{
              var css=${quote(text)},vars=$pairs,id='$STYLE_ID';
              function put(){
                var root=document.documentElement;if(!root)return false;
                var el=document.getElementById(id);
                if(!el){el=document.createElement('style');el.id=id;(document.head||root).appendChild(el);}
                if(el.textContent!==css)el.textContent=css;
                if(!el.sheet||!el.sheet.cssRules||!el.sheet.cssRules.length){
                  for(var i=0;i<vars.length;i++)root.style.setProperty(vars[i][0],vars[i][1]);
                }
                return true;
              }
              if(!put())document.addEventListener('readystatechange',put,{once:true});
            }catch(e){}})();
        """.trimIndent()
    }

    /** A JS string literal (double quotes), safe inside a script element too. */
    fun quote(s: String): String {
        val b = StringBuilder("\"")
        for (c in s) {
            when {
                c == '"' -> b.append("\\\"")
                c == '\\' -> b.append("\\\\")
                c == '<' -> b.append("\\u003c")
                c == '\n' -> b.append("\\n")
                c.code < 0x20 || c == ' ' || c == ' ' -> b.append(String.format("\\u%04x", c.code))
                else -> b.append(c)
            }
        }
        return b.append('"').toString()
    }
}

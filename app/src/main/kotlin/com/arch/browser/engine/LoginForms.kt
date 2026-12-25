package com.arch.browser.engine

import org.json.JSONObject

/** Scripts that read and fill sign-in forms. They run in the main frame only and never look into other frames. */
object LoginForms {

    // Strict mode matters: in sloppy mode a page's event handler could read the source of the
    // function that called it, password included.
    private const val FIND = """'use strict';
function shown(e){return !e.disabled&&!e.readOnly&&e.getClientRects().length>0&&getComputedStyle(e).visibility!=='hidden'}
var all=Array.prototype.slice.call(document.querySelectorAll('input')).filter(shown);
function names(e){return /^(text|email|tel)$/.test(e.type)}
function userFor(p){
var before=all.slice(0,all.indexOf(p)).filter(function(e){return names(e)&&e.form===p.form});
return before.filter(function(e){return /username|email/.test(e.autocomplete)}).pop()||before.pop()}
var passwords=all.filter(function(e){return e.type==='password'});
var user=all.filter(function(e){return names(e)&&/username/.test(e.autocomplete)})[0];
"""

    /** Is there something to fill? Answers `true` or `false`. */
    const val PROBE = "(function(){$FIND return passwords.length>0||!!user})()"

    /**
     * The page must be https on exactly `host` (`location.host`, so with the port) when the script runs;
     * the address Android reports may already be that of the next page. This comes before anything a page
     * could have replaced: `location` and `top` can't be.
     */
    private const val HERE = "'use strict';" +
        "if(location.protocol!=='https:'||location.host!==host||window!==window.top)return 'moved';"

    /** What the user typed, as "user\npassword", or "moved", or null. With several passwords (old, new, repeated) the last one counts. */
    fun read(host: String): String = "(function(host){$HERE" +
        "return (function(){$FIND var p=passwords.filter(function(e){return e.value}).pop()||passwords[0];" +
        "var u=p?userFor(p):user;return ${bounded("[u?u.value:'',p?p.value:''].join('\\n')", 10_000)}})()})(${JSONObject.quote(host)})"

    /**
     * Fills only on a page of [host].
     * Answers "filled", "user" (a form that asks for the name first), "none" or "moved".
     */
    fun fill(host: String, username: String, password: String): String {
        val args = listOf(host, username, password).joinToString(",") { JSONObject.quote(it) }
        return "(function(host,name,secret){$HERE" +
            "return (function(){$FIND" +
            // The page may track the value through its own setter (React does), so use the original one.
            "function put(e,v){Object.getOwnPropertyDescriptor(HTMLInputElement.prototype,'value').set.call(e,v);" +
            "e.dispatchEvent(new Event('input',{bubbles:true}));e.dispatchEvent(new Event('change',{bubbles:true}))}" +
            "var p=passwords.filter(function(e){return e.autocomplete!=='new-password'})[0]||passwords[0];" +
            "var u=p?userFor(p):user;" +
            "if(u&&name)put(u,name);" +
            "if(p)put(p,secret);" +
            "return p?'filled':u&&name?'user':'none'})()})($args)"
    }
}

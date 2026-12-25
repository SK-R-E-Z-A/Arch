package com.arch.browser.engine

/**
 * [js], but null unless it gives a string of at most [max] characters. The page may have replaced every
 * function [js] calls, but it can't fake the length of a string. A limit in Kotlin comes too late: WebView
 * has copied the whole answer by then.
 */
fun bounded(js: String, max: Int) = "(()=>{const r=$js;return typeof r==='string'&&r.length<=$max?r:null})()"

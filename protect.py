#!/usr/bin/env python3
"""Pack a single-file web app into a protected loader.
Usage: python protect.py SOURCE.html OUTPUT.html [host1,host2,...]
The output page: refuses bots / other domains / iframes, hides the source from View-Source,
and blocks copy / right-click / DevTools shortcuts. This is a deterrent, not real security."""
import sys, gzip, base64, secrets, string
src, out = sys.argv[1], sys.argv[2]
hosts = (sys.argv[3] if len(sys.argv) > 3 else "arifelettrico.netlify.app").split(",")
data = open(src, "rb").read()
gz = gzip.compress(data, 9, mtime=0)
key = "".join(secrets.choice(string.ascii_letters + string.digits) for _ in range(14))
xored = bytes(b ^ ord(key[i % len(key)]) for i, b in enumerate(gz))
payload = base64.b64encode(xored).decode()
HOSTS = "[" + ",".join('"%s"' % h.strip() for h in hosts) + "]"
LOADER = r'''<!doctype html>
<html lang="bn"><head><meta charset="utf-8"><title>Arif Elettrico</title>
<meta name="viewport" content="width=device-width,initial-scale=1,viewport-fit=cover">
<meta name="robots" content="noindex,nofollow,noarchive,nosnippet,noimageindex,noai,noimageai">
<meta name="googlebot" content="noindex,nofollow,noarchive,nosnippet">
<meta name="tdm-reservation" content="1">
<meta name="theme-color" content="#001124">
<meta name="apple-mobile-web-app-capable" content="yes">
<meta name="apple-mobile-web-app-status-bar-style" content="black-translucent">
<link rel="manifest" href="manifest.webmanifest">
<link rel="icon" type="image/png" sizes="32x32" href="favicon-32.png">
<link rel="icon" type="image/png" sizes="192x192" href="icon-192.png">
<link rel="apple-touch-icon" sizes="180x180" href="apple-touch-icon.png">
<style>html,body{margin:0;height:100%;background:#001124;overflow:hidden}#s{position:fixed;inset:0;background:#001124;display:grid;place-items:center;color:#cbd5e1;font:700 13px sans-serif}</style>
</head><body><div id="s" aria-label="AriTrico"></div><noscript>এই অ্যাপ চালাতে JavaScript দরকার।</noscript>
<!-- (c) 2026 Arif. All rights reserved. Copying, scraping, text-and-data mining and AI training are prohibited without written permission. -->
<script>(function(){
var H=__HOSTS__,DEV=true,K="__KEY__",P="__PAYLOAD__";
var s=document.getElementById("s"),h=location.hostname;
function showMsg(m){s.textContent=m}
var ok=!h||h==="localhost"||h==="127.0.0.1"||H.some(function(x){return h===x||h.slice(-(x.length+2))==="--"+x||h.slice(-(x.length+1))==="."+x});
var bot=navigator.webdriver||/googlebot|bingbot|gptbot|chatgpt|oai-searchbot|claudebot|claude-web|anthropic|perplexity|ccbot|bytespider|amazonbot|applebot|facebookbot|yandexbot|baiduspider|duckduckbot|ahrefsbot|semrushbot|mj12bot|dotbot|petalbot|diffbot|imagesift|cohere|omgili|youbot|slurp|crawler|spider|scrapy|headless|phantomjs|puppeteer|playwright|selenium|python-requests|curl|wget|httrack/i.test(navigator.userAgent);
if(!ok||bot||self!==top){showMsg("Access denied");return}
if(typeof DecompressionStream==="undefined"){showMsg("ব্রাউজার আপডেট করুন");return}
function guard(){
 var d=document,tg=function(e){return e.target&&/^(INPUT|TEXTAREA|SELECT)$/.test(e.target.tagName)};
 ["contextmenu","copy","cut","dragstart","selectstart"].forEach(function(t){d.addEventListener(t,function(e){if(!tg(e))e.preventDefault()},true)});
 d.addEventListener("keydown",function(e){var k=(e.key||"").toLowerCase(),c=e.ctrlKey||e.metaKey;
  if(k==="f12"||(c&&(k==="u"||k==="s"||k==="p"))||(c&&e.shiftKey&&"ijck".indexOf(k)>-1)||(e.metaKey&&e.altKey&&"ijuc".indexOf(k)>-1)){e.preventDefault();e.stopPropagation()}},true);
 if(DEV&&matchMedia("(pointer:fine)").matches&&!("ontouchstart" in window)){
  setInterval(function(){var o=(outerWidth-innerWidth>240)||(outerHeight-innerHeight>320);d.documentElement.style.display=o?"none":""},1000)}
}
var b=atob(P),n=b.length,u=new Uint8Array(n);
for(var i=0;i<n;i++)u[i]=b.charCodeAt(i)^K.charCodeAt(i%K.length);
new Response(new Blob([u]).stream().pipeThrough(new DecompressionStream("gzip"))).text().then(function(t){
 document.open();document.write(t);document.close();guard();
}).catch(function(){showMsg("লোড করা যায়নি — পেজ রিলোড করুন")});
})();</script></body></html>
'''
html = LOADER.replace("__HOSTS__", HOSTS).replace("__KEY__", key).replace("__PAYLOAD__", payload)
open(out, "w", encoding="utf-8").write(html)
print("packed %d KB -> %d KB" % (len(data) // 1024, len(html) // 1024))

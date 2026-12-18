/* 业务页全站背景视频：优先播放 /videos/site-bg.mp4（高清、静音循环铺满），
   文件不存在或加载失败时自动移除，回退到 app.css 里的 GIF 背景。 */
(function () {
    'use strict';
    function mount() {
        var v = document.createElement('video');
        v.className = 'site-bg-video';
        v.muted = true;
        v.loop = true;
        v.autoplay = true;
        v.playsInline = true;
        v.setAttribute('muted', '');
        v.setAttribute('playsinline', '');
        v.setAttribute('aria-hidden', 'true');
        v.preload = 'auto';
        var s = document.createElement('source');
        s.src = '/videos/site-bg.mp4';
        s.type = 'video/mp4';
        s.addEventListener('error', function () { v.remove(); });
        v.appendChild(s);
        document.body.insertBefore(v, document.body.firstChild);
        var p = v.play();
        if (p && p.catch) { p.catch(function () {}); }
    }
    if (document.readyState === 'loading') {
        document.addEventListener('DOMContentLoaded', mount);
    } else {
        mount();
    }
})();

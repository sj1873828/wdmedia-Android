// wdmedia Application Engine
let serverHost = localStorage.getItem('wdmedia_server_ip') || "192.168.1.116";
let serverPort = localStorage.getItem('wdmedia_server_port') || "200";

const wdDiag = {
    _enabledCache: null,
    _lastSyncMs: 0,
    isEnabled() {
        const now = Date.now();
        if (this._enabledCache === null || (now - this._lastSyncMs) > 1500) {
            this._lastSyncMs = now;
            if (window.AndroidBridge && window.AndroidBridge.isLogsEnabled) {
                try {
                    this._enabledCache = !!window.AndroidBridge.isLogsEnabled();
                } catch (e) {
                    this._enabledCache = false;
                }
            } else {
                this._enabledCache = localStorage.getItem('wdmedia_logs_enabled') === 'true';
            }
        }
        return this._enabledCache;
    },
    invalidateCache() {
        this._enabledCache = null;
        this._lastSyncMs = 0;
    },
    setContext(screen, action, operation) {
        if (!this.isEnabled()) return;
        try {
            if (window.AndroidBridge && window.AndroidBridge.setDiagnosticContext) {
                window.AndroidBridge.setDiagnosticContext(screen || '', action || '', operation || '');
            }
        } catch (e) {}
    },
    logInfo(tag, msg) {
        if (!this.isEnabled()) return;
        try {
            if (window.AndroidBridge && window.AndroidBridge.logDiagnosticEvent) {
                window.AndroidBridge.logDiagnosticEvent('INFO', tag, String(msg || ''));
            }
        } catch (e) {}
    },
    logWarn(tag, msg) {
        if (!this.isEnabled()) return;
        try {
            if (window.AndroidBridge && window.AndroidBridge.logDiagnosticEvent) {
                window.AndroidBridge.logDiagnosticEvent('WARN', tag, String(msg || ''));
            }
        } catch (e) {}
    },
    logError(tag, msg, err) {
        if (!this.isEnabled()) return;
        try {
            const stack = err && err.stack ? `\n${err.stack}` : (err && err.message ? `: ${err.message}` : '');
            if (window.AndroidBridge && window.AndroidBridge.logDiagnosticEvent) {
                window.AndroidBridge.logDiagnosticEvent('ERROR', tag, `${msg}${stack}`);
            }
        } catch (e) {}
    },
    logPerf(tag, durationMs, detail) {
        if (!this.isEnabled()) return;
        try {
            if (window.AndroidBridge && window.AndroidBridge.logPerfEvent) {
                window.AndroidBridge.logPerfEvent(tag, Math.round(durationMs), String(detail || ''));
            }
        } catch (e) {}
    }
};

window.addEventListener('error', (event) => {
    const src = event.filename ? event.filename.split('/').pop() : 'app.js';
    wdDiag.logError('JS_UNCAUGHT', `${event.message || 'Error JS'} (${src}:${event.lineno || 0}:${event.colno || 0})`, event.error);
});

window.addEventListener('unhandledrejection', (event) => {
    const reason = event && event.reason;
    const msg = reason && reason.message ? reason.message : String(reason || 'Promesa rechazada');
    wdDiag.logError('JS_PROMISE', `UnhandledRejection: ${msg}`, reason);
});

(function initScrollJankMonitor() {
    let rafActive = false;
    let lastFrameTs = 0;
    let lastScrollTs = 0;
    let slowCount = 0;
    let maxFrameDelta = 0;
    let lastReportTs = 0;

    function tick(ts) {
        if (!wdDiag.isEnabled() || (ts - lastScrollTs) > 250) {
            rafActive = false;
            lastFrameTs = 0;
            return;
        }
        if (lastFrameTs > 0) {
            const delta = ts - lastFrameTs;
            if (delta >= 180) {
                wdDiag.logPerf('SCROLL_STALL', delta, `Pausa larga en scroll (${Math.round(delta)}ms)`);
            } else if (delta >= 45) {
                slowCount++;
                if (delta > maxFrameDelta) maxFrameDelta = delta;
                if (slowCount >= 3 && (ts - lastReportTs) >= 2000) {
                    wdDiag.logPerf('SCROLL_JANK', maxFrameDelta, `${slowCount} frames lentos durante scroll (max=${Math.round(maxFrameDelta)}ms)`);
                    slowCount = 0;
                    maxFrameDelta = 0;
                    lastReportTs = ts;
                }
            }
        }
        lastFrameTs = ts;
        requestAnimationFrame(tick);
    }

    window.addEventListener('scroll', () => {
        if (!wdDiag.isEnabled()) return;
        lastScrollTs = performance.now();
        if (!rafActive) {
            rafActive = true;
            lastFrameTs = 0;
            requestAnimationFrame(tick);
        }
    }, { passive: true });
})();

function updateServerConfig(ip, port) {
    serverHost = ip.trim();
    serverPort = port.trim();
    localStorage.setItem('wdmedia_server_ip', serverHost);
    localStorage.setItem('wdmedia_server_port', serverPort);
    initUrls();
}

let telegramBaseURL, configURL, disksMountURL, MODES;

function initUrls() {
    telegramBaseURL = `http://${serverHost}:${serverPort}/db/`;
    configURL = "config.json";
    disksMountURL = `http://${serverHost}/dav/syncthing/syncc/wdmedia/Discos_EXT.html`;
    MODES = {
        series: { 
            baseURL: `http://${serverHost}:${serverPort}/TG_Series/`, 
            txtURL: `http://${serverHost}:${serverPort}/db/series.txt`, 
            playerURL: `http://${serverHost}:${serverPort}/wdmedia/player-series.html`, 
            watchLaterFile: "ver_mas_tarde-series.txt", 
            watchLaterFullURL: null, 
            latestPlaysFile: "ultimas_reproducciones-series.txt", 
            playTxt: `http://${serverHost}:${serverPort}/db/play.txt`, 
            playerJson: `http://${serverHost}:${serverPort}/db/player_series.json`,
            hiddenJson: `http://${serverHost}:${serverPort}/db/ocultos_series.json`,
            title: "Series" 
        },
        movies: { 
            baseURL: `http://${serverHost}:${serverPort}/TG_Peliculas/`, 
            txtURL: `http://${serverHost}:${serverPort}/db/peliculas.txt`, 
            playerURL: `http://${serverHost}:${serverPort}/wdmedia/player-peliculas.html`, 
            watchLaterFile: null, 
            watchLaterFullURL: `http://${serverHost}:${serverPort}/db/ver_mas_tarde-peliculas`, 
            latestPlaysFile: "ultimas_reproducciones-series.txt", 
            playTxt: `http://${serverHost}:${serverPort}/db/play.txt`, 
            playerJson: `http://${serverHost}:${serverPort}/db/player_peliculas.json`,
            hiddenJson: `http://${serverHost}:${serverPort}/db/ocultos_peliculas.json`,
            title: "Películas" 
        },
        media: {
            baseURL: `http://${serverHost}:${serverPort}/TG_Media/`,
            txtURL: `http://${serverHost}:${serverPort}/db/media.txt`, 
            playerURL: null,
            watchLaterFile: "ver_mas_tarde-media.txt",
            watchLaterFullURL: `http://${serverHost}:${serverPort}/db/ver_mas_tarde-media.txt`,
            latestPlaysFile: "ultimas_reproducciones-media.txt",
            playTxt: `http://${serverHost}:${serverPort}/db/play.txt`,
            playerJson: `http://${serverHost}:${serverPort}/db/player_media.json`,
            hiddenJson: `http://${serverHost}:${serverPort}/db/ocultos_media.json`,
            title: "Media",
            navWebHtml: `http://${serverHost}:${serverPort}/wdmedia/lista-media-web.html`
        }
    };
}
initUrls();

let currentMode = null; 
let activeConfig = null;
const urlParams = new URLSearchParams(window.location.search);
const userParam = urlParams.get('user');

let allImages = []; 
let filteredImages = []; 
let currentPage = 1; 
let totalPages = 1; 
let itemsPerPage = 21; 
let isLoadingMore = false; 
let galleryReady = false;
let isFromDashboard = false; 
let isDirectLink = false;
let currentUser = null; 
let currentUserData = null; 
let allUsersData = []; 
let isVerMasTardeViewActive = false; 
let isSelectionModeActive = false;
const selectedItems = new Set(); 
const imageExtensionsRegex = /\.(jpg|jpeg|png|gif|webp)$/i;
let videoCollections = {}; 
let tgConfig = null; 
let player3Instance = null;
let isSyncing = false;
const audioExtensions = ['mp3', 'm4a', 'opus', 'flac', 'm4b'];
let currentOpenCollection = null;
let currentLastPlayedUrl = null; 
let activeItemMarkedAsSeen = false;

// Extensions Manager with custom server, user and password
const ExtensionsManager = {
    serverUrl: localStorage.getItem('wdmedia_ext_url') || `./`,
    user: localStorage.getItem('wdmedia_ext_user') || '',
    pass: localStorage.getItem('wdmedia_ext_pass') || '',

    init() {
        const urlInput = document.getElementById('extServerUrlInput');
        const userInput = document.getElementById('extUserInput');
        const passInput = document.getElementById('extPassInput');
        const connectBtn = document.getElementById('extConnectBtn');

        if (urlInput) urlInput.value = this.serverUrl;
        if (userInput) userInput.value = this.user;
        if (passInput) passInput.value = this.pass;

        if (connectBtn) {
            connectBtn.onclick = () => {
                this.serverUrl = urlInput.value.trim() || `./`;
                this.user = userInput.value.trim();
                this.pass = passInput.value.trim();
                localStorage.setItem('wdmedia_ext_url', this.serverUrl);
                localStorage.setItem('wdmedia_ext_user', this.user);
                localStorage.setItem('wdmedia_ext_pass', this.pass);
                showNotification("Conectando con servidor de extensiones...");
                this.render();
            };
            connectBtn.addEventListener('keydown', (e) => { if (e.key === 'Enter') connectBtn.click(); });
        }
    },

    async fetchExtensions() {
        try {
            let targetUrl = this.serverUrl;
            if (!targetUrl.endsWith('/')) targetUrl += '/';

            const headers = { 'Depth': '1' };
            if (this.user || this.pass) {
                headers['Authorization'] = 'Basic ' + btoa(`${this.user}:${this.pass}`);
            }

            const response = await fetch(targetUrl, { method: 'PROPFIND', headers: headers });
            if (!response.ok) {
                showNotification(`Error cargando extensiones (${response.status})`);
                return [];
            }
            const text = await response.text();
            const parser = new DOMParser();
            const xml = parser.parseFromString(text, "text/xml");
            const responses = xml.getElementsByTagNameNS("*", "response");
            const extensions = [];
            for (let i = 0; i < responses.length; i++) {
                const hrefs = responses[i].getElementsByTagNameNS("*", "href");
                if (hrefs.length > 0) {
                    const href = hrefs[0].textContent;
                    const fileName = decodeURIComponent(href.split('/').filter(Boolean).pop() || '');
                    if (fileName.endsWith('_EXT.html')) {
                        const name = fileName.replace('_EXT.html', '');
                        let fullUrl = href;
                        if (!href.startsWith('http')) {
                            fullUrl = new URL(href, targetUrl).href;
                        }
                        extensions.push({ name: name, file: fileName, url: fullUrl });
                    }
                }
            }
            return extensions;
        } catch(e) {
            showNotification("No se pudo conectar al servidor de extensiones");
            return [];
        }
    },

    async render() {
        this.init();
        const list = document.getElementById('extensionsList');
        if (!list) return;
        list.innerHTML = '<li style="color:white; padding:15px; grid-column:1/-1;">Cargando extensiones desde el servidor WebDAV...</li>';
        const exts = await this.fetchExtensions();
        list.innerHTML = '';
        if (exts.length === 0) {
            list.innerHTML = '<li style="color:#aaa; padding:15px; grid-column:1/-1;">No se encontraron extensiones (*_EXT.html) en la ruta configurada.</li>';
            return;
        }
        exts.forEach(ext => {
            const li = document.createElement('li');
            li.className = 'extension-item';
            li.tabIndex = 0;
            li.innerHTML = `
                <div style="background:var(--primary-color); width:44px; height:44px; border-radius:8px; display:flex; align-items:center; justify-content:center; flex-shrink:0;">
                    <svg viewBox="0 0 24 24" width="24" height="24" fill="white"><path d="M20.5 11H19V7c0-1.1-.9-2-2-2h-4V3.5C13 2.12 11.88 1 10.5 1S8 2.12 8 3.5V5H4c-1.1 0-1.99.9-1.99 2v3.8H3.5c1.49 0 2.7 1.21 2.7 2.7s-1.21 2.7-2.7 2.7H2V20c0 1.1.9 2 2 2h3.8v-1.5c0-1.49 1.21-2.7 2.7-2.7 1.49 0 2.7 1.21 2.7 2.7V22H17c1.1 0 2-.9 2-2v-4h1.5c1.38 0 2.5-1.12 2.5-2.5s-1.12-2.5-2.5-2.5z"/></svg>
                </div>
                <div style="flex-grow:1;">
                    <div class="extension-name">${ext.name}</div>
                    <div class="extension-file">${ext.file}</div>
                </div>
            `;
            const action = () => { window.location.href = ext.url; };
            li.onclick = action;
            li.addEventListener('keydown', (e) => { if (e.key === 'Enter') action(); });
            list.appendChild(li);
        });
        setTimeout(() => {
            const first = list.querySelector('.extension-item');
            if (first) setFocusToElement(first);
        }, 150);
    }
};

const categoryItems = [
    { title: "Series", image: "series.jpg", action: () => openGallery('series') },
    { title: "Películas", image: "peliculas.jpg", action: () => openGallery('movies') },
    { title: "Media", image: "media.jpg", action: () => openGallery('media') },
    { title: "IPTV", image: "iptv.jpg", action: () => { window.location.href = "tv.html"; } },
    { title: "RADIO", image: "radio.jpg", action: () => {
        const target = `http://${serverHost}/dav/web/wdtv/wdradiotvc.html`;
        if (window.AndroidBridge && window.AndroidBridge.openUrl) {
            window.AndroidBridge.openUrl(target);
        } else {
            window.location.href = target;
        }
    } },
    { title: "Películas Alta Calidad", image: "peliculas-alta-calidad.jpg", action: () => { window.location.href = "peliculas-hq.html"; } },
    {
        title: "Almacenamiento Interno",
        image: "data:image/svg+xml;utf8,<svg xmlns='http://www.w3.org/2000/svg' width='320' height='180' viewBox='0 0 320 180'><defs><linearGradient id='g' x1='0' y1='0' x2='1' y2='1'><stop offset='0%' stop-color='%230b1d3a'/><stop offset='100%' stop-color='%230075eb'/></linearGradient></defs><rect width='100%' height='100%' fill='url(%23g)'/><path d='M92 64h46l14 14h76c6 0 10 4 10 10v44c0 6-4 10-10 10H92c-6 0-10-4-10-10V74c0-6 4-10 10-10z' fill='rgba(255,255,255,0.22)' stroke='%23ffffff' stroke-width='4'/><text x='160' y='118' fill='%23ffffff' font-size='18' font-weight='bold' font-family='sans-serif' text-anchor='middle'>SQLite Local</text></svg>",
        action: () => openLocalStorageExplorer('')
    }
];

function createCategoryGrid() {
    const gridContainer = document.getElementById("categoriasGrid");
    if (!gridContainer) return;
    gridContainer.innerHTML = '';

    categoryItems.forEach((item, index) => {
        const categoryCard = document.createElement("div");
        categoryCard.className = "category-card";
        categoryCard.tabIndex = 0;
        const img = document.createElement("img");
        
        const fallbackUrls = [];
        if (!item.image.startsWith('http') && !item.image.startsWith('data:')) {
            if (item.title === "Series") {
                fallbackUrls.push(`http://${serverHost}:${serverPort}/wdmedia/series.jpg`);
                fallbackUrls.push(`http://${serverHost}:${serverPort}/TG_Series/Fondo/Fondo.jpg`);
                fallbackUrls.push(`http://${serverHost}:${serverPort}/TG_Series/Fondo.jpg`);
                fallbackUrls.push(`http://${serverHost}/dav/web/wdtv/series.jpg`);
            } else if (item.title === "Películas") {
                fallbackUrls.push(`http://${serverHost}:${serverPort}/wdmedia/peliculas.jpg`);
                fallbackUrls.push(`http://${serverHost}:${serverPort}/TG_Peliculas/Fondo/Fondo.jpg`);
                fallbackUrls.push(`http://${serverHost}:${serverPort}/TG_Peliculas/Fondo.jpg`);
                fallbackUrls.push(`http://${serverHost}/dav/web/wdtv/peliculas.jpg`);
            } else if (item.title === "Media") {
                fallbackUrls.push(`http://${serverHost}:${serverPort}/wdmedia/media.jpg`);
                fallbackUrls.push(`http://${serverHost}:${serverPort}/TG_Media/Fondo/Fondo.jpg`);
                fallbackUrls.push(`http://${serverHost}:${serverPort}/TG_Media/Fondo.jpg`);
                fallbackUrls.push(`http://${serverHost}/dav/web/wdtv/media.jpg`);
            } else {
                fallbackUrls.push(`http://${serverHost}:${serverPort}/wdmedia/${item.image}`);
                fallbackUrls.push(`http://${serverHost}/dav/web/wdtv/${item.image}`);
            }
        } else {
            fallbackUrls.push(item.image);
        }

        let fallbackIdx = 0;
        img.src = fallbackUrls[0];
        img.alt = item.title;
        img.loading = "lazy";
        img.onerror = function() {
            fallbackIdx++;
            if (fallbackIdx < fallbackUrls.length) {
                this.src = fallbackUrls[fallbackIdx];
            } else {
                this.src = "data:image/svg+xml;utf8,<svg xmlns='http://www.w3.org/2000/svg' width='300' height='170' viewBox='0 0 300 170'><rect width='100%' height='100%' fill='%231a1a1a'/><text x='50%' y='50%' fill='%230075eb' font-size='20' font-family='sans-serif' text-anchor='middle' dominant-baseline='middle'>wdMedia</text></svg>";
            }
        };

        const updateBgOnHover = () => {
            if (img.src && !img.src.startsWith('data:')) {
                setBackground(img.src);
            }
        };
        categoryCard.addEventListener('focus', updateBgOnHover);
        categoryCard.addEventListener('mouseenter', updateBgOnHover);

        const overlay = document.createElement("div");
        overlay.className = "category-overlay";
        const title = document.createElement("div");
        title.className = "category-title";
        title.textContent = item.title;
        overlay.appendChild(title);
        categoryCard.appendChild(img);
        categoryCard.appendChild(overlay);

        const action = item.action ? item.action : () => {
            if (window.AndroidBridge && window.AndroidBridge.openUrl) {
                window.AndroidBridge.openUrl(item.url);
            } else {
                window.location.href = item.url;
            }
        };
        categoryCard.addEventListener('click', action);
        categoryCard.addEventListener('keydown', (e) => {
            if (e.key === 'Enter' || e.key === ' ') { e.preventDefault(); action(); }
        });
        gridContainer.appendChild(categoryCard);

        if (index === 0 && !document.querySelector('#latestPlaysGrid .poster-item')) {
            setTimeout(() => setFocusToElement(categoryCard), 100);
        }
    });
}

function renderLatestPlaysList(text) {
    if (!text) return;
    const videoLines = text.trim().split('\n').filter(line => line.includes(','));
    const latestPlaysContainer = document.getElementById('latestPlaysGrid');
    if (!latestPlaysContainer) return;
    latestPlaysContainer.innerHTML = '';
    const imageMap = new Map();
    for (const line of videoLines) {
        const [videoUrl, imageUrl] = line.split(',');
        if (imageUrl) imageMap.set(imageUrl.trim(), videoUrl.trim());
    }
    
    const firstImage = imageMap.keys().next().value;
    if (firstImage) setBackground(firstImage);

    const latestItems = Array.from(imageMap.entries()).slice(0, 30);
    latestItems.forEach(([imageUrl, videoUrl], index) => {
        const posterItem = document.createElement('div');
        posterItem.className = 'poster-item';
        posterItem.tabIndex = 0;
        const img = document.createElement('img');
        img.src = imageUrl;
        img.loading = 'lazy';
        img.alt = videoUrl.split('/').pop();
        img.onerror = function() { this.parentElement.style.display = 'none'; };
        
        const isSeries = imageUrl.includes('TG_Series');
        const isMovie = imageUrl.includes('TG_Peliculas');
        const isMedia = imageUrl.includes('TG_Media');
        
        if (isSeries || isMovie || isMedia) {
            let mode = isMovie ? 'movies' : (isMedia ? 'media' : 'series');
            const imageName = imageUrl.split('/').pop();
            posterItem.onclick = async (e) => {
                e.preventDefault();
                currentMode = mode;
                activeConfig = MODES[mode];
                isFromDashboard = true; 
                document.getElementById('home-view').style.display = 'none';
                await initializeUser();
                await cargarImagenes(); 
                abrirImagen(imageName);
            };
        }
        posterItem.addEventListener('keydown', (e) => { if (e.key === 'Enter') posterItem.click(); });
        posterItem.appendChild(img);
        latestPlaysContainer.appendChild(posterItem);
        
        // Focus first poster immediately
        if (index === 0 && !isDirectLink) {
            setTimeout(() => setFocusToElement(posterItem, { preventScroll: true }), 80);
        }
    });
}

async function loadLatestPlays() {
    // 1. Instant cache render (0ms - eliminates startup black screen)
    try {
        const cached = localStorage.getItem('wdmedia_cached_latest_plays');
        if (cached) renderLatestPlaysList(cached);
    } catch(e) {}

    // 2. Background fresh data fetch
    try {
        const response = await fetch(MODES.series.playTxt);
        if (response.ok) {
            const text = await response.text();
            try { localStorage.setItem('wdmedia_cached_latest_plays', text); } catch(e) {}
            renderLatestPlaysList(text);
        }
    } catch (error) {}
}

function renderCarruselList(text) {
    if (!text) return;
    const videoLines = text.trim().split('\n').filter(line => line.includes(','));
    const carouselContainer = document.getElementById('carruselContainer');
    if (!carouselContainer) return;
    carouselContainer.innerHTML = '';
    const imageMap = new Map();
    for (const line of videoLines) {
        const [videoUrl, imageUrl] = line.split(',');
        if (imageUrl) imageMap.set(imageUrl.trim(), videoUrl.trim());
    }
    for (const [imageUrl, videoUrl] of imageMap.entries()) {
        const recentItem = document.createElement('div');
        recentItem.className = 'recent-item';
        recentItem.tabIndex = 0;
        const img = document.createElement('img');
        img.src = imageUrl;
        img.loading = 'lazy';
        img.alt = videoUrl.split('/').pop();
        img.onerror = function() { this.parentElement.style.display = 'none'; };
        
        const isSeries = imageUrl.includes('TG_Series');
        const isMovie = imageUrl.includes('TG_Peliculas');
        const isMedia = imageUrl.includes('TG_Media');

        if (isSeries || isMovie || isMedia) {
            let mode = isMovie ? 'movies' : (isMedia ? 'media' : 'series');
            const imageName = imageUrl.split('/').pop();
            recentItem.onclick = async (e) => {
                e.preventDefault();
                currentMode = mode;
                activeConfig = MODES[mode];
                isFromDashboard = true; 
                document.getElementById('home-view').style.display = 'none';
                await initializeUser();
                await cargarImagenes();
                abrirImagen(imageName);
            };
        }
        recentItem.addEventListener('keydown', (e) => { if (e.key === 'Enter') recentItem.click(); });
        recentItem.appendChild(img);
        carouselContainer.appendChild(recentItem);
    }
}

async function loadImagesForCarrusel() {
    // 1. Instant cache render (0ms)
    try {
        const cached = localStorage.getItem('wdmedia_cached_carrusel');
        if (cached) renderCarruselList(cached);
    } catch(e) {}

    const loadingSpinner = document.getElementById('loadingSpinner');
    const refreshText = document.getElementById('refreshText');
    try {
        if (loadingSpinner) loadingSpinner.style.display = 'inline-block';
        if (refreshText) refreshText.textContent = 'Cargando...';
        const response = await fetch(MODES.series.playTxt);
        if (response.ok) {
            const text = await response.text();
            try { localStorage.setItem('wdmedia_cached_carrusel', text); } catch(e) {}
            renderCarruselList(text);
        }
    } catch (error) {} finally {
        if (loadingSpinner) loadingSpinner.style.display = 'none';
        if (refreshText) refreshText.textContent = 'Actualizar';
    }
}

function setBackground(url) {
    if (!url) {
        document.body.style.setProperty('--app-bg-image', 'none');
        return;
    }
    document.body.style.setProperty(
        '--app-bg-image',
        `linear-gradient(rgba(0, 0, 0, 0.75), rgba(0, 0, 0, 0.95)), url('${url}')`
    );
}

function openGallery(mode) {
    wdDiag.setContext(`Gallery:${mode}`, 'open_gallery', 'load_gallery');
    currentMode = mode;
    activeConfig = MODES[mode];
    isFromDashboard = false;
    isLoadingMore = false;
    currentPage = 1;
    totalPages = 1; 
    allImages = []; 
    filteredImages = [];
    document.getElementById('home-view').style.display = 'none';
    const localView = document.getElementById('local-storage-view');
    if (localView) localView.style.display = 'none';
    document.getElementById('details-view').style.display = 'none';
    document.getElementById('gallery-view').style.display = 'block';
    window.scrollTo(0, 0);

    if (mode === 'series') {
        setBackground(`http://${serverHost}:${serverPort}/wdmedia/series.jpg`);
    } else if (mode === 'movies') {
        setBackground(`http://${serverHost}:${serverPort}/wdmedia/peliculas.jpg`);
    } else if (mode === 'media') {
        setBackground(`http://${serverHost}:${serverPort}/wdmedia/media.jpg`);
    }

    hideModeState = null;
    selectedCoversForHide.clear();
    const hideToolbar = document.getElementById('hideModeControls');
    if (hideToolbar) hideToolbar.style.display = 'none';

    const titleH2 = document.getElementById('showAllSeriesBtn');
    if (titleH2) titleH2.textContent = `Ultimas ${activeConfig.title}...`;

    document.getElementById('showAllSeriesBtn').onclick = () => {
        isVerMasTardeViewActive = false;
        updateActiveViewLink('showAllSeriesBtn');
        cargarImagenes().then(mostrarImagenes);
    };
    document.getElementById('showLatestPlaysBtn').onclick = () => {
        isVerMasTardeViewActive = false;
        updateActiveViewLink('showLatestPlaysBtn');
        cargarUltimasReproducciones();
    };
    document.getElementById('showWatchLaterBtn').onclick = () => {
        isVerMasTardeViewActive = true;
        updateActiveViewLink('showWatchLaterBtn');
        cargarVerMasTarde();
    };

    const filterInputElem = document.getElementById('filterInput');
    if (filterInputElem) {
        let filterDebounceTimer = null;
        filterInputElem.oninput = () => {
            clearTimeout(filterDebounceTimer);
            filterDebounceTimer = setTimeout(() => filtrarImagenes(), 150);
        };
    }
    const searchBtnElem = document.getElementById('searchButton');
    if (searchBtnElem) {
        searchBtnElem.onclick = filtrarImagenes;
    }

    const cloudBtn = document.getElementById('downloadCloudBtn');
    if (cloudBtn) {
        cloudBtn.onclick = descargarBiblioteca;
        cloudBtn.onkeydown = (e) => { if (e.key === 'Enter') descargarBiblioteca(); };
    }

    const syncBtn = document.getElementById('syncIconBtn');
    if (syncBtn) {
        syncBtn.onclick = sincronizar;
        syncBtn.onkeydown = (e) => { if (e.key === 'Enter') sincronizar(); };
    }

    const randomBtn = document.getElementById('randomPlayBtn');
    if (randomBtn) {
        randomBtn.onclick = reproducirAleatorio;
        randomBtn.onkeydown = (e) => { if (e.key === 'Enter') reproducirAleatorio(); };
    }

    initializeUser().then(() => {
        cargarImagenes().then(() => {
            mostrarImagenes();
        });
    });
}

function returnToHome(event) {
    if (event) event.preventDefault();
    wdDiag.setContext('Home', 'return_to_home', 'idle');
    galleryRenderToken++;
    document.getElementById('details-view').style.display = 'none';
    document.getElementById('gallery-view').style.display = 'none';
    const localView = document.getElementById('local-storage-view');
    if (localView) localView.style.display = 'none';
    document.getElementById('home-view').style.display = 'block';
    document.body.classList.remove('gallery-mode');
    setBackground(null);
    currentMode = null;
    activeConfig = null;
    isFromDashboard = false;
    isDirectLink = false;
    currentOpenCollection = null;
    const matAudio = document.getElementById('matAudioPlayer');
    if (matAudio) { matAudio.pause(); matAudio.currentTime = 0; }
    
    setTimeout(() => {
        const first = document.querySelector('#latestPlaysGrid .poster-item') || document.querySelector('#categoriasGrid .category-card');
        if (first) setFocusToElement(first);
    }, 100);
}

async function initializeUser() {
    try {
        const res = await fetch(`http://${serverHost}:${serverPort}/db/users.json`);
        if (res.ok) {
            allUsersData = await res.json();
            currentUserData = allUsersData.find(u => u.username === (userParam || 'default')) || allUsersData[0];
            if (currentUserData) {
                currentUser = currentUserData.username;
                const profileImg = document.getElementById('profile-image');
                const profileUser = document.getElementById('profile-username');
                if (profileImg) profileImg.src = currentUserData.photoURL || `http://${serverHost}:${serverPort}/db/placeholder.jpg`;
                if (profileUser) profileUser.textContent = currentUserData.username;
            }
        }
    } catch(e) {}
}

let allRawImages = [];
let hiddenCoversSet = new Set();
let hideModeState = null; // null, 'hide', 'unhide'
let selectedCoversForHide = new Set();

async function loadHiddenCovers() {
    hiddenCoversSet.clear();
    const modeKey = currentMode || 'series';
    const localKey = `wdmedia_hidden_${modeKey}`;
    try {
        const savedLocal = localStorage.getItem(localKey);
        if (savedLocal) {
            const arr = JSON.parse(savedLocal);
            if (Array.isArray(arr)) arr.forEach(item => hiddenCoversSet.add(item));
        }
    } catch(e) {}

    if (activeConfig && activeConfig.hiddenJson) {
        try {
            const res = await fetch(activeConfig.hiddenJson);
            if (res.ok) {
                const data = await res.json();
                if (Array.isArray(data)) {
                    hiddenCoversSet.clear();
                    data.forEach(item => hiddenCoversSet.add(item));
                    localStorage.setItem(localKey, JSON.stringify(Array.from(hiddenCoversSet)));
                } else if (typeof data === 'object') {
                    hiddenCoversSet.clear();
                    Object.keys(data).forEach(k => {
                        if (data[k]) hiddenCoversSet.add(k);
                    });
                    localStorage.setItem(localKey, JSON.stringify(Array.from(hiddenCoversSet)));
                }
            }
        } catch(e) {}
    }
    return hiddenCoversSet;
}

async function saveHiddenCovers() {
    const modeKey = currentMode || 'series';
    const localKey = `wdmedia_hidden_${modeKey}`;
    const list = Array.from(hiddenCoversSet);
    try {
        localStorage.setItem(localKey, JSON.stringify(list));
    } catch(e) {}

    if (activeConfig && activeConfig.hiddenJson) {
        try {
            await fetch(activeConfig.hiddenJson, {
                method: 'PUT',
                headers: { 'Content-Type': 'application/json' },
                body: JSON.stringify(list, null, 2)
            });
        } catch(e) {
            console.warn("Error al guardar portadas ocultas en servidor:", e);
        }
    }
}

function isCoverHidden(imagePath) {
    if (!imagePath) return false;
    const filename = imagePath.split('/').pop();
    return hiddenCoversSet.has(imagePath) || hiddenCoversSet.has(filename);
}

function openHideModal(e) {
    if (e) e.stopPropagation();
    const modal = document.getElementById('hideManagerModal');
    if (!modal) return;
    const countInfo = document.getElementById('hiddenCountInfo');
    if (countInfo) {
        countInfo.textContent = `Portadas ocultas actualmente en esta sección: ${hiddenCoversSet.size}`;
    }
    modal.style.display = 'flex';
    setTimeout(() => {
        const firstBtn = document.getElementById('startHideModeBtn');
        if (firstBtn) firstBtn.focus();
    }, 50);
}

function closeHideModal() {
    const modal = document.getElementById('hideManagerModal');
    if (modal) modal.style.display = 'none';
    const btn = document.getElementById('hideManagerBtn');
    if (btn) btn.focus();
}

function startHideMode() {
    closeHideModal();
    hideModeState = 'hide';
    selectedCoversForHide.clear();
    
    const toolbar = document.getElementById('hideModeControls');
    if (toolbar) toolbar.style.display = 'flex';
    
    const icon = document.getElementById('hideModeIcon');
    if (icon) icon.textContent = '👁️🚫';
    const title = document.getElementById('hideModeTitle');
    if (title) title.textContent = 'Modo Ocultar: Selecciona las portadas que deseas ocultar';
    const execBtn = document.getElementById('executeHideActionBtn');
    if (execBtn) {
        execBtn.textContent = 'Ocultar Seleccionadas';
        execBtn.className = 'btn-action btn-danger-pill';
    }
    
    updateHideSelectedBadge();
    mostrarImagenes();
}

function startUnhideMode() {
    closeHideModal();
    hideModeState = 'unhide';
    selectedCoversForHide.clear();
    
    const toolbar = document.getElementById('hideModeControls');
    if (toolbar) toolbar.style.display = 'flex';
    
    const icon = document.getElementById('hideModeIcon');
    if (icon) icon.textContent = '👁️✨';
    const title = document.getElementById('hideModeTitle');
    if (title) title.textContent = 'Modo Desocultar: Selecciona las portadas que deseas volver a mostrar';
    const execBtn = document.getElementById('executeHideActionBtn');
    if (execBtn) {
        execBtn.textContent = 'Desocultar Seleccionadas';
        execBtn.className = 'btn-action btn-primary-action';
    }
    
    updateHideSelectedBadge();
    mostrarImagenes();
}

function exitHideMode() {
    hideModeState = null;
    selectedCoversForHide.clear();
    const toolbar = document.getElementById('hideModeControls');
    if (toolbar) toolbar.style.display = 'none';
    mostrarImagenes();
}

function updateHideSelectedBadge() {
    const badge = document.getElementById('hideSelectedCountBadge');
    if (badge) {
        badge.textContent = `${selectedCoversForHide.size} seleccionada${selectedCoversForHide.size === 1 ? '' : 's'}`;
    }
    const execBtn = document.getElementById('executeHideActionBtn');
    if (execBtn) {
        if (hideModeState === 'hide') {
            execBtn.textContent = `Ocultar (${selectedCoversForHide.size})`;
        } else {
            execBtn.textContent = `Desocultar (${selectedCoversForHide.size})`;
        }
    }
}

function toggleSelectAllHide() {
    const currentList = (hideModeState === 'unhide') ? allRawImages : filteredImages;
    if (selectedCoversForHide.size === currentList.length) {
        selectedCoversForHide.clear();
    } else {
        currentList.forEach(img => {
            const name = img.split('/').pop();
            selectedCoversForHide.add(name);
        });
    }
    updateHideSelectedBadge();
    document.querySelectorAll('.gallery-item').forEach(item => {
        const name = item.dataset.filename;
        if (selectedCoversForHide.has(name)) {
            item.classList.add('selected-for-hide');
            const ind = item.querySelector('.hide-checkbox-indicator');
            if (ind) ind.textContent = '✓';
        } else {
            item.classList.remove('selected-for-hide');
            const ind = item.querySelector('.hide-checkbox-indicator');
            if (ind) ind.textContent = '';
        }
    });
}

async function executeHideAction() {
    if (selectedCoversForHide.size === 0) {
        showNotification("No has seleccionado ninguna portada.");
        return;
    }

    if (hideModeState === 'hide') {
        selectedCoversForHide.forEach(item => hiddenCoversSet.add(item));
        await saveHiddenCovers();
        const count = selectedCoversForHide.size;
        allImages = allRawImages.filter(img => !isCoverHidden(img));
        filteredImages = [...allImages];
        exitHideMode();
        showNotification(`${count} portada${count === 1 ? '' : 's'} oculta${count === 1 ? '' : 's'} correctamente`);
    } else if (hideModeState === 'unhide') {
        selectedCoversForHide.forEach(item => {
            hiddenCoversSet.delete(item);
            for (const h of hiddenCoversSet) {
                if (h.endsWith(item)) hiddenCoversSet.delete(h);
            }
        });
        await saveHiddenCovers();
        const count = selectedCoversForHide.size;
        allImages = allRawImages.filter(img => !isCoverHidden(img));
        filteredImages = [...allImages];
        exitHideMode();
        showNotification(`${count} portada${count === 1 ? '' : 's'} desocultada${count === 1 ? '' : 's'} correctamente`);
    }
}

let cachedTxtContent = {};

// EXACT ORDER AS ORIGINAL: txt lines filtered by image regex and .reverse()
async function cargarImagenes() {
    const t0 = performance.now();
    wdDiag.setContext(`Gallery:${currentMode || 'unknown'}`, 'cargarImagenes', 'fetching_index');
    try {
        await loadHiddenCovers();
        const response = await fetch(activeConfig.txtURL);
        if (!response.ok) throw new Error(`HTTP ${response.status}`);
        const text = await response.text();
        cachedTxtContent[activeConfig.txtURL] = text;
        // Pre-parse collections in background so cover selection is instant
        setTimeout(() => { try { processSeries(text, null); } catch(e){ wdDiag.logError('PROCESS_SERIES_BG', 'Error pre-procesando índice', e); } }, 30);
        allRawImages = text.split('\n')
            .map(l => l.split(',')[0].trim())
            .filter(l => imageExtensionsRegex.test(l))
            .reverse();
        allImages = allRawImages.filter(img => !isCoverHidden(img));
        filteredImages = [...allImages];
        currentPage = 1;
        wdDiag.logPerf('LOAD_IMAGES', performance.now() - t0, `mode=${currentMode}, items=${allImages.length}`);
        wdDiag.setContext(`Gallery:${currentMode || 'unknown'}`, 'cargarImagenes', 'idle');
    } catch (error) {
        allRawImages = [];
        allImages = [];
        filteredImages = [];
        wdDiag.logError('LOAD_IMAGES', `Error cargando índice de ${currentMode}`, error);
        wdDiag.setContext(`Gallery:${currentMode || 'unknown'}`, 'cargarImagenes', 'error');
        showNotification("Error conectando con el servidor");
    }
}

async function cargarUltimasReproducciones() {
    try {
        await loadHiddenCovers();
        const response = await fetch(activeConfig.playTxt);
        const text = await response.text();
        const videoLines = text.trim().split('\n').filter(line => line.includes(','));
        const imageMap = new Map();
        for (const line of videoLines) {
            const [videoUrl, imageUrl] = line.split(',');
            if (imageUrl) imageMap.set(imageUrl.trim(), videoUrl.trim());
        }
        allRawImages = Array.from(imageMap.keys()).filter(l => imageExtensionsRegex.test(l));
        allImages = allRawImages.filter(img => !isCoverHidden(img));
        filteredImages = [...allImages];
        mostrarImagenes();
    } catch(e) {
        showNotification("No se pudieron cargar últimas reproducciones");
    }
}

async function cargarVerMasTarde() {
    try {
        await loadHiddenCovers();
        let url = activeConfig.watchLaterFullURL || (telegramBaseURL + activeConfig.watchLaterFile);
        const response = await fetch(url);
        if (response.ok) {
            const text = await response.text();
            allRawImages = text.trim().split('\n').map(l => l.trim()).filter(Boolean);
            allImages = allRawImages.filter(img => !isCoverHidden(img));
            filteredImages = [...allImages];
            mostrarImagenes();
        } else {
            allRawImages = [];
            allImages = [];
            filteredImages = [];
            mostrarImagenes();
        }
    } catch(e) {
        allRawImages = [];
        allImages = [];
        filteredImages = [];
        mostrarImagenes();
    }
}

function normalizeSearchText(str) {
    if (!str) return '';
    return str
        .normalize('NFD')
        .replace(/[\u0300-\u036f]/g, '')
        .toLowerCase()
        .replace(/[._\-+]/g, ' ')
        .replace(/\s+/g, ' ')
        .trim();
}

let galleryRenderToken = 0;

function filtrarImagenes() {
    const t0 = performance.now();
    const filterInput = document.getElementById('filterInput');
    const rawTerm = filterInput ? filterInput.value : '';
    const term = normalizeSearchText(rawTerm);

    if (!term) {
        filteredImages = [...allImages];
    } else {
        filteredImages = allImages.filter(img => {
            const rawFileName = decodeURIComponent(img.split('/').pop() || '');
            const cleanTitle = rawFileName.replace(/^(\d+_)/, '').replace(/\.[^/.]+$/, '');

            const normFileName = normalizeSearchText(rawFileName);
            const normCleanTitle = normalizeSearchText(cleanTitle);

            if (normFileName.includes(term) || normCleanTitle.includes(term)) {
                return true;
            }

            const col = (typeof videoCollections !== 'undefined') ? (videoCollections[rawFileName] || videoCollections[rawFileName.replace(/\.[^/.]+$/, '')]) : null;
            if (col && col.videos && col.videos.length > 0) {
                return col.videos.some(v => normalizeSearchText(v.name || '').includes(term));
            }
            return false;
        });
    }
    currentPage = 1;
    wdDiag.logPerf('FILTER_GALLERY', performance.now() - t0, `items=${filteredImages.length}`);
    mostrarImagenes();
}


function mostrarImagenes() {
    const t0 = performance.now();
    const token = ++galleryRenderToken;
    const c = document.getElementById('galleryContainer');
    c.innerHTML = '';

    let imagesToDisplay = filteredImages;
    if (hideModeState === 'unhide') {
        const term = document.getElementById('filterInput').value.toLowerCase().trim();
        imagesToDisplay = term ? allRawImages.filter(img => img.toLowerCase().includes(term)) : allRawImages;
    } else {
        imagesToDisplay = filteredImages.filter(img => !isCoverHidden(img));
    }

    if (imagesToDisplay.length > 0) setBackground(imagesToDisplay[0]);

    // Renderizado incremental en lotes para evitar bloqueos del hilo principal cuando hay muchas carátulas
    const INITIAL_BATCH = 48;
    const CHUNK_SIZE = 48;
    const firstLimit = Math.min(INITIAL_BATCH, imagesToDisplay.length);
    const firstFrag = document.createDocumentFragment();
    for (let i = 0; i < firstLimit; i++) {
        firstFrag.appendChild(createImageElement(imagesToDisplay[i], imagesToDisplay[i].split('/').pop()));
    }
    c.appendChild(firstFrag);

    actualizarPaginacion(imagesToDisplay.length);
    galleryReady = true;

    setTimeout(() => {
        if (token !== galleryRenderToken) return;
        window.scrollTo(0, 0);
        const first = c.querySelector('.gallery-item');
        if (first) setFocusToElement(first, { preventScroll: true });
    }, 80);

    if (firstLimit >= imagesToDisplay.length) {
        wdDiag.logPerf('RENDER_GALLERY', performance.now() - t0, `total=${imagesToDisplay.length} (sync)`);
        return;
    }

    let cursor = firstLimit;
    function appendNextChunk() {
        if (token !== galleryRenderToken) return;
        const end = Math.min(cursor + CHUNK_SIZE, imagesToDisplay.length);
        const frag = document.createDocumentFragment();
        for (let i = cursor; i < end; i++) {
            frag.appendChild(createImageElement(imagesToDisplay[i], imagesToDisplay[i].split('/').pop()));
        }
        c.appendChild(frag);
        cursor = end;
        if (cursor < imagesToDisplay.length) {
            requestAnimationFrame(appendNextChunk);
        } else {
            wdDiag.logPerf('RENDER_GALLERY', performance.now() - t0, `total=${imagesToDisplay.length} (chunked)`);
        }
    }
    requestAnimationFrame(appendNextChunk);
}

function actualizarPaginacion(count) {
    const total = (typeof count === 'number') ? count : filteredImages.length;
    totalPages = Math.ceil(total / itemsPerPage) || 1;
    let label = "Títulos";
    if (document.getElementById('showLatestPlaysBtn').classList.contains('active')) label = "Últimas Reprod.";
    else if (document.getElementById('showWatchLaterBtn').classList.contains('active')) label = "Ver más tarde";
    document.getElementById('imageCountText').textContent = `${total} ${label}`;
}

function createImageElement(url, name) {
    const div = document.createElement('div');
    div.className = 'gallery-item';
    div.dataset.filename = name;
    div.dataset.url = url;
    div.tabIndex = 0;

    const isHidden = isCoverHidden(name) || isCoverHidden(url);
    if (isHidden) {
        div.classList.add('item-is-hidden');
    }

    const img = document.createElement('img');
    img.src = url;
    img.alt = name;
    img.loading = 'lazy';
    img.onerror = function() {
        this.src = "data:image/svg+xml;utf8,<svg xmlns='http://www.w3.org/2000/svg' width='160' height='240' viewBox='0 0 160 240'><rect width='100%' height='100%' fill='%23222'/><text x='50%' y='50%' fill='%230075eb' font-size='14' font-family='sans-serif' text-anchor='middle' dominant-baseline='middle'>wdMedia</text></svg>";
    };
    div.appendChild(img);

    if (isHidden && hideModeState === 'unhide') {
        const overlay = document.createElement('div');
        overlay.className = 'hidden-overlay-tag';
        overlay.textContent = 'OCULTO 👁️🚫';
        div.appendChild(overlay);
    }

    if (hideModeState) {
        div.classList.add('hide-multiselect-active');
        const indicator = document.createElement('div');
        indicator.className = 'hide-checkbox-indicator';
        if (selectedCoversForHide.has(name) || selectedCoversForHide.has(url)) {
            div.classList.add('selected-for-hide');
            indicator.textContent = '✓';
        }
        div.appendChild(indicator);

        const toggleSelect = (e) => {
            if (e) { e.preventDefault(); e.stopPropagation(); }
            const key = name;
            if (selectedCoversForHide.has(key)) {
                selectedCoversForHide.delete(key);
                div.classList.remove('selected-for-hide');
                indicator.textContent = '';
            } else {
                selectedCoversForHide.add(key);
                div.classList.add('selected-for-hide');
                indicator.textContent = '✓';
            }
            updateHideSelectedBadge();
        };

        div.onclick = toggleSelect;
        div.addEventListener('keydown', (e) => {
            if (e.key === 'Enter') {
                toggleSelect(e);
            }
        });
    } else {
        const action = () => abrirImagen(name);
        div.onclick = action;
        div.addEventListener('keydown', (e) => { if (e.key === 'Enter') action(); });
    }

    return div;
}

async function abrirImagen(filename) {
    const t0 = performance.now();
    wdDiag.setContext(`Details:${filename}`, 'open_details', 'loading');
    galleryRenderToken++;
    document.getElementById('gallery-view').style.display = 'none';
    const detailsView = document.getElementById('details-view');
    detailsView.style.display = 'flex';
    detailsView.style.flexDirection = 'column';
    detailsView.style.alignItems = 'center';
    window.scrollTo(0, 0);
    
    initPlayerSelector();
    currentOpenCollection = filename;
    currentLastPlayedUrl = null;
    activeItemMarkedAsSeen = false;
    setTimeout(() => wdDiag.logPerf('OPEN_DETAILS', performance.now() - t0, filename), 0);

    document.getElementById('heroSection').style.display = 'flex';
    document.getElementById('audioMaterialPlayer').classList.remove('active');

    const fullImageUrl = allImages.find(img => img.endsWith(filename));
    if (fullImageUrl) {
        document.getElementById('detail-backdrop-img').src = fullImageUrl;
        document.getElementById('detail-poster-img').src = fullImageUrl;
        setBackground(fullImageUrl); 
    }
    document.getElementById('detail-title').textContent = filename.replace(/^(\d+_)/, '').replace(/\.[^/.]+$/, '');
    document.getElementById('btn-back').onclick = returnToGalleryFromDetails;
    document.getElementById('btn-update').onclick = () => fetchSeriesForDetails(filename);

    // Set up "Ocultar serie / película" button in details-view
    const hideSingleBtn = document.getElementById('btn-hide-single-item');
    const hideSingleLabel = document.getElementById('btn-hide-single-label');
    if (hideSingleBtn && hideSingleLabel) {
        const term = currentMode === 'movies' ? 'película' : (currentMode === 'media' ? 'contenido' : 'serie');
        hideSingleLabel.textContent = `Ocultar ${term}`;
        hideSingleBtn.onclick = async () => {
            if (!currentOpenCollection) return;
            hiddenCoversSet.add(currentOpenCollection);
            await saveHiddenCovers();
            showNotification(`${term.charAt(0).toUpperCase() + term.slice(1)} ocultada`);
            returnToGalleryFromDetails();
            cargarImagenes().then(mostrarImagenes);
        };
    }

    // Set up "Borrar ya vistos" action with WebDAV PUT
    document.getElementById('btn-delete-watched').onclick = async () => {
        const collection = videoCollections[filename];
        if (!collection || !collection.videos.length) return;
        try {
            const res = await fetch(activeConfig.playTxt);
            if (!res.ok) return;
            const text = await res.text();
            const collUrls = new Set(collection.videos.map(v => v.url.trim()));
            let lines = text.split('\n').map(l => l.trim()).filter(l => l.length > 0);
            lines = lines.filter(l => !collUrls.has(l.split(',')[0].trim()));
            const newBody = lines.join('\n') + (lines.length > 0 ? '\n' : '');
            await fetch(activeConfig.playTxt, {
                method: 'PUT',
                headers: { 'Content-Type': 'text/plain' },
                body: newBody
            });
            showNotification("Historial de episodios borrado");
            currentLastPlayedUrl = null;
            activeItemMarkedAsSeen = false;
            await displayVideosForImage(filename);
        } catch(e) {
            showNotification("Error al actualizar servidor");
        }
    };

    await fetchSeriesForDetails(filename);
    updateHeroFileSizeAndDownload(filename);
}

function updateHeroFileSizeAndDownload(filename) {
    const heroSize = document.getElementById('hero-filesize');
    const heroDlBtn = document.getElementById('btn-download-hero');
    const heroDlLabel = document.getElementById('btn-download-hero-label');
    const coll = videoCollections[filename];
    if (coll && coll.videos && coll.videos.length > 0) {
        const vid = coll.videos[0];
        if (heroDlLabel) {
            heroDlLabel.textContent = currentMode === 'movies' ? 'Descargar Película' : 'Descargar';
        }
        if (heroDlBtn) {
            heroDlBtn.style.display = 'inline-flex';
            heroDlBtn.onclick = (e) => {
                e.stopPropagation();
                downloadVideoFile(vid.url, vid.name);
            };
        }
        const initialSize = getOrFetchFileSize(vid.url, (formatted) => {
            if (heroSize) {
                heroSize.textContent = `Tamaño: ${formatted}`;
                heroSize.style.display = 'inline-flex';
            }
        }, vid.size || 0);
        if (initialSize && heroSize) {
            heroSize.textContent = `Tamaño: ${initialSize}`;
            heroSize.style.display = 'inline-flex';
        }
    } else {
        if (heroDlBtn) heroDlBtn.style.display = 'none';
        if (heroSize) heroSize.style.display = 'none';
    }
}

function returnToGalleryFromDetails() {
    if (isFromDashboard || isDirectLink) {
        returnToHome();
    } else {
        document.getElementById('details-view').style.display = 'none';
        document.getElementById('gallery-view').style.display = 'block';
        window.scrollTo(0, 0);
        const matAudio = document.getElementById('matAudioPlayer');
        if (matAudio) { matAudio.pause(); matAudio.currentTime = 0; }
        setTimeout(() => {
            window.scrollTo(0, 0);
            const currentItem = document.querySelector(`.gallery-item[data-filename="${currentOpenCollection}"]`);
            if (currentItem) setFocusToElement(currentItem, { preventScroll: true });
        }, 100);
    }
}

async function fetchSeriesForDetails(clickedImageName) {
    try {
        if (clickedImageName && videoCollections && videoCollections[clickedImageName] && videoCollections[clickedImageName].videos && videoCollections[clickedImageName].videos.length > 0) {
            await displayVideosForImage(clickedImageName);
            return;
        }
        let text = activeConfig && cachedTxtContent[activeConfig.txtURL];
        if (!text && activeConfig && activeConfig.txtURL) {
            const response = await fetch(activeConfig.txtURL);
            text = await response.text();
            cachedTxtContent[activeConfig.txtURL] = text;
        }
        if (text) {
            await processSeries(text, clickedImageName);
        }
    } catch (error) {
        showNotification("Error al cargar episodios");
    }
}

// EXACT LOGIC FROM ORIGINAL: Sort episodes by number (a.number - b.number)
async function processSeries(csvContent, clickedImageName) {
    const t0 = performance.now();
    const lines = csvContent.split('\n').filter(line => line.trim());
    let files = [];
    
    const getFileNumber = (name) => { const m = name.match(/^(\d+)_/); return m ? parseInt(m[1]) : 0; };
    
    const getFileType = (name) => {
        const ext = name.split('.').pop().toLowerCase();
        if(['jpg','jpeg','png','gif','webp'].includes(ext)) return 'image';
        if(['mp4','mkv','avi','webm','mp3','m4a','opus','flac','m4b','ts'].includes(ext)) return 'video';
        if(['srt','vtt','ass','ssa'].includes(ext)) return 'subtitle';
        return '';
    };

    lines.forEach(line => {
        const parts = line.split(',');
        const url = parts[0].trim();
        const rawSize = parts.length > 1 && !isNaN(parts[1].trim()) ? parseInt(parts[1].trim(), 10) : 0;
        const fileName = decodeURIComponent(url.split('/').pop());
        files.push({ name: fileName, path: url, type: getFileType(fileName), number: getFileNumber(fileName), size: rawSize });
    });
    
    if (currentMode === 'media') {
    } else {
         files.sort((a, b) => a.number - b.number);
    }

    videoCollections = {};
    let lastImageName = null;
    let lastImageNumber = -1;

    files.forEach(file => {
        if (file.type === 'image') {
            lastImageNumber = file.number;
            lastImageName = file.name;
            videoCollections[file.name] = { image: file.path, imageName: file.name, videos: [], subtitles: [], number: file.number };
        } else if (file.type === 'video') {
            if (currentMode === 'media' && lastImageName) {
                 videoCollections[lastImageName].videos.push({ url: file.path, name: file.name, number: file.number, size: file.size });
            } else if (lastImageNumber !== -1) {
                 if (videoCollections[lastImageName]) {
                     videoCollections[lastImageName].videos.push({ url: file.path, name: file.name, number: file.number, size: file.size });
                 }
            }
        } else if (file.type === 'subtitle') {
            if (currentMode === 'media' && lastImageName) {
                 videoCollections[lastImageName].subtitles.push({ url: file.path, name: file.name, number: file.number, size: file.size });
            } else if (lastImageNumber !== -1) {
                 if (videoCollections[lastImageName]) {
                     videoCollections[lastImageName].subtitles.push({ url: file.path, name: file.name, number: file.number, size: file.size });
                 }
            }
        }
    });

    Object.values(videoCollections).forEach(coll => {
        if (!coll.subtitles) coll.subtitles = [];
        coll.videos.forEach(v => {
            const vBaseName = v.name.replace(/^(\d+)_/,'').replace(/\.[^/.]+$/, '').toLowerCase();
            const matchingSub = coll.subtitles.find(s => {
                const sBaseName = s.name.replace(/^(\d+)_/,'').replace(/\.[^/.]+$/, '').toLowerCase();
                return sBaseName === vBaseName || sBaseName.startsWith(vBaseName) || vBaseName.startsWith(sBaseName);
            });
            if (matchingSub) {
                v.hasSubtitles = true;
                v.matchingSubUrl = matchingSub.url;
                v.matchingSubName = matchingSub.name;
                matchingSub.matched = true;
            } else {
                v.hasSubtitles = false;
            }
        });
    });

    wdDiag.logPerf('PROCESS_SERIES', performance.now() - t0, `lines=${lines.length}`);
    await displayVideosForImage(clickedImageName);
}

let cachedPlayTxtData = null;
let cachedPlayTxtTime = 0;

// Fetch play.txt and render using the exact sequential logic of the original code
async function displayVideosForImage(imageName) {
    const collection = videoCollections[imageName];
    if (!collection) return;

    let playedVideosSet = new Set();
    let detectedLastPlayed = null;

    try {
        let text = null;
        if (cachedPlayTxtData && (Date.now() - cachedPlayTxtTime < 60000)) {
            text = cachedPlayTxtData;
        } else {
            const res = await fetch(activeConfig.playTxt);
            if (res.ok) {
                text = await res.text();
                cachedPlayTxtData = text;
                cachedPlayTxtTime = Date.now();
            }
        }
        if (text) {
            const lines = text.split('\n').map(l => l.trim()).filter(l => l.length > 0);
            const collUrls = new Set(collection.videos.map(v => v.url.trim()));
            for (const line of lines) {
                const u = line.split(',')[0].trim();
                if (u && collUrls.has(u)) {
                    playedVideosSet.add(u);
                    if (!detectedLastPlayed) {
                        detectedLastPlayed = u;
                    }
                }
            }
        }
    } catch(e) {}

    currentLastPlayedUrl = detectedLastPlayed;
    renderEpisodeLists(collection, playedVideosSet, currentLastPlayedUrl);
}

function isAudioFile(url) {
    const fileType = url.split('.').pop().toLowerCase();
    return audioExtensions.includes(fileType);
}

// Save video as watched in play.txt using WebDAV PUT
async function markVideoAsWatched(videoUrl, imageUrl) {
    try {
        const res = await fetch(activeConfig.playTxt);
        let old = res.ok ? await res.text() : "";
        let lines = old.split('\n').map(l => l.trim()).filter(l => l.length > 0);
        lines = lines.filter(l => l.split(',')[0].trim() !== videoUrl.trim());
        lines.unshift(`${videoUrl.trim()},${imageUrl.trim()}`);
        const newBody = lines.join('\n') + '\n';
        cachedPlayTxtData = newBody;
        cachedPlayTxtTime = Date.now();
        await fetch(activeConfig.playTxt, {
            method: 'PUT',
            headers: { 'Content-Type': 'text/plain' },
            body: newBody
        });
        showNotification("Episodio marcado como visto");
        activeItemMarkedAsSeen = true;
        if (currentOpenCollection) {
            await displayVideosForImage(currentOpenCollection);
        }
    } catch (e) {
        showNotification("Error al guardar en el servidor");
    }
}

// Unmark video as watched using WebDAV PUT on play.txt
async function unmarkVideoAsWatched(videoUrl) {
    try {
        const res = await fetch(activeConfig.playTxt);
        if (!res.ok) return;
        const old = await res.text();
        let lines = old.split('\n').map(l => l.trim()).filter(l => l.length > 0);
        lines = lines.filter(l => l.split(',')[0].trim() !== videoUrl.trim());
        const newBody = lines.join('\n') + (lines.length > 0 ? '\n' : '');
        cachedPlayTxtData = newBody;
        cachedPlayTxtTime = Date.now();
        await fetch(activeConfig.playTxt, {
            method: 'PUT',
            headers: { 'Content-Type': 'text/plain' },
            body: newBody
        });
        showNotification("Episodio desmarcado (marcado como pendiente)");
        if (currentLastPlayedUrl === videoUrl) {
            currentLastPlayedUrl = null;
        }
        activeItemMarkedAsSeen = false;
        if (currentOpenCollection) {
            await displayVideosForImage(currentOpenCollection);
        }
    } catch (e) {
        showNotification("Error al actualizar el servidor");
    }
}

// RENDER EXACT THREE SECTIONS ACCORDING TO USER'S CODE
function renderEpisodeLists(collection, playedVideosSet, lastPlayedUrl) {
    const filesList = document.getElementById("files-list");
    const seenList = document.getElementById("seen-list");
    const continueList = document.getElementById("continue-watching-list");

    filesList.innerHTML = ''; 
    seenList.innerHTML = ''; 
    continueList.innerHTML = '';

    let lastIndex = -1;
    if (lastPlayedUrl) {
        lastIndex = collection.videos.findIndex(v => v.url.trim() === lastPlayedUrl.trim());
    }

    let activeVideo = null;

    if (lastIndex !== -1) {
        activeVideo = collection.videos[lastIndex];

        // All episodes prior to lastIndex are in "Ya Vistos"
        for (let i = 0; i < lastIndex; i++) {
            seenList.appendChild(createVideoCard(collection.videos[i], true, collection.image, collection));
        }

        if (activeItemMarkedAsSeen) {
            seenList.appendChild(createVideoCard(activeVideo, true, collection.image, collection));
            activeVideo = null;
        }

        // All episodes after lastIndex are in "Archivos / Episodios" (pendientes)
        for (let i = lastIndex + 1; i < collection.videos.length; i++) {
            filesList.appendChild(createVideoCard(collection.videos[i], false, collection.image, collection));
        }
    } else {
        // No episode played yet: all in "Archivos / Episodios"
        for (let i = 0; i < collection.videos.length; i++) {
            filesList.appendChild(createVideoCard(collection.videos[i], false, collection.image, collection));
        }
    }

    // Active episode goes to "Continuar Viendo"
    if (activeVideo) {
        continueList.appendChild(createVideoCard(activeVideo, false, collection.image, collection, true));
    }

    // Render non-matching subtitle files at the bottom of filesList
    const nonMatchingSubs = (collection.subtitles || []).filter(s => !s.matched);
    const subsToRender = nonMatchingSubs.length > 0 ? nonMatchingSubs : ((collection.videos || []).length === 0 ? (collection.subtitles || []) : []);
    if (subsToRender.length > 0) {
        const subHeader = document.createElement('div');
        subHeader.className = 'sub-section-header';
        subHeader.style.cssText = 'grid-column: 1 / -1; margin-top: 20px; margin-bottom: 10px; padding: 8px 14px; background: rgba(99, 102, 241, 0.15); border-left: 4px solid #6366f1; border-radius: 6px; font-weight: 700; color: #a5b4fc; font-size: 0.9rem; display: flex; align-items: center; gap: 8px;';
        subHeader.innerHTML = `💬 Subtítulos Adicionales (${subsToRender.length})`;
        filesList.appendChild(subHeader);

        subsToRender.forEach(subFile => {
            filesList.appendChild(createSubtitleCard(subFile, collection));
        });
    }

    const total = collection.videos.length;
    const watchedCount = lastIndex !== -1 ? (activeItemMarkedAsSeen ? lastIndex + 1 : lastIndex) : 0;
    document.getElementById('episodeCount').innerHTML = `Total: ${total} | Vistos: ${watchedCount} | Pendientes: ${total - watchedCount}`;

    setTimeout(() => {
        const contItem = continueList.querySelector('.episode-card') || filesList.querySelector('.episode-card') || seenList.querySelector('.episode-card');
        if (contItem) setFocusToElement(contItem);
    }, 100);
}

function formatFileSize(bytes) {
    if (!bytes || isNaN(bytes) || bytes <= 0) return '';
    if (bytes >= 1073741824) {
        return (bytes / 1073741824).toFixed(1) + ' GB';
    } else if (bytes >= 1048576) {
        return (bytes / 1048576).toFixed(0) + ' MB';
    } else {
        return (bytes / 1024).toFixed(0) + ' KB';
    }
}

const fileSizeCache = {};
const pendingSizeCallbacks = {};

function getOrFetchFileSize(url, onLoaded, fallbackBytes = 0) {
    if (fallbackBytes && fallbackBytes > 0) {
        const f = formatFileSize(fallbackBytes);
        fileSizeCache[url] = f;
        return f;
    }
    if (!url) return '';
    if (fileSizeCache[url]) return fileSizeCache[url];
    try {
        const cached = localStorage.getItem('file_size_' + encodeURIComponent(url));
        if (cached) {
            fileSizeCache[url] = cached;
            return cached;
        }
    } catch(e) {}

    const cbId = 'cb_' + Math.random().toString(36).substr(2, 9);
    pendingSizeCallbacks[cbId] = (size) => {
        if (size > 0) {
            const formatted = formatFileSize(size);
            fileSizeCache[url] = formatted;
            try { localStorage.setItem('file_size_' + encodeURIComponent(url), formatted); } catch (e) {}
            if (onLoaded) onLoaded(formatted);
        }
    };

    if (window.AndroidBridge && window.AndroidBridge.getFileSizeAsync) {
        window.AndroidBridge.getFileSizeAsync(url, cbId);
    } else {
        fetch(url, { method: 'HEAD' }).then(res => {
            const len = parseInt(res.headers.get('content-length') || '0', 10);
            if (len > 0) {
                const formatted = formatFileSize(len);
                fileSizeCache[url] = formatted;
                try { localStorage.setItem('file_size_' + encodeURIComponent(url), formatted); } catch (e) {}
                if (onLoaded) onLoaded(formatted);
            }
        }).catch(() => {});
    }
    return '';
}

window.onFileSizeReceived = function(callbackId, size) {
    if (pendingSizeCallbacks[callbackId]) {
        pendingSizeCallbacks[callbackId](size);
        delete pendingSizeCallbacks[callbackId];
    }
};

function downloadVideoFile(url, fileName) {
    if (!url) return;
    if (window.AndroidBridge && window.AndroidBridge.downloadFile) {
        window.AndroidBridge.downloadFile(url, fileName || url.split('/').pop());
    } else {
        const a = document.createElement('a');
        a.href = url;
        a.download = fileName || url.split('/').pop();
        a.target = '_blank';
        document.body.appendChild(a);
        a.click();
        document.body.removeChild(a);
        showNotification("Descarga iniciada en navegador");
    }
}

function createVideoCard(video, isPlayed, collectionImage, collection, isContinuing = false) {
    const card = document.createElement('div');
    card.className = 'episode-card';
    if (isPlayed) card.classList.add('played');
    card.tabIndex = 0;
    
    const thumb = document.createElement('div');
    thumb.className = 'ep-thumb';
    const img = document.createElement('img');
    img.src = collectionImage;
    img.loading = 'lazy';
    thumb.appendChild(img);

    if (isPlayed) {
        const overlay = document.createElement('div');
        overlay.className = 'ep-played-overlay';
        overlay.innerHTML = `<svg viewBox="0 0 24 24" width="16" height="16" fill="currentColor"><path d="M9 16.17L4.83 12l-1.42 1.41L9 19 21 7l-1.41-1.41z"/></svg> VISTO`;
        thumb.appendChild(overlay);
    }
    card.appendChild(thumb);

    const info = document.createElement('div');
    info.className = 'ep-info';
    const title = document.createElement('div');
    title.className = 'ep-title';
    title.textContent = video.name.replace(/^(\d+)_/,'').replace(/\.[^/.]+$/, '');
    info.appendChild(title);

    const metaRow = document.createElement('div');
    metaRow.className = 'ep-meta-row';
    const badge = document.createElement('span');
    if (isPlayed) {
        badge.className = 'ep-status-badge watched';
        badge.innerHTML = `<svg viewBox="0 0 24 24" width="12" height="12" fill="currentColor"><path d="M9 16.17L4.83 12l-1.42 1.41L9 19 21 7l-1.41-1.41z"/></svg> REPRODUCIDO`;
    } else {
        badge.className = 'ep-status-badge pending';
        badge.textContent = isContinuing ? 'CONTINUAR' : 'PENDIENTE';
    }
    metaRow.appendChild(badge);

    // Muestra en cada episodio, debajo en pequeño, el tamaño del archivo en gigas o megabytes
    const sizeBadge = document.createElement('span');
    sizeBadge.className = 'ep-filesize-badge';
    const initialSize = getOrFetchFileSize(video.url, (formatted) => {
        if (sizeBadge) sizeBadge.textContent = `💾 ${formatted}`;
    }, video.size || 0);
    sizeBadge.textContent = initialSize ? `💾 ${initialSize}` : `💾 ...`;
    metaRow.appendChild(sizeBadge);

    if (video.hasSubtitles) {
        const subBadge = document.createElement('span');
        subBadge.className = 'ep-status-badge sub-badge';
        subBadge.innerHTML = `💬 SUB`;
        subBadge.title = `Subtítulos disponibles: ${video.matchingSubName || ''}`;
        metaRow.appendChild(subBadge);
    }

    info.appendChild(metaRow);
    card.appendChild(info);

    const actionsContainer = document.createElement('div');
    actionsContainer.className = 'ep-actions';

    // Botón para descargar el episodio o película
    const downloadBtn = document.createElement('button');
    downloadBtn.className = 'ep-download-btn';
    downloadBtn.tabIndex = 0;
    downloadBtn.innerHTML = `📥 Descargar`;
    downloadBtn.title = "Descargar este archivo";
    const dlAction = (e) => {
        e.stopPropagation();
        downloadVideoFile(video.url, video.name);
    };
    downloadBtn.onclick = dlAction;
    downloadBtn.addEventListener('keydown', (e) => { if (e.key === 'Enter') dlAction(e); });
    actionsContainer.appendChild(downloadBtn);

    // Direct toggle button to mark or unmark watched state with WebDAV PUT
    const toggleBtn = document.createElement('button');
    toggleBtn.className = 'ep-toggle-watch-btn';
    toggleBtn.tabIndex = 0;
    if (isPlayed) {
        toggleBtn.classList.add('is-watched');
        toggleBtn.innerHTML = `✕ Desmarcar`;
        toggleBtn.title = "Desmarcar episodio (marcar como pendiente)";
        const toggleAction = (e) => {
            e.stopPropagation();
            unmarkVideoAsWatched(video.url);
        };
        toggleBtn.onclick = toggleAction;
        toggleBtn.addEventListener('keydown', (e) => { if (e.key === 'Enter') toggleAction(e); });
    } else {
        toggleBtn.innerHTML = `✓ Marcar visto`;
        toggleBtn.title = "Marcar como visto";
        const toggleAction = (e) => {
            e.stopPropagation();
            markVideoAsWatched(video.url, collectionImage);
        };
        toggleBtn.onclick = toggleAction;
        toggleBtn.addEventListener('keydown', (e) => { if (e.key === 'Enter') toggleAction(e); });
    }
    actionsContainer.appendChild(toggleBtn);
    card.appendChild(actionsContainer);

    card.onclick = () => openFile(video.url, collectionImage);
    card.addEventListener('keydown', (e) => {
        if (e.key === 'Enter' && e.target === card) {
            card.click();
        }
    });
    return card;
}

function createSubtitleCard(subFile, collection) {
    const card = document.createElement('div');
    card.className = 'episode-card subtitle-card';
    card.tabIndex = 0;

    const thumb = document.createElement('div');
    thumb.className = 'ep-thumb';
    thumb.style.cssText = 'display: flex; align-items: center; justify-content: center; background: rgba(99, 102, 241, 0.2); font-size: 1.8rem; position: relative;';
    const ext = subFile.name.split('.').pop().toUpperCase();
    thumb.innerHTML = `💬 <span style="position: absolute; bottom: 4px; right: 4px; font-size: 0.65rem; background: #6366f1; color: white; padding: 1px 4px; border-radius: 3px; font-weight: 800;">${ext}</span>`;
    card.appendChild(thumb);

    const info = document.createElement('div');
    info.className = 'ep-info';

    const title = document.createElement('div');
    title.className = 'ep-title';
    title.textContent = subFile.name;
    info.appendChild(title);

    const metaRow = document.createElement('div');
    metaRow.className = 'ep-meta-row';
    const badge = document.createElement('span');
    badge.className = 'ep-status-badge sub-badge';
    badge.textContent = `SUBTÍTULO (${ext})`;
    metaRow.appendChild(badge);
    info.appendChild(metaRow);
    card.appendChild(info);

    const actionsContainer = document.createElement('div');
    actionsContainer.className = 'ep-actions';

    const downloadBtn = document.createElement('button');
    downloadBtn.className = 'ep-download-btn';
    downloadBtn.tabIndex = 0;
    downloadBtn.innerHTML = `📥 Descargar`;
    downloadBtn.onclick = (e) => {
        e.stopPropagation();
        downloadVideoFile(subFile.url, subFile.name);
    };
    actionsContainer.appendChild(downloadBtn);

    const selectBtn = document.createElement('button');
    selectBtn.className = 'ep-toggle-watch-btn';
    selectBtn.tabIndex = 0;
    selectBtn.innerHTML = `🎬 Usar con video...`;
    selectBtn.onclick = (e) => {
        e.stopPropagation();
        openSubtitleVideoAssociationModal(subFile, collection);
    };
    actionsContainer.appendChild(selectBtn);

    card.appendChild(actionsContainer);

    card.onclick = () => openSubtitleVideoAssociationModal(subFile, collection);
    card.addEventListener('keydown', (e) => {
        if (e.key === 'Enter' && e.target === card) {
            card.click();
        }
    });

    return card;
}

function openSubtitleVideoAssociationModal(subFile, collection) {
    if (!collection || !collection.videos || collection.videos.length === 0) {
        showNotification("No hay videos en esta colección");
        return;
    }

    if (collection.videos.length === 1) {
        openFile(collection.videos[0].url, collection.image, subFile.url);
        return;
    }

    let existingModal = document.getElementById('subAssocModal');
    if (existingModal) existingModal.remove();

    const modal = document.createElement('div');
    modal.id = 'subAssocModal';
    modal.style.cssText = 'position: fixed; inset: 0; background: rgba(0,0,0,0.85); backdrop-filter: blur(10px); z-index: 99999; display: flex; align-items: center; justify-content: center; padding: 20px;';

    const content = document.createElement('div');
    content.style.cssText = 'background: #111827; border: 1px solid rgba(99, 102, 241, 0.4); border-radius: 16px; max-width: 500px; width: 100%; max-height: 80vh; display: flex; flex-direction: column; overflow: hidden; box-shadow: 0 20px 50px rgba(0,0,0,0.9);';

    const header = document.createElement('div');
    header.style.cssText = 'padding: 16px 20px; background: rgba(99, 102, 241, 0.15); border-bottom: 1px solid rgba(255,255,255,0.1); display: flex; justify-content: space-between; align-items: center;';
    header.innerHTML = `<h3 style="margin:0; font-size:1.1rem; color:#fff;">Seleccionar Video para Subtítulo</h3><span style="font-size:0.8rem; color:#a5b4fc;">${subFile.name}</span>`;
    content.appendChild(header);

    const body = document.createElement('div');
    body.style.cssText = 'padding: 16px; overflow-y: auto; display: flex; flex-direction: column; gap: 8px; flex: 1;';

    collection.videos.forEach(vid => {
        const item = document.createElement('button');
        item.style.cssText = 'padding: 12px 16px; background: rgba(255,255,255,0.06); border: 1px solid rgba(255,255,255,0.1); border-radius: 10px; color: #fff; text-align: left; font-size: 0.95rem; cursor: pointer; transition: all 0.2s; display: flex; align-items: center; gap: 10px;';
        item.innerHTML = `<span>🎬</span> <span style="flex:1; overflow:hidden; text-overflow:ellipsis; white-space:nowrap;">${vid.name.replace(/^(\d+)_/,'').replace(/\.[^/.]+$/, '')}</span>`;
        item.onclick = () => {
            modal.remove();
            openFile(vid.url, collection.image, subFile.url);
        };
        item.onfocus = () => { item.style.background = '#6366f1'; item.style.borderColor = '#818cf8'; };
        item.onblur = () => { item.style.background = 'rgba(255,255,255,0.06)'; item.style.borderColor = 'rgba(255,255,255,0.1)'; };
        body.appendChild(item);
    });

    content.appendChild(body);

    const footer = document.createElement('div');
    footer.style.cssText = 'padding: 12px 16px; border-top: 1px solid rgba(255,255,255,0.1); text-align: right;';
    const cancelBtn = document.createElement('button');
    cancelBtn.style.cssText = 'padding: 8px 16px; background: rgba(255,255,255,0.1); border: none; border-radius: 8px; color: #fff; cursor: pointer;';
    cancelBtn.textContent = 'Cancelar';
    cancelBtn.onclick = () => modal.remove();
    footer.appendChild(cancelBtn);
    content.appendChild(footer);

    modal.appendChild(content);
    document.body.appendChild(modal);

    setTimeout(() => {
        const first = body.querySelector('button');
        if (first) first.focus();
    }, 50);
}

// Persistence for selected media player (cache & native preferences)
function saveSelectedPlayer(player) {
    if (!player) return;
    try {
        localStorage.setItem('selected_player', player);
    } catch (e) {}
    if (window.AndroidBridge && window.AndroidBridge.saveSelectedPlayer) {
        try {
            window.AndroidBridge.saveSelectedPlayer(player);
        } catch (e) {}
    }
}

function getStoredPlayer() {
    let player = '';
    if (window.AndroidBridge && window.AndroidBridge.getSelectedPlayer) {
        try {
            player = window.AndroidBridge.getSelectedPlayer();
        } catch (e) {}
    }
    if (!player || player === 'chromecast') {
        if (player === 'chromecast') {
            try { localStorage.setItem('selected_player', 'interno'); } catch (e) {}
            if (window.AndroidBridge && window.AndroidBridge.saveSelectedPlayer) {
                try { window.AndroidBridge.saveSelectedPlayer('interno'); } catch (e) {}
            }
            player = 'interno';
        }
        try {
            if (!player) player = localStorage.getItem('selected_player');
        } catch (e) {}
    }
    if (player === 'chromecast') player = 'interno';
    return player || 'interno';
}

const PLAYER_CONFIG = {
    interno: { name: 'Player Interno (MPV / VLC)', icon: '🎬' },
    mpv: { name: 'MPV Player', icon: '⚡' },
    nova: { name: 'Nova Player', icon: '🌟' },
    vlc: { name: 'VLC', icon: '🟧' },
    generic: { name: 'Otro Reproductor', icon: '🔗' }
};

function updatePlayerSelectorButtonUI(mode) {
    const config = PLAYER_CONFIG[mode] || PLAYER_CONFIG.interno;
    const label = document.getElementById('playerSelectorLabel');
    const icon = document.getElementById('playerSelectorIcon');
    if (label) label.textContent = config.name;
    if (icon) icon.textContent = config.icon;
}

function openPlayerModal(e) {
    if (e) { e.preventDefault(); e.stopPropagation(); }
    const modal = document.getElementById('playerModalDialog');
    if (!modal) return;
    const current = getStoredPlayer();
    document.querySelectorAll('.player-choice-option').forEach(btn => {
        if (btn.dataset.player === current) {
            btn.classList.add('selected');
        } else {
            btn.classList.remove('selected');
        }
    });
    modal.style.display = 'flex';
    setTimeout(() => {
        const activeBtn = modal.querySelector(`.player-choice-option[data-player="${current}"]`) || modal.querySelector('.player-choice-option');
        if (activeBtn) activeBtn.focus();
    }, 60);
}

function closePlayerModal() {
    const modal = document.getElementById('playerModalDialog');
    if (modal) modal.style.display = 'none';
    const btn = document.getElementById('playerSelectorBtn');
    if (btn) btn.focus();
}

function selectPlayerChoice(mode) {
    saveSelectedPlayer(mode);
    updatePlayerSelectorButtonUI(mode);
    const selector = document.getElementById('playerSelector');
    if (selector) selector.value = mode;
    closePlayerModal();
    showNotification(`Reproductor: ${(PLAYER_CONFIG[mode] || {}).name || mode}`);
}

function initPlayerSelector() {
    const stored = getStoredPlayer();
    const selector = document.getElementById('playerSelector');
    if (selector) selector.value = stored;
    updatePlayerSelectorButtonUI(stored);

    const btn = document.getElementById('playerSelectorBtn');
    if (btn) {
        btn.onclick = openPlayerModal;
        btn.onkeydown = (e) => {
            if (e.key === 'Enter') {
                e.preventDefault();
                openPlayerModal(e);
            }
        };
    }

    const closeBtn = document.getElementById('closePlayerModalBtn');
    if (closeBtn) closeBtn.onclick = closePlayerModal;

    const modal = document.getElementById('playerModalDialog');
    if (modal) {
        modal.onclick = (e) => {
            if (e.target === modal) closePlayerModal();
        };
    }

    document.querySelectorAll('.player-choice-option').forEach(option => {
        const mode = option.dataset.player;
        option.onclick = () => selectPlayerChoice(mode);
        option.onkeydown = (e) => {
            if (e.key === 'Enter') {
                e.preventDefault();
                selectPlayerChoice(mode);
            }
        };
    });
}

let playerProgressCache = {};

async function loadPlayerProgress() {
    if (!activeConfig || !activeConfig.playerJson) return;
    try {
        const res = await fetch(activeConfig.playerJson);
        if (res.ok) {
            playerProgressCache = await res.json();
        } else {
            playerProgressCache = {};
        }
    } catch(e) {
        playerProgressCache = {};
    }
}

// Media Opening with External Player Intent / WebView / Chromecast
async function openFile(url, img, customSubUrl = null) {
    activeItemMarkedAsSeen = false;
    currentLastPlayedUrl = url;
    await saveVideoPath(url, img);
    await loadPlayerProgress();
    const progressData = playerProgressCache[url];
    const resumePosition = progressData ? (progressData.positionMs || 0) : 0;

    const title = url.split('/').pop() || 'Video';

    let matchingSubUrl = customSubUrl || '';
    let availableSubs = [];
    if (currentOpenCollection && videoCollections[currentOpenCollection]) {
        const coll = videoCollections[currentOpenCollection];
        if (coll.subtitles && coll.subtitles.length > 0) {
            availableSubs = coll.subtitles.map(s => ({ name: s.name, url: s.url }));
        }
        if (!matchingSubUrl) {
            const currentVid = (coll.videos || []).find(v => v.url === url);
            if (currentVid && currentVid.matchingSubUrl) {
                matchingSubUrl = currentVid.matchingSubUrl;
            }
        }
    }
    const availableSubsJson = JSON.stringify(availableSubs);

    if (currentOpenCollection && videoCollections[currentOpenCollection]) {
        await displayVideosForImage(currentOpenCollection);
    }

    const selector = document.getElementById('playerSelector');
    let mode = (selector && selector.value) ? selector.value : getStoredPlayer();
    if (mode === 'chromecast') mode = 'interno';
    saveSelectedPlayer(mode);

    const isAudio = isAudioFile(url);

    // If Player Interno (MPV de la propia aplicación)
    if (mode === 'interno' || mode === 'internal') {
        if (isAudio) {
            initMaterialPlayer(url, img);
        } else if (window.AndroidBridge && window.AndroidBridge.openInternalPlayer) {
            const pJson = (activeConfig && activeConfig.playerJson) ? activeConfig.playerJson : '';
            window.AndroidBridge.openInternalPlayer(url, title, img || '', resumePosition, pJson, availableSubsJson, matchingSubUrl);
        } else {
            openWebPlayer3(url, img, title);
        }
        return;
    }

    if (mode === 'web') {
        if (isAudio) {
            initMaterialPlayer(url, img);
        } else {
            openWebPlayer3(url, img, title);
        }
        return;
    }

    let mimeType = isAudio ? 'audio/*' : 'video/*';
    let packageName = '';
    if (mode === 'vlc') packageName = 'package=org.videolan.vlc;';
    else if (mode === 'mpv') packageName = 'package=is.xyz.mpv;';
    else if (mode === 'nova') packageName = 'package=org.courville.nova;';

    // Direct native intent launch via AndroidBridge
    if (window.AndroidBridge && window.AndroidBridge.openExternalPlayer) {
        window.AndroidBridge.openExternalPlayer(url, mode, mimeType, resumePosition);
        return;
    }

    // Standard Android Intent URI fallback
    const intentUrl = `intent:${url}#Intent;action=android.intent.action.VIEW;${packageName}type=${mimeType};end`;
    window.location.href = intentUrl;
}

async function saveVideoPath(url, img) {
    try {
        const res = await fetch(activeConfig.playTxt); 
        const old = res.ok ? await res.text() : "";
        let lines = old.split('\n').map(l => l.trim()).filter(l => l.length > 0);
        lines = lines.filter(l => l.split(',')[0].trim() !== url.trim());
        lines.unshift(`${url.trim()},${img.trim()}`);
        const newContent = lines.join('\n') + '\n';
        await fetch(activeConfig.playTxt, { method:'PUT', headers:{'Content-Type':'text/plain'}, body: newContent });
    } catch(e) {}
}

function initMaterialPlayer(audioUrl, imageUrl) {
    document.getElementById('heroSection').style.display = 'none';
    const playerDiv = document.getElementById('audioMaterialPlayer');
    playerDiv.classList.add('active');

    const audio = document.getElementById('matAudioPlayer');
    const source = document.getElementById('matAudioSource');
    source.src = audioUrl;
    audio.load();
    audio.play();

    document.getElementById('matCoverImage').src = imageUrl;
    document.getElementById('matPlayerInfo').textContent = audioUrl.split('/').pop();

    document.getElementById('matPlayButton').onclick = () => {
        if (audio.paused) audio.play(); else audio.pause();
    };
    document.getElementById('matStopButton').onclick = () => {
        audio.pause(); audio.currentTime = 0;
    };
    document.getElementById('matSkipBackButton').onclick = () => { audio.currentTime -= 30; };
    document.getElementById('matSkipForwardButton').onclick = () => { audio.currentTime += 30; };
    document.getElementById('matSkipBack5Button').onclick = () => { audio.currentTime -= 5; };
    document.getElementById('matSkipForward5Button').onclick = () => { audio.currentTime += 5; };
    
    document.getElementById('matCloseBtn').onclick = () => {
        audio.pause();
        playerDiv.classList.remove('active');
        document.getElementById('heroSection').style.display = 'flex';
    };

    audio.ontimeupdate = () => {
        const cur = formatTime(audio.currentTime);
        const dur = formatTime(audio.duration || 0);
        document.getElementById('matTimeDisplay').textContent = `${cur} / ${dur}`;
        const pct = (audio.currentTime / (audio.duration || 1)) * 100;
        document.getElementById('matProgressBar').style.width = `${pct}%`;
    };
}

let webPlayerControlsTimeout = null;

function openWebPlayer3(url, img, title) {
    const container = document.getElementById('playerWeb3Container');
    const video = document.getElementById('mainVideo');
    const playPauseBtn = document.getElementById('playPauseBtn');
    const titleEl = document.getElementById('webPlayerTitle');
    const timeDisplay = document.getElementById('timeDisplay');
    const progressBar = document.getElementById('progressBar');
    const progressContainer = document.getElementById('progressContainer');
    const seekBack10 = document.getElementById('btnSeekBack10');
    const seekFwd10 = document.getElementById('btnSeekForward10');
    const seekFeedback = document.getElementById('webSeekFeedback');
    const controls = document.getElementById('playerControls');

    if (titleEl) {
        titleEl.textContent = title || (url ? url.split('/').pop() : 'Video');
    }

    container.style.display = 'block';
    video.src = url;
    video.play().catch(e => console.log('Autoplay blocked:', e));

    const showFeedback = (txt) => {
        if (!seekFeedback) return;
        seekFeedback.textContent = txt;
        seekFeedback.style.display = 'block';
        clearTimeout(seekFeedback._timer);
        seekFeedback._timer = setTimeout(() => {
            seekFeedback.style.display = 'none';
        }, 1200);
    };

    const resetControlsTimer = () => {
        if (!controls) return;
        controls.style.opacity = '1';
        controls.style.pointerEvents = 'auto';
        clearTimeout(webPlayerControlsTimeout);
        if (!video.paused) {
            webPlayerControlsTimeout = setTimeout(() => {
                controls.style.opacity = '0';
                controls.style.pointerEvents = 'none';
            }, 3500);
        }
    };

    container.onmousemove = resetControlsTimer;
    container.ontouchstart = resetControlsTimer;

    const togglePlay = () => {
        if (video.paused) {
            video.play();
            if (playPauseBtn) playPauseBtn.textContent = '❚❚';
            showFeedback('▶');
        } else {
            video.pause();
            if (playPauseBtn) playPauseBtn.textContent = '▶';
            showFeedback('❚❚');
        }
        resetControlsTimer();
    };

    if (playPauseBtn) {
        playPauseBtn.onclick = togglePlay;
    }

    if (seekBack10) {
        seekBack10.onclick = () => {
            video.currentTime = Math.max(0, video.currentTime - 10);
            showFeedback('-10s');
            resetControlsTimer();
        };
    }

    if (seekFwd10) {
        seekFwd10.onclick = () => {
            video.currentTime = Math.min(video.duration || 0, video.currentTime + 10);
            showFeedback('+10s');
            resetControlsTimer();
        };
    }

    if (progressContainer) {
        progressContainer.onclick = (e) => {
            const rect = progressContainer.getBoundingClientRect();
            const pos = (e.clientX - rect.left) / rect.width;
            if (video.duration) {
                video.currentTime = pos * video.duration;
            }
            resetControlsTimer();
        };
    }

    video.ontimeupdate = () => {
        const cur = formatTime(video.currentTime);
        const dur = formatTime(video.duration || 0);
        if (timeDisplay) timeDisplay.textContent = `${cur} / ${dur}`;
        if (progressBar && video.duration) {
            const pct = (video.currentTime / video.duration) * 100;
            progressBar.style.width = `${pct}%`;
        }
    };

    video.onplay = () => {
        if (playPauseBtn) playPauseBtn.textContent = '❚❚';
        resetControlsTimer();
    };

    video.onpause = () => {
        if (playPauseBtn) playPauseBtn.textContent = '▶';
        if (controls) {
            controls.style.opacity = '1';
            controls.style.pointerEvents = 'auto';
        }
    };

    const closeHandler = () => {
        video.pause();
        video.src = '';
        container.style.display = 'none';
        clearTimeout(webPlayerControlsTimeout);
        document.removeEventListener('keydown', keyHandler);
    };

    document.getElementById('player3CloseBtn').onclick = closeHandler;

    const keyHandler = (e) => {
        if (container.style.display === 'none') return;
        if (e.key === ' ' || e.key === 'Enter') {
            e.preventDefault();
            togglePlay();
        } else if (e.key === 'ArrowLeft') {
            e.preventDefault();
            video.currentTime = Math.max(0, video.currentTime - 10);
            showFeedback('-10s');
            resetControlsTimer();
        } else if (e.key === 'ArrowRight') {
            e.preventDefault();
            video.currentTime = Math.min(video.duration || 0, video.currentTime + 10);
            showFeedback('+10s');
            resetControlsTimer();
        } else if (e.key === 'Escape' || e.key === 'Backspace') {
            e.preventDefault();
            closeHandler();
        }
    };

    document.addEventListener('keydown', keyHandler);

    document.getElementById('fsToggleBtn').onclick = () => {
        if (!document.fullscreenElement) {
            container.requestFullscreen().catch(() => {});
        } else {
            document.exitFullscreen().catch(() => {});
        }
    };

    resetControlsTimer();
}

function formatTime(seconds) {
    const m = Math.floor(seconds / 60);
    const s = Math.floor(seconds % 60);
    return `${m}:${s < 10 ? '0' : ''}${s}`;
}

function showNotification(msg) {
    const notif = document.getElementById('notification');
    if (!notif) return;
    notif.textContent = msg;
    notif.classList.add('show', 'info');
    setTimeout(() => notif.classList.remove('show', 'info'), 2500);
}

async function reproducirAleatorio() {
    if (filteredImages.length === 0) return;
    const randomImage = filteredImages[Math.floor(Math.random() * filteredImages.length)];
    const imageName = randomImage.split('/').pop();
    
    showNotification("Preparando previsualización aleatoria (45%)...");

    try {
        const response = await fetch(activeConfig.txtURL);
        if (!response.ok) {
            abrirImagen(imageName);
            return;
        }
        const text = await response.text();
        const lines = text.split('\n').filter(l => l.trim());
        
        const getFileNumber = (name) => { const m = name.match(/^(\d+)_/); return m ? parseInt(m[1]) : 0; };
        const getFileType = (name) => {
            const ext = name.split('.').pop().toLowerCase();
            if(['jpg','jpeg','png','gif','webp'].includes(ext)) return 'image';
            if(['mp4','mkv','avi','webm','mp3','m4a','opus','flac','m4b','ts'].includes(ext)) return 'video';
            if(['srt','vtt','ass','ssa'].includes(ext)) return 'subtitle';
            return '';
        };

        let files = [];
        lines.forEach(line => {
            const parts = line.split(',');
            const url = parts[0].trim();
            const fileName = decodeURIComponent(url.split('/').pop());
            files.push({ name: fileName, path: url, type: getFileType(fileName), number: getFileNumber(fileName) });
        });
        files.sort((a, b) => a.number - b.number);

        let collections = {};
        let lastImageName = null;
        let lastImageNumber = -1;
        files.forEach(file => {
            if (file.type === 'image') {
                lastImageNumber = file.number;
                lastImageName = file.name;
                collections[file.name] = { image: file.path, imageName: file.name, videos: [] };
            } else if (file.type === 'video' && lastImageNumber !== -1) {
                if (collections[lastImageName]) {
                    collections[lastImageName].videos.push({ url: file.path, name: file.name });
                }
            }
        });

        const previewList = [];
        for (const [colName, colObj] of Object.entries(collections)) {
            if (colObj.videos.length > 0) {
                const targetVid = colObj.videos[0];
                if (targetVid) {
                    previewList.push({
                        url: targetVid.url,
                        title: colName.replace(/^(\d+_)/, '').replace(/\.[^/.]+$/, ''),
                        posterUrl: colObj.image
                    });
                }
            }
        }

        const validCollections = Object.values(collections).filter(c => c.videos && c.videos.length > 0);
        if (validCollections.length === 0) {
            showNotification("No se encontraron videos disponibles");
            return;
        }

        const chosenCol = validCollections[Math.floor(Math.random() * validCollections.length)];
        const vid = chosenCol.videos[0];
        const title = chosenCol.imageName.replace(/^(\d+_)/, '').replace(/\.[^/.]+$/, '');
        const pJson = activeConfig.playerJson || '';
        const previewJsonStr = JSON.stringify(previewList);
        const playTxt = activeConfig.playTxt || '';
        let watchLaterUrl = activeConfig.watchLaterFullURL || '';
        if (!watchLaterUrl && activeConfig.watchLaterFile) {
            watchLaterUrl = telegramBaseURL + activeConfig.watchLaterFile;
        }

        if (window.AndroidBridge && window.AndroidBridge.openInternalPlayerPreview) {
            window.AndroidBridge.openInternalPlayerPreview(vid.url, title, chosenCol.image, pJson, previewJsonStr, 45.0, playTxt, watchLaterUrl);
        } else {
            abrirImagen(chosenCol.imageName);
        }
    } catch(e) {
        showNotification("Error al iniciar reproducción aleatoria");
    }
}

// Descargar biblioteca del servidor (bajar archivos de portadas, videos... igual que al abrir la app)
async function descargarBiblioteca(e) {
    if (e && e.preventDefault) e.preventDefault();
    if (isSyncing) return;
    if (!activeConfig) {
        activeConfig = MODES[currentMode || 'series'] || MODES.series;
    }
    isSyncing = true;
    const btn = document.getElementById('downloadCloudBtn');
    const icon = btn ? (btn.querySelector('svg') || btn) : null;
    if (icon) icon.classList.add('rotating');
    showNotification("Descargando biblioteca del servidor...");
    try {
        await cargarImagenes();
        mostrarImagenes();
        showNotification("Biblioteca descargada con éxito");
    } catch (e) {
        console.error("Error al descargar biblioteca:", e);
        showNotification("Error al descargar biblioteca del servidor");
    } finally {
        if (icon) icon.classList.remove('rotating');
        isSyncing = false;
    }
}

// Sincronizar con la ruta de donde están las series y películas (escaneo de directorio, filtrado, orden numérico y WebDAV PUT)
async function sincronizar(e) {
    if (e && e.preventDefault) e.preventDefault();
    if (isSyncing) return;
    if (!activeConfig) {
        activeConfig = MODES[currentMode || 'series'] || MODES.series;
    }
    isSyncing = true;
    const btn = document.getElementById('syncIconBtn');
    const icon = btn ? (btn.querySelector('svg') || btn) : null;
    if (icon) icon.classList.add('rotating');
    showNotification("Escaneando y sincronizando con " + activeConfig.baseURL + "...");

    try {
        // a) Escaneo del servidor: lee listado del directorio (HTML tipo Apache/WebDAV)
        const response = await fetch(activeConfig.baseURL);
        if (!response.ok) throw new Error("HTTP " + response.status);
        const text = await response.text();
        const parser = new DOMParser();
        const doc = parser.parseFromString(text, 'text/html');

        // b) Extracción y filtrado:
        // Extrae todos los enlaces <a>
        const allLinks = Array.from(doc.querySelectorAll('a'))
            .map(a => a.getAttribute('href') || a.href)
            .filter(Boolean);

        // Filtra solo imágenes (portadas) o archivos que empiezan con número_ (ej: 001_pelicula.mkv)
        const filteredLinks = allLinks.filter(url => {
            const filename = decodeURIComponent(url.split('/').filter(Boolean).pop() || '').split('?')[0];
            return imageExtensionsRegex.test(filename) || /^\d+_/.test(filename);
        });

        // c) Ordenamiento:
        // Para series y películas, ordena por el número inicial del archivo: 001, 002, 003...
        filteredLinks.sort((a, b) => {
            const fileA = decodeURIComponent(a.split('/').filter(Boolean).pop() || '').split('?')[0];
            const fileB = decodeURIComponent(b.split('/').filter(Boolean).pop() || '').split('?')[0];
            const numA = parseInt(fileA.split('_')[0], 10) || 0;
            const numB = parseInt(fileB.split('_')[0], 10) || 0;
            return numA - numB;
        });

        // d) Guardado en archivo índice:
        // Construye contenido: una URL por línea
        const fileContent = filteredLinks
            .map(url => {
                const filename = decodeURIComponent(url.split('/').filter(Boolean).pop() || '').split('?')[0];
                return `${activeConfig.baseURL}${filename}`;
            })
            .join('\n');

        // Guarda usando WebDAV (PUT) en el archivo .txt
        await fetch(activeConfig.txtURL, {
            method: 'PUT',
            headers: { 'Content-Type': 'text/plain' },
            body: fileContent
        });

        // e) Carga de la Galería
        await cargarImagenes();
        mostrarImagenes();
        showNotification("Sincronización completada (" + filteredLinks.length + " elementos)");
    } catch (error) {
        console.error("Error al sincronizar con la ruta:", error);
        showNotification("Error al sincronizar con la ruta");
        await cargarImagenes();
        mostrarImagenes();
    } finally {
        if (icon) icon.classList.remove('rotating');
        isSyncing = false;
    }
}

// TV D-Pad Spatial Navigation
function getVisibleContext() {
    const playerModal = document.getElementById('playerModalDialog');
    const hideModal = document.getElementById('hideManagerModal');
    const startupModal = document.getElementById('startupModeModal');
    const extModal = document.getElementById('extensionsModal');
    const srvModal = document.getElementById('serverModal');
    const detailsView = document.getElementById('details-view');
    const galleryView = document.getElementById('gallery-view');
    const localStorageView = document.getElementById('local-storage-view');

    if (playerModal && playerModal.style.display === 'flex') return playerModal;
    if (hideModal && hideModal.style.display === 'flex') return hideModal;
    if (startupModal && startupModal.style.display === 'flex') return startupModal;
    if (extModal && extModal.style.display === 'block') return extModal;
    if (srvModal && srvModal.style.display === 'flex') return srvModal;
    if (detailsView && detailsView.style.display === 'flex') return detailsView;
    if (galleryView && galleryView.style.display === 'block') return galleryView;
    if (localStorageView && localStorageView.style.display !== 'none') return localStorageView;
    return document.body;
}

function setFocusToElement(el, options = {}) {
    if (!el) return;
    document.querySelectorAll('.tv-focused').forEach(e => e.classList.remove('tv-focused'));
    el.classList.add('tv-focused');
    if (options.preventScroll) {
        el.focus({ preventScroll: true });
    } else {
        el.focus();
        el.scrollIntoView({ behavior: 'smooth', block: options.block || 'nearest', inline: 'nearest' });
    }
}

function initSpatialNavigation() {
    document.addEventListener('keydown', (e) => {
        if (['ArrowUp', 'ArrowDown', 'ArrowLeft', 'ArrowRight'].includes(e.key)) {
            const active = document.activeElement;
            if (active && (active.tagName === 'INPUT' || active.tagName === 'TEXTAREA')) {
                if (e.key === 'ArrowLeft' || e.key === 'ArrowRight') return;
            }
            e.preventDefault();
            navigate(e.key);
        }
    });

    document.addEventListener('focusin', (e) => {
        document.querySelectorAll('.tv-focused').forEach(el => el.classList.remove('tv-focused'));
        if (e.target && e.target !== document.body) {
            e.target.classList.add('tv-focused');
        }
    });
}

function navigate(direction) {
    const context = getVisibleContext();
    const focusableSelector = 'a[href], button, input, select, textarea, [tabindex]:not([tabindex="-1"])';
    const allFocusable = Array.from(context.querySelectorAll(focusableSelector))
        .filter(el => el.offsetParent !== null && !el.disabled && el.style.display !== 'none');
        
    if (allFocusable.length === 0) return;

    const currentElement = document.activeElement;
    if (!currentElement || !allFocusable.includes(currentElement)) {
        setFocusToElement(allFocusable[0]);
        return;
    }

    const filterInput = context.querySelector('#filterInput');
    const searchButton = context.querySelector('#searchButton');

    if (filterInput && filterInput.offsetParent !== null) {
        const filterRect = filterInput.getBoundingClientRect();
        const currentRect = currentElement.getBoundingClientRect();

        if (direction === 'ArrowDown' && currentRect.bottom <= filterRect.top + 20 && currentElement !== filterInput && currentElement !== searchButton) {
            const hasIntermediate = allFocusable.some(el => el !== currentElement && el !== filterInput && el !== searchButton && el.getBoundingClientRect().top > currentRect.bottom && el.getBoundingClientRect().bottom < filterRect.top);
            if (!hasIntermediate) {
                setFocusToElement(filterInput);
                return;
            }
        }
        if (direction === 'ArrowUp' && currentElement !== filterInput && currentElement !== searchButton) {
            const hasItemAbove = allFocusable.some(el => el !== currentElement && el !== filterInput && el !== searchButton && el.getBoundingClientRect().bottom <= currentRect.top + 10 && el.getBoundingClientRect().top >= filterRect.bottom - 20);
            if (!hasItemAbove && currentRect.top >= filterRect.bottom - 40) {
                setFocusToElement(filterInput);
                return;
            }
        }
    }

    const currentRect = currentElement.getBoundingClientRect();
    const currentCenter = { x: currentRect.left + currentRect.width / 2, y: currentRect.top + currentRect.height / 2 };
    let closestElement = null;
    let minDistance = Infinity;
    
    for (const el of allFocusable) {
        if (el === currentElement) continue;
        const rect = el.getBoundingClientRect();
        const center = { x: rect.left + rect.width / 2, y: rect.top + rect.height / 2 };
        let isValid = false;
        if (direction === 'ArrowRight') isValid = center.x > currentCenter.x + 3; 
        if (direction === 'ArrowLeft') isValid = center.x < currentCenter.x - 3; 
        if (direction === 'ArrowDown') isValid = center.y > currentCenter.y + 3; 
        if (direction === 'ArrowUp') isValid = center.y < currentCenter.y - 3; 
        
        if (isValid) {
            const dist = Math.sqrt(Math.pow(center.x - currentCenter.x, 2) + Math.pow(center.y - currentCenter.y, 2));
            const penalty = (direction === 'ArrowUp' || direction === 'ArrowDown') 
                ? Math.abs(center.x - currentCenter.x) * 2.5 
                : Math.abs(center.y - currentCenter.y) * 2.5;
            const weightedDist = dist + penalty;
            if (weightedDist < minDistance) {
                minDistance = weightedDist;
                closestElement = el;
            }
        }
    }
    if (closestElement) {
        setFocusToElement(closestElement);
    }
}

// Window functions callable from native Android TV Activity
window.navigateTv = function(direction) {
    navigate(direction);
};

window.clickFocusedTv = function() {
    const el = document.querySelector('.tv-focused') || document.activeElement;
    if (el) {
        if (typeof el.click === 'function') {
            el.click();
        }
        try {
            el.dispatchEvent(new MouseEvent('click', { bubbles: true, cancelable: true, view: window }));
        } catch(e) {}
        try {
            el.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true }));
        } catch(e) {}
        try {
            el.dispatchEvent(new KeyboardEvent('keyup', { key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true }));
        } catch(e) {}
    }
};

// Remote / Android Back button handler
window.handleTvBack = function() {
    try {
        const sendTvModal = document.getElementById('sendToTvModal');
        if (sendTvModal && sendTvModal.style.display === 'flex') {
            const closeBtn = document.getElementById('closeSendToTvModal');
            if (closeBtn) closeBtn.click(); else sendTvModal.style.display = 'none';
            return true;
        }
        const hideModal = document.getElementById('hideManagerModal');
        if (hideModal && hideModal.style.display === 'flex') {
            const closeBtn = document.getElementById('closeHideModalBtn');
            if (closeBtn) closeBtn.click(); else hideModal.style.display = 'none';
            return true;
        }
        const playerModal = document.getElementById('playerModalDialog') || document.getElementById('playerSelectionModal');
        if (playerModal && playerModal.style.display === 'flex') {
            closePlayerModal();
            return true;
        }
        const p3 = document.getElementById('playerWeb3Container');
        if (p3 && p3.style.display === 'block') {
            const p3Close = document.getElementById('player3CloseBtn');
            if (p3Close) p3Close.click(); else p3.style.display = 'none';
            return true;
        }
        const vp = document.getElementById('videoPlayer');
        if (vp && vp.style.display === 'block') {
            const closeBtn = document.getElementById('closeButton');
            if (closeBtn) closeBtn.click(); else vp.style.display = 'none';
            return true;
        }
        const matAudio = document.getElementById('audioMaterialPlayer');
        if (matAudio && matAudio.classList.contains('active')) {
            const closeBtn = document.getElementById('matCloseBtn');
            if (closeBtn) closeBtn.click(); else matAudio.classList.remove('active');
            return true;
        }
        const extModal = document.getElementById('extensionsModal');
        if (extModal && extModal.style.display === 'block') {
            const closeBtn = document.getElementById('closeExtensionsBtn');
            if (closeBtn) closeBtn.click(); else extModal.style.display = 'none';
            return true;
        }
        const srvModal = document.getElementById('serverModal');
        if (srvModal && srvModal.style.display === 'flex') {
            const closeBtn = document.getElementById('closeServerModal');
            if (closeBtn) closeBtn.click(); else srvModal.style.display = 'none';
            return true;
        }

        // Step 1: If in details-view (Level 3 - inside a series or movie): return to gallery-view (Level 2)
        const detailsView = document.getElementById('details-view');
        if (detailsView && detailsView.style.display !== 'none' && window.getComputedStyle(detailsView).display !== 'none') {
            const backBtn = document.getElementById('btn-back');
            if (backBtn && typeof backBtn.onclick === 'function') {
                backBtn.onclick();
            } else {
                returnToGalleryFromDetails();
            }
            return true;
        }

        // Step 2: If in gallery-view (Level 2 - browsing all series or movies): return to home-view (Level 1)
        const galleryView = document.getElementById('gallery-view');
        if (galleryView && galleryView.style.display !== 'none' && window.getComputedStyle(galleryView).display !== 'none') {
            returnToHome();
            return true;
        }

        // Step 2b: If in local-storage-view (Almacenamiento Interno explorer)
        const localView = document.getElementById('local-storage-view');
        if (localView && localView.style.display !== 'none' && window.getComputedStyle(localView).display !== 'none') {
            if (window.LocalStorageManager && window.LocalStorageManager.handleBack()) {
                return true;
            }
            returnToHome();
            return true;
        }

        // Step 3: Already at home-view (Level 1) -> return false to let Android handle app exit
        return false;
    } catch (e) {
        console.error("Error in handleTvBack:", e);
        try {
            const dv = document.getElementById('details-view');
            if (dv && window.getComputedStyle(dv).display !== 'none') {
                returnToGalleryFromDetails();
                return true;
            }
            const gv = document.getElementById('gallery-view');
            if (gv && window.getComputedStyle(gv).display !== 'none') {
                returnToHome();
                return true;
            }
            const lv = document.getElementById('local-storage-view');
            if (lv && window.getComputedStyle(lv).display !== 'none') {
                returnToHome();
                return true;
            }
        } catch(err) {}
        return false;
    }
};

window.onAppResume = async function() {
    if (typeof syncSleepTimerFromNative === 'function') syncSleepTimerFromNative();
    await loadPlayerProgress();
    if (currentOpenCollection) {
        await displayVideosForImage(currentOpenCollection);
    }
};

function refreshHomePage() {
    loadLatestPlays();
    createCategoryGrid();
    loadImagesForCarrusel();
    if (window.LocalStorageManager) {
        window.LocalStorageManager.init();
    }
}

function updateActiveViewLink(activeId) {
    document.querySelectorAll('.view-link').forEach(link => link.classList.remove('active'));
    const activeLink = document.getElementById(activeId);
    if (activeLink) activeLink.classList.add('active');
}

// Initialize application on load
window.onload = async () => {
    initAppModeSelector();
    initSpatialNavigation();
    ExtensionsManager.init();

    const dt = new Date();
    document.getElementById('fechaHora').textContent = `${dt.toLocaleDateString()} • ${dt.toLocaleTimeString([], {hour: '2-digit', minute:'2-digit'})}`;
    
    const closeServerBtn = document.getElementById('closeServerModal');
    if (closeServerBtn) {
        closeServerBtn.onclick = () => {
            const modal = document.getElementById('serverModal');
            if (modal) modal.style.display = 'none';
        };
    }

    const saveServerBtn = document.getElementById('server-save-btn') || document.getElementById('saveServerConfig');
    if (saveServerBtn) {
        saveServerBtn.onclick = () => {
            const ipInput = document.getElementById('serverIpInput');
            const portInput = document.getElementById('serverPortInput');
            const newIp = ipInput ? ipInput.value.trim() : '';
            const newPort = portInput ? portInput.value.trim() : '';
            if (newIp && newPort) {
                updateServerConfig(newIp, newPort);
                if (window.AndroidBridge && window.AndroidBridge.saveServerCredentials) {
                    const u = localStorage.getItem('wdmedia_server_user') || '';
                    let p = localStorage.getItem('wdmedia_server_pass') || '';
                    if (window.AndroidBridge.getDecryptedServerPass) {
                        try { p = window.AndroidBridge.getDecryptedServerPass() || p; } catch(e){}
                    }
                    window.AndroidBridge.saveServerCredentials(newIp, newPort, u, p);
                }
                const modal = document.getElementById('serverModal');
                if (modal) modal.style.display = 'none';
                showNotification("Configuración guardada");
                refreshHomePage();
            }
        };
    }

    const populateSettingsInputs = () => {
        const urlInput = document.getElementById('mainServerUrlInput');
        const portInput = document.getElementById('mainServerPortInput');
        const userInput = document.getElementById('mainServerUserInput');
        const passInput = document.getElementById('mainServerPassInput');
        if (urlInput) urlInput.value = serverHost;
        if (portInput) portInput.value = serverPort;
        if (userInput) userInput.value = localStorage.getItem('wdmedia_server_user') || '';
        if (passInput) {
            let savedPass = localStorage.getItem('wdmedia_server_pass') || '';
            if (window.AndroidBridge && window.AndroidBridge.getDecryptedServerPass) {
                try { savedPass = window.AndroidBridge.getDecryptedServerPass(); } catch(e){}
            }
            passInput.value = savedPass;
        }

        const iptvUrlInput = document.getElementById('iptvServerUrlInput');
        const iptvUserInput = document.getElementById('iptvServerUserInput');
        const iptvPassInput = document.getElementById('iptvServerPassInput');
        if (iptvUrlInput) iptvUrlInput.value = localStorage.getItem('iptv_server_url') || '';
        if (iptvUserInput) iptvUserInput.value = localStorage.getItem('iptv_server_user') || '';
        if (iptvPassInput) {
            let savedIptvPass = localStorage.getItem('iptv_server_pass') || '';
            if (window.AndroidBridge && window.AndroidBridge.getDecryptedIptvPass) {
                try { savedIptvPass = window.AndroidBridge.getDecryptedIptvPass() || savedIptvPass; } catch(e){}
            }
            iptvPassInput.value = savedIptvPass;
        }

        const hqUrlInput = document.getElementById('hqServerUrlInput');
        const hqUserInput = document.getElementById('hqServerUserInput');
        const hqPassInput = document.getElementById('hqServerPassInput');
        if (hqUrlInput) hqUrlInput.value = localStorage.getItem('wdmedia_hq_url') || 'http://192.168.1.116:55055';
        if (hqUserInput) hqUserInput.value = localStorage.getItem('wdmedia_hq_user') || '';
        if (hqPassInput) {
            let savedHqPass = localStorage.getItem('wdmedia_hq_pass') || '';
            if (window.AndroidBridge && window.AndroidBridge.getDecryptedHqServerPass) {
                try { savedHqPass = window.AndroidBridge.getDecryptedHqServerPass() || savedHqPass; } catch(e){}
            }
            hqPassInput.value = savedHqPass;
        }

        const sshServerInput = document.getElementById('sshServerInput');
        const sshPortInput = document.getElementById('sshPortInput');
        const sshUserInput = document.getElementById('sshUserInput');
        const sshPassInput = document.getElementById('sshPassInput');
        const sshKeyPathInput = document.getElementById('sshKeyPathInput');
        const sshCommandInput = document.getElementById('sshCommandInput');
        const sshTerminalCheckbox = document.getElementById('sshTerminalCheckbox');
        if (sshServerInput) sshServerInput.value = localStorage.getItem('ssh_server') || '';
        if (sshPortInput) sshPortInput.value = localStorage.getItem('ssh_port') || '22';
        if (sshUserInput) sshUserInput.value = localStorage.getItem('ssh_user') || '';
        if (sshPassInput) {
            let savedSshPass = localStorage.getItem('ssh_pass') || '';
            if (window.AndroidBridge && window.AndroidBridge.getDecryptedSshPass) {
                try { savedSshPass = window.AndroidBridge.getDecryptedSshPass(); } catch(e){}
            }
            sshPassInput.value = savedSshPass;
        }
        if (sshKeyPathInput) sshKeyPathInput.value = localStorage.getItem('ssh_key_path') || '';
        if (sshCommandInput) sshCommandInput.value = localStorage.getItem('ssh_command') || '';
        if (sshTerminalCheckbox) sshTerminalCheckbox.checked = localStorage.getItem('ssh_terminal_enabled') === 'true';
    };

    const openSettingsModal = () => {
        const modal = document.getElementById('extensionsModal');
        if (modal) {
            wdDiag.setContext('Settings', 'open_settings', 'idle');
            populateSettingsInputs();
            syncLogsUiState();
            if (typeof syncSleepTimerFromNative === 'function') syncSleepTimerFromNative();
            modal.style.display = 'block';
            ExtensionsManager.render();
        }
    };
    window.openExtensionsFromAnywhere = openSettingsModal;

    // --- Gestión de Parámetros (Exportar / Importar JSON con preservación de tipos) ---
    const CUSTOM_PARAMS_META_KEY = 'wdmedia_custom_params_meta';
    const PARAM_SCHEMA = {
        wdmedia_server_ip: { type: 'string' },
        wdmedia_server_port: { type: 'string' },
        wdmedia_server_user: { type: 'string' },
        wdmedia_server_pass: { type: 'string' },
        iptv_server_url: { type: 'string' },
        iptv_server_user: { type: 'string' },
        iptv_server_pass: { type: 'string' },
        wdmedia_hq_url: { type: 'string' },
        wdmedia_hq_user: { type: 'string' },
        wdmedia_hq_pass: { type: 'string' },
        wdmedia_app_version: { type: 'string', enum: ['tv', 'mobile', 'firetv'] },
        selected_player: { type: 'string', enum: ['interno', 'mpv', 'nova', 'vlc', 'generic'] },
        ssh_server: { type: 'string' },
        ssh_port: { type: 'number', min: 1, max: 65535, integer: true },
        ssh_user: { type: 'string' },
        ssh_pass: { type: 'string' },
        ssh_key_path: { type: 'string' },
        ssh_command: { type: 'string' },
        ssh_terminal_enabled: { type: 'boolean' },
        wdmedia_ext_url: { type: 'string' },
        wdmedia_ext_user: { type: 'string' },
        wdmedia_ext_pass: { type: 'string' },
        wdmedia_cast_device: { type: 'objectOrNull' },
        'iptv.cfg': { type: 'objectOrNull' },
        'iptv.lastsrc': { type: 'objectOrNull' },
        wdmedia_logs_enabled: { type: 'boolean' }
    };

    const showParamsStatus = (msg, kind = 'info') => {
        const el = document.getElementById('paramsJsonStatus');
        if (!el) return;
        el.textContent = msg;
        el.className = `settings-status-banner ${kind}`;
        el.style.display = 'block';
    };

    const readJsonOrNullFromStorage = (key) => {
        const raw = localStorage.getItem(key);
        if (raw === null || raw === '') return null;
        try {
            const parsed = JSON.parse(raw);
            return (parsed && typeof parsed === 'object' && !Array.isArray(parsed)) ? parsed : null;
        } catch (e) {
            return null;
        }
    };

    const collectExportableParameters = () => {
        let decServerPass = localStorage.getItem('wdmedia_server_pass') || '';
        if (window.AndroidBridge && window.AndroidBridge.getDecryptedServerPass) {
            try { decServerPass = window.AndroidBridge.getDecryptedServerPass() || decServerPass; } catch (e) {}
        }
        let decSshPass = localStorage.getItem('ssh_pass') || '';
        if (window.AndroidBridge && window.AndroidBridge.getDecryptedSshPass) {
            try { decSshPass = window.AndroidBridge.getDecryptedSshPass() || decSshPass; } catch (e) {}
        }
        let decIptvPass = localStorage.getItem('iptv_server_pass') || '';
        if (window.AndroidBridge && window.AndroidBridge.getDecryptedIptvPass) {
            try { decIptvPass = window.AndroidBridge.getDecryptedIptvPass() || decIptvPass; } catch (e) {}
        }
        let decHqPass = localStorage.getItem('wdmedia_hq_pass') || '';
        if (window.AndroidBridge && window.AndroidBridge.getDecryptedHqServerPass) {
            try { decHqPass = window.AndroidBridge.getDecryptedHqServerPass() || decHqPass; } catch (e) {}
        }
        const rawSshPort = localStorage.getItem('ssh_port');
        const parsedSshPort = rawSshPort !== null && rawSshPort.trim() !== '' && !isNaN(Number(rawSshPort))
            ? parseInt(rawSshPort, 10)
            : 22;

        const logsEnabled = (window.AndroidBridge && window.AndroidBridge.isLogsEnabled)
            ? !!window.AndroidBridge.isLogsEnabled()
            : (localStorage.getItem('wdmedia_logs_enabled') === 'true');

        const params = {
            wdmedia_server_ip: String(localStorage.getItem('wdmedia_server_ip') || serverHost || '192.168.1.116'),
            wdmedia_server_port: String(localStorage.getItem('wdmedia_server_port') || serverPort || '200'),
            wdmedia_server_user: String(localStorage.getItem('wdmedia_server_user') || ''),
            wdmedia_server_pass: String(decServerPass),
            iptv_server_url: String(localStorage.getItem('iptv_server_url') || ''),
            iptv_server_user: String(localStorage.getItem('iptv_server_user') || ''),
            iptv_server_pass: String(decIptvPass),
            wdmedia_hq_url: String(localStorage.getItem('wdmedia_hq_url') || 'http://192.168.1.116:55055'),
            wdmedia_hq_user: String(localStorage.getItem('wdmedia_hq_user') || ''),
            wdmedia_hq_pass: String(decHqPass),
            wdmedia_app_version: String(localStorage.getItem('wdmedia_app_version') || 'tv'),
            selected_player: String(localStorage.getItem('selected_player') || 'interno'),
            ssh_server: String(localStorage.getItem('ssh_server') || ''),
            ssh_port: parsedSshPort,
            ssh_user: String(localStorage.getItem('ssh_user') || ''),
            ssh_pass: String(decSshPass),
            ssh_key_path: String(localStorage.getItem('ssh_key_path') || ''),
            ssh_command: String(localStorage.getItem('ssh_command') || ''),
            ssh_terminal_enabled: localStorage.getItem('ssh_terminal_enabled') === 'true',
            wdmedia_ext_url: String(localStorage.getItem('wdmedia_ext_url') || './'),
            wdmedia_ext_user: String(localStorage.getItem('wdmedia_ext_user') || ''),
            wdmedia_ext_pass: String(localStorage.getItem('wdmedia_ext_pass') || ''),
            'iptv.cfg': readJsonOrNullFromStorage('iptv.cfg'),
            'iptv.lastsrc': readJsonOrNullFromStorage('iptv.lastsrc'),
            wdmedia_logs_enabled: logsEnabled
        };

        // Incluir parámetros personalizados previamente importados respetando sus tipos exactos
        try {
            const customMetaRaw = localStorage.getItem(CUSTOM_PARAMS_META_KEY);
            if (customMetaRaw) {
                const customMeta = JSON.parse(customMetaRaw);
                if (customMeta && typeof customMeta === 'object' && !Array.isArray(customMeta)) {
                    Object.keys(customMeta).forEach((k) => {
                        if (!Object.prototype.hasOwnProperty.call(PARAM_SCHEMA, k)) {
                            params[k] = customMeta[k];
                        }
                    });
                }
            }
        } catch (e) {}

        return {
            app: 'wdmedia',
            version: 1,
            exportedAt: new Date().toISOString(),
            parameters: params
        };
    };

    const validateAndExtractImportParams = (rawText) => {
        if (!rawText || !rawText.trim()) {
            return { ok: false, error: 'El área de texto está vacía. Pega un JSON válido antes de importar.' };
        }
        let parsed;
        try {
            parsed = JSON.parse(rawText);
        } catch (e) {
            return { ok: false, error: `JSON inválido: error de sintaxis (${e.message}). No se modificó ningún parámetro.` };
        }
        if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) {
            return { ok: false, error: 'Estructura incompatible: la raíz del JSON debe ser un objeto.' };
        }
        if (Object.prototype.hasOwnProperty.call(parsed, 'app') && parsed.app !== 'wdmedia') {
            return { ok: false, error: `Estructura incompatible: campo "app" inesperado ("${parsed.app}"). Se esperaba "wdmedia".` };
        }
        if (Object.prototype.hasOwnProperty.call(parsed, 'version')) {
            if (typeof parsed.version !== 'number' || !Number.isFinite(parsed.version) || parsed.version < 1) {
                return { ok: false, error: 'Estructura incompatible: "version" debe ser un número mayor o igual a 1.' };
            }
        }
        if (!parsed.parameters || typeof parsed.parameters !== 'object' || Array.isArray(parsed.parameters)) {
            return { ok: false, error: 'Estructura incompatible: falta el objeto "parameters" con los parámetros de configuración.' };
        }
        const entries = Object.entries(parsed.parameters);
        if (entries.length === 0) {
            return { ok: false, error: 'Estructura incompatible: el objeto "parameters" está vacío.' };
        }

        // Validación estricta de tipos antes de modificar ningún valor
        for (const [key, val] of entries) {
            const rule = PARAM_SCHEMA[key];
            if (!rule) {
                const t = typeof val;
                const validGeneric = val === null || t === 'string' || t === 'boolean' || (t === 'number' && Number.isFinite(val)) || t === 'object';
                if (!validGeneric) {
                    return { ok: false, error: `Tipo de dato no válido en el parámetro "${key}".` };
                }
                continue;
            }
            if (rule.type === 'string') {
                if (typeof val !== 'string') {
                    return { ok: false, error: `Tipo incompatible en "${key}": se esperaba texto (string) y se recibió ${Array.isArray(val) ? 'array' : typeof val}.` };
                }
                if (key === 'selected_player' && val === 'chromecast') {
                    parsed.parameters[key] = 'interno';
                } else if (rule.enum && !rule.enum.includes(val)) {
                    return { ok: false, error: `Valor no permitido en "${key}": "${val}". Opciones válidas: ${rule.enum.join(', ')}.` };
                }
            } else if (rule.type === 'number') {
                if (typeof val !== 'number' || !Number.isFinite(val)) {
                    return { ok: false, error: `Tipo incompatible en "${key}": se esperaba número (number) y se recibió ${typeof val}.` };
                }
                if (rule.integer && !Number.isInteger(val)) {
                    return { ok: false, error: `Valor incompatible en "${key}": debe ser un número entero.` };
                }
                if (typeof rule.min === 'number' && val < rule.min) {
                    return { ok: false, error: `Valor fuera de rango en "${key}": mínimo ${rule.min}.` };
                }
                if (typeof rule.max === 'number' && val > rule.max) {
                    return { ok: false, error: `Valor fuera de rango en "${key}": máximo ${rule.max}.` };
                }
            } else if (rule.type === 'boolean') {
                if (typeof val !== 'boolean') {
                    return { ok: false, error: `Tipo incompatible en "${key}": se esperaba booleano (true/false) y se recibió ${typeof val}.` };
                }
            } else if (rule.type === 'objectOrNull') {
                if (val !== null && (typeof val !== 'object' || Array.isArray(val))) {
                    return { ok: false, error: `Tipo incompatible en "${key}": se esperaba objeto JSON o null.` };
                }
            }
        }

        return { ok: true, parameters: parsed.parameters };
    };

    const applyImportedParameters = (params) => {
        const customMeta = {};
        const hasKey = (k) => Object.prototype.hasOwnProperty.call(params, k);

        // Aplicar genéricos primero y registrar metadatos de tipo para personalizados
        Object.entries(params).forEach(([k, v]) => {
            if (!Object.prototype.hasOwnProperty.call(PARAM_SCHEMA, k)) {
                customMeta[k] = v;
                if (v === null) {
                    localStorage.removeItem(k);
                } else if (typeof v === 'object') {
                    localStorage.setItem(k, JSON.stringify(v));
                } else {
                    localStorage.setItem(k, String(v));
                }
            }
        });
        if (Object.keys(customMeta).length > 0) {
            localStorage.setItem(CUSTOM_PARAMS_META_KEY, JSON.stringify(customMeta));
        } else {
            localStorage.removeItem(CUSTOM_PARAMS_META_KEY);
        }

        // Servidor principal wdmedia
        const nextIp = hasKey('wdmedia_server_ip') ? params.wdmedia_server_ip.trim() : serverHost;
        const nextPort = hasKey('wdmedia_server_port') ? params.wdmedia_server_port.trim() : serverPort;
        if (hasKey('wdmedia_server_ip') || hasKey('wdmedia_server_port')) {
            updateServerConfig(nextIp || serverHost, nextPort || serverPort);
        }
        if (hasKey('wdmedia_server_user')) localStorage.setItem('wdmedia_server_user', params.wdmedia_server_user);
        if (hasKey('wdmedia_server_pass')) localStorage.setItem('wdmedia_server_pass', params.wdmedia_server_pass);
        if (window.AndroidBridge && window.AndroidBridge.saveServerCredentials) {
            window.AndroidBridge.saveServerCredentials(
                localStorage.getItem('wdmedia_server_ip') || serverHost,
                localStorage.getItem('wdmedia_server_port') || serverPort,
                localStorage.getItem('wdmedia_server_user') || '',
                hasKey('wdmedia_server_pass') ? params.wdmedia_server_pass : (localStorage.getItem('wdmedia_server_pass') || '')
            );
        }

        // IPTV
        if (hasKey('iptv_server_url')) localStorage.setItem('iptv_server_url', params.iptv_server_url);
        if (hasKey('iptv_server_user')) localStorage.setItem('iptv_server_user', params.iptv_server_user);
        if (hasKey('iptv_server_pass')) localStorage.setItem('iptv_server_pass', params.iptv_server_pass);
        if (hasKey('iptv_server_url') || hasKey('iptv_server_user') || hasKey('iptv_server_pass')) {
            if (window.AndroidBridge && window.AndroidBridge.saveIptvCredentials) {
                window.AndroidBridge.saveIptvCredentials(
                    localStorage.getItem('iptv_server_url') || '',
                    localStorage.getItem('iptv_server_user') || '',
                    hasKey('iptv_server_pass') ? params.iptv_server_pass : (localStorage.getItem('iptv_server_pass') || '')
                );
            }
        }
        if (hasKey('iptv.cfg')) {
            if (params['iptv.cfg'] === null) localStorage.removeItem('iptv.cfg');
            else localStorage.setItem('iptv.cfg', JSON.stringify(params['iptv.cfg']));
        }
        if (hasKey('iptv.lastsrc')) {
            if (params['iptv.lastsrc'] === null) localStorage.removeItem('iptv.lastsrc');
            else localStorage.setItem('iptv.lastsrc', JSON.stringify(params['iptv.lastsrc']));
        }

        // Películas Alta Calidad (WebDAV)
        if (hasKey('wdmedia_hq_url')) localStorage.setItem('wdmedia_hq_url', params.wdmedia_hq_url || 'http://192.168.1.116:55055');
        if (hasKey('wdmedia_hq_user')) localStorage.setItem('wdmedia_hq_user', params.wdmedia_hq_user);
        if (hasKey('wdmedia_hq_pass')) localStorage.setItem('wdmedia_hq_pass', params.wdmedia_hq_pass);
        if (hasKey('wdmedia_hq_url') || hasKey('wdmedia_hq_user') || hasKey('wdmedia_hq_pass')) {
            if (window.AndroidBridge && window.AndroidBridge.saveHqServerCredentials) {
                window.AndroidBridge.saveHqServerCredentials(
                    localStorage.getItem('wdmedia_hq_url') || 'http://192.168.1.116:55055',
                    localStorage.getItem('wdmedia_hq_user') || '',
                    hasKey('wdmedia_hq_pass') ? params.wdmedia_hq_pass : (localStorage.getItem('wdmedia_hq_pass') || '')
                );
            }
        }

        // Modo de app y reproductor
        if (hasKey('wdmedia_app_version')) {
            applyAppMode(params.wdmedia_app_version);
        }
        if (hasKey('selected_player')) {
            localStorage.setItem('selected_player', params.selected_player);
            if (window.AndroidBridge && window.AndroidBridge.saveSelectedPlayer) {
                window.AndroidBridge.saveSelectedPlayer(params.selected_player);
            }
            if (typeof initPlayerSelector === 'function') initPlayerSelector();
        }

        // SSH
        if (hasKey('ssh_server')) localStorage.setItem('ssh_server', params.ssh_server);
        if (hasKey('ssh_port')) localStorage.setItem('ssh_port', String(params.ssh_port));
        if (hasKey('ssh_user')) localStorage.setItem('ssh_user', params.ssh_user);
        if (hasKey('ssh_pass')) localStorage.setItem('ssh_pass', params.ssh_pass);
        if (hasKey('ssh_key_path')) localStorage.setItem('ssh_key_path', params.ssh_key_path);
        if (hasKey('ssh_command')) localStorage.setItem('ssh_command', params.ssh_command);
        if (hasKey('ssh_terminal_enabled')) localStorage.setItem('ssh_terminal_enabled', String(params.ssh_terminal_enabled));
        if (hasKey('ssh_server') || hasKey('ssh_port') || hasKey('ssh_user') || hasKey('ssh_pass') || hasKey('ssh_key_path') || hasKey('ssh_command') || hasKey('ssh_terminal_enabled')) {
            if (window.AndroidBridge && window.AndroidBridge.saveSshConfig) {
                window.AndroidBridge.saveSshConfig(
                    localStorage.getItem('ssh_server') || '',
                    localStorage.getItem('ssh_port') || '22',
                    localStorage.getItem('ssh_user') || '',
                    hasKey('ssh_pass') ? params.ssh_pass : (localStorage.getItem('ssh_pass') || ''),
                    localStorage.getItem('ssh_key_path') || '',
                    '',
                    localStorage.getItem('ssh_terminal_enabled') === 'true',
                    localStorage.getItem('ssh_command') || ''
                );
            }
        }

        // Extensiones WebDAV y Cast
        if (hasKey('wdmedia_ext_url')) {
            localStorage.setItem('wdmedia_ext_url', params.wdmedia_ext_url);
            ExtensionsManager.serverUrl = params.wdmedia_ext_url;
        }
        if (hasKey('wdmedia_ext_user')) {
            localStorage.setItem('wdmedia_ext_user', params.wdmedia_ext_user);
            ExtensionsManager.user = params.wdmedia_ext_user;
        }
        if (hasKey('wdmedia_ext_pass')) {
            localStorage.setItem('wdmedia_ext_pass', params.wdmedia_ext_pass);
            ExtensionsManager.pass = params.wdmedia_ext_pass;
        }
        // Legacy wdmedia_cast_device ignored cleanly if present in older backups
        try { localStorage.removeItem('wdmedia_cast_device'); } catch (e) {}

        // Logs de diagnóstico
        if (hasKey('wdmedia_logs_enabled')) {
            localStorage.setItem('wdmedia_logs_enabled', String(params.wdmedia_logs_enabled));
            if (window.AndroidBridge && window.AndroidBridge.setLogsEnabled) {
                window.AndroidBridge.setLogsEnabled(params.wdmedia_logs_enabled);
            }
            wdDiag.invalidateCache();
        }

        populateSettingsInputs();
        syncLogsUiState();
        ExtensionsManager.init();
        refreshHomePage();
    };

    const exportParamsJsonBtn = document.getElementById('exportParamsJsonBtn');
    const showImportParamsBtn = document.getElementById('showImportParamsBtn');
    const saveParamsJsonFileBtn = document.getElementById('saveParamsJsonFileBtn');
    const paramsJsonBox = document.getElementById('paramsJsonBox');
    const paramsJsonTextarea = document.getElementById('paramsJsonTextarea');
    const confirmImportParamsBtn = document.getElementById('confirmImportParamsBtn');
    const closeParamsJsonBoxBtn = document.getElementById('closeParamsJsonBoxBtn');

    if (exportParamsJsonBtn) {
        exportParamsJsonBtn.onclick = async () => {
            try {
                const payload = collectExportableParameters();
                const jsonText = JSON.stringify(payload, null, 2);
                if (paramsJsonTextarea) paramsJsonTextarea.value = jsonText;
                if (paramsJsonBox) paramsJsonBox.style.display = 'block';
                if (saveParamsJsonFileBtn) saveParamsJsonFileBtn.style.display = 'inline-flex';

                let copied = false;
                if (window.AndroidBridge && window.AndroidBridge.copyTextToClipboard) {
                    copied = window.AndroidBridge.copyTextToClipboard('wdMedia Parámetros JSON', jsonText);
                }
                if (!copied && navigator.clipboard && navigator.clipboard.writeText) {
                    try {
                        await navigator.clipboard.writeText(jsonText);
                        copied = true;
                    } catch (e) {}
                }
                const count = Object.keys(payload.parameters).length;
                if (copied) {
                    showParamsStatus(`Se exportaron ${count} parámetros en formato JSON y se copiaron automáticamente al portapapeles.`, 'success');
                    showNotification("JSON exportado y copiado al portapapeles");
                } else {
                    showParamsStatus(`Se exportaron ${count} parámetros en el cuadro inferior (puedes copiarlo o guardarlo como archivo .json).`, 'info');
                }
            } catch (e) {
                wdDiag.logError('EXPORT_PARAMS', 'Error exportando parámetros JSON', e);
                showParamsStatus(`Error al exportar parámetros: ${e.message}`, 'error');
            }
        };
    }

    if (saveParamsJsonFileBtn) {
        saveParamsJsonFileBtn.onclick = () => {
            const payload = collectExportableParameters();
            const jsonText = JSON.stringify(payload, null, 2);
            if (window.AndroidBridge && window.AndroidBridge.exportJsonToFile) {
                window.AndroidBridge.exportJsonToFile('wdmedia_parametros.json', jsonText);
            } else {
                const blob = new Blob([jsonText], { type: 'application/json' });
                const url = URL.createObjectURL(blob);
                const a = document.createElement('a');
                a.href = url;
                a.download = 'wdmedia_parametros.json';
                a.click();
                URL.revokeObjectURL(url);
            }
        };
    }

    if (showImportParamsBtn) {
        showImportParamsBtn.onclick = () => {
            if (paramsJsonBox) paramsJsonBox.style.display = 'block';
            if (paramsJsonTextarea) {
                paramsJsonTextarea.value = '';
                paramsJsonTextarea.focus();
            }
            showParamsStatus('Pega el contenido JSON en el área de texto y pulsa "Importar".', 'info');
        };
    }

    if (closeParamsJsonBoxBtn) {
        closeParamsJsonBoxBtn.onclick = () => {
            if (paramsJsonBox) paramsJsonBox.style.display = 'none';
        };
    }

    if (confirmImportParamsBtn) {
        confirmImportParamsBtn.onclick = () => {
            const rawText = paramsJsonTextarea ? paramsJsonTextarea.value : '';
            const check = validateAndExtractImportParams(rawText);
            if (!check.ok) {
                wdDiag.logWarn('IMPORT_PARAMS', `Validación fallida: ${check.error}`);
                showParamsStatus(check.error, 'error');
                showNotification("JSON inválido o incompatible");
                return;
            }
            try {
                applyImportedParameters(check.parameters);
                const totalImported = Object.keys(check.parameters).length;
                showParamsStatus(`Importación completada correctamente: se cargaron ${totalImported} parámetros respetando nombres, valores y tipos.`, 'success');
                showNotification("Parámetros importados correctamente");
            } catch (e) {
                wdDiag.logError('IMPORT_PARAMS', 'Error aplicando parámetros importados', e);
                showParamsStatus(`Error aplicando parámetros importados: ${e.message}`, 'error');
            }
        };
    }

    // --- Registro de Logs de Diagnóstico ---
    const enableLogsToggle = document.getElementById('enableLogsToggle');
    const logsStatusSummary = document.getElementById('logsStatusSummary');
    const copyLogsBtn = document.getElementById('copyLogsBtn');
    const clearLogsBtn = document.getElementById('clearLogsBtn');
    const clearLogsConfirmBox = document.getElementById('clearLogsConfirmBox');
    const confirmClearLogsBtn = document.getElementById('confirmClearLogsBtn');
    const cancelClearLogsBtn = document.getElementById('cancelClearLogsBtn');

    const showLogsStatusBanner = (msg, kind = 'info') => {
        const el = document.getElementById('logsActionStatus');
        if (!el) return;
        el.textContent = msg;
        el.className = `settings-status-banner ${kind}`;
        el.style.display = 'block';
    };

    const formatLogBytes = (bytes) => {
        if (!bytes || bytes <= 0) return '0 bytes';
        if (bytes < 1024) return `${bytes} bytes`;
        return `${(bytes / 1024).toFixed(1)} KB`;
    };

    function syncLogsUiState() {
        let status = { enabled: false, hasLogs: false, sizeBytes: 0, lineCount: 0, maxBytes: 524288 };
        if (window.AndroidBridge && window.AndroidBridge.getDiagnosticLogStatus) {
            try {
                status = JSON.parse(window.AndroidBridge.getDiagnosticLogStatus() || '{}');
            } catch (e) {}
        } else {
            status.enabled = localStorage.getItem('wdmedia_logs_enabled') === 'true';
        }
        const enabled = !!status.enabled;
        localStorage.setItem('wdmedia_logs_enabled', String(enabled));
        if (enableLogsToggle) enableLogsToggle.checked = enabled;
        if (logsStatusSummary) {
            const stateTxt = enabled ? 'Habilitado' : 'Deshabilitado';
            logsStatusSummary.textContent = `Estado: ${stateTxt} · ${formatLogBytes(status.sizeBytes)} · ${status.lineCount || 0} líneas (límite ${formatLogBytes(status.maxBytes || 524288)})`;
        }
    }

    syncLogsUiState();

    if (enableLogsToggle) {
        const switchLabel = enableLogsToggle.closest('.diag-switch-label');
        if (switchLabel) {
            switchLabel.addEventListener('keydown', (e) => {
                if (e.key === 'Enter' || e.key === ' ') {
                    e.preventDefault();
                    enableLogsToggle.checked = !enableLogsToggle.checked;
                    enableLogsToggle.dispatchEvent(new Event('change'));
                }
            });
        }
        enableLogsToggle.onchange = () => {
            const nextState = !!enableLogsToggle.checked;
            localStorage.setItem('wdmedia_logs_enabled', String(nextState));
            if (window.AndroidBridge && window.AndroidBridge.setLogsEnabled) {
                window.AndroidBridge.setLogsEnabled(nextState);
            }
            wdDiag.invalidateCache();
            syncLogsUiState();
            if (nextState) {
                showLogsStatusBanner('Logs habilitados: se registran errores, bloqueos, CPU y memoria continuando el historial actual.', 'success');
                showNotification("Logs habilitados");
            } else {
                showLogsStatusBanner('Logs deshabilitados: no se escribirán registros hasta que vuelvas a activarlo.', 'info');
                showNotification("Logs deshabilitados");
            }
        };
    }

    if (copyLogsBtn) {
        copyLogsBtn.onclick = () => {
            if (window.AndroidBridge && window.AndroidBridge.copyDiagnosticLogsToClipboard) {
                const res = window.AndroidBridge.copyDiagnosticLogsToClipboard();
                if (res === 'OK') {
                    showLogsStatusBanner('Logs copiados al portapapeles correctamente.', 'success');
                    showNotification("Logs copiados al portapapeles");
                } else if (res === 'EMPTY') {
                    showLogsStatusBanner('No hay logs registrados todavía.', 'info');
                    showNotification("No hay logs para copiar");
                } else {
                    showLogsStatusBanner(`No se pudieron copiar los logs (${res}).`, 'error');
                }
            } else {
                showLogsStatusBanner('Función de logs nativos no disponible fuera de Android.', 'error');
            }
        };
    }

    if (clearLogsBtn) {
        clearLogsBtn.onclick = () => {
            if (clearLogsConfirmBox) {
                clearLogsConfirmBox.style.display = 'block';
                if (confirmClearLogsBtn) confirmClearLogsBtn.focus();
            }
        };
    }

    if (cancelClearLogsBtn) {
        cancelClearLogsBtn.onclick = () => {
            if (clearLogsConfirmBox) clearLogsConfirmBox.style.display = 'none';
        };
    }

    if (confirmClearLogsBtn) {
        confirmClearLogsBtn.onclick = () => {
            if (clearLogsConfirmBox) clearLogsConfirmBox.style.display = 'none';
            if (window.AndroidBridge && window.AndroidBridge.clearDiagnosticLogs) {
                const ok = window.AndroidBridge.clearDiagnosticLogs();
                syncLogsUiState();
                if (ok) {
                    showLogsStatusBanner('Archivo de logs borrado. Registro reiniciado desde cero.', 'success');
                    showNotification("Logs borrados");
                } else {
                    showLogsStatusBanner('Error al intentar borrar el archivo de logs.', 'error');
                }
            }
        };
    }

    const openExtBtn = document.getElementById('openExtensionsBtn');
    if (openExtBtn) {
        openExtBtn.onclick = openSettingsModal;
        openExtBtn.addEventListener('keydown', (e) => {
            if (e.key === 'Enter') openExtBtn.click();
        });
    }

    const galleryOpenExtBtn = document.getElementById('galleryOpenExtensionsBtn');
    if (galleryOpenExtBtn) {
        galleryOpenExtBtn.onclick = openSettingsModal;
    }

    const mainServerSaveBtn = document.getElementById('mainServerSaveBtn');
    if (mainServerSaveBtn) {
        mainServerSaveBtn.onclick = () => {
            const urlInput = document.getElementById('mainServerUrlInput');
            const portInput = document.getElementById('mainServerPortInput');
            const userInput = document.getElementById('mainServerUserInput');
            const passInput = document.getElementById('mainServerPassInput');

            let rawUrl = urlInput ? urlInput.value.trim() : '';
            let host = rawUrl.replace(/^https?:\/\//i, '').replace(/\/.*$/, '').trim();
            if (host.includes(':')) {
                const parts = host.split(':');
                host = parts[0];
                if (portInput && !portInput.value.trim()) {
                    portInput.value = parts[1];
                }
            }
            const port = (portInput && portInput.value.trim()) ? portInput.value.trim() : '200';
            const user = userInput ? userInput.value.trim() : '';
            const pass = passInput ? passInput.value.trim() : '';

            if (host) {
                updateServerConfig(host, port);
                localStorage.setItem('wdmedia_server_user', user);
                localStorage.setItem('wdmedia_server_pass', pass);
                if (window.AndroidBridge && window.AndroidBridge.saveServerCredentials) {
                    window.AndroidBridge.saveServerCredentials(host, port, user, pass);
                }
                const modal = document.getElementById('extensionsModal');
                if (modal) modal.style.display = 'none';
                showNotification("Configuración de servidor guardada y reconectado");
                refreshHomePage();
            } else {
                showNotification("Por favor introduce una URL o IP válida");
            }
        };
    }

    const iptvServerSaveBtn = document.getElementById('iptvServerSaveBtn');
    if (iptvServerSaveBtn) {
        iptvServerSaveBtn.onclick = () => {
            const urlInput = document.getElementById('iptvServerUrlInput');
            const userInput = document.getElementById('iptvServerUserInput');
            const passInput = document.getElementById('iptvServerPassInput');
            const url = urlInput ? urlInput.value.trim() : '';
            const user = userInput ? userInput.value.trim() : '';
            const pass = passInput ? passInput.value : '';

            localStorage.setItem('iptv_server_url', url);
            localStorage.setItem('iptv_server_user', user);
            localStorage.setItem('iptv_server_pass', pass);
            if (window.AndroidBridge && window.AndroidBridge.saveIptvCredentials) {
                window.AndroidBridge.saveIptvCredentials(url, user, pass);
            }

            const modal = document.getElementById('extensionsModal');
            if (modal) modal.style.display = 'none';
            showNotification("Servidor de Canales de IPTV guardado correctamente");
        };
    }

    const hqServerSaveBtn = document.getElementById('hqServerSaveBtn');
    if (hqServerSaveBtn) {
        hqServerSaveBtn.onclick = () => {
            const urlInput = document.getElementById('hqServerUrlInput');
            const userInput = document.getElementById('hqServerUserInput');
            const passInput = document.getElementById('hqServerPassInput');
            const rawUrl = urlInput ? urlInput.value.trim() : '';
            const url = rawUrl || 'http://192.168.1.116:55055';
            const user = userInput ? userInput.value.trim() : '';
            const pass = passInput ? passInput.value : '';

            localStorage.setItem('wdmedia_hq_url', url);
            localStorage.setItem('wdmedia_hq_user', user);
            localStorage.setItem('wdmedia_hq_pass', pass);
            if (window.AndroidBridge && window.AndroidBridge.saveHqServerCredentials) {
                window.AndroidBridge.saveHqServerCredentials(url, user, pass);
            }

            const modal = document.getElementById('extensionsModal');
            if (modal) modal.style.display = 'none';
            showNotification("Servidor Películas Alta Calidad guardado correctamente");
        };
    }

    let tempSshKeyContent = '';
    const sshKeyFileInput = document.getElementById('sshKeyFileInput');
    const sshKeyPickBtn = document.getElementById('sshKeyPickBtn');
    if (sshKeyPickBtn && sshKeyFileInput) {
        sshKeyPickBtn.onclick = () => sshKeyFileInput.click();
        sshKeyFileInput.onchange = (e) => {
            const file = e.target.files[0];
            if (file) {
                const reader = new FileReader();
                reader.onload = (event) => {
                    tempSshKeyContent = event.target.result;
                    const sshKeyPathInput = document.getElementById('sshKeyPathInput');
                    if (sshKeyPathInput) sshKeyPathInput.value = file.name;
                    showNotification(`Archivo id_rsa (${file.name}) seleccionado correctamente`);
                };
                reader.readAsText(file);
            }
        };
    }

    const sshServerSaveBtn = document.getElementById('sshServerSaveBtn');
    if (sshServerSaveBtn) {
        sshServerSaveBtn.onclick = () => {
            const serverInput = document.getElementById('sshServerInput');
            const portInput = document.getElementById('sshPortInput');
            const userInput = document.getElementById('sshUserInput');
            const passInput = document.getElementById('sshPassInput');
            const keyPathInput = document.getElementById('sshKeyPathInput');
            const commandInput = document.getElementById('sshCommandInput');
            const terminalCheckbox = document.getElementById('sshTerminalCheckbox');

            const server = serverInput ? serverInput.value.trim() : '';
            const port = portInput ? portInput.value.trim() : '22';
            const user = userInput ? userInput.value.trim() : '';
            const pass = passInput ? passInput.value.trim() : '';
            const keyPath = keyPathInput ? keyPathInput.value.trim() : '';
            const command = commandInput ? commandInput.value.trim() : '';
            const terminalEnabled = terminalCheckbox ? terminalCheckbox.checked : false;

            localStorage.setItem('ssh_server', server);
            localStorage.setItem('ssh_port', port);
            localStorage.setItem('ssh_user', user);
            localStorage.setItem('ssh_pass', pass);
            localStorage.setItem('ssh_key_path', keyPath);
            localStorage.setItem('ssh_command', command);
            localStorage.setItem('ssh_terminal_enabled', terminalEnabled);

            if (window.AndroidBridge && window.AndroidBridge.saveSshConfig) {
                window.AndroidBridge.saveSshConfig(server, port, user, pass, keyPath, tempSshKeyContent, terminalEnabled, command);
            }
            const modal = document.getElementById('extensionsModal');
            if (modal) modal.style.display = 'none';
            showNotification("Configuración SSH guardada correctamente");
        };
    }

    const sshTerminalConsole = document.getElementById('sshTerminalConsole');
    const sshTerminalOutput = document.getElementById('sshTerminalOutput');
    const closeSshTerminalBtn = document.getElementById('closeSshTerminalBtn');

    if (closeSshTerminalBtn && sshTerminalConsole) {
        closeSshTerminalBtn.onclick = () => {
            sshTerminalConsole.style.display = 'none';
        };
    }

    window.onSshOutput = (text) => {
        if (sshTerminalOutput) {
            sshTerminalOutput.textContent += text + '\n';
            sshTerminalOutput.scrollTop = sshTerminalOutput.scrollHeight;
        }
    };

    window.onSshFinished = (success, msg) => {
        if (sshTerminalOutput) {
            sshTerminalOutput.textContent += success ? '\n[Comando ejecutado con éxito]\n' : `\n[Error: ${msg}]\n`;
            sshTerminalOutput.scrollTop = sshTerminalOutput.scrollHeight;
        }
    };

    const sshPowerBtn = document.getElementById('sshPowerBtn');
    if (sshPowerBtn) {
        sshPowerBtn.onclick = () => {
            const isTerminalEnabled = localStorage.getItem('ssh_terminal_enabled') === 'true';
            if (isTerminalEnabled && sshTerminalConsole && sshTerminalOutput) {
                sshTerminalOutput.textContent = 'Conectando al servidor SSH y ejecutando comando...\n';
                sshTerminalConsole.style.display = 'block';
            }
            if (window.AndroidBridge && window.AndroidBridge.executeSshCommand) {
                showNotification("Conectando por SSH y ejecutando comando...");
                window.AndroidBridge.executeSshCommand();
            } else {
                showNotification("Bridge SSH no disponible");
            }
        };
        sshPowerBtn.addEventListener('keydown', (e) => {
            if (e.key === 'Enter') sshPowerBtn.click();
        });
    }

    const closeExtBtn = document.getElementById('closeExtensionsBtn');
    if (closeExtBtn) {
        closeExtBtn.onclick = () => {
            const modal = document.getElementById('extensionsModal');
            if (modal) modal.style.display = 'none';
            wdDiag.setContext('Home', 'close_settings', 'idle');
        };
    }

    const mountBtn = document.getElementById('mountDisksBtn');
    if (mountBtn) {
        mountBtn.onclick = () => {
            window.location.href = disksMountURL;
        };
        mountBtn.addEventListener('keydown', (e) => {
            if (e.key === 'Enter') mountBtn.click();
        });
    }

    initPlayerSelector();

    // Hide / Unhide Manager listeners
    const hideBtn = document.getElementById('hideManagerBtn');
    if (hideBtn) {
        hideBtn.onclick = openHideModal;
        hideBtn.addEventListener('keydown', (e) => {
            if (e.key === 'Enter') {
                e.preventDefault();
                openHideModal(e);
            }
        });
    }

    const closeHideBtn = document.getElementById('closeHideModalBtn');
    if (closeHideBtn) closeHideBtn.onclick = closeHideModal;

    const hideModal = document.getElementById('hideManagerModal');
    if (hideModal) {
        hideModal.onclick = (e) => {
            if (e.target === hideModal) closeHideModal();
        };
    }

    const startHideBtn = document.getElementById('startHideModeBtn');
    if (startHideBtn) startHideBtn.onclick = startHideMode;

    const startUnhideBtn = document.getElementById('startUnhideModeBtn');
    if (startUnhideBtn) startUnhideBtn.onclick = startUnhideMode;

    const toggleSelectAllBtn = document.getElementById('toggleSelectAllHideBtn');
    if (toggleSelectAllBtn) toggleSelectAllBtn.onclick = toggleSelectAllHide;

    const execHideBtn = document.getElementById('executeHideActionBtn');
    if (execHideBtn) execHideBtn.onclick = executeHideAction;

    const exitHideBtn = document.getElementById('exitHideModeBtn');
    if (exitHideBtn) exitHideBtn.onclick = exitHideMode;

    initSleepTimerUi();

    // Auto-focus first element after slight delay to ensure rendering
    setTimeout(() => {
        const first = document.querySelector('#latestPlaysGrid .poster-item') || document.querySelector('#categoriasGrid .category-card');
        if (first) setFocusToElement(first, { preventScroll: true });
    }, 150);
};

// --- Sleep Timer (Temporizador de apagado: 15, 30, 45, 60, 90, 120 min) ---
let _webSleepTimerHandle = null;
let _webSleepRemainingSec = 0;
let _webSleepSelectedMin = 0;

function formatSleepCountdown(totalSec) {
    const s = Math.max(0, Math.floor(totalSec));
    const h = Math.floor(s / 3600);
    const m = Math.floor((s % 3600) / 60);
    const sec = s % 60;
    if (h > 0) {
        return `${h}:${String(m).padStart(2, '0')}:${String(sec).padStart(2, '0')}`;
    }
    return `${String(m).padStart(2, '0')}:${String(sec).padStart(2, '0')}`;
}

window.onSleepTimerTick = function(remainingSec, selectedMinutes) {
    _webSleepRemainingSec = Math.max(0, Number(remainingSec) || 0);
    _webSleepSelectedMin = Math.max(0, Number(selectedMinutes) || 0);
    const badge = document.getElementById('sleepTimerBadge');
    const info = document.getElementById('sleepTimerCountdownText');
    const cancelBtn = document.getElementById('cancelSleepTimerBtn');
    const presets = document.querySelectorAll('.sleep-preset-btn');

    if (_webSleepRemainingSec > 0) {
        const formatted = formatSleepCountdown(_webSleepRemainingSec);
        if (badge) {
            badge.textContent = `Activo: ${formatted}`;
            badge.style.display = 'inline-flex';
        }
        if (info) {
            info.textContent = `Apagado programado en ${formatted} (${_webSleepSelectedMin || Math.ceil(_webSleepRemainingSec / 60)} min).`;
        }
        if (cancelBtn) cancelBtn.style.display = 'block';
    } else {
        if (badge) {
            badge.textContent = '';
            badge.style.display = 'none';
        }
        if (info) {
            info.textContent = 'Selecciona en cuántos minutos se cerrará la aplicación:';
        }
        if (cancelBtn) cancelBtn.style.display = 'none';
    }

    presets.forEach(pBtn => {
        const mins = parseInt(pBtn.dataset.minutes, 10);
        pBtn.classList.toggle('active', _webSleepRemainingSec > 0 && mins === _webSleepSelectedMin);
    });
};

function syncSleepTimerFromNative() {
    if (window.AndroidBridge && typeof window.AndroidBridge.getSleepTimerRemainingSeconds === 'function') {
        try {
            const rem = window.AndroidBridge.getSleepTimerRemainingSeconds();
            const sel = typeof window.AndroidBridge.getSleepTimerPresetMinutes === 'function'
                ? window.AndroidBridge.getSleepTimerPresetMinutes()
                : 0;
            window.onSleepTimerTick(rem, sel);
        } catch (e) {}
    }
}

function startSleepTimerMinutes(minutes) {
    const mins = parseInt(minutes, 10);
    if (!mins || mins <= 0) return;
    if (window.AndroidBridge && typeof window.AndroidBridge.setSleepTimer === 'function') {
        window.AndroidBridge.setSleepTimer(mins);
        syncSleepTimerFromNative();
    } else {
        if (_webSleepTimerHandle) clearInterval(_webSleepTimerHandle);
        _webSleepRemainingSec = mins * 60;
        _webSleepSelectedMin = mins;
        window.onSleepTimerTick(_webSleepRemainingSec, mins);
        _webSleepTimerHandle = setInterval(() => {
            _webSleepRemainingSec = Math.max(0, _webSleepRemainingSec - 1);
            window.onSleepTimerTick(_webSleepRemainingSec, _webSleepSelectedMin);
            if (_webSleepRemainingSec <= 0) {
                clearInterval(_webSleepTimerHandle);
                _webSleepTimerHandle = null;
            }
        }, 1000);
    }
    showNotification(`Temporizador activado: la app se cerrará en ${mins} minutos`);
}

function cancelSleepTimer() {
    if (window.AndroidBridge && typeof window.AndroidBridge.cancelSleepTimer === 'function') {
        window.AndroidBridge.cancelSleepTimer();
    }
    if (_webSleepTimerHandle) {
        clearInterval(_webSleepTimerHandle);
        _webSleepTimerHandle = null;
    }
    window.onSleepTimerTick(0, 0);
    showNotification('Temporizador desactivado');
}

function initSleepTimerUi() {
    const cancelBtn = document.getElementById('cancelSleepTimerBtn');

    document.querySelectorAll('.sleep-preset-btn').forEach(pBtn => {
        const mins = parseInt(pBtn.dataset.minutes, 10);
        pBtn.onclick = () => startSleepTimerMinutes(mins);
        pBtn.addEventListener('keydown', (e) => {
            if (e.key === 'Enter' || e.key === ' ') {
                e.preventDefault();
                startSleepTimerMinutes(mins);
            }
        });
    });
    if (cancelBtn) {
        cancelBtn.onclick = cancelSleepTimer;
        cancelBtn.addEventListener('keydown', (e) => {
            if (e.key === 'Enter' || e.key === ' ') {
                e.preventDefault();
                cancelSleepTimer();
            }
        });
    }
    syncSleepTimerFromNative();
}

// --- App Mode: Android TV vs Mobile Version ---
const APP_MODE_KEY = "wdmedia_app_version";

function applyAppMode(mode) {
    localStorage.setItem(APP_MODE_KEY, mode);
    const tvRadio = document.getElementById('modeTvRadio');
    const mobRadio = document.getElementById('modeMobileRadio');
    const firetvRadio = document.getElementById('modeFireTvRadio');
    if (mode === 'mobile') {
        document.body.classList.add('mobile-version');
        document.body.classList.remove('firetv-version');
        if (tvRadio) tvRadio.checked = false;
        if (mobRadio) mobRadio.checked = true;
        if (firetvRadio) firetvRadio.checked = false;
    } else if (mode === 'firetv') {
        document.body.classList.remove('mobile-version');
        document.body.classList.add('firetv-version');
        if (tvRadio) tvRadio.checked = false;
        if (mobRadio) mobRadio.checked = false;
        if (firetvRadio) firetvRadio.checked = true;
    } else {
        document.body.classList.remove('mobile-version');
        document.body.classList.remove('firetv-version');
        if (tvRadio) tvRadio.checked = true;
        if (mobRadio) mobRadio.checked = false;
        if (firetvRadio) firetvRadio.checked = false;
    }
    if (window.AndroidBridge && window.AndroidBridge.setAppOrientation) {
        window.AndroidBridge.setAppOrientation(mode);
    }
    let msg = "Modo Versión Android TV activado (Horizontal)";
    if (mode === 'mobile') msg = "Modo Versión Móvil activado (Vertical)";
    if (mode === 'firetv') msg = "Modo Versión Amazon Fire TV activado (Optimizado FireOS / IPTV Nativo)";
    showNotification(msg);
}

function initAppModeSelector() {
    const savedMode = localStorage.getItem(APP_MODE_KEY);
    const startupModal = document.getElementById('startupModeModal');

    if (!savedMode) {
        if (startupModal) startupModal.style.display = 'flex';
    } else {
        applyAppMode(savedMode);
    }

    const startupTvBtn = document.getElementById('startupTvBtn');
    if (startupTvBtn) {
        startupTvBtn.onclick = () => {
            applyAppMode('tv');
            if (startupModal) startupModal.style.display = 'none';
        };
        startupTvBtn.addEventListener('keydown', (e) => { if (e.key === 'Enter') startupTvBtn.click(); });
    }

    const startupMobileBtn = document.getElementById('startupMobileBtn');
    if (startupMobileBtn) {
        startupMobileBtn.onclick = () => {
            applyAppMode('mobile');
            if (startupModal) startupModal.style.display = 'none';
        };
        startupMobileBtn.addEventListener('keydown', (e) => { if (e.key === 'Enter') startupMobileBtn.click(); });
    }

    const startupFireTvBtn = document.getElementById('startupFireTvBtn');
    if (startupFireTvBtn) {
        startupFireTvBtn.onclick = () => {
            applyAppMode('firetv');
            if (startupModal) startupModal.style.display = 'none';
        };
        startupFireTvBtn.addEventListener('keydown', (e) => { if (e.key === 'Enter') startupFireTvBtn.click(); });
    }

    const saveAppModeBtn = document.getElementById('saveAppModeBtn');
    if (saveAppModeBtn) {
        saveAppModeBtn.onclick = () => {
            const checked = document.querySelector('input[name="appVersionMode"]:checked');
            const mode = checked ? checked.value : 'tv';
            applyAppMode(mode);
            const extModal = document.getElementById('extensionsModal');
            if (extModal) extModal.style.display = 'none';
        };
        saveAppModeBtn.addEventListener('keydown', (e) => { if (e.key === 'Enter') saveAppModeBtn.click(); });
    }

    const currentMode = savedMode || 'tv';
    const tvRadio = document.getElementById('modeTvRadio');
    const mobRadio = document.getElementById('modeMobileRadio');
    const firetvRadio = document.getElementById('modeFireTvRadio');
    if (currentMode === 'mobile') {
        if (mobRadio) mobRadio.checked = true;
    } else if (currentMode === 'firetv') {
        if (firetvRadio) firetvRadio.checked = true;
    } else {
        if (tvRadio) tvRadio.checked = true;
    }
}

// =========================================================================
// ALMACENAMIENTO INTERNO: ÍNDICE SQLITE PERSISTENTE Y SINCRONIZACIÓN INCREMENTAL
// =========================================================================
const LocalStorageManager = {
    _initialized: false,
    _cbSeq: 0,
    _pendingCallbacks: {},
    _homeSearchTimer: null,
    _explorerSearchTimer: null,
    _autoSyncScheduled: false,
    _isSyncRunning: false,
    _hideProgressTimer: null,

    state: {
        homeQuery: '',
        homeFolders: [],
        homeTracks: [],
        homeStats: null,
        explorerQuery: '',
        explorerFilter: 'all', // 'all' | 'folders' | 'audio' | 'video'
        currentFolderPath: '',
        explorerFolders: [],
        explorerTracks: [],
        explorerStats: null,
        liveFolderMap: new Map(),
        liveTrackMap: new Map(),
        audioQueue: [],
        audioQueueIndex: -1,
        currentAudioPath: ''
    },

    init() {
        this._bindCallbacksOnce();
        this._bindDomOnce();
        this.updatePermissionUi();
        // Carga inmediata (0ms de bloqueo) desde el índice persistente SQLite
        this.loadHomeSnapshot();
        // Sincronización incremental automática en segundo plano para detectar cambios nuevos/modificados/eliminados
        if (!this._autoSyncScheduled) {
            this._autoSyncScheduled = true;
            setTimeout(() => {
                if (this.hasPermission() && !this.isBridgeSyncRunning()) {
                    this.startIncrementalSync(false, true);
                }
            }, 450);
        }
    },

    hasBridge() {
        return !!(window.AndroidBridge && typeof window.AndroidBridge.loadLocalStorageSnapshotAsync === 'function');
    },

    hasPermission() {
        if (!window.AndroidBridge || typeof window.AndroidBridge.hasLocalStoragePermission !== 'function') {
            return false;
        }
        try {
            return !!window.AndroidBridge.hasLocalStoragePermission();
        } catch (e) {
            return false;
        }
    },

    isBridgeSyncRunning() {
        if (!window.AndroidBridge || typeof window.AndroidBridge.isLocalIncrementalSyncRunning !== 'function') {
            return this._isSyncRunning;
        }
        try {
            return !!window.AndroidBridge.isLocalIncrementalSyncRunning();
        } catch (e) {
            return this._isSyncRunning;
        }
    },

    updatePermissionUi() {
        const granted = this.hasPermission();
        const homeBanner = document.getElementById('homeLocalPermissionBanner');
        const viewBanner = document.getElementById('localViewPermissionBanner');
        if (homeBanner) homeBanner.style.display = granted ? 'none' : 'flex';
        if (viewBanner) viewBanner.style.display = granted ? 'none' : 'flex';
    },

    requestPermission() {
        if (window.AndroidBridge && typeof window.AndroidBridge.requestLocalStoragePermission === 'function') {
            window.AndroidBridge.requestLocalStoragePermission();
        } else {
            showNotification("Solo disponible en Android");
        }
    },

    _nextCb(handler) {
        const id = `local_cb_${++this._cbSeq}_${Date.now()}`;
        this._pendingCallbacks[id] = handler;
        return id;
    },

    _bindCallbacksOnce() {
        if (window.__wdLocalCallbacksBound) return;
        window.__wdLocalCallbacksBound = true;

        window.onLocalStorageData = (callbackId, payloadJson) => {
            const cb = this._pendingCallbacks[callbackId];
            if (cb) {
                delete this._pendingCallbacks[callbackId];
                try {
                    const parsed = typeof payloadJson === 'string' ? JSON.parse(payloadJson) : payloadJson;
                    cb(parsed);
                } catch (e) {
                    console.error('Error parsing SQLite snapshot JSON:', e);
                }
            }
        };

        window.onLocalStoragePermissionResult = (granted) => {
            this.updatePermissionUi();
            if (granted) {
                showNotification("Permiso concedido. Sincronizando almacenamiento interno...");
                this.startIncrementalSync(false, false);
            } else {
                showNotification("Permiso de almacenamiento multimedia denegado");
            }
        };

        window.onLocalIndexProgress = (progressJson) => {
            try {
                const p = typeof progressJson === 'string' ? JSON.parse(progressJson) : progressJson;
                this._handleSyncProgress(p);
            } catch (e) {
                console.error('Error parsing local index progress:', e);
            }
        };

        window.onLocalIndexPartialBatch = (batchJson) => {
            try {
                const batch = typeof batchJson === 'string' ? JSON.parse(batchJson) : batchJson;
                this._handlePartialBatch(batch);
            } catch (e) {
                console.error('Error parsing local index partial batch:', e);
            }
        };

        window.onLocalIndexCompleted = (summaryJson) => {
            try {
                const summary = typeof summaryJson === 'string' ? JSON.parse(summaryJson) : summaryJson;
                this._handleSyncCompleted(summary);
            } catch (e) {
                console.error('Error parsing local index summary:', e);
            }
        };

        window.onLocalIndexError = (msg) => {
            this._isSyncRunning = false;
            this._toggleSyncButtons(false);
            this._hideProgressCards(1200);
            showNotification(msg || "Error en sincronización de almacenamiento interno");
        };
    },

    _bindDomOnce() {
        if (this._initialized) return;
        this._initialized = true;

        const homeSyncBtn = document.getElementById('homeLocalSyncBtn');
        if (homeSyncBtn) {
            homeSyncBtn.onclick = () => this.startIncrementalSync(false, false);
        }
        const homeOpenBtn = document.getElementById('homeLocalOpenExplorerBtn');
        if (homeOpenBtn) {
            homeOpenBtn.onclick = () => this.openExplorer('');
        }
        const homeGrantBtn = document.getElementById('homeLocalGrantPermBtn');
        if (homeGrantBtn) {
            homeGrantBtn.onclick = () => this.requestPermission();
        }
        const viewGrantBtn = document.getElementById('localViewGrantPermBtn');
        if (viewGrantBtn) {
            viewGrantBtn.onclick = () => this.requestPermission();
        }

        const homeSearchInput = document.getElementById('homeLocalSearchInput');
        const homeClearBtn = document.getElementById('homeLocalClearSearchBtn');
        if (homeSearchInput) {
            homeSearchInput.addEventListener('input', () => {
                const q = homeSearchInput.value || '';
                this.state.homeQuery = q;
                if (homeClearBtn) homeClearBtn.style.display = q.trim() ? 'inline-flex' : 'none';
                clearTimeout(this._homeSearchTimer);
                this._homeSearchTimer = setTimeout(() => {
                    this.loadHomeSnapshot();
                }, 65);
            });
        }
        if (homeClearBtn && homeSearchInput) {
            homeClearBtn.onclick = () => {
                homeSearchInput.value = '';
                this.state.homeQuery = '';
                homeClearBtn.style.display = 'none';
                this.loadHomeSnapshot();
            };
        }

        const localSearchInput = document.getElementById('localSearchInput');
        const localClearBtn = document.getElementById('localClearSearchBtn');
        if (localSearchInput) {
            localSearchInput.addEventListener('input', () => {
                const q = localSearchInput.value || '';
                this.state.explorerQuery = q;
                if (localClearBtn) localClearBtn.style.display = q.trim() ? 'inline-flex' : 'none';
                clearTimeout(this._explorerSearchTimer);
                this._explorerSearchTimer = setTimeout(() => {
                    this.loadExplorerData();
                }, 65);
            });
        }
        if (localClearBtn && localSearchInput) {
            localClearBtn.onclick = () => {
                localSearchInput.value = '';
                this.state.explorerQuery = '';
                localClearBtn.style.display = 'none';
                this.loadExplorerData();
            };
        }

        const backBtn = document.getElementById('localBackBtn');
        if (backBtn) {
            backBtn.onclick = () => {
                if (!this.handleBack()) returnToHome();
            };
        }
        const homeBtn = document.getElementById('localHomeBtn');
        if (homeBtn) {
            homeBtn.onclick = (e) => returnToHome(e);
        }

        const incBtn = document.getElementById('localSyncIncrementalBtn');
        if (incBtn) {
            incBtn.onclick = () => this.startIncrementalSync(false, false);
        }
        const fullBtn = document.getElementById('localSyncFullBtn');
        if (fullBtn) {
            fullBtn.onclick = () => this.startIncrementalSync(true, false);
        }
        const cancelBtn = document.getElementById('localSyncCancelBtn');
        if (cancelBtn) {
            cancelBtn.onclick = () => this.cancelSync();
        }

        document.querySelectorAll('#localFilterTabs .local-filter-tab').forEach((tab) => {
            tab.onclick = () => {
                const nextFilter = tab.getAttribute('data-filter') || 'all';
                this.state.explorerFilter = nextFilter;
                document.querySelectorAll('#localFilterTabs .local-filter-tab').forEach((t) => {
                    t.classList.toggle('active', t === tab);
                });
                this.loadExplorerData();
            };
        });

        this._bindAudioPlayerControls();
    },

    _bindAudioPlayerControls() {
        const audio = document.getElementById('localAudioElement');
        const playBtn = document.getElementById('localAudioPlayBtn');
        const prevBtn = document.getElementById('localAudioPrevBtn');
        const nextBtn = document.getElementById('localAudioNextBtn');
        const closeBtn = document.getElementById('localAudioCloseBtn');
        const progressWrap = document.getElementById('localAudioProgressWrap');
        const progressFill = document.getElementById('localAudioProgressFill');
        const timeEl = document.getElementById('localAudioTime');
        const bar = document.getElementById('localAudioPlayerBar');

        if (!audio || !bar) return;

        const updatePlayIcon = () => {
            if (playBtn) playBtn.textContent = audio.paused ? '▶' : '⏸';
        };

        audio.addEventListener('play', () => {
            updatePlayIcon();
            const t = document.getElementById('localAudioTitle')?.textContent || 'Audio Local';
            if (window.AndroidBridge && window.AndroidBridge.setWebMediaActive) {
                try { window.AndroidBridge.setWebMediaActive(true, t); } catch (e) {}
            }
        });
        audio.addEventListener('pause', () => {
            updatePlayIcon();
            if (window.AndroidBridge && window.AndroidBridge.setWebMediaActive) {
                try { window.AndroidBridge.setWebMediaActive(false, ''); } catch (e) {}
            }
        });
        audio.addEventListener('ended', () => {
            updatePlayIcon();
            if (!this.playRelativeAudio(1)) {
                if (window.AndroidBridge && window.AndroidBridge.setWebMediaActive) {
                    try { window.AndroidBridge.setWebMediaActive(false, ''); } catch (e) {}
                }
            }
        });
        audio.addEventListener('timeupdate', () => {
            const cur = isFinite(audio.currentTime) ? audio.currentTime : 0;
            const dur = isFinite(audio.duration) ? audio.duration : 0;
            if (progressFill) {
                progressFill.style.width = dur > 0 ? `${Math.min(100, (cur / dur) * 100)}%` : '0%';
            }
            if (timeEl) {
                timeEl.textContent = `${this._formatSeconds(cur)} / ${this._formatSeconds(dur)}`;
            }
        });
        audio.addEventListener('error', () => {
            const fallback = audio.dataset.fallbackSrc || '';
            if (fallback && audio.src !== fallback) {
                audio.dataset.fallbackSrc = '';
                audio.src = fallback;
                audio.play().catch(() => {});
            } else {
                showNotification("No se pudo reproducir la pista en el reproductor integrado");
            }
        });

        if (playBtn) {
            playBtn.onclick = () => {
                if (audio.paused) audio.play().catch(() => {});
                else audio.pause();
            };
        }
        if (prevBtn) prevBtn.onclick = () => this.playRelativeAudio(-1);
        if (nextBtn) nextBtn.onclick = () => this.playRelativeAudio(1);
        if (closeBtn) {
            closeBtn.onclick = () => {
                audio.pause();
                audio.removeAttribute('src');
                bar.style.display = 'none';
                this.state.currentAudioPath = '';
                if (window.AndroidBridge && window.AndroidBridge.setWebMediaActive) {
                    try { window.AndroidBridge.setWebMediaActive(false, ''); } catch (e) {}
                }
            };
        }
        if (progressWrap) {
            progressWrap.onclick = (e) => {
                if (!isFinite(audio.duration) || audio.duration <= 0) return;
                const rect = progressWrap.getBoundingClientRect();
                const ratio = Math.max(0, Math.min(1, (e.clientX - rect.left) / Math.max(1, rect.width)));
                audio.currentTime = ratio * audio.duration;
            };
        }
    },

    openExplorer(folderPath = '') {
        this._bindCallbacksOnce();
        this._bindDomOnce();
        this.state.currentFolderPath = folderPath || '';
        wdDiag.setContext('LocalStorage', 'open_explorer', folderPath ? 'folder' : 'root');

        document.getElementById('home-view').style.display = 'none';
        document.getElementById('gallery-view').style.display = 'none';
        document.getElementById('details-view').style.display = 'none';
        const localView = document.getElementById('local-storage-view');
        if (localView) localView.style.display = 'block';

        this.updatePermissionUi();
        this._updateBreadcrumb();
        this.loadExplorerData();
        window.scrollTo(0, 0);

        if (this.hasPermission() && !this.isBridgeSyncRunning() && this.state.explorerFolders.length === 0 && this.state.explorerTracks.length === 0) {
            this.startIncrementalSync(false, true);
        }
    },

    handleBack() {
        if (this.state.explorerQuery && this.state.explorerQuery.trim()) {
            const input = document.getElementById('localSearchInput');
            const clearBtn = document.getElementById('localClearSearchBtn');
            if (input) input.value = '';
            if (clearBtn) clearBtn.style.display = 'none';
            this.state.explorerQuery = '';
            this.loadExplorerData();
            return true;
        }
        if (this.state.currentFolderPath) {
            this.state.currentFolderPath = '';
            this._updateBreadcrumb();
            this.loadExplorerData();
            return true;
        }
        return false;
    },

    _updateBreadcrumb() {
        const bc = document.getElementById('localBreadcrumb');
        if (!bc) return;
        if (!this.state.currentFolderPath) {
            bc.textContent = 'Almacenamiento Interno';
        } else {
            const folderName = this.state.currentFolderPath.split('/').filter(Boolean).pop() || this.state.currentFolderPath;
            bc.textContent = `Almacenamiento Interno › ${folderName}`;
        }
    },

    loadHomeSnapshot() {
        if (!this.hasBridge()) return;
        const query = (this.state.homeQuery || '').trim();
        const cbId = this._nextCb((data) => {
            if (!data) return;
            this.state.homeFolders = Array.isArray(data.folders) ? data.folders : [];
            this.state.homeTracks = Array.isArray(data.tracks) ? data.tracks : [];
            this.state.homeStats = data.stats || null;
            this._seedLiveMaps(this.state.homeFolders, this.state.homeTracks);
            this._renderHomeStats();
            this._renderHomeGrid();
        });
        if (query) {
            window.AndroidBridge.searchLocalStorageAsync(cbId, query, 'all');
        } else {
            window.AndroidBridge.loadLocalStorageSnapshotAsync(cbId, 'all', '', 24, 0);
        }
    },

    loadExplorerData() {
        if (!this.hasBridge()) return;
        const query = (this.state.explorerQuery || '').trim();
        const uiFilter = this.state.explorerFilter || 'all';
        const sqlType = (uiFilter === 'audio' || uiFilter === 'video') ? uiFilter : 'all';
        const cbId = this._nextCb((data) => {
            if (!data) return;
            this.state.explorerFolders = Array.isArray(data.folders) ? data.folders : [];
            this.state.explorerTracks = Array.isArray(data.tracks) ? data.tracks : [];
            this.state.explorerStats = data.stats || null;
            this._seedLiveMaps(this.state.explorerFolders, this.state.explorerTracks);
            this._renderExplorerStats();
            this._renderExplorerContent();
        });
        if (query) {
            window.AndroidBridge.searchLocalStorageAsync(cbId, query, sqlType);
        } else {
            window.AndroidBridge.loadLocalStorageSnapshotAsync(cbId, sqlType, this.state.currentFolderPath || '', 120, 0);
        }
    },

    startIncrementalSync(forceFull = false, silent = false) {
        if (!window.AndroidBridge || typeof window.AndroidBridge.startLocalIncrementalSync !== 'function') {
            if (!silent) showNotification("Sincronización local solo disponible en Android");
            return;
        }
        if (!this.hasPermission()) {
            if (!silent) this.requestPermission();
            return;
        }
        if (this._hideProgressTimer) {
            clearTimeout(this._hideProgressTimer);
            this._hideProgressTimer = null;
        }
        this.state.liveFolderMap.clear();
        this.state.liveTrackMap.clear();
        const started = window.AndroidBridge.startLocalIncrementalSync(!!forceFull);
        if (started) {
            this._isSyncRunning = true;
            this._toggleSyncButtons(true);
            this._showProgressCards(forceFull ? 'Iniciando reindexado completo...' : 'Comprobando firmas y cambios...', 3);
            if (!silent) {
                showNotification(forceFull ? "Reindexando todo el almacenamiento interno..." : "Sincronizando cambios en almacenamiento interno...");
            }
        } else if (!silent && this.isBridgeSyncRunning()) {
            showNotification("Ya hay una sincronización en curso");
        }
    },

    cancelSync() {
        if (window.AndroidBridge && typeof window.AndroidBridge.cancelLocalIncrementalSync === 'function') {
            window.AndroidBridge.cancelLocalIncrementalSync();
        }
        this._isSyncRunning = false;
        this._toggleSyncButtons(false);
        this._hideProgressCards(900);
        showNotification("Sincronización detenida");
    },

    _toggleSyncButtons(running) {
        const homeBtn = document.getElementById('homeLocalSyncBtn');
        const incBtn = document.getElementById('localSyncIncrementalBtn');
        const fullBtn = document.getElementById('localSyncFullBtn');
        const cancelBtn = document.getElementById('localSyncCancelBtn');
        if (homeBtn) homeBtn.textContent = running ? 'Sincronizando...' : 'Sincronizar';
        if (incBtn) incBtn.disabled = running;
        if (fullBtn) fullBtn.disabled = running;
        if (cancelBtn) cancelBtn.style.display = running ? 'inline-flex' : 'none';
    },

    _showProgressCards(phase, percent, folder = '', counters = '') {
        [
            ['homeLocalSyncProgress', 'homeLocalSyncPhase', 'homeLocalSyncPercent', 'homeLocalProgressFill', 'homeLocalSyncFolder', 'homeLocalSyncCounters'],
            ['localViewSyncProgress', 'localViewSyncPhase', 'localViewSyncPercent', 'localViewProgressFill', 'localViewSyncFolder', 'localViewSyncCounters']
        ].forEach(([cardId, phaseId, pctId, fillId, folderId, cntId]) => {
            const card = document.getElementById(cardId);
            if (card) card.style.display = 'block';
            const ph = document.getElementById(phaseId);
            if (ph && phase) ph.textContent = phase;
            const pc = document.getElementById(pctId);
            if (pc) pc.textContent = `${Math.max(0, Math.min(100, percent || 0))}%`;
            const fill = document.getElementById(fillId);
            if (fill) fill.style.width = `${Math.max(0, Math.min(100, percent || 0))}%`;
            const fl = document.getElementById(folderId);
            if (fl) fl.textContent = folder || '';
            const cn = document.getElementById(cntId);
            if (cn) cn.textContent = counters || '';
        });
    },

    _hideProgressCards(delayMs = 0) {
        if (this._hideProgressTimer) clearTimeout(this._hideProgressTimer);
        this._hideProgressTimer = setTimeout(() => {
            const c1 = document.getElementById('homeLocalSyncProgress');
            const c2 = document.getElementById('localViewSyncProgress');
            if (c1) c1.style.display = 'none';
            if (c2) c2.style.display = 'none';
        }, delayMs);
    },

    _handleSyncProgress(p) {
        const running = !!p.running;
        this._isSyncRunning = running;
        this._toggleSyncButtons(running);

        const folderText = p.currentFolder ? `Carpeta: ${p.currentFolder}` : '';
        const counterText = `${p.processedFolders || 0}/${p.totalFolders || 0} carp. · Omitidas: ${p.skippedFolders || 0} carp. / ${p.skippedTracks || 0} pistas · Indexadas: ${p.updatedTracks || 0}`;
        this._showProgressCards(p.phase || 'Sincronizando...', p.percent || 0, folderText, counterText);

        if (!running && (p.percent || 0) >= 100) {
            this._hideProgressCards(2200);
        } else if (!running && (p.phase || '').toLowerCase().includes('cancel')) {
            this._hideProgressCards(1000);
        }
    },

    _seedLiveMaps(folders, tracks) {
        (folders || []).forEach((f) => {
            if (f && f.folderPath) this.state.liveFolderMap.set(f.folderPath, f);
        });
        (tracks || []).forEach((t) => {
            if (t && t.filePath) this.state.liveTrackMap.set(t.filePath, t);
        });
    },

    _handlePartialBatch(batch) {
        const folders = Array.isArray(batch.folders) ? batch.folders : [];
        const tracks = Array.isArray(batch.tracks) ? batch.tracks : [];
        if (folders.length === 0 && tracks.length === 0) return;

        this._seedLiveMaps(folders, tracks);

        // Actualizar resultados parciales en tiempo real en Home si no hay búsqueda activa
        if (!(this.state.homeQuery || '').trim()) {
            this.state.homeFolders = Array.from(this.state.liveFolderMap.values())
                .sort((a, b) => (b.lastModifiedMs || 0) - (a.lastModifiedMs || 0))
                .slice(0, 24);
            this._renderHomeStats();
            this._renderHomeGrid();
        }

        // Actualizar explorador en tiempo real si está visible y no hay búsqueda activa
        const localView = document.getElementById('local-storage-view');
        if (localView && localView.style.display !== 'none' && !(this.state.explorerQuery || '').trim()) {
            const typeFilter = this.state.explorerFilter || 'all';
            const allFolders = Array.from(this.state.liveFolderMap.values());
            const allTracks = Array.from(this.state.liveTrackMap.values());

            if (!this.state.currentFolderPath) {
                this.state.explorerFolders = allFolders.filter((f) => {
                    if (typeFilter === 'audio') return (f.audioCount || 0) > 0;
                    if (typeFilter === 'video') return (f.videoCount || 0) > 0;
                    return true;
                });
                this.state.explorerTracks = allTracks.filter((t) => {
                    if (typeFilter === 'audio' || typeFilter === 'video') return t.mediaType === typeFilter;
                    return true;
                }).slice(0, 120);
            } else {
                this.state.explorerFolders = [];
                this.state.explorerTracks = allTracks.filter((t) => {
                    if (t.folderPath !== this.state.currentFolderPath) return false;
                    if (typeFilter === 'audio' || typeFilter === 'video') return t.mediaType === typeFilter;
                    return true;
                });
            }
            this._renderExplorerContent();
        }
    },

    _handleSyncCompleted(summary) {
        this._isSyncRunning = false;
        this._toggleSyncButtons(false);
        this._hideProgressCards(2200);
        if (summary && summary.stats) {
            this.state.homeStats = summary.stats;
            this.state.explorerStats = summary.stats;
        }
        // Recargar vista autoritativa desde SQLite tras aplicar altas/modificaciones/borrados
        this.loadHomeSnapshot();
        const localView = document.getElementById('local-storage-view');
        if (localView && localView.style.display !== 'none') {
            this.loadExplorerData();
        }
        const skipped = summary.skippedFolders || 0;
        const updated = summary.updatedTracks || 0;
        const removed = summary.removedTracks || 0;
        const badgeMsg = `Índice SQLite actualizado (${updated} nuevas/act., ${skipped} carp. intactas omitidas${removed > 0 ? `, ${removed} eliminadas` : ''})`;
        showNotification(badgeMsg);
    },

    _renderHomeStats() {
        const badge = document.getElementById('homeLocalStatsBadge');
        if (!badge) return;
        const s = this.state.homeStats;
        if (!s || (s.totalTracks || 0) === 0) {
            badge.textContent = this._isSyncRunning ? 'Escaneando SQLite...' : 'SQLite: sin archivos locales';
            return;
        }
        badge.textContent = `${s.totalFolders || 0} carpetas · ${s.totalAudio || 0} audio · ${s.totalVideo || 0} vídeo`;
    },

    _renderExplorerStats() {
        const el = document.getElementById('localViewStatsSummary');
        if (!el) return;
        const s = this.state.explorerStats;
        if (!s) {
            el.textContent = '';
            return;
        }
        const q = (this.state.explorerQuery || '').trim();
        if (q) {
            el.textContent = `Búsqueda instantánea en SQLite para "${q}": ${this.state.explorerFolders.length} carpetas y ${this.state.explorerTracks.length} archivos coincidentes`;
        } else {
            const skippedInfo = (s.lastSkippedFolders > 0 || s.lastUpdatedTracks > 0)
                ? ` · Última sincronización: ${s.lastSkippedFolders} carp. intactas omitidas, ${s.lastUpdatedTracks} actualizadas`
                : '';
            el.textContent = `Índice SQLite persistente: ${s.totalFolders || 0} carpetas, ${s.totalTracks || 0} pistas (${s.totalAudio || 0} audio, ${s.totalVideo || 0} vídeo)${skippedInfo}`;
        }
    },

    _renderHomeGrid() {
        const grid = document.getElementById('homeLocalPreviewGrid');
        if (!grid) return;
        grid.innerHTML = '';

        const query = (this.state.homeQuery || '').trim();
        const folders = this.state.homeFolders || [];
        const tracks = this.state.homeTracks || [];

        if (folders.length === 0 && tracks.length === 0) {
            const empty = document.createElement('div');
            empty.style.cssText = 'grid-column:1/-1; color:#94a3b8; padding:12px 4px; font-size:0.9rem;';
            empty.textContent = query
                ? `No se encontraron resultados locales para "${query}".`
                : (this.hasPermission()
                    ? 'Aún no hay archivos locales indexados. Pulsa "Sincronizar" para explorar tu almacenamiento interno.'
                    : 'Concede permiso de almacenamiento para mostrar tus carpetas y pistas locales.');
            grid.appendChild(empty);
            return;
        }

        const frag = document.createDocumentFragment();
        const foldersToShow = query ? folders.slice(0, 8) : folders.slice(0, 12);
        foldersToShow.forEach((f) => frag.appendChild(this._createFolderCard(f)));

        const tracksToShow = query ? tracks.slice(0, 14) : (foldersToShow.length === 0 ? tracks.slice(0, 12) : []);
        tracksToShow.forEach((t, idx) => frag.appendChild(this._createTrackRow(t, tracksToShow, idx)));

        grid.appendChild(frag);
    },

    _renderExplorerContent() {
        const foldersSection = document.getElementById('localFoldersSection');
        const foldersGrid = document.getElementById('localFoldersGrid');
        const tracksSection = document.getElementById('localTracksSection');
        const tracksList = document.getElementById('localTracksList');
        const foldersTitle = document.getElementById('localFoldersTitle');
        const tracksTitle = document.getElementById('localTracksTitle');
        if (!foldersGrid || !tracksList) return;

        foldersGrid.innerHTML = '';
        tracksList.innerHTML = '';

        const uiFilter = this.state.explorerFilter || 'all';
        const showFolders = !this.state.currentFolderPath && (uiFilter === 'all' || uiFilter === 'folders');
        const showTracks = uiFilter !== 'folders';

        const folders = this.state.explorerFolders || [];
        const tracks = this.state.explorerTracks || [];

        if (foldersSection) {
            foldersSection.style.display = showFolders ? 'block' : 'none';
        }
        if (foldersTitle) {
            foldersTitle.textContent = `Carpetas indexadas (${folders.length})`;
        }
        if (showFolders) {
            if (folders.length === 0) {
                const emptyF = document.createElement('div');
                emptyF.style.cssText = 'grid-column:1/-1; color:#94a3b8; padding:10px 4px;';
                emptyF.textContent = 'No hay carpetas que coincidan con el filtro.';
                foldersGrid.appendChild(emptyF);
            } else {
                const fFrag = document.createDocumentFragment();
                folders.forEach((f) => fFrag.appendChild(this._createFolderCard(f)));
                foldersGrid.appendChild(fFrag);
            }
        }

        if (tracksSection) {
            tracksSection.style.display = showTracks ? 'block' : 'none';
        }
        if (tracksTitle) {
            tracksTitle.textContent = this.state.currentFolderPath
                ? `Archivos en carpeta (${tracks.length})`
                : `Pistas y Vídeos (${tracks.length})`;
        }
        if (showTracks) {
            if (tracks.length === 0) {
                const emptyT = document.createElement('div');
                emptyT.style.cssText = 'color:#94a3b8; padding:12px 4px;';
                emptyT.textContent = 'No se encontraron pistas ni vídeos en esta vista.';
                tracksList.appendChild(emptyT);
            } else {
                const tFrag = document.createDocumentFragment();
                tracks.forEach((t, idx) => tFrag.appendChild(this._createTrackRow(t, tracks, idx)));
                tracksList.appendChild(tFrag);
            }
        }
    },

    _createFolderCard(folder) {
        const card = document.createElement('div');
        card.className = 'local-folder-card';
        card.tabIndex = 0;

        const coverWrap = document.createElement('div');
        coverWrap.className = 'local-folder-cover-wrap';

        if (folder.coverUrl) {
            const img = document.createElement('img');
            img.src = folder.coverUrl;
            img.alt = folder.folderName || 'Carpeta';
            img.loading = 'lazy';
            img.onerror = () => {
                img.remove();
                const ph = document.createElement('div');
                ph.className = 'local-cover-placeholder';
                ph.textContent = '📁';
                coverWrap.appendChild(ph);
            };
            coverWrap.appendChild(img);
        } else {
            const ph = document.createElement('div');
            ph.className = 'local-cover-placeholder';
            ph.textContent = (folder.audioCount || 0) >= (folder.videoCount || 0) ? '🎵' : '🎬';
            coverWrap.appendChild(ph);
        }

        const badge = document.createElement('span');
        badge.className = 'local-type-badge';
        badge.textContent = `${folder.itemCount || 0} elem.`;
        coverWrap.appendChild(badge);

        const body = document.createElement('div');
        body.className = 'local-folder-body';

        const nameEl = document.createElement('div');
        nameEl.className = 'local-folder-name';
        nameEl.textContent = folder.folderName || 'Carpeta';

        const metaEl = document.createElement('div');
        metaEl.className = 'local-folder-meta';
        const parts = [];
        if (folder.audioCount > 0) parts.push(`${folder.audioCount} audio`);
        if (folder.videoCount > 0) parts.push(`${folder.videoCount} vídeo`);
        parts.push(this._formatBytes(folder.totalSizeBytes || 0));
        metaEl.textContent = parts.join(' · ');

        body.appendChild(nameEl);
        body.appendChild(metaEl);
        card.appendChild(coverWrap);
        card.appendChild(body);

        const openAction = () => this.openExplorer(folder.folderPath);
        card.onclick = openAction;
        card.addEventListener('keydown', (e) => {
            if (e.key === 'Enter' || e.key === ' ') {
                e.preventDefault();
                openAction();
            }
        });
        return card;
    },

    _createTrackRow(track, sourceList, sourceIndex) {
        const row = document.createElement('div');
        row.className = 'local-track-row';
        row.tabIndex = 0;

        const thumb = document.createElement('div');
        thumb.className = 'local-track-thumb';
        if (track.coverUrl) {
            const img = document.createElement('img');
            img.src = track.coverUrl;
            img.alt = track.title || track.fileName || 'Carátula';
            img.loading = 'lazy';
            img.onerror = () => {
                img.remove();
                thumb.textContent = track.mediaType === 'audio' ? '🎵' : '🎬';
            };
            thumb.appendChild(img);
        } else {
            thumb.textContent = track.mediaType === 'audio' ? '🎵' : '🎬';
        }

        const info = document.createElement('div');
        info.className = 'local-track-info';

        const title = document.createElement('div');
        title.className = 'local-track-title';
        title.textContent = track.title || track.fileName || 'Archivo';

        const sub = document.createElement('div');
        sub.className = 'local-track-sub';
        const subParts = [];
        if (track.artist) subParts.push(track.artist);
        if (track.album) subParts.push(track.album);
        if (track.folderName) subParts.push(track.folderName);
        if (subParts.length === 0) subParts.push(track.fileName || '');
        sub.textContent = subParts.join(' · ');

        info.appendChild(title);
        info.appendChild(sub);

        const badges = document.createElement('div');
        badges.className = 'local-track-badges';

        const typeChip = document.createElement('span');
        typeChip.className = `local-meta-chip ${track.mediaType === 'audio' ? 'audio' : 'video'}`;
        typeChip.textContent = track.mediaType === 'audio' ? 'AUDIO' : 'VÍDEO';
        badges.appendChild(typeChip);

        if (track.durationMs > 0) {
            const durChip = document.createElement('span');
            durChip.className = 'local-meta-chip';
            durChip.textContent = this._formatSeconds(track.durationMs / 1000);
            badges.appendChild(durChip);
        }

        const sizeChip = document.createElement('span');
        sizeChip.className = 'local-meta-chip';
        sizeChip.textContent = this._formatBytes(track.sizeBytes || 0);
        badges.appendChild(sizeChip);

        row.appendChild(thumb);
        row.appendChild(info);
        row.appendChild(badges);

        const playAction = () => this.playTrack(track, sourceList, sourceIndex);
        row.onclick = playAction;
        row.addEventListener('keydown', (e) => {
            if (e.key === 'Enter' || e.key === ' ') {
                e.preventDefault();
                playAction();
            }
        });
        return row;
    },

    playTrack(track, sourceList = [], sourceIndex = -1) {
        if (!track) return;
        let selectedPlayer = localStorage.getItem('selected_player') || 'interno';
        if (window.AndroidBridge && typeof window.AndroidBridge.getSelectedPlayer === 'function') {
            try { selectedPlayer = window.AndroidBridge.getSelectedPlayer() || selectedPlayer; } catch (e) {}
        }

        if (track.mediaType === 'audio' && selectedPlayer === 'interno') {
            const audioOnly = (Array.isArray(sourceList) ? sourceList : []).filter((t) => t.mediaType === 'audio');
            this.state.audioQueue = audioOnly.length > 0 ? audioOnly : [track];
            const foundIdx = this.state.audioQueue.findIndex((t) => t.filePath === track.filePath);
            this.state.audioQueueIndex = foundIdx >= 0 ? foundIdx : 0;
            this._startDockedAudio(track);
            return;
        }

        if (window.AndroidBridge && typeof window.AndroidBridge.openLocalMediaFile === 'function') {
            window.AndroidBridge.openLocalMediaFile(
                track.filePath || '',
                track.contentUri || '',
                track.mediaType || 'video',
                track.title || track.fileName || '',
                track.coverUrl || '',
                selectedPlayer
            );
        } else {
            showNotification(`Reproduciendo: ${track.title || track.fileName}`);
        }
    },

    _startDockedAudio(track) {
        const audio = document.getElementById('localAudioElement');
        const bar = document.getElementById('localAudioPlayerBar');
        const cover = document.getElementById('localAudioCover');
        const titleEl = document.getElementById('localAudioTitle');
        const subEl = document.getElementById('localAudioSubtitle');
        if (!audio || !bar) return;

        const fileSrc = track.filePath && track.filePath.startsWith('/') ? `file://${encodeURI(track.filePath)}` : '';
        const primarySrc = (track.contentUri && track.contentUri.startsWith('content://'))
            ? track.contentUri
            : (fileSrc || track.contentUri || '');
        const fallbackSrc = (primarySrc !== fileSrc && fileSrc) ? fileSrc : (track.contentUri || '');

        this.state.currentAudioPath = track.filePath || '';
        audio.dataset.fallbackSrc = fallbackSrc;
        audio.src = primarySrc;

        if (cover) {
            if (track.coverUrl) {
                cover.src = track.coverUrl;
                cover.style.display = 'block';
            } else {
                cover.style.display = 'none';
            }
        }
        if (titleEl) titleEl.textContent = track.title || track.fileName || 'Audio local';
        if (subEl) subEl.textContent = [track.artist, track.album, track.folderName].filter(Boolean).join(' · ') || 'Almacenamiento Interno';
        bar.style.display = 'flex';
        audio.play().catch((err) => {
            console.warn('Error al reproducir audio local:', err);
        });
    },

    playRelativeAudio(delta) {
        const q = this.state.audioQueue || [];
        if (q.length === 0) return false;
        const nextIdx = this.state.audioQueueIndex + delta;
        if (nextIdx < 0 || nextIdx >= q.length) return false;
        this.state.audioQueueIndex = nextIdx;
        this._startDockedAudio(q[nextIdx]);
        return true;
    },

    _formatSeconds(totalSec) {
        const s = Math.max(0, Math.floor(Number(totalSec) || 0));
        const h = Math.floor(s / 3600);
        const m = Math.floor((s % 3600) / 60);
        const sec = s % 60;
        if (h > 0) return `${h}:${String(m).padStart(2, '0')}:${String(sec).padStart(2, '0')}`;
        return `${m}:${String(sec).padStart(2, '0')}`;
    },

    _formatBytes(bytes) {
        const b = Number(bytes) || 0;
        if (b < 1024) return `${b} B`;
        if (b < 1024 * 1024) return `${(b / 1024).toFixed(0)} KB`;
        if (b < 1024 * 1024 * 1024) return `${(b / (1024 * 1024)).toFixed(1)} MB`;
        return `${(b / (1024 * 1024 * 1024)).toFixed(2)} GB`;
    }
};

window.LocalStorageManager = LocalStorageManager;
window.openLocalStorageExplorer = (folderPath = '') => LocalStorageManager.openExplorer(folderPath);

// Carga directa de portadas en DOMContentLoaded
if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', () => {
        refreshHomePage();
    });
} else {
    refreshHomePage();
}

